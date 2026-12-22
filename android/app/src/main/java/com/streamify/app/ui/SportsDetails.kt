package com.streamify.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.streamify.app.*
import com.streamify.app.data.*
import com.streamify.app.player.rememberSportsWatchSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

@Composable
fun GameScreen(game: Game, vm: StreamifyViewModel, back: () -> Unit) {
    if (game.league == League.TENNIS) { TennisMatchScreen(game, vm, back); return }
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var retry by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable(game.key) { mutableStateOf("Overview") }
    var showChat by rememberSaveable(game.key) { mutableStateOf(false) }
    var center by remember(game.key) { mutableStateOf(LoadState<GameCenter>(loading = true)) }
    LaunchedEffect(owner, game.key, retry) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try { center = LoadState(SportsData.center(game)) } catch (error: Exception) { coroutineContext.ensureActive(); center = LoadState(center.data, error = error.localizedMessage) }
                delay(60_000)
            }
        }
    }
    val current = center.data?.game ?: game
    val watchSource = rememberSportsWatchSource(current.key)
    LaunchedEffect(current.state){if(current.state=="post"&&tab=="Latest play")tab="Play-by-play"}
    val canWatch = rememberSportsCanWatch(current)
    val externalBroadcast by produceState<SportsBroadcastLink?>(null, game.key, current.state, retry) {
        value = SportsData.watchSportsLink(current)
    }
    val streams by produceState(LoadState<List<Stream>>(loading = canWatch), game.key, current.state, canWatch, retry) {
        if (!canWatch) {
            value = LoadState(emptyList())
            return@produceState
        }
        value = LoadState(loading = true)
        try { value = LoadState(vm.repository.streams(current)) } catch (error: Exception) { coroutineContext.ensureActive(); value = LoadState(error = error.localizedMessage) }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SecondaryButton(onClick = back, shape = RoundedCornerShape(24.dp)) { Text("Close") }
            Text("Game center", Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val cfl = current.league == League.CFL
            val publication = if (cfl) "CFL Game Tracker" else "ESPN"
            val trackingLink = if (cfl) current.link.takeIf { it == "https://cfl.ca/games/${current.id}/" } else game.link.takeIf(::httpsUrl)
            if (trackingLink != null) Surface(onClick = hapticClick { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(trackingLink))) } },
                modifier = Modifier.semantics { contentDescription = if (cfl) "Open CFL Game Tracker" else "Open game on ESPN" },
                color = Panel, shape = RoundedCornerShape(24.dp)) {
                Row(Modifier.heightIn(min = 44.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(publication, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Icon(Icons.Rounded.NorthEast, null, Modifier.size(14.dp))
                }
            }
        } }
        item { GameCenterScoreboard(current, isFollowing = { vm.isFollowing(current.league, it) },
            openTeam = { vm.navigate(Destination.TeamDetail(current.league, it)) }, follow = { vm.toggleTeam(current.league, it) }, modifier = watchSource.modifier) }
        item { LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("Overview", "Scoring", "Team stats") + (if(current.state == "pre") emptyList() else listOf("Players")) +
                listOf(if(current.state == "post") "Play-by-play" else "Latest play","Chat")) { value -> FilterPill(value, value == tab, { if(value=="Chat")showChat=true else tab=value }) }
        } }
        run {
            if (center.loading) item { Loading() }
            center.error?.let { item { ErrorBanner("Detailed feed unavailable. The schedule score is shown above.") { retry++ } } }
            when (tab) {
                "Overview" -> {
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (current.state != "post") TrackGameButton(current)
                            if (canWatch && !streams.data.isNullOrEmpty()) {
                                Button(onClick = hapticClick { watchSource.open { context.startActivity(PlayerActivity.gameIntent(context, current)) } },
                                    modifier = Modifier.heightIn(min = 44.dp).testTag("game-center-watch"), shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface, contentColor = MaterialTheme.colorScheme.surface)) {
                                    Text("Watch", fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.width(7.dp))
                                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(16.dp))
                                }
                            } else Text(current.broadcasts.ifBlank { current.league.name }, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.labelSmall)
                            SecondaryButton(onClick = {
                                streams.data?.firstOrNull()?.let { vm.queueStream(it.copy(label = "${game.away.abbreviation} vs ${game.home.abbreviation}")) }
                                vm.navigate(Destination.MultiWatch)
                            }, enabled = canWatch && !streams.data.isNullOrEmpty() && vm.multiWatch.size < 4, modifier = Modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp),
                                contentPadding = PaddingValues(10.dp)) { Icon(Icons.Rounded.GridView, "Add to multi-watch", Modifier.size(20.dp)) }
                        }
                    }
                    if (!center.data?.scoring.isNullOrEmpty()) item { ScoringTable(current, center.data!!.scoring) }
                    if (current.broadcasts.isNotBlank()) item { Text(current.broadcasts, Modifier.padding(horizontal = 20.dp), color = Muted, style = MaterialTheme.typography.bodySmall) }
                    if (current.league.isCollegeBasketball && current.broadcastLinks.isNotEmpty()) {
                        item { SportsBroadcastOptions(current.broadcastLinks) }
                    }
                    externalBroadcast?.takeIf { current.state != "post" }?.let { source ->
                        item { SportsBroadcastOptions(listOf(source), title = "Provider website") }
                    }
                    if (canWatch) {
                        if (streams.loading) item { Loading() }
                        streams.error?.let { item { ErrorBanner(it) { retry++ } } }
                        if (streams.data?.isEmpty() == true) item { Text("Streams are not available.", Modifier.padding(horizontal = 20.dp), color = Muted, style = MaterialTheme.typography.bodySmall) }
                        if (!current.league.isCollegeBasketball && !streams.loading && streams.data.isNullOrEmpty() && current.broadcastLinks.isNotEmpty()) {
                            item { SportsBroadcastOptions(current.broadcastLinks) }
                        }
                        if (!streams.data.isNullOrEmpty()) item {
                            Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = RoundedCornerShape(14.dp), color = Panel) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                    Text("Watch sources", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
                                    streams.data.orEmpty().forEachIndexed { index, stream ->
                                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .06f))
                                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(stream.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            SecondaryButton(onClick = { watchSource.open { context.startActivity(PlayerActivity.gameIntent(context, current, stream)) } },
                                                modifier = Modifier.heightIn(min = 44.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                                                Text("Watch", style = MaterialTheme.typography.labelMedium)
                                                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                                            }
                                            IconButton(onClick = hapticClick { vm.queueStream(stream.copy(label = "${current.away.abbreviation} vs ${current.home.abbreviation} · ${stream.label}")); vm.navigate(Destination.MultiWatch) },
                                                enabled = vm.multiWatch.size < 4, modifier = Modifier.size(44.dp)) { Icon(Icons.Rounded.GridView, "Add ${stream.label} to multi-watch", Modifier.size(20.dp)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                "Scoring", "Team stats" -> {
                    val rows = if (tab == "Scoring") center.data?.scoring.orEmpty() else center.data?.stats.orEmpty()
                    if (tab == "Scoring" && rows.isNotEmpty()) item { ScoringTable(current, rows) }
                    if (tab == "Team stats" && rows.isNotEmpty()) item { SportsComparisonTable(current, rows) }
                    if (rows.isEmpty()) item { Message("Awaiting ${tab.lowercase()}", "A breakdown is not available in the current feed.") }
                }
                "Latest play" -> item { Text(center.data?.latest?.ifBlank { "No play update available yet." } ?: "No play update available yet.", Modifier.padding(20.dp), color = Muted) }
                "Play-by-play" -> item { GamePlayByPlay(current,center.data?.playByPlay.orEmpty()) }
                "Players" -> item { GamePlayers(current,center.data?.playerStats.orEmpty()) }
            }
        }
    }
    if (showChat) LiveChatDialog(title = "Game chat", onDismiss = { showChat = false }) {
        LiveChatRoom(chatRoomId(current), vm.accounts, modifier = Modifier.weight(1f), expanded = true, focusComposer = true,
            displayTitle = "${current.away.abbreviation} vs ${current.home.abbreviation}") { vm.navigate(Destination.Account) }
    }
}

@Composable
internal fun SportsBroadcastOptions(links: List<SportsBroadcastLink>, title: String = "Official broadcasts") {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        links.forEach { link ->
            SecondaryButton(onClick = { runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
            } }, modifier = Modifier.fillMaxWidth()) {
                Text(link.label, Modifier.weight(1f))
                Icon(Icons.Rounded.NorthEast, "Open broadcaster", Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun GameCenterScoreboard(game: Game, isFollowing: (Team) -> Boolean = { false }, openTeam: (Team) -> Unit = {}, follow: (Team) -> Unit = {}, modifier: Modifier = Modifier) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).then(modifier).testTag("game-center-scoreboard"), shape = RoundedCornerShape(14.dp), color = Panel) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(game.status, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.labelMedium)
                Text(game.league.displayName, color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            listOf(game.away, game.home).forEach { team ->
                val winner = game.finalWinner()
                val foreground = if (winner != null && winner.id != team.id) Muted else MaterialTheme.colorScheme.onSurface
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = hapticClick { openTeam(team) }),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RemoteImage(team.logo, null, Modifier.size(32.dp), ContentScale.Fit)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(team.rankedName(), color = foreground, style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (winner?.id == team.id) FontWeight.Bold else FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (team.record.isNotBlank()) Text(team.record, color = Muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (game.possessionTeam?.id == team.id) Icon(if (game.league.sport == "football") Icons.Rounded.SportsFootball else Icons.Rounded.SportsBasketball,
                        "${team.name} possession", Modifier.size(15.dp), tint = foreground)
                    Text(if (game.state == "pre") "—" else team.score.ifBlank { "—" }, Modifier.widthIn(min = 36.dp).testTag("game-center-score-${team.id}"),
                        color = foreground, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.End)
                    Box(Modifier.width(14.dp), contentAlignment = Alignment.Center) {
                        if (winner?.id == team.id) Icon(Icons.Rounded.ChevronLeft, "${team.name} won", Modifier.size(14.dp), tint = foreground)
                    }
                    IconButton(onClick = hapticClick { follow(team) }, Modifier.size(44.dp)) {
                        Icon(if (isFollowing(team)) Icons.Rounded.Star else Icons.Rounded.StarBorder, "${if (isFollowing(team)) "Unfollow" else "Follow"} ${team.name}", Modifier.size(22.dp),
                            tint = if (isFollowing(team)) Color(0xFFFFCF45) else Muted)
                    }
                }
            }
            SportsLiveSituationStrip(game)
            val metadata = listOf(game.round, "${game.localDate ?: ""} ${if (game.state == "pre") gameTime(game) else ""}".trim(), game.venue).filter { it.isNotBlank() }
            if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "), color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 2)
        }
    }
}

