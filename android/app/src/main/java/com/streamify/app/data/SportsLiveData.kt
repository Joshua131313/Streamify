package com.streamify.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** Fixed card ends: away advances right and home advances left. */
data class FootballFieldPosition(val progress: Double, val advancesRight: Boolean) {
    val ballPosition: Double get() = if (advancesRight) progress else 1 - progress
    val fillStart: Double get() = if (advancesRight) 0.0 else ballPosition
}

val Game.footballFieldPosition: FootballFieldPosition?
    get() {
        if (league.sport != "football") return null
        val offense = possessionTeam ?: return null
        val progress = liveSituation?.fieldProgress?.takeIf { it.isFinite() } ?: return null
        return FootballFieldPosition(progress.coerceIn(0.0, 1.0), offense.id == away.id)
    }

internal fun sportsTeamColor(raw: String): String? = raw.trim().removePrefix("#")
    .takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.uppercase(Locale.ROOT)

internal fun boundedInt(raw: Any?, range: IntRange): Int? {
    val value = when (raw) {
        is String -> raw.toIntOrNull()
        is Number -> raw.toDouble().takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= range.first && it <= range.last }?.toInt()
        else -> null
    }
    return value?.takeIf { it in range }
}

internal fun baseOccupied(raw: Any?): Boolean? {
    if (raw is Boolean) return raw
    val player = raw as? JSONObject ?: return null
    val athlete = player.optJSONObject("athlete")
    if (listOf(player.text("playerId"), player.text("id"), athlete?.text("id").orEmpty())
            .any { validSportsId(it) && it.any { char -> char != '0' } }) return true
    val ref = runCatching { URI(athlete?.text("\$ref").orEmpty()) }.getOrNull()
    return if (ref?.host == "sports.core.api.espn.com" && ref.path.orEmpty().contains("/athletes/") &&
        validSportsId(ref.path.substringAfterLast('/'))) true else null
}

private fun validSportsId(value: String) = value.isNotEmpty() && value.all { it in '0'..'9' }

private fun possessionReference(value: String?, league: League): String? {
    val uri=runCatching { URI(value.orEmpty()) }.getOrNull()?:return null
    if(uri.scheme !in setOf("http","https") || uri.host!="sports.core.api.espn.com" || uri.userInfo!=null || uri.port!=-1 || uri.fragment!=null)return null
    val parts=uri.path.orEmpty().split('/').filter {it.isNotEmpty()}
    if(parts.size!=7 || parts.take(6)!=listOf("v2","sports",league.sport,"leagues",league.espnSlug,"teams"))return null
    return parts.last().takeIf(::validSportsId)
}

internal fun mergedSportsObjects(vararg values: JSONObject?): JSONObject = JSONObject().also { result ->
    values.filterNotNull().forEach { value -> value.keys().forEach { key -> result.put(key, value.opt(key)) } }
}

