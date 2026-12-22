package com.streamify.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class CollegeFootballTest {
    private val day = LocalDate.of(2026, 10, 24)
    private val scheduleNow = Instant.parse("2026-10-23T12:00:00Z")
    private val now = Instant.parse("2026-10-24T16:00:00Z").toEpochMilli()
    private val miami = Team("2390", "Miami Hurricanes", "MIA", "", "", "", "Hurricanes", listOf("Miami Hurricanes", "Miami"))
    private val pitt = Team("221", "Pittsburgh Panthers", "PITT", "", "", "", "Panthers", listOf("Pittsburgh Panthers", "Pittsburgh", "Pitt"))
    private val game = Game("401858274", League.NCAAF, "2026-10-24T16:00Z", "pre", "Scheduled", miami, pitt, "", "", "")
    private val source = listOf(StreamSource("alpha", "actual-college-match"))

    @Test fun collegeEndpointsUseExplicitFbsAndFcsWithoutChangingProfessionalRoutes() {
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/football/college-football", League.NCAAF.espnBaseUrl)
        val urls = League.NCAAF.scoreboardUrls(day)
        assertEquals(2, urls.size)
        assertTrue(urls.any { it.endsWith("dates=20261024&groups=80&limit=1000") })
        assertTrue(urls.any { it.endsWith("dates=20261024&groups=81&limit=1000") })
        assertEquals(listOf("https://site.api.espn.com/apis/site/v2/sports/football/nfl/scoreboard?dates=20261024&limit=100"), League.NFL.scoreboardUrls(day))
        assertEquals("american-football", League.NCAAF.category)
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/football/college-football/teams/333/roster?limit=1000", League.NCAAF.rosterUrl("333"))
        assertEquals("https://site.api.espn.com/apis/site/v2/sports/football/nfl/teams/1/roster", League.NFL.rosterUrl("1"))
    }

    @Test fun espnParsingPreservesActualSchoolAliasesAndGameIdentity() {
        val parsed = parseESPN(event("401858274"), League.NCAAF)!!
        assertEquals("NCAAF:401858274", parsed.key)
        assertEquals(listOf("Miami Hurricanes", "Miami"), parsed.home.streamNames)
        assertEquals(listOf("Pittsburgh Panthers", "Pittsburgh", "Pitt"), parsed.away.streamNames)
        assertFalse(parsed.home.streamNames.contains("Hurricanes"))
        assertTrue(parsed.matchesSportsSearch("college football"))
    }

    @Test fun actualShortSchoolPairMatchesEitherVenueOrder() {
        val actual = StreamMatch("Pitt vs Miami", "american-football", now, "Pitt", "Miami", source)
        assertEquals(actual, findMatch(listOf(actual), game, now))
        assertEquals(actual.copy(home = "Miami", away = "Pittsburgh Panthers"), findMatch(listOf(actual.copy(home = "Miami", away = "Pittsburgh Panthers")), game, now))
        assertEquals(actual.copy(home = "", away = ""), findMatch(listOf(actual.copy(home = "", away = "")), game, now))
    }

    @Test fun sharedMascotsSchoolSubstringsAndUnrelatedTitlesDoNotMatch() {
        val actual = StreamMatch("Pitt vs Miami", "american-football", now, "Pitt", "Miami", source)
        assertNull(findMatch(listOf(actual.copy(away = "Miami (OH)")), game, now))
        assertNull(findMatch(listOf(actual.copy(home = "Panthers", away = "Hurricanes")), game, now))
        assertNull(findMatch(listOf(actual.copy(home = "Pittsburgh State", away = "Miami")), game, now))
        // Structured teams are authoritative even when a title happens to contain both aliases.
        assertNull(findMatch(listOf(actual.copy(home = "Alabama", away = "Georgia")), game, now))
        assertNull(findMatch(listOf(actual.copy(home = "Pitt", away = "")), game, now))
        assertNull(findMatch(listOf(actual.copy(title = "Miami vs Pittsburgh State", home = "", away = "")), game, now))
    }

    @Test fun wrongCategoryMissingSourcesAndWrongGameDateRemainUnavailable() {
        val actual = StreamMatch("Pitt vs Miami", "american-football", now, "Pitt", "Miami", source)
        assertNull(findMatch(listOf(actual.copy(category = "football")), game, now))
        assertNull(findMatch(listOf(actual.copy(sources = emptyList())), game, now))
        assertNull(findMatch(listOf(actual.copy(date = now + 7 * 60 * 60 * 1000L)), game, now))
        assertNull(findMatch(listOf(actual.copy(date = 0)), game, now))
        assertNull(findMatch(listOf(actual), game.copy(date = "invalid"), now))
    }

    @Test fun collegeScheduleBypassesUnsupportedBackendAndMergesBothGroupsOnce() = runBlocking {
        val urls = mutableListOf<String>()
        val result = loadSportsSchedule(League.NCAAF, day, "https://unsupported-backend.example", 0, now = scheduleNow, zone = ZoneOffset.UTC) { url ->
            urls.add(url)
            assertTrue(url.startsWith(League.NCAAF.espnBaseUrl))
            if (url.contains("dates=20261024&")) "{\"events\":[${event("401858274")},${event(if (url.contains("groups=81&")) "fcs-only" else "fbs-only")}]}"
            else "{\"events\":[]}"
        }
        assertEquals(6, urls.size)
        assertEquals(setOf("401858274", "fbs-only", "fcs-only"), result.games.map { it.id }.toSet())
        assertFalse(result.partial)
    }

    @Test fun failureInOneCollegeDivisionPreservesOtherGamesAndShowsPartial() = runBlocking {
        val result = loadSportsSchedule(League.NCAAF, day, retryDelayMillis = 0, now = scheduleNow, zone = ZoneOffset.UTC) { url ->
            if (url.contains("groups=81&")) throw HttpStatusException(404, "Unavailable")
            if (url.contains("dates=20261024&")) "{\"events\":[${event("fbs-game")}]}" else "{\"events\":[]}"
        }
        assertEquals(listOf("fbs-game"), result.games.map { it.id })
        assertTrue(result.partial)
    }

    private fun event(id: String) = JSONObject("""{"id":"$id","date":"2026-10-24T16:00Z","competitions":[{"status":{"type":{"state":"pre","shortDetail":"Scheduled"}},"competitors":[{"homeAway":"home","team":{"id":"2390","displayName":"Miami Hurricanes","location":"Miami","shortDisplayName":"Miami","name":"Hurricanes","abbreviation":"MIA"}},{"homeAway":"away","team":{"id":"221","displayName":"Pittsburgh Panthers","location":"Pittsburgh","shortDisplayName":"Pitt","name":"Panthers","abbreviation":"PITT"}}]}]}""")
}
