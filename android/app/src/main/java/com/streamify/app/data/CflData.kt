package com.streamify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

private const val cflOrigin = "https://streamify.watch"
private val cflDate = DateTimeFormatter.BASIC_ISO_DATE
private val cflIdentity = Regex("[0-9]{1,15}")
private val cflLeagueZone = ZoneId.of("America/Toronto")

private fun cflDays(start: LocalDate, end: LocalDate, zone: ZoneId): Pair<LocalDate, LocalDate> {
    val first = start.atStartOfDay(zone).withZoneSameInstant(cflLeagueZone).toLocalDate()
    val last = end.plusDays(1).atStartOfDay(zone).minusSeconds(1).withZoneSameInstant(cflLeagueZone).toLocalDate()
    return first to last
}

internal fun League.footballFieldYards(date: String): Int =
    if (this == League.CFL && (parseTimestamp(date)?.atOffset(ZoneOffset.UTC)?.year ?: 2026) < 2027) 110 else 100

data class SportsBroadcastLink(val label: String, val url: String) : java.io.Serializable

private fun cflBroadcast(raw: JSONObject): SportsBroadcastLink? {
    val label = raw.text("label").trim().take(80).takeIf(String::isNotBlank) ?: return null
    val url = raw.text("url")
    val address = runCatching { URI(url) }.getOrNull() ?: return null
    if (url.length > 1024 || address.scheme != "https" || address.rawUserInfo != null || address.port != -1 ||
        address.host?.lowercase() !in setOf("www.cfl.ca", "cfl.ca", "www.tsn.ca", "tsn.ca", "www.ctv.ca", "ctv.ca",
            "www.crave.ca", "crave.ca", "www.rds.ca", "rds.ca", "www.dazn.com", "dazn.com")) return null
    return SportsBroadcastLink(label, url)
}

/** CFL fixtures and identities use the shared service across web, iOS and Android. */
internal object CflData {
    suspend fun schedule(day: LocalDate, now: Instant, zone: ZoneId, fetch: suspend (String) -> String): Schedule = coroutineScope {
        val start = if (day == now.atZone(zone).toLocalDate()) day.minusDays(1) else day
        val (first, last) = cflDays(start, day, zone)
        val days = generateSequence(first) { previous -> previous.plusDays(1).takeUnless { it > last } }.toList()
        val results = days.map { date -> async {
            try {
                Result.success(games(array("scores", "&date=${date.format(cflDate)}", fetch)))
            } catch (problem: Exception) {
                if (problem is CancellationException) throw problem
                coroutineContext.ensureActive()
                Result.failure(problem)
            }
        } }.awaitAll()
        if (results.all { it.isFailure }) throw IOException("CFL scores are temporarily unavailable. Please retry.")
        Schedule(results.flatMap { it.getOrDefault(emptyList()) }.observeSportsFinishes(now).forSportsDay(day, now, zone), results.any { it.isFailure })
    }

    suspend fun center(id: String): GameCenter {
        val game = array("game", "&gameId=${requireID(id)}").objects().singleOrNull { it.text("id") == id }
            ?: throw IOException("This CFL game is unavailable.")
        return parseCflCenter(game) ?: throw IOException("This CFL game is unavailable.")
    }

    suspend fun teams(): List<LeagueTeam> =
        array("teams").objects().mapNotNull(::parseCflTeam).distinctBy { it.id }.map { LeagueTeam(League.CFL, it) }

    suspend fun profile(team: Team): TeamProfile {
        val raw = array("teams", "&teamId=${requireID(team.id)}").objects().singleOrNull { it.text("id") == team.id }
            ?: throw IOException("This CFL team is unavailable.")
        val result = parseCflTeam(raw) ?: throw IOException("This CFL team is unavailable.")
        val games = games(raw.optJSONArray("games")).sortedBy { it.date }
        val roster = raw.optJSONArray("roster").objects().mapNotNull { player ->
            val name = player.text("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RosterPlayer(name, player.text("number"), player.text("position"), player.text("height"),
                player.text("headshot").takeIf(::httpsUrl).orEmpty(), player.text("id"))
        }.distinctBy { it.id.ifBlank { it.name } }
        return TeamProfile(result, raw.text("location"), raw.text("venue"), games, roster,
            raw.opt("scheduleUnavailable") == true, raw.opt("rosterUnavailable") == true)
    }

    suspend fun calendar(start: LocalDate, end: LocalDate, zone: ZoneId, fetch: suspend (String) -> String): Pair<List<Instant>, Boolean> {
        val (first, last) = cflDays(start, end, zone)
        val response = JSONObject(fetch("$cflOrigin/api/calendar?league=cfl&date=${first.format(cflDate)}-${last.format(cflDate)}"))
        val dates = response.getJSONArray("dates")
        return (0 until dates.length()).mapNotNull { parseTimestamp(dates.optString(it)) }.distinct() to response.optBoolean("partial")
    }

