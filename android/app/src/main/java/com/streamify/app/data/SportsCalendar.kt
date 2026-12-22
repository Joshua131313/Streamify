package com.streamify.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId

internal fun sportsDateWindow(today: LocalDate = LocalDate.now(), finalOnly: Boolean = false,
    earliestAvailable: LocalDate = today.minusDays(2)) = maxOf(earliestAvailable, today.minusDays(2))..if (finalOnly) today else today.plusDays(13)

internal fun Game.isFinalOnOrBefore(today: LocalDate) = state == "post" && localDate?.let { it <= today } == true

data class CalendarEvents(val days: Map<LocalDate, Set<League>>, val unavailable: Set<League>)

internal fun CalendarEvents.forLeagues(selected: Set<League>) = CalendarEvents(
    days.mapValues { (_, leagues) -> leagues.intersect(selected) }, unavailable.intersect(selected)
)

private val calendarRequests = Semaphore(3)
private var cachedCalendar: Triple<Pair<LocalDate, ZoneId>, Long, CalendarEvents>? = null

internal suspend fun calendarEvents(today: LocalDate): CalendarEvents {
    val zone = ZoneId.systemDefault()
    val key = today to zone
    cachedCalendar?.let { if (it.first == key && System.currentTimeMillis() - it.second < 600_000 && it.third.unavailable.isEmpty()) return it.third }
    return loadCalendarEvents(today, zone = zone).also { cachedCalendar = Triple(key, System.currentTimeMillis(), it) }
}

/** ESPN scoreboard accepts single dates; bound concurrency and include local-midnight edges. */
internal suspend fun loadCalendarEvents(today: LocalDate, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(), fetch: suspend (String) -> String = { request(it) }): CalendarEvents {
    val window = sportsDateWindow(today)
    val days = mutableMapOf<LocalDate, MutableSet<League>>()
    val unavailable = mutableSetOf<League>()
    val (results, cfl) = coroutineScope {
        val cflCalendar = async {
            try { calendarRequests.withPermit { CflData.calendar(today.minusDays(3), today.plusDays(14), zone, fetch) } }
            catch (error: Exception) { if (error is CancellationException) throw error; null }
        }
        val otherLeagues = League.entries.filter { it != League.CFL }.flatMap { league ->
            (if (league == League.TENNIS) listOf(-3L, 4L, 11L, 14L) else (-3L..14L).toList()).flatMap { offset -> league.scoreboardUrls(today.plusDays(offset)).map { url -> async {
                try {
                    val json = calendarRequests.withPermit {
                        JSONObject(fetch(url))
                    }
                    league to Result.success(if (league == League.TENNIS) parseTennisScoreboard(json, if (url.contains("/wta/")) "wta" else "atp")
                        else json.getJSONArray("events").objects().mapNotNull { parseESPN(it, league) })
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    league to Result.failure<List<Game>>(error)
                }
            } } }
        }.awaitAll()
        otherLeagues to cflCalendar.await()
    }
    results.forEach { (league, result) ->
        if (result.isFailure) unavailable.add(league)
    }
    mergeSportsSnapshots(results.flatMap { (_, result) -> result.getOrDefault(emptyList()) } + TennisSchedules.cachedGames()).forEach { game ->
        val date = game.sportsLocalDate(zone)
        if (date != null && date in window) days.getOrPut(date) { mutableSetOf() }.add(game.league)
        if (date != today && game.belongsToSportsDay(today, now, zone)) days.getOrPut(today) { mutableSetOf() }.add(game.league)
    }
    cfl?.first.orEmpty().forEach { start ->
        val date = start.atZone(zone).toLocalDate()
        if (date in window) days.getOrPut(date) { mutableSetOf() }.add(League.CFL)
    }
    if (cfl == null || cfl.second) unavailable.add(League.CFL)
    return CalendarEvents(days, unavailable)
}
