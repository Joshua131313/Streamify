package com.streamify.app.data

/** A lead becomes a winner only after the game has finished with valid, unequal scores. */
internal fun Game.finalWinner(): Team? {
    if (state != "post") return null
    if (league == League.TENNIS) return tennis?.winnerId?.let { winner -> listOf(away, home).firstOrNull { it.id == winner } }
    val homeScore = home.score.trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val awayScore = away.score.trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
    return when {
        homeScore > awayScore -> home
        awayScore > homeScore -> away
        else -> null
    }
}
