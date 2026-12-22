package com.streamify.app.player

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Completion includes the provider's descendant frames, not just the native JS dispatch. */
internal fun interface MultiWatchAudioTarget { suspend fun setAudible(audible: Boolean) }

internal data class MultiWatchAudioState(val selectedID: String? = null, val audibleID: String? = null, val error: String? = null)

/** Main-thread owner. Never cancel an in-flight handoff to start a competing unmute. */
internal class MultiWatchAudioCoordinator(private val scope: CoroutineScope, initialID: String? = null) {
    private val mutableState = MutableStateFlow(MultiWatchAudioState(selectedID = initialID))
    val state = mutableState.asStateFlow()
    private val targets = linkedMapOf<String, MultiWatchAudioTarget>()
    private var active = false
    private var revision = 0L
    private var worker: Job? = null

    fun register(id: String, target: MultiWatchAudioTarget) {
        check(targets[id] == null || targets[id] === target) { "Destroy the old player before replacing its audio target" }
        targets[id] = target
        reconcile()
    }

    // Call only after destroying this WebView; navigation keeps it in the mute barrier.
    fun destroyed(id: String, target: MultiWatchAudioTarget) {
        if (targets[id] !== target) return
        targets.remove(id)
        reconcile()
    }

    fun select(id: String?) { mutableState.value = mutableState.value.copy(selectedID = id); reconcile() }
    fun setActive(value: Boolean) { if (active != value) { active = value; reconcile() } }
    fun retry() = reconcile()

    private fun reconcile() {
        revision++
        if (worker != null) return
        // LAZY makes assignment happen before a dispatcher that runs inline completes it.
        val next = scope.launch(start = CoroutineStart.LAZY) { run() }
        worker = next
        next.start()
    }

    private suspend fun run() {
        try {
            while (true) {
                val request = revision
                val players = targets.toMap()
                mutableState.value = mutableState.value.copy(audibleID = null, error = null)
                var muteFailed = false
                for (target in players.values) {
                    try { target.setAudible(false) }
                    catch (failure: Exception) { currentCoroutineContext().ensureActive(); muteFailed = true }
                }
                if (request != revision) continue
                if (muteFailed) mutableState.value = mutableState.value.copy(error = "Audio couldn't switch. Try again.")
                else if (active) {
                    val id = mutableState.value.selectedID
                    val target = players[id]
                    if (target != null) {
                        try {
                            target.setAudible(true)
                            if (request == revision) mutableState.value = mutableState.value.copy(audibleID = id)
                        } catch (failure: Exception) {
                            currentCoroutineContext().ensureActive()
                            try { target.setAudible(false) } catch (_: Exception) { currentCoroutineContext().ensureActive() }
                            if (request == revision) mutableState.value = mutableState.value.copy(error = "Audio couldn't switch. Try again.")
                        }
                    }
                }
                if (request == revision) return
            }
        } finally { worker = null }
    }
}
