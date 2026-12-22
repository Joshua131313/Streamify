package com.streamify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import org.json.JSONException
import org.jsoup.Jsoup
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.text.Normalizer
import java.time.LocalDate
import java.time.Instant
import java.time.LocalTime
import java.time.Month
import java.time.ZoneOffset
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

internal const val STREAMFREE_CATALOG = "https://streamfree.top/api/v1/streams"
internal const val DADDYLIVE_SCHEDULE = "https://thedaddy.pk/"
private const val PROVIDER_TIMEOUT_MS = 6_000L
private const val COLLEGE_STREAM_TIMEOUT_MS = 25_000L

/** Identity lets injected repository transports keep owning every test request. */
internal val defaultRepositoryFetch: suspend (String, String?) -> String = { url, bearer -> request(url, bearer) }
private data class SportsProviderOutcome(val streams: List<Stream>, val failure: Exception? = null)
private val rockyLeagues = setOf(League.NBA, League.WNBA, League.NHL, League.NFL, League.MLB)
private val rockyEmbed = Regex("https://rockyvideo\\.st/fetch/rocky\\.php\\?hd=[1-9][0-9]*")
private val rockyEndpoint = Regex("https://streamify\\.watch/api/streams\\?league=(?:nba|wnba|nhl|nfl|mlb)&gameId=[0-9]{1,15}&provider=rocky")
private val onDemandEmbed = Regex("https://ondemand\\.st/embed/\\?id=[A-Za-z0-9][A-Za-z0-9_-]{0,79}")
private val onDemandEndpoint = Regex("https://streamify\\.watch/api/streams\\?league=(?:nba|wnba|nhl|nfl|mlb|college-football)&gameId=[0-9]{1,15}&provider=ondemand")
private val embedSportexLeagues = setOf(League.NBA, League.NFL, League.NHL, League.NCAAF)
private val embedSportexEndpoint = Regex("https://streamify\\.watch/api/streams\\?league=(?:nba|nfl|nhl|college-football)&gameId=[0-9]{1,15}&provider=esportex")
private val embedSportexPlayer = Regex("https://streams\\.esportex\\.site/playb#[A-Za-z0-9+/]{4,300}={0,2}")

private suspend fun loadRockyStreams(game: Game, fetch: suspend (String) -> String): List<Stream> {
    if (!game.id.matches(Regex("[0-9]{1,15}"))) return emptyList()
    val address = "https://streamify.watch/api/streams?league=${game.league.espnSlug}&gameId=${game.id}&provider=rocky"
    val raw = fetch(address)
    coroutineContext.ensureActive()
    return collegeStreamSources(raw, fallbackLabel = "RockyLive").filter { rockyEmbed.matches(it.url) }
}

private suspend fun loadOnDemandStreams(game: Game, fetch: suspend (String) -> String): List<Stream> {
    val address = "https://streamify.watch/api/streams?league=${game.league.espnSlug}&gameId=${game.id}&provider=ondemand"
    if (!onDemandEndpoint.matches(address)) return emptyList()
    val raw = fetch(address)
    coroutineContext.ensureActive()
    return collegeStreamSources(raw, fallbackLabel = "OnDemand").filter { onDemandEmbed.matches(it.url) }
}

private suspend fun loadEmbedSportexStreams(game: Game, fetch: suspend (String) -> String): List<Stream> {
    val address = "https://streamify.watch/api/streams?league=${game.league.espnSlug}&gameId=${game.id}&provider=esportex"
    if (!embedSportexEndpoint.matches(address)) return emptyList()
    val raw = fetch(address)
    coroutineContext.ensureActive()
    return collegeStreamSources(raw, fallbackLabel = "EmbedSportex").filter { embedSportexPlayer.matches(it.url) }
}

