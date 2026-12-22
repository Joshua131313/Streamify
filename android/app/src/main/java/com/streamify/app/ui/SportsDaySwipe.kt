package com.streamify.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import com.streamify.app.data.sportsDateWindow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.min

internal class SportsSwipeExclusions {
    val controls = mutableMapOf<Any, LayoutCoordinates>()
    fun contains(point: Offset) = controls.values.any { it.isAttached && it.boundsInWindow().contains(point) }
}

private val LocalSportsSwipeExclusions = staticCompositionLocalOf<SportsSwipeExclusions?> { null }

/** A control or horizontal game rail keeps its own gestures inside the schedule. */
@Composable
internal fun Modifier.excludeSportsDaySwipe(): Modifier {
    val exclusions = LocalSportsSwipeExclusions.current ?: return this
    val token = remember { Any() }
    DisposableEffect(exclusions, token) { onDispose { exclusions.controls.remove(token) } }
    return onGloballyPositioned { exclusions.controls[token] = it }
}

/** Only the games region moves. Calendar choices and root-tab taps never animate here. */
@Composable
internal fun SportsDaySwipeRegion(
    day: LocalDate, enabled: Boolean, changeDay: (LocalDate) -> Unit,
    content: @Composable (Modifier) -> Unit
) {
    val exclusions = remember { SportsSwipeExclusions() }
    val scope = rememberCoroutineScope()
    val currentDay by rememberUpdatedState(day)
    val currentChangeDay by rememberUpdatedState(changeDay)
    val density = LocalDensity.current.density
    val arrival = remember { Animatable(0f) }
    var arrivalJob by remember { mutableStateOf<Job?>(null) }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var travel by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(enabled) {
        if (!enabled) { arrivalJob?.cancel(); dragging = false; travel = 0f; arrival.snapTo(0f) }
    }
    val gesture = if (!enabled) Modifier else Modifier.pointerInput(exclusions, density) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val point = coordinates?.takeIf { it.isAttached }?.localToWindow(down.position)
            if (point == null || exclusions.contains(point)) return@awaitEachGesture
            val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var offset = Offset.Zero
            var accepted = false
            var cancelled = false
            var released = false
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || event.changes.count { it.pressed } > 1 || change.isConsumed) { cancelled = true; break }
                velocity.addPosition(change.uptimeMillis, change.position)
                if (!change.pressed) { released = true; break }
                offset += change.positionChange()
                if (!accepted) {
                    if (abs(offset.y) > viewConfiguration.touchSlop && abs(offset.y) >= abs(offset.x)) { cancelled = true; break }
                    accepted = abs(offset.x) > viewConfiguration.touchSlop && abs(offset.x) > abs(offset.y) * 1.6f
                }
                if (accepted) {
                    change.consume()
                    dragging = true
                    travel = offset.x
                }
            }
            dragging = false
            if (accepted) {
                val speed = velocity.calculateVelocity().x
                val distance = abs(offset.x)
                val committed = !cancelled && released && (distance > min(size.width * .24f, 88 * density) ||
                    (distance > 32 * density && abs(speed) > 800 * density && speed * offset.x > 0))
                val target = if (committed) currentDay.plusDays(if (offset.x < 0) 1 else -1)
                    .takeIf { it in sportsDateWindow(LocalDate.now()) } else null
                arrivalJob?.cancel()
                arrivalJob = scope.launch {
                    if (target != null) {
                        arrival.snapTo(if (offset.x < 0) 40 * density else -40 * density)
                        currentChangeDay(target)
                    } else arrival.snapTo((offset.x * .16f).coerceIn(-48 * density, 48 * density))
                    arrival.animateTo(0f, tween(180))
                }
            }
            travel = 0f
        }
    }
    CompositionLocalProvider(LocalSportsSwipeExclusions provides exclusions) {
        content(Modifier.onGloballyPositioned { coordinates = it }.then(gesture).graphicsLayer {
            translationX = if (!enabled) 0f else if (dragging) (travel * .16f).coerceIn(-48 * density, 48 * density) else arrival.value
        })
    }
}
