package com.streamify.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class CflDataTest {
    private val match = """
        {"id":"6676","league":"cfl","date":"2026-11-15T23:00:00Z","state":"in","detail":"Q3 8:16",
         "period":3,"clock":"8:16","periodCount":4,"venue":"McMahon Stadium","broadcast":"TSN","round":"Grey Cup",
         "link":"https://cfl.ca/games/6676/",
         "teams":[
           {"id":"11","name":"Montreal Alouettes","abbrev":"MTL","homeAway":"away","score":"14","linescores":["7","7","0"],
            "stats":[{"name":"yards","label":"Total yards","value":"189"}]},
           {"id":"7","name":"Edmonton Elks","abbrev":"EDM","homeAway":"home","score":"10","linescores":["3","7","0"],
            "stats":[{"name":"yards","label":"Total yards","value":"171"}]}
         ],
         "situation":{"possession":"11","downDistanceText":"3rd & 1","possessionText":"EDM 52","lastPlay":"A completed pass."},
         "broadcastLinks":[{"label":"TSN","url":"https://www.tsn.ca/live"},
                           {"label":"Invalid","url":"https://www.tsn.ca.example.test/live"}]}
    """.trimIndent()
    private val start = Instant.parse("2026-11-15T23:00:00Z")

    @Test fun workerFixtureUsesOfficialCflIdentityAndSeesOnlyConfirmedBroadcasts() {
        val center = parseCflCenter(JSONObject(match))!!
        assertEquals("CFL:6676", center.game.key)
        assertEquals("Grey Cup", center.game.round)
        assertEquals("MTL-EDM", chatRoomId(center.game))
        assertEquals("cfl", League.CFL.profileKey)
        assertEquals("Quarter 3", center.scoring.last().label)
        assertEquals(StatRow("Total yards", "189", "171"), center.stats.single())
        assertEquals("A completed pass.", center.latest)
        assertEquals(listOf(SportsBroadcastLink("TSN", "https://www.tsn.ca/live")), center.game.broadcastLinks)
        assertTrue(center.game.matchesSportsSearch("grey cup montreal"))
        assertNull(parseCflGame(JSONObject(match).put("league", "nfl")))
    }

    @Test fun cflFieldUsesThreeDownsAndSeasonSpecificMidfieldWithNoInventedPossession() {
        val raw = JSONObject(match)
        val game = parseCflGame(raw)!!
        assertEquals("11", game.possessionTeam?.id)
        assertEquals("8:16", game.liveSituation?.clock)
        assertEquals("3rd & 1", game.liveSituation?.downDistance)
        assertEquals(58.0 / 110, game.footballFieldPosition!!.progress, .0001)
        val situation = raw.getJSONObject("situation")
        situation.put("possessionText", "55").put("downDistanceText", "4th & 1")
        assertEquals(.5, parseCflGame(raw)!!.footballFieldPosition!!.progress, .0001)
        assertNull(parseCflGame(raw)!!.liveSituation?.downDistance)
        raw.put("date", "2027-06-25T23:00:00Z")
        assertNull(parseCflGame(raw)!!.footballFieldPosition)
        situation.put("possessionText", "50")
        assertEquals(.5, parseCflGame(raw)!!.footballFieldPosition!!.progress, .0001)
        situation.remove("possession")
        assertNull(parseCflGame(raw)!!.footballFieldPosition)
        assertNull(parseCflGame(raw.put("state", "post"))!!.liveSituation)
    }

    @Test fun scheduleUsesLeagueDateAndKeepsOnlyOneCurrentFixture() = runBlocking {
        val zone = ZoneId.of("America/Toronto")
        val requested = mutableListOf<String>()
        val yesterday = JSONObject(match).put("id", "6674").put("date", "2026-11-15T03:00:00Z")
        val today = LocalDate.parse("2026-11-15")
        val schedule = loadSportsSchedule(League.CFL, today, "https://unused.example", now = start, zone = zone) { url ->
            requested += url
            when {
                url.endsWith("20261114") -> "[${JSONObject(yesterday.toString()).put("state", "post")}]"
                url.endsWith("20261115") -> "[$match,$yesterday]"
                else -> throw IOException("Unexpected schedule URL")
            }
        }
        assertFalse(schedule.partial)
        assertEquals(listOf("6676"), schedule.games.map { it.id })
        assertEquals(setOf("20261114", "20261115"),
            requested.map { it.substringAfter("date=") }.toSet())
        assertTrue(requested.all { it.startsWith("https://streamify.watch/api/scores?league=cfl&date=") })
    }

    @Test fun scheduleInUtcIncludesCanadianEveningGamesAfterLocalMidnight() = runBlocking {
        val day = LocalDate.parse("2026-11-16")
        val final = JSONObject(match).put("date", "2026-11-16T03:00:00Z").put("state", "post")
        val schedule = CflData.schedule(day, start.plusSeconds(172_800), ZoneOffset.UTC) { url ->
            when (url.substringAfter("date=")) {
                "20261115" -> "[$final]"
                "20261116" -> "[]"
                else -> throw IOException("Unexpected schedule URL")
            }
        }
        assertFalse(schedule.partial)
        assertEquals(listOf("6676"), schedule.games.map { it.id })
    }

    @Test fun publishedSourcesUseExactWorkerGameIdAndSkipFinals() = runBlocking {
        val game = parseCflGame(JSONObject(match))!!
        var requests = 0
        val load: suspend (String) -> String = { url ->
            requests++
            assertEquals("https://streamify.watch/api/streams?league=cfl&gameId=6676", url)
            """[{"label":"CFL service","embedUrl":"https://player.example/game/6676"},{"label":"Unsafe","embedUrl":"https://user@evil.example/"}]"""
        }
        assertEquals(listOf(Stream("CFL service", "https://player.example/game/6676")), CflData.streams(game, load, start))
        assertTrue(CflData.streams(game.copy(state = "post"), load, start).isEmpty())
        assertEquals(1, requests)
        assertTrue(providerLeagueMatches("Canadian Football League", League.CFL))
        assertFalse(providerLeagueMatches("NFL", League.CFL))
        assertFalse(providerLeagueMatches("Canadian Football League", League.NFL))
    }

    @Test fun calendarPreservesTheOfficialFixtureInstantAndThePartialFlag() = runBlocking {
        val day = LocalDate.parse("2026-11-15")
        val result = CflData.calendar(day, day.plusDays(3), ZoneId.of("America/Toronto")) { url ->
            assertEquals("https://streamify.watch/api/calendar?league=cfl&date=20261115-20261118", url)
            """{"dates":["2026-11-15T23:00:00Z","invalid"],"partial":true}"""
        }
        assertEquals(listOf(start) to true, result)
        assertEquals(day, result.first.single().atOffset(ZoneOffset.UTC).toLocalDate())
    }
}