    suspend fun streams(game: Game, fetch: suspend (String) -> String, now: Instant = Instant.now()): List<Stream> {
        if (game.league != League.CFL || !game.canWatch(now) || !cflIdentity.matches(game.id)) return emptyList()
        val sources = withTimeoutOrNull(17_000) { array("streams", "&gameId=${game.id}", fetch) }
            ?: throw IOException("CFL streams took too long to respond. Please retry.")
        return sources.objects().mapNotNull { item ->
            val url = item.text("embedUrl").takeIf { it.length <= 2048 && httpsUrl(it) } ?: return@mapNotNull null
            val label = item.text("label").trim().take(120)
            Stream(label.ifBlank { "CFL stream" }, url)
        }.distinctBy { it.url }.take(16)
    }

    private fun requireID(id: String): String = id.also { require(cflIdentity.matches(it)) }
    private suspend fun array(
        path: String,
        query: String = "",
        fetch: suspend (String) -> String = { request(it) }
    ): JSONArray = JSONArray(fetch("$cflOrigin/api/$path?league=cfl$query"))
    private fun games(array: JSONArray?): List<Game> = mergeSportsSnapshots(array.objects().mapNotNull(::parseCflGame))
}

private fun parseCflTeam(raw: JSONObject): Team? {
    if (raw.text("league").let { it.isNotEmpty() && it != "cfl" }) return null
    val id = raw.text("id").takeIf(cflIdentity::matches) ?: return null
    val name = raw.text("name").takeIf(String::isNotBlank) ?: return null
    val abbreviation = raw.text("abbrev").takeIf { it.matches(Regex("[A-Za-z0-9]{2,6}")) } ?: return null
    val aliases = raw.optJSONArray("streamNames")
    return Team(id, name, abbreviation, raw.text("logo").takeIf(::httpsUrl).orEmpty(), raw.text("score"),
        raw.text("record"), raw.text("nickname"), streamNames = (0 until (aliases?.length() ?: 0)).mapNotNull {
            aliases?.optString(it)?.takeIf(String::isNotBlank)
        }, primaryColorHex = sportsTeamColor(raw.text("color")))
}

internal fun parseCflGame(raw: JSONObject): Game? {
    if (raw.text("league") != "cfl") return null
    val id = raw.text("id").takeIf(cflIdentity::matches) ?: return null
    val date = raw.text("date").takeIf { parseTimestamp(it) != null } ?: return null
    val state = raw.text("state").takeIf { it in setOf("pre", "in", "post") } ?: return null
    val teams = raw.optJSONArray("teams").objects()
    val home = teams.singleOrNull { it.text("homeAway") == "home" }?.let(::parseCflTeam) ?: return null
    val away = teams.singleOrNull { it.text("homeAway") == "away" }?.let(::parseCflTeam) ?: return null
    if (home.id == away.id) return null
    val situation = mergedSportsObjects(raw.optJSONObject("situation"))
    val possessing = teams.singleOrNull { it.opt("possession") == true }
    if (possessing != null) situation.put("competitorPossessionTeamId", possessing.text("id"))
    return Game(id, League.CFL, date, state, raw.text("detail"), home, away, raw.text("venue"),
        raw.text("broadcast"), raw.text("link").takeIf(::httpsUrl).orEmpty(),
        liveSituation = parseLiveSituation(situation, raw, state, League.CFL, home, away, date),
        broadcastLinks = raw.optJSONArray("broadcastLinks").objects().mapNotNull(::cflBroadcast).distinctBy { it.url }.take(8),
        round = raw.text("round").trim().take(80), endedAt = raw.text("endedAt").takeIf(String::isNotBlank))
}

internal fun parseCflCenter(raw: JSONObject): GameCenter? {
    val game = parseCflGame(raw) ?: return null
    val teams = raw.optJSONArray("teams").objects().associateBy { it.text("homeAway") }
    val away = teams["away"]?.optJSONArray("linescores")
    val home = teams["home"]?.optJSONArray("linescores")
    val periods = (0 until maxOf(away?.length() ?: 0, home?.length() ?: 0).coerceAtMost(12)).map { index ->
        fun score(values: JSONArray?) = values?.opt(index)?.toString()?.takeUnless { it.isBlank() || it == "null" } ?: "—"
        StatRow(game.league.periodTitle(index + 1), score(away), score(home), index + 1)
    }
    val stats = listOf("away", "home").associateWith { side ->
        teams[side]?.optJSONArray("stats").objects().filter { it.text("name").isNotBlank() }.associateBy { it.text("name") }
    }
    val awayStats = stats.getValue("away")
    val homeStats = stats.getValue("home")
    val rows = (awayStats.keys + homeStats.keys).map { key ->
        val label = (awayStats[key] ?: homeStats.getValue(key)).text("label").ifBlank { key }
        StatRow(label, awayStats[key]?.text("value").orEmpty().ifBlank { "—" }, homeStats[key]?.text("value").orEmpty().ifBlank { "—" })
    }
    val plays = parseGamePlays(raw)
    return GameCenter(game, periods, rows, raw.optJSONObject("situation")?.text("lastPlay").orEmpty()
        .ifBlank { plays.lastOrNull()?.plays?.lastOrNull()?.text.orEmpty() }, playByPlay = plays)
}
