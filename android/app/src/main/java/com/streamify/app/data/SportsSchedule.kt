package com.streamify.app.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.coroutineContext

// Bound the all-leagues/date-edge request fanout.
private val scheduleRequests = Semaphore(3)

internal suspend fun loadSportsSchedule(
    league: League,
    date: LocalDate,
    backend: String = "",
    retryDelayMillis: Long = 600,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    fetch: suspend (String) -> String = { request(it) }
): Schedule {
    if (league == League.TENNIS) return loadTennisSchedule(date, now, zone, fetch)
    if (league == League.CFL) return CflData.schedule(date, now, zone, fetch)
    val today = now.atZone(zone).toLocalDate()
    val startDate = if (date == today) date.minusDays(1) else date
    fun selected(games: List<Game>) = games.observeSportsFinishes(now).forSportsDay(date, now, zone)
    suspend fun get(url: String): JSONObject {
        try {
            return scheduleRequests.withPermit { JSONObject(fetch(url)) }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            coroutineContext.ensureActive()
            // A single retry handles transient denials/network failures without a request loop.
            val transient = if (error is HttpStatusException) error.status == 403 || error.status in 500..599
                else error is IOException
            if (!transient) throw error
            delay(retryDelayMillis)
            return scheduleRequests.withPermit { JSONObject(fetch(url)) }
        }
    }
    val base = backend.trim().trimEnd('/')
    var backendGames: List<Game> = emptyList()
    if (base.isNotEmpty() && !league.isCollege) {
        require(httpsUrl(base)) { "The sports API address must use HTTPS. Update it in Settings." }
        try {
            val json = get("$base/api/schedule?league=${league.name.lowercase()}&start=$startDate&end=$date")
            val games = json.getJSONArray("games").objects().map { parseBackendGame(it, league) }
            backendGames = games
            if ((json.optJSONArray("failedDates")?.length() ?: 0) == 0) {
                return Schedule(selected(games), false)
            }
        } catch (error: Exception) { if (error is CancellationException) throw error
            coroutineContext.ensureActive() }
        // The public schedule source needs no movie API key or backend credentials.
    }
    val results = coroutineScope {
        ((if (date == today) -2L else -1L)..1L).flatMap { offset -> league.scoreboardUrls(date.plusDays(offset)).map { url -> async {
            try {
                val json = get(url)
                Result.success(json.getJSONArray("events").objects().mapNotNull { parseESPN(it, league) })
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            coroutineContext.ensureActive()
                Result.failure<List<Game>>(error)
            }
        } } }.awaitAll()
    }
    if (results.all { it.isFailure } && selected(backendGames).isEmpty()) {
        val throttled = results.any { (it.exceptionOrNull() as? HttpStatusException)?.status == 429 }
        throw IOException(if (throttled) "Scores are being requested too quickly. Wait a moment, then retry."
            else "The sports provider couldn’t load this date. Please try again shortly.")
    }
    return Schedule(selected(results.flatMap { it.getOrDefault(emptyList()) } + backendGames), results.any { it.isFailure })
}