@Composable
internal fun SportsComparisonTable(game: Game, rows: List<StatRow>) {
    val foreground = MaterialTheme.colorScheme.onSurface
    val valueWidth = minOf(90.dp, (72 * LocalDensity.current.fontScale).dp)
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = Panel, shape = RoundedCornerShape(14.dp),
        border = BorderStroke(.5.dp, foreground.copy(alpha = .12f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Team comparison", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ComparisonTeamHeading(game.away, Modifier.width(valueWidth))
                Text("STAT", Modifier.weight(1f), textAlign = TextAlign.Center, color = Muted, style = MaterialTheme.typography.labelSmall)
                ComparisonTeamHeading(game.home, Modifier.width(valueWidth))
            }
            Column {
                rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(thickness = .5.dp, color = foreground.copy(alpha = .08f))
                    Row(Modifier.fillMaxWidth().background(if (index % 2 == 0) foreground.copy(alpha = .025f) else Color.Transparent)
                        .heightIn(min = 42.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(row.away.ifBlank { "—" }, Modifier.width(valueWidth), fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        Text(row.label, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                        Text(row.home.ifBlank { "—" }, Modifier.width(valueWidth), fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
private fun ComparisonTeamHeading(team: Team, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
        RemoteImage(team.logo, null, Modifier.size(20.dp), ContentScale.Fit)
        Text(team.abbreviation.ifBlank { team.name }, style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun TeamScreen(destination: Destination.TeamDetail, vm: StreamifyViewModel,
    loadProfile: suspend (League, Team) -> TeamProfile = SportsData::profile) {
    var tab by rememberSaveable { mutableStateOf("Schedule") }
    var retry by remember { mutableIntStateOf(0) }
    val teamLifecycle = LocalLifecycleOwner.current.lifecycle
    val state by produceState(LoadState<TeamProfile>(loading = true), destination.team.id, destination.league, retry) {
        teamLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(true) {
                try { value = LoadState(loadProfile(destination.league, destination.team)) }
                catch (error: Exception) { coroutineContext.ensureActive(); value = LoadState(value.data,error=error.localizedMessage) }
                delay(30_000)
            }
        }
    }
    val team = state.data?.team ?: destination.team
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item { ScreenHeading("${destination.league.displayName} · Team", vm::back) }
        item { PagePanel(Modifier.padding(horizontal = 20.dp)) {
            RemoteImage(team.logo, team.name, Modifier.size(84.dp), ContentScale.Fit)
            Text(team.rankedName(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(listOf(destination.league.displayName, team.record, state.data?.venue.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodyMedium)
            val followed = vm.isFollowing(destination.league, team)
            SecondaryButton(onClick = { vm.toggleTeam(destination.league, team) }, modifier = Modifier.heightIn(min = 48.dp)) { Icon(if (followed) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, Modifier.size(20.dp), tint = if (followed) Color(0xFFFFCF45) else MaterialTheme.colorScheme.onSurface); Spacer(Modifier.width(8.dp)); Text(if (followed) "Following" else "Follow team") }
        } }
        item { LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(listOf("Schedule", "Results", "Roster")) { value -> FilterPill(value, tab == value, { tab = value }) } } }
        if (state.loading) item { Loading() }
        state.error?.let { item { ErrorBanner(it) { retry++ } } }
        state.data?.let { profile ->
            if (tab == "Roster") {
                if (profile.roster.isNotEmpty()) item { SportsRosterTable(profile.roster, Modifier.padding(horizontal = 20.dp)) }
                if (profile.roster.isEmpty()) item { Message("No roster available", if (profile.rosterUnavailable) "The roster service could not be reached." else "Players have not been announced.") }
            } else {
                val games = if (tab == "Results") profile.games.filter { it.state == "post" }.reversed() else profile.games.filter { it.state == "in" || (it.state != "post" && parseTimestamp(it.date)?.isAfter(java.time.Instant.now()) == true) }
                items(games, key = { it.key }, contentType = { "team-schedule-game" }) { game -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(game.localDate?.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)) ?: "Date TBD", Modifier.padding(horizontal = 20.dp), color = Muted, style = MaterialTheme.typography.labelMedium); GameCard(game, vm) { vm.selectedGame = game } } }
                if (games.isEmpty()) item { Message("No ${tab.lowercase()} available", if (profile.scheduleUnavailable) "The schedule service could not be reached." else "Check back when games are announced.") }
            }
        }
    }
}

private data class SportsChannel(val name: String, val description: String, val access: String, val url: String)
private val channels = listOf(
    SportsChannel("Red Bull TV", "Action sports, live events & replays", "Free", "https://www.redbull.tv/en_US"),
    SportsChannel("CBS Sports HQ", "24/7 sports news, highlights & analysis", "Free", "https://www.cbssports.com/watch/live"),
    SportsChannel("CBS Sports Golazo", "Soccer matches, news & highlights", "Free", "https://www.cbssports.com/watch/cbs-sports-golazo-network"),
    SportsChannel("ESPN", "Live sports & ESPN networks", "Subscription / TV provider", "https://www.espn.com/watch/"),
    SportsChannel("FOX Sports", "Live events & sports coverage", "Subscription / TV provider", "https://www.foxsports.com/live"),
    SportsChannel("FS1", "Live games & studio shows", "Subscription / TV provider", "https://www.foxsports.com/live/fs1"),
    SportsChannel("FS2", "More live sports", "Subscription / TV provider", "https://www.foxsports.com/live/fs2"))
private data class ChannelProvider(val name: String, val base: String, val suffix: String, val initial: String)
private val channelProviders = listOf(ChannelProvider("Ripple Plays", "https://rippleplays.shop/newhub/stream-", ".php", "1"), ChannelProvider("Stream HD 24/7", "https://shd247.xyz/source", ".html", "020"), ChannelProvider("Streams Center", "https://streams.center/embed/ch", ".php", "50"), ChannelProvider("Pro Streams", "https://prostreams.shop/now/stream-", ".php", "3"))

@Composable
fun SportsChannels() {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Text("Sports channels", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Stream providers", style = MaterialTheme.typography.titleLarge)
        channelProviders.forEach { provider ->
            var number by rememberSaveable(provider.name) { mutableStateOf(provider.initial) }
            PagePanel {
                Text(provider.name, style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(number, { number = it.filter(Char::isDigit).take(5) }, label = { Text("Channel") }, shape = RoundedCornerShape(12.dp), singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = hapticClick { context.startActivity(PlayerActivity.streamIntent(context, provider.name, provider.base + number + provider.suffix)) }, modifier = Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black), enabled = number.isNotBlank()) { Text("Watch", maxLines = 1) }
                }
            }
        }
        Text("Broadcasters", style = MaterialTheme.typography.titleLarge)
        Text("Opens the broadcaster site. Availability varies by region.", color = Muted, style = MaterialTheme.typography.bodySmall)
        channels.forEach { channel -> Card(onClick = hapticClick { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(channel.url))) } }, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Panel, contentColor = MaterialTheme.colorScheme.onSurface)) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(channel.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Text(channel.description, color = Muted, style = MaterialTheme.typography.bodyMedium); Text("${channel.access} ↗", color = StreamRed, style = MaterialTheme.typography.labelMedium) }
        } }
    }
}

@Composable
internal fun ScoringTable(game: Game, periods: List<StatRow>) {
    val foreground = MaterialTheme.colorScheme.onSurface
    val scale = LocalDensity.current.fontScale
    val rowHeight = (42 * scale).dp
    val headerHeight = (28 * scale).dp
    val teamWidth = minOf(116.dp, (82 * scale).dp)
    val totalWidth = minOf(84.dp, (52 * scale).dp)
    val winner = game.finalWinner()
    val muted = Muted
    fun numberColor(team: Team) = if (winner != null && winner.id != team.id) muted else foreground
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("game-center-scoring"), shape = RoundedCornerShape(14.dp),
        color = Panel, border = BorderStroke(.5.dp, foreground.copy(alpha = .12f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Scoring", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text(if (game.league == League.MLB) "Innings" else if (game.league == League.NHL) "Periods" else if (game.league == League.NCAAM) "Halves" else "Quarters",
                    style = MaterialTheme.typography.labelSmall, color = Muted)
            }
            Row(Modifier.clip(RoundedCornerShape(8.dp))) {
                Column(Modifier.width(teamWidth)) {
                    Box(Modifier.height(headerHeight).fillMaxWidth().padding(start = 6.dp), contentAlignment = Alignment.CenterStart) {
                        Text("TEAM", color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    listOf(game.away, game.home).forEachIndexed { index, team ->
                        Row(Modifier.fillMaxWidth().height(rowHeight).background(if (index == 1) foreground.copy(alpha = .025f) else Color.Transparent)
                            .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            RemoteImage(team.logo, null, Modifier.size(20.dp), ContentScale.Fit)
                            Text(team.abbreviation.ifBlank { team.name }, style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                BoxWithConstraints(Modifier.weight(1f)) {
                    val available = maxWidth
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        periods.forEachIndexed { index, period ->
                            Column(Modifier.width(maxOf((36 * scale).dp, available / maxOf(1, periods.size)))) {
                                Box(Modifier.height(headerHeight).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Text(game.league.scoringPeriodLabel(period.period ?: index + 1), color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                                listOf(game.away to period.away, game.home to period.home).forEachIndexed { row, (team, score) ->
                                    Box(Modifier.height(rowHeight).fillMaxWidth().background(if (row == 1) foreground.copy(alpha = .025f) else Color.Transparent), contentAlignment = Alignment.Center) {
                                        Text(score.ifBlank { "—" }, color = numberColor(team), style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }
                }
                Column(Modifier.width(totalWidth).background(foreground.copy(alpha = .045f))) {
                    Box(Modifier.height(headerHeight).fillMaxWidth(), contentAlignment = Alignment.Center) { Text("TOTAL", color = Muted, style = MaterialTheme.typography.labelSmall) }
                    listOf(game.away, game.home).forEachIndexed { index, team ->
                        Box(Modifier.height(rowHeight).fillMaxWidth().background(if (index == 1) foreground.copy(alpha = .025f) else Color.Transparent), contentAlignment = Alignment.Center) {
                            Text(team.score.ifBlank { "—" }, color = numberColor(team), fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}
