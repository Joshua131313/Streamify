package com.streamify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

private val tennisRequests = Semaphore(3)
private suspend fun fetchTennisSchedule(url: String): String = requestSportsSource(url, maxBytes = 4 * 1024 * 1024)

internal fun tennisScoreboardURL(tour: String, date: LocalDate): String {
    require(tour in setOf("atp", "wta"))
    return "https://site.api.espn.com/apis/site/v2/sports/tennis/$tour/scoreboard?dates=${date.format(DateTimeFormatter.BASIC_ISO_DATE)}&limit=1000"
}

/** ESPN tennis events are tournaments. Individual matches live in groupings,
 * including separate singles, doubles and qualifying competitions. */
internal fun parseTennisScoreboard(json: JSONObject, tour: String): List<Game> {
    require(tour in setOf("atp", "wta"))
    return json.optJSONArray("events").objects().flatMap { tournament ->
        tournament.optJSONArray("groupings").objects().flatMap { grouping ->
            grouping.optJSONArray("competitions").objects().mapNotNull { match ->
                parseTennisCompetition(tournament, grouping, match, tour)
            }
        }
    }.distinctBy { it.key }
}

private fun parseTennisCompetition(tournament: JSONObject, grouping: JSONObject, match: JSONObject, tour: String): Game? {
    val id = match.text("id").takeIf { it.matches(Regex("[0-9]{1,18}")) } ?: return null
    val competitors = match.optJSONArray("competitors").objects()
    if (competitors.size != 2) return null
    val homeRaw = competitors.firstOrNull { it.text("homeAway") == "home" } ?: competitors[0]
    val awayRaw = competitors.firstOrNull { it.text("homeAway") == "away" } ?: competitors[1]
    if (homeRaw === awayRaw) return null
    fun player(raw: JSONObject): Team? {
        val athlete = raw.optJSONObject("athlete") ?: raw.optJSONObject("roster") ?: return null
        val name = athlete.text("displayName").trim().takeIf { it.isNotEmpty() } ?: return null
        val playerId = raw.text("id").takeIf { it.isNotBlank() } ?: return null
        val setScores = raw.optJSONArray("linescores").objects()
        val total = if (setScores.isEmpty()) "" else setScores.count { it.opt("winner") == true }.toString()
        val logo = athlete.optJSONObject("flag")?.text("href").orEmpty()
        val portrait = athlete.optJSONObject("headshot")?.text("href")?.takeIf(::httpsUrl)
        val members = raw.optJSONObject("roster")?.optJSONArray("athletes").objects().take(2).mapIndexedNotNull { index, member ->
            val memberName = member.text("displayName").takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            val identity = member.text("id").ifBlank { member.text("guid") }.ifBlank { "$playerId-$index" }
            TennisPlayerIdentity("$tour-$identity", memberName, member.optJSONObject("flag")?.text("href").orEmpty().takeIf(::httpsUrl).orEmpty(),
                member.optJSONObject("headshot")?.text("href")?.takeIf(::httpsUrl))
        }.distinctBy { it.id }
        return Team("$tour-$playerId", name, athlete.text("shortName").ifBlank { athlete.text("shortDisplayName") }.ifBlank { name },
            logo.takeIf(::httpsUrl).orEmpty(), total, raw.optJSONObject("curatedRank")?.optInt("current")?.takeIf { it > 0 }?.let { "Seed $it" }.orEmpty(),
            streamNames = listOf(name, athlete.text("fullName"), athlete.text("shortName"), athlete.text("shortDisplayName")).filter { it.isNotBlank() }.distinct(), portrait = portrait, tennisMembers = members)
    }
    val home = player(homeRaw) ?: return null
    val away = player(awayRaw) ?: return null
    val matchStatus = match.optJSONObject("status") ?: return null
    val status = matchStatus.optJSONObject("type") ?: return null
    val state = status.text("state").takeIf { it in setOf("pre", "in", "post") } ?: return null
    val start = match.text("date").ifBlank { match.text("startDate") }
    if (parseTimestamp(start) == null) return null
    fun sets(raw: JSONObject) = raw.optJSONArray("linescores").objects().map { line ->
        val number = (line.opt("value") as? Number)?.toDouble()
        if (number != null && number.isFinite() && number >= 0 && number <= 99) number.toInt().toString() else "—"
    }
    val winner = if (state == "post") competitors.singleOrNull { it.opt("winner") == true }?.let { "$tour-${it.text("id")}" } else null
    val tournamentName = tournament.text("name").ifBlank { "${tour.uppercase()} tournament" }
    val information = TennisMatchInfo(if (tour == "atp") TennisTour.ATP else TennisTour.WTA,
        "$tour-${tournament.text("id")}", tournamentName, match.optJSONObject("round")?.text("displayName").orEmpty(),
        grouping.optJSONObject("grouping")?.text("displayName").orEmpty(), homeSets = sets(homeRaw), awaySets = sets(awayRaw),
        serverId = if (state == "in") competitors.singleOrNull { it.opt("possession") == true }?.let { "$tour-${it.text("id")}" } else null,
        espnTour = tour, competitionId = id, winnerId = winner, timeKnown = match.opt("timeValid") == true, matchoraEventId = "es$id")
    val venue = match.optJSONObject("venue")
    val link = tournament.optJSONArray("links").objects().firstOrNull { httpsUrl(it.text("href")) }?.text("href").orEmpty()
    return Game("espn-$tour-$id", League.TENNIS, start, state,
        sportsResultDetail(status), home, away,
        listOf(venue?.text("fullName").orEmpty().ifBlank { tournament.optJSONObject("venue")?.text("displayName").orEmpty() }, venue?.text("court").orEmpty())
            .filter { it.isNotBlank() }.distinct().joinToString(" · "), "", link, tennis = information,
        endedAt = match.text("endedAt").takeIf(String::isNotBlank)).withCompetitionEnd(match, matchStatus)
}

