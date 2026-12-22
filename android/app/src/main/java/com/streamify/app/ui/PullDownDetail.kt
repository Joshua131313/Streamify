package com.streamify.app.ui

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.streamify.app.data.Media
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/** Kept for simple detail hosts and the existing nested-scroll regression. */
@Composable
fun PullDownDetail(state: LazyListState, dismiss: () -> Unit, content: @Composable (Modifier) -> Unit) {
    DetailCardPresentation(null, state, dismiss, true) { modifier, _, _ -> content(modifier) }
}

/** A card presentation owns drag, toolbar close, and Android Back together. */
@Composable
fun MediaDetailCard(
    media: Media,
    state: LazyListState,
    dismiss: () -> Unit,
    active: Boolean = true,
    content: @Composable (Modifier, () -> Unit, Boolean) -> Unit
) = DetailCardPresentation(media, state, dismiss, active, content)

@Composable
private fun DetailCardPresentation(
    media: Media?,
    state: LazyListState,
    dismiss: () -> Unit,
    active: Boolean,
    content: @Composable (Modifier, () -> Unit, Boolean) -> Unit
) {
    val transitions = LocalMediaCardTransitions.current
    val origin = remember(media?.key) { media?.let { transitions?.consume(it.key) } }
    val density = LocalDensity.current.density
    val animate = ValueAnimator.areAnimatorsEnabled()
    val scope = rememberCoroutineScope()
    val currentDismiss by rememberUpdatedState(dismiss)
    val currentActive by rememberUpdatedState(active)
    val opening = remember { Animatable(if (origin != null && animate) 0f else 1f) }
    val closing = remember { Animatable(0f) }
    val rebound = remember { Animatable(0f) }
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var horizontalDrag by remember { mutableFloatStateOf(0f) }
    var isClosing by remember { mutableStateOf(false) }
    var closeStart by remember { mutableStateOf(Rect.Zero) }
    var closeStartCorner by remember { mutableFloatStateOf(0f) }
    var reboundJob by remember { mutableStateOf<Job?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { hostBounds = it.boundsInWindow() }) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val full = Rect(0f, 0f, width, height)
        val threshold = min(height * .22f, 180f * density).coerceAtLeast(100f * density)
        val sourceBounds = origin?.currentBounds()
        val sourceRect = sourceBounds?.translate(-hostBounds.left, -hostBounds.top)?.takeIf {
            it.width >= 24 * density && it.height >= 24 * density && it.overlaps(full)
        }
        // If its source disappeared, dismiss downward instead of inventing a
        // destination card. Normal source pages remain composed beneath us.
        val target = sourceRect ?: Rect(width * .08f, height + 32f * density, width * .92f, height * 1.84f + 32f * density)
        val dragProgress = (dragOffset / (threshold * 1.6f)).coerceIn(0f, 1f)
        val dragScale = 1f - .16f * dragProgress
        val left = width * (1f - dragScale) / 2 + horizontalDrag * .2f
        val top = height * (1f - dragScale) / 2 + dragOffset * .85f
        val dragged = Rect(left, top, left + width * dragScale, top + height * dragScale)
        val corner = if (isClosing) closeStartCorner + ((origin?.cornerDp ?: 24f) - closeStartCorner) * closing.value
            else if (opening.value < 1f) (origin?.cornerDp ?: 16f) * (1f - opening.value)
            else 28f * dragProgress
        val rect = if (isClosing) lerp(closeStart, target, closing.value)
            else if (opening.value < 1f && sourceRect != null) lerp(sourceRect, full, opening.value)
            else dragged
        val moving = isClosing || dragOffset > .5f || opening.value < .999f
        val closeCard: () -> Unit = {
            if (currentActive && !isClosing) {
                reboundJob?.cancel()
                closeStart = rect
                closeStartCorner = corner
                isClosing = true
                scope.launch {
                    if (animate) closing.animateTo(1f, spring(dampingRatio = .9f, stiffness = 350f))
                    currentDismiss()
                }
            }
        }
        val currentClose by rememberUpdatedState(closeCard)
        val settle: () -> Unit = {
            reboundJob?.cancel()
            reboundJob = scope.launch {
                rebound.snapTo(dragOffset)
                val start = dragOffset.coerceAtLeast(1f)
                val fromX = horizontalDrag
                if (animate) rebound.animateTo(0f, spring(dampingRatio = .85f, stiffness = 500f)) { dragOffset = value; horizontalDrag = fromX * (value / start) }
                dragOffset = 0f; horizontalDrag = 0f
            }
        }
        val currentSettle by rememberUpdatedState(settle)
        val connection = remember(state, threshold, height) {
            object : NestedScrollConnection {
                fun pull(available: Offset, source: NestedScrollSource): Offset {
                    if (!currentActive || isClosing || source != NestedScrollSource.UserInput || available.y == 0f) return Offset.Zero
                    if (dragOffset == 0f && (available.y < 0f || state.canScrollBackward)) return Offset.Zero
                    reboundJob?.cancel()
                    val previous = dragOffset
                    dragOffset = (previous + available.y * (if (available.y > 0f) .8f else 1f)).coerceIn(0f, height * .7f)
                    // Once an upward movement has undone the pull, give its
                    // remaining distance back to the ordinary detail scroll.
                    return Offset(0f, if (available.y < 0) dragOffset - previous else available.y)
                }
                override fun onPreScroll(available: Offset, source: NestedScrollSource) = pull(available, source)
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = pull(available, source)
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (dragOffset <= 0f || !currentActive) return Velocity.Zero
                    val fastDownward = available.y > 1500f * density && dragOffset > 32f * density
                    if (dragOffset >= threshold || fastDownward) currentClose() else currentSettle()
                    return Velocity(0f, available.y)
                }
            }
        }

        BackHandler(enabled = active) { currentClose() }
        LaunchedEffect(hostBounds.width, hostBounds.height) {
            if (hostBounds.width > 0 && hostBounds.height > 0 && opening.value < 1f) {
                opening.animateTo(1f, spring(dampingRatio = .9f, stiffness = 450f))
            }
        }
        val scrim = .45f * opening.value * (1f - if (isClosing) closing.value else dragProgress * .7f)
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = scrim.coerceIn(0f, 1f)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
            .clearAndSetSemantics { })

        // Keep Android video surfaces at alpha 1. Fade a correctly cropped copy
        // of the tapped poster over the page as its container returns to source.
        Box(Modifier.fillMaxSize().testTag("media-detail-card").graphicsLayer {
            translationX = rect.left; translationY = rect.top
            scaleX = rect.width / width; scaleY = rect.height / height
            transformOrigin = TransformOrigin(0f, 0f)
            shape = RoundedCornerShape((corner / min(scaleX, scaleY).coerceAtLeast(.01f)).dp)
            clip = true
            shadowElevation = if (moving) 16.dp.toPx() else 0f
        }.background(Canvas)) {
            content(Modifier.fillMaxSize().nestedScroll(connection).pointerInput(state) {
                // Observe release without stealing taps or horizontal rails.
                // Cancellation must also spring a partial pull back to rest.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var pressed: Boolean
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        pressed = event.changes.any { it.pressed }
                        if (dragOffset > 0 && !isClosing) event.changes.firstOrNull { it.id == down.id }?.let { horizontalDrag = it.position.x - down.position.x }
                    }
                    while (pressed)
                    scope.launch {
                        delay(40)
                        if (dragOffset > 0 && !isClosing && reboundJob?.isActive != true) currentSettle()
                    }
                }
            }, closeCard, moving)
        }
        val posterAlpha = if (sourceRect == null) 0f else if (isClosing) (closing.value * 1.7f).coerceIn(0f, 1f)
            else (1f - opening.value * 1.7f).coerceIn(0f, 1f)
        if (posterAlpha > 0f) {
            Box(Modifier.offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                .size((rect.width / density).dp, (rect.height / density).dp)
                .graphicsLayer { alpha = posterAlpha }
                .clip(RoundedCornerShape(corner.dp)).clearAndSetSemantics { }) {
                RemoteImage(origin?.image, null, Modifier.fillMaxSize())
            }
        }
    }
}
