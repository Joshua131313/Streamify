package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.app.data.RosterPlayer

@Composable
internal fun SportsRosterTable(players: List<RosterPlayer>, modifier: Modifier = Modifier) {
    val foreground = MaterialTheme.colorScheme.onSurface
    Surface(modifier.fillMaxWidth().testTag("sports-team-roster"), color = Panel,
        shape = RoundedCornerShape(16.dp), border = BorderStroke(.5.dp, foreground.copy(alpha = .12f))) {
        Column {
            Row(Modifier.fillMaxWidth().background(foreground.copy(alpha = .045f)).heightIn(min = 38.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("PLAYER", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = Muted)
                Text("POS", Modifier.width(42.dp), style = MaterialTheme.typography.labelSmall, color = Muted)
                Text("#", Modifier.width(34.dp), style = MaterialTheme.typography.labelSmall, color = Muted)
            }
            players.forEachIndexed { index, player ->
                if (index > 0) HorizontalDivider(thickness = .5.dp, color = foreground.copy(alpha = .08f))
                Row(Modifier.fillMaxWidth().background(if (index % 2 == 1) foreground.copy(alpha = .025f) else Color.Transparent)
                    .heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("sports-roster-player-${player.id.ifBlank { index.toString() }}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                        Surface(shape = CircleShape, color = foreground.copy(alpha = .05f)) {
                            RemoteImage(player.photo, null, Modifier.size(36.dp), ContentScale.Crop, Icons.Rounded.Person)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(player.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (player.height.isNotBlank()) Text(player.height, color = Muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Text(player.position.ifBlank { "—" }, Modifier.width(42.dp), color = Muted,
                        style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    Text(player.number.ifBlank { "—" }, Modifier.width(34.dp), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}
