package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.streamify.app.data.LocalStore
import com.streamify.app.data.Media
import com.streamify.app.data.StreamifyRepository
import com.streamify.app.data.releaseLabel
import com.streamify.app.data.releasedForBrowsing
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private val HoverTrailerHeight = 200.dp

/** Pointer-only landscape preview floats above a stable portrait grid. Touch keeps its actions sheet. */
@Composable
internal fun MediaHoverPreview(media: Media, anchorHovered: Boolean, hovered: (Boolean) -> Unit, open: () -> Unit) {
    val interaction = remember(media.key) { MutableInteractionSource() }
    val active by interaction.collectIsHoveredAsState()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val window = LocalConfiguration.current
    val canPlayTrailer = (active || anchorHovered) && lifecycle.isAtLeast(Lifecycle.State.RESUMED) &&
        window.screenWidthDp >= 220 && window.screenHeightDp >= 240
    LaunchedEffect(active) { hovered(active) }
    DisposableEffect(media.key) { onDispose { hovered(false) } }
    val position = remember { object : PopupPositionProvider {
        override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset =
            IntOffset((anchorBounds.center.x - popupContentSize.width / 2).coerceIn(8, (windowSize.width - popupContentSize.width - 8).coerceAtLeast(8)),
                (anchorBounds.center.y - popupContentSize.height / 2).coerceIn(8, (windowSize.height - popupContentSize.height - 8).coerceAtLeast(8)))
    } }
    Popup(popupPositionProvider = position, properties = PopupProperties(focusable = false)) {
        Surface(Modifier.widthIn(max = 296.dp).width(296.dp).hoverable(interaction), shape = RoundedCornerShape(14.dp), color = Panel,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .16f)), shadowElevation = 12.dp) {
            Column {
                if (canPlayTrailer) HoverTrailerArtwork(media) else HoverArtwork(media)
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(media.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(if (media.releasedForBrowsing()) media.year else media.releaseLabel(), media.type.label).filter { it.isNotBlank() }.joinToString(" · "), color = Muted, style = MaterialTheme.typography.labelMedium)
                    if (media.overview.isNotBlank()) Text(media.overview, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = hapticClick(open), contentPadding = PaddingValues(horizontal = 0.dp)) {
                        Icon(Icons.Rounded.Info, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("More info")
                    }
                }
            }
        }
    }
}

@Composable
private fun HoverTrailerArtwork(media: Media) {
    val context = LocalContext.current.applicationContext
    var url by remember(media.key) { mutableStateOf<String?>(null) }
    LaunchedEffect(media.key, context) {
        delay(900)
        url = try {
            StreamifyRepository(LocalStore(context)).catalogTrailer(media)
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            null
        }
    }

    val trailer = url
    if (trailer == null) {
        HoverArtwork(media)
    } else {
        TrailerPreview(trailer, media.image(wide = true), active = true,
            height = HoverTrailerHeight, onPreviewFinished = { url = null })
    }
}

@Composable
private fun HoverArtwork(media: Media) {
    RemoteImage(media.image(wide = true), media.title, Modifier.fillMaxWidth().height(HoverTrailerHeight),
        fallbackUrl = media.image())
}
