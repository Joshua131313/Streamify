package com.streamify.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.streamify.app.PlayerActivity
import com.streamify.app.LoadState
import com.streamify.app.Destination
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import com.streamify.app.player.rememberSportsWatchSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

@Composable
internal fun TennisTourPicker(selected: TennisTour?, select: (TennisTour?) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier.padding(vertical = 6.dp).excludeSportsDaySwipe()) {
        item { FilterPill("All tours", selected == null, { select(null) }) }
        items(listOf(TennisTour.ATP, TennisTour.WTA, TennisTour.CHALLENGER)) { tour ->
            FilterPill(tour.title, selected == tour, { select(tour) })
        }
    }
}

internal fun LazyListScope.tennisTournamentGroups(games: List<Game>, vm: StreamifyViewModel, selectedTour: TennisTour? = null) {
    val groups = groupTennisGames(games).filter { selectedTour == null || it.tour == selectedTour }
    groups.forEach { group ->
        item(key = "tennis-tournament-${group.tour}-${group.id}", contentType = "tennis-tournament-heading") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .07f)) {
                    Text(group.tour.title, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(group.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    group.games.firstOrNull()?.tennis?.discipline?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 11.sp, color = Muted) }
                }
                Text("${group.games.size}", fontSize = 11.sp, color = Muted)
            }
        }
        items(group.games, key = { "tennis-${it.key}" }, contentType = { "tennis-game" }) { game -> TennisGameCard(game, vm, select = { vm.selectedGame = game }) }
    }
}

@Composable
internal fun TennisGameCard(game: Game, vm: StreamifyViewModel?, onWatch: (() -> Unit)? = null, showWatch: Boolean = true, select: () -> Unit) {
    val context = LocalContext.current
    val watch = rememberSportsWatchSource(game.key)
    val canWatch = showWatch && rememberSportsCanWatch(game)
    SportsSpotlightCard(game, Modifier.fillMaxWidth().padding(horizontal = 12.dp).then(watch.modifier), select) {
        Column {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    LeagueLogo(League.TENNIS, Modifier.size(20.dp))
                    Text("Tennis", Modifier.weight(1f), fontSize = 11.sp, color = Muted, fontWeight = FontWeight.SemiBold)
                    Text(if (game.state == "pre") gameTime(game) else game.status, fontSize = 11.sp,
                        color = if (game.live) MaterialTheme.colorScheme.onSurface else Muted, fontWeight = FontWeight.Medium)
                }
                Text(listOfNotNull(game.tennis?.tournamentName?.takeIf { it.isNotBlank() }, game.tennis?.round?.takeIf { it.isNotBlank() }).joinToString(" · "),
                    fontSize = 11.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { TennisScoreboard(game, vm, select) }
            }
            if (game.state != "post" || canWatch) {
                Column(Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = .012f))) {
                    HorizontalDivider(thickness = .5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .07f))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 44.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        if (game.state != "post") TrackGameButton(game)
                        if (canWatch) Surface(onClick = hapticClick { watch.open { onWatch?.invoke() ?: context.startActivity(PlayerActivity.gameIntent(context, game)) } },
                            shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.onSurface, contentColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.height(36.dp).excludeSportsDaySwipe().semantics { contentDescription = "Watch ${game.away.name} vs ${game.home.name}" }) {
                            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text("Watch", fontSize = 12.sp, fontWeight = FontWeight.SemiBold); Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TennisScoreboard(game: Game, vm: StreamifyViewModel?, select: () -> Unit = {}) {
    val info = game.tennis ?: return
    val portraits by produceState<Map<String, String>>(emptyMap(), game.key) {
        if (vm != null) value = TennisPortraits.photos(game)
    }
    val setCount = maxOf(info.homeSets.size, info.awaySets.size).coerceAtMost(5)
    val pointsWidth = 30.dp
    if (game.live) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Text("Pts", Modifier.width(pointsWidth), fontSize = 10.sp, color = Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.width(18.dp))
    }
    listOf(game.away, game.home).forEach { player ->
        var actions by remember(game.key, player.id) { mutableStateOf(false) }
        val following = vm?.isFollowing(League.TENNIS, player) == true
        val winner = info.winnerId == player.id && game.state == "post"
        val loser = info.winnerId != null && !winner && game.state == "post"
        val sets = if (player.id == game.home.id) info.homeSets else info.awaySets
        val point = if (player.id == game.home.id) info.homePoints else info.awayPoints
        Box(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(9.dp))
                .background(if (actions) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                .combinedClickable(onClick = hapticClick(select), onLongClick = if (vm != null) { { actions = true } } else null)
                .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy((-4).dp)) {
                    player.tennisPortraitSubjects.take(2).forEachIndexed { index, person ->
                        Box(Modifier.zIndex((2 - index).toFloat())) {
                            TennisPlayerAvatar(person, person.portrait?.takeIf { it.isNotBlank() } ?: portraits[person.id], select)
                        }
                    }
                }
                val seed = player.record.removePrefix("Seed ").toIntOrNull()
                Text(player.name + (seed?.let { " ($it)" } ?: ""), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
                    color = if (loser) Muted else MaterialTheme.colorScheme.onSurface, fontWeight = if (loser) FontWeight.Normal else FontWeight.SemiBold)
                if (!actions) {
                    if (game.live && info.serverId == player.id) Icon(Icons.Rounded.SportsTennis,
                        "${player.name} serving", Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurface)
                    repeat(setCount) { index -> Box(Modifier.width(23.dp), contentAlignment = Alignment.Center) {
                        Text(sets.getOrNull(index) ?: "—", fontSize = 14.sp, color = if (loser) Muted else MaterialTheme.colorScheme.onSurface)
                    } }
                    if (sets.isEmpty() && setCount == 0 && game.state != "pre") Text("—", Modifier.width(23.dp), color = Muted, textAlign = TextAlign.Center)
                    if (game.live) Box(Modifier.size(width = pointsWidth, height = 28.dp).clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .08f)), contentAlignment = Alignment.Center) {
                        Text(point.ifBlank { "—" }, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            color = if (point.isBlank()) Muted else MaterialTheme.colorScheme.onSurface)
                    }
                    Box(Modifier.width(9.dp)) { if (winner) Icon(Icons.Rounded.ChevronLeft, "${player.name} won", Modifier.size(9.dp)) }
                }
            }
            DropdownMenu(expanded = actions, onDismissRequest = { actions = false }) {
                DropdownMenuItem(text = { Text("${if (following) "Unfollow" else "Follow"} ${player.name}") },
                    leadingIcon = { Icon(if (following) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, tint = if (following) Color(0xFFF2C94C) else MaterialTheme.colorScheme.onSurface) },
                    onClick = hapticClick { actions = false; vm?.toggleTeam(League.TENNIS, player) })
            }
        }
    }
}

