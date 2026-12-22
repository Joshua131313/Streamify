package com.streamify.app

import com.streamify.app.downloads.EpisodeAutoplayState
import com.streamify.app.downloads.episodeEndOffer
import com.streamify.app.downloads.playerChromeCanAutoHide
import org.junit.Assert.*
import org.junit.Test

class EpisodeAutoplayStateTest {
    @Test fun missingCreditMarkersNeverStartAnEarlyAutomaticCountdown() {
        val state = EpisodeAutoplayState()
        assertFalse(episodeEndOffer(2_845.0, 4_303.0)) // 47:25 in a roughly 71-minute episode
        assertTrue(episodeEndOffer(4_220.0, 4_303.0))
        for (now in 0L..20_000L step 250) assertFalse(state.update(now, offered = true, ended = false, visible = true, resumed = true))
        assertEquals(0, state.elapsedMillis)
        assertEquals(0f, state.progress)
    }

    @Test fun actualEndStartsFiveActiveSecondsAndAdvancesOnlyOnce() {
        val state = EpisodeAutoplayState()
        assertFalse(state.update(0, true, true, true, true))
        for (now in 250L..4_750L step 250) assertFalse(state.update(now, true, true, true, true))
        assertEquals(1, state.remainingSeconds)
        assertTrue(state.update(5_000, true, true, true, true))
        assertEquals(1f, state.progress)
        assertTrue(state.claimAdvance())
        assertFalse(state.claimAdvance())
        assertFalse(state.update(6_000, true, true, true, true))
    }

    @Test fun bareTapCancellationKeepsManualNextAndSurvivesSeekAndSourceReattachment() {
        val state = EpisodeAutoplayState()
        state.update(0, true, true, true, true)
        state.update(1_000, true, true, true, true)
        state.cancelAutomaticPlayback()
        assertTrue(state.cancelled)
        assertEquals(0f, state.progress)
        state.suspendPresentation() // old provider overlay detaches; the episode state is reused
        assertFalse(state.update(10_000, false, false, false, true)) // seek back / source loading
        for (now in 11_000L..30_000L step 1_000) assertFalse(state.update(now, true, true, true, true))
        assertTrue(state.claimAdvance()) // an explicit manual Next still works
    }

    @Test fun tappingDuringTheManualOfferAlsoCancelsLaterEndAutoplay() {
        val state = EpisodeAutoplayState()
        state.update(0, true, false, true, true)
        state.cancelAutomaticPlayback()
        for (now in 1_000L..12_000L step 1_000) assertFalse(state.update(now, true, true, true, true))
        assertTrue(state.cancelled)
        assertFalse(state.dismissed)
    }

    @Test fun hiddenAndBackgroundTimeDoNotConsumeCountdown() {
        val state = EpisodeAutoplayState()
        state.update(0, true, true, true, true)
        state.update(1_000, true, true, true, true)
        state.update(2_000, true, true, false, true)
        state.update(20_000, true, true, true, false)
        state.update(30_000, true, true, true, true)
        assertEquals(1_000, state.elapsedMillis)
        assertFalse(state.update(31_000, true, true, true, true))
        assertEquals(2_000, state.elapsedMillis)
    }

    @Test fun watchCreditsDoesNotRearmWhenReturningToTheEndOfTheSameEpisode() {
        val state = EpisodeAutoplayState()
        state.watchCredits()
        state.update(0, false, false, false, true)
        for (now in 1_000L..20_000L step 1_000) assertFalse(state.update(now, true, true, true, true))
        assertTrue(state.dismissed)
        assertTrue(state.cancelled)
        assertTrue(state.claimAdvance())
    }

    @Test fun trueNextEpisodeGetsItsOwnUncancelledCountdown() {
        val previousEpisode = EpisodeAutoplayState().apply { cancelAutomaticPlayback() }
        assertTrue(previousEpisode.cancelled)
        val nextEpisode = EpisodeAutoplayState()
        assertFalse(nextEpisode.cancelled)
        nextEpisode.update(0, true, true, true, true)
        for (now in 1_000L..4_000L step 1_000) assertFalse(nextEpisode.update(now, true, true, true, true))
        assertTrue(nextEpisode.update(5_000, true, true, true, true))
    }

    @Test fun chromeIdlePolicyKeepsPauseSeekPanelsLoadingAndEndControlsVisible() {
        assertTrue(playerChromeCanAutoHide(playing = true))
        assertTrue(playerChromeCanAutoHide(playing = null)) // an unobservable original source uses Sports-style idle chrome
        assertFalse(playerChromeCanAutoHide(playing = false))
        assertFalse(playerChromeCanAutoHide(playing = true, loading = true))
        assertFalse(playerChromeCanAutoHide(playing = true, panelOpen = true))
        assertFalse(playerChromeCanAutoHide(playing = true, locked = true))
        assertFalse(playerChromeCanAutoHide(playing = true, ended = true))
    }
}
