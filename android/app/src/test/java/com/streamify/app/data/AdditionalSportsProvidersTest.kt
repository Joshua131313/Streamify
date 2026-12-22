package com.streamify.app.data

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AdditionalSportsProvidersTest {
    @Test fun publishedNcaaFbsKentStateAndCSSacramentoListingKeepsTheExactSchoolIdentity() {
        val start = Instant.parse("2026-10-31T02:30:00Z")
        val college = game(League.NCAAF, start).copy(
            home = Team("16", "Sacramento State Hornets", "SAC", "", "0", "", streamNames = listOf("Sacramento State")),
            away = Team("2309", "Kent State Golden Flashes", "KENT", "", "0", "", streamNames = listOf("Kent State")))
        val html = daddy(college, title = "🏈 NCAA FBS : Kent State 🇺🇸 vs CS Sacramento 🇺🇸", date = start.minusSeconds(86400), channels = listOf("/watch.php?id=45"))
        assertEquals(listOf("https://thedaddy.pk/watch.php?id=45"), daddyLiveWatchChannels(html, college, start).map { it.url })
        listOf("Sacramento Kings", "CS San Francisco", "Sacramento", "Kent").forEach { wrong ->
            assertTrue(daddyLiveWatchChannels(html.replace("CS Sacramento", wrong), college, start).isEmpty())
        }
        assertFalse(providerTeamsMatch("Kent State", "CS Sacramento", college.copy(league = League.NFL)))
    }

    private val now = Instant.now().truncatedTo(ChronoUnit.MINUTES)
    private val key = "provider-published-match-key"
    private fun game(league: League = League.NBA, start: Instant = now): Game {
        val names = when (league) {
            League.TENNIS -> error("Tennis has dedicated identity fixtures")
            League.NBA -> "Denver Nuggets" to "Golden State Warriors"
            League.WNBA -> "Las Vegas Aces" to "New York Liberty"
            League.NCAAM, League.NCAAW -> "Duke Blue Devils" to "North Carolina Tar Heels"
            League.NFL -> "Dallas Cowboys" to "Philadelphia Eagles"
            League.CFL -> "Montreal Alouettes" to "Edmonton Elks"
            League.NCAAF -> "Ohio State Buckeyes" to "Michigan Wolverines"
            League.NHL -> "Edmonton Oilers" to "Detroit Red Wings"
            League.MLB -> "Tampa Bay Rays" to "Milwaukee Brewers"
        }
        return Game("401909876", league, start.toString(), "in", "Live",
            Team("home", names.first, "HOME", "", "0", ""), Team("away", names.second, "AWAY", "", "0", ""), "", "", "")
    }
    private fun event(game: Game = game(), key: String = this.key) = JSONObject()
        .put("stream_key", key).put("league", if (game.league == League.NCAAF) "NCAA Football" else game.league.name)
        .put("name", "${game.away.name} vs ${game.home.name}")
        .put("category", game.league.sport).put("is_external", false)
        .put("match_timestamp", Instant.parse(game.date).epochSecond)
        .put("team1", JSONObject().put("name", game.away.name)).put("team2", JSONObject().put("name", game.home.name))
    private fun catalog(vararg values: JSONObject) = JSONObject().put("streams", JSONArray(values.toList())).toString()
    private fun sourceURL(game: Game = game()) = "https://strmfree.st/embed/${game.league.sport}/${key}1080p3"
    private fun sources(game: Game = game(), urls: List<String> = listOf(sourceURL(game)), key: String = this.key) =
        JSONObject().put("stream_key", key).put("sources", JSONArray(urls)).toString()
    private fun daddy(game: Game = game(), date: Instant = Instant.parse(game.date), title: String = "${game.league.name}: ${game.away.name} vs ${game.home.name}",
        channels: List<String> = listOf("/watch.php?id=12", "/watch.php?id=15")): String {
        val day = date.atZone(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("EEEE d MMM yyyy", Locale.ENGLISH))
        val time = Instant.parse(game.date).atZone(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("HH:mm"))
        return """<div class="schedule__day"><h2 class="schedule__dayTitle">$day - Schedule Time UK GMT</h2>
            <div class="schedule__event"><span class="schedule__time" data-time="$time">$time</span>
            <span class="schedule__eventTitle">$title</span><div class="schedule__channels">
            ${channels.mapIndexed { index, href -> "<a href=\"$href\">Published channel ${index + 1}</a>" }.joinToString("")}
            </div></div></div>"""
    }

    @Test fun streamFreeRequiresBothTeamIdentitiesExplicitLeagueAndTimeForAllSixLeagues() {
        League.entries.filter { it != League.TENNIS }.forEach { league ->
            val game = game(league)
            assertTrue(league.name, streamFreeEventMatches(event(game), game, now))
            assertFalse(streamFreeEventMatches(event(game).put("league", "Other league"), game, now))
            assertFalse(streamFreeEventMatches(event(game).put("category", "soccer"), game, now))
            assertFalse(streamFreeEventMatches(event(game).put("match_timestamp", now.plusSeconds(4 * 3600 + 1).epochSecond), game, now))
            assertFalse(streamFreeEventMatches(event(game).put("team1", JSONObject().put("name", "Other opponent")), game, now))
        }
        val game = game()
        assertFalse(streamFreeEventMatches(event().put("team1", JSONObject().put("name", "Golden State")), game, now))
        assertFalse(streamFreeEventMatches(event().put("team1", JSONObject().put("name", "Warriors")), game, now))
        assertFalse(streamFreeEventMatches(event().put("match_timestamp", now.epochSecond.toString()), game, now))
        assertFalse(streamFreeEventMatches(event().put("is_external", true), game, now))
        assertFalse(streamFreeEventMatches(event().put("is_external", "false"), game, now))
        assertFalse(streamFreeEventMatches(event().put("stream_key", "../guessed-key"), game, now))
        val old = game(start = now.minusSeconds(3 * 86400))
        assertFalse(streamFreeEventMatches(event(old), old, now))
    }

    @Test fun streamFreeDoesNotConfuseNbaAndWnbaAndSupportsExplicitCollegeSchoolAliases() {
        val wnba = game(League.WNBA)
        assertTrue(streamFreeEventMatches(event(wnba).put("team1", JSONObject().put("name", "New York Liberty W")), wnba, now))
        assertFalse(streamFreeEventMatches(event(wnba).put("league", "NBA"), wnba, now))
        val college = game(League.NCAAF).let { it.copy(home = it.home.copy(streamNames = listOf("Ohio State", "Buckeyes"))) }
        assertTrue(streamFreeEventMatches(event(college).put("team2", JSONObject().put("name", "Ohio State")), college, now))
        assertFalse(streamFreeEventMatches(event(college).put("league", "NCAA"), college, now))
        assertFalse(streamFreeEventMatches(event(college).put("team1", JSONObject().put("name", "Michigan State Spartans")), college, now))
    }

    @Test fun collegeUniversityPrefixIsAnchoredAndPreservesDistinctSchoolNamesForEveryProvider() {
        val college = game(League.NCAAF).let { it.copy(
            home = it.home.copy(name = "Western Kentucky Hilltoppers", streamNames = listOf("Western Kentucky")),
            away = it.away.copy(name = "Delaware Blue Hens", streamNames = listOf("Delaware"))) }
        assertTrue(providerTeamsMatch(" University  of Delaware 🇺🇸", "Western Kentucky 🇺🇸", college))
        assertTrue(providerTeamsMatch("Delaware", "Western Kentucky", college.copy(away = college.away.copy(streamNames = listOf("University of Delaware")))))
        listOf("University of Delaware State", "Northern University of Delaware", "Unknown School").forEach { wrong ->
            assertFalse(wrong, providerTeamsMatch(wrong, "Western Kentucky", college))
        }
        assertFalse(providerTeamsMatch("Delaware", "University of Kentucky", college))
        assertFalse(providerTeamsMatch("Delaware", "Western Kentucky State", college))
        assertFalse(providerTeamsMatch("University of Delaware", "Delaware", college))
        assertFalse(providerTeamsMatch("University of Delaware Blue Hens", "Western Kentucky Hilltoppers", college.copy(league = League.NFL)))
        val byu = college.copy(away = college.away.copy(name = "BYU Cougars", streamNames = listOf("BYU")))
        assertTrue(providerTeamsMatch("BYU", "Western Kentucky", byu))
        assertFalse(providerTeamsMatch("USC", "Western Kentucky", byu))
        assertFalse(providerTeamsMatch("BYU", "Western Kentucky", byu.copy(away = byu.away.copy(streamNames = emptyList()))))
    }

    @Test fun streamFreeUsesFreshPublishedSourcesAndTheNormalOfficialMirrorRule() = runBlocking {
        var watches = 0
        val calls = mutableListOf<String>()
        val fetch: suspend (String) -> String = { url ->
            calls += url
            when (url) {
                STREAMFREE_CATALOG -> catalog(event())
                "https://streamfree.top/api/v1/sources/$key" -> sources(urls = listOf(sourceURL() + "?obsolete=1", sourceURL(), "http://bad.example/player", "https://elsewhere.example/embed/basketball/${key}720p")).also { watches++ }
                else -> error("Unexpected request $url")
            }
        }
        val expected = listOf(Stream("StreamFree · 1080p · Source 3", "https://streamfree.top/embed/basketball/${key}1080p3"))
        assertEquals(expected, loadStreamFreeStreams(game(), fetch))
        assertEquals(expected, loadStreamFreeStreams(game(), fetch))
        assertEquals(2, watches)
        assertEquals(4, calls.size)
        assertTrue(calls.none { it.contains("backup-sources") || it.contains("streamed.pk") })
    }

    @Test fun streamFreeAcceptsPublishedSourceObjectsForCollegeFootballAlongsideLegacyStrings() = runBlocking {
        val college=game(League.NCAAF)
        val payload=JSONObject().put("stream_key",key).put("sources",JSONArray()
            .put(JSONObject().put("quality","FHD").put("url",sourceURL(college)))
            .put("https://strmfree.st/embed/football/${key}540p")
            .put(JSONObject().put("url","https://unrelated.example/player"))
            .put(JSONObject().put("url",42)))
        val result=loadStreamFreeStreams(college) {url->
            if(url==STREAMFREE_CATALOG)catalog(event(college))else payload.toString()
        }
        assertEquals(listOf("https://streamfree.top/embed/football/${key}1080p3","https://streamfree.top/embed/football/${key}540p"),result.map {it.url})
    }

    @Test fun streamFreeRetainsThePublishedMainCollegePlayerWhenDetailsAreEmpty() = runBlocking {
        for (league in listOf(League.NCAAM, League.NCAAW)) {
            val college = game(league)
            val result = loadStreamFreeStreams(college) { url ->
                if (url == STREAMFREE_CATALOG) catalog(event(college).put("iframe", sourceURL(college)))
                else sources(college, urls = emptyList())
            }
            assertEquals(listOf("https://streamfree.top/embed/basketball/${key}1080p3"), result.map { it.url })
        }
    }

    @Test fun streamFreeRetainsValidatedCatalogPlayersWhenDetailsFailOrAreUnreadable() = runBlocking {
        val college = game(League.NCAAM)
        for (failure in listOf("network", "html", "missing sources")) {
            val result = loadStreamFreeStreams(college) { url ->
                if (url == STREAMFREE_CATALOG) catalog(event(college).put("iframe", sourceURL(college)))
                else when (failure) {
                    "network" -> throw IOException("Sources unavailable")
                    "html" -> "<!doctype html><html>Unavailable</html>"
                    else -> JSONObject().put("stream_key", key).toString()
                }
            }
            assertEquals(failure, listOf("https://streamfree.top/embed/basketball/${key}1080p3"), result.map { it.url })
        }
        try {
            loadStreamFreeStreams(college) { url ->
                if (url == STREAMFREE_CATALOG) catalog(event(college)) else throw IOException("Sources unavailable")
            }
            fail("Without a validated catalog player a provider failure must still allow retry")
        } catch (_: IOException) { }
    }

    @Test fun streamFreeMergesPublishedAndRefreshedPlayersButOmitsInactiveAlternates() = runBlocking {
        val college = game(League.NCAAW)
        fun variant(suffix: String) = "https://strmfree.st/embed/basketball/$key$suffix"
        val item = event(college).put("iframe", variant("1080p")).put("additional_sources", JSONArray()
            .put(JSONObject().put("url", variant("1080p2")).put("live", true))
            .put(JSONObject().put("url", variant("1080p3")).put("live", false))
            .put(JSONObject().put("url", variant("720p4")))
            .put(JSONObject().put("url", "https://strmfree.st/embed/basketball/another-key1080p").put("live", true)))
        val details = JSONObject().put("stream_key", key).put("sources", JSONArray()
            .put(JSONObject().put("url", variant("1080p")).put("live", true))
            .put(JSONObject().put("url", variant("1080p2")).put("live", true))
            .put(JSONObject().put("url", variant("1080p3")).put("live", false))
            .put(JSONObject().put("url", variant("720p5")).put("live", true)))
        val result = loadStreamFreeStreams(college) { url -> if (url == STREAMFREE_CATALOG) catalog(item) else details.toString() }
        assertEquals(listOf("1080p", "1080p2", "720p5").map { "https://streamfree.top/embed/basketball/$key$it" }, result.map { it.url })
    }

    @Test fun streamFreeCatalogFallbackCannotEscapeTheMatchedKeyCategoryOrFixture() = runBlocking {
        val college = game(League.NCAAM)
        val valid = event(college).put("iframe", sourceURL(college))
        val result = loadStreamFreeStreams(college) { url ->
            if (url == STREAMFREE_CATALOG) catalog(valid)
            else sources(college, urls = listOf("https://strmfree.st/embed/basketball/another-key1080p"), key = "another-key")
        }
        assertEquals(listOf("https://streamfree.top/embed/basketball/${key}1080p3"), result.map { it.url })
        for (invalid in listOf("https://strmfree.st/embed/football/${key}1080p", "https://strmfree.st/embed/basketball/another-key1080p",
            "https://evil.example/embed/basketball/${key}1080p")) {
            assertTrue(loadStreamFreeStreams(college) { url ->
                if (url == STREAMFREE_CATALOG) catalog(event(college).put("iframe", invalid)) else sources(college, urls = emptyList())
            }.isEmpty())
        }
        var requests = 0
        assertTrue(loadStreamFreeStreams(college) {
            requests++
            catalog(valid.put("league", "NCAAW"))
        }.isEmpty())
        assertEquals(1, requests)
    }

    @Test fun streamFreeFallbackDoesNotSwallowCancellation() = runBlocking {
        try {
            loadStreamFreeStreams(game()) { url ->
                if (url == STREAMFREE_CATALOG) catalog(event().put("iframe", sourceURL())) else throw CancellationException("Cancelled")
            }
            fail("A cancelled request must not resume with the catalog fallback")
        } catch (_: CancellationException) { }
    }

    @Test fun malformedStreamFreeCatalogsAreRetryableAndNeverExposeJsonParserErrors() = runBlocking {
        for (body in listOf("<!doctype html><html>Service unavailable</html>", "[]", "{}", "{\"streams\":null}", "{\"streams\":\"maintenance\"}")) {
            try {
                loadStreamFreeStreams(game()) { body }
                fail("An HTML or invalid catalog must not be reported as no matching game")
            } catch (error: TimStreamsException) {
                assertTrue(error.message.orEmpty().contains("retry", ignoreCase = true))
                assertFalse(error.message.orEmpty().contains("JSONObject"))
                assertFalse(error.message.orEmpty().contains("<!doctype"))
            }
        }
        assertTrue(loadStreamFreeStreams(game()) { catalog() }.isEmpty())
    }

    @Test fun htmlFromOtherProvidersDoesNotHideAWorkingSourceAndRetryUsesFreshMetadata() = runBlocking {
        val calls = mutableListOf<String>()
        var unavailable = true
        val fetch: suspend (String) -> String = { url ->
            calls += url
            when {
                !unavailable && url == STREAMFREE_CATALOG -> catalog(event())
                !unavailable && url == "https://streamfree.top/api/v1/sources/$key" -> sources()
                url == DADDYLIVE_SCHEDULE -> throw IOException("Schedule unavailable")
                else -> "<!doctype html><html>Maintenance</html>"
            }
        }
        try { loadSportsProviderStreams(game(), fetch); fail("All failed services must offer retry") }
        catch (error: TimStreamsException) { assertFalse(error.message.orEmpty().contains("java.lang")) }
        unavailable = false
        assertEquals(listOf("https://streamfree.top/embed/basketball/${key}1080p3"),
            loadSportsProviderStreams(game(), fetch).map { it.url })
        assertEquals(2, calls.count { it == STREAMFREE_CATALOG })
        assertTrue(calls.none { "streamed.pk" in it })
    }

    @Test fun streamFreeRejectsWrongFreshIdentityUnknownHostsCredentialsAndNonpublishedPaths() = runBlocking {
        listOf("http://strmfree.st/embed/basketball/$key", "https://user:secret@strmfree.st/embed/basketball/$key",
            "https://strmfree.st.evil.example/embed/basketball/$key", "https://strmfree.st/embed/hockey/$key",
            "https://strmfree.st/embed/basketball/other-game", "https://strmfree.st/embed/basketball/$key/../other",
            "https://strmfree.st:8443/embed/basketball/$key").forEach { assertNull(it, streamFreePlayerURL(it, "basketball", key)) }
        assertTrue(loadStreamFreeStreams(game()) { if (it == STREAMFREE_CATALOG) catalog(event()) else sources(key = "another-event") }.isEmpty())
        var requests = 0
        assertTrue(loadStreamFreeStreams(game()) { requests++; catalog(event().put("league", "NHL")) }.isEmpty())
        assertEquals(1, requests)
    }

    @Test fun daddyMatchesEachLeagueAndRejectsCityOnlyOtherOpponentAndDifferentLeague() {
        League.entries.filter { it != League.TENNIS }.forEach { league ->
            val game = game(league)
            assertEquals(2, daddyLiveWatchChannels(daddy(game), game, now).size)
            assertTrue(daddyLiveWatchChannels(daddy(game, title = "Other: ${game.away.name} vs ${game.home.name}"), game, now).isEmpty())
            assertTrue(daddyLiveWatchChannels(daddy(game, title = "${league.name}: ${game.away.name} vs Wrong Opponent"), game, now).isEmpty())
        }
        assertTrue(daddyLiveWatchChannels(daddy(title = "NBA: Golden State vs Denver"), game(), now).isEmpty())
        assertTrue(daddyLiveWatchChannels(daddy(title = "WNBA: Golden State Warriors vs Denver Nuggets"), game(), now).isEmpty())
    }

    @Test fun daddyHandlesPreviousEveningsMidnightRolloverButRejectsStaleAndUndatedSchedules() {
        val overnight = Instant.parse("2026-10-27T02:00:00Z")
        val game = game(start = overnight)
        assertEquals(2, daddyLiveWatchChannels(daddy(game, date = overnight.minusSeconds(86400)), game, overnight).size)
        assertTrue(daddyLiveWatchChannels(daddy(game, date = overnight.minusSeconds(2 * 86400)), game, overnight).isEmpty())
        assertTrue(daddyLiveWatchChannels(daddy(game).replace("Tuesday 27 Oct 2026", "Date unavailable"), game, overnight).isEmpty())
        assertTrue(daddyLiveWatchChannels(daddy(game).replace("02:00", "07:00"), game, overnight).isEmpty())
        assertTrue(daddyLiveWatchChannels(daddy(game), game, overnight.plusSeconds(19 * 3600)).isEmpty())
    }

    @Test fun capturedCollegeScheduleMatchesFormalSchoolFlagsAndAfterMidnightGameWithoutMixingSchools() {
        val reference = Instant.parse("2026-10-28T00:30:00Z")
        fun college(away: String, awaySchool: String, home: String, homeSchool: String, at: String): Game =
            game(League.NCAAF, Instant.parse(at)).let { it.copy(
                away = it.away.copy(name = away, streamNames = listOf(awaySchool)),
                home = it.home.copy(name = home, streamNames = listOf(homeSchool))) }
        val delaware = college("Delaware Blue Hens", "Delaware", "Western Kentucky Hilltoppers", "Western Kentucky", "2026-10-27T23:00:00Z")
        val samHouston = college("Sam Houston Bearkats", "Sam Houston", "Missouri State Bears", "Missouri State", "2026-10-28T00:00:00Z")
        // Narrow public October27 schedule excerpt, matching the iOS108 fixture.
        val html = """<div class="schedule__day"><div class="schedule__dayTitle">Tuesday 27th Oct 2026 - Schedule Time UK GMT</div>
          <div class="schedule__category"><div class="schedule__categoryBody">
            <div class="schedule__event"><div class="schedule__eventHeader">
              <span class="schedule__time" data-time="23:00">23:00</span>
              <span class="schedule__eventTitle">🏈 College Football : University of Delaware 🇺🇸 vs Western Kentucky 🇺🇸</span>
            </div><div class="schedule__channels"><a href="/watch.php?id=308" title="CBS Sports Network">CBS Sports Network</a></div></div>
            <div class="schedule__event"><div class="schedule__eventHeader">
              <span class="schedule__time" data-time="00:00">00:00</span>
              <span class="schedule__eventTitle">🏈 College Football : Sam Houston 🇺🇸 vs Missouri State 🇺🇸</span>
            </div><div class="schedule__channels"><a href="/watch.php?id=45" title="ESPN2 USA">ESPN2 USA</a></div></div>
          </div></div></div>"""
        assertEquals(listOf(Stream("DaddyLive · CBS Sports Network", "https://thedaddy.pk/watch.php?id=308")), daddyLiveWatchChannels(html, delaware, reference))
        assertEquals(listOf(Stream("DaddyLive · ESPN2 USA", "https://thedaddy.pk/watch.php?id=45")), daddyLiveWatchChannels(html, samHouston, reference))
        val wrongSchool = delaware.copy(away = delaware.away.copy(name = "Delaware State Hornets", streamNames = listOf("Delaware State")))
        val wrongOpponent = samHouston.copy(home = samHouston.home.copy(name = "Missouri Tigers", streamNames = listOf("Missouri")))
        listOf(wrongSchool, wrongOpponent, samHouston.copy(date = "2026-10-29T00:00:00Z")).forEach {
            assertTrue(daddyLiveWatchChannels(html, it, reference).isEmpty())
        }
    }

    @Test fun daddyKeepsOnlyAdvertisedSafeWatchLinksAndNeverGuessesChannelEmbedPaths() {
        val channels = daddyLiveWatchChannels(daddy(channels = listOf("/watch.php?id=12", "/watch.php?id=12",
            "http://thedaddy.pk/watch.php?id=15", "https://evil.example/watch.php?id=15", "https://user:pass@thedaddy.pk/watch.php?id=15",
            "/watch.php?id=12&amp;token=secret", "/watch.php?id=../12", "/stream/stream-99.php")), game(), now)
        assertEquals(listOf(Stream("DaddyLive · Published channel 1", "https://thedaddy.pk/watch.php?id=12")), channels)
        assertEquals("https://thedaddy.pk/actual/player?channel=12", daddyLiveEmbedURL("<iframe id='playerFrame' src='/actual/player?channel=12'></iframe>", channels.single().url))
        assertEquals("https://public.player.example/advertised", daddyLiveEmbedURL("<textarea id='embedCode'>&lt;iframe src=\"https://public.player.example/advertised\"&gt;&lt;/iframe&gt;</textarea>", channels.single().url))
        assertNull(daddyLiveEmbedURL("<iframe src='https://ad.example/popup'></iframe><script>var channel=12</script>", channels.single().url))
        assertNull(daddyLiveEmbedURL("<iframe id='playerFrame' src='http://public.example/insecure'></iframe>", channels.single().url))
    }

    @Test fun daddyPicksTheClosestPublishedDoubleheaderInsteadOfMergingAnotherGamesChannels() {
        val game = game()
        val first = daddy(game, channels = listOf("/watch.php?id=12"))
        val later = daddy(game.copy(date = now.plusSeconds(3 * 3600).toString()), channels = listOf("/watch.php?id=99"))
        assertEquals(listOf("https://thedaddy.pk/watch.php?id=12"), daddyLiveWatchChannels(first + later, game, now).map { it.url })
    }

    @Test fun daddyWatchFetchesAreFreshBoundedToTwelveAndAtMostFourConcurrentWithPartialFailures() = runBlocking {
        val active = AtomicInteger(); val peak = AtomicInteger(); val watches = AtomicInteger()
        val fetch: suspend (String) -> String = { url ->
            if (url == DADDYLIVE_SCHEDULE) daddy(channels = (1..16).map { "/watch.php?id=$it" })
            else {
                val count = active.incrementAndGet(); peak.updateAndGet { maxOf(it, count) }; watches.incrementAndGet()
                try {
                    delay(20)
                    if (url.endsWith("=2")) throw IOException("Unavailable published channel")
                    "<iframe id='playerFrame' src='https://player.example/published/${url.substringAfter("id=")}'></iframe>"
                } finally { active.decrementAndGet() }
            }
        }
        val result = loadDaddyLiveStreams(game(), fetch)
        assertEquals(11, result.size); assertEquals(12, watches.get())
        assertTrue(peak.get() in 2..4)
        assertEquals(0, active.get())
        loadDaddyLiveStreams(game(), fetch)
        assertEquals("A second lookup must fetch each watch page again", 24, watches.get())
    }

    @Test fun aggregatorReturnsMultipleIndependentProvidersAndDeduplicatesActualUrls() = runBlocking {
        val same = "https://streamfree.top/embed/basketball/${key}1080p3"
        val timEvent = JSONObject().put("url", "published-${game().id}").put("genre", 7).put("isevent", true).put("vip", false)
            .put("streams", JSONArray().put(JSONObject().put("url", same).put("name", "Main").put("vip", false)))
        val matchoraEvent = JSONObject().put("id", "2601717").put("league", "NBA").put("home", game().home.name)
            .put("away", game().away.name).put("kickoff", now.epochSecond).put("finished", false).put("channel_count", 1)
            .put("embed_url", "https://matchora.to/embed/match/2601717").put("channels", JSONArray().put(JSONObject()
                .put("id", "836356").put("name", "NBA").put("lang", "English").put("playing", true)
                .put("embed_url", "https://matchora.to/embed/channel/836356")))
        val result = loadSportsProviderStreams(game(), { url -> when (url) {
            "https://tim-streams.com/api/live-upcoming" -> JSONObject().put("events", JSONArray().put(timEvent)).toString()
            "https://tim-streams.com/api/watch/published-${game().id}" -> { delay(40); JSONObject().put("type", "event").put("item", timEvent).toString() }
            MATCHORA_SCHEDULE -> JSONObject().put("events", JSONArray().put(matchoraEvent)).toString()
            "https://matchora.to/api/v1/events/2601717" -> matchoraEvent.toString()
            STREAMFREE_CATALOG -> catalog(event())
            "https://streamfree.top/api/v1/sources/$key" -> sources()
            DADDYLIVE_SCHEDULE -> daddy(channels = listOf("/watch.php?id=12"))
            "https://thedaddy.pk/watch.php?id=12" -> "<iframe id='playerFrame' src='https://daddy-player.example/public-12'></iframe>"
            "https://streamify.watch/api/streams?league=nba&gameId=${game().id}&provider=rocky" ->
                """[{"label":"RockyLive","embedUrl":"https://rockyvideo.st/fetch/rocky.php?hd=504"},
                    {"label":"Wrong host","embedUrl":"https://other.example/fetch/rocky.php?hd=504"}]"""
            "https://streamify.watch/api/streams?league=nba&gameId=${game().id}&provider=ondemand" ->
                """[{"label":"OnDemand","embedUrl":"https://ondemand.st/embed/?id=m${game().id}"},
                    {"label":"Wrong host","embedUrl":"https://other.example/embed/?id=m${game().id}"}]"""
            "https://streamify.watch/api/streams?league=nba&gameId=${game().id}&provider=esportex" ->
                """[{"label":"EmbedSportex · HD/iOS","embedUrl":"https://streams.esportex.site/playb#ZXhhbXBsZS0x"},
                    {"label":"Wrong host","embedUrl":"https://streams.esportex.site.example/playb#ZXhhbXBsZS0x"},
                    {"label":"Wrong path","embedUrl":"https://streams.esportex.site/playv#ZXhhbXBsZS0x"},
                    {"label":"Unexpected query","embedUrl":"https://streams.esportex.site/playb?other=1#ZXhhbXBsZS0x"}]"""
            else -> error("Unexpected endpoint $url")
        } })
        assertEquals(listOf(same, "https://matchora.to/embed/channel/836356", "https://matchora.to/embed/match/2601717",
            "https://daddy-player.example/public-12", "https://rockyvideo.st/fetch/rocky.php?hd=504",
            "https://ondemand.st/embed/?id=m${game().id}", "https://streams.esportex.site/playb#ZXhhbXBsZS0x"), result.map { it.url })
        assertTrue(result.first().label.startsWith("TimStreams"))
        assertTrue(result[1].label.startsWith("Matchora"))
        assertTrue(result[3].label.startsWith("DaddyLive"))
        assertTrue(result[4].label.startsWith("RockyLive"))
        assertEquals("OnDemand", result[5].label)
        assertEquals("EmbedSportex · HD/iOS", result.last().label)
    }

    @Test fun unavailableOrTimedOutProviderDoesNotEraseWorkingProviderAndCancellationPropagates() = runBlocking {
        val timedOut = AtomicBoolean()
        val result = loadSportsProviderStreams(game(), { url -> when (url) {
            "https://tim-streams.com/api/live-upcoming" -> try { delay(10_000); error("Should time out") } finally { timedOut.set(true) }
            STREAMFREE_CATALOG -> catalog(event())
            "https://streamfree.top/api/v1/sources/$key" -> sources()
            DADDYLIVE_SCHEDULE -> throw IOException("Other provider is offline")
            else -> error("Unexpected request")
        } }, timeoutMillis = 80)
        assertTrue(timedOut.get())
        assertEquals(1, result.size)
        val expectedProviderCount = 7
        val started = AtomicInteger(); val stopped = AtomicInteger(); val allStarted = CompletableDeferred<Unit>()
        val pending = async { loadSportsProviderStreams(game(), fetch = {
            if (started.incrementAndGet() == expectedProviderCount) allStarted.complete(Unit)
            try { awaitCancellation() } finally { stopped.incrementAndGet() }
        }) }
        withTimeout(2_000) { allStarted.await() }; pending.cancelAndJoin()
        assertEquals(expectedProviderCount, stopped.get())
        assertTrue(pending.isCancelled)
    }

    @Test fun nonwatchableGameNeverContactsAnyProvider() = runBlocking {
        val fetch: suspend (String) -> String = { error("No discovery for a final or distant event") }
        assertTrue(loadSportsProviderStreams(game().copy(state = "post"), fetch).isEmpty())
        assertTrue(loadSportsProviderStreams(game().copy(state = "pre", date = now.plusSeconds(7200).toString()), fetch).isEmpty())
    }

    @Test fun allProvidersFailWithATransportErrorInsteadOfPretendingNoGameMatches() = runBlocking {
        try {
            loadSportsProviderStreams(game(), fetch = { throw IOException("Local provider outage fixture") })
            fail("When every provider fails, the player must receive a retryable failure.")
        } catch (error: IOException) { assertEquals("Local provider outage fixture", error.message) }
    }

    @Test fun sourceTransportCancellationAndProviderDeadlineDisconnectTheirRealWorkerConnection() = runBlocking {
        val first = BlockingConnection()
        val pending = async { requestSportsSource(first.url.toString()) { first } }
        withContext(Dispatchers.IO) { assertTrue(first.started.await(2, TimeUnit.SECONDS)) }
        pending.cancelAndJoin()
        assertTrue(first.disconnected.get())
        withContext(Dispatchers.IO) { assertTrue(first.stopped.await(2, TimeUnit.SECONDS)) }

        val second = BlockingConnection()
        assertNull(withTimeoutOrNull(80) { requestSportsSource(second.url.toString()) { second } })
        assertTrue(second.disconnected.get())
        withContext(Dispatchers.IO) { assertTrue(second.stopped.await(2, TimeUnit.SECONDS)) }
    }

    @Test fun sourceTransportKeepsHttpsQueriesAndHeadersWithoutChangingGlobalCatalogPolicy() = runBlocking {
        val address = "https://public.example/catalog?fresh=1&league=nba"
        val connection = object : HttpURLConnection(URL(address)) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getInputStream(): InputStream = ByteArrayInputStream("{\"ok\":true}".toByteArray())
        }
        assertEquals("{\"ok\":true}", requestSportsSource(address) { requested -> assertEquals(address, requested); connection })
        assertEquals(3500, connection.connectTimeout); assertEquals(3500, connection.readTimeout)
        assertFalse(connection.useCaches)
        assertEquals("no-cache", connection.getRequestProperty("Cache-Control"))
        assertEquals("Streamify-Android/1.0", connection.getRequestProperty("User-Agent"))
        assertNull(connection.getRequestProperty("Authorization"))
        listOf("http://public.example/source", "https://user:pass@public.example/source", "javascript:alert(1)").forEach {
            try { requestSportsSource(it) { error("Unsafe URL must be rejected before opening a connection") }; fail("Unsafe source accepted") }
            catch (_: IOException) {}
        }
    }

    private class BlockingConnection : HttpURLConnection(URL("https://public.example/blocked-source")) {
        val started = CountDownLatch(1); val stopped = CountDownLatch(1)
        val disconnected = AtomicBoolean(); private val released = CountDownLatch(1)
        override fun connect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun disconnect() { disconnected.set(true); released.countDown() }
        override fun getInputStream(): InputStream = object : InputStream() {
            override fun read(): Int {
                started.countDown()
                try { released.await(); throw IOException("Socket disconnected") }
                finally { stopped.countDown() }
            }
        }
    }
}