internal fun parseLiveSituation(raw: JSONObject, status: JSONObject?, state: String, league: League, home: Team, away: Team,
    date: String = ""): SportsLiveSituation? {
    if (state != "in") return null
    val period = boundedInt(status?.opt("period"), 1..30)
    val clock = status?.text("displayClock")?.ifBlank { if (league == League.CFL) status.text("clock") else "" }
        ?.trim()?.takeIf { league != League.MLB &&
        it.matches(Regex("(?:[0-9]{1,2}:[0-5][0-9](?:\\.[0-9]{1,2})?|[0-9]{1,2}(?:\\.[0-9]{1,2})?)")) }
    val possessionObject = raw.optJSONObject("possession")
    val candidates = listOf(raw.text("possession"), possessionObject?.text("id"), possessionObject?.optJSONObject("team")?.text("id"),
        raw.text("possessionTeamId"), raw.text("possessionTeamID"), raw.text("competitorPossessionTeamId"),
        possessionReference(possessionObject?.text("\$ref"),league),possessionReference(possessionObject?.optJSONObject("team")?.text("\$ref"),league))
        .filterNotNull().filter { it.isNotBlank() && (it == home.id || it == away.id) }.toSet()
    val possession = candidates.singleOrNull()?.takeIf { league.sport in setOf("football", "basketball") }
    var down: String? = null
    var field: String? = null
    var progress: Double? = null
    if (league.sport == "football") {
        down = raw.text("shortDownDistanceText").ifBlank { raw.text("downDistanceText").substringBefore(" at ") }
            .trim().takeIf { it.isNotEmpty() && it.length <= 48 }
        if (league == League.CFL) down = down?.takeUnless { it.matches(Regex("(?i)^(?:4|fourth)\\b.*|^4th\\b.*")) }
        val fieldYards = league.footballFieldYards(date)
        val midfield = fieldYards / 2
        val text = raw.text("possessionText").trim()
        val parts = text.split(Regex("\\s+"))
        val yards = parts.lastOrNull()?.toIntOrNull()?.takeIf { it in 0..midfield }
        if (yards != null) {
            if (parts.size == 1 && yards == midfield) {
                field = text
                progress = possession?.let { .5 }
            } else {
                val side = listOf(home, away).filter { it.abbreviation.isNotBlank() &&
                    it.abbreviation.equals(parts.dropLast(1).joinToString(" "), true) }.singleOrNull()
                if (side != null) {
                    field = text
                    // yardLine alone can be home-relative; use the explicit side of midfield.
                    progress = possession?.let { if (it == side.id) yards.toDouble() / fieldYards else 1.0 - yards.toDouble() / fieldYards }
                }
            }
        }
    }
    return SportsLiveSituation(period, clock, possession, down, field, progress)
        .takeIf { it != SportsLiveSituation() }
}

internal fun Game.preservingPresentation(previous: Game): Game {
    fun Team.preserving(old: Team) = copy(name = name.ifBlank { old.name }, abbreviation = abbreviation.ifBlank { old.abbreviation },
        logo = logo.ifBlank { old.logo }, record = record.ifBlank { old.record }, nickname = nickname.ifBlank { old.nickname },
        streamNames = streamNames.ifEmpty { old.streamNames }, primaryColorHex = primaryColorHex ?: old.primaryColorHex, rank = rank ?: old.rank)
    return copy(date = date.ifBlank { previous.date }, home = home.preserving(previous.home), away = away.preserving(previous.away),
        venue = venue.ifBlank { previous.venue }, broadcasts = broadcasts.ifBlank { previous.broadcasts }, link = link.ifBlank { previous.link },
        broadcastLinks = broadcastLinks.ifEmpty { previous.broadcastLinks }, round = round.ifBlank { previous.round },
        endedAt = endedAt ?: previous.endedAt.takeIf { state == "post" && previous.state == "post" })
}

internal fun applyLiveSnapshots(games: List<Game>, snapshots: List<Game>): List<Game> {
    val fresh = mergeSportsSnapshots(snapshots).associateBy { it.key }
    return games.map { game ->
        val next = fresh[game.key]
        if (game.live && next != null && next.state != "pre" && next.home.id == game.home.id && next.away.id == game.away.id)
            next.preservingPresentation(game) else game
    }
}

