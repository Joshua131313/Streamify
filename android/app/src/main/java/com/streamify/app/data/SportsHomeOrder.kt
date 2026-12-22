package com.streamify.app.data

/** Keep every league accessible, moving only its empty Home section below games. */
fun sportsHomeLeagueOrder(populated: Set<League>): List<League> {
    val (available, empty) = sportsLeagueDisplayOrder.partition { it in populated }
    return available + empty
}
