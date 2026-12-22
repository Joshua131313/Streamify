package com.streamify.app.ui

import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView

/** One light tick for a completed control activation, including accessibility clicks.
 * View.performHapticFeedback respects the device's touch-feedback setting. Do not use
 * this for drag/scroll updates, text entry, automatic playback or background work.
 */
@Composable
fun hapticClick(action: () -> Unit): () -> Unit {
    val view = LocalView.current
    return {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        action()
    }
}

/** Discrete checkbox/switch choices only; continuous sliders keep their normal feel. */
@Composable
fun hapticToggle(action: (Boolean) -> Unit): (Boolean) -> Unit {
    val view = LocalView.current
    return { checked ->
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        action(checked)
    }
}
