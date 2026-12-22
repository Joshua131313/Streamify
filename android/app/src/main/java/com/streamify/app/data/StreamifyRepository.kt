package com.streamify.app.data

import com.streamify.app.downloads.AnimeDownloadEpisode
import com.streamify.app.downloads.verifyAnimeDownloadEpisode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class StreamifyRepository(private val store: LocalStore,
    private val scheduleLoader: (suspend (League, LocalDate) -> Schedule)? = null,
    private val liveLoader: (suspend (List<Game>, LocalDate, Boolean) -> List<Game>)? = null,
    private val fetch: suspend (String, String?) -> String = defaultRepositoryFetch) {
    private suspend fun request(url: String, bearer: String? = null) = fetch(url, bearer)
    private val sourceFetch: suspend (String) -> String = { url ->
        if (fetch === defaultRepositoryFetch) requestSportsSource(url) else request(url)
    }
    private val matchora = MatchoraProvider(sourceFetch)
    private val liveSports = SportsLiveEnricher()
    suspend fun media(id: Int, type: MediaType): Media = if (type == MediaType.ANIME) AnimeCatalog.details(id).media else Media.parse(tmdb("${type.path}/$id"), type)
        ?: error("Title details unavailable.")
    suspend fun catalog(path: String, type: MediaType? = null, page: Int = 1, query: String = "", params: Map<String, String> = emptyMap(),
        visibility: CatalogVisibility = if (path.startsWith("search/")) CatalogVisibility.ALL else CatalogVisibility.RELEASED): MediaPage {
        val today = LocalDate.now()
        val releaseParams = if (path.startsWith("discover/") && type != null) catalogReleaseParameters(type, visibility, today) else emptyMap()
        return visibleCatalogPage(page, visibility, today) { cursor ->
            val json = tmdb(path, releaseParams + params + mapOf("page" to cursor.toString(), "query" to query))
            MediaPage(json.optJSONArray("results").objects().mapNotNull { Media.parse(it, type) },
                json.optInt("page", cursor), json.optInt("total_pages", 1).coerceIn(1, 500))
        }
    }

    suspend fun details(media: Media): Details {
        if (media.type == MediaType.ANIME) return AnimeCatalog.details(media.id)
        val json = tmdb("${media.type.path}/${media.id}", mapOf("append_to_response" to "credits,recommendations,videos"))
        val runtime = json.optInt("runtime").takeIf { it > 0 }?.let { "$it min" } ?: ""
        return Details(Media.parse(json, media.type) ?: media,
            json.optJSONArray("genres").objects().joinToString(" · ") { it.text("name") }, runtime,
            json.optJSONArray("seasons").objects().filter { it.optInt("season_number") > 0 }.map {
                Season(it.optInt("season_number"), it.text("name"), it.optInt("episode_count"))
            }, json.optJSONObject("credits")?.optJSONArray("cast").objects().take(15).map {
                Credit(it.text("name"), it.text("character"), it.text("profile_path"), it.optInt("id"))
            }, json.optJSONObject("recommendations")?.optJSONArray("results").objects().mapNotNull { Media.parse(it, media.type) }.filter { it.releasedForBrowsing() },
            json.optJSONObject("videos")?.optJSONArray("results").objects()
                .firstOrNull { it.text("site") == "YouTube" && it.text("type") == "Trailer" }
                ?.text("key")?.takeIf { Regex("[A-Za-z0-9_-]+").matches(it) }?.let { "https://www.youtube.com/watch?v=$it" })
    }

    internal suspend fun catalogTrailer(media: Media): String? {
        if (media.type == MediaType.ANIME) return AnimeCatalog.details(media.id).trailer
        val videos = tmdb("${media.type.path}/${media.id}/videos").optJSONArray("results").objects()
        return videos.asSequence()
            .filter { it.text("site") == "YouTube" && it.text("type") == "Trailer" }
            .sortedByDescending { it.optBoolean("official") }
            .map { it.text("key") }
            .firstOrNull { Regex("[A-Za-z0-9_-]{11}").matches(it) }
            ?.let { "https://www.youtube.com/watch?v=$it" }
    }

    suspend fun episodes(id: Int, season: Int, type: MediaType = MediaType.TV): List<Episode> = if (type == MediaType.ANIME) AnimeCatalog.episodes(id) else tmdb("tv/$id/season/$season")
        .optJSONArray("episodes").objects().map {
            Episode(it.optInt("episode_number"), it.text("name"), it.text("overview"), it.text("still_path"), it.text("air_date"), it.optInt("runtime", 0))
        }

    internal suspend fun animeDownload(id: Int, season: Int, episode: Int): AnimeDownloadEpisode? =
        verifyAnimeDownloadEpisode(id, season, episode, loadMapping = { aniListID ->
            val address = "https://api.ani.zip/mappings?anilist_id=$aniListID"
            try {
                val json = if (fetch === defaultRepositoryFetch) {
                    com.streamify.app.data.request(address, openConnection = ::directCatalogConnection, maximumBytes = 8 * 1024 * 1024)
                } else request(address)
                JSONObject(json)
            } catch (error: HttpStatusException) {
                if (error.status == 404) null else throw error
            }
        }, tmdb = { path, params -> tmdb(path, params, followRedirects = false) })

    suspend fun genres(type: MediaType): List<Genre> = if (type == MediaType.ANIME) emptyList() else tmdb("genre/${type.path}/list").optJSONArray("genres").objects().map { Genre(it.optInt("id"), it.text("name")) }

    suspend fun providerLogoPaths(type: MediaType): Map<Int, String> {
        if (type == MediaType.ANIME) return emptyMap()
        return tmdb("watch/providers/${type.path}", mapOf("watch_region" to "US"))
            .optJSONArray("results").objects().mapNotNull { provider ->
                val id = provider.optInt("provider_id")
                val path = provider.text("logo_path")
                if (id > 0 && path.startsWith('/')) id to path else null
            }.toMap()
    }

    suspend fun collection(id: Int): CollectionDetails {
        val json = tmdb("collection/$id")
        val base = json.optJSONArray("parts").objects().mapNotNull { Media.parse(it, MediaType.MOVIE) }
        val seen = base.map { it.key }.toMutableSet()
        val includes = store.collections.firstOrNull { it.id == id }?.includes.orEmpty().filter { seen.add(it.key) }
        val additional = coroutineScope {
            includes.map { reference -> async {
                try { Media.parse(tmdb("${reference.type.path}/${reference.id}"), reference.type)?.takeIf { it.id == reference.id } }
                catch (error: Exception) { coroutineContext.ensureActive(); null }
            } }.awaitAll().filterNotNull()
        }
        return CollectionDetails(json.text("overview"), mergeCollectionTitles(base, additional).filter { it.releasedForBrowsing() }, includes.size - additional.size)
    }

    suspend fun person(id: Int): Person {
        val json = tmdb("person/$id", mapOf("append_to_response" to "combined_credits"))
        return Person(json.text("name"), json.text("profile_path"), json.text("biography"), json.text("birthday"), json.text("place_of_birth"),
            json.optJSONObject("combined_credits")?.optJSONArray("cast").objects().mapNotNull { Media.parse(it) }.filter { it.releasedForBrowsing() }.distinctBy { it.key }.sortedByDescending { it.rating })
    }

    internal suspend fun seriesImdbId(id: Int): String? {
        val external = tmdb("tv/$id/external_ids", followRedirects = false)
        return external.optString("imdb_id").takeIf { external.opt("id") == id && it.matches(Regex("tt[0-9]{7,8}")) }
    }

    private suspend fun tmdb(path: String, params: Map<String, String> = emptyMap(), followRedirects: Boolean = true): JSONObject {
        val (key, bearer) = tmdbRequestCredential(store.tmdbKey)
        check(key.isNotBlank()) { "Add your TMDB API key in Settings to browse movies and series." }
        val query = (params.filterValues { it.isNotBlank() } + mapOf("language" to "en-US", "include_adult" to "false") +
            if (bearer) emptyMap() else mapOf("api_key" to key))
            .entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
        return try {
            val address = "https://api.themoviedb.org/3/$path?$query"
            val token = key.takeIf { bearer }
            val json = if (!followRedirects && fetch === defaultRepositoryFetch) {
                com.streamify.app.data.request(address, token, openConnection = ::directCatalogConnection, maximumBytes = 256 * 1024)
            } else request(address, token)
            JSONObject(json)
        } catch (error: Exception) {
            coroutineContext.ensureActive()
            if (error is HttpStatusException || error is kotlinx.coroutines.CancellationException) throw error
            throw java.io.IOException("The catalog is unavailable. Please retry.")
        }
    }

    private fun directCatalogConnection(address: String): HttpURLConnection =
        (URL(address).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false }

    suspend fun schedule(league: League, date: LocalDate): Schedule = withContext(Dispatchers.Default) {
        // JSON/HTML parsing and tennis merging can be substantial even after the
        // network suspends. Keep the whole schedule pipeline off the UI thread.
        scheduleLoader?.invoke(league, date) ?: if (league == League.TENNIS) TennisSchedules.schedule(date) else loadSportsSchedule(league, date, store.apiBase)
    }

    suspend fun enrichLiveGames(games: List<Game>, day: LocalDate, refresh: Boolean = false): List<Game> = withContext(Dispatchers.Default) {
        liveLoader?.invoke(games, day, refresh) ?: liveSports.enrich(games, day, refresh)
    }

    suspend fun streams(game: Game): List<Stream> = withContext(Dispatchers.Default) {
        val current = sportsFinishObserver.latest(game)
        if (!current.canWatch()) return@withContext emptyList()
        val resolved = try {
            if (current.league == League.CFL) CflData.streams(current, fetch = { address -> request(address) })
            else loadSportsProviderStreams(current, fetch = sourceFetch, matchora = matchora)
        } catch (failure: Exception) {
            coroutineContext.ensureActive()
            val known = recentSportsSources.postgame(sportsFinishObserver.latest(current), Instant.now())
            if (known.isNotEmpty()) return@withContext known
            throw failure
        }
        val now = Instant.now()
        val latest = sportsFinishObserver.latest(current)
        if (!latest.canWatch(now)) return@withContext emptyList()
        if (resolved.isEmpty()) return@withContext recentSportsSources.postgame(latest, now)
        recentSportsSources.remember(latest, resolved, now)
        resolved
    }
}