internal suspend fun loadTennisSchedule(date: LocalDate, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    fetch: suspend (String) -> String = ::fetchTennisSchedule): Schedule = coroutineScope {
    val scoreJobs = listOf("atp", "wta").flatMap { tour -> (-1L..1L).map { offset -> async {
        try {
            val json = withTimeoutOrNull(8_000) {
                tennisRequests.withPermit { JSONObject(fetch(tennisScoreboardURL(tour, date.plusDays(offset)))) }
            } ?: throw IOException("The tennis schedule took too long to respond.")
            if (json.optJSONArray("events") == null) throw IOException("Tennis schedule is unavailable.")
            Result.success(parseTennisScoreboard(json, tour))
        } catch (error: Exception) { if (error is CancellationException) throw error; coroutineContext.ensureActive(); Result.failure<List<Game>>(error) }
    } } }
    val challengerJobs = (-1L..1L).map { offset -> async {
        try {
            // The published page includes its own current/previous table dates.
            val html = withTimeoutOrNull(8_000) {
                tennisRequests.withPermit { fetch(challengerScheduleURL(date.plusDays(offset))) }
            } ?: throw IOException("The Challenger schedule took too long to respond.")
            Result.success(parseChallengerSchedule(html))
        } catch (error: Exception) { if (error is CancellationException) throw error; coroutineContext.ensureActive(); Result.failure<List<Game>>(error) }
    } }
    val liveJobs = listOf(-1L, 1L, 0L).map { offset -> async {
        try {
            val url = "https://www.tennislive.net/${date.plusDays(offset)}/"
            val html = withTimeoutOrNull(10_000) {
                tennisRequests.withPermit { fetch(url) }
            } ?: throw IOException("Live tennis scores took too long to respond.")
            Result.success(TennisLiveFeed.parse(html))
        } catch (error: Exception) { if (error is CancellationException) throw error; coroutineContext.ensureActive(); Result.failure<List<Game>>(error) }
    } }
    val scheduled = scoreJobs.awaitAll() + challengerJobs.awaitAll()
    val live = liveJobs.awaitAll()
    val results = scheduled + live
    if (results.all { it.isFailure }) throw IOException("Tennis matches could not be loaded. Please retry.")
    val merged = TennisLiveFeed.merge(scheduled.flatMap { it.getOrDefault(emptyList()) }, live.flatMap { it.getOrDefault(emptyList()) })
    Schedule(merged.observeSportsFinishes(now).forSportsDay(date, now, zone), results.any { it.isFailure })
}

