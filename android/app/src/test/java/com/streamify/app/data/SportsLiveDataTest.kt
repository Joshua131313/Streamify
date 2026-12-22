package com.streamify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

class SportsLiveDataTest {
    @Test fun footballFieldFlipsWithPossessionWithoutMovingThePhysicalYardLine() {
        for (league in listOf(League.NFL, League.NCAAF)) {
            val away = parseESPN(event(situation = """{"possession":"2","possessionText":"CIN 27"}"""), league)!!.footballFieldPosition!!
            val home = parseESPN(event(situation = """{"possession":"1","possessionText":"CIN 27"}"""), league)!!.footballFieldPosition!!
            assertTrue(away.advancesRight); assertFalse(home.advancesRight)
            assertEquals(.27, away.ballPosition, .0001)
            assertEquals(away.ballPosition, home.ballPosition, .0001)
            assertEquals(0.0, away.fillStart, .0001)
            assertEquals(home.ballPosition, home.fillStart, .0001)
            assertEquals(1.0, home.fillStart + home.progress, .0001)
            for (id in listOf("1", "2")) {
                val midfield = parseESPN(event(situation = """{"possession":"$id","possessionText":"50"}"""), league)!!.footballFieldPosition!!
                assertEquals(.5, midfield.ballPosition, .0001)
            }
            assertNull(parseESPN(event(situation = """{"possessionText":"CIN 27"}"""), league)!!.footballFieldPosition)
        }
        assertNull(game(League.NBA).footballFieldPosition)
    }

    private val day = LocalDate.of(2026, 10, 25)
    private val now = Instant.parse("2026-10-25T23:00:00Z")
    private fun event(state: String = "in", situation: String = "{}", period: Int = 2): JSONObject = JSONObject("""
        {"id":"123","date":"2026-10-25T22:00:00Z","competitions":[{
          "status":{"type":{"state":"$state","shortDetail":"Q2 7:06"},"period":$period,"displayClock":"7:06","periodPrefix":"Bottom"},
          "situation":$situation,"competitors":[
            {"homeAway":"home","score":"10","team":{"id":"1","displayName":"Baltimore Ravens","abbreviation":"BAL","color":"241773"}},
            {"homeAway":"away","score":"7","team":{"id":"2","displayName":"Cincinnati Bengals","abbreviation":"CIN","color":"fb4f14"}}
          ]}]}
        """)
    private fun game(league: League = League.NFL) = parseESPN(event(), league)!!

    @Test fun footballProgressUsesKnownPossessionAndNamedFieldSide() {
        val own = parseESPN(event(situation = """{"possession":"2","shortDownDistanceText":"3rd & 3","possessionText":"CIN 46","yardLine":54}"""), League.NFL)!!
        assertEquals("2", own.possessionTeam?.id)
        assertEquals("1", own.possessionOpponent?.id)
        assertEquals(.46, own.liveSituation!!.fieldProgress!!, .0001)
        assertEquals("3rd & 3", own.liveSituation!!.downDistance)
        val opponent = parseESPN(event(situation = """{"possession":{"team":{"id":"2"}},"possessionText":"BAL 4"}"""), League.NCAAF)!!
        assertEquals(.96, opponent.liveSituation!!.fieldProgress!!, .0001)
        val unknown = parseESPN(event(situation = """{"yardLine":54,"lastPlay":{"team":{"id":"2"}}}"""), League.NFL)!!
        assertNull(unknown.possessionTeam); assertNull(unknown.liveSituation!!.fieldProgress)
        assertEquals("FB4F14", own.away.primaryColorHex)
    }

    @Test fun possessionFlagsMustBeExplicitUnambiguousAndSupported() {
        val raw = event()
        val competition = raw.getJSONArray("competitions").getJSONObject(0)
        val home = competition.getJSONArray("competitors").getJSONObject(0)
        val away = competition.getJSONArray("competitors").getJSONObject(1)
        home.put("possession", true)
        assertEquals("1", parseESPN(raw, League.NBA)!!.possessionTeam?.id)
        assertEquals("1", parseESPN(raw, League.WNBA)!!.possessionTeam?.id)
        assertNull(parseESPN(raw, League.NHL)!!.possessionTeam)
        competition.put("possessionArrowAvailable", false)
        assertEquals("1", parseESPN(raw, League.NBA)!!.possessionTeam?.id)
        assertEquals("1", parseESPN(raw, League.WNBA)!!.possessionTeam?.id)
        competition.remove("possessionArrowAvailable")
        away.put("possession", true)
        assertNull(parseESPN(raw, League.NBA)!!.possessionTeam)
        away.put("possession", false)
        assertNull(parseESPN(raw, League.NBA, JSONObject("""{"possession":"2"}"""))!!.possessionTeam)
        home.put("possession", "true")
        assertNull(parseESPN(raw, League.NBA)!!.possessionTeam)
    }

    @Test fun baseballPreservesUnknownEmptyOccupiedAndBoundedCounts() {
        val live = parseESPN(event(situation = """{"onFirst":{"playerId":42},"onSecond":false,"onThird":{"athlete":{"${'$'}ref":"http://sports.core.api.espn.com/v2/sports/baseball/leagues/mlb/athletes/99"}},"balls":2,"strikes":"1","outs":0}""", period = 7), League.MLB)!!
        assertEquals(true, live.baseball!!.first); assertEquals(false, live.baseball!!.second); assertEquals(true, live.baseball!!.third)
        assertTrue(live.baseball!!.hasBaseData)
        assertEquals(7, live.baseball!!.inning); assertEquals(BaseballInningHalf.BOTTOM, live.baseball!!.half)
        assertEquals(0, live.baseball!!.outs); assertNull(live.liveSituation!!.clock); assertNull(live.possessionTeam)
        val malformed = parseBaseball(JSONObject("""{"onFirst":"false","onSecond":0,"onThird":{},"balls":5,"strikes":1.2,"outs":true}"""), true)!!
        assertFalse(malformed.hasBaseData); assertNull(malformed.balls); assertNull(malformed.strikes); assertNull(malformed.outs)
        assertNull(parseESPN(event(state = "post", situation = """{"onFirst":true}"""), League.MLB)!!.baseball)
        assertNull(parseESPN(event(state = "pre", situation = """{"possession":"1"}"""), League.NFL)!!.liveSituation)
    }