/** Optional second phase: base scores remain visible if any live-feed request fails. */
internal class SportsLiveEnricher(
    private val fetch: suspend (String) -> String = { request(it) },
    private val now: () -> Instant = { Instant.now() },
    private val zone: ZoneId = ZoneId.systemDefault()
) {
    internal suspend fun enrichHockey(games:List<Game>,refresh:Boolean=false):List<Game> {
        val dates=games.filter {it.live&&it.league==League.NHL}.mapNotNull {parseTimestamp(it.date)?.atZone(ZoneId.of("America/New_York"))?.toLocalDate()}.distinct()
        val snapshots=dates.flatMap {date->try {get("https://api-web.nhle.com/v1/score/$date",refresh).optJSONArray("games").objects()}
            catch(error:Exception){if(error is CancellationException)throw error;coroutineContext.ensureActive();emptyList()}}
        return games.map {game->
            val raw=snapshots.firstOrNull {matchesHockey(it,game)}
            if(!game.live || game.league!=League.NHL || raw==null)game else
                game.copy(liveSituation=(game.liveSituation?:SportsLiveSituation()).copy(hockey=parseHockeySituation(raw,game,now())))
        }
    }
    private data class Cached(val at: Instant, val json: String)
    private val cache = LinkedHashMap<String, Cached>()
    private val requests = Semaphore(3)

    internal suspend fun get(url: String, refresh: Boolean = false): JSONObject {
        if (!refresh) synchronized(cache) { cache[url]?.takeIf { now().isBefore(it.at.plusSeconds(30)) } }
            ?.let { return JSONObject(it.json) }
        return requests.withPermit {
            coroutineContext.ensureActive()
            val body = fetch(url)
            val result = JSONObject(body)
            synchronized(cache) {
                cache[url] = Cached(now(), body)
                while (cache.size > 96) cache.remove(cache.keys.first())
            }
            result
        }
    }

    internal suspend fun summaryGame(json: JSONObject, game: Game, refresh: Boolean = false): Game? {
        val header = json.optJSONObject("header") ?: return null
        var situation = json.optJSONObject("situation")
        var fresh = parseESPN(header, game.league, situation) ?: return null
        if (fresh.id != game.id || fresh.home.id != game.home.id || fresh.away.id != game.away.id) return null
        if(fresh.live && game.league.sport=="basketball" && fresh.possessionTeam==null && validSportsId(game.id)) {
            try {
                val core=get("https://sports.core.api.espn.com/v2/sports/basketball/leagues/${game.league.espnSlug}/events/${game.id}/competitions/${game.id}/situation",refresh)
                situation=mergedSportsObjects(situation,core)
                fresh=parseESPN(header,game.league,situation)?:fresh
            }catch(error:Exception){if(error is CancellationException)throw error;coroutineContext.ensureActive()}
        }
        if (fresh.live && game.league == League.MLB && fresh.baseball?.hasBaseData != true && validSportsId(game.id)) {
            try {
                val core = get("https://sports.core.api.espn.com/v2/sports/baseball/leagues/mlb/events/${game.id}/competitions/${game.id}/situation", refresh)
                situation = mergedSportsObjects(situation, core)
                fresh = parseESPN(header, game.league, situation) ?: fresh
            } catch (error: Exception) { if (error is CancellationException) throw error; coroutineContext.ensureActive() }
        }
        return sportsFinishObserver.observe(fresh.withSummaryEnd(json, now()), now()).preservingPresentation(game)
    }

    suspend fun enrich(games: List<Game>, day: LocalDate, refresh: Boolean = false): List<Game> = coroutineScope {
        val missing = games.filter { it.live && it.league != League.CFL && it.league.sport in setOf("football", "basketball", "baseball") &&
            (it.home.primaryColorHex == null || it.away.primaryColorHex == null ||
                if (it.league == League.MLB) it.baseball?.hasBaseData != true else it.possessionTeam == null) }
        if (missing.isEmpty()) return@coroutineScope enrichHockey(games,refresh)
        val jobs = missing.mapNotNull { game -> parseTimestamp(game.date)?.atZone(ZoneOffset.UTC)?.toLocalDate()?.let { game.league to it } }
            .distinct().flatMap { (league, date) -> league.scoreboardUrls(date).map { league to it } }
        val snapshots = jobs.map { (league, url) -> async {
            try { get(url, refresh).optJSONArray("events").objects().mapNotNull { parseESPN(it, league) } }
            catch (error: Exception) { if (error is CancellationException) throw error; coroutineContext.ensureActive(); emptyList() }
        } }.awaitAll().flatten()
        coroutineContext.ensureActive()
        val enriched = applyLiveSnapshots(games, snapshots.observeSportsFinishes(now()))
        val summaries = enriched.filter { it.live && ((it.league.sport == "basketball" && it.possessionTeam == null) ||
            (it.league == League.MLB && it.baseball?.hasBaseData != true)) }.map { game -> async {
            try { summaryGame(get("${game.league.espnBaseUrl}/summary?event=${encode(game.id)}", refresh), game, refresh) }
            catch (error: Exception) { if (error is CancellationException) throw error; coroutineContext.ensureActive(); null }
        } }.awaitAll().filterNotNull()
        coroutineContext.ensureActive()
        enrichHockey(applyLiveSnapshots(enriched, summaries),refresh).forSportsDay(day, now(), zone)
    }
}
