package com.streamify.app.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.streamify.app.data.Game
import com.streamify.app.data.League
import com.streamify.app.data.displayName
import com.streamify.app.data.sportsLeagueDisplayOrder
import com.streamify.app.data.Stream
import com.streamify.app.data.httpsUrl
import com.streamify.app.ui.hapticClick
import com.streamify.app.ui.LeagueLogo
import com.streamify.app.ui.rememberSportsCanWatch
import kotlinx.coroutines.launch

@Composable
internal fun SportsPlayerSelect(caption: String, title: String, description: String, enabled: Boolean, modifier: Modifier, findingStreams: Boolean = false, action: () -> Unit) {
    TextButton(onClick = hapticClick(action), enabled = enabled,
        modifier = modifier.heightIn(min = 44.dp).semantics {
            contentDescription = description
            if (findingStreams) stateDescription = "Finding streams"
        },
        colors = ButtonDefaults.textButtonColors(contentColor = Color.White,
            disabledContentColor = Color.White.copy(alpha = .4f)),
        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(caption, fontSize = 11.sp, color = Color.White.copy(alpha = .6f))
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(6.dp))
        if (findingStreams) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White.copy(alpha = .55f), strokeWidth = 1.5.dp, trackColor = Color.Transparent)
        else Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(16.dp))
    }
}

@Composable
internal fun SportsPlayerUtility(title: String, icon: ImageVector, modifier: Modifier, action: () -> Unit) {
    val activate = hapticClick(action)
    FilledTonalButton(onClick = activate, modifier = modifier.heightIn(min = 44.dp).clearAndSetSemantics {
        role = Role.Button
        text = AnnotatedString(title)
        contentDescription = when (title) { "Reload" -> "Reload player"; "Browser" -> "Open in browser";
            "Direct mode", "Embed mode" -> "Playback mode"; else -> title }
        // Keep TalkBack's focused control stable when its visible action label
        // changes. Announce the actual active renderer as the control's state.
        if (title == "Direct mode") stateDescription = "Embedded rendering"
        if (title == "Embed mode") stateDescription = "Direct rendering"
        onClick(label = title) { activate(); true }
    },
        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color.White.copy(alpha = .1f), contentColor = Color.White),
        border = BorderStroke(1.dp, Color.White.copy(alpha = .12f))) {
        Icon(icon, null, Modifier.size(16.dp)); Spacer(Modifier.width(5.dp))
        Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun SportsPlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Color.White, onPrimary = Color.Black,
        secondary = Color.White, background = Color.Black, surface = Color.Black,
        surfaceVariant = Color(0xFF191A20), surfaceContainer = Color(0xFF222228),
        surfaceContainerHigh = Color(0xFF28282E), onBackground = Color.White, onSurface = Color.White,
        onSurfaceVariant = Color.White.copy(alpha = .6f)), content = content)
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun SportsGameSelect(session: SportsPlayerSession, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = session.selection?.game ?: session.initialGame
    val grouped = remember(session.liveGames) { session.liveGames.groupBy { it.league } }
    Box(modifier) {
        val findingStreams = session.switchingKey != null
        SportsPlayerSelect(if (findingStreams) "Finding streams…" else "Game",
            "${current.league.displayName} · ${current.away.abbreviation} vs ${current.home.abbreviation}",
            "Choose live game", !findingStreams, Modifier.fillMaxWidth(), findingStreams = findingStreams) { expanded = true }
    }
    if (expanded) ModalBottomSheet(onDismissRequest = { expanded = false }, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Live and recent games", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = hapticClick { expanded = false }) { Icon(Icons.Rounded.Close, "Close live games") }
        }
        // DropdownMenu eagerly composes every child. A bounded lazy viewport
        // creates only the visible choices, even on a large NCAA game day.
        LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp)
            .semantics { contentDescription = "Live game list" }, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (session.liveGames.none { it.key == current.key }) item(key = "watching", contentType = "watching") {
                Text("Watching · ${current.away.name} vs ${current.home.name}", Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = Color.White.copy(alpha = .6f))
            }
            sportsLeagueDisplayOrder.forEach { league ->
                val games = grouped[league].orEmpty()
                if (games.isNotEmpty()) {
                    item(key = "league-${league.name}", contentType = "league-heading") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            LeagueLogo(league, Modifier.size(24.dp))
                            Text(league.displayName, color = Color.White.copy(alpha = .6f), fontSize = 12.sp)
                        }
                    }
                    items(games, key = { it.key }, contentType = { "live-game" }) { game ->
                        if (game.state == "post" && !rememberSportsCanWatch(game)) return@items
                        DropdownMenuItem(text = { Text("${game.away.name} vs ${game.home.name}${if (game.state == "post") " · Final" else ""}", fontSize = 14.sp) },
                            trailingIcon = { if (game.key == current.key) Icon(Icons.Rounded.Check, "Selected game", Modifier.size(18.dp)) },
                            modifier = Modifier.semantics { contentDescription = "Watch ${game.league.name}: ${game.away.name} vs ${game.home.name}" },
                            onClick = hapticClick { expanded = false; scope.launch { session.chooseGame(game) } })
                    }
                }
            }
            if (session.liveGames.isEmpty()) item(key = "empty", contentType = "status") {
                DropdownMenuItem(text = { Text(if (session.refreshing) "Finding games…" else "No available games right now") }, enabled = false, onClick = {})
            }
            session.gamesError?.let { message -> item(key = "error", contentType = "status") {
                DropdownMenuItem(text = { Text(message, fontSize = 12.sp) }, enabled = false, onClick = {})
            } }
            item(key = "refresh", contentType = "action") {
                DropdownMenuItem(text = { Text(if (session.refreshing) "Refreshing…" else "Refresh live games") }, enabled = !session.refreshing,
                    onClick = hapticClick { scope.launch { session.refresh() } })
            }
        }
    }
}

@Composable
internal fun SportsSourceSelect(sources: List<Stream>, url: String, enabled: Boolean,
    modifier: Modifier, choose: (Stream) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val choices = sources.ifEmpty { if (httpsUrl(url)) listOf(Stream("Current source", url)) else emptyList() }
    Box(modifier) {
        SportsPlayerSelect("Stream", choices.firstOrNull { it.url == url }?.label ?: "Current source",
            "Choose source", enabled, Modifier.fillMaxWidth()) { expanded = true }
        DropdownMenu(expanded, { expanded = false }, Modifier.widthIn(min = 240.dp, max = 360.dp).heightIn(max = 420.dp)) {
            choices.forEach { source ->
                DropdownMenuItem(text = { Text(source.label, fontSize = 14.sp) },
                    trailingIcon = { if (source.url == url) Icon(Icons.Rounded.Check, "Selected stream", Modifier.size(18.dp)) },
                    onClick = hapticClick { expanded = false; choose(source) })
            }
        }
    }
}
