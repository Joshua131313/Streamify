package com.streamify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.streamify.app.*
import com.streamify.app.R
import com.streamify.app.data.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

fun League.accent() = when(this) { League.NFL -> Color(0xFFB6A5ED); League.CFL -> Color(0xFFE15D68); League.NBA -> Color(0xFFF5A45D); League.WNBA -> Color(0xFFFB8673); League.NHL -> Color(0xFF7BC7F2); League.MLB -> Color(0xFF70C9A6); League.NCAAF -> Color(0xFF79A8D5); League.NCAAM -> Color(0xFFE8A44D); League.NCAAW -> Color(0xFFD881AE); League.TENNIS -> Color(0xFFB9D977) }
fun League.description() = when(this) { League.NFL -> "American football"; League.CFL -> "Canadian Football League"; League.NCAAF -> "College football"; League.NCAAM -> "NCAA men's college basketball"; League.NCAAW -> "NCAA women's college basketball"; League.NBA, League.WNBA -> "Basketball"; League.NHL -> "Hockey"; League.MLB -> "Baseball"; League.TENNIS -> "ATP, WTA and Challenger tennis" }

@Composable
fun LeagueLogo(league: League, modifier: Modifier = Modifier) {
    if (league == League.TENNIS) {
        Canvas(modifier.semantics { contentDescription = "Tennis" }) {
            val radius = size.minDimension * .38f
            val diameter = radius * 2
            val left = center.x - radius; val top = center.y - radius
            drawCircle(league.accent(), radius, center)
            val ball = Path().apply { addOval(androidx.compose.ui.geometry.Rect(left, top, left + diameter, top + diameter)) }
            val seams = Path().apply {
                moveTo(left, top + diameter * .62f)
                cubicTo(left + diameter * .43f, top + diameter * .75f, left + diameter * .56f, top + diameter * .27f, left + diameter * .44f, top)
                moveTo(left + diameter, top + diameter * .38f)
                cubicTo(left + diameter * .57f, top + diameter * .25f, left + diameter * .44f, top + diameter * .73f, left + diameter * .56f, top + diameter)
            }
            clipPath(ball) { drawPath(seams, Color(0xFF253117), style = Stroke(diameter * .065f)) }
        }
        return
    }
    Image(painterResource(when(league) { League.NFL -> R.drawable.league_nfl; League.CFL -> R.drawable.league_cfl; League.NBA -> R.drawable.league_nba; League.WNBA -> R.drawable.league_wnba; League.NHL -> R.drawable.league_nhl; League.MLB -> R.drawable.league_mlb; League.NCAAF -> R.drawable.league_ncaaf; League.NCAAM -> R.drawable.league_ncaam; League.NCAAW -> R.drawable.league_ncaaw; League.TENNIS -> error("Tennis uses a vector icon") }), league.displayName, modifier, contentScale = ContentScale.Fit)
}