internal object TennisSchedules {
    private data class Entry(val loaded: Instant, val value: Schedule)
    private val cache = LinkedHashMap<Pair<LocalDate, ZoneId>, Entry>()
    fun cachedGames(): List<Game> {
        val games = synchronized(cache) { cache.values.flatMap { it.value.games } }
        val (liveFeed, scheduled) = games.partition { it.id.startsWith("tennislive-") }
        return TennisLiveFeed.merge(scheduled, liveFeed)
    }
    suspend fun schedule(date: LocalDate): Schedule {
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val key = date to zone
        synchronized(cache) { cache[key]?.takeIf { now.isBefore(it.loaded.plusSeconds(30)) } }?.let { return it.value }
        val result = loadTennisSchedule(date, now, zone)
        synchronized(cache) { cache[key] = Entry(now, result); while (cache.size > 20) cache.remove(cache.keys.first()) }
        return result
    }
    suspend fun refresh(game: Game): Game {
        val day = game.localDate ?: LocalDate.now()
        val matches = schedule(day).games
        val occurrence = game.tennis?.sourceOccurrence
        return matches.firstOrNull { candidate ->
            if (occurrence != null && game.id.startsWith("tennislive-")) candidate.tennis?.sourceOccurrence == occurrence
            else candidate.id == game.id
        }
            ?: matches.singleOrNull { candidate ->
                candidate.id.startsWith("tennislive-") != game.id.startsWith("tennislive-") &&
                    TennisLiveFeed.sameMatch(game, candidate)
            }
            ?: game
    }
}

internal object TennisPortraits {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = LinkedHashMap<String, Pair<Instant, Deferred<Map<String, String>>>>()
    suspend fun photos(game: Game): Map<String, String> {
        val task = synchronized(cache) {
            cache[game.key]?.takeIf { Instant.now().isBefore(it.first) }?.second ?: scope.async {
                try {
                    withTimeoutOrNull(6_000) {
                        listOf(game.away, game.home).flatMap { it.tennisPortraitSubjects }.distinctBy { it.id }.map { player -> async {
                            player.portrait?.takeIf(::httpsUrl)?.let { return@async player.id to it }
                            if (player.name.contains("/")) return@async null
                            try {
                                val raw = JSONObject(requestSportsSource("https://en.wikipedia.org/api/rest_v1/page/summary/${encode(player.name.replace(' ', '_'))}", maxBytes = 128 * 1024))
                                val photo = raw.optJSONObject("thumbnail")?.text("source").orEmpty()
                                if (raw.text("description").contains("tennis", true) && normalizeTeam(raw.text("title")) == normalizeTeam(player.name) &&
                                    httpsUrl(photo) && URI(photo).host in setOf("upload.wikimedia.org", "thumb.wikimedia.org")) player.id to photo else null
                            } catch (error: Exception) {
                                if (error is CancellationException) throw error
                                null
                            }
                        } }.awaitAll().filterNotNull().toMap()
                    } ?: emptyMap()
                } catch (error: Exception) { if (error is CancellationException) throw error; emptyMap() }
            }.also {
                cache[game.key] = Instant.now().plusSeconds(300) to it
                while (cache.size > 96) cache.remove(cache.keys.first())
            }
        }
        return task.await()
    }
}
