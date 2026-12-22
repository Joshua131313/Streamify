package com.streamify.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.streamify.app.data.Media

/** One opening captures one actual card, including duplicate titles in shelves. */
class MediaCardOrigin internal constructor(
    val mediaKey: String,
    val boundsInWindow: Rect,
    val image: String?,
    val cornerDp: Float,
    private val source: MediaCardSource
) {
    internal fun currentBounds(): Rect? = source.coordinates?.takeIf { it.isAttached }?.boundsInWindow()
}

@Stable
class MediaCardTransitions {
    private var pending: MediaCardOrigin? = null
    internal fun capture(source: MediaCardSource) {
        val bounds = source.coordinates?.takeIf { it.isAttached }?.boundsInWindow() ?: return
        if (bounds.width > 0 && bounds.height > 0) {
            pending = MediaCardOrigin(source.mediaKey, bounds, source.image, source.cornerDp, source)
        }
    }

    fun consume(mediaKey: String): MediaCardOrigin? {
        val result = pending?.takeIf { it.mediaKey == mediaKey }
        pending = null
        return result
    }
}

val LocalMediaCardTransitions = staticCompositionLocalOf<MediaCardTransitions?> { null }

@Stable
class MediaCardSource internal constructor(
    internal val mediaKey: String,
    internal val image: String?,
    internal val cornerDp: Float,
    private val transitions: MediaCardTransitions?
) {
    internal var coordinates: LayoutCoordinates? = null
    val modifier: Modifier = Modifier.onGloballyPositioned { coordinates = it }

    fun open(action: () -> Unit) {
        transitions?.capture(this)
        action()
    }
}

@Composable
fun rememberMediaCardSource(media: Media, image: String? = media.image(), cornerDp: Float = 8f): MediaCardSource {
    val transitions = LocalMediaCardTransitions.current
    return remember(media.key, image, cornerDp, transitions) { MediaCardSource(media.key, image, cornerDp, transitions) }
}
