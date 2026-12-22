package com.streamify.app.data

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant

/** Local versions of the published schedule/event shapes captured on iOS.
 * No test contacts a provider, player or Firebase service. */
class MatchoraProviderTest {
    private val start = Instant.parse("2026-10-27T23:30:00Z")
    private val now = start.plusSeconds(1200)
    private val id = "2601717"
    private val eventURL = "https://matchora.to/api/v1/events/$id"
    private fun game(league: League = League.NBA, date: Instant = start): Game {
        val names = when (league) {
            League.TENNIS -> error("Tennis has dedicated identity fixtures")
            League.NBA -> "Boston Celtics" to "Brooklyn Nets"
            League.NHL -> "Philadelphia Flyers" to "Columbus Blue Jackets"
            League.NFL -> "Dallas Cowboys" to "Philadelphia Eagles"
            League.CFL -> "Montreal Alouettes" to "Edmonton Elks"
            League.NCAAF -> "Western Kentucky Hilltoppers" to "Delaware Blue Hens"
            League.MLB -> "New York Yankees" to "Los Angeles Dodgers"
            League.WNBA -> "New York Liberty" to "Las Vegas Aces"
            League.NCAAM, League.NCAAW -> "Duke Blue Devils" to "North Carolina Tar Heels"
        }
        return Game("401909876", league, date.toString(), "in", "Live",
            Team("home", names.first, "HOME", "", "0", "", streamNames = if (league == League.NCAAF) listOf("Western Kentucky") else emptyList()),
            Team("away", names.second, "AWAY", "", "0", "", streamNames = if (league == League.NCAAF) listOf("Delaware") else emptyList()), "", "", "")
    }
    private fun channel(id: String, language: String = "English", playing: Boolean = true, dead: Boolean = false) = JSONObject()
        .put("id", id).put("name", "Channel $id").put("lang", language).put("playing", playing).put("dead", dead)
        .put("embed_url", "https://matchora.to/embed/channel/$id")
    private fun event(game: Game = game(), id: String = this.id) = JSONObject()
        .put("id", id).put("home", game.home.name).put("away", game.away.name)
        .put("league", if (game.league == League.NCAAF) "College Football" else game.league.name)
        .put("kickoff", Instant.parse(game.date).epochSecond).put("live", true).put("finished", false)
        .put("channel_count", 2).put("embed_url", "https://matchora.to/embed/match/$id")
        .put("channels", JSONArray().put(channel("836356")).put(channel("836355")))
    private fun schedule(vararg events: JSONObject) = JSONObject().put("events", JSONArray(events.toList())).toString()

    @Test fun collegeDivisionNamesMatchOnlyTheirExplicitFootballClassification() = runBlocking {
        val college=game(League.NCAAF)
        for(label in listOf("NCAA Division 1 Football","NCAA Division 1")) {
            val published=event(college).put("league",label).put("sport","American Football")
                .put("home","Western Kentucky").put("away","Delaware")
            assertTrue(matchoraEventMatches(published,college,now))
            if(label=="NCAA Division 1") {
                assertFalse(matchoraEventMatches(JSONObject(published.toString()).put("sport","Basketball"),college,now))
                assertFalse(matchoraEventMatches(JSONObject(published.toString()).apply {remove("sport")},college,now))
            }
            val provider=MatchoraProvider({url->if(url==MATCHORA_SCHEDULE)schedule(published)else published.toString()},{now})
            assertTrue(provider.streams(college).any {it.url=="https://matchora.to/embed/channel/836356"})
            assertFalse(matchoraEventMatches(JSONObject(published.toString()).put("away","Delaware State"),college,now))
        }
    }

    @Test fun everyLeagueRequiresExactOpponentsExplicitLeagueAndNearbyKickoff() {
        League.entries.filter { it != League.TENNIS }.forEach { league ->
            val game = game(league)
            assertTrue(league.name, matchoraEventMatches(event(game), game, now))
            assertFalse(matchoraEventMatches(event(game).put("home", "Unrelated Team"), game, now))
            assertFalse(matchoraEventMatches(event(game).put("away", game.home.name), game, now))
            assertFalse(matchoraEventMatches(event(game).put("league", if (league == League.WNBA) "NBA" else "WNBA"), game, now))
            assertFalse(matchoraEventMatches(event(game).put("kickoff", start.minusSeconds(86400).epochSecond), game, now))
            assertFalse(matchoraEventMatches(event(game).put("finished", true), game, now))
            assertFalse(matchoraEventMatches(event(game), game, now.plusSeconds(19 * 3600)))
        }
    }

    @Test fun malformedDatesIDsAndTypesNeverEnterAnEventRequest() {
        listOf<Any>(true, 0, -1, start.epochSecond.toString(), start.epochSecond * 1000, JSONObject.NULL).forEach { date ->
            assertFalse(date.toString(), matchoraEventMatches(event().put("kickoff", date), game(), now))
        }
        listOf<Any>(true, 2601717, "", "../2601717", "2601717?other=1", "2601717/another", "2601717%2fother", "1".repeat(19)).forEach { id ->
            assertFalse(id.toString(), matchoraEventMatches(event().put("id", id), game(), now))
        }
        assertFalse(matchoraEventMatches(event().put("home", 1234), game(), now))
        assertFalse(matchoraEventMatches(event().put("league", JSONObject.NULL), game(), now))
    }

