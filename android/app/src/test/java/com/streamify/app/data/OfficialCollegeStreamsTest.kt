package com.streamify.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant

class OfficialCollegeStreamsTest {
    private val now = Instant.parse("2026-11-02T23:00:00Z")
    private val source = "https://www.youtube.com/embed/zVVdBffub48"
    private val response = """[{"embedUrl":"$source","label":"Official · The Field of 68"}]"""
    private fun game(league: League = League.NCAAM) = Game("401911707", league, now.toString(), "in", "Live",
        Team("1", "Tennessee State Tigers", "TNST", "", "", ""), Team("2", "Murray State Racers", "MUR", "", "", ""), "", "", "")

    @Test fun capturedOfficialResponseUsesExactGameAndRawCollegeLeagueWithoutHardcodedEventMapping() = runBlocking {
        for ((league, slug) in listOf(League.NCAAM to "mens-college-basketball", League.NCAAW to "womens-college-basketball")) {
            val result = loadOfficialCollegeStreams(game(league), { url ->
                assertEquals("https://streamify.watch/api/official-streams?league=$slug&gameId=401911707", url)
                response
            }, now)
            assertEquals(listOf(Stream("Official · The Field of 68", source)), result)
        }
    }

    @Test fun onlyCanonicalYoutubeEmbedsPassWithNoCredentialsPortsQueriesOrLookalikes() {
        assertEquals(source, officialCollegeEmbedURL(source))
        assertEquals("https://youtube.com/embed/zVVdBffub48", officialCollegeEmbedURL("https://youtube.com/embed/zVVdBffub48"))
        for (address in listOf("http://www.youtube.com/embed/zVVdBffub48", "https://www.youtube.com.evil.example/embed/zVVdBffub48",
            "https://youtu.be/zVVdBffub48", "https://www.youtube.com/watch?v=zVVdBffub48", "$source?autoplay=1", "$source#player",
            "https://user:secret@www.youtube.com/embed/zVVdBffub48", "https://www.youtube.com:8443/embed/zVVdBffub48",
            "https://www.youtube.com/embed/short", "https://www.youtube.com/embed/%7AVVdBffub48")) {
            assertNull(address, officialCollegeEmbedURL(address))
        }
    }

    @Test fun malformedEntriesAndDuplicateUrlsCannotCreateBogusChoices() {
        val mixed = """[null,"$source",{"embedUrl":false,"label":"bad"},{"embedUrl":"https://ads.example/player","label":"bad"},
            {"embedUrl":"$source","label":"Official · The Field of 68"},{"embedUrl":"$source","label":"Duplicate"}]"""
        assertEquals(1, officialCollegeStreams(mixed).size)
        assertTrue(officialCollegeStreams("[]").isEmpty())
        for (body in listOf("<!doctype html>Unavailable", "{}", "null")) {
            try { officialCollegeStreams(body); fail("Malformed official catalog must remain a retryable failure") }
            catch (_: TimStreamsException) {}
        }
    }

    @Test fun finalsDistantGamesProfessionalLeaguesAndInvalidIdsNeverContactOfficialEndpoint() = runBlocking {
        val noFetch: suspend (String) -> String = { error("Nonwatchable or noncollege game contacted official stream discovery") }
        assertTrue(loadOfficialCollegeStreams(game().copy(state = "post"), noFetch, now).isEmpty())
        assertTrue(loadOfficialCollegeStreams(game().copy(state = "pre", date = now.plusSeconds(7200).toString()), noFetch, now).isEmpty())
        assertTrue(loadOfficialCollegeStreams(game(League.NBA), noFetch, now).isEmpty())
        assertTrue(loadOfficialCollegeStreams(game().copy(id = "../other"), noFetch, now).isEmpty())
    }

    @Test fun independentOfficialSourceSurvivesUnavailableAndSlowOtherProviders() = runBlocking {
        val result = loadSportsProviderStreams(game(), { url ->
            when {
                url.startsWith("https://streamify.watch/api/official-streams?") -> response
                url.startsWith("https://tim-streams.com/") -> { delay(1000); throw IOException("Synthetic offline provider") }
                else -> throw IOException("Synthetic offline provider")
            }
        }, timeoutMillis = 50)
        assertEquals(listOf(source), result.map { it.url })
    }

    @Test fun officialChoicesStayFirstEvenWhenAnotherProviderFinishesEarlier() = runBlocking {
        val fixture = game()
        val key = "published-${fixture.id}"
        val tim = """{"url":"$key","genre":7,"isevent":true,"vip":false,"streams":[{"url":"https://player.example/published","name":"Published","vip":false}]}"""
        val result = loadSportsProviderStreams(fixture, { url -> when {
            url.startsWith("https://streamify.watch/api/official-streams?") -> { delay(20); response }
            url == "https://tim-streams.com/api/live-upcoming" -> """{"events":[$tim]}"""
            url == "https://tim-streams.com/api/watch/$key" -> """{"type":"event","item":$tim}"""
            else -> throw IOException("Synthetic unavailable provider")
        } })
        assertEquals(listOf(source, "https://player.example/published"), result.map { it.url })
    }

    @Test fun explicitCallerDeadlineStillCancelsSlowOfficialProvider() = runBlocking {
        var cancelled = false
        val result = loadSportsProviderStreams(game(), { url ->
            if (url.startsWith("https://streamify.watch/api/official-streams?")) {
                try { delay(1000); response } finally { cancelled = true }
            } else if (url == STREAMFREE_CATALOG) "{\"streams\":[]}"
            else throw IOException("Synthetic unavailable provider")
        }, timeoutMillis = 20)
        assertTrue(cancelled)
        assertTrue(result.isEmpty())
    }

    @Test fun onlyTheExactFirstPartyOfficialEndpointReceivesItsDedicatedSocketBudget() {
        assertTrue(officialCollegeRequest("https://streamify.watch/api/official-streams?league=mens-college-basketball&gameId=401911707"))
        assertTrue(officialCollegeRequest("https://streamify.watch/api/official-streams?league=womens-college-basketball&gameId=401918849"))
        for (address in listOf("https://streamify.watch.evil.example/api/official-streams?league=mens-college-basketball&gameId=1",
            "https://streamify.watch/api/streams?league=mens-college-basketball&gameId=1",
            "https://user:secret@streamify.watch/api/official-streams?league=mens-college-basketball&gameId=1",
            "https://streamify.watch:8443/api/official-streams?league=mens-college-basketball&gameId=1",
            "https://streamify.watch/api/official-streams?league=nba&gameId=1",
            "https://streamify.watch/api/official-streams?league=mens-college-basketball&gameId=1&other=1")) {
            assertFalse(address, officialCollegeRequest(address))
        }
    }
}
