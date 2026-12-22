package com.streamify.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.streamify.app.data.*

@Composable
internal fun TennisHistoryView(game: Game, sets: List<TennisHistorySet>, loading: Boolean, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("tennis-match-overview"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Match overview", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else IconButton(onClick = hapticClick(retry)) { Icon(Icons.Rounded.Refresh, "Refresh point history", Modifier.size(20.dp)) }
        }
        if (!loading && sets.isEmpty()) Text("Game and point history is not supplied for this match yet.", color = Muted, style = MaterialTheme.typography.bodySmall)
        sets.forEach { set ->
            var open by rememberSaveable(game.key, set.number) { mutableStateOf(false) }
            Surface(shape = RoundedCornerShape(14.dp), color = Panel) {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("tennis-history-set-${set.number}").clickable(onClick = hapticClick { open = !open }), verticalAlignment = Alignment.CenterVertically) {
                        Text("Set ${set.number}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Collapse set" else "Expand set")
                    }
                    if (open) set.games.forEach { item ->
                        var expanded by rememberSaveable(game.key, set.number, item.number) { mutableStateOf(false) }
                        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .07f))
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tennis-history-set-${set.number}-game-${item.number}")
                            .clickable(onClick = hapticClick { expanded = !expanded }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (item.score.contains("Current", true)) "Current game" else "Game ${item.number}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            if (item.isBreak) Text("Break", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            if (!item.score.contains("Current", true)) Text(item.score, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                        }
                        if (expanded) Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            item.server?.let { Text("$it serving", color = Muted, style = MaterialTheme.typography.labelSmall) }
                            if (item.points.isEmpty()) Text("Point detail unavailable", color = Muted, style = MaterialTheme.typography.bodySmall)
                            item.points.forEachIndexed { index, score ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Point ${index + 1}", Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodySmall)
                                    TennisLiveFeed.pointWinner(if (index == 0) "0–0" else item.points[index - 1], score)?.let { winner ->
                                        Text(if (winner == 0) game.away.abbreviation else game.home.abbreviation, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                    }
                                    Text(score, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            item.winner?.let { Text("$it won the game", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall) }
                            Text("Scores: ${game.away.abbreviation} – ${game.home.abbreviation}", color = Muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        if (sets.isNotEmpty()) Text("Point history by TennisLive. Coverage may be incomplete.", color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}