@Composable
fun SportsScreen(vm: StreamifyViewModel) {
    val owner = LocalLifecycleOwner.current
    var view by rememberSaveable { mutableStateOf("Games") }
    var status by rememberSaveable { mutableStateOf(sportsStatusForSelectedDay(vm.day)) }
    var search by rememberSaveable { mutableStateOf(false) }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var layout by rememberSaveable { mutableStateOf("List") }
    var datePicker by rememberSaveable { mutableStateOf(false) }
    var tennisTour by rememberSaveable { mutableStateOf<TennisTour?>(null) }
    var showTennisDoubles by rememberSaveable { mutableStateOf(false) }
    var statusNow by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { statusNow = Instant.now(); delay(30_000) }
        }
    }
    LaunchedEffect(vm.day) {
        if (vm.league != League.TENNIS && (vm.day.isBefore(LocalDate.now()) || (vm.day.isAfter(LocalDate.now()) && status == "Live")))
            status = sportsStatusForSelectedDay(vm.day)
    }
    SideEffect { vm.setSportsLiveDay(status == "Live") }
    // League/date actions already load the selected schedule. Restarting this
    // lifecycle collector cancels that new request from the old collector's finally.
    LaunchedEffect(owner, vm) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                vm.loadSports()
                while (true) { delay(nextSportsRefreshDelay(Instant.now(), ZoneId.systemDefault())); vm.loadSports(refresh = true) }
            } finally { vm.stopSportsRefresh() }
        }
    }
    val state = vm.sports
    val scopedGames = state.data?.games.orEmpty().filter { game ->
        game.league in vm.selectedLeagues &&
            (!onlyFavorites || vm.isFollowing(game.league, game.home) || vm.isFollowing(game.league, game.away)) &&
            (vm.league != League.TENNIS || tennisTour == null || game.tennis?.tour == tennisTour) &&
            (showTennisDoubles || game.tennis?.isDoubles != true)
    }
    fun matchesStatus(game: Game, option: String) = when (option) {
        "Live" -> game.live || game.postgameWatchUntil(statusNow) != null
        "Final" -> game.isFinalOnOrBefore(LocalDate.now())
        "Pregame" -> game.scheduledPhase(statusNow) == SportsScheduledPhase.Pregame
        "Upcoming" -> game.scheduledPhase(statusNow) == SportsScheduledPhase.Upcoming
        else -> true
    }
    val games = scopedGames.filter { matchesStatus(it, status) }
    val statusCounts = listOf("Live", "Pregame", "Upcoming", "Final").associateWith { option -> scopedGames.count { matchesStatus(it, option) } }
    val scroll = rememberLazyListState()
    RootTabScrollToTop(vm) { scroll.animateScrollToItem(0) }
    val scope = rememberCoroutineScope()
    fun returnToGames() { view = "Games"; scope.launch { scroll.scrollToItem(0) } }
    fun choose(league: League?) {
        if (league == League.TENNIS) { status = sportsStatusForSelectedDay(vm.day); tennisTour = null }
        else if (vm.league == League.TENNIS) status = sportsStatusForSelectedDay(vm.day)
        onlyFavorites = false; vm.chooseLeague(league); search = false; returnToGames()
    }
    LaunchedEffect(vm.sportsSearchRequested) {
        if (vm.sportsSearchRequested) { search = true; vm.sportsSearchRequested = false }
    }
    BackHandler(view != "Games") { returnToGames() }
    if (search) SportsSearchDialog(vm, { search = false }, ::choose)
    if (datePicker) SportsDateSheet(vm.day, vm.selectedLeagues, status == "Final", { datePicker = false }, { day ->
        status = sportsStatusForSelectedDay(day)
        vm.chooseDay(day); returnToGames()
    }, changeLeagues = { onlyFavorites = false; vm.chooseLeagues(it) })
    Column(if (search) Modifier.clearAndSetSemantics { } else Modifier) {
        SportsCompactToolbar(vm.selectedLeagues, vm.day, status, onlyFavorites, state.loading, vm.multiWatch.size, layout,
            chooseScope = { league, followed -> choose(league); onlyFavorites = followed },
            chooseStatus = { value ->
                vm.setSportsLiveDay(value == "Live")
                if (value == "Live" && vm.day != LocalDate.now()) vm.chooseDay(LocalDate.now())
                status = value
                returnToGames()
            },
            chooseDate = { datePicker = true }, chooseLayout = { layout = it },
            overview = { view = "Home"; scope.launch { scroll.scrollToItem(0) } },
            channels = { view = "Channels"; scope.launch { scroll.scrollToItem(0) } },
            multiWatch = { vm.navigate(Destination.MultiWatch) }, refresh = { vm.loadSports(true) },
            showTennisDoubles = showTennisDoubles, chooseTennisDoubles = { showTennisDoubles = it }, statusCounts = statusCounts)
        if (vm.league == League.TENNIS && view == "Games") TennisTourPicker(tennisTour) { tennisTour = it; returnToGames() }
        SportsDaySwipeRegion(vm.day, view == "Games" && layout == "List", changeDay = { day ->
            status = sportsStatusForSelectedDay(day)
            vm.chooseDay(day); returnToGames()
        }) { swipeModifier ->
        LazyColumn(state = scroll, modifier = swipeModifier.weight(1f), contentPadding = PaddingValues(top = 8.dp, bottom = rootContentBottomPadding()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (view != "Games") item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = hapticClick { returnToGames() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to games") }
                    Text(if (view == "Home") "League overview" else "Sports channels", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
            }
            when (view) {
                "Channels" -> item { SportsChannels() }
                "Home" -> {
                    val homeLeagues = sportsHomeLeagueOrder(games.map { it.league }.toSet()).filter { it in vm.selectedLeagues }
                    for (league in homeLeagues) {
                        item(key = "home-heading-${league.name}", contentType = "league-heading") { Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            LeagueLogo(league, Modifier.size(24.dp)); Text(league.displayName, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            SecondaryButton(onClick = { choose(league) }, shape = RoundedCornerShape(12.dp)) { Text("View all", style = MaterialTheme.typography.labelMedium) }
                        } }
                        val leagueGames = games.filter { it.league == league }.take(3)
                        items(leagueGames, key = { "home-${it.key}" }, contentType = { if (it.tennis != null) "tennis-game" else "team-game" }) { GameCard(it, vm) { vm.selectedGame = it } }
                        if (leagueGames.isEmpty()) item { Text(if (state.loading) "Updating games…" else if (state.error != null || state.data?.partial == true) "Schedule temporarily unavailable." else "No games scheduled today.", Modifier.padding(horizontal = 20.dp), color = Muted) }
                    }
                }
                else -> {
                    item { SportsScheduleHeading(if (onlyFavorites) "Followed teams" else vm.league?.let { if (it == League.NCAAF) "College football" else it.displayName } ?: "All leagues", games.size, status) }
                    if (state.loading) {
                        item { SportsLoading() }
                        if (state.data == null) items(2) { GamePlaceholder() }
                    }
                    state.error?.let { item { ErrorBanner(it) { vm.loadSports(true) } } }
                    if (state.data?.partial == true) item { ErrorBanner("Some leagues or dates could not be loaded.") { vm.loadSports(true) } }
                    if (!state.loading && state.error == null && games.isEmpty()) item { Message(if (onlyFavorites) "No followed teams playing" else if (status == "Live") "No live games right now" else "No games here", if (onlyFavorites) "Follow a team from its card or team page to find its games here." else "Choose another league, date, or game status.") }
                    if (vm.league == League.TENNIS) tennisTournamentGroups(games, vm, tennisTour)
                    else {
                        val otherGames = games.filter { it.league != League.TENNIS }
                        if (layout == "Slider") item(key = "game-slider", contentType = "game-slider") { LazyRow(Modifier.excludeSportsDaySwipe()) { items(otherGames, key = { it.key }, contentType = { "team-game" }) { Box(Modifier.width(340.dp)) { GameCard(it, vm) { vm.selectedGame = it } } } } }
                        else items(otherGames, key = { it.key }, contentType = { "team-game" }) { GameCard(it, vm) { vm.selectedGame = it } }
                        tennisTournamentGroups(games.filter { it.league == League.TENNIS }, vm)
                    }
                }
            }
        }
        }
    }
}

@Composable
fun TeamRow(team: Team, score: Boolean, winner: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RemoteImage(team.logo, null, Modifier.size(38.dp).padding(2.dp), ContentScale.Fit)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { Text(team.rankedName(), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold); if (team.record.isNotBlank()) Text(team.record, style = MaterialTheme.typography.labelSmall, color = Muted) }
        if (score) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(team.score.ifBlank { "—" }, style = MaterialTheme.typography.headlineSmall, fontWeight = if (winner) FontWeight.Bold else FontWeight.Medium)
            if (winner) Icon(Icons.Rounded.ChevronLeft, "${team.name} won", Modifier.size(10.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = .8f))
        }
        trailing?.invoke()
    }
}

@Composable
fun TeamButton(team: Team, league: League, vm: StreamifyViewModel, beforeNavigate: () -> Unit = {}) {
    Card(onClick = hapticClick { beforeNavigate(); vm.navigate(Destination.TeamDetail(league, team)) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Panel, contentColor = MaterialTheme.colorScheme.onSurface)) {
        Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { TeamRow(team, false) }; Icon(Icons.Rounded.ChevronRight, "Team schedule and roster", Modifier.size(20.dp), tint = Muted) }
    }
}

fun gameTime(game: Game): String = if (game.tennis?.timeKnown == false) "Time TBA" else parseTimestamp(game.date)?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofPattern("h:mm a")) ?: game.status
