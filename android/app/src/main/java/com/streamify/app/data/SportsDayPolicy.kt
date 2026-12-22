package com.streamify.app.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.Duration

internal enum class SportsScheduledPhase { Pregame, Upcoming }

internal fun Game.scheduledPhase(now: Instant): SportsScheduledPhase? {
    if (state != "pre") return null
    val start = parseTimestamp(date)
    if (tennis?.timeKnown == false || start == null) return SportsScheduledPhase.Upcoming
    if (start < now) return null
    return if (start <= now.plusSeconds(3600)) SportsScheduledPhase.Pregame else SportsScheduledPhase.Upcoming
}

internal fun Game.sportsLocalDate(zone: ZoneId): LocalDate? = parseTimestamp(date)?.atZone(zone)?.toLocalDate()

/** Today also contains games still watchable from the previous local calendar day. */
internal fun Game.belongsToSportsDay(day: LocalDate, now: Instant, zone: ZoneId): Boolean {
    val start = parseTimestamp(date) ?: return false
    val startDay = start.atZone(zone).toLocalDate()
    if (startDay == day) return true
    val today = now.atZone(zone).toLocalDate()
    return day == today && (live || postgameWatchUntil(now) != null) && startDay == today.minusDays(1) && !start.isAfter(now)
}

/** Resolve status before filtering dates, so yesterday's cached live copy cannot beat a final. */
internal fun mergeSportsSnapshots(games: List<Game>): List<Game> {
    fun rank(game: Game) = when (game.state) { "post" -> 2; "in" -> 1; else -> 0 }
    val merged = linkedMapOf<String, Game>()
    games.forEach { game ->
        val previous = merged[game.key]
        if (previous == null || rank(game) >= rank(previous)) {
            merged[game.key] = if (game.state == "post" && previous?.state == "post" && game.endedAt == null &&
                parseTimestamp(game.date) == parseTimestamp(previous.date)) game.copy(endedAt = previous.endedAt) else game
        }
    }
    return merged.values.toList()
}

internal fun List<Game>.forSportsDay(day: LocalDate, now: Instant, zone: ZoneId): List<Game> =
    mergeSportsSnapshots(this).filter { it.belongsToSportsDay(day, now, zone) }.sortedBy { it.date }

/** Live follows Today at midnight; explicit results stay on their chosen date. */
internal fun sportsDayAfterRollover(selected: LocalDate, previousToday: LocalDate, today: LocalDate,
    followToday: Boolean = true): LocalDate =
    (if (followToday && selected == previousToday) today else selected).coerceIn(today.minusDays(2), today.plusDays(13))

internal fun sportsStatusForSelectedDay(selected: LocalDate, today: LocalDate = LocalDate.now()): String = when {
    selected < today -> "Final"
    selected > today -> "Upcoming"
    else -> "Live"
}

/** Keep score polling at one minute, but wake at the next actual local midnight sooner. */
internal fun nextSportsRefreshDelay(now: Instant, zone: ZoneId): Long {
    val midnight = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
    return minOf(60_000L, Duration.between(now, midnight).toMillis().coerceAtLeast(1L))
}
