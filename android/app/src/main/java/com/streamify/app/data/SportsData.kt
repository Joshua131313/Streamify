package com.streamify.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import kotlin.coroutines.coroutineContext

data class LeagueTeam(val league: League, val team: Team)
data class RosterPlayer(val name: String, val number: String, val position: String, val height: String,
    val photo: String = "", val id: String = "")
data class TeamProfile(val team: Team, val location: String, val venue: String, val games: List<Game>, val roster: List<RosterPlayer>, val scheduleUnavailable: Boolean, val rosterUnavailable: Boolean)
data class StatRow(val label: String, val away: String, val home: String, val period: Int? = null)
data class GameCenter(val game: Game, val scoring: List<StatRow>, val stats: List<StatRow>, val latest: String,
    val playByPlay: List<GamePlayPeriod> = emptyList(), val playerStats: List<PlayerStatGroup> = emptyList())

object SportsData {
    private val liveSports = SportsLiveEnricher()
    suspend fun game(league:League,id:String):Game {
        if (league == League.TENNIS) return TennisSchedules.schedule(java.time.LocalDate.now()).games.firstOrNull { it.id == id }
            ?: error("This tennis match is not available in today's schedule.")
        if (league == League.CFL) return sportsFinishObserver.observe(CflData.center(id).game, Instant.now())
        require(id.matches(Regex("[0-9]{1,32}")))
        val response=liveSports.get("${league.espnBaseUrl}/summary?event=$id")
        val game = parseESPN(response.getJSONObject("header"), league)?.takeIf { it.id == id } ?: error("Game is unavailable.")
        val now = Instant.now()
        return sportsFinishObserver.observe(withNecBroadcast(game).withSummaryEnd(response, now), now)
    }
    suspend fun teamSchedule(item: LeagueTeam): List<Game> {
        if (item.league == League.CFL) return CflData.profile(item.team).games
        return get("${base(item.league)}/teams/${encode(item.team.id)}/schedule")
            .optJSONArray("events").objects().mapNotNull { parseESPN(it, item.league) }.observeSportsFinishes(Instant.now()).sortedBy { it.date }
    }
    private fun base(league: League) = league.espnBaseUrl
    private suspend fun get(url: String) = JSONObject(request(url))
    private fun team(json: JSONObject): Team = Team(json.text("id"), json.text("displayName"), json.text("abbreviation"),
        json.optJSONArray("logos")?.optJSONObject(0)?.text("href").orEmpty().ifBlank { json.text("logo") }, "", json.optJSONObject("record")?.optJSONArray("items")?.optJSONObject(0)?.text("summary").orEmpty(), json.text("name"), espnStreamNames(json), sportsTeamColor(json.text("color")))
    suspend fun teams(league: League): List<LeagueTeam> = when (league) {
        League.TENNIS -> emptyList()
        League.CFL -> CflData.teams()
        else -> get("${base(league)}/teams?limit=1000").optJSONArray("sports").objects()
            .flatMap { it.optJSONArray("leagues").objects() }.flatMap { it.optJSONArray("teams").objects() }.mapNotNull { it.optJSONObject("team") }
            .map { LeagueTeam(league, team(it)) }
    }

    suspend fun profile(league: League, original: Team): TeamProfile = coroutineScope {
        if (league == League.CFL) return@coroutineScope CflData.profile(original)
        val root = "${base(league)}/teams/${encode(original.id)}"
        suspend fun optional(url: String): JSONObject? = try { get(url) } catch (_: Exception) { coroutineContext.ensureActive(); null }
        val info = async { get(root) }
        val schedule = async { optional("$root/schedule") }
        val roster = async { optional(league.rosterUrl(original.id)) }
        val json = info.await().getJSONObject("team")
        val scheduleJson = schedule.await()
        val rosterJson = roster.await()
        val scheduleGames = scheduleJson?.optJSONArray("events").objects().mapNotNull { parseESPN(it, league) }
        val refreshed = scheduleGames.filter {it.live}.map {game -> async {
            try {center(game).game} catch(error:Exception){coroutineContext.ensureActive();null}
        }}.mapNotNull {it.await()}
        TeamProfile(team(json).copy(rank = boundedInt(json.optJSONObject("rank")?.opt("current") ?: json.opt("rank"), 1..25) ?: original.rank), json.text("location"), (json.optJSONObject("venue") ?: json.optJSONObject("franchise")?.optJSONObject("venue"))?.text("fullName").orEmpty(),
            applyLiveSnapshots(scheduleGames.observeSportsFinishes(Instant.now()), refreshed).sortedBy { it.date },
            parseTeamRoster(rosterJson), scheduleJson == null, rosterJson == null)
    }

    suspend fun center(game: Game): GameCenter {
        if (game.league == League.CFL) {
            val fresh = CflData.center(game.id)
            if (fresh.game.home.id != game.home.id || fresh.game.away.id != game.away.id)
                error("This CFL game is unavailable.")
            return fresh.copy(game = sportsFinishObserver.observe(fresh.game, Instant.now()).preservingPresentation(game))
        }
        if (game.league == League.TENNIS) {
            val fresh = TennisSchedules.refresh(game)
            val info = fresh.tennis
            val sets = if (info == null) emptyList() else (0 until maxOf(info.homeSets.size, info.awaySets.size)).map { index ->
                StatRow("Set ${index + 1}", info.awaySets.getOrNull(index) ?: "—", info.homeSets.getOrNull(index) ?: "—", index + 1)
            }
            return GameCenter(fresh, sets, emptyList(), "")
        }
        val json = liveSports.get("${base(game.league)}/summary?event=${encode(game.id)}")
        var fresh = liveSports.summaryGame(json, game) ?: game
        if(fresh.live&&fresh.league==League.NHL)fresh=liveSports.enrichHockey(listOf(fresh)).firstOrNull()?:fresh
        fresh = withNecBroadcast(fresh)
        coroutineContext.ensureActive()
        return parseGameCenter(json, fresh)
    }

