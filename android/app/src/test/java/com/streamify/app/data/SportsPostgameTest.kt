package com.streamify.app.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class SportsPostgameTest {
    private val finish = Instant.parse("2026-11-16T00:05:00Z")
    private val start = finish.minusSeconds(7200)
    private val live = Game("game", League.NBA, start.toString(), "in", "Q4",
        Team("1", "Toronto", "TOR", "", "101", ""), Team("2", "Boston", "BOS", "", "99", ""), "", "", "")
    private val final = live.copy(state = "post", status = "Final")

    @Test fun confirmedFinalIsWatchableUntilExactlyThirtyMinutesAfterTheEnd() {
        val game = final.copy(endedAt = finish.toString())
        assertFalse(game.canWatch(finish.minusNanos(1)))
        assertTrue(game.canWatch(finish))
        assertTrue(game.canWatch(finish.plusSeconds(1800).minusNanos(1)))
        assertFalse(game.canWatch(finish.plusSeconds(1800)))
        assertFalse(final.canWatch(finish))
        assertFalse(game.copy(endedAt = start.toString()).canWatch(finish))
        assertFalse(game.copy(endedAt = "bad").canWatch(finish))
        assertFalse(game.copy(status = "Abandoned").canWatch(finish))
        assertFalse(game.copy(status = "Cancelled").canWatch(finish))
    }

    @Test fun recentLiveObservationIsRequiredAndRepeatedFinalsDoNotMoveTheDeadline() {
        val observer = SportsFinishObserver()
        observer.observe(live, finish.minusSeconds(240))
        val result = observer.observe(final, finish)
        assertEquals(finish.toString(), result.endedAt)
        assertEquals("post", result.state)
        assertEquals(result, observer.observe(live, finish.plusSeconds(15)))
        assertEquals(result, observer.observe(final, finish.plusSeconds(1000)))
        assertFalse(observer.observe(final, finish.plusSeconds(1800)).canWatch(finish.plusSeconds(1800)))
        assertFalse(observer.observe(final.copy(date = start.plusSeconds(2).toString()), finish).canWatch(finish))
        val old = SportsFinishObserver()
        old.observe(live, finish.minusSeconds(601))
        assertNull(old.observe(final, finish).endedAt)
        assertNull(SportsFinishObserver().observe(final, finish).endedAt)
    }

    @Test fun authenticSummaryEndTakesPrecedenceOverObservationAndScheduledMetadata() {
        val summary = JSONObject("""{
          "meta":{"gameState":"post","lastPlayWallClock":"${finish.plusSeconds(10)}"},
          "drives":{"previous":[{"plays":[{"text":"End Game","wallclock":"$finish"}]}]}
        }""")
        assertEquals(finish.toString(), final.withSummaryEnd(summary, finish.plusSeconds(30)).endedAt)
        assertEquals(finish.plusSeconds(10).toString(), final.withSummaryEnd(summary.removeDrives(), finish.plusSeconds(30)).endedAt)
        summary.getJSONObject("meta").put("gameState", "in")
        assertNull(final.withSummaryEnd(summary, finish.plusSeconds(30)).endedAt)
        val cancelled = JSONObject("""{"name":"STATUS_CANCELED","shortDetail":"Final"}""")
        assertTrue(sportsResultDetail(cancelled).isUnplayedResult())
    }

    @Test fun aRecentFinalCanStillAppearAfterMidnightWithoutTurningBackIntoALiveGame() {
        val game = final.copy(endedAt = finish.toString())
        val day = finish.atOffset(ZoneOffset.UTC).toLocalDate()
        assertEquals(listOf(game), listOf(game).forSportsDay(day, finish.plusSeconds(5), ZoneOffset.UTC))
        assertTrue(listOf(game).forSportsDay(day, finish.plusSeconds(1800), ZoneOffset.UTC).isEmpty())
        assertEquals(listOf(game), mergeSportsSnapshots(listOf(game, final)))
    }

    @Test fun competitionEndRequiresProviderEvidenceOfCompletion() {
        val competition = JSONObject("""{"endDate":"$finish"}""")
        val status = JSONObject("""{"type":{"name":"STATUS_FINAL","state":"post","completed":true}}""")
        assertEquals(finish.toString(), final.withCompetitionEnd(competition, status, finish).endedAt)
        assertNull(live.withCompetitionEnd(competition, status, finish).endedAt)
        val nonCompleted = JSONObject("""{"type":{"name":"STATUS_DELAYED","state":"post","completed":false}}""")
        assertNull(final.copy(status = "Delayed").withCompetitionEnd(competition, nonCompleted, finish).endedAt)
        assertNull(final.withCompetitionEnd(competition, status, finish.minusSeconds(1)).endedAt)
    }

    @Test fun previouslyResolvedSourcesStaySpecificToTheGameAndStopAtTheDeadline() {
        val cache = RecentSportsSources()
        val urls = listOf(Stream("Source", "https://example.com/game"))
        val game = final.copy(endedAt = finish.toString())
        cache.remember(live, urls, finish.minusSeconds(5400))
        assertEquals(urls, cache.postgame(game, finish.plusSeconds(180)))
        assertTrue(cache.postgame(game.copy(league = League.WNBA), finish.plusSeconds(180)).isEmpty())
        assertTrue(cache.postgame(game.copy(date = start.plusSeconds(600).toString()), finish.plusSeconds(180)).isEmpty())
        assertTrue(cache.postgame(game, finish.plusSeconds(1800)).isEmpty())
    }

    private fun JSONObject.removeDrives() = apply { remove("drives") }
}
