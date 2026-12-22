package com.streamify.app.player

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class MultiWatchAudioCoordinatorTest {
    private class Player(val id: String, val events: MutableList<String>) : MultiWatchAudioTarget {
        var muted = true
        var action: suspend (Boolean) -> Unit = {}
        override suspend fun setAudible(audible: Boolean) {
            events += "$id:$audible"
            action(audible)
            muted = !audible
        }
    }
    private suspend fun MultiWatchAudioCoordinator.audible(id: String?) = withTimeout(2000) { state.first { it.audibleID == id } }

    @Test fun laterTileIsConfirmedMutedBeforeEarlierTileUnmutes() = runBlocking {
        val events = mutableListOf<String>(); val a = Player("a", events); val b = Player("b", events)
        val audio = MultiWatchAudioCoordinator(this)
        audio.register("a", a); audio.register("b", b); audio.setActive(true); audio.select("b"); audio.audible("b")
        events.clear()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        b.action = { audible -> if (!audible) { entered.complete(Unit); release.await() } }
        audio.select("a"); entered.await()
        assertTrue(a.muted); assertFalse(b.muted)
        assertFalse(events.contains("a:true"))
        release.complete(Unit); audio.audible("a")
        assertEquals(listOf("a:false", "b:false", "a:true"), events)
        assertTrue(b.muted); assertFalse(a.muted)
    }

    @Test fun failedMuteStillMutesRemainingPlayersAndNeverUnmutesTarget() = runBlocking {
        val events = mutableListOf<String>(); val a = Player("a", events); val b = Player("b", events)
        val audio = MultiWatchAudioCoordinator(this)
        audio.register("a", a); audio.register("b", b); audio.setActive(true); audio.select("b"); audio.audible("b")
        a.action = { if (!it) error("Missing child acknowledgement") }; events.clear()
        audio.select("a")
        withTimeout(2000) { audio.state.first { it.error != null } }
        assertEquals(listOf("a:false", "b:false"), events)
        assertTrue(b.muted); assertNull(audio.state.value.audibleID)
        a.action = {}; audio.retry(); audio.audible("a")
        assertNull(audio.state.value.error)
    }

    @Test fun newerSelectionInvalidatesPendingUnmuteWithoutCompetingWorker() = runBlocking {
        val events = mutableListOf<String>(); val a = Player("a", events); val b = Player("b", events)
        val audio = MultiWatchAudioCoordinator(this)
        audio.register("a", a); audio.register("b", b); audio.setActive(true); audio.select("a"); audio.audible("a")
        events.clear()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        a.action = { if (!it && !entered.isCompleted) { entered.complete(Unit); release.await() } }
        audio.select("b"); entered.await(); audio.select("a"); release.complete(Unit); audio.audible("a")
        assertFalse(events.contains("b:true"))
        assertEquals(listOf("a:false", "b:false", "a:false", "b:false", "a:true"), events)
    }

    @Test fun backgroundAndDestroyedPlayerKeepAudioOwnershipAccurate() = runBlocking {
        val events = mutableListOf<String>(); val a = Player("a", events); val b = Player("b", events)
        val audio = MultiWatchAudioCoordinator(this)
        audio.register("a", a); audio.register("b", b); audio.setActive(true); audio.select("b"); audio.audible("b")
        audio.setActive(false)
        withTimeout(2000) { while (!b.muted) yield() }
        assertNull(audio.state.value.audibleID)
        audio.destroyed("b", b); audio.select("a"); audio.setActive(true); audio.audible("a")
        events.clear(); audio.retry(); yield(); audio.audible("a")
        assertEquals(listOf("a:false", "a:true"), events)
    }

    @Test fun partialUnmuteFailureIsMutedAgainBeforeShowingRetry() = runBlocking {
        val events = mutableListOf<String>(); val a = Player("a", events)
        a.action = { if (it) error("Descendant unavailable") }
        val audio = MultiWatchAudioCoordinator(this)
        audio.register("a", a); audio.setActive(true); audio.select("a")
        withTimeout(2000) { audio.state.first { it.error != null } }
        assertEquals(listOf("a:false", "a:true", "a:false"), events)
        assertTrue(a.muted); assertNull(audio.state.value.audibleID)
    }
}