    @Test fun embedsMustBeExactPublishedFirstPartyPathsForTheirChannelIdentity() {
        for (host in listOf("matchora.to", "matchora.pro", "es.matchora.pro")) {
            val expected = "https://$host/embed/channel/836356"
            assertEquals(expected, matchoraEmbedURL(expected, "channel", "836356"))
            val match = "https://$host/embed/match/es185185"
            assertEquals(match, matchoraEmbedURL(match, "match", "es185185"))
            listOf("http://$host/embed/channel/836356", "https://$host.evil.example/embed/channel/836356",
                "https://video.$host/embed/channel/836356", "https://user:secret@$host/embed/channel/836356",
                "https://$host:8443/embed/channel/836356", "https://$host/embed/channel/836355",
                "https://$host/embed/match/836356", "https://$host/embed/channel/%38%33%36%33%35%36",
                "https://$host/embed/channel/../836356", "$expected?ch=other", "$expected#other").forEach {
                assertNull(it, matchoraEmbedURL(it, "channel", "836356"))
            }
            assertNull(matchoraEmbedURL(expected, "unknown", "836356"))
        }
        for (address in listOf("https://elsewhere.example/embed/channel/836356", "javascript:alert(1)",
            "https://notmatchora.pro/embed/channel/836356")) assertNull(matchoraEmbedURL(address, "channel", "836356"))
    }

    @Test fun metadataAPIKeepsItsOriginWhilePublishedOfficialEmbedHostsReachTheSourcePicker() = runBlocking {
        for (host in listOf("matchora.to", "matchora.pro", "es.matchora.pro")) {
            val published = event().put("embed_url", "https://$host/embed/match/$id")
                .put("channels", JSONArray().put(channel("836356")
                    .put("embed_url", "https://$host/embed/channel/836356")))
            val requests = mutableListOf<String>()
            val provider = MatchoraProvider(fetch = { url ->
                requests += url
                when (url) {
                    MATCHORA_SCHEDULE -> schedule(published)
                    eventURL -> published.toString()
                    else -> error("Unexpected endpoint $url")
                }
            }, now = { now })
            assertEquals(listOf("https://$host/embed/channel/836356", "https://$host/embed/match/$id"),
                provider.streams(game()).map { it.url })
            assertEquals(listOf(MATCHORA_SCHEDULE, eventURL), requests)
        }
    }

    @Test fun englishThenPlayingChannelsLeadDeadAndDuplicateChannelsDropAndMatchPlayerIsLast() {
        val selected = event().put("channels", JSONArray().put(channel("1", "French"))
            .put(channel("2", playing = false)).put(channel("3")).put(channel("3"))
            .put(channel("4", dead = true)).put(channel("5").put("embed_url", "https://ad.example/player")))
        val streams = matchoraSources(selected)
        assertEquals(listOf("3", "2", "1", id), streams.map { it.url.substringAfterLast('/') })
        assertEquals("Matchora · Channel 1 · French", streams[2].label)
        assertEquals("Matchora · Match player", streams.last().label)
    }

    @Test fun choicesAreCappedAndNeverInventMissingMatchOrChannelEmbeds() {
        val selected = event().put("channels", JSONArray((1..24).map { channel(it.toString()) }))
        assertEquals(11, matchoraSources(selected).size) // Ten channels plus the published match player.
        selected.remove("embed_url")
        assertEquals(10, matchoraSources(selected).size)
        selected.put("channels", JSONArray().put(JSONObject().put("id", "836356").put("name", "NBA")))
        assertTrue(matchoraSources(selected).isEmpty())
        selected.put("channels", JSONArray()).put("channel_count", 0).put("embed_url", "https://matchora.to/embed/match/$id")
        assertTrue(matchoraSources(selected).isEmpty())
    }

    @Test fun capturedNBAAndNHLShapesResolveOnlyAdvertisedEventAndChannelAddresses() = runBlocking {
        for (league in listOf(League.NBA, League.NHL)) {
            val game = game(league)
            val requests = mutableListOf<String>()
            val provider = MatchoraProvider(fetch = { url ->
                requests += url
                when (url) { MATCHORA_SCHEDULE -> schedule(event(game)); eventURL -> event(game).toString(); else -> error("Unexpected request $url") }
            }, now = { now })
            val result = provider.streams(game)
            assertEquals(listOf("836356", "836355", id), result.map { it.url.substringAfterLast('/') })
            assertEquals(listOf(MATCHORA_SCHEDULE, eventURL), requests)
        }
    }

