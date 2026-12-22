package com.streamify.app.player

import android.app.Activity
import android.animation.ValueAnimator
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.PixelCopy
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

internal data class SportsPlayerOrigin(val gameKey: String, val bounds: RectF, val background: Bitmap,
    val viewportWidth: Int, val viewportHeight: Int, val capturedAt: Long)

/** App-only, one-shot source image; no bitmap travels through Binder or disk. */
internal object SportsPlayerOrigins {
    private var pending: SportsPlayerOrigin? = null
    private var claimed: Pair<String, SportsPlayerOrigin>? = null
    fun capture(context: Context, gameKey: String, bounds: RectF?, open: () -> Unit) {
        pending = null
        val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
        if (activity == null) { open(); return }
        val root = activity.window.decorView
        if (bounds == null || bounds.width() < 24 || bounds.height() < 24 || root.width <= 0 || root.height <= 0) { open(); return }
        val captureScale = min(1f, min(840f / root.width, 1800f / root.height))
        val viewportWidth = root.width; val viewportHeight = root.height
        val finished = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        fun complete(origin: SportsPlayerOrigin?) {
            if (!finished.compareAndSet(false, true)) return
            pending = origin
            if (!activity.isFinishing && !activity.isDestroyed) open()
        }
        try {
            val bitmap = Bitmap.createBitmap((root.width * captureScale).roundToInt().coerceAtLeast(1),
                (root.height * captureScale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, bitmap, { result ->
                complete(if (result == PixelCopy.SUCCESS) SportsPlayerOrigin(gameKey, RectF(bounds), bitmap,
                    viewportWidth, viewportHeight, SystemClock.elapsedRealtime()) else null)
            }, handler)
            handler.postDelayed({ complete(null) }, 150)
        } catch (_: RuntimeException) { complete(null) }
    }
    fun claim(gameKey: String): String? {
        val origin = pending
        pending = null
        if (origin == null || origin.gameKey != gameKey || SystemClock.elapsedRealtime() - origin.capturedAt > 2_000) return null
        val token = UUID.randomUUID().toString()
        claimed = token to origin
        return token
    }
    fun take(token: String?, gameKey: String?): SportsPlayerOrigin? {
        val entry = claimed ?: return null
        if (entry.first != token) return null
        claimed = null
        return entry.second.takeIf { it.gameKey == gameKey && SystemClock.elapsedRealtime() - it.capturedAt < 10_000 }
    }
}

internal class SportsWatchSource(private val context: Context, private val gameKey: String) {
    private var bounds: RectF? = null
    private var opening = false
    val modifier = Modifier.onGloballyPositioned {
        val rect = it.boundsInWindow()
        bounds = RectF(rect.left, rect.top, rect.right, rect.bottom)
    }
    fun open(action: () -> Unit) {
        if (opening) return
        opening = true
        SportsPlayerOrigins.capture(context, gameKey, bounds) {
            action()
            Handler(Looper.getMainLooper()).postDelayed({ opening = false }, 350)
        }
    }
}

@Composable
internal fun rememberSportsWatchSource(gameKey: String): SportsWatchSource {
    val context = LocalContext.current
    return remember(context, gameKey) { SportsWatchSource(context, gameKey) }
}

/** Claim only a downward video drag after its direction is known. */
internal class SportsPlayerDismissGesture(context: Context) {
    var enabled: () -> Boolean = { false }
    var videoBounds: RectF? = null
    var changed: (Float, Float) -> Unit = { _, _ -> }
    var ended: (Float, Boolean) -> Unit = { _, _ -> }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop * 1.4f
    private var startX = 0f
    private var startY = 0f
    private var candidate = false
    private var claimed = false
    private var tracker: VelocityTracker? = null

