package com.streamify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.app.PlayerActivity
import com.streamify.app.data.History
import com.streamify.app.data.MediaType
import kotlin.math.ceil

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ContinueWatchingShelf(history: List<History>, provider: String, info:(com.streamify.app.data.Media)->Unit, remove:(com.streamify.app.data.Media)->Unit) {
    val context = LocalContext.current
    var selected by remember {mutableStateOf<History?>(null)}
    var selectedSource by remember { mutableStateOf<MediaCardSource?>(null) }
    val haptics=androidx.compose.ui.platform.LocalHapticFeedback.current
    selected?.let {entry -> MediaActionsSheet(entry.media,{selected=null},{selectedSource?.open { info(entry.media) } ?: info(entry.media)},entry.season,entry.episode,{remove(entry.media)})}
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Continue watching", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(history, key = { it.media.key }) { entry ->
                val source = rememberMediaCardSource(entry.media, entry.media.image(wide = true), 12f)
                val interaction = remember(entry.media.key) { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val hover by animateFloatAsState(if (hovered) 1f else 0f, tween(150), label = "Continue watching hover")
                val cardShape = RoundedCornerShape(12.dp)
                // Hover only observes enter/exit; wheel and drag events stay with the native lazy containers.
                Column(Modifier.width(184.dp).hoverable(interaction).combinedClickable(onClick=hapticClick { context.startActivity(PlayerActivity.mediaIntent(context, entry.media, entry.season, entry.episode, provider)) },onLongClick={haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress);selectedSource=source;selected=entry},onLongClickLabel="Show title actions")) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).then(source.modifier)
                        .shadow((hover * 8).dp, cardShape).clip(cardShape)
                        .border(1.dp, Color.White.copy(alpha = hover * .45f), cardShape)) {
                        RemoteImage(entry.media.image(wide = true), entry.media.title, Modifier.fillMaxSize().graphicsLayer {
                            scaleX = 1f + hover * .035f; scaleY = 1f + hover * .035f
                        }, fallbackUrl = entry.media.image())
                        Surface(Modifier.align(Alignment.Center).size(38.dp).graphicsLayer { scaleX = 1f + hover * .08f; scaleY = 1f + hover * .08f },
                            shape = CircleShape, color = Color.Black.copy(alpha = .65f + hover * .15f), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .8f + hover * .2f))) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.PlayArrow, "Resume ${entry.media.title}", Modifier.size(24.dp), tint = Color.White) }
                        }
                        if (entry.durationSeconds > 0) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = .3f)).semantics { contentDescription = "${(entry.progress * 100).toInt()} percent watched" }) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(entry.progress).background(StreamRed))
                        }
                    }
                    Text(entry.media.title, Modifier.padding(top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    val episode = if (entry.media.type == MediaType.TV) "S${entry.season} · E${entry.episode} · " else ""
                    Text(episode + if (entry.durationSeconds > 0) "${ceil((entry.durationSeconds-entry.positionSeconds).coerceAtLeast(0.0)/60).toInt()} min left" else "Recently watched",
                        Modifier.padding(top = 4.dp), color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}
