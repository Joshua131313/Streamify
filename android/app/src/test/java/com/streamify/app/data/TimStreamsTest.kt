package com.streamify.app.data

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class TimStreamsTest {
    private val game = Game("401909876", League.NBA, "2026-10-27T02:00Z", "in", "Live",
        Team("7", "Denver Nuggets", "DEN", "", "90", ""), Team("9", "Golden State Warriors", "GS", "", "88", ""), "", "", "")
    private val key = "golden-state-warriors-v-denver-nuggets-401909876"
    private val catalogURL = "https://tim-streams.com/api/live-upcoming"
    private val watchURL get() = "https://tim-streams.com/api/watch/$key"
    private fun source(url: String = "https://player.example/live?connection=1&quality=1080", name: String = "NBA League Pass", vip: Any = false) =
        JSONObject().put("url", url).put("name", name).put("vip", vip)
    private fun event(game: Game = this.game, key: String = this.key, genre: Any = when (game.league) {
        League.NBA, League.WNBA, League.NCAAM, League.NCAAW -> 7; League.NFL, League.NCAAF -> 8; League.MLB -> 9; League.NHL -> 11; League.TENNIS, League.CFL -> -1
    }, sources: List<JSONObject> = listOf(source())) = JSONObject().put("url", key).put("name", "Golden State Warriors @ Denver Nuggets")
        .put("genre", genre).put("sub_genre", 1).put("time", "2026-10-26T22:00").put("isevent", true).put("vip", false).put("streams", JSONArray(sources))
    private fun catalog(vararg events: JSONObject) = JSONObject().put("events", JSONArray(events.toList())).put("genres", JSONArray()).toString()
    private fun watch(item: JSONObject = event(), type: String = "event") = JSONObject().put("genre_name", "Basketball")
        .put("is_vip_user", false).put("type", type).put("item", item).toString()

    @Test fun matchesExactEspnIdentityAndSportForEverySupportedLeague() {
        League.entries.filter { it != League.TENNIS && it != League.CFL }.forEach { league ->
            val selectedGame = game.copy(league = league)
            assertTrue("$league must use its sport's actual catalog genre", timstEventMatches(event(selectedGame), selectedGame))
            assertFalse(timstEventMatches(event(selectedGame, genre = 99), selectedGame))
        }
        assertFalse(timstEventMatches(event(key = "other-event-401909875"), game))
        assertFalse(timstEventMatches(event(key = "game-1401909876"), game))
        assertFalse(timstEventMatches(event(), game.copy(id = "")))
        assertFalse(timstEventMatches(event(genre = 8), game.copy(league = League.CFL)))
    }

    @Test fun channelsVipAndMissingOrCoercedFlagsNeverBecomeGameSources() {
        assertFalse(timstEventMatches(event().put("isevent", false), game))
        assertFalse(timstEventMatches(event().put("isevent", "true"), game))
        assertFalse(timstEventMatches(event().put("vip", true), game))
        assertFalse(timstEventMatches(event().put("vip", "false"), game))
        assertFalse(timstEventMatches(event().also { it.remove("vip") }, game))
        assertFalse(timstEventMatches(event(key = "redzone"), game.copy(league = League.NFL)))
    }

    @Test fun unsafeCatalogKeysCannotAlterThePublicWatchPath() {
        listOf("../$key", "x/$key", "$key?x=1", "https://other.example/$key", "a".repeat(241) + "-${game.id}").forEach { unsafe ->
            assertFalse(unsafe, timstEventMatches(event(key = unsafe), game))
        }
    }

    @Test fun onlyFreeCredentiallessHttpsSourceUrlsSurviveAndReturnedQueryIsPreserved() {
        val actual = "https://player.example/embed/channel?connection=2&quality=1080"
        val selected = event(sources = listOf(source(actual, "  Main source  "), source(actual, "Duplicate"),
            source("http://player.example/insecure"), source("https://user:password@player.example/private"),
            source("javascript:alert(1)"), source("https://player.example/vip", vip = true),
            source("https://player.example/coerced", vip = "false")))
        assertEquals(listOf(Stream("TimStreams · Main source", actual)), timstStreams(selected, game))
        assertTrue(timstStreams(selected, game.copy(id = "401909875")).isEmpty())
    }

    @Test fun everyLookupUsesFreshWatchSourcesInsteadOfTheCatalogCopyOrDeadProvider() = runBlocking {
        val calls = mutableListOf<String>()
        var watches = 0
        val fetch: suspend (String) -> String = { url ->
            calls += url
            when (url) {
                catalogURL -> catalog(event(sources = listOf(source("https://player.example/stale-catalog-copy"))))
                watchURL -> watch(event(sources = listOf(source("https://player.example/fresh?connection=${++watches}"))))
                else -> error("Unexpected endpoint $url")
            }
        }
        assertEquals("https://player.example/fresh?connection=1", loadTimStreams(game, fetch = fetch).single().url)
        assertEquals("https://player.example/fresh?connection=2", loadTimStreams(game, fetch = fetch).single().url)
        assertEquals(listOf(catalogURL, watchURL, catalogURL, watchURL), calls)
        assertTrue(calls.none { it.contains("streamed.pk") })
    }

    @Test fun noMatchingGameDoesNotRequestAnotherGamesSourcesOrGuessAPlayerUrl() = runBlocking {
        val calls = mutableListOf<String>()
        val result = loadTimStreams(game) { url ->
            calls += url
            assertEquals(catalogURL, url)
            catalog(event(key = "other-game-401909875"), event(genre = 11), event().put("isevent", false))
        }
        assertTrue(result.isEmpty())
        assertEquals(listOf(catalogURL), calls)
    }

    @Test fun freshWatchMustKeepTheExactCatalogKeyTypeAndFreeEventIdentity() = runBlocking {
        val malformed = listOf(watch(event(key = "different-prefix-${game.id}")), watch(type = "channel"),
            watch(event(genre = 11)), watch(event().put("vip", true)), JSONObject().put("type", "event").toString())
        malformed.forEach { response ->
            try {
                loadTimStreams(game) { if (it.endsWith("/api/live-upcoming")) catalog(event()) else response }
                fail("A changed watch identity must not start a different stream.")
            } catch (error: TimStreamsException) { assertTrue(error.message.orEmpty().contains("unreadable response")) }
        }
    }

    @Test fun htmlClosureAndMalformedJsonHaveReadableErrorsOnBothOfficialHosts() = runBlocking {
        listOf("<!doctype html><title>Provider Closure</title>", "{\"broken\":", "{\"events\":\"not an array\"}").forEach { body ->
            var requests = 0
            try {
                loadTimStreams(game) { url -> requests++; assertTrue(url in listOf(catalogURL, "https://timst.top/api/live-upcoming")); body }
                fail("Non-catalog data must be rejected.")
            } catch (error: TimStreamsException) {
                assertEquals(2, requests)
                assertTrue(if (body.startsWith("<")) error.message.orEmpty().contains("currently unavailable") else error.message.orEmpty().contains("unreadable response"))
            }
        }
    }

    @Test fun networkAndCancellationFailuresArePreserved() = runBlocking {
        val network = IOException("Local transport fixture")
        try { loadTimStreams(game) { throw network }; fail("Transport must fail.") }
        catch (error: IOException) {
            assertEquals(network.message, error.message)
            // Coroutine timeout boundaries may recover the exception stack by
            // copying it; the exact transport exception must remain its cause.
            assertTrue(generateSequence<Throwable>(error) { it.cause }.any { it === network })
        }
        val started = CompletableDeferred<Unit>()
        val blocked = CompletableDeferred<String>()
        var requests = 0
        val task = async {
            loadTimStreams(game) { requests++; started.complete(Unit); blocked.await() }
        }
        started.await(); task.cancel()
        try { task.await(); fail("Cancelled lookup must not start playback.") }
        catch (_: CancellationException) { assertEquals(1, requests) }
    }

    @Test fun finalAndDistantPregameDoNotRequestSources() = runBlocking {
        val fetch: suspend (String) -> String = { error("Non-watchable game must not contact provider") }
        assertTrue(loadTimStreams(game.copy(state = "post"), fetch = fetch).isEmpty())
        assertTrue(loadTimStreams(game.copy(state = "pre", date = "2999-01-01T00:00:00Z"), fetch = fetch).isEmpty())
    }

    @Test fun normalComCatalogFailureUsesMirrorCatalogAndMirrorWatchTogether() = runBlocking {
        val calls = mutableListOf<String>()
        val result = loadTimStreams(game) { url ->
            calls += url
            when (url) {
                catalogURL -> throw IOException("Normal host unavailable")
                "https://timst.top/api/live-upcoming" -> catalog(event())
                "https://timst.top/api/watch/$key" -> watch()
                else -> error("Catalog and watch must stay on the selected host: $url")
            }
        }
        assertEquals(1, result.size)
        assertEquals(listOf(catalogURL, "https://timst.top/api/live-upcoming", "https://timst.top/api/watch/$key"), calls)
    }

    @Test fun failedNormalWatchNeverCombinesItsCatalogKeyWithAMirrorWatch() = runBlocking {
        val calls = mutableListOf<String>()
        val mirrorKey = "fresh-mirror-${game.id}"
        val result = loadTimStreams(game) { url ->
            calls += url
            when (url) {
                catalogURL -> catalog(event())
                watchURL -> throw IOException("Primary watch unavailable")
                "https://timst.top/api/live-upcoming" -> catalog(event(key = mirrorKey))
                "https://timst.top/api/watch/$mirrorKey" -> watch(event(key = mirrorKey, sources = listOf(source("https://player.example/mirror-fresh"))))
                else -> error("Do not reuse another host's stale watch key: $url")
            }
        }
        assertEquals("https://player.example/mirror-fresh", result.single().url)
        assertEquals(4, calls.size)
    }

    @Test fun aSlowNormalHostIsCancelledBeforeTryingTheOfficialMirror() = runBlocking {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        val result = loadTimStreams(game, hostTimeoutMillis = 50) { url ->
            when (url) {
                catalogURL -> try { awaitCancellation() } finally { cancelled.set(true) }
                "https://timst.top/api/live-upcoming" -> catalog(event())
                "https://timst.top/api/watch/$key" -> watch()
                else -> error("Unexpected public endpoint")
            }
        }
        assertTrue(cancelled.get())
        assertEquals(1, result.size)
    }

    @Test fun explicitMaintenanceUsesTheOfficialAlternateWithoutReusingAStaleWatchKey() = runBlocking {
        val calls = mutableListOf<String>()
        val mirrorKey = "fresh-mirror-${game.id}"
        val result = loadTimStreams(game) { url ->
            calls += url
            when (url) {
                catalogURL -> "{\"events\":null,\"genres\":[]}"
                "https://timst.top/api/live-upcoming" -> catalog(event(key = mirrorKey))
                "https://timst.top/api/watch/$mirrorKey" -> watch(event(key = mirrorKey))
                else -> error("Maintenance cannot reuse any stale event address: $url")
            }
        }
        assertEquals(1, result.size)
        assertEquals(listOf(catalogURL, "https://timst.top/api/live-upcoming", "https://timst.top/api/watch/$mirrorKey"), calls)
    }

    @Test fun bothOfficialMaintenanceResponsesAreRetryableFailureRatherThanAnEmptySchedule() = runBlocking {
        var requests = 0
        try {
            loadTimStreams(game) { requests++; "{\"events\":null}" }
            fail("Maintenance cannot be reported as a successful empty schedule")
        } catch (error: TimStreamsException) {
            assertEquals(2, requests)
            assertTrue(error.message.orEmpty().contains("currently unavailable"))
        }
    }
}
