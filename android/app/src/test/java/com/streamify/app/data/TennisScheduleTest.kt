package com.streamify.app.data

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class TennisScheduleTest {
    @Test fun doublesKeepsEachPartnersCountryWhenPortraitsAreMissing() {
        val games = parseTennisScoreboard(JSONObject(fixture("atp.json")), "atp")
        val doubles = games.single { it.id == "espn-atp-187264" }
        assertEquals(listOf("Santiago Gonzalez", "Bart Stevens"), doubles.home.tennisMembers.map { it.name })
        assertEquals(listOf("mex.png", "ned.png"), doubles.home.tennisMembers.map { it.flag.substringAfterLast('/') })
        assertEquals(listOf("arg.png", "arg.png"), doubles.away.tennisMembers.map { it.flag.substringAfterLast('/') })
        assertTrue(doubles.home.tennisMembers.all { it.portrait == null })
        assertEquals(doubles.home.tennisMembers, doubles.home.tennisPortraitSubjects)
        assertEquals(4, (doubles.home.tennisMembers + doubles.away.tennisMembers).map { it.id }.distinct().size)
        val single = games.first { !it.tennis!!.isDoubles }
        assertEquals(single.home.logo, single.home.tennisPortraitSubjects.single().flag)
    }

    @Test fun capturedMonnetHereaUnknownFixtureDoesNotInventStreamsOrExposeGatewayFailure() = runBlocking {
        val game = parseTennisScoreboard(JSONObject(fixture("tennis-monnet-herea-scoreboard.json")), "wta").single()
        assertTrue(game.live)
        val requests = mutableListOf<String>()
        val provider = MatchoraProvider(fetch = { url ->
            requests += url
            assertEquals("https://matchora.to/api/v1/events/es185797", url)
            throw SportsSourceHTTPException(502, fixture("tennis-monnet-herea-502.json"))
        }, now = { parseTimestamp(game.date)!! })
        assertTrue(provider.streams(game).isEmpty())
        assertEquals(1, requests.size)
    }

    @Test fun temporaryTennisGatewayFailureKeepsPublishedExactFixtureChannels() = runBlocking {
        val game = parseTennisScoreboard(JSONObject(fixture("tennis-mensik-scoreboard.json")), "atp").single()
        val requests = mutableListOf<String>()
        val provider = MatchoraProvider(fetch = { url ->
            requests += url
            when (url) {
                "https://matchora.to/api/v1/events/es185185" -> throw SportsSourceHTTPException(502, "{}")
                MATCHORA_SCHEDULE -> JSONObject().put("events", JSONArray().put(JSONObject(fixture("tennis-mensik-matchora.json")))).toString()
                else -> error("Unexpected lookup: $url")
            }
        }, now = { parseTimestamp(game.date)!! })
        val sources = provider.streams(game)
        assertTrue(sources.size > 3)
        assertTrue(sources.any { it.label.contains("TENNIS CHANNEL") })
        assertEquals(listOf("https://matchora.to/api/v1/events/es185185", MATCHORA_SCHEDULE), requests)
    }

    @Test fun gatewayFallbackNeverSubstitutesAnotherTennisFixture() = runBlocking {
        val game = parseTennisScoreboard(JSONObject(fixture("tennis-mensik-scoreboard.json")), "atp").single()
        val other = JSONObject(fixture("tennis-mensik-matchora.json")).put("id", "es185186")
        val provider = MatchoraProvider(fetch = { url ->
            if (url == MATCHORA_SCHEDULE) JSONObject().put("events", JSONArray().put(other)).toString()
            else throw SportsSourceHTTPException(503)
        }, now = { parseTimestamp(game.date)!! })
        try { provider.streams(game); fail("Wrong fixture must not produce a player") }
        catch (error: TimStreamsException) { assertTrue(error.message.orEmpty().contains("temporarily unavailable")) }
    }

    @Test fun missingFixtureEnvelopeRequiresRequestedIdentityAndExact404Reason() {
        val body = fixture("tennis-monnet-herea-502.json")
        assertTrue(missingMatchoraTennisEvent(502, body, "es185797"))
        assertFalse(missingMatchoraTennisEvent(502, body, "es185798"))
        assertFalse(missingMatchoraTennisEvent(503, body, "es185797"))
        assertFalse(missingMatchoraTennisEvent(502, "Bad Gateway", "es185797"))
        assertFalse(missingMatchoraTennisEvent(502, body.replace("unknown fixture", "access denied"), "es185797"))
    }

    @Test fun deniedTennisLookupDoesNotUseGatewayFallback() = runBlocking {
        val game = parseTennisScoreboard(JSONObject(fixture("tennis-mensik-scoreboard.json")), "atp").single()
        var count = 0
        val provider = MatchoraProvider(fetch = { count++; throw SportsSourceHTTPException(403) }, now = { parseTimestamp(game.date)!! })
        try { provider.streams(game); fail("Denied lookup must stay denied") }
        catch (error: SportsSourceHTTPException) { assertEquals(403, error.status) }
        assertEquals(1, count)
    }

    @Test fun cancelledGatewayFallbackStopsWithoutBecomingAnAvailabilityError() = runBlocking {
        val game = parseTennisScoreboard(JSONObject(fixture("tennis-mensik-scoreboard.json")), "atp").single()
        var count = 0
        val provider = MatchoraProvider(fetch = { url ->
            count++
            if (url == MATCHORA_SCHEDULE) throw CancellationException("Fixture cancelled")
            throw SportsSourceHTTPException(503)
        }, now = { parseTimestamp(game.date)!! })
        try { provider.streams(game); fail("Cancelled lookup must stay cancelled") }
        catch (error: CancellationException) { assertEquals("Fixture cancelled", error.message) }
        assertEquals(2, count)
    }

    @Test fun playerPhotoDoesNotReplaceCountryFlag() {
        val raw = JSONObject(fixture("tennis-mensik-scoreboard.json"))
        val player = raw.getJSONArray("events").getJSONObject(0).getJSONArray("groupings").getJSONObject(0)
            .getJSONArray("competitions").getJSONObject(0).getJSONArray("competitors").getJSONObject(0)
        val athlete = player.getJSONObject("athlete")
        athlete.put("headshot", JSONObject().put("href", "https://a.espncdn.com/photo/player.jpg"))
        athlete.put("flag", JSONObject().put("href", "https://a.espncdn.com/countries/cze.png"))
        val game = parseTennisScoreboard(raw, "atp").single()
        val parsed = listOf(game.away, game.home).single { it.id == "atp-${player.text("id")}" }
        assertEquals("https://a.espncdn.com/countries/cze.png", parsed.logo)
        assertEquals("https://a.espncdn.com/photo/player.jpg", parsed.portrait)
    }

    @Test fun capturedMensikSourcesUseExactEventEvenWhenCatalogueOmitsIt() = runBlocking {
        val raw = JSONObject(fixture("tennis-mensik-scoreboard.json"))
        val game = parseTennisScoreboard(raw, "atp").single()
        val event = fixture("tennis-mensik-matchora.json")
        val requests = mutableListOf<String>()
        val provider = MatchoraProvider(fetch = { address ->
            requests += address
            assertEquals("https://matchora.to/api/v1/events/es185185", address)
            event
        }, now = { parseTimestamp(game.date)!! })
        val streams = provider.streams(game)
        assertTrue(streams.size > 3)
        assertTrue(streams.any { it.label.contains("TENNIS CHANNEL") })
        assertEquals(1, requests.size)
    }

    @Test fun liveServeRequiresExactlyOneExplicitCompetitorAndClearsAfterFinal() {
        val raw = JSONObject(fixture("tennis-mensik-scoreboard.json"))
        val match = raw.getJSONArray("events").getJSONObject(0).getJSONArray("groupings").getJSONObject(0).getJSONArray("competitions").getJSONObject(0)
        val competitors = match.getJSONArray("competitors").objects()
        competitors[0].put("possession", true); competitors[1].put("possession", false)
        val live = parseTennisScoreboard(raw, "atp").single()
        assertEquals("atp-${competitors[0].text("id")}", live.tennis!!.serverId)
        assertFalse(live.tennis!!.isDoubles)
        competitors[1].put("possession", true)
        assertNull(parseTennisScoreboard(raw, "atp").single().tennis!!.serverId)
        competitors[1].put("possession", false)
        match.getJSONObject("status").getJSONObject("type").put("state", "post")
        assertNull(parseTennisScoreboard(raw, "atp").single().tennis!!.serverId)
        assertTrue(TennisMatchInfo(TennisTour.ATP,"x","x",discipline="Men's Doubles").isDoubles)
    }
    private fun fixture(name: String) = javaClass.classLoader!!.getResourceAsStream("tennis/$name")!!.bufferedReader().use { it.readText().removePrefix("\uFEFF") }
    private fun espn(tour: String) = parseTennisScoreboard(JSONObject(fixture("$tour.json")), tour)

    @Test fun nestedTournamentsBecomeIndividualSinglesAndDoublesMatchesWithSetScores() {
        val games = espn("atp") + espn("wta")
        assertTrue(games.size >= 4)
        assertEquals(games.size, games.map { it.key }.toSet().size)
        assertTrue(games.all { it.league == League.TENNIS && it.id.startsWith("espn-${it.tennis!!.espnTour}-") })
        assertTrue(games.any { it.tennis!!.discipline.contains("Doubles") && it.home.name.contains("/") })
        assertTrue(games.all { it.tennis!!.homeSets.isNotEmpty() && it.tennis!!.awaySets.isNotEmpty() })
        assertTrue(games.all { it.finalWinner()?.id == it.tennis!!.winnerId })
        assertTrue(groupTennisGames(games).map { it.tour }.containsAll(listOf(TennisTour.ATP, TennisTour.WTA)))
    }

    @Test fun unknownTimeAndMissingScoreAreNeverInventedAndRetirementUsesFeedWinner() {
        val json = JSONObject(fixture("atp.json"))
        val match = json.getJSONArray("events").getJSONObject(0).getJSONArray("groupings").getJSONObject(0).getJSONArray("competitions").getJSONObject(0)
        match.put("timeValid", false)
        match.getJSONObject("status").getJSONObject("type").put("state", "pre")
        match.getJSONArray("competitors").objects().forEach { it.remove("linescores"); it.remove("winner") }
        val game = parseTennisScoreboard(json, "atp").first()
        assertFalse(game.tennis!!.timeKnown)
        assertEquals("", game.home.score)
        assertTrue(game.tennis!!.homeSets.isEmpty())
        assertFalse(game.canWatch(parseTimestamp(game.date)!!.minusSeconds(10)))
        assertNull(game.copy(state = "post", home = game.home.copy(score = "2"), away = game.away.copy(score = "1")).finalWinner())
    }

    @Test fun challengerUsesActualTableDatesOffsetAndPairsIncludesDoublesAndDoesNotInferLive() {
        val matches = parseChallengerSchedule(fixture("challenger.html"))
        assertEquals(3, matches.size)
        assertEquals("2026-10-28T02:10:00Z", matches.single { it.id == "challenger-3361803" }.date)
        assertEquals("post", matches.single { it.id == "challenger-3361803" }.state)
        assertEquals("pre", matches.single { it.id == "challenger-3360873" }.state)
        assertTrue(matches.any { it.tennis!!.discipline == "Doubles" && it.home.name.contains("/") })
        assertTrue(matches.none { it.live })
        assertTrue(matches.all { it.tennis!!.tour == TennisTour.CHALLENGER })
        assertEquals(1, groupTennisGames(matches).size)
        val toronto = ZoneId.of("America/Toronto")
        assertEquals(LocalDate.parse("2026-10-27"), parseTimestamp(matches.single { it.id == "challenger-3361803" }.date)!!.atZone(toronto).toLocalDate())
    }

    @Test fun malformedChallengerPageFailsInsteadOfInventingEmptyScheduleOrTimeZone() {
        try { parseChallengerSchedule("<html>Unavailable</html>"); fail("Missing timezone/date tables must be retryable") } catch (_: IOException) {}
        val wrong = fixture("challenger.html").replace("/seoul-challenger/2026/atp-men/", "/other-tournament/2026/atp-men/")
        assertTrue(parseChallengerSchedule(wrong).isEmpty())
    }

    @Test fun loadCombinesToursHandlesPartialFailuresAndFiltersWeekResponsesToLocalDay() = runBlocking {
        val requests = mutableListOf<String>()
        val day = LocalDate.parse("2026-10-28")
        val result = loadTennisSchedule(day, Instant.parse("2026-10-28T12:00:00Z"), ZoneId.of("America/Toronto")) { url ->
            requests += url
            when {
                "/atp/" in url -> throw IOException("Local ATP outage")
                "/wta/" in url -> fixture("wta.json")
                "tennisexplorer.com" in url -> fixture("challenger.html")
                "tennislive.net" in url -> "<script>window.TENNISLIVE_RUNTIME = {\"homepageTournaments\": []};</script>"
                else -> error("Unexpected endpoint $url")
            }
        }
        assertTrue(result.partial)
        assertEquals(listOf("challenger-3360873"), result.games.map { it.id })
        assertEquals(12, requests.size)
        assertTrue(requests.any { "day=29" in it })
    }

    @Test fun cancellationStopsAllTennisSources() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val job = async { loadTennisSchedule(LocalDate.now()) { started.complete(Unit); awaitCancellation() } }
        withTimeout(1000) { started.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test fun matchoraTennisUsesPublishedEsEventIdentityAndNumericChannelIdentityOnly() {
        val base = espn("wta").first()
        val now = Instant.parse("2026-10-28T10:00:00Z")
        val game = base.copy(date = now.toString(), state = "in")
        val id = game.tennis!!.matchoraEventId!!
        val event = JSONObject().put("id", id).put("sport", "Tennis").put("league", game.tennis!!.tournamentName)
            .put("home", game.home.name).put("away", game.away.name).put("kickoff", now.epochSecond).put("finished", false)
            .put("channels", JSONArray().put(JSONObject().put("id", "1234").put("name", "Tennis channel")
                .put("lang", "English").put("embed_url", "https://matchora.to/embed/channel/1234")))
            .put("embed_url", "https://matchora.to/embed/match/$id")
        assertTrue(matchoraEventMatches(event, game, now))
        assertEquals(2, matchoraSources(event).size)
        assertFalse(matchoraEventMatches(JSONObject(event.toString()).put("id", "es999999"), game, now))
        assertFalse(matchoraEventMatches(JSONObject(event.toString()).put("away", "Another player"), game, now))
        assertNull(matchoraEmbedURL("https://matchora.to/embed/channel/es1234", "channel", "es1234"))
        assertFalse(timstEventMatches(JSONObject().put("url", "event-${game.id}"), game))
    }

    @Test fun tennisRoomAndLeagueOrderStayStableAcrossPlatforms() {
        val game = espn("atp").first()
        assertEquals("TENNIS-${game.id.uppercase()}", chatRoomId(game))
        assertEquals(listOf(League.NHL, League.NBA, League.WNBA, League.NCAAM, League.NCAAW, League.NFL, League.CFL, League.NCAAF, League.TENNIS, League.MLB), sportsLeagueDisplayOrder)
        try { chatRoomId(game.copy(id = "../../other")); fail("Malformed IDs must not become chat paths") } catch (_: IllegalArgumentException) {}
        assertFalse(teamCloudKey(League.TENNIS, "A. Player / B. Player").contains("/"))
        assertEquals(teamCloudKey(League.TENNIS, "A. Player / B. Player"), teamCloudKey(League.TENNIS, "A. PLAYER / B. PLAYER"))
    }
}