internal fun tmdbRequestCredential(raw: String): Pair<String, Boolean> {
    val value = raw.trim()
    val prefixed = value.startsWith("Bearer ", ignoreCase = true)
    val key = if (prefixed) value.substring(7).trimStart() else value
    return key to (prefixed || key.startsWith("eyJ"))
}

internal suspend fun request(url: String, bearer: String? = null,
    openConnection: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection },
    maximumBytes: Int? = null, readTimeoutMs: Int = 15_000): String = withContext(Dispatchers.IO) {
    require(httpsUrl(url)) { "Only HTTPS connections are supported." }
    val connection = openConnection(url)
    suspendCancellableCoroutine { continuation ->
      continuation.invokeOnCancellation {
        // A cancelled league must release its socket/permit immediately. Abort
        // off-thread: some Android HTTP implementations block during disconnect.
        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { runCatching { connection.disconnect() } })
      }
      try {
        if (!continuation.isActive) return@suspendCancellableCoroutine
        connection.connectTimeout = 12_000
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "Streamify-Android/1.0")
        bearer?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        val status = connection.responseCode
        if (status !in 200..299) throw HttpStatusException(status,
            when (status) { 401, 403 -> "Access was denied. Check your API key or try another source."
                429 -> "Too many requests. Please wait a moment and retry."
                else -> "The service is unavailable (HTTP $status). Please retry." })
        val result = if (maximumBytes == null) connection.inputStream.bufferedReader().use { it.readText() }
            else connection.inputStream.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (continuation.isActive) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(count <= maximumBytes - bytes.size()) { "The catalog response was too large." }
                    bytes.write(buffer, 0, count)
                }
                bytes.toString(Charsets.UTF_8.name())
            }
        if (continuation.isActive) continuation.resume(result)
      } catch (failure: Exception) {
        if (continuation.isActive) continuation.resumeWithException(failure)
      } finally { runCatching { connection.disconnect() } }
    }
}

