package com.streamify.app.player

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import kotlinx.coroutines.delay

@Composable
internal fun EpisodePrompts(player: Player, controls: CatalogControls, allowed: Boolean,
                            state: PlaybackDisplay, modifier: Modifier, report: (Boolean) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val autoplay = controls.autoplay
    val current by rememberUpdatedState(controls)
    var introEnd by remember { mutableStateOf<Double?>(null) }
    var showNext by remember { mutableStateOf(false) }
    var attributed by remember { mutableStateOf(false) }
    var fraction by remember { mutableFloatStateOf(0f) }
    var remaining by remember { mutableStateOf<Long?>(null) }
    DisposableEffect(autoplay) { onDispose { autoplay.suspendPresentation() } }
    LaunchedEffect(allowed, state.playing, state.ended, controls.hasNext, controls.segments) {
        while (true) {
            val position = player.currentPosition / 1_000.0
            val duration = player.duration / 1_000.0
            introEnd = if (allowed) controls.segments?.introEnd(position, duration) else null
            val outro = controls.segments?.isOutro(position, duration) == true
            val offered = controls.hasNext && (outro || state.ended)
            attributed = outro
            showNext = allowed && offered && !autoplay.dismissed && !autoplay.launched
            report(showNext)
            val active = (state.playing || state.ended) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            val due = autoplay.update(SystemClock.elapsedRealtime(), offered, outro || state.ended, showNext, active)
            fraction = autoplay.progress
            remaining = if (autoplay.cancelled) null else autoplay.remainingSeconds
            if (due && autoplay.claimAdvance()) { current.onNext(); return@LaunchedEffect }
            if (showNext && active && !autoplay.cancelled) withFrameMillis { } else delay(125L)
        }
    }
    if (allowed && (introEnd != null || showNext)) {
        Column(modifier, horizontalAlignment = Alignment.End) {
            if (introEnd != null || attributed) Text("IntroDB", color = Color.White.copy(.85f), fontSize = 11.sp,
                modifier = Modifier.background(Color.Black.copy(.55f)).padding(horizontal = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val end = introEnd
                if (end != null) {
                    PromptButton("Skip intro") { player.seekTo((end * 1_000).toLong()); introEnd = null }
                } else if (showNext) {
                    PromptButton("Watch Credits") { autoplay.watchCredits(); showNext = false }
                    val countdown = remaining
                    val label = if (countdown == null) "Next Episode" else "Next Episode · ${countdown}s"
                    val description = if (countdown == null) "Play next episode" else "Next episode playing in $countdown seconds"
                    PromptButton(label, Modifier.width(168.dp).semantics { contentDescription = description }
                        .drawBehind { drawRect(Color(0xFF66666C), size = Size(size.width * fraction, size.height)) }) {
                        if (autoplay.claimAdvance()) current.onNext()
                    }
                }
            }
        }
    }
}

@Composable
private fun PromptButton(label: String, decoration: Modifier = Modifier, action: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(7.dp)).background(Color(0xE625252A))
        .then(decoration).clickable(onClick = action).padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = Color.White, fontSize = 14.sp, maxLines = 1)
    }
}
