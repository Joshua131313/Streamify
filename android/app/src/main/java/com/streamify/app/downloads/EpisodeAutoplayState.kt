package com.streamify.app.downloads

/** One instance belongs to one media/season/episode; provider changes reuse it. */
internal class EpisodeAutoplayState(private val countdownMillis: Long = 5_000) {
    var cancelled = false
        private set
    var dismissed = false
        private set
    var launched = false
        private set
    var elapsedMillis = 0L
        private set
    private var previousMillis: Long? = null
    private var previouslyActive = false

    val progress: Float get() = (elapsedMillis.toFloat() / countdownMillis).coerceIn(0f, 1f)
    val remainingSeconds: Long get() = ((countdownMillis - elapsedMillis).coerceAtLeast(0) + 999) / 1_000

    fun cancelAutomaticPlayback() {
        cancelled = true
        elapsedMillis = 0
        previouslyActive = false
    }

    fun watchCredits() {
        cancelAutomaticPlayback()
        dismissed = true
    }

    /** Without verified credit markers, automatic advancement waits for actual media end. */
    fun update(nowMillis: Long, offered: Boolean, ended: Boolean, visible: Boolean, resumed: Boolean): Boolean {
        val delta = previousMillis?.let { (nowMillis - it).coerceIn(0, 1_500) } ?: 0
        previousMillis = nowMillis
        val active = offered && ended && visible && resumed && !cancelled && !dismissed && !launched
        if (!offered) elapsedMillis = 0
        if (active && previouslyActive) elapsedMillis = (elapsedMillis + delta).coerceAtMost(countdownMillis)
        previouslyActive = active
        return active && elapsedMillis >= countdownMillis
    }

    fun suspendPresentation() { previouslyActive = false; previousMillis = null }

    /** Manual Next remains usable after canceling the timer. */
    fun claimAdvance(): Boolean {
        if (launched) return false
        launched = true
        return true
    }
}

internal fun playerChromeCanAutoHide(playing: Boolean?, loading: Boolean = false, ended: Boolean = false,
    panelOpen: Boolean = false, locked: Boolean = false): Boolean = playing != false && !loading && !ended && !panelOpen && !locked
