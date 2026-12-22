package com.streamify.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.streamify.app.data.*
import com.streamify.app.ui.*
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var sportsAlertRoute by mutableStateOf<String?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        sportsAlertRoute=intent.getStringExtra("streamify_route")
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            splashScreen.setOnExitAnimationListener { it.remove() }
        }
        setContent { StreamifyTheme {
            LaunchReveal(animate = savedInstanceState == null) {
                StreamifyApp(openAccount = intent.getBooleanExtra("openAccount", false),alertRoute=sportsAlertRoute,consumeAlert={sportsAlertRoute=null})
            }
        } }
    }
    override fun onNewIntent(intent:android.content.Intent){super.onNewIntent(intent);setIntent(intent);sportsAlertRoute=intent.getStringExtra("streamify_route")}
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun StreamifyApp(vm: StreamifyViewModel = viewModel(), openAccount: Boolean = false,alertRoute:String?=null,consumeAlert:()->Unit={}) {
    var settings by rememberSaveable { mutableStateOf(false) }
    val pageState = rememberSaveableStateHolder()
    val mediaTransitions = remember { MediaCardTransitions() }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(vm.account.uid,vm.favorites,vm.settingsRevision){SportsLiveAlerts.sync(context.applicationContext,vm.favorites,vm.store.liveTeamAlerts)}
    LaunchedEffect(alertRoute) {
        val route=parseSportsAlertRoute(alertRoute)?:return@LaunchedEffect
        try {
            val game=SportsData.game(route.league,route.event)
            vm.tab="Sports"
            if(game.canWatch())context.startActivity(PlayerActivity.gameIntent(context,game)) else vm.selectedGame=game
        }catch(error:Exception){kotlin.coroutines.coroutineContext.ensureActive();android.widget.Toast.makeText(context,"This game could not be opened. Try Sports.",android.widget.Toast.LENGTH_SHORT).show()}
        finally{consumeAlert()}
    }
    val online by remember { NetworkStatus.get(context).online }.collectAsState()
    var wasOffline by remember { mutableStateOf(!online) }
    LaunchedEffect(online) {
        if (online && wasOffline) {
            vm.loadHome()
            if (vm.tab == "Browse") vm.loadCatalog()
            if (vm.tab == "Sports") vm.loadSports(refresh = true)
        }
        wasOffline = !online
    }
    if (!online) {
        Box(Modifier.fillMaxSize()) {
            Surface(Modifier.fillMaxSize()) { com.streamify.app.downloads.DownloadsPage() }
            ProfilePortal(vm)
        }
        return
    }
    LaunchedEffect(Unit) { if (openAccount && vm.destination != Destination.Account) vm.navigate(Destination.Account) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) vm.refreshLocal() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler(settings || vm.destination != null || vm.tab != "Home") {
        when { settings -> settings = false; vm.destination != null -> vm.back(); else -> vm.tab = "Home" }
    }
    val root = !settings && vm.destination == null
    val entries = vm.navigationEntries
    val firstMedia = entries.indexOfFirst { it.destination is Destination.MediaDetail }
    // Keep the source page and its detail descendants alive while a card is
    // presented. Their exact layout and scroll positions are the return target.
    val layers = if (firstMedia >= 0) entries.drop((firstMedia - 1).coerceAtLeast(0)) else entries.takeLast(1)
    val drawRoot = !settings && (entries.isEmpty() || firstMedia == 0 || entries.firstOrNull()?.destination is Destination.GameDetail)
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topTint = if (Canvas.luminance() < .5f) Color(0xFF302735) else Color(0xFFE7DFEC)
    val backdrop = Brush.verticalGradient(listOf(if (firstMedia >= 0) Canvas else topTint, Canvas), endY = with(LocalDensity.current) { 420.dp.toPx() })
    CompositionLocalProvider(LocalMediaCardTransitions provides mediaTransitions) {
    Box(Modifier.fillMaxSize()) {
    Scaffold(modifier = Modifier.background(backdrop).then(if (vm.profileState.requiresSelection || vm.profileTransition != null) Modifier.clearAndSetSemantics { } else Modifier), containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().alpha(if (drawRoot) 1f else 0f).then(if (root) Modifier else Modifier.clearAndSetSemantics { })) {
                    if (vm.tab !in listOf("Movies", "Shows", "Anime", "Upcoming")) AppHeader(title = when (vm.tab) { "Browse" -> "Search"; "Library" -> "My list"; else -> vm.tab },
                        search = { if (vm.tab == "Sports") vm.sportsSearchRequested = true else vm.openMediaSearch() }, library = { vm.tab = "Library" },
                        account = { vm.navigate(Destination.Account) }, settings = { settings = true }, profiles = { vm.showProfiles() })
                    if (vm.account.error != null) ErrorBanner(vm.account.error!!) { vm.accounts.retrySync() }
                    pageState.SaveableStateProvider("${vm.profileState.context}:${vm.tab}") { when (vm.tab) {
                        "Home" -> HomeScreen(vm, active = root) { settings = true }
                        "Movies" -> CategoryScreen(vm, MediaType.MOVIE)
                        "Shows" -> CategoryScreen(vm, MediaType.TV)
                        "Anime" -> CategoryScreen(vm, MediaType.ANIME)
                        "Upcoming" -> UpcomingScreen(vm)
                        "Browse" -> BrowseScreen(vm)
                        "Sports" -> SportsScreen(vm)
                        "Library" -> LibraryScreen(vm)
                    } }
                }
                if (drawRoot && !vm.catalogSearchOpen) StreamifyBottomBar(if (vm.tab in listOf("Movies", "Shows", "Anime", "Upcoming")) "Home" else vm.tab,
                    Modifier.align(Alignment.BottomCenter).then(if (root) Modifier else Modifier.clearAndSetSemantics { }),
                    profile = vm.profileState.active, profiles = vm.profileState.profiles, onProfile = vm::chooseProfile, switchProfiles = vm::showProfiles, onDoubleTap = { vm.rootScrollRequest++ }) {
                    vm.tab = it
                }
                layers.forEach { entry -> key(entry.id) {
                    val active = !settings && entry.id == entries.lastOrNull()?.id
                    val layer = Modifier.fillMaxSize().then(if (active) Modifier else Modifier.clearAndSetSemantics { })
                    when (val destination = entry.destination) {
                        is Destination.MediaDetail -> Box(layer.padding(bottom = bottomInset)) {
                            DetailScreen(destination.media, vm, active = active) { vm.back() }
                        }
                        is Destination.GameDetail -> if (active) {
                            val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                            val sheetScope = rememberCoroutineScope()
                            val close = { if (vm.navigationEntries.lastOrNull()?.id == entry.id) vm.back() }
                            ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Canvas) {
                                Box(Modifier.fillMaxWidth().fillMaxHeight(.97f)) { GameScreen(destination.game, vm) {
                                    sheetScope.launch { sheet.hide(); close() }
                                } }
                            }
                        }
                        else -> Box(layer.background(Canvas).padding(bottom = bottomInset).clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null
                        ) {}) {
                            when (destination) {
                                Destination.Account -> AccountScreen(vm)
                                Destination.Preferences -> PreferencesScreen(vm)
                                Destination.Collections -> CollectionsScreen(vm)
                                Destination.MultiWatch -> MultiWatchScreen(vm)
                                is Destination.CollectionDetail -> CollectionScreen(destination.collection, vm)
                                is Destination.PersonDetail -> PersonScreen(destination.id, vm)
                                is Destination.TeamDetail -> TeamScreen(destination, vm)
                                is Destination.GameDetail -> GameScreen(destination.game, vm) { vm.back() }
                                is Destination.MediaDetail -> Unit
                            }
                        }
                    }
                } }
                if (settings) Box(Modifier.fillMaxSize().background(Canvas).padding(bottom = bottomInset).clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null
                ) {}) { SettingsScreen(vm) { settings = false } }
            }
        }
    }
    ProfilePortal(vm)
    }
    }
}