internal fun parseBackendGame(json: JSONObject, league: League): Game {
    fun team(key: String): Team {
        val t = json.getJSONObject(key)
        return Team(t.text("id"), t.text("name"), t.text("abbreviation"), t.text("logo"), t.text("score"), t.text("record"), t.text("nickname"),
            primaryColorHex = sportsTeamColor(t.text("color").ifBlank { t.text("primaryColorHex") }))
    }
    val broadcasts = json.optJSONArray("broadcasts")
    val home = team("homeTeam")
    val away = team("awayTeam")
    val live = json.optJSONObject("live")
    val situation = mergedSportsObjects(live, json.optJSONObject("situation"))
    return Game(json.text("id"), league, json.text("date"), json.text("state"), json.text("status"),
        home, away, json.optJSONObject("venue")?.text("name").orEmpty(),
        broadcasts?.let { (0 until it.length()).joinToString(" · ") { i -> it.optString(i) } }.orEmpty(), json.text("gameLink"),
        if (league == League.MLB && json.text("state") == "in") parseBaseball(live) else null,
        parseLiveSituation(situation, live, json.text("state"), league, home, away),
        endedAt = json.text("endedAt").takeIf(String::isNotBlank))
}

private val espnCollegeNetwork = Regex(
    """(?:espn[+23u]?|espnews|espn deportes|accnx?|acc network(?: extra)?|secn\+?|sec network\+?)""",
    RegexOption.IGNORE_CASE,
)