    @Test fun snapshotsRespectIdentityFinalityAndPreservePresentation() {
        val original = game().copy(home = game().home.copy(logo = "https://example.test/logo", record = "4-1"))
        val next = original.copy(state = "post", home = original.home.copy(score = "20", logo = "", record = "", primaryColorHex = null), liveSituation = null)
        val fresh = applyLiveSnapshots(listOf(original), listOf(next)).single()
        assertEquals("post", fresh.state); assertEquals("20", fresh.home.score)
        assertEquals(original.home.logo, fresh.home.logo); assertEquals("241773", fresh.home.primaryColorHex)
        assertEquals(original, applyLiveSnapshots(listOf(original), listOf(next.copy(home = next.home.copy(id = "wrong")))).single())
        assertEquals(next, applyLiveSnapshots(listOf(next), listOf(original)).single())
        assertEquals("AABBCC", sportsTeamColor(" #aabbcc "))
        assertNull(sportsTeamColor("red")); assertNull(sportsTeamColor("AABBCCFF"))
    }

    @Test fun enrichmentCachesAndFailureKeepsValidScoreboard() = runBlocking {
        var calls = 0
        val data = event(situation = """{"possession":"2","possessionText":"CIN 46"}""")
        val service = SportsLiveEnricher(fetch = { calls++; JSONObject().put("events", JSONArray().put(data)).toString() }, now = { now }, zone = ZoneOffset.UTC)
        val first = service.enrich(listOf(game()), day)
        assertEquals("2", first.single().possessionTeam?.id)
        assertEquals(first, service.enrich(listOf(game()), day)); assertEquals(1, calls)
        service.enrich(listOf(game()), day, refresh = true); assertEquals(2, calls)
        val failed = SportsLiveEnricher(fetch = { throw IOException("unavailable") }, now = { now }, zone = ZoneOffset.UTC)
        assertEquals(listOf(game()), failed.enrich(listOf(game()), day))
    }

    @Test fun summaryUsesTopLevelSituationAndCachedCoreBases() = runBlocking {
        var coreRequests = 0
        val service = SportsLiveEnricher(fetch = { url ->
            assertTrue(url.startsWith("https://sports.core.api.espn.com/")); coreRequests++
            """{"onFirst":{"playerId":42},"onSecond":false,"onThird":true,"outs":2}"""
        }, now = { now })
        val summary = JSONObject().put("header", event(period = 7)).put("situation", JSONObject("""{"balls":2}"""))
        val result = service.summaryGame(summary, game(League.MLB))!!
        assertEquals(true, result.baseball!!.first); assertEquals(false, result.baseball!!.second)
        assertEquals(2, result.baseball!!.balls); assertEquals(2, result.baseball!!.outs)
        service.summaryGame(summary, game(League.MLB)); assertEquals(1, coreRequests)
        assertNull(service.summaryGame(summary, game(League.MLB).copy(id = "456")))
    }

    @Test fun cancellationPropagatesAndRequestsStayBounded() = runBlocking {
        val cancelled = SportsLiveEnricher(fetch = { throw CancellationException("stop") })
        try { cancelled.enrich(listOf(game()), day); fail("Cancellation must propagate") } catch (_: CancellationException) { }
        val active = AtomicInteger(); val highest = AtomicInteger()
        val service = SportsLiveEnricher(fetch = {
            val current = active.incrementAndGet(); highest.updateAndGet { maxOf(it, current) }
            delay(20); active.decrementAndGet(); "{}"
        })
        (1..9).map { async { service.get("https://example.test/$it") } }.awaitAll()
        assertEquals(3, highest.get())
    }

    @Test fun scoringUsesPeriodIdentityAndStatisticsKeepFeedLabelsAndOrder() {
        val header = event()
        val teams = header.getJSONArray("competitions").getJSONObject(0).getJSONArray("competitors")
        teams.getJSONObject(0).put("linescores", JSONArray("""[{"period":1,"value":10},{"period":3,"displayValue":"8"}]"""))
        teams.getJSONObject(1).put("linescores", JSONArray("""[{"period":1,"value":7},{"period":2,"value":4}]"""))
        val box = JSONObject("""{"teams":[{"team":{"id":"2"},"statistics":[{"name":"rebounds","displayName":"Rebounds","displayValue":"8"},{"name":"assists","abbreviation":"AST","displayValue":"3"}]},{"team":{"id":"1"},"statistics":[{"name":"rebounds","displayValue":"7"}]}]}""")
        val center = parseGameCenter(JSONObject().put("header", header).put("boxscore", box), game(League.NBA))
        assertEquals(listOf(1, 2, 3), center.scoring.map { it.period })
        assertEquals("—", center.scoring[1].home); assertEquals("—", center.scoring[2].away)
        assertEquals(listOf("Rebounds", "AST"), center.stats.map { it.label })
        assertEquals("—", center.stats[1].home)
        assertTrue(parseGameCenter(JSONObject().put("header", header).put("boxscore", box), game(League.NBA).copy(id = "other")).stats.isEmpty())
    }
}
