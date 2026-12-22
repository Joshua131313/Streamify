package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.app.data.History
import com.streamify.app.data.MediaType

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun WatchHistoryRow(entry: History, details: () -> Unit, resume: () -> Unit, actions: () -> Unit, source: MediaCardSource) {
    val subtitle = listOfNotNull(
        when (entry.media.type) { MediaType.TV -> "S${entry.season} · E${entry.episode}"; MediaType.ANIME -> "Episode ${entry.episode}"; else -> null },
        if (entry.durationSeconds > 0) if (entry.completed) "Watched" else "${kotlin.math.ceil((entry.durationSeconds - entry.positionSeconds).coerceAtLeast(0.0) / 60).toInt()} min left" else "Recently opened"
    ).joinToString(" · ")
    Surface(Modifier.fillMaxWidth().combinedClickable(onClick = hapticClick(details), onLongClick = actions, onLongClickLabel = "Show title actions"),
        shape = RoundedCornerShape(14.dp), color = Panel,
        border = BorderStroke(.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .08f)), tonalElevation = 1.dp, shadowElevation = 1.dp) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(128.dp, 72.dp).then(source.modifier).clip(RoundedCornerShape(8.dp))
                .combinedClickable(onClick = hapticClick(resume), onLongClick = actions)
                .semantics { contentDescription = "Resume ${entry.media.title}" }) {
                RemoteImage(entry.media.image(true), null, Modifier.fillMaxSize(), fallbackUrl = entry.media.image())
                Surface(Modifier.align(Alignment.Center).size(36.dp), shape = CircleShape,
                    color = Color.Black.copy(alpha = .5f), border = BorderStroke(1.dp, Color.White.copy(alpha = .8f))) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp), tint = Color.White) }
                }
                if (entry.durationSeconds > 0) {
                    Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 6.dp)
                        .fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = .25f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(entry.progress).background(StreamRed))
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.media.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = hapticClick(actions), modifier = Modifier.size(44.dp)) { Icon(Icons.Rounded.MoreHoriz, "Actions for ${entry.media.title}", tint = Muted) }
        }
    }
}