    private suspend fun withNecBroadcast(game: Game): Game {
        if (!game.league.isCollegeBasketball || !game.id.matches(Regex("[0-9]{1,15}")) ||
            !Regex("\\bNEC\\s*Front\\s*Row\\b", RegexOption.IGNORE_CASE).containsMatchIn(game.broadcasts)) return game
        val links = try {
            JSONArray(request("https://streamify.watch/api/game?league=${game.league.espnSlug}&gameId=${game.id}")).objects()
                .firstOrNull { it.text("id") == game.id }?.optJSONArray("broadcastLinks").objects()
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            return game
        }
        val watch = Regex("https://necfrontrow\\.com/watch\\.html\\?e=[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        val url = links.map { it.text("url") }.firstOrNull(watch::matches) ?: return game
        return game.copy(broadcastLinks = (game.broadcastLinks + SportsBroadcastLink("NEC Front Row (free)", url)).distinctBy { it.url })
    }

    suspend fun watchSportsLink(game: Game): SportsBroadcastLink? {
        val slug = when (game.league) {
            League.NCAAW -> "wcbb"
            League.NCAAM -> "cbb"
            League.NBA, League.NHL, League.NFL -> game.league.espnSlug
            else -> return null
        }
        val start = parseTimestamp(game.date) ?: return null
        if (!game.id.matches(Regex("[0-9]{1,15}")) || game.state !in setOf("pre", "in") ||
            kotlin.math.abs(start.epochSecond - Instant.now().epochSecond) > 18 * 3600L) return null
        val expected = "https://watchsports.su/$slug/${game.id}"
        val address = "https://streamify.watch/api/game?league=${game.league.espnSlug}&gameId=${game.id}"
        val verified = try {
            JSONArray(request(address, readTimeoutMs = 8000)).objects()
                .firstOrNull { it.text("id") == game.id }?.optJSONArray("broadcastLinks").objects()
                .any { it.text("url") == expected }
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            false
        }
        return if (verified) SportsBroadcastLink("WatchSports", expected) else null
    }
}

internal fun parseTeamRoster(json: JSONObject?): List<RosterPlayer> = json?.optJSONArray("athletes").objects()
    .flatMap { group -> group.optJSONArray("items")?.objects() ?: listOf(group) }
    .mapNotNull { athlete ->
        val name = athlete.text("displayName").trim()
        if (name.isEmpty()) null else RosterPlayer(name, athlete.text("jersey"),
            athlete.optJSONObject("position")?.text("abbreviation").orEmpty(), athlete.text("displayHeight"),
            athlete.optJSONObject("headshot")?.text("href").orEmpty().takeIf(::httpsUrl).orEmpty(), athlete.text("id"))
    }

internal fun parseGameCenter(json: JSONObject, game: Game): GameCenter {
        val header = json.optJSONObject("header")
        val identified = header?.let { parseESPN(it, game.league) }
        if (identified == null || identified.id != game.id || identified.home.id != game.home.id || identified.away.id != game.away.id)
            return GameCenter(game, emptyList(), emptyList(), "")
        val competitors = header?.optJSONArray("competitions")?.optJSONObject(0)?.optJSONArray("competitors").objects()
        fun side(name: String) = competitors.firstOrNull { it.text("homeAway") == name }
        fun periodScores(sideName: String) = side(sideName)?.optJSONArray("linescores").objects().mapIndexed { index, score ->
            (boundedInt(score.opt("period"), 1..30) ?: (index + 1)) to score.text("displayValue").ifBlank { score.text("value") }.ifBlank { "—" }
        }.toMap()
        val awayPeriods = periodScores("away")
        val homePeriods = periodScores("home")
        val periods = (awayPeriods.keys + homePeriods.keys).sorted().map { period ->
            StatRow(game.league.periodTitle(period), awayPeriods[period] ?: "—", homePeriods[period] ?: "—", period)
        }
        val teams = json.optJSONObject("boxscore")?.optJSONArray("teams").objects()
        fun stats(id: String) = teams.firstOrNull { it.optJSONObject("team")?.text("id") == id }?.optJSONArray("statistics").objects().associateBy { it.text("name") }
        val away = stats(game.away.id)
        val home = stats(game.home.id)
        val rows = (away.keys + home.keys).filter { it.isNotBlank() }.map { key ->
            val stat = away[key] ?: home.getValue(key)
            StatRow(stat.text("label").ifBlank { stat.text("displayName") }.ifBlank { stat.text("abbreviation") }.ifBlank { key },
                away[key]?.text("displayValue")?.ifBlank { "—" } ?: "—", home[key]?.text("displayValue")?.ifBlank { "—" } ?: "—")
        }
        val latest = json.optJSONArray("plays")?.let { plays -> plays.optJSONObject(plays.length() - 1)?.text("text") }.orEmpty()
            .ifBlank { json.optJSONObject("drives")?.optJSONObject("current")?.optJSONArray("plays")?.objects()?.lastOrNull()?.text("text").orEmpty() }
        return GameCenter(game, periods, rows, latest, parseGamePlays(json), parsePlayerStatistics(json, game))
}
