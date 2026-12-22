package com.streamify.app.player

import com.streamify.app.data.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class SportsPlayerSessionTest {
    private fun game(id: String, league: League = League.NBA, state: String = "in") = Game(id, league, Instant.now().toString(), state, "Q3",
        Team("home", "Toronto", "TOR", "", "", ""), Team("away", "Boston", "BOS", "", "", ""), "", "", "")
    private val alpha = Stream("Alpha", "https://example.com/alpha")
    private val bravo = Stream("Bravo", "https://example.com/bravo")

    @Test fun independentSelectionsRememberEachGamesSourceAndExcludeFinals() = runBlocking {
        val nba = game("nba")
        val nfl = game("nfl", League.NFL)
        val final = game("final", state = "post")
        val calls = mutableListOf<String>()
        val session = SportsPlayerSession(nba, loadGames = { Schedule(listOf(nba, nfl, final)) }, loadStreams = {
            calls += it.key; listOf(alpha, bravo)
        })
        session.start(); session.refresh(); session.chooseSource(bravo)
        assertEquals(setOf(nba.key, nfl.key), session.liveGames.map { it.key }.toSet())
        session.chooseGame(final)
        assertEquals(listOf(nba.key), calls)
        session.chooseGame(nfl)
        assertEquals(nfl.key, session.selection?.game?.key)
        assertEquals(alpha.url, session.selection?.url)
        session.chooseSource(bravo)
        session.chooseGame(nba)
        assertEquals(nba.key, session.selection?.game?.key)
        assertEquals(bravo.url, session.selection?.url)
        session.chooseSource(Stream("Unknown", "https://example.com/unknown"))
        assertEquals(bravo.url, session.selection?.url)
    }

    @Test fun failedLookupRetainsTheCurrentGameAndVideo() = runBlocking {
        val first = game("first")
        val next = game("next", League.NFL)
        val session = SportsPlayerSession(first, loadGames = { Schedule(listOf(first, next)) },
            loadStreams = { if (it.key == first.key) listOf(alpha) else emptyList() })
        session.start(); session.refresh()
        val original = session.selection
        session.chooseGame(next)
        assertEquals(original, session.selection)
        assertNotNull(session.error)
        assertNull(session.switchingKey)
    }

    @Test fun closeRejectsLateGameResponse() = runBlocking {
        val first = game("first")
        val next = game("next", League.NFL)
        val waiting = CompletableDeferred<Unit>()
        val response = CompletableDeferred<List<Stream>>()
        val session = SportsPlayerSession(first, loadGames = { Schedule(listOf(first, next)) }, loadStreams = {
            if (it.key == first.key) listOf(alpha) else { waiting.complete(Unit); response.await() }
        })
        session.start(); session.refresh()
        val pending = launch { session.chooseGame(next) }
        waiting.await(); session.close(); response.complete(listOf(bravo)); pending.join()
        assertEquals(first.key, session.selection?.game?.key)
        assertEquals(alpha.url, session.selection?.url)
        assertNull(session.switchingKey)
    }

    @Test fun finalUpdatesKeepTheActiveDocumentAndAllowARecentFinalToReopen() = runBlocking {
        val finish = Instant.now().plusSeconds(5)
        var instant = finish.minusSeconds(1)
        val first = game("first").copy(date = finish.minusSeconds(7200).toString())
        val final = first.copy(state = "post", status = "Final", endedAt = finish.toString())
        var snapshot = first
        val starts = mutableListOf<String>()
        val session = SportsPlayerSession(first, loadGames = { Schedule(listOf(snapshot)) },
            loadStreams = { listOf(alpha) }, selected = { _, url -> starts += url }, now = { instant })
        session.start()
        snapshot = final
        instant = finish.plusSeconds(30)
        session.refresh()
        assertEquals(final, session.selection?.game)
        assertEquals(listOf(alpha.url), starts)
        assertEquals(listOf(final), session.liveGames)
        val reopened = SportsPlayerSession(final, loadGames = { Schedule(listOf(final)) }, loadStreams = { listOf(alpha) }, now = { instant })
        reopened.start()
        assertEquals(alpha.url, reopened.selection?.url)
        instant = finish.plusSeconds(1800)
        session.refresh()
        assertTrue(session.liveGames.isEmpty())
        assertEquals(alpha.url, session.selection?.url)
        val expired = SportsPlayerSession(final, loadGames = { Schedule(emptyList()) },
            loadStreams = { fail("An expired final should not open a stream"); emptyList() }, now = { instant })
        expired.start()
        assertNull(expired.selection)
    }
}
