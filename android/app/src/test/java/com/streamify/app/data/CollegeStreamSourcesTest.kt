package com.streamify.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

class CollegeStreamSourcesTest {
    private val now = Instant.now()
    private val source = "https://published-player.example/college/game?source=1"
    private val response = """[{"embedUrl":"$source","label":"College provider · Main"}]"""

    private fun game(league: League = League.NCAAM) = Game("401911707", league, now.toString(), "in", "Live",
        Team("150", "Duke Blue Devils", "DUKE", "", "", ""),
        Team("153", "North Carolina Tar Heels", "UNC", "", "", ""), "", "", "")

    @Test fun bothCollegeLeaguesLoadTheSharedExactFixtureEndpoint() = runBlocking {
        for (league in listOf(League.NCAAM, League.NCAAW)) {
            val sources = loadCollegeStreamSources(game(league), { address ->
                assertEquals("https://streamify.watch/api/streams?league=${league.espnSlug}&gameId=401911707", address)
                response
            }, now)
            assertEquals(listOf(Stream("College provider · Main", source)), sources)
        }
    }

    @Test fun onlyCollegeFixturesReadyToWatchStartTheRequest() = runBlocking {
        val noFetch: suspend (String) -> String = { error("Unexpected source discovery") }
        assertTrue(loadCollegeStreamSources(game(League.NBA), noFetch, now).isEmpty())
        assertTrue(loadCollegeStreamSources(game().copy(state = "post"), noFetch, now).isEmpty())
        assertTrue(loadCollegeStreamSources(game().copy(state = "pre", date = now.plusSeconds(7200).toString()), noFetch, now).isEmpty())
        assertTrue(loadCollegeStreamSources(game().copy(id = "../other"), noFetch, now).isEmpty())
    }

    @Test fun abbreviatedCollegeScheduleLabelsKeepTheCorrectMensAndWomensGame() {
        val start = now.atZone(ZoneOffset.UTC)
        val day = start.format(DateTimeFormatter.ofPattern("EEEE d MMM yyyy", Locale.ENGLISH))
        val clock = start.format(DateTimeFormatter.ofPattern("HH:mm"))
        for ((label, league) in listOf("CBB" to League.NCAAM, "NCAAMB" to League.NCAAM,
            "WNCAAB" to League.NCAAW, "NCAAB W" to League.NCAAW, "WCBB" to League.NCAAW, "NCAAWB" to League.NCAAW)) {
            val fixture = game(league)
            val schedule = """<div class="schedule__day"><h2 class="schedule__dayTitle">$day - Schedule Time UK GMT</h2>
                <div class="schedule__event"><span class="schedule__time" data-time="$clock">$clock</span>
                <span class="schedule__eventTitle">$label: ${fixture.home.name} vs ${fixture.away.name}</span>
                <div class="schedule__channels"><a href="/watch.php?id=12">Published channel</a></div></div></div>"""
            assertEquals(label, 1, daddyLiveWatchChannels(schedule, fixture, now).size)
            val other = if (league == League.NCAAM) League.NCAAW else League.NCAAM
            assertTrue(label, daddyLiveWatchChannels(schedule, fixture.copy(league = other), now).isEmpty())
            assertTrue(label, daddyLiveWatchChannels(schedule.replace(fixture.home.name, "Wrong opponent"), fixture, now).isEmpty())
            assertTrue(label, daddyLiveWatchChannels(schedule, fixture.copy(date = now.plusSeconds(6 * 3600).toString()), now).isEmpty())
        }
    }

    @Test fun safeProviderAddressesKeepTheirPublishedQueriesAndDeduplicate() {
        val body = """[null,{"embedUrl":"$source","label":" College provider   · Main "},
            {"embedUrl":"$source","label":"Duplicate"},
            {"embedUrl":"http://published-player.example/game","label":"bad"},
            {"embedUrl":"https://user:password@published-player.example/game","label":"bad"},
            {"embedUrl":"https://published-player.example:8443/game","label":"bad"},
            {"embedUrl":false,"label":"bad"},{"embedUrl":"https://published-player.example/other","label":false}]"""
        assertEquals(listOf(Stream("College provider · Main", source)), collegeStreamSources(body))
        assertTrue(collegeStreamSources("[]").isEmpty())
        for (invalid in listOf("null", "{}", "<html>Unavailable</html>")) {
            try { collegeStreamSources(invalid); fail("Malformed API data must offer Retry") }
            catch (_: TimStreamsException) {}
        }
    }

    @Test fun onlyTheCanonicalSharedCollegeEndpointGetsTheLongerTransportBudget() {
        assertTrue(collegeStreamRequest("https://streamify.watch/api/streams?league=mens-college-basketball&gameId=1"))
        assertTrue(collegeStreamRequest("https://streamify.watch/api/streams?league=womens-college-basketball&gameId=1"))
        for (address in listOf(
            "https://streamify.watch.evil.example/api/streams?league=mens-college-basketball&gameId=1",
            "https://streamify.watch/api/streams?league=nba&gameId=1",
            "https://streamify.watch/api/streams?league=mens-college-basketball&gameId=1&other=1",
            "https://streamify.watch/api/streams?league=womens-college-basketball&gameId=../other",
            "https://user:secret@streamify.watch/api/streams?league=mens-college-basketball&gameId=1")) {
            assertFalse(address, collegeStreamRequest(address))
        }
    }

    @Test fun aggregateSourcesSurviveOtherFailuresAndDeduplicateLocallyDiscoveredChoices() = runBlocking {
        val fixture = game(League.NCAAW)
        val timKey = "published-${fixture.id}"
        val tim = """{"url":"$timKey","genre":7,"isevent":true,"vip":false,"streams":[{"url":"$source","name":"Main","vip":false}]}"""
        val sources = loadSportsProviderStreams(fixture, { address -> when {
            collegeStreamRequest(address) -> { delay(10); response }
            address == "https://tim-streams.com/api/live-upcoming" -> """{"events":[$tim]}"""
            address == "https://tim-streams.com/api/watch/$timKey" -> """{"type":"event","item":$tim}"""
            else -> throw IOException("Synthetic provider failure")
        } })
        assertEquals(listOf(Stream("College provider · Main", source)), sources)
    }

    @Test fun unavailableSharedServicePreservesPublishedLocalStreams() = runBlocking {
        val fixture = game()
        val timKey = "published-${fixture.id}"
        val tim = """{"url":"$timKey","genre":7,"isevent":true,"vip":false,"streams":[{"url":"$source","name":"Main","vip":false}]}"""
        val sources = loadSportsProviderStreams(fixture, { address -> when (address) {
            "https://tim-streams.com/api/live-upcoming" -> """{"events":[$tim]}"""
            "https://tim-streams.com/api/watch/$timKey" -> """{"type":"event","item":$tim}"""
            else -> throw IOException("Synthetic provider failure")
        } })
        assertEquals(listOf(source), sources.map { it.url })
        assertTrue(sources.single().label.startsWith("TimStreams"))
    }
}
