package com.streamify.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class SportsOvernightTest {
    private val toronto = ZoneId.of("America/Toronto")
    private val team = Team("1", "Team", "T", "", "100", "")
    private fun game(start: String, state: String = "in", id: String = "overnight") =
        Game(id, League.NBA, start, state, if (state == "in") "Overtime" else "Final", team, team.copy(id = "2"), "", "", "")

    @Test fun pregameMeansStartingWithinOneHourAndDoesNotIncludeLaterOrUnknownStarts() {
        val now = Instant.parse("2026-10-31T03:30:00Z")
        fun scheduled(seconds: Long) = game(now.plusSeconds(seconds).toString(), "pre")
        assertEquals(SportsScheduledPhase.Pregame, scheduled(0).scheduledPhase(now))
        assertEquals(SportsScheduledPhase.Pregame, scheduled(3600).scheduledPhase(now))
        assertEquals(SportsScheduledPhase.Upcoming, scheduled(3601).scheduledPhase(now))
        assertEquals(SportsScheduledPhase.Upcoming, scheduled(86400).scheduledPhase(now))
        assertEquals(SportsScheduledPhase.Upcoming, scheduled(20).copy(date = "TBD").scheduledPhase(now))
        assertNull(scheduled(-1).scheduledPhase(now))
        assertNull(scheduled(30).copy(state = "in").scheduledPhase(now))
        assertNull(scheduled(30).copy(state = "post").scheduledPhase(now))
        val later = scheduled(3700)
        assertEquals(SportsScheduledPhase.Upcoming, later.scheduledPhase(now))
        assertEquals(SportsScheduledPhase.Pregame, later.scheduledPhase(now.plusSeconds(100)))
    }

    @Test fun todayKeepsOnlyPreviousLocalDayGamesThatAreStillLive() {
        val now = Instant.parse("2026-10-24T04:05:00Z") // 00:05 in Toronto.
        val today = LocalDate.of(2026, 10, 24)
        val live = game("2026-10-24T02:30:00Z") // Started at 22:30 yesterday locally.
        assertTrue(live.belongsToSportsDay(today, now, toronto))
        assertFalse(live.copy(state = "post").belongsToSportsDay(today, now, toronto))
        assertFalse(live.copy(state = "pre").belongsToSportsDay(today, now, toronto))
        assertFalse(live.copy(date = "2026-10-23T02:30:00Z").belongsToSportsDay(today, now, toronto))
        assertFalse(live.copy(date = "invalid").belongsToSportsDay(today, now, toronto))
        assertFalse(live.belongsToSportsDay(today.plusDays(1), now, toronto))
        assertTrue(live.copy(state = "post", date = "2026-10-24T04:01:00Z").belongsToSportsDay(today, now, toronto))
    }

    @Test fun carryoverUsesTheViewersLocalDayRatherThanUtcDate() {
        val now = Instant.parse("2026-10-24T07:05:00Z")
        val live = game("2026-10-24T05:30:00Z")
        assertTrue(live.belongsToSportsDay(LocalDate.of(2026, 10, 24), now, ZoneId.of("America/Los_Angeles")))
        // The same instant is already a normal Oct24 game in Tokyo, never an Oct25 game.
        assertTrue(live.belongsToSportsDay(LocalDate.of(2026, 10, 24), now, ZoneId.of("Asia/Tokyo")))
        assertFalse(live.belongsToSportsDay(LocalDate.of(2026, 10, 25), now, ZoneId.of("Asia/Tokyo")))
    }

    @Test fun springAndFallDstUseCalendarDaysInsteadOfTwentyFourHourSubtraction() {
        val springNow = Instant.parse("2026-03-09T04:05:00Z")
        assertTrue(game("2026-03-08T05:30:00Z").belongsToSportsDay(LocalDate.of(2026, 3, 9), springNow, toronto))
        val fallNow = Instant.parse("2026-11-02T05:05:00Z")
        val fallGame = game("2026-11-01T04:30:00Z") // More than24h ago, but still yesterday locally.
        assertTrue(fallGame.belongsToSportsDay(LocalDate.of(2026, 11, 2), fallNow, toronto))
        assertFalse(fallGame.copy(state = "post").belongsToSportsDay(LocalDate.of(2026, 11, 2), fallNow, toronto))
        assertTrue(game("2026-11-01T03:30:00Z").belongsToSportsDay(LocalDate.of(2026, 11, 1), Instant.parse("2026-11-01T06:30:00Z"), toronto))
    }

    @Test fun finalSnapshotsBeatCachedLiveCopiesBeforeFiltering() {
        val live = game("2026-10-24T02:30:00Z")
        val final = live.copy(state = "post", status = "Final")
        val now = Instant.parse("2026-10-24T04:05:00Z")
        listOf(listOf(live, final), listOf(final, live)).forEach { copies ->
            val merged = mergeSportsSnapshots(copies)
            assertEquals(listOf(final), merged)
            assertTrue(merged.none { it.belongsToSportsDay(LocalDate.of(2026, 10, 24), now, toronto) })
        }
    }

    @Test fun todayRollsForwardOrAcrossZonesWhileFutureSelectionsStayOnTheirDate() {
        val previous = LocalDate.of(2026, 10, 23)
        val today = previous.plusDays(1)
        assertEquals(today, sportsDayAfterRollover(previous, previous, today))
        assertEquals(previous, sportsDayAfterRollover(today, today, previous))
        assertEquals(today.plusDays(3), sportsDayAfterRollover(today.plusDays(3), previous, today))
        assertEquals(today.minusDays(2), sportsDayAfterRollover(previous.minusDays(1), previous, today))
        assertEquals(today.plusDays(13), sportsDayAfterRollover(today.plusDays(20), previous, today))
    }

    @Test fun finalSelectionSurvivesMidnightWhileLiveSelectionFollowsToday() {
        val previous = LocalDate.of(2026, 10, 23)
        val today = previous.plusDays(1)
        assertEquals(today, sportsDayAfterRollover(previous, previous, today, followToday = true))
        assertEquals(previous, sportsDayAfterRollover(previous, previous, today, followToday = false))
        assertEquals(today.minusDays(2), sportsDayAfterRollover(previous.minusDays(2), previous, today, followToday = false))
        assertEquals("Final", sportsStatusForSelectedDay(today.minusDays(1), today))
        assertEquals("Final", sportsStatusForSelectedDay(today.minusDays(2), today))
        assertEquals("Live", sportsStatusForSelectedDay(today, today))
        assertEquals("Upcoming", sportsStatusForSelectedDay(today.plusDays(1), today))
    }

    @Test fun pollingWakesAtLocalMidnightIncludingDstWeekends() {
        assertEquals(500L, nextSportsRefreshDelay(Instant.parse("2026-10-24T03:59:59.500Z"), toronto))
        assertEquals(250L, nextSportsRefreshDelay(Instant.parse("2026-03-08T04:59:59.750Z"), toronto))
        assertEquals(250L, nextSportsRefreshDelay(Instant.parse("2026-11-01T03:59:59.750Z"), toronto))
        assertEquals(60_000L, nextSportsRefreshDelay(Instant.parse("2026-11-01T05:59:59Z"), toronto))
        assertEquals(60_000L, nextSportsRefreshDelay(Instant.parse("2026-03-08T06:59:59Z"), toronto))
    }

    @Test fun retainedYesterdaySnapshotDropsFinalsWhileWaitingForTheMidnightRefresh() {
        val live = game("2026-10-24T02:30:00Z")
        val final = live.copy(id = "finished", state = "post")
        val cached = listOf(live, final)
        assertEquals(listOf(live), cached.forSportsDay(LocalDate.of(2026, 10, 24), Instant.parse("2026-10-24T04:05:00Z"), toronto))
    }

    @Test fun publicScheduleIncludesThePreviousLocalDayEvenAtPositiveUtcEdges() = runBlocking {
        val today = LocalDate.of(2026, 10, 25)
        val now = Instant.parse("2026-10-24T11:05:00Z") // Auckland00:05, UTC+13.
        val urls = mutableListOf<String>()
        val result = loadSportsSchedule(League.NBA, today, retryDelayMillis = 0, now = now, zone = ZoneId.of("Pacific/Auckland")) { url ->
            urls.add(url)
            if (url.contains("dates=20261023&")) """{"events":[${event("live", "2026-10-23T23:30:00Z", "in")},${event("finished", "2026-10-23T23:30:00Z", "post")}]}"""
            else "{\"events\":[]}"
        }
        assertEquals(4, urls.size)
        assertTrue(urls.any { it.contains("dates=20261023&") })
        assertEquals(listOf("live"), result.games.map { it.id })
        assertFalse(result.partial)
    }

    @Test fun backendTodayRangeIncludesYesterdayAndFiltersUnrelatedFinals() = runBlocking {
        val urls = mutableListOf<String>()
        val now = Instant.parse("2026-10-24T04:05:00Z")
        val result = loadSportsSchedule(League.NBA, LocalDate.of(2026, 10, 24), "https://example.com", 0, now, toronto) { url ->
            urls.add(url)
            """{"games":[${backend("live", "in")},${backend("finished", "post")},${backend("not-started", "pre")}],"failedDates":[]}"""
        }
        assertEquals(1, urls.size)
        assertTrue(urls.single().contains("start=2026-10-23&end=2026-10-24"))
        assertEquals(listOf("live"), result.games.map { it.id })
    }

    @Test fun calendarAddsTodayMarkerOnlyForOngoingOvernightGames() = runBlocking {
        val today = LocalDate.of(2026, 10, 24)
        val now = Instant.parse("2026-10-24T04:05:00Z")
        val result = loadCalendarEvents(today, now, toronto) { url ->
            if (url.contains("/nba/") && url.contains("dates=20261023&"))
                """{"events":[${event("live", "2026-10-24T02:30:00Z", "in")}]}"""
            else if (url.contains("/nhl/") && url.contains("dates=20261023&"))
                """{"events":[${event("final", "2026-10-24T02:30:00Z", "post")}]}"""
            else if (url.contains("league=cfl")) """{"dates":[],"partial":false}"""
            else "{\"events\":[]}"
        }
        assertEquals(setOf(League.NBA), result.days[today])
        assertEquals("The historical calendar retains both games on the day they started.",
            setOf(League.NBA, League.NHL), result.days[today.minusDays(1)])
        assertTrue(result.unavailable.isEmpty())
    }

    private fun event(id: String, start: String, state: String) = JSONObject("""{"id":"$id","date":"$start","competitions":[{"status":{"type":{"state":"$state"}},"competitors":[{"homeAway":"home","team":{"id":"1","displayName":"Home"}},{"homeAway":"away","team":{"id":"2","displayName":"Away"}}]}]}""")
    private fun backend(id: String, state: String) = """{"id":"$id","date":"2026-10-24T02:30:00Z","state":"$state","homeTeam":{"id":"1","name":"Home"},"awayTeam":{"id":"2","name":"Away"}}"""
}
