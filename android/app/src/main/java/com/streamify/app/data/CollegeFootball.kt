package com.streamify.app.data

import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

internal val League.espnSlug: String get() = when (this) {
    League.NCAAF -> "college-football"
    League.NCAAM -> "mens-college-basketball"
    League.NCAAW -> "womens-college-basketball"
    else -> name.lowercase(Locale.ROOT)
}
internal val League.espnBaseUrl: String get() = "https://site.api.espn.com/apis/site/v2/sports/$sport/$espnSlug"
internal val League.searchLabel: String get() = when (this) {
    League.NCAAF -> "College football NCAA FBS FCS"
    League.CFL -> "Canadian Football League Grey Cup"
    League.NCAAM -> "NCAA men's college basketball NCAAM NCAAB March Madness"
    League.NCAAW -> "NCAA women's college basketball NCAAW March Madness"
    else -> name
}
internal fun League.rosterUrl(teamId: String) = "$espnBaseUrl/teams/${encode(teamId)}/roster" + if (isCollege) "?limit=1000" else ""

/** ESPN defaults college scores to ranked teams. Query FBS and FCS explicitly. */
internal fun League.scoreboardUrls(date: LocalDate): List<String> {
    if (this == League.TENNIS) return listOf("atp", "wta").map { tennisScoreboardURL(it, date) }
    val root = "$espnBaseUrl/scoreboard?dates=${date.format(DateTimeFormatter.BASIC_ISO_DATE)}"
    return if (this == League.NCAAF) listOf(80, 81).map { "$root&groups=$it&limit=1000" }
        else if (isCollegeBasketball) listOf("$root&groups=50&limit=1000")
        else listOf("$root&limit=100")
}

internal fun espnStreamNames(team: JSONObject): List<String> = listOf("displayName", "location", "shortDisplayName")
    .map { team.text(it).trim() }.filter { it.isNotBlank() }.distinct()

/** Both school identities must match exactly; sharing a mascot or substring is insufficient. */
internal fun findCollegeFootballMatch(matches: List<StreamMatch>, game: Game, now: Long): StreamMatch? {
    fun names(team: Team) = (team.streamNames + team.name).map(::normalizeTeam).filter { it.isNotBlank() }.toSet()
    val home = names(game.home)
    val away = names(game.away)
    val kickoff = parseTimestamp(game.date)?.toEpochMilli() ?: return null
    if (home.isEmpty() || away.isEmpty()) return null
    fun pair(first: String, second: String): Boolean {
        val a = normalizeTeam(first)
        val b = normalizeTeam(second)
        return a != b && ((a in home && b in away) || (a in away && b in home))
    }
    return matches.filter { match ->
        match.category == League.NCAAF.category && match.sources.isNotEmpty() &&
            (match.date == 1L || (match.date > 1L && abs(match.date - now) <= 18 * 60 * 60 * 1000L && abs(match.date - kickoff) <= 6 * 60 * 60 * 1000L)) &&
            if (match.home.isNotBlank() || match.away.isNotBlank()) pair(match.home, match.away)
            else match.title.split(Regex("(?i)\\s+(?:vs\\.?|v\\.?|versus|at)\\s+|\\s*@\\s*"))
                .let { it.size == 2 && pair(it[0], it[1]) }
    }.minByOrNull { abs(it.date - kickoff) }
}