/** One portrait with a country badge; missing or failed portraits use the country flag. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TennisPlayerAvatar(player: TennisPlayerIdentity, photo: String?, select: () -> Unit) {
    val context = LocalContext.current
    var portraitLoaded by remember(photo) { mutableStateOf(false) }
    var credits by remember(photo) { mutableStateOf(false) }
    Box(Modifier.size(40.dp)) {
        if (!portraitLoaded) RemoteImage(player.flag, "${player.name} avatar",
            Modifier.size(36.dp).clip(CircleShape), ContentScale.Crop, Icons.Rounded.Person,
            transparentBackground = true)
        if (photo != null) RemoteImage(photo, if (portraitLoaded) "${player.name} avatar" else null,
            Modifier.size(36.dp).clip(CircleShape).alpha(if (portraitLoaded) 1f else 0f)
                .then(if (portraitLoaded) Modifier.combinedClickable(onClick = hapticClick(select), onLongClick = { credits = true }) else Modifier),
            ContentScale.Crop, Icons.Rounded.Person, transparentBackground = true,
            onImageLoaded = { portraitLoaded = it })
        if (portraitLoaded && player.flag.isNotBlank()) Box(Modifier.align(Alignment.BottomEnd)
            .size(18.dp).clip(CircleShape).background(Panel).padding(1.5.dp)) {
            RemoteImage(player.flag, null, Modifier.fillMaxSize().clip(CircleShape), ContentScale.Crop,
                Icons.Rounded.Person, transparentBackground = true)
        }
        DropdownMenu(credits, { credits = false }) {
            DropdownMenuItem(text = { Text("Photo credits") }, onClick = {
                credits = false
                val pieces = photo?.let { Uri.parse(it).pathSegments }.orEmpty()
                val index = pieces.indexOf("thumb")
                if (index >= 0 && pieces.size > index + 3) context.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://commons.wikimedia.org/wiki/").buildUpon().appendPath("File:${pieces[index + 3]}").build()))
            })
        }
    }
}

@Composable
internal fun TennisMatchScreen(game: Game, vm: StreamifyViewModel, back: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var current by remember(game.key) { mutableStateOf(game) }
    var issue by remember(game.key) { mutableStateOf<String?>(null) }
    var retry by remember(game.key) { mutableIntStateOf(0) }
    var historyTick by remember(game.key) { mutableIntStateOf(0) }
    var showChat by remember(game.key) { mutableStateOf(false) }
    val chatRoom = runCatching { chatRoomId(current) }.getOrNull()
    val history by produceState(LoadState<List<TennisHistorySet>>(loading = true), current.key, current.state, current.tennis?.historyURL, retry, historyTick) {
        if (current.state == "pre") { value = LoadState(emptyList()); return@produceState }
        try { value = LoadState(loadTennisHistory(current)) }
        catch (error: Exception) { coroutineContext.ensureActive(); value = LoadState(error = "Point history is temporarily unavailable.") }
    }
    val canWatch = rememberSportsCanWatch(current)
    val sources by produceState(LoadState<List<Stream>>(loading = canWatch), game.key, current.state, canWatch, retry) {
        if (!canWatch) {
            value = LoadState(emptyList())
            return@produceState
        }
        value = LoadState(loading = true)
        try { value = LoadState(vm.repository.streams(current)) } catch (error: Exception) { coroutineContext.ensureActive(); value = LoadState(error = error.localizedMessage) }
    }
    LaunchedEffect(owner, game.key, retry) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try { current = TennisSchedules.refresh(game); issue = null; historyTick++ } catch (error: Exception) { coroutineContext.ensureActive(); issue = "Match updates are temporarily unavailable." }
                delay(30_000)
            }
        }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 30.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SecondaryButton(onClick = back, shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)) { Text("Close") }
            Text("Match center", Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (chatRoom != null) IconButton(onClick = hapticClick { showChat = true }) { Icon(Icons.Rounded.ChatBubbleOutline, "Match chat") }
            if (httpsUrl(current.link)) TextButton(onClick = hapticClick { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current.link))) }) { Text("Match info ↗") }
        } }
        item { Column(Modifier.padding(horizontal = 17.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(current.tennis?.tour?.title.orEmpty(), color = Muted, fontSize = 12.sp)
            Text(current.tennis?.tournamentName.orEmpty(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        } }
        item { TennisGameCard(current, vm, showWatch = !sources.data.isNullOrEmpty(), select = {}) }
        item { Text(listOf(current.localDate?.toString().orEmpty(), current.venue).filter { it.isNotBlank() }.joinToString(" · "),
            Modifier.padding(horizontal = 17.dp), color = Muted, fontSize = 12.sp) }
        issue?.let { message -> item { ErrorBanner(message) { retry++ } } }
        if (current.state != "pre") item { TennisHistoryView(current, history.data.orEmpty(), history.loading) { retry++ } }
        if (canWatch) {
            item { Text("Watch sources", Modifier.padding(horizontal = 17.dp), style = MaterialTheme.typography.titleMedium) }
            if (sources.loading) item { SportsLoading("Finding available streams") }
            sources.error?.let { message -> item { ErrorBanner(message) { retry++ } } }
            if (sources.data?.isEmpty() == true) item { Text("No published stream is available for this match.", Modifier.padding(horizontal = 17.dp), color = Muted) }
            items(sources.data.orEmpty(), key = { it.url }) { source ->
                Surface(onClick = hapticClick { context.startActivity(PlayerActivity.gameIntent(context, current, source)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = RoundedCornerShape(12.dp), color = Panel) {
                    Row(Modifier.heightIn(min = 54.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(source.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Icon(Icons.Rounded.PlayArrow, "Watch ${source.label}", Modifier.size(20.dp))
                    }
                }
            }
        }
    }
    if (showChat && chatRoom != null) LiveChatDialog(title = "Match chat", onDismiss = { showChat = false }) {
        LiveChatRoom(chatRoom, vm.accounts, modifier = Modifier.weight(1f), expanded = true, focusComposer = true,
            displayTitle = "${current.away.abbreviation} vs ${current.home.abbreviation}") { vm.navigate(Destination.Account) }
    }
}
