package com.streamify.app.player

import com.streamify.app.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class SportsServerPreferenceTest {
    private val tim = Stream("TimStreams · HD", "https://example.com/tim")
    private val chosen = Stream("Matchora · Game feed", "https://example.com/game-one")
    private val next = Stream("Matchora · Court 2", "https://example.com/game-two")
    private fun game(id: String) = Game(id, League.NBA, Instant.now().toString(), "in", "Q3",
        Team("home", "Toronto", "TOR", "", "", ""), Team("away", "Boston", "BOS", "", "", ""), "", "", "")

    @Test fun savedServerSurvivesNewSessionAndRotatedEventURLs() = runBlocking {
        var saved: String? = null
        val first = SportsPlayerSession(game("one"), loadGames = { Schedule(emptyList()) }, loadStreams = { listOf(tim, chosen) },
            preferredServer = { saved }, saveServer = { saved = it })
        first.start(); first.chooseSource(chosen); first.close()
        assertEquals(chosen.label, saved)
        val restored = SportsPlayerSession(game("two"), loadGames = { Schedule(emptyList()) }, loadStreams = { listOf(tim, next) },
            preferredServer = { saved }, saveServer = { saved = it })
        restored.start()
        assertEquals(next.url, restored.selection?.url)
        assertEquals(chosen.label, saved)
    }

    @Test fun missingPreferredProviderFallsBackWithoutForgettingIt() = runBlocking {
        var saved: String? = chosen.label
        val session = SportsPlayerSession(game("fallback"), loadGames = { Schedule(emptyList()) }, loadStreams = { listOf(tim) },
            preferredServer = { saved }, saveServer = { saved = it })
        session.start(); session.close()
        assertEquals(tim.url, session.selection?.url)
        assertEquals(chosen.label, saved)
        assertEquals(next, SportsServerPreference.source(listOf(tim, next), saved))
    }

    @Test fun explicitSourceTakesPriorityAndSelectingCurrentSourceRemembersIt() = runBlocking {
        var saved: String? = chosen.label
        val session = SportsPlayerSession(game("explicit"), initialURL = tim.url, loadGames = { Schedule(emptyList()) }, loadStreams = { listOf(tim, chosen) },
            preferredServer = { saved }, saveServer = { saved = it })
        session.start()
        assertEquals(tim.url, session.selection?.url)
        assertEquals(tim.label, saved)
        saved = null; session.chooseSource(tim)
        assertEquals(tim.label, saved)
        session.chooseSource(Stream("Unknown", "https://example.com/unknown"))
        assertEquals(tim.label, saved)
    }

    @Test fun exactChannelIsPreferredOverSameProviderAndEmptySourcesStayEmpty() {
        assertEquals(next, SportsServerPreference.source(listOf(chosen, next), "  MATCHORA · Court 2  "))
        assertNull(SportsServerPreference.source(emptyList(), chosen.label))
        assertEquals(tim, SportsServerPreference.source(listOf(tim, next), null))
    }

    @Test fun restoringThePlayingFallbackDoesNotEraseThePreferredProvider() = runBlocking {
        var saved: String? = chosen.label
        val session = SportsPlayerSession(game("restored"), initialURL = tim.url, loadGames = { Schedule(emptyList()) },
            loadStreams = { listOf(tim, next) }, preferredServer = { saved }, saveServer = { saved = it }, rememberInitialSource = false)
        session.start()
        assertEquals("Restoring the current game keeps its video.", tim.url, session.selection?.url)
        assertEquals(chosen.label, saved)
        session.close()
        assertEquals(next, SportsServerPreference.source(listOf(tim, next), saved))
    }
}
