package com.streamify.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class CollegeBasketballTest {
    private val day = LocalDate.of(2026, 11, 2)
    private val start = Instant.parse("2026-11-02T23:00:00Z")
    private val leagues = listOf(League.NCAAM, League.NCAAW)
    private fun event(id: String = "401920912", league: League = League.NCAAM) = JSONObject("""
        {"id":"$id","date":"2026-11-02T23:00Z","competitions":[{
          "format":{"regulation":{"periods":${if (league == League.NCAAM) 2 else 4}}},
          "status":{"type":{"state":"in","shortDetail":"Live"},"period":2,"displayClock":"7:06"},
          "competitors":[
            {"homeAway":"home","score":"42","curatedRank":{"current":5},"possession":true,
             "linescores":[{"period":1,"value":30},{"period":2,"value":12}],
             "records":[{"summary":"5-0"}],
             "team":{"id":"150","displayName":"Duke Blue Devils","location":"Duke","shortDisplayName":"Duke","name":"Blue Devils","abbreviation":"DUKE","color":"003087"}},
            {"homeAway":"away","score":"40","curatedRank":{"current":99},
             "linescores":[{"period":1,"value":28},{"period":2,"value":12}],
             "team":{"id":"153","displayName":"North Carolina Tar Heels","location":"North Carolina","shortDisplayName":"UNC","name":"Tar Heels","abbreviation":"UNC","color":"7bafd4"}}
          ]}]}
    """)
    private fun game(league: League = League.NCAAM) = parseESPN(event(league = league), league)!!

    @Test fun separatePrimaryEspnRoutesFetchAllDivisionOneGamesAndKeepProfessionalEndpoints() {
        for ((league, slug) in listOf(League.NCAAM to "mens-college-basketball", League.NCAAW to "womens-college-basketball")) {
            assertEquals("https://site.api.espn.com/apis/site/v2/sports/basketball/$slug", league.espnBaseUrl)
            assertEquals(listOf("${league.espnBaseUrl}/scoreboard?dates=20261102&groups=50&limit=1000"), league.scoreboardUrls(day))
            assertEquals("${league.espnBaseUrl}/teams/150/roster?limit=1000", league.rosterUrl("150"))
            assertEquals(slug, league.profileKey)
            assertTrue(league in sportsLeagueDisplayOrder)
        }
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/basketball/nba", League.NBA.espnBaseUrl)
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/basketball/wnba", League.WNBA.espnBaseUrl)
    }

    @Test fun capturedEspnRankedMensAndWomensEventsKeepRealSchoolIdentityRankAndRegulationFormat() {
        for ((league, expectedID, expectedHome) in listOf(
            Triple(League.NCAAM, "401906769", "Florida Gators"),
            Triple(League.NCAAW, "401918849", "South Carolina Gamecocks"))) {
            val raw = JSONObject(javaClass.getResourceAsStream("/college-basketball/${league.espnSlug}.json")!!.bufferedReader().use { it.readText() })
            val event = raw.getJSONArray("events").getJSONObject(0)
            val game = parseESPN(event, league)!!
            assertEquals(expectedID, game.id)
            assertEquals(expectedHome, game.home.name)
            assertEquals(1, game.home.rank)
            assertTrue(game.away.rank!! in 1..25)
            assertEquals(if (league == League.NCAAM) 2 else 4,
                event.getJSONArray("competitions").getJSONObject(0).getJSONObject("format").getJSONObject("regulation").getInt("periods"))
            assertEquals("${league.name}-$expectedID", chatRoomId(game))
        }
    }

    @Test fun scheduleBypassesUnsupportedBackendAndRetainsUnrankedSchoolsAndLeagueIdentity() = runBlocking {
        for (league in leagues) {
            val requests = mutableListOf<String>()
            val schedule = loadSportsSchedule(league, day, backend = "https://old-backend.example", now = start.minusSeconds(86400), zone = ZoneOffset.UTC) { url ->
                requests += url
                assertTrue(url.startsWith(league.espnBaseUrl))
                if (url.contains("dates=20261102&")) JSONObject().put("events", JSONArray().put(event(league = league))).toString() else "{\"events\":[]}"
            }
            assertEquals(3, requests.size)
            val game = schedule.games.single()
            assertEquals("${league.name}:401920912", game.key)
            assertEquals(5, game.home.rank)
            assertNull(game.away.rank)
            assertEquals("#5 Duke Blue Devils", game.home.rankedName())
            assertEquals("North Carolina Tar Heels", game.away.rankedName())
            assertEquals("150", game.possessionTeam?.id)
            assertTrue(game.matchesSportsSearch("college basketball"))
            assertFalse(schedule.partial)
        }
    }

    @Test fun regulationAndOvertimeLabelsUseMensHalvesAndWomensQuarters() {
        assertEquals("Half 2", League.NCAAM.periodTitle(2))
        assertEquals("Overtime", League.NCAAM.periodTitle(3))
        assertEquals("Overtime 2", League.NCAAM.periodTitle(4))
        assertEquals("H2", League.NCAAM.scoringPeriodLabel(2))
        assertEquals("OT", League.NCAAM.scoringPeriodLabel(3))
        assertEquals("Quarter 4", League.NCAAW.periodTitle(4))
        assertEquals("Overtime", League.NCAAW.periodTitle(5))
        assertEquals("Q4", League.NCAAW.scoringPeriodLabel(4))
        assertEquals("OT2", League.NCAAW.scoringPeriodLabel(6))
        val center = parseGameCenter(JSONObject().put("header", event()), game())
        assertEquals(listOf("Half 1", "Half 2"), center.scoring.map { it.label })
    }

    @Test fun explicitNcaaProviderLabelsCannotConflateGenderOrProfessionalBasketball() {
        for (label in listOf("NCAAM", "NCAA Men's Basketball", "Men's College Basketball", "NCAAB", "CBB")) {
            assertTrue(label, providerLeagueMatches(label, League.NCAAM))
            assertFalse(label, providerLeagueMatches(label, League.NCAAW))
            assertFalse(label, providerLeagueMatches(label, League.NBA))
        }
        for (label in listOf("NCAAW", "NCAA Women's Basketball", "Women's College Basketball", "WNCAAB", "WCBB")) {
            assertTrue(label, providerLeagueMatches(label, League.NCAAW))
            assertFalse(label, providerLeagueMatches(label, League.NCAAM))
            assertFalse(label, providerLeagueMatches(label, League.WNBA))
        }
        for (league in leagues) {
            for (label in listOf("NBA", "WNBA", "NCAA Football", "NCAA Division 1"))
                assertFalse(label, providerLeagueMatches(label, league, "Basketball"))
            assertFalse(providerLeagueMatches(league.name, league, "American Football"))
            assertTrue(providerTeamsMatch("#5 Duke", "UNC", game(league)))
            assertFalse(providerTeamsMatch("Blue Devils", "Tar Heels", game(league)))
            assertFalse(providerTeamsMatch("Duke State", "North Carolina", game(league)))
        }
    }

    @Test fun matchoraAndStreamFreeRequireTheirPublishedCollegeGenderAndExactOpponents() {
        for (league in leagues) {
            val game = game(league)
            val item = JSONObject().put("id", "2601717").put("sport", "Basketball").put("league", league.name)
                .put("home", "Duke").put("away", "North Carolina").put("kickoff", start.epochSecond)
                .put("finished", false).put("channel_count", 1).put("embed_url", "https://matchora.pro/embed/match/2601717")
                .put("channels", JSONArray().put(JSONObject().put("id", "836356").put("name", "Published channel")
                    .put("embed_url", "https://matchora.pro/embed/channel/836356")))
            assertTrue(matchoraEventMatches(item, game, start))
            assertEquals(2, matchoraSources(item).size)
            assertFalse(matchoraEventMatches(JSONObject(item.toString()).put("league", if (league == League.NCAAM) "NCAAW" else "NCAAM"), game, start))
            val stream = JSONObject().put("stream_key", "published-fixture").put("league", league.name).put("category", "basketball")
                .put("is_external", false).put("name", "UNC vs Duke").put("match_timestamp", start.epochSecond)
            assertTrue(streamFreeEventMatches(stream, game, start))
            assertFalse(streamFreeEventMatches(JSONObject(stream.toString()).put("league", "NBA"), game, start))
        }
    }

    @Test fun eventIdentityIsolatesStreamsChatTrackingAndFollowedTeamsForSharedSchoolIds() {
        val men = game()
        val women = game(League.NCAAW).copy(id = "401913714")
        assertEquals("NCAAM-401920912", chatRoomId(men))
        assertEquals("NCAAW-401913714", chatRoomId(women))
        assertNotEquals(men.key, women.copy(id = men.id).key)
        assertNotEquals("${men.league.profileKey}:150", "${women.league.profileKey}:150")
        assertEquals("streamify_live_mens_college_basketball_150", sportsAlertTopic("mens-college-basketball:150"))
        assertEquals(League.NCAAW, parseSportsAlertRoute("streamify://sports/watch?league=womens-college-basketball&event=401913714")?.league)
        val source = JSONObject().put("url", "duke-unc-${men.id}").put("genre", 7).put("isevent", true).put("vip", false)
        assertTrue(timstEventMatches(source, men))
        assertFalse(timstEventMatches(source, women))
        assertNull(findMatch(listOf(StreamMatch("Duke vs UNC", "basketball", start.toEpochMilli(), "Duke", "UNC", listOf(StreamSource("old", "id")))), men, start.toEpochMilli()))
    }
}
