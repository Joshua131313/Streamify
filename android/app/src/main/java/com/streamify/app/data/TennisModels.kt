package com.streamify.app.data

enum class TennisTour(val title: String) { ATP("ATP"), WTA("WTA"), CHALLENGER("Challenger"), OTHER("Other tennis") }

data class TennisPlayerIdentity(val id: String, val name: String, val flag: String, val portrait: String? = null) : java.io.Serializable

internal val Team.tennisPortraitSubjects: List<TennisPlayerIdentity>
    get() = tennisMembers.ifEmpty { listOf(TennisPlayerIdentity(id, name, logo, portrait)) }

/** Player/set data supplied by a tennis feed; blank scores stay unknown. */
data class TennisMatchInfo(
    val tour: TennisTour,
    val tournamentId: String,
    val tournamentName: String,
    val round: String = "",
    val discipline: String = "",
    val homeSets: List<String> = emptyList(),
    val awaySets: List<String> = emptyList(),
    val homePoints: String = "",
    val awayPoints: String = "",
    val serverId: String? = null,
    val espnTour: String? = null,
    val competitionId: String? = null,
    val winnerId: String? = null,
    val timeKnown: Boolean = true,
    val matchoraEventId: String? = null,
    val historyURL: String? = null,
    internal val sourceOccurrence: String? = null
) : java.io.Serializable {
    val isDoubles: Boolean get() = discipline.contains("doubles", ignoreCase = true)
}

data class TennisTournamentGroup(val tour: TennisTour, val id: String, val title: String, val games: List<Game>)

/** Tour, then tournament, then match time; never mix every tournament into one list. */
fun groupTennisGames(games: List<Game>): List<TennisTournamentGroup> = games.filter { it.league == League.TENNIS && it.tennis != null }
    .groupBy { it.tennis!!.let { info -> info.tour to (info.tournamentId.ifBlank { info.tournamentName }) } }
    .map { (key, matches) -> TennisTournamentGroup(key.first, key.second, matches.first().tennis!!.tournamentName,
        matches.sortedWith(compareBy<Game> { if (it.live) 0 else if (it.state == "pre") 1 else 2 }.thenBy { it.date }.thenBy { it.key })) }
    .sortedWith(compareBy<TennisTournamentGroup> { it.tour.ordinal }.thenBy { it.title.lowercase() }.thenBy { it.id })

internal data class TennisHistorySet(val number: Int, val games: List<TennisHistoryGame>)
internal data class TennisHistoryGame(val number: Int, val score: String, val server: String?, val winner: String?, val isBreak: Boolean, val points: List<String>)
