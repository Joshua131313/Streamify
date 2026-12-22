package com.streamify.app.data

import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.time.Instant

class GameCenterDataTest {
    private fun game(league:League=League.NBA)=Game("401123456",league,"2026-10-26T23:00:00Z","in","P2 8:42",
        Team("1","Boston","BOS","","2",""),Team("2","Toronto","TOR","","3",""),"","","")
    @Test fun playGroupsKeepChronologyOvertimeAndDeduplicateDriveCopies() {
        val raw=JSONObject("""{"plays":[{"id":"b","sequenceNumber":2,"period":{"number":2},"text":"Second play"},{"id":"a","sequenceNumber":1,"period":{"number":1},"text":"First play"}],"drives":{"previous":[{"plays":[{"id":"a","period":{"number":1},"text":"First play"}]}],"current":{"plays":[{"id":"c","period":{"number":5},"sequenceNumber":3,"text":"Overtime"}]}}}""")
        val groups=parseGamePlays(raw)
        assertEquals(listOf(1,2,5),groups.map {it.number})
        assertEquals(listOf("a","b","c"),groups.flatMap {it.plays}.map {it.id})
        assertEquals("Overtime",League.NHL.periodTitle(4))
    }
    @Test fun playerStatsKeepMissingValuesAlignedAndDoNotInventZerosForDNP() {
        val raw=JSONObject("""{"boxscore":{"players":[{"team":{"id":"1"},"statistics":[{"labels":["MIN","PTS","REB"],"athletes":[{"athlete":{"id":"p1","displayName":"One"},"stats":["32","25"]},{"athlete":{"id":"p2","displayName":"Two"},"didNotPlay":true,"stats":[]}]}]}]}}""")
        val group=parsePlayerStatistics(raw,game()).single()
        assertEquals(listOf("32","25","—"),group.players[0].values)
        assertEquals(listOf("—","—","—"),group.players[1].values)
        assertTrue(group.players[1].didNotPlay)
    }
    @Test fun hockeyTagUsesExplicitPowerPlayAndDoesNotConfuseEmptyNetWithPowerPlay() {
        val g=game(League.NHL)
        val raw=JSONObject("""{"gameState":"LIVE","startTimeUTC":"2026-10-26T23:00:00Z","awayTeam":{"abbrev":"TOR"},"homeTeam":{"abbrev":"BOS"},"situation":{"awayTeam":{"strength":5,"situationDescriptions":["PP"]},"homeTeam":{"strength":4},"timeRemaining":"0:42"}}""")
        val state=parseHockeySituation(raw,g,Instant.parse("2026-10-26T23:30:00Z"))!!
        assertEquals("5 on 4 TOR PP 0:42",g.copy(liveSituation=SportsLiveSituation(hockey=state)).hockeySummary)
        raw.remove("situation");raw.put("situationCode","0651")
        val empty=parseHockeySituation(raw,g,Instant.now())!!
        assertNull(empty.powerPlayTeamId)
        assertEquals("6 on 5 TOR EN",g.copy(liveSituation=SportsLiveSituation(hockey=empty)).hockeySummary)
        raw.getJSONObject("awayTeam").put("abbrev","OTHER")
        assertNull(parseHockeySituation(raw,g,Instant.now()))
    }
    @Test fun alertTopicsAndRoutesRejectUnknownLeaguesAndInjectedIdentities() {
        assertEquals("streamify_live_nba_2",sportsAlertTopic("NBA:2"))
        assertEquals("streamify_live_wnba_ny",sportsAlertTopic("WNBA:NY"))
        assertNull(sportsAlertTopic("NBA:a' in topics"))
        assertEquals("401123456",parseSportsAlertRoute("streamify://sports/watch?league=nba&event=401123456")?.event)
        assertNull(parseSportsAlertRoute("https://sports/watch?league=nba&event=401123456"))
        assertNull(parseSportsAlertRoute("streamify://sports/watch?league=nba&event=1&event=2"))
    }
}