    @Test fun collegeFormalPrefixMatchesOnlyTheSameFullSchoolAndLeague() {
        val college = game(League.NCAAF)
        val published = event(college).put("away", " University  of Delaware 🇺🇸 ").put("home", "Western Kentucky 🇺🇸")
        assertTrue(matchoraEventMatches(published, college, now))
        val formalAlias = college.copy(away = college.away.copy(streamNames = listOf("University of Delaware")))
        assertTrue(matchoraEventMatches(event(college).put("away", "Delaware"), formalAlias, now))
        for (opponent in listOf("University of Delaware State", "Northern University of Delaware", "Unknown School")) {
            assertFalse(opponent, matchoraEventMatches(event(college).put("away", opponent), college, now))
        }
        assertFalse(matchoraEventMatches(published.put("league", "NFL"), college, now))
    }

    @Test fun warmScheduleIsReusedBrieflyButEveryWatchRefreshesCurrentEventSources() = runBlocking {
        var clock = now
        var schedules = 0
        var watches = 0
        val provider = MatchoraProvider(fetch = { url -> when (url) {
            MATCHORA_SCHEDULE -> { schedules++; schedule(event()) }
            eventURL -> event().put("channels", JSONArray().put(channel((++watches).toString()))).toString()
            else -> error("Unexpected endpoint $url")
        } }, now = { clock })
        assertEquals("1", provider.streams(game()).first().url.substringAfterLast('/'))
        assertEquals("2", provider.streams(game()).first().url.substringAfterLast('/'))
        assertEquals(1, schedules); assertEquals(2, watches)
        clock = now.plusSeconds(30)
        assertEquals("3", provider.streams(game()).first().url.substringAfterLast('/'))
        assertEquals(2, schedules)
    }

    @Test fun refreshedEventMustRetainExactIDLeagueTeamsAndStart() = runBlocking {
        for (mutation in listOf("id", "league", "home", "away", "kickoff")) {
            val provider = MatchoraProvider(fetch = { url ->
                if (url == MATCHORA_SCHEDULE) schedule(event())
                else event().put(mutation, if (mutation == "kickoff") start.minusSeconds(86400).epochSecond else "999999").toString()
            }, now = { now })
            try { provider.streams(game()); fail("Changed $mutation must be rejected") }
            catch (error: TimStreamsException) { assertTrue(error.message.orEmpty().contains("different game")) }
        }
    }

    @Test fun unmatchedScheduleDoesNotGuessAPlayerAndClosestDoubleheaderWins() = runBlocking {
        var requests = 0
        val unrelated = MatchoraProvider(fetch = { requests++; schedule(event().put("home", "Other Team")) }, now = { now })
        assertTrue(unrelated.streams(game()).isEmpty()); assertEquals(1, requests)
        val actualCalls = mutableListOf<String>()
        val closest = MatchoraProvider(fetch = { url ->
            actualCalls += url
            when (url) {
                MATCHORA_SCHEDULE -> schedule(event(game(date = start.plusSeconds(3 * 3600)), "2601718"), event())
                eventURL -> event().toString()
                else -> error("Do not request another doubleheader: $url")
            }
        }, now = { now })
        assertEquals(3, closest.streams(game()).size)
        assertEquals(listOf(MATCHORA_SCHEDULE, eventURL), actualCalls)
    }

    @Test fun failedAndMalformedCatalogsAreNeverCachedAndTransportErrorsSurvive() = runBlocking {
        for (body in listOf("<!doctype html>Unavailable", "{\"events\":null}", "{\"events\":{}}", "not json")) {
            var requests = 0
            val provider = MatchoraProvider(fetch = { requests++; body }, now = { now })
            repeat(2) {
                try { provider.streams(game()); fail("Bad catalog must fail") }
                catch (_: TimStreamsException) {}
            }
            assertEquals(2, requests)
        }
        val failure = IOException("HTTP403 local transport fixture")
        try { MatchoraProvider(fetch = { throw failure }, now = { now }).streams(game()); fail("Transport failure hidden") }
        catch (error: IOException) { assertSame(failure, error) }
    }

    @Test fun callerCancellationStopsPendingMetadataAndDoesNotPoisonNextLookup() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var stopped = false
        var requests = 0
        val provider = MatchoraProvider(fetch = { url ->
            requests++
            if (requests == 1) { started.complete(Unit); try { awaitCancellation() } finally { stopped = true } }
            else if (url == MATCHORA_SCHEDULE) schedule(event()) else event().toString()
        }, now = { now })
        val pending = async { provider.streams(game()) }
        withTimeout(2_000) { started.await() }; pending.cancelAndJoin()
        assertTrue(stopped); assertTrue(pending.isCancelled)
        assertEquals(3, provider.streams(game()).size)
        assertEquals(3, requests)
    }

    @Test fun finalAndDistantPregameNeverContactProvider() = runBlocking {
        val provider = MatchoraProvider(fetch = { error("Nonwatchable game contacted provider") }, now = { now })
        assertTrue(provider.streams(game().copy(state = "post")).isEmpty())
        assertTrue(provider.streams(game(date = now.plusSeconds(7200)).copy(state = "pre")).isEmpty())
    }
}