    fun handle(event: MotionEvent, original: (MotionEvent) -> Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                startX = event.rawX; startY = event.rawY
                candidate = enabled() && videoBounds?.contains(startX, startY) == true
                if (candidate) tracker = VelocityTracker.obtain().also { it.addMovement(event) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> { if (claimed) ended(0f, true); reset() }
            MotionEvent.ACTION_MOVE -> {
                if (!candidate) return false
                tracker?.addMovement(event)
                val dx = event.rawX - startX; val dy = event.rawY - startY
                if (!claimed && (dy < -slop || abs(dx) > slop && abs(dx) > abs(dy))) { reset(); return false }
                if (!claimed && dy > slop && dy > abs(dx) * 1.25f && enabled()) {
                    MotionEvent.obtain(event).also { it.action = MotionEvent.ACTION_CANCEL; original(it); it.recycle() }
                    claimed = true
                }
                if (claimed) { changed(dx, dy.coerceAtLeast(0f)); return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val consumed = claimed
                if (consumed) {
                    tracker?.addMovement(event); tracker?.computeCurrentVelocity(1000)
                    ended(tracker?.yVelocity ?: 0f, event.actionMasked == MotionEvent.ACTION_CANCEL)
                }
                reset()
                return consumed
            }
        }
        return false
    }
    private fun reset() { candidate = false; claimed = false; tracker?.recycle(); tracker = null }
    fun cancel() { reset() }
    fun detach() { if (claimed) ended(0f, true); reset(); enabled = { false }; changed = { _, _ -> }; ended = { _, _ -> } }
}

/** Keeps the real activity opaque for system PiP; only its video card transforms. */
@Composable
internal fun SportsPlayerCardPresentation(origin: SportsPlayerOrigin?, gesture: SportsPlayerDismissGesture,
    enabled: Boolean, dismiss: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current.density
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val animate = ValueAnimator.areAnimatorsEnabled()
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var closing by remember { mutableStateOf(false) }
    var closeStart by remember { mutableStateOf(RectF()) }
    var transitionJob by remember { mutableStateOf<Job?>(null) }
    val closeProgress = remember { Animatable(0f) }
    val latestEnabled by rememberUpdatedState(enabled && !closing)
    val latestDismiss by rememberUpdatedState(dismiss)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val width = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val height = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val threshold = min(height * .22f, 180f * density).coerceAtLeast(100f * density)
        val scale = if (animate) 1f - min(.18f, dragY / height * .6f) else 1f
        val dragged = RectF(width * (1f - scale) / 2 + dragX * .2f,
            height * (1f - scale) / 2 + dragY * .8f,
            width * (1f + scale) / 2 + dragX * .2f, height * (1f + scale) / 2 + dragY * .8f)
        val source = origin?.takeIf { abs(it.viewportWidth - width) < 8 && abs(it.viewportHeight - height) < 8 }
        val target = source?.bounds ?: RectF(width * .08f, height * 1.05f, width * .92f, height * 1.89f)
        val rect = if (closing) RectF(
            closeStart.left + (target.left - closeStart.left) * closeProgress.value,
            closeStart.top + (target.top - closeStart.top) * closeProgress.value,
            closeStart.right + (target.right - closeStart.right) * closeProgress.value,
            closeStart.bottom + (target.bottom - closeStart.bottom) * closeProgress.value) else dragged
        val currentRect by rememberUpdatedState(rect)
        val release by rememberUpdatedState<(Float, Boolean) -> Unit>({ velocity, cancelled ->
            if (!cancelled && dragY >= threshold || !cancelled && dragY > 48 * density && velocity > 850 * density) {
                if (!closing) {
                    transitionJob?.cancel()
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    closeStart = RectF(currentRect); closing = true
                    transitionJob = scope.launch { if (animate) closeProgress.animateTo(1f, tween(300, easing = FastOutSlowInEasing)); latestDismiss() }
                }
            } else { transitionJob?.cancel(); transitionJob = scope.launch {
                val startX = dragX; val startY = dragY
                val rebound = Animatable(1f)
                if (animate) rebound.animateTo(0f, tween(220, easing = FastOutSlowInEasing)) { dragX = startX * value; dragY = startY * value }
                dragX = 0f; dragY = 0f
            } }
        })
        DisposableEffect(gesture) {
            gesture.enabled = { latestEnabled }
            gesture.changed = { x, y -> transitionJob?.cancel(); transitionJob = null; dragX = x; dragY = y }
            gesture.ended = { velocity, cancelled -> release(velocity, cancelled) }
            onDispose { gesture.detach() }
        }
        LaunchedEffect(enabled, width, height) {
            gesture.cancel(); transitionJob?.cancel(); transitionJob = null
            dragX = 0f; dragY = 0f; closing = false; closeProgress.snapTo(0f)
        }
        if (source != null && (dragY > 0 || closing)) Image(source.background.asImageBitmap(), null,
            Modifier.fillMaxSize().clearAndSetSemantics { }, contentScale = ContentScale.FillBounds)
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationX = rect.left; translationY = rect.top
            scaleX = rect.width() / width; scaleY = rect.height() / height
            transformOrigin = TransformOrigin(0f, 0f)
            val corner = if (closing) 13f else min(24f, dragY / density / 5)
            shape = RoundedCornerShape((corner / min(scaleX, scaleY).coerceAtLeast(.01f)).dp)
            clip = true
        }) { content() }
    }
}