@Composable
private fun SettingsScreen(vm: StreamifyViewModel, back: () -> Unit) {
    val credential = vm.catalogCredential
    val owner = credential.owner
    val savedKey = vm.store.catalogOverride(owner)
    var keyDraft by remember(owner) { mutableStateOf<String?>(null) }
    val key = keyDraft ?: savedKey
    var api by remember { mutableStateOf(vm.store.apiBase) }
    var selectedServer by remember(vm.store.profileContext) { mutableStateOf<String?>(null) }
    val server = selectedServer ?: vm.store.serverId
    var error by remember { mutableStateOf<String?>(null) }
    var theme by remember { mutableStateOf(vm.store.theme) }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item { ScreenHeading("Settings", back) }
        item { AppUpdatePanel() }
        item { LiveAlertsSetting(vm) }
        item { PagePanel(Modifier.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ProfileAvatarImage(vm.profileState.active.avatar, null, Modifier.size(50.dp))
                Column(Modifier.weight(1f)) {
                    Text(vm.profileState.active.name, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    Text("Preferences saved for this profile", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            SecondaryButton(onClick = { back(); vm.showProfiles() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Switch profiles") }
        } }
        item { PagePanel(Modifier.padding(horizontal = 20.dp)) {
            SectionLabel("Your account", "Keep your favorites with you on every device.")
            SecondaryButton(onClick = { back(); vm.navigate(Destination.Account) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(if (vm.account.uid == null) "Sign in with Google" else "Manage account") }
        } }
        item { PagePanel(Modifier.padding(horizontal = 20.dp)) {
            SectionLabel("Appearance")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(listOf("Dark", "Light", "System")) { value -> FilterPill(value, theme == value, { theme = value; vm.store.theme = value }) } }
        } }
        item { PagePanel(Modifier.padding(horizontal = 20.dp)) {
            SectionLabel("Catalog & connections")
            OutlinedTextField(key, { keyDraft = it }, label = { Text("TMDB API key or access token") },
                supportingText = { Text(if (owner == null) "Saved on this device. Sign in to sync your catalog key." else "Synced to your account across devices.") },
                shape = RoundedCornerShape(12.dp), visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
            if (credential.pending) Text("Syncing catalog key…", color = Muted, style = MaterialTheme.typography.bodySmall)
            credential.error?.let { ErrorBanner(it, vm.accounts::retryCatalogCredential) }
            OutlinedTextField(api, { api = it }, label = { Text("Sports backend URL") }, shape = RoundedCornerShape(12.dp), singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Optional. Leave empty to use ESPN directly. A custom backend must support /api/schedule.", color = Muted, style = MaterialTheme.typography.bodySmall)
        } }
        item { Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SectionLabel("Default video provider")
            vm.store.servers.forEach { provider ->
                Surface(onClick = hapticClick { selectedServer = provider.id }, shape = RoundedCornerShape(16.dp), color = if (server == provider.id) StreamRed.copy(alpha = .12f) else Panel) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(server == provider.id, null); Text(provider.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        } }
        error?.let { item { Text(it, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error) } }
        item { Button(onClick = hapticClick {
            if (api.isNotBlank() && !httpsUrl(api.trim())) error = "Enter a valid HTTPS URL, or leave the backend empty."
            else {
                error = vm.saveSettings(keyDraft?.trim()?.takeUnless { it == savedKey }, api, selectedServer, owner)
                if (error == null) back()
            }
        }, modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth().heightIn(min = 50.dp)) { Text("Save settings") } }
        item { Text("Streamify for Android · ${BuildConfig.VERSION_NAME}\n\nAccount profiles, appearance, provider, genres, and followed teams sync between iOS and Android. Each profile has its own library on this device; the default account profile also keeps your existing web library sync. Guest profiles remain separate.\n\nThis product uses the TMDB API but is not endorsed or certified by TMDB. Sports data comes from ESPN. Playback is provided by external services and availability varies.", Modifier.padding(horizontal = 24.dp), color = Muted, style = MaterialTheme.typography.bodySmall) }
    }
}
