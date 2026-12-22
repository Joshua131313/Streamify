package com.streamify.app.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import com.streamify.app.data.Game

@Composable
fun ConnectionLoading(title: String, game: Game? = null, subtitle: String? = null, onVideo: Boolean = false, findingStreams: Boolean = false) {
    val ink = if (onVideo) Color.White else MaterialTheme.colorScheme.onSurface
    Column(Modifier.padding(24.dp).semantics(mergeDescendants = true) { contentDescription = title },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        game?.let {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                RemoteImage(it.away.logo, null, Modifier.size(36.dp), ContentScale.Fit)
                Text("vs", color = ink.copy(alpha = .45f), style = MaterialTheme.typography.bodySmall)
                RemoteImage(it.home.logo, null, Modifier.size(36.dp), ContentScale.Fit)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = ink, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
            subtitle?.takeIf { it.isNotBlank() }?.let { Text(it, color = ink.copy(alpha = .55f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 2) }
        }
        if (findingStreams) {
            CircularProgressIndicator(Modifier.size(16.dp), color = ink.copy(alpha = .55f), strokeWidth = 1.5.dp, trackColor = Color.Transparent)
        } else {
            val transition = rememberInfiniteTransition(label = "Connection status")
            Row(Modifier.height(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(3) { index ->
                    val opacity by transition.animateFloat(initialValue = .25f, targetValue = .9f,
                        animationSpec = infiniteRepeatable(tween(650, delayMillis = index * 130), RepeatMode.Reverse), label = "Connection dot $index")
                    Box(Modifier.size(5.dp).background(ink.copy(alpha = opacity), CircleShape))
                }
            }
        }
    }
}
