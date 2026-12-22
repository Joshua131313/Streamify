package com.streamify.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class FoxTrendProviderTest {
    private val now = Instant.now()
    private val game = Game("401860908", League.NCAAF, now.toString(), "in", "Live",
        Team("68", "Boise State Broncos", "BOIS", "", "0", "", streamNames = listOf("Boise State")),
        Team("326", "Texas State Bobcats", "TXST", "", "0", "", streamNames = listOf("Texas State")), "", "", "")
    private val path = "/event/m-texas-state-bobcats-vs-boise-state-broncos-1101"
    private fun entry() = JSONObject().put("t", "Texas State Bobcats vs Boise State Broncos").put("g", "College Football")
        .put("u", path).put("w", now.toEpochMilli()).put("l", 1).put("e", 0)
    private fun catalog(row: JSONObject = entry()) = "<script id='searchIndex' type='application/json'>${JSONArray().put(row)}</script>"
    private fun event(title: String = "Texas State Bobcats vs Boise State Broncos") = """
        <section id='evHead'><div class='eh-lg'><span>College Football</span></div><h1>$title Live Stream</h1></section>
        <a class='sl-row sl-lead' href='https://fxtrend.st$path/main/1'>Main 1</a>
        <a class='sl-row' href='https://ads.example$path/main/2'>Advertisement</a>
    """
    private fun player() = """
        <h1>Texas State Bobcats vs Boise State Broncos</h1>
        <div class='srs'>
          <a class='sr sr-on' href='$path/main/1' data-e='https://trendy48.site/embed/published-main-123'><span class='sl'>Main 1</span></a>
          <a class='sr' href='$path/main/2' data-e='https://trendy48.site/aura/1972'><span class='sl'>Main 2</span></a>
          <a class='sr' href='$path/main/3' data-e='https://ads.example/pop'><span class='sl'>Advert</span></a>
          <a class='sr' href='/event/another-game/main/1' data-e='https://trendy48.site/embed/wrong'><span class='sl'>Wrong game</span></a>
        </div>
    """

    @Test fun exactCollegeGameDateAndLeagueAreRequiredAndEndedGamesStayOut() {
        assertEquals(path, foxTrendEventPath(catalog(), game, now))
        listOf(entry().put("g", "NFL"), entry().put("t", "Texas State Bobcats vs Boise State Bengals"),
            entry().put("e", 1), entry().put("w", now.minusSeconds(19 * 3600).toEpochMilli()),
            entry().put("w", true), entry().put("u", "https://other.example/event/game"),
            entry().put("u", "/event/../../other")).forEach { assertNull(foxTrendEventPath(catalog(it), game, now)) }
        assertNull(foxTrendEventPath(catalog(), game.copy(league = League.NFL), now))
    }

    @Test fun publishedFeedLinksAndEmbedsExcludeAdvertisementsAndOtherGames() {
        assertEquals(listOf("https://fxtrend.st$path/main/1"), foxTrendWatchPages(event(), path, game))
        assertTrue(foxTrendWatchPages(event("Texas State Bobcats vs Ohio State Buckeyes"), path, game).isEmpty())
        assertTrue(foxTrendWatchPages(event() + "<div class='sl-done'>Final</div>", path, game).isEmpty())
        val streams = foxTrendEmbeds(player(), path, game)
        assertEquals(listOf("FoxTrend · Main 1", "FoxTrend · Main 2"), streams.map { it.label })
        assertEquals(listOf("https://fxtrend.st$path/main/1", "https://fxtrend.st$path/main/2"), streams.map { it.url })
        assertTrue(foxTrendEmbeds(player().replace("Boise State Broncos", "Boise State Bengals"), path, game).isEmpty())
        assertEquals(1, foxTrendEmbeds(player().replace("href='$path/main/2'", "href='http://['"), path, game).size)
    }

    @Test fun discoveryFollowsOnlyPublishedPagesAndRefreshesFeedAddresses() = runBlocking {
        val calls = mutableListOf<String>()
        val fetch: suspend (String) -> String = { url -> calls += url; when (url) {
            FOX_TREND_SCHEDULE -> catalog()
            "https://crackstreams.st$path" -> event()
            "https://fxtrend.st$path/main/1" -> player()
            else -> error("Must not prefetch ads, media, or guess game URLs: $url")
        } }
        repeat(2) { assertEquals(2, loadFoxTrendStreams(game, fetch).size) }
        assertEquals(6, calls.size)
        assertTrue(loadFoxTrendStreams(game.copy(league = League.NFL)) { error("No network for unrelated leagues") }.isEmpty())
    }

    @Test fun collegeRankPrefixDoesNotHideTheCorrectSchoolOrConflateStateTeams() {
        for (rank in listOf("No. 20 ", "No 20 ", "#20 ", "(20) ")) {
            assertTrue(providerTeamsMatch(rank + "Boise State Broncos", "Texas State Bobcats", game))
            assertTrue(providerTeamsMatch(rank + "Boise State", "Texas State", game))
        }
        for (wrong in listOf("No. 20 Boise", "No. 20 Boise State Bengals", "No. 26 Boise State", "20 Boise State"))
            assertFalse(wrong, providerTeamsMatch(wrong, "Texas State Bobcats", game))
        assertFalse(providerTeamsMatch("No. 20 Boise State", "Texas State", game.copy(league = League.NFL)))
    }

    @Test fun aFailedFirstFeedPageDoesNotRemoveTheSecondPublishedFeed() = runBlocking {
        val calls = mutableListOf<String>()
        val result = loadFoxTrendStreams(game) { url ->
            calls += url
            when (url) {
                FOX_TREND_SCHEDULE -> catalog()
                "https://crackstreams.st$path" -> event() + "<a class='sl-row' href='https://fxtrend.st$path/main/2'>Main 2</a>"
                "https://fxtrend.st$path/main/1" -> throw java.io.IOException("First feed unavailable")
                "https://fxtrend.st$path/main/2" -> player()
                else -> error("Unexpected request")
            }
        }
        assertEquals(2, result.size)
        assertEquals("https://fxtrend.st$path/main/2", calls.last())
    }
}