internal fun parseESPN(json: JSONObject, league: League, situationOverride: JSONObject? = null): Game? {
    val comp = json.optJSONArray("competitions")?.optJSONObject(0) ?: return null
    val competitors = comp.optJSONArray("competitors").objects()
    fun team(side: String): Team? {
        val entry = competitors.firstOrNull { it.text("homeAway") == side } ?: return null
        val t = entry.optJSONObject("team") ?: return null
        return Team(t.text("id"), t.text("displayName"), t.text("abbreviation"), t.text("logo").ifBlank { t.optJSONArray("logos")?.optJSONObject(0)?.text("href").orEmpty() }, entry.optJSONObject("score")?.text("displayValue") ?: entry.text("score"),
            entry.optJSONArray("records")?.optJSONObject(0)?.text("summary").orEmpty(), t.text("name"), espnStreamNames(t), sportsTeamColor(t.text("color")),
            rank = if (league.isCollege) boundedInt(entry.optJSONObject("curatedRank")?.opt("current"), 1..25) else null)
    }
    val status = comp.optJSONObject("status") ?: json.optJSONObject("status")
    val type = status?.optJSONObject("type")
    val state = type?.text("state") ?: "pre"
    val home = team("home")?.takeIf { it.id.isNotBlank() } ?: return null
    val away = team("away")?.takeIf { it.id.isNotBlank() } ?: return null
    val situation = mergedSportsObjects(comp.optJSONObject("situation"), json.optJSONObject("situation"), situationOverride)
    val possessing = competitors.filter { it.opt("possession") == true }
    if (league.sport in setOf("football", "basketball") && possessing.size == 1)
        situation.put("competitorPossessionTeamId", possessing.single().optJSONObject("team")?.text("id"))
    val eventId = json.text("id")
    val broadcasts = (comp.optJSONArray("broadcasts").objects() + comp.optJSONArray("geoBroadcasts").objects())
        .flatMap { entry ->
            val names = entry.optJSONArray("names")
            (0 until (names?.length() ?: 0)).mapNotNull { names?.opt(it) as? String } +
                entry.optJSONObject("media")?.text("shortName").orEmpty()
        }.map(String::trim).filter(String::isNotEmpty).distinct()
    val officialNetwork = broadcasts.firstOrNull(espnCollegeNetwork::matches)
    val broadcastLinks = if (league.isCollegeBasketball && officialNetwork != null && eventId.matches(Regex("[0-9]{1,32}"))) {
        listOf(SportsBroadcastLink(officialNetwork, "https://www.espn.com/watch/player/_/eventCalendarId/$eventId"))
    } else emptyList()
    return Game(eventId, league, json.text("date").ifBlank { comp.text("date") }, state,
        sportsResultDetail(type), home,
        away, comp.optJSONObject("venue")?.text("fullName").orEmpty(),
        broadcasts.joinToString(" · "),
        json.optJSONArray("links")?.optJSONObject(0)?.text("href").orEmpty(),
        if (league == League.MLB && state == "in") parseBaseball(situation, espn = true, status = status) else null,
        parseLiveSituation(situation, status, state, league, home, away),
        broadcastLinks = broadcastLinks,
        endedAt = json.text("endedAt").takeIf(String::isNotBlank)).withCompetitionEnd(comp, status)
}

internal class HttpStatusException(val status: Int, message: String) : java.io.IOException(message)