/** One failed provider cannot erase another provider's published game sources. */
internal suspend fun loadSportsProviderStreams(game: Game, fetch: suspend (String) -> String,
    timeoutMillis: Long? = null,
    matchora: MatchoraProvider = MatchoraProvider(fetch), officialTimeoutMillis: Long = 14_000L): List<Stream> = coroutineScope {
    if (!game.canWatch()) return@coroutineScope emptyList()
    val college = if (game.league.isCollegeBasketball) listOf<suspend () -> List<Stream>>(
        { loadOfficialCollegeStreams(game, fetch) },
        { loadCollegeStreamSources(game, fetch) }
    ) else emptyList()
    val onDemand = if (!game.league.isCollegeBasketball && game.state != "post") {
        listOf<suspend () -> List<Stream>>({ loadOnDemandStreams(game, fetch) })
    } else emptyList()
    val embedSportex = if (game.league in embedSportexLeagues && game.state in setOf("pre", "in")) {
        listOf<suspend () -> List<Stream>>({ loadEmbedSportexStreams(game, fetch) })
    } else emptyList()
    val loaders: List<suspend () -> List<Stream>> = college + listOf<suspend () -> List<Stream>>(
        { loadTimStreams(game, fetch = fetch) },
        { matchora.streams(game) },
        { loadStreamFreeStreams(game, fetch) },
        { loadDaddyLiveStreams(game, fetch) }
    ) + (if (game.league == League.NCAAF) {
        listOf<suspend () -> List<Stream>>({ loadFoxTrendStreams(game, fetch) })
    } else if (game.league in rockyLeagues && game.state != "post") {
        listOf<suspend () -> List<Stream>>({ loadRockyStreams(game, fetch) })
    } else emptyList()) + onDemand + embedSportex
    val outcomes = loaders.mapIndexed { index, load -> async {
        // The first-party college endpoints aggregate providers and get their
        // own bounded budget. Caller overrides still apply to every source.
        val budget = timeoutMillis ?: when {
            index >= college.size -> PROVIDER_TIMEOUT_MS
            index == 0 -> officialTimeoutMillis
            else -> COLLEGE_STREAM_TIMEOUT_MS
        }
        withTimeoutOrNull(budget) {
            try { SportsProviderOutcome(load()) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { coroutineContext.ensureActive(); SportsProviderOutcome(emptyList(), error) }
        } ?: SportsProviderOutcome(emptyList(), TimStreamsException("The stream provider took too long to respond. Please retry."))
    } }.awaitAll()
    val streams = outcomes.flatMap { it.streams }.filter { httpsUrl(it.url) }.distinctBy { it.url }
    if (streams.isNotEmpty() || outcomes.any { it.failure == null }) streams
    else throw outcomes.first().failure ?: TimStreamsException("The stream providers are currently unavailable. Please retry.")
}

internal suspend fun loadStreamFreeStreams(game: Game, fetch: suspend (String) -> String): List<Stream> {
    val catalog = sportsProviderObject(fetch(STREAMFREE_CATALOG))
    coroutineContext.ensureActive()
    val entries = catalog.optJSONArray("streams")
        ?: throw TimStreamsException("The stream provider returned an unreadable response. Please retry.")
    val matches = entries.objects().filter { streamFreeEventMatches(it, game) }
    // A key is a provider-published identity, never a slug guessed from teams.
    val selected = matches.minByOrNull { abs(it.optLong("match_timestamp") - (parseTimestamp(game.date)?.epochSecond ?: 0)) }
        ?: return emptyList()
    val key = selected.text("stream_key")
    // The catalog publishes the main player independently of the optional
    // sources response. Retain it when that endpoint is empty or unavailable.
    val published = buildList {
        streamFreePlayerURL(selected.text("iframe"), game.league.sport, key)?.let(::add)
        selected.optJSONArray("additional_sources")?.objects()?.forEach { source ->
            if (source.opt("live") == true) {
                streamFreePlayerURL(source.text("url"), game.league.sport, key)?.let(::add)
            }
        }
    }
    val refreshed = try {
        val response = sportsProviderObject(fetch("https://streamfree.top/api/v1/sources/$key"))
        coroutineContext.ensureActive()
        // A different fixture must never contribute players to this one.
        if (response.text("stream_key") != key) emptyList() else {
            val sources = response.optJSONArray("sources")
                ?: throw TimStreamsException("The stream provider returned an unreadable response. Please retry.")
            (0 until sources.length()).mapNotNull { index ->
                val original = when (val source = sources.opt(index)) {
                    is String -> source
                    is JSONObject -> if (source.opt("live") == false) null else source.opt("url") as? String
                    else -> null
                } ?: return@mapNotNull null
                streamFreePlayerURL(original, game.league.sport, key)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        coroutineContext.ensureActive()
        if (published.isEmpty()) throw error
        emptyList()
    }
    return (published + refreshed).distinct().map { url ->
        val suffix = URI(url).path.substringAfterLast('/').removePrefix(key).lowercase(Locale.ROOT)
        val server = suffix.lastOrNull()?.digitToIntOrNull()?.takeIf { it in 2..5 } ?: 1
        val quality = if (server == 1) suffix else suffix.dropLast(1)
        Stream("StreamFree${if (quality.isEmpty()) "" else " · $quality"} · Source $server", url)
    }
}

/** API pages can return HTTP 200 with maintenance/challenge HTML. Never expose
 * the JSON parser's implementation details or treat that as an empty catalog. */
internal fun sportsProviderObject(raw: String): JSONObject = try { JSONObject(raw.trimStart('\uFEFF')) }
catch (_: JSONException) {
    throw TimStreamsException("The stream provider returned an unreadable response. Please retry or choose another source.")
}

internal fun streamFreeEventMatches(item: JSONObject, game: Game, now: Instant = Instant.now()): Boolean {
    if (!safeProviderKey(item.text("stream_key")) || !providerLeagueMatches(item.text("league"), game.league) ||
        item.text("category") != game.league.sport || item.opt("is_external") != false) return false
    val start = parseTimestamp(game.date)?.epochSecond ?: return false
    val seconds = (item.opt("match_timestamp") as? Number)?.toDouble() ?: return false
    if (!seconds.isFinite() || seconds <= 0 || seconds >= 10_000_000_000) return false
    val published = seconds.toLong()
    if (published <= 0 || abs(published - start) > 4 * 60 * 60 || abs(published - now.epochSecond) > 18 * 60 * 60) return false
    val sides = item.text("name").split(Regex("(?i)\\s+(?:vs\\.?|v\\.?|at|versus)\\s+|\\s*@\\s*"))
    if (sides.size != 2 || !providerTeamsMatch(sides[0], sides[1], game)) return false
    if (item.has("team1") || item.has("team2")) return providerTeamsMatch(item.optJSONObject("team1")?.text("name").orEmpty(),
        item.optJSONObject("team2")?.text("name").orEmpty(), game)
    return true
}

/** Mirrors the normal first-party player's published pathname resolution rule. */
internal fun streamFreePlayerURL(published: String, category: String, key: String): String? {
    if (!httpsUrl(published) || !safeProviderKey(key)) return null
    val uri = runCatching { URI(published) }.getOrNull() ?: return null
    if (uri.host?.lowercase(Locale.ROOT) !in setOf("strmfree.st", "streamfree.top") || uri.port !in listOf(-1, 443)) return null
    val prefix = "/embed/$category/$key"
    val path = uri.rawPath.orEmpty()
    if (!path.startsWith(prefix) || !path.removePrefix(prefix).matches(Regex("(?i)(?:[0-9]{3,4}p|4k)?[2-5]?"))) return null
    return "https://streamfree.top$path"
}

internal suspend fun loadDaddyLiveStreams(game: Game, fetch: suspend (String) -> String): List<Stream> = coroutineScope {
    val channels = daddyLiveWatchChannels(fetch(DADDYLIVE_SCHEDULE), game).take(12)
    val permits = Semaphore(4)
    channels.map { channel -> async {
        permits.withPermit {
            try { daddyLiveEmbedURL(fetch(channel.url), channel.url)?.let { channel.copy(url = it) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { coroutineContext.ensureActive(); null }
        }
    } }.awaitAll().filterNotNull().distinctBy { it.url }
}

/** Only a watch page's actual advertised player address becomes a source. */
internal fun daddyLiveEmbedURL(html: String, watchURL: String): String? {
    val document = Jsoup.parse(html, watchURL)
    val direct = document.selectFirst("iframe#playerFrame[src]")?.attr("src")
    val exported = document.selectFirst("textarea#embedCode")?.text()?.let { Jsoup.parse(it).selectFirst("iframe[src]")?.attr("src") }
    return listOfNotNull(direct, exported).firstNotNullOfOrNull { src ->
        runCatching { URI(watchURL).resolve(src).toString() }.getOrNull()?.takeIf(::httpsUrl)
    }
}

/** Reads the visible public schedule only, without API keys or protected APIs. */
internal fun daddyLiveWatchChannels(html: String, game: Game, now: Instant = Instant.now()): List<Stream> {
    val start = parseTimestamp(game.date) ?: return emptyList()
    val page = Jsoup.parse(html, DADDYLIVE_SCHEDULE)
    val candidates = mutableListOf<Pair<Long, List<Stream>>>()
    for (day in page.select(".schedule__day")) {
        val heading = day.selectFirst(".schedule__dayTitle")?.text().orEmpty()
        val date = daddyScheduleDate(heading) ?: continue
        for (event in day.select(".schedule__event")) {
            val title = event.selectFirst(".schedule__eventTitle")?.text().orEmpty()
            val titleParts = Regex("(?i)\\b(WNBA|NBA|NFL|CFL|Canadian\\s+Football\\s+League|NHL|MLB|NCAAF|CFB|NCAAM|NCAAW|NCAAB\\s+W|NCAAB|NCAAMB|NCAAWB|CBB|WNCAAB|WCBB|NCAA\\s+(?:Football|FBS|FCS)|College\\s+Football|NCAA\\s+(?:(?:Men['’]?s|Women['’]?s)\\s+)?Basketball|(?:Men['’]?s|Women['’]?s)\\s+College\\s+Basketball|College\\s+Basketball)\\s*:\\s*(.+)")
                .find(title) ?: continue
            if (!providerLeagueMatches(titleParts.groupValues[1], game.league)) continue
            val teams = titleParts.groupValues[2].split(Regex("(?i)\\s+(?:vs\\.?|v\\.?|at|versus)\\s+|\\s*@\\s*"))
            if (teams.size != 2 || !providerTeamsMatch(teams[0], teams[1], game)) continue
            val rawTime = event.selectFirst(".schedule__time")?.let { it.attr("data-time").ifBlank { it.text() } }.orEmpty()
            val clock = Regex("^([01]?[0-9]|2[0-3]):([0-5][0-9])$").matchEntire(rawTime.trim()) ?: continue
            val time = LocalTime.of(clock.groupValues[1].toInt(), clock.groupValues[2].toInt())
            // The published UK day groups late-night games with the previous
            // evening. Match that day or its following UTC midnight explicitly.
            val differences = listOf(date, date.plusDays(1)).mapNotNull {
                val published = it.atTime(time).toEpochSecond(ZoneOffset.UTC)
                abs(published - start.epochSecond).takeIf { difference -> difference <= 4 * 60 * 60 && abs(published - now.epochSecond) <= 18 * 60 * 60 }
            }
            val difference = differences.minOrNull() ?: continue
            val channels = mutableListOf<Stream>()
            for (channel in event.select(".schedule__channels a[href]")) {
                val advertised = runCatching { URI(DADDYLIVE_SCHEDULE).resolve(channel.attr("href").trim()).toString() }.getOrNull() ?: continue
                val uri = runCatching { URI(advertised) }.getOrNull() ?: continue
                if (!httpsUrl(advertised) || uri.host != "thedaddy.pk" || uri.port !in listOf(-1, 443) ||
                    uri.rawPath != "/watch.php" || !uri.rawQuery.orEmpty().matches(Regex("id=[0-9]{1,10}")) || uri.rawFragment != null) continue
                val name = channel.text().trim().ifBlank { "Channel" }
                channels += Stream("DaddyLive · $name", advertised)
            }
            if (channels.isNotEmpty()) candidates += difference to channels
        }
    }
    val closest = candidates.minOfOrNull { it.first } ?: return emptyList()
    return candidates.filter { it.first <= closest + 60 }.flatMap { it.second }.distinctBy { it.url }
}

private fun daddyScheduleDate(heading: String): LocalDate? {
    val parts = Regex("(?i)\\b([0-9]{1,2})(?:st|nd|rd|th)?\\s+([a-z]{3,9})\\s+(20[0-9]{2})\\b").find(heading) ?: return null
    val month = Month.entries.firstOrNull { value -> listOf(TextStyle.FULL, TextStyle.SHORT)
        .any { value.getDisplayName(it, Locale.ENGLISH).equals(parts.groupValues[2], ignoreCase = true) } } ?: return null
    return runCatching { LocalDate.of(parts.groupValues[3].toInt(), month, parts.groupValues[1].toInt()) }.getOrNull()
}

private fun safeProviderKey(value: String) = value.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,199}"))
internal fun providerLeagueMatches(published: String, league: League, sport: String? = null): Boolean {
    val value = published.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]"), "")
    if (league.isCollegeBasketball && !sport.isNullOrBlank() &&
        sport.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]"), "") != "BASKETBALL") return false
    // Matchora uses this label for multiple NCAA sports. Require its explicit
    // football classification before treating the abbreviated league as CFB.
    if (league == League.NCAAF && value == "NCAADIVISION1")
        return sport?.uppercase(Locale.ROOT)?.replace(Regex("[^A-Z0-9]"), "") == "AMERICANFOOTBALL"
    val aliases = when (league) {
        League.NFL -> setOf("NFL", "NATIONALFOOTBALLLEAGUE")
        League.CFL -> setOf("CFL", "CANADIANFOOTBALLLEAGUE")
        League.NBA -> setOf("NBA", "NATIONALBASKETBALLASSOCIATION")
        League.WNBA -> setOf("WNBA", "WOMENSNATIONALBASKETBALLASSOCIATION")
        League.NHL -> setOf("NHL", "NATIONALHOCKEYLEAGUE", "NHLICEHOCKEY")
        League.MLB -> setOf("MLB", "MAJORLEAGUEBASEBALL")
        League.NCAAF -> setOf("NCAAF", "CFB", "NCAAFOOTBALL", "COLLEGEFOOTBALL", "NCAAFBS", "NCAAFCS", "NCAADIVISION1FOOTBALL")
        League.NCAAM -> setOf("NCAAM", "NCAAB", "NCAAMB", "CBB", "NCAAMENSBASKETBALL", "NCAAMENBASKETBALL", "MENSNCAABASKETBALL", "NCAABASKETBALLMEN", "MENSCOLLEGEBASKETBALL", "NCAABASKETBALL", "COLLEGEBASKETBALL")
        League.NCAAW -> setOf("NCAAW", "NCAAWB", "WNCAAB", "NCAABW", "WCBB", "NCAAWOMENSBASKETBALL", "NCAAWOMENBASKETBALL", "WOMENSNCAABASKETBALL", "NCAABASKETBALLWOMEN", "WOMENSCOLLEGEBASKETBALL")
        League.TENNIS -> setOf("TENNIS", "ATP", "WTA", "CHALLENGER", "ATPCHALLENGER", "WTACHALLENGER")
    }
    return value in aliases
}
internal fun providerTeamsMatch(first: String, second: String, game: Game): Boolean {
    val minimumLength = if (game.league.isCollege) 1 else 4
    fun normalized(name: String): String {
        // A formal college prefix is optional only at the start. Keep State,
        // Tech and every other school distinction in both titles and aliases.
        val unranked = if (game.league.isCollege) name.replaceFirst(
            Regex("(?i)^\\s*(?:(?:No\\.?|#)\\s*(?:[1-9]|1[0-9]|2[0-5])|\\((?:[1-9]|1[0-9]|2[0-5])\\))\\s+"), "") else name
        val school = if (game.league.isCollege) unranked.replaceFirst(Regex("(?i)^\\s*university\\s+of\\s+"), "") else unranked
        val value = normalizeTeam(Normalizer.normalize(school, Normalizer.Form.NFD).replace(Regex("\\p{M}"), ""))
        return if (game.league == League.NCAAF && value == "cssacramento") "sacramentostate" else value
    }
    fun identities(team: Team): Set<String> {
        val full = normalized(team.name)
        return (listOf(team.name) + team.streamNames).map(::normalized)
            .filter { it.length >= minimumLength && (game.league.isCollege || it == full || full.endsWith(it)) }.toSet()
    }
    fun names(value: String): Set<String> {
        val name = normalized(value)
        return if ((game.league == League.WNBA || game.league == League.NCAAW) && name.endsWith("w")) setOf(name, name.dropLast(1)) else setOf(name)
    }
    val a = names(first); val b = names(second)
    if (a.any { it.length < minimumLength } || b.any { it.length < minimumLength } || a.intersect(b).isNotEmpty()) return false
    val home = identities(game.home); val away = identities(game.away)
    return (a.intersect(home).isNotEmpty() && b.intersect(away).isNotEmpty()) ||
        (a.intersect(away).isNotEmpty() && b.intersect(home).isNotEmpty())
}

private val sourceThreadID = AtomicInteger()
// Queue short provider bursts instead of dropping discoveries while DaddyLive
// resolves several watch pages. Every queued request retains its caller deadline.
private val sourceExecutor = ThreadPoolExecutor(6, 6, 30, TimeUnit.SECONDS, ArrayBlockingQueue(64),
    { runnable -> Thread(runnable, "streamify-source-${sourceThreadID.incrementAndGet()}").apply { isDaemon = true } },
    ThreadPoolExecutor.AbortPolicy()).apply { allowCoreThreadTimeOut(true) }

/** Source-only transport: cancelling the six-second provider budget disconnects
 * its active socket; browsing/catalog requests retain their existing timeouts. */
internal class SportsSourceHTTPException(val status: Int, val responseBody: String = "") :
    IOException("The stream provider is unavailable (HTTP $status).")

internal suspend fun requestSportsSource(url: String, maxBytes: Int = 4 * 1024 * 1024,
    openConnection: (String) -> HttpURLConnection = { URL(it).openConnection() as HttpURLConnection }): String = suspendCancellableCoroutine { continuation ->
    if (!httpsUrl(url)) { continuation.resumeWithException(IOException("Only HTTPS connections are supported.")); return@suspendCancellableCoroutine }
    val active = AtomicReference<HttpURLConnection?>()
    val future = try { sourceExecutor.submit {
        try {
            val connection = openConnection(url)
            active.set(connection)
            if (!continuation.isActive) return@submit
            val directEndpoint = connection.url.toString() == url
            val sharedCollege = directEndpoint && collegeStreamRequest(url)
            val official = directEndpoint && officialCollegeRequest(url)
            val selectedProvider = directEndpoint && (rockyEndpoint.matches(url) || onDemandEndpoint.matches(url) || embedSportexEndpoint.matches(url))
            connection.connectTimeout = 3_500
            connection.readTimeout = when { sharedCollege -> 24_000; official -> 13_000; selectedProvider -> 5_000; else -> 3_500 }
            // Keep the extended budget on the exact first-party endpoints.
            if (sharedCollege || official || selectedProvider) connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json, text/html;q=0.9")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("User-Agent", "Streamify-Android/1.0")
            val status = connection.responseCode
            if (!httpsUrl(connection.url.toString())) throw IOException("Only HTTPS connections are supported.")
            if (status !in 200..299) {
                val body = if (connection.url.host.equals("matchora.to", true) &&
                    connection.url.path.matches(Regex("/api/v1/events/es[0-9]{1,18}"))) {
                    connection.errorStream?.use { input ->
                        val bytes = ByteArray(8192); var count = 0
                        while (count < bytes.size && continuation.isActive) {
                            val read = input.read(bytes, count, bytes.size - count)
                            if (read <= 0) break
                            count += read
                        }
                        String(bytes, 0, count, Charsets.UTF_8)
                    }.orEmpty()
                } else ""
                throw SportsSourceHTTPException(status, body)
            }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16_384)
                while (continuation.isActive) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > maxBytes.coerceIn(1, 4 * 1024 * 1024)) throw IOException("The stream provider response is too large.")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            if (continuation.isActive) continuation.resume(bytes.toString(Charsets.UTF_8))
        } catch (error: Exception) {
            if (continuation.isActive) continuation.resumeWithException(error)
        } finally { active.getAndSet(null)?.disconnect() }
    } } catch (error: Exception) {
        continuation.resumeWithException(IOException("Stream connections are busy. Please retry.", error))
        return@suspendCancellableCoroutine
    }
    continuation.invokeOnCancellation {
        future.cancel(true)
        (future as? Runnable)?.let { sourceExecutor.remove(it) }
        active.getAndSet(null)?.disconnect()
    }
}
