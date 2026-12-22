package com.streamify.app

import com.streamify.app.downloads.playbackEnding
import androidx.compose.ui.graphics.Color

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.streamify.app.data.*
import com.streamify.app.ui.*
import com.streamify.app.player.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

class PlayerActivity : ComponentActivity() {
    private var pip by mutableStateOf(false)
    private var playbackActive by mutableStateOf(false)
    private var sportsRendererDead = false
    private var sportsRendererGeneration by mutableIntStateOf(0)
    private var suppressAutoPip = false
    private var playbackCommand: ((Boolean) -> Unit)? = null
    private var sportsDismissGesture: SportsPlayerDismissGesture? = null
    private var sportsOrigin: SportsPlayerOrigin? = null
    private val pipReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                "$packageName.PIP_PLAY" -> playbackCommand?.invoke(true)
                "$packageName.PIP_PAUSE" -> playbackCommand?.invoke(false)
            }
        }
    }
    private fun pipParams(): android.app.PictureInPictureParams {
        val playing = playbackActive
        val builder = android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(16, 9))
        val command = Intent(if (playing) "$packageName.PIP_PAUSE" else "$packageName.PIP_PLAY").setPackage(packageName)
        val pending = android.app.PendingIntent.getBroadcast(this, 0, command, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val label = if (playing) "Pause" else "Play"
        val action = android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, if (playing) R.drawable.pip_pause else R.drawable.pip_play), label, label, pending)
        action.isEnabled = playbackCommand != null
        builder.setActions(listOf(action))
        if (android.os.Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(playing && !suppressAutoPip).setSeamlessResizeEnabled(true)
        return builder.build()
    }
    override fun onDestroy() {
        unregisterReceiver(pipReceiver)
        playbackCommand = null
        super.onDestroy()
    }
    private fun configurePip(playing: Boolean) {
        playbackActive = playing
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching { setPictureInPictureParams(pipParams()) }
    }
    private fun enterPip() {
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val entered = runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)
        if (!entered) android.widget.Toast.makeText(this, "Allow picture-in-picture for Streamify in Android settings.", android.widget.Toast.LENGTH_LONG).show()
    }
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT < 31 && playbackActive && !suppressAutoPip) enterPip()
    }
    override fun onPictureInPictureModeChanged(inPip: Boolean, configuration: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, configuration)
        pip = inPip
    }

    private var playerTouch: (() -> Unit)? = null
    private var cancelEpisodeAutoplay: (() -> Boolean)? = null
    private var playerZoom: ((Float) -> Unit)? = null
    private var pinching = false
    private val scaleDetector by lazy { android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
            playerZoom?.invoke(detector.scaleFactor); return true
        }
    }).apply { isQuickScaleEnabled = false; isStylusScaleEnabled = false } }
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (sportsDismissGesture?.handle(event) { super.dispatchTouchEvent(it) } == true) return true
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) playerTouch?.invoke()
        if (playerZoom != null) {
            if (event.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2) {
                pinching = true
                android.view.MotionEvent.obtain(event).also { it.action = android.view.MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(it); it.recycle() }
            }
            scaleDetector.onTouchEvent(event)
            if (pinching) {
                if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) pinching = false
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    companion object {
        // Used only by local instrumentation; release always uses the repository.
        internal var sportsSessionFactoryForTests: ((Game, (Game, String) -> Unit) -> SportsPlayerSession)? = null
        internal var catalogResolverForTests: (suspend (Media, Int, Int, String, Int) -> CatalogRoute.Native?)? = null
        internal var catalogFetchForTests: (suspend (String, String?) -> String)? = null
        fun mediaIntent(context: Context, media: Media, season: Int, episode: Int, provider: String) = Intent(context, PlayerActivity::class.java)
            .putExtra("media", media.json().toString()).putExtra("season", season).putExtra("episode", episode).putExtra("provider", if (media.type == MediaType.ANIME) LocalStore(context).animeServerId else provider)
        fun gameIntent(context: Context, game: Game, stream: Stream? = null) = Intent(context, PlayerActivity::class.java)
            .putExtra("game", game).putExtra("sportsSource", stream?.url).putExtra("sportsSourceExplicit", stream != null).putExtra("sportsOrigin", SportsPlayerOrigins.claim(game.key))
        fun streamIntent(context: Context, title: String, url: String, chatRoom: String? = null) = Intent(context, PlayerActivity::class.java).putExtra("title", title).putExtra("url", url).putExtra("chatRoom", chatRoom)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.content.ContextCompat.registerReceiver(this, pipReceiver, android.content.IntentFilter().apply {
            addAction("$packageName.PIP_PLAY"); addAction("$packageName.PIP_PAUSE")
        }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        val store = AccountRepository.get(this).store
        val media = intent.getStringExtra("media")?.let { runCatching { Media.parse(JSONObject(it)) }.getOrNull() }
        @Suppress("DEPRECATION")
        val game = intent.getSerializableExtra("game") as? Game
        sportsOrigin = SportsPlayerOrigins.take(intent.getStringExtra("sportsOrigin"), game?.key)
        setContent { StreamifyTheme {
            if (media == null) SportsPlayerTheme { if (game != null) GamePlayer(store, game) else Player(store, null) }
            else Player(store, media)
        } }
    }

    @Composable
    private fun GamePlayer(store: LocalStore, game: Game) {
        val repository = remember { StreamifyRepository(store) }
        val scope = rememberCoroutineScope()
        val session = remember(game.key) {
            val selected: (Game, String) -> Unit = { selectedGame, selectedURL ->
                if (sportsRendererDead) { sportsRendererGeneration++; sportsRendererDead = false }
                intent.putExtra("game", selectedGame).putExtra("sportsSource", selectedURL).putExtra("sportsSourceExplicit", false)
            }
            (if (BuildConfig.DEBUG) sportsSessionFactoryForTests?.invoke(game, selected) else null)
                ?: SportsPlayerSession.create(repository, game, intent.getStringExtra("sportsSource"), selected, store,
                    rememberInitialSource = intent.getBooleanExtra("sportsSourceExplicit", false))
        }
        val activeGame = session.currentGame
        val canWatch = rememberSportsCanWatch(activeGame)
        LaunchedEffect(session, canWatch) { if (canWatch) session.start() }
        LaunchedEffect(session) {
            while (true) {
                if (!pip && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) session.refresh()
                delay(30_000)
            }
        }
        DisposableEffect(session) { onDispose { session.close() } }
        val current = session.selection
        val findingSources = session.loading || (canWatch && current == null && session.error == null)
        if (current != null) Player(store, null, current.game, current.sources, session)
        else Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                ScreenHeading("${game.away.abbreviation} vs ${game.home.abbreviation}", ::finish)
                if (findingSources) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ConnectionLoading("Opening game", game, "Finding available streams", findingStreams = true)
                } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Message("No stream available", session.error ?: "Sources usually appear near game time.",
                        if (canWatch) "Try again" else null, { scope.launch { session.start() } })
                    if (canWatch && activeGame.broadcastLinks.isNotEmpty()) SportsBroadcastOptions(activeGame.broadcastLinks)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Player(store: LocalStore, media: Media?, game: Game? = null, streams: List<Stream> = emptyList(), sports: SportsPlayerSession? = null) {
        val scope = rememberCoroutineScope()
        var sourceIndex by rememberSaveable { mutableIntStateOf(0) }
        var sourcePicker by remember { mutableStateOf(false) }
        var options by remember { mutableStateOf(false) }
        val catalogMedia = media?.takeUnless { it.type == MediaType.ANIME }
        var playerMode by rememberSaveable { mutableStateOf(CatalogPlayerMode.saved(store.catalogPlaybackPreference("mode"))) }
        var providerId by rememberSaveable {
            val launchProvider = intent.getStringExtra("provider")
            mutableStateOf(if (catalogMedia == null) launchProvider ?: store.serverId else
                playerMode.launchProvider(launchProvider, store.catalogPlaybackPreference("provider"), store.serverId))
        }
        val providers = if (media?.type == MediaType.ANIME) animeServers else store.servers
        val provider = providers.firstOrNull { it.id == providerId } ?: providers.firstOrNull { it.id == store.animeServerId } ?: providers.first()
        var season by rememberSaveable { mutableIntStateOf(intent.getIntExtra("season", 1)) }
        var episode by rememberSaveable { mutableIntStateOf(intent.getIntExtra("episode", 1)) }
        var generation by remember { mutableIntStateOf(0) }
        var animeSource by remember(media?.key, episode, provider.id, generation) { mutableStateOf(LoadState<AnimeSource>(loading = true)) }
        LaunchedEffect(media?.key, episode, provider.id, generation) {
            if (media?.type == MediaType.ANIME) {
                try { animeSource = LoadState(kotlinx.coroutines.withTimeout(45_000) { Anikoto.resolve(media, episode, provider.id) }) }
                catch (error: Exception) {
                    coroutineContext.ensureActive()
                    animeSource = LoadState(error = if (error is kotlinx.coroutines.TimeoutCancellationException) "Anikoto took too long to respond. Retry or choose another source." else error.localizedMessage ?: "Anikoto is unavailable.")
                }
            }
        }
        if (media?.type == MediaType.ANIME && animeSource.data == null) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = hapticClick { finish() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close player") }
                    Text(media.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                }
                if (animeSource.loading) { Loading(); Text("Finding episode $episode on Anikoto…", color = Muted) }
                animeSource.error?.let { message ->
                    ErrorBanner(message) { generation++ }
                    Text("Choose a source", style = MaterialTheme.typography.titleMedium)
                    androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(providers, key = { it.id }) { choice ->
                            SecondaryButton(onClick = { providerId = choice.id; store.animeServerId = choice.id; generation++ }, modifier = Modifier.fillMaxWidth()) { Text(choice.label) }
                        }
                    }
                }
            }
            return
        }
        var preferEmbed by rememberSaveable { mutableStateOf(true) }
        // Movie mode belongs to this screen; sports keeps its independent embed
        // default below so advertised provider iframes survive source switches.
        val embedded = media != null && media.type != MediaType.ANIME && preferEmbed
        val candidates = if (catalogMedia != null) playerMode.candidates(provider.id) else emptyList()
        var sourceStart by remember(catalogMedia?.key, season, episode, provider.id, generation, playerMode) { mutableIntStateOf(0) }
        val catalogRoute = if (catalogMedia != null && sourceStart < candidates.size) {
            key(catalogMedia.key, season, episode, provider.id, generation, playerMode, sourceStart) {
                val selected by produceState<CatalogRoute?>(null) {
                    for ((index, id) in candidates.withIndex().drop(sourceStart)) {
                        val resolver = if (BuildConfig.DEBUG) catalogResolverForTests else null
                        val stream = try {
                            if (resolver != null) resolver(catalogMedia, season, episode, id, index)
                            else resolveCatalogStream(catalogMedia, season, episode, id, index)
                        }
                        catch (_: Exception) { coroutineContext.ensureActive(); null }
                        if (stream != null) { value = stream; return@produceState }
                    }
                    value = CatalogRoute.Original
                }
                selected
            }
        } else CatalogRoute.Original
        val native = catalogRoute as? CatalogRoute.Native
        var nativeFill by remember(native) { mutableStateOf(false) }
        val url = (if (media?.type == MediaType.ANIME) animeSource.data?.url else media?.let { provider.url(it, season, episode) }) ?: sports?.selection?.url ?: streams.getOrNull(sourceIndex)?.url ?: streams.firstOrNull()?.url ?: intent.getStringExtra("url").orEmpty()
        val sourceLabel = providers.firstOrNull { it.id == native?.provider }?.label ?: provider.label
        val title = media?.title ?: game?.let { "${it.away.abbreviation} vs ${it.home.abbreviation}" } ?: intent.getStringExtra("title").orEmpty()
        var sportsDirect by remember(url, game?.key) { mutableStateOf(false) }
        var error by remember(url, generation, embedded) { mutableStateOf<String?>(null) }
        var loading by remember(url, generation, embedded, catalogRoute) { mutableStateOf(true) }
        var slow by remember(url, generation, embedded) { mutableStateOf(false) }
        var hasPlayed by remember(url, generation, embedded) { mutableStateOf(false) }
        var fullscreen by remember { mutableStateOf<View?>(null) }
        var expanded by remember { mutableStateOf(false) }
        val manualFullscreen = expanded || fullscreen != null
        val sportsLandscape = media == null && androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val catalogFullscreen = catalogMedia != null && catalogRoute != CatalogRoute.Original
        val immersive = manualFullscreen || sportsLandscape || catalogFullscreen
        var sportsOptionsOpen by remember { mutableStateOf(false) }
        var zoom by remember(url) { mutableFloatStateOf(1f) }
        var fill by remember(url) { mutableStateOf<VideoFill?>(null) }
        var videoSize by remember { mutableStateOf(IntSize.Zero) }
        var controlsVisible by remember { mutableStateOf(true) }
        var interaction by remember { mutableIntStateOf(0) }
        LaunchedEffect(sportsLandscape) {sportsOptionsOpen=false;interaction++}
        DisposableEffect(immersive, catalogFullscreen) {
            playerTouch = if (catalogFullscreen) null else ({ interaction++ })
            playerZoom = if (immersive && !catalogFullscreen) ({ factor: Float -> fill = null; zoom = (zoom * factor).coerceIn(1f, 4f); interaction++ }) else null
            onDispose { playerTouch = null; playerZoom = null; pinching = false }
        }
        val originalOrientation = remember { requestedOrientation }
        var callback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
        var dead by remember(url, generation, embedded) { mutableStateOf(false) }
        val currentDead by rememberUpdatedState(dead)
        var picker by remember { mutableStateOf(false) }
        var chatOpen by remember { mutableStateOf(false) }
        val chatRoom = if (game != null) runCatching { chatRoomId(game) }.getOrNull() else intent.getStringExtra("chatRoom")
        var pickerSeason by remember { mutableIntStateOf(season) }
        val repo = remember {
            val fetch = if (BuildConfig.DEBUG) catalogFetchForTests else null
            if (fetch != null) StreamifyRepository(store, fetch = fetch) else StreamifyRepository(store)
        }
        val segments by key(catalogMedia?.key, season, episode, catalogFullscreen) {
            produceState<EpisodeSegments?>(null) {
                if (catalogFullscreen && catalogMedia?.type == MediaType.TV) value = repo.episodeSegments(catalogMedia.id, season, episode)
            }
        }
        var playbackEnded by remember(media?.key,season,episode,url,generation,catalogRoute) {mutableStateOf(false)}
        var playbackPosition by remember(media?.key,season,episode) {mutableDoubleStateOf(0.0)}
        var playbackDuration by remember(media?.key,season,episode) {mutableDoubleStateOf(0.0)}
        var catalogPlaybackKnown by remember(media?.key,season,episode,url,generation,catalogRoute) {mutableStateOf(false)}
        val episodeAutoplayState = remember(media?.key, season, episode) { com.streamify.app.downloads.EpisodeAutoplayState() }
        val chromePlayback = if(native==null && !catalogPlaybackKnown) null else playbackActive
        val catalogIdle = media == null || com.streamify.app.downloads.playerChromeCanAutoHide(chromePlayback, loading, playbackEnded, picker || sourcePicker)
        LaunchedEffect(immersive, interaction, sportsOptionsOpen, picker, sourcePicker, catalogIdle, catalogFullscreen) {
            if (catalogFullscreen) return@LaunchedEffect
            controlsVisible = true
            if (immersive && !sportsOptionsOpen && catalogIdle) { delay(3_000); controlsVisible = false }
        }
        var nextRetry by remember { mutableIntStateOf(0) }
        val nextState by key(media?.key, season, episode) { produceState<LoadState<NextEpisode>>(LoadState(loading=true),nextRetry,generation) {
            value=LoadState(loading=true)
            if(media!=null && media.type!=MediaType.MOVIE) {
                try { value=LoadState(data=retryEpisodeLookup {repo.nextEpisode(media,season,episode)}) }
                catch(_:Exception) {
                    coroutineContext.ensureActive()
                    value=LoadState(error="Couldn't load the next episode. Tap Next Episode to retry.")
                }
            } else value=LoadState()
        } }
        val nextEpisode=nextState.data
        fun playNextEpisode() {
            val next=nextEpisode
            if(next!=null && media!=null) {
                if (native != null) {
                    // Keep the same window, orientation and profile when changing episodes.
                    season = next.season
                    episode = next.episode
                    pickerSeason = next.season
                    return
                }
                suppressAutoPip=true
                configurePip(false)
                startActivity(mediaIntent(this@PlayerActivity,media,next.season,next.episode,provider.id))
                finish()
            } else if(nextState.error!=null) {
                nextRetry++
                android.widget.Toast.makeText(this@PlayerActivity,"Retrying next episode…",android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        LaunchedEffect(nextState.error) {
            nextState.error?.let {android.widget.Toast.makeText(this@PlayerActivity,it,android.widget.Toast.LENGTH_LONG).show()}
        }
        val nextEnabled=nextEpisode!=null || nextState.error!=null
        val endHidden by rememberUpdatedState(pip || picker || sourcePicker)
        val endControls by rememberUpdatedState(controlsVisible)
        val currentPlayNextEpisode by rememberUpdatedState(::playNextEpisode)
        LaunchedEffect(nextEpisode,media?.key,season,episode,catalogFullscreen) {
            if(nextEpisode!=null && !catalogFullscreen) {
                val overlay=com.streamify.app.downloads.EpisodeEndOverlay(this@PlayerActivity,episodeAutoplayState) {currentPlayNextEpisode()}
                val cancelTap:()->Boolean=overlay::cancelFromVideoTap
                cancelEpisodeAutoplay=cancelTap
                try {while(true) {overlay.update(playbackPosition,playbackDuration,playbackEnded,endHidden,endControls);delay(250)}} finally {
                    if(cancelEpisodeAutoplay===cancelTap) cancelEpisodeAutoplay=null
                    overlay.close()
                }
            }
        }
        LaunchedEffect(playbackEnded) {
            if(playbackEnded && media?.type==MediaType.MOVIE) {

                val next=if(media.type!=MediaType.MOVIE) runCatching {kotlinx.coroutines.withTimeout(8000) {repo.nextEpisode(media,season,episode)}}.getOrNull() else null
                val movie=if(media.type==MediaType.MOVIE) runCatching {kotlinx.coroutines.withTimeout(8000) {repo.details(media).related.firstOrNull {it.id!=media.id && it.date.isNotBlank() && it.date<=java.time.LocalDate.now().toString()}}}.getOrNull() else null
                coroutineContext.ensureActive()
                val label=next?.let {"Season ${it.season} · Episode ${it.episode} · ${it.title}"} ?: movie?.title ?: "No next title available."
                val launchNext:(()->Unit)?=when {
                    next!=null -> { {startActivity(mediaIntent(this@PlayerActivity,media,next.season,next.episode,provider.id));finish()} }
                    movie!=null -> { {startActivity(mediaIntent(this@PlayerActivity,movie,1,1,provider.id));finish()} }
                    else -> null
                }
                val dialog=this@PlayerActivity.playbackEnding(label,media.type!=MediaType.MOVIE,launchNext) {generation++;playbackEnded=false}
                try {kotlinx.coroutines.awaitCancellation()} finally {dialog.dismiss()}
            }
        }
        fun leaveFullscreen() {
            expanded = false
            zoom = 1f
            fill = null
            nativeFill = false
            val oldCallback = callback
            callback = null
            (fullscreen?.parent as? ViewGroup)?.removeView(fullscreen)
            fullscreen = null
            oldCallback?.onCustomViewHidden()
        }
        fun close() { configurePip(false); leaveFullscreen(); finish() }
        fun retry() { leaveFullscreen(); if (media == null && sportsRendererDead) { sportsRendererGeneration++; sportsRendererDead = false }; generation++ }
        fun selectPlayerMode(mode: CatalogPlayerMode) {
            if (mode == playerMode && (mode != CatalogPlayerMode.STREAMIFY || catalogFullscreen)) return
            leaveFullscreen()
            if (mode == playerMode) generation++
            if (mode != playerMode || provider.id !in CatalogPlayerMode.providers) {
                if (store.catalogPlaybackPreference(playerMode.providerPreference) == null &&
                    (playerMode == CatalogPlayerMode.ORIGINAL || provider.id in CatalogPlayerMode.providers)) {
                    store.setCatalogPlaybackPreference(playerMode.providerPreference, provider.id)
                }
                val remembered = store.catalogPlaybackPreference(mode.providerPreference)
                    ?.takeIf { id -> providers.any { it.id == id } }
                providerId = mode.providerWhenSwitching(provider.id, remembered, store.catalogPlaybackPreference("lastNative"))
            }
            playerMode = mode
            store.rememberCatalogPlayback(mode.name, mode.providerPreference, providerId)
        }
        LaunchedEffect(url, generation, embedded) { delay(20_000); slow = true }
        LaunchedEffect(media?.key, season, episode) {
            media?.let { item -> AccountRepository.get(this@PlayerActivity).record(item, season, episode) }
        }
        DisposableEffect(immersive, pip, manualFullscreen, catalogFullscreen) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            if (media == null) { bars.isAppearanceLightStatusBars = false; bars.isAppearanceLightNavigationBars = false }
            // WebView can register its own Back callback. Native fullscreen must exit first.
            val fullscreenBack = if (manualFullscreen && android.os.Build.VERSION.SDK_INT >= 33) {
                android.window.OnBackInvokedCallback { leaveFullscreen() }.also {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, it)
                }
            } else null
            if (immersive || pip) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
                if (!pip) requestedOrientation = if(manualFullscreen || catalogFullscreen) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else originalOrientation
            } else {
                bars.show(WindowInsetsCompat.Type.systemBars())
                requestedOrientation = originalOrientation
            }
            onDispose {
                if (android.os.Build.VERSION.SDK_INT >= 33 && fullscreenBack != null) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(fullscreenBack)
                bars.show(WindowInsetsCompat.Type.systemBars())
                requestedOrientation = originalOrientation
            }
        }
        val accounts = remember { AccountRepository.get(this@PlayerActivity) }
        val progressOwner = remember(media?.key, season, episode) { accounts.auth.currentUser?.takeUnless { it.isAnonymous }?.uid }
        val progressProfileContext = remember(media?.key, season, episode) { accounts.store.profileContext }
        val progress = remember(media?.key, season, episode) {
            media?.let { item -> PlaybackCheckpoint(History(item, season, episode), save = { entry, cloud -> accounts.savePlayback(entry, progressOwner, cloud, progressProfileContext) }) }
        }
        fun resumePosition(): Double {
            val history = accounts.store.history.firstOrNull { it.media.key == media?.key && it.season == season && it.episode == episode }
            return progress?.resumePosition(history) ?: 0.0
        }
        // Native fullscreen also works when a provider's own button is unavailable.
        val web = if (media == null) rememberSportsWebView(this, url, generation, sportsRendererGeneration,
            SportsWebEvents(loading = { loading = it }, error = { error = it }, rendererGone = { dead = true; sportsRendererDead = true },
                fullscreen = { view, customCallback ->
                    if (fullscreen != null) customCallback.onCustomViewHidden()
                    else { fullscreen = view; callback = customCallback }
                }, exitFullscreen = ::leaveFullscreen,
                playing = { playing -> if (playing) hasPlayed = true; configurePip(playing) },
                command = { playbackCommand = it }), direct = sportsDirect)
        else if (catalogRoute == CatalogRoute.Original) remember(url, generation, embedded, season, episode) {
            WebView(this).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setBackgroundColor(android.graphics.Color.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.setSupportMultipleWindows(true)
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.userAgentString = settings.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(this, sportsPdfCompatibilityScript, setOf("https://embed.st"))
                    val host = Uri.parse(url).host?.removePrefix("www.")
                    if (host != null) WebViewCompat.addDocumentStartJavaScript(this, orientationCompatibilityScript, setOf("https://$host", "https://www.$host"))
                }
                if (media != null && progress != null && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    val origin = Uri.parse(url).let { "${it.scheme}://${it.authority}" }
                    val allowed = setOf(origin)
                    WebViewCompat.addWebMessageListener(this, "StreamifyProgress", allowed) { _, message, sourceOrigin, _, _ ->
                        if (sourceOrigin.toString().trimEnd('/') == origin && !dead) {
                            val raw = runCatching { message.data }.getOrNull()
                            if (raw != null && raw.length <= 1024) runCatching {
                                val sample = JSONObject(raw)
                                progress.sample(sample.getDouble("position"), sample.getDouble("duration"), sample.optBoolean("force"))
                                playbackPosition=sample.getDouble("position");playbackDuration=sample.getDouble("duration")
                                playbackEnded=sample.optBoolean("ended")
                            }
                        }
                    }
                    WebViewCompat.addDocumentStartJavaScript(this, playbackProgressScript(resumePosition()), allowed)
                }
                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    val origin = Uri.parse(url).let { "${it.scheme}://${it.authority}" }
                    WebViewCompat.addWebMessageListener(this, "StreamifyPlaybackState", setOf(origin)) { _, message, sourceOrigin, _, reply ->
                        if (!dead && sourceOrigin.toString().trimEnd('/') == origin) {
                            playbackCommand = { play -> runCatching { reply.postMessage(if (play) "play" else "pause") } }
                            when (message.data) {
                                "playing" -> { catalogPlaybackKnown=true;hasPlayed = true; configurePip(true) }
                                "paused" -> { catalogPlaybackKnown=true;configurePip(false) }
                                "video-tap" -> { cancelEpisodeAutoplay?.invoke(); interaction++ }
                            }
                        }
                    }
                    WebViewCompat.addDocumentStartJavaScript(this, """
                        (() => {
                          let last = '';
                          let surfacePointer = null;
                          const controls = 'button,a,input,select,textarea,[role="button"],[role="slider"],[contenteditable="true"],.jw-controlbar,.jw-display-icon-container,.vjs-control,.plyr__controls';
                          document.addEventListener('pointerdown', event => {
                            surfacePointer = event.isTrusted && event.isPrimary && event.button === 0 &&
                              !(event.target instanceof Element && event.target.closest(controls))
                              ? { id: event.pointerId, x: event.clientX, y: event.clientY } : null;
                          }, true);
                          document.addEventListener('pointercancel', () => { surfacePointer = null; }, true);
                          document.addEventListener('pointerup', event => {
                            const start = surfacePointer; surfacePointer = null;
                            if (!event.isTrusted || !start || start.id !== event.pointerId ||
                                Math.abs(event.clientX - start.x) > 10 || Math.abs(event.clientY - start.y) > 10 ||
                                (event.target instanceof Element && event.target.closest(controls))) return;
                            const onVideo = Array.from(document.querySelectorAll('video')).some(video => {
                              const box = video.getBoundingClientRect();
                              return video.readyState >= 2 && box.width > 0 && box.height > 0 &&
                                event.clientX >= box.left && event.clientX <= box.right && event.clientY >= box.top && event.clientY <= box.bottom;
                            });
                            if (onVideo) window.StreamifyPlaybackState.postMessage('video-tap');
                          }, true);
                          window.StreamifyPlaybackState.onmessage = event => {
                            if (event.data !== 'play' && event.data !== 'pause') return;
                            const videos = Array.from(document.querySelectorAll('video'));
                            const video = videos.find(v => !v.paused && !v.ended) || videos.find(v => v.readyState >= 2);
                            if (!video) return;
                            if (event.data === 'pause') video.pause();
                            else { const result = video.play(); if (result) result.catch(() => {}); }
                          };
                          setInterval(() => {
                            const videos = Array.from(document.querySelectorAll('video'));
                            if (!videos.length) return;
                            const state = videos.some(v => !v.paused && !v.ended && v.readyState >= 2) ? 'playing' : 'paused';
                            if (state !== last) { last = state; window.StreamifyPlaybackState.postMessage(state); }
                          }, 500);
                        })();
                    """.trimIndent(), setOf(origin))
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val target = request.url.toString()
                        if (target == "about:blank") return false
                        if (!httpsUrl(target)) return true
                        // Provider frames may follow HTTPS CDN redirects. Advertising must
                        // never replace the host page or take over the native player.
                        val expectedHost = if (embedded) "appassets.androidplatform.net" else Uri.parse(url).host
                        return request.isForMainFrame && request.url.host?.removePrefix("www.") != expectedHost?.removePrefix("www.")
                    }
                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { loading = true }
                    override fun onPageFinished(view: WebView, url: String?) { loading = false }
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, issue: WebResourceError) {
                        if (request.isForMainFrame || request.url.toString() == url) { loading = false; error = playerLoadError(issue.errorCode)
                            if (BuildConfig.DEBUG) android.util.Log.w("StreamifyPlayer", "Source load failed: code=${issue.errorCode}, host=${request.url.host}") }
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (request.isForMainFrame || request.url.toString() == url) { loading = false; error = "Source returned HTTP ${response.statusCode}. Try another source." }
                    }
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        leaveFullscreen(); dead = true; loading = false
                        error = "The video renderer stopped. Reload or choose another source."
                        (view.parent as? ViewGroup)?.removeView(view)
                        return true
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onCreateWindow(view: WebView?, dialog: Boolean, gesture: Boolean, result: Message?) = false
                    override fun onShowCustomView(view: View, customCallback: CustomViewCallback) {
                        if (fullscreen != null) { customCallback.onCustomViewHidden(); return }
                        fullscreen = view; callback = customCallback
                    }
                    override fun onHideCustomView() { leaveFullscreen() }
                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                        if (BuildConfig.DEBUG) android.util.Log.d("StreamifyPlayer", "${message.messageLevel()}: ${message.message()}")
                        return true
                    }
                }
                var loaded = false
                addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                    if (!loaded && right > left && bottom > top) {
                        loaded = true
                        if (!httpsUrl(url)) { loading = false; error = "Invalid player address." }
                        else if (embedded) loadDataWithBaseURL("https://appassets.androidplatform.net/player/", playerDocument(url), "text/html", "UTF-8", null)
                        else loadUrl(url, animeSource.data?.let { mapOf("Referer" to it.referer) } ?: emptyMap())
                    }
                }
            }
        } else null
        fun snapToFill() {
            interaction++
            if (fill != null || zoom > 1.01f) { fill = null; zoom = 1f; return }
            if (dead) return
            val nativeFullscreen = fullscreen != null
            web?.evaluateJavascript(videoGeometryScript) { result ->
                if (isFinishing || isDestroyed) return@evaluateJavascript
                val transform = runCatching {
                    val geometry = JSONObject(result)
                    val vw = videoSize.width.toFloat(); val vh = videoSize.height.toFloat()
                    if (nativeFullscreen) {
                        val aspect = geometry.getDouble("aspect").toFloat()
                        val w = minOf(vw, vh * aspect); val h = w / aspect
                        videoFill(vw, vh, (vw-w)/2, (vh-h)/2, w, h)
                    } else {
                        val sx = vw / geometry.getDouble("viewportWidth").toFloat()
                        val sy = vh / geometry.getDouble("viewportHeight").toFloat()
                        videoFill(vw, vh, geometry.getDouble("left").toFloat()*sx, geometry.getDouble("top").toFloat()*sy,
                            geometry.getDouble("width").toFloat()*sx, geometry.getDouble("height").toFloat()*sy)
                    }
                }.getOrNull()
                if (transform != null) { fill = transform; zoom = transform.scale; interaction++ }
                else android.widget.Toast.makeText(this@PlayerActivity, "This source doesn’t expose its video size. Pinch to zoom instead.", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        DisposableEffect(web) {
            if (web == null) return@DisposableEffect onDispose {}
            val observer = LifecycleEventObserver { _, event ->
                if (!currentDead) {
                    if (event == Lifecycle.Event.ON_PAUSE) progress?.flush()
                    if (event == Lifecycle.Event.ON_STOP && !isInPictureInPictureMode) web.onPause()
                    if (event == Lifecycle.Event.ON_RESUME) { web.onResume(); suppressAutoPip = false; configurePip(playbackActive) }
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                playbackCommand = null; configurePip(false); lifecycle.removeObserver(observer); progress?.flush(); leaveFullscreen()
                (web.parent as? ViewGroup)?.removeView(web)
                if (!currentDead) runCatching { web.stopLoading() }
                web.destroy()
            }
        }
        BackHandler { if (manualFullscreen) leaveFullscreen() else close() }
        val cardGesture = remember { SportsPlayerDismissGesture(this@PlayerActivity) }
        DisposableEffect(media, cardGesture) {
            if (media == null) sportsDismissGesture = cardGesture
            onDispose { if (sportsDismissGesture === cardGesture) sportsDismissGesture = null }
        }
        SportsPlayerCardPresentation(sportsOrigin?.takeIf { it.gameKey == game?.key }, cardGesture,
            enabled = media == null && !pip && !manualFullscreen && !chatOpen, dismiss = ::close) {
        Surface(color = Canvas) {
            Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().then(if (immersive || pip) Modifier else Modifier.systemBarsPadding())) {
                if (immersive && !pip && media == null) {
                    AnimatedVisibility(visible = controlsVisible || sportsOptionsOpen, enter = fadeIn(), exit = fadeOut()) {
                        Row(Modifier.fillMaxWidth().displayCutoutPadding().padding(6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (sportsOptionsOpen) {
                                IconButton(onClick = hapticClick(::close), modifier = Modifier.size(44.dp)) {
                                    Icon(Icons.Rounded.Close, "Close player", tint = Color.White)
                                }
                                if (sports != null) SportsGameSelect(sports, Modifier.weight(1f))
                                SportsSourceSelect(streams, url, sports?.switchingKey == null, Modifier.weight(1f)) { source ->
                                    leaveFullscreen()
                                    if (sports != null) sports.chooseSource(source) else sourceIndex = streams.indexOf(source).coerceAtLeast(0)
                                }
                                if (chatRoom != null) IconButton(onClick = hapticClick { chatOpen = true }, modifier = Modifier.size(44.dp)) {
                                    Icon(Icons.Rounded.ChatBubbleOutline, "Game chat", tint = Color.White, modifier = Modifier.size(21.dp))
                                }
                                IconButton(onClick = hapticClick { com.streamify.app.ui.openCastToTv(this@PlayerActivity) }, modifier = Modifier.size(44.dp)) {
                                    Icon(Icons.Rounded.Cast, "Cast to TV", tint = Color.White, modifier = Modifier.size(21.dp))
                                }
                                IconButton(onClick = hapticClick(::enterPip), modifier = Modifier.size(44.dp)) {
                                    Icon(Icons.Rounded.PictureInPictureAlt, "Picture-in-picture", tint = Color.White, modifier = Modifier.size(21.dp))
                                }
                            } else Spacer(Modifier.weight(1f))
                            IconButton(onClick = hapticClick { sportsOptionsOpen = !sportsOptionsOpen; interaction++ },
                                modifier = Modifier.size(44.dp).border(1.dp, Color.White.copy(alpha = .12f), CircleShape),
                                colors = IconButtonDefaults.iconButtonColors(containerColor = Color.White.copy(alpha = .1f), contentColor = Color.White)) {
                                Icon(if (sportsOptionsOpen) Icons.Rounded.ExpandLess else Icons.Rounded.MoreHoriz,
                                    if (sportsOptionsOpen) "Hide player options" else "Show player options")
                            }
                        }
                    }
                }
                if (immersive && !catalogFullscreen && !pip && media != null) {
                    AnimatedVisibility(visible = controlsVisible, enter = fadeIn(), exit = fadeOut()) {
                        Row(Modifier.fillMaxWidth().displayCutoutPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = hapticClick(::leaveFullscreen)) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Exit fullscreen", tint = Color.White)
                            }
                            Text(title, modifier = Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = Color.White, style = MaterialTheme.typography.titleMedium)
                            if (catalogMedia != null) IconButton(onClick = hapticClick { sourcePicker = true }) {
                                Icon(Icons.Rounded.VideoSettings, "Player and source", tint = Color.White)
                            }
                            FilledTonalButton(onClick = hapticClick(::snapToFill),
                                colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color.White.copy(alpha = .10f), contentColor = Color.White)) {
                                Icon(Icons.Rounded.ZoomIn, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                                Text(if (fill != null || zoom > 1.01f) "Fit screen" else "Fill screen")
                            }
                            IconButton(onClick = hapticClick(::enterPip),
                                colors = IconButtonDefaults.iconButtonColors(containerColor = Color.White.copy(alpha = .10f), contentColor = Color.White)) {
                                Icon(Icons.Rounded.PictureInPictureAlt, "Picture-in-picture")
                            }
                        }
                    }
                }
                if (!immersive && !pip) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = hapticClick(::close), modifier = Modifier.size(if (media == null) 44.dp else 48.dp)) {
                        Icon(if (media == null) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack, "Close player")
                    }
                    if (sports != null) SportsGameSelect(sports, Modifier.weight(1f))
                    else Column(Modifier.weight(1f).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        if (media != null && media.type != MediaType.MOVIE) Text(if (media.type == MediaType.ANIME) "Episode $episode" else "Season $season · Episode $episode", color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                    if(media!=null)IconButton(onClick = hapticClick { expanded = true }) { Icon(Icons.Rounded.Fullscreen, "Enter fullscreen") }
                    if (chatRoom != null && sports == null) IconButton(onClick = hapticClick { chatOpen = true }) { Icon(Icons.Rounded.ChatBubbleOutline, "Game chat") }
                    if (media != null) Box {
                        IconButton(onClick = hapticClick { options = true }) { Icon(Icons.Rounded.MoreVert, "Player options") }
                        DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                            DropdownMenuItem(text = { Text("Cast to TV / screen mirroring") }, leadingIcon = { Icon(Icons.Rounded.Cast, null) }, onClick = hapticClick {options=false;com.streamify.app.ui.openCastToTv(this@PlayerActivity)})
                            DropdownMenuItem(text = { Text("Picture-in-picture") }, leadingIcon = { Icon(Icons.Rounded.PictureInPictureAlt, null) }, onClick = hapticClick { options = false; enterPip() })
                            DropdownMenuItem(text = { Text("Reload stream") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) }, onClick = hapticClick { options = false; retry() })
                            if (catalogMedia != null) DropdownMenuItem(text = { Text("Player and source") }, leadingIcon = { Icon(Icons.Rounded.Tune, null) }, onClick = hapticClick { options = false; sourcePicker = true })
                            if (catalogMedia != null && catalogRoute == CatalogRoute.Original) DropdownMenuItem(text = { Text(if (embedded) "Open provider directly" else "Use embedded provider") }, onClick = hapticClick { options = false; leaveFullscreen(); preferEmbed = !preferEmbed })
                            DropdownMenuItem(text = { Text("Open in browser") }, leadingIcon = { Icon(Icons.Rounded.OpenInBrowser, null) }, onClick = hapticClick {
                                options = false
                                suppressAutoPip = true
                                configurePip(playbackActive)
                                if (httpsUrl(url)) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (media == null) SportsSourceSelect(streams, url, sports?.switchingKey == null, Modifier.weight(1f)) { source ->
                        leaveFullscreen()
                        if (sports != null) sports.chooseSource(source) else sourceIndex = streams.indexOf(source).coerceAtLeast(0)
                    }
                    else if (media != null || streams.isNotEmpty()) SecondaryButton(onClick = { sourcePicker = true }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
                        Icon(Icons.Rounded.VideoSettings, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                        Text(if (catalogMedia != null) "${if (native == null && catalogRoute != null) "Original player" else playerMode.title} · $sourceLabel" else sourceLabel, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.KeyboardArrowDown, "Choose source", Modifier.size(20.dp))
                    }
                    if (media != null && media.type != MediaType.MOVIE) {
                        IconButton(onClick = hapticClick { pickerSeason = season; picker = true }) { Icon(Icons.Rounded.VideoLibrary, "Episodes") }
                        IconButton(onClick = hapticClick(::playNextEpisode),enabled=nextEnabled) {Icon(Icons.Rounded.SkipNext,"Next Episode")}
                    }
                    if (sports == null) Spacer(Modifier.weight(1f))
                    if (sports != null && chatRoom != null) IconButton(onClick = hapticClick { chatOpen = true }, modifier = Modifier.size(44.dp)) { Icon(Icons.Rounded.ChatBubbleOutline, "Game chat", Modifier.size(21.dp)) }
                    if (media == null) IconButton(onClick = hapticClick { com.streamify.app.ui.openCastToTv(this@PlayerActivity) }, modifier = Modifier.size(44.dp)) { Icon(Icons.Rounded.Cast, "Cast to TV", Modifier.size(21.dp)) }
                    if (loading && game == null) CircularProgressIndicator(Modifier.size(18.dp), color = Muted, strokeWidth = 2.dp)
                    IconButton(onClick = hapticClick(::enterPip), modifier = Modifier.size(if (media == null) 44.dp else 48.dp)) { Icon(Icons.Rounded.PictureInPictureAlt, "Picture-in-picture", tint = if (media == null) Color.White else Muted, modifier = Modifier.size(21.dp)) }
                }
                error?.let { ErrorBanner(it, ::retry) }
                if (media?.type == MediaType.ANIME && slow && !hasPlayed && error == null) {
                    ErrorBanner("Playback has not started. Tap the video to play, or choose another Anikoto source.", ::retry)
                }
                }
                Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { videoSize = it }.onGloballyPositioned {
                    val rect = it.boundsInWindow()
                    cardGesture.videoBounds = android.graphics.RectF(rect.left, rect.top, rect.right, rect.bottom)
                }) {
                  Box(Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = fill?.offsetX ?: 0f; translationY = fill?.offsetY ?: 0f }) {
                    if (web != null && !dead) key(web) { AndroidView(factory = { web }, modifier = Modifier.fillMaxSize()) }
                    if (native != null && catalogMedia != null) key(native, catalogMedia.key, season, episode, generation) {
                        CatalogVideo(native, lifecycle, { isInPictureInPictureMode }, resumePosition(),
                            modifier = Modifier.fillMaxSize(), fill = nativeFill, useControls = !pip,
                            controls = CatalogControls(
                                title, sourceLabel, if (catalogMedia.type == MediaType.TV) "Season $season · Episode $episode" else null,
                                picker || sourcePicker, nextEnabled, nextEpisode != null, episodeAutoplayState,
                                onClose = ::close, onPip = ::enterPip, onFill = { nativeFill = it },
                                onSources = { sourcePicker = true }, onEpisodes = { pickerSeason = season; picker = true },
                                onNext = ::playNextEpisode, segments = segments,
                            ),
                            onStarted = {
                                loading = false
                                hasPlayed = true
                                if (native.provider == provider.id) store.setCatalogPlaybackPreference("lastNative", native.provider)
                            },
                            onFailure = { sourceStart = native.index + 1 },
                            onPlaying = ::configurePip, onCommand = { playbackCommand = it },
                            onProgress = { position, duration, force, ended ->
                                progress?.sample(position, duration, force)
                                playbackPosition = position
                                playbackDuration = duration
                                playbackEnded = ended
                            })
                    }
                    fullscreen?.let { video -> key(video) {
                        AndroidView(factory = { FrameLayout(it).apply { (video.parent as? ViewGroup)?.removeView(video); addView(video, FrameLayout.LayoutParams(-1, -1)) } }, modifier = Modifier.fillMaxSize())
                    } }
                }
                    if (game != null && loading && !pip && error == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ConnectionLoading("Connecting to stream", game, streams.firstOrNull { it.url == url }?.label, onVideo = true)
                    }
                    if (catalogMedia != null && catalogRoute == null && !pip) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 2.dp)
                                Text("Finding a Streamify source…", color = Color.White)
                            }
                            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().displayCutoutPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, "Close player", tint = Color.White) }
                                Text(title, Modifier.weight(1f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = Color.White)
                                IconButton(onClick = { sourcePicker = true }) { Icon(Icons.Rounded.VideoSettings, "Player and source", tint = Color.White) }
                            }
                        }
                    }
                }
                if (immersive && !pip && !catalogFullscreen && media != null && media.type != MediaType.MOVIE) {
                    AnimatedVisibility(visible = controlsVisible, enter = fadeIn(), exit = fadeOut()) {
                        Row(Modifier.fillMaxWidth().displayCutoutPadding().padding(vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally)) {
                            TextButton(onClick = hapticClick { pickerSeason = season; picker = true }) {
                                Icon(Icons.Rounded.VideoLibrary, null); Spacer(Modifier.width(8.dp)); Text("Episodes", color = Color.White)
                            }
                            TextButton(onClick = hapticClick(::playNextEpisode), enabled = nextEnabled) {
                                Icon(Icons.Rounded.SkipNext, null); Spacer(Modifier.width(8.dp)); Text("Next Episode", color = if (nextEnabled) Color.White else Muted)
                            }
                        }
                    }
                }
                if (!pip && media == null) {
                    AnimatedVisibility(visible = !immersive || sportsOptionsOpen, enter = fadeIn(), exit = fadeOut()) {
                        Row(Modifier.fillMaxWidth().then(if (immersive) Modifier.displayCutoutPadding() else Modifier)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SportsPlayerUtility("Reload", Icons.Rounded.Refresh, Modifier.weight(1f), ::retry)
                            SportsPlayerUtility(if (sportsDirect) "Embed mode" else "Direct mode", Icons.Rounded.Layers, Modifier.weight(1f)) {
                                leaveFullscreen(); sportsDirect = !sportsDirect
                            }
                            SportsPlayerUtility("Browser", Icons.Rounded.OpenInBrowser, Modifier.weight(1f)) {
                                suppressAutoPip = true; configurePip(playbackActive)
                                if (httpsUrl(url)) runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            }
                        }
                    }
                }
                if (!immersive && !pip && media != null && slow && loading) Text(if (slow) "Still blank? Choose another source or open in browser. The back arrow above always closes the player."
                    else "Tap the video to play. Availability depends on the selected source.", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), style = MaterialTheme.typography.labelSmall, color = Muted)
            }
            }
        }
        }
        if (!pip && sports?.error != null) AlertDialog(onDismissRequest = { sports.clearError() },
            title = { Text("Couldn’t switch game") }, text = { Text(sports.error.orEmpty()) },
            confirmButton = { TextButton(onClick = hapticClick { sports.clearError() }) { Text("OK") } })
        if (!pip && chatOpen && chatRoom != null) LiveChatSheet(onDismiss = { chatOpen = false }) { focusComposer ->
            LiveChatRoom(chatRoom, AccountRepository.get(this@PlayerActivity), modifier = Modifier.weight(1f), expanded = true, focusComposer = focusComposer,
                displayTitle = game?.let { "${it.away.abbreviation.ifBlank { it.away.name }} vs ${it.home.abbreviation.ifBlank { it.home.name }}" }) {
                startActivity(Intent(this@PlayerActivity, MainActivity::class.java).putExtra("openAccount", true))
            }
        }
        if (!pip && sourcePicker && media != null) ModalBottomSheet(onDismissRequest = { sourcePicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = catalogMedia != null)) {
            Text(if (catalogMedia == null) "Anikoto sources" else "Player and source", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge)
            androidx.compose.foundation.lazy.LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (catalogMedia != null) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CatalogPlayerMode.entries.forEach { mode ->
                                FilterPill(mode.title, if (catalogFullscreen) mode == CatalogPlayerMode.STREAMIFY else mode == CatalogPlayerMode.ORIGINAL,
                                    { selectPlayerMode(mode); sourcePicker = false })
                            }
                        }
                    }
                }
                val groups = if (catalogMedia == null) listOf(providers) else listOf(
                    CatalogPlayerMode.providers.mapNotNull { id -> providers.firstOrNull { it.id == id } },
                    providers.filterNot { it.id in CatalogPlayerMode.providers })
                groups.forEachIndexed { group, sources ->
                if (catalogMedia != null && sources.isNotEmpty()) item {
                    Text(if (group == 0) "Streamify and original players" else "Original player only", color = Muted, style = MaterialTheme.typography.labelMedium)
                }
                items(sources, key = { it.id }) { item ->
                    Surface(onClick = hapticClick {
                        leaveFullscreen()
                        providerId = item.id
                        if (catalogMedia == null) store.animeServerId = item.id
                        else {
                            if (item.id !in CatalogPlayerMode.providers) playerMode = CatalogPlayerMode.ORIGINAL
                            store.rememberCatalogPlayback(playerMode.name, playerMode.providerPreference, item.id)
                            generation++
                        }
                        sourcePicker = false
                    }, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp), color = Panel) {
                        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.PlayCircleOutline, null, tint = Muted)
                            Text(item.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            if (item.id == (native?.provider ?: provider.id)) Icon(Icons.Rounded.CheckCircle, "Selected source")
                        }
                    }
                }
                }
                items(streams.size) { index ->
                    Surface(onClick = hapticClick {
                        leaveFullscreen()
                        if (sports != null) sports.chooseSource(streams[index]) else sourceIndex = index
                        sourcePicker = false
                    }, modifier = Modifier.fillMaxWidth(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        color = if (streams[index].url == url) MaterialTheme.colorScheme.onSurface.copy(alpha = .10f) else Panel) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Rounded.PlayCircleOutline, null, tint = Muted)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Stream ${index + 1}", style = MaterialTheme.typography.titleSmall)
                                Text(streams[index].label, color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (streams[index].url == url) Icon(Icons.Rounded.Check, "Selected stream")
                        }
                    }
                }
            }
        }
        if (!pip && picker && media != null) PlayerDialog("Choose an episode", { picker = false }) {
            var retry by remember { mutableIntStateOf(0) }
            val seasons by produceState<List<Season>>(emptyList(), media.key, retry) {
                try { value = repo.details(media).seasons } catch (_: Exception) { coroutineContext.ensureActive() }
            }
            val results by key(pickerSeason, retry) {
                produceState<LoadState<List<Episode>>>(LoadState(loading = true)) {
                    value = try { LoadState(data = repo.episodes(media.id, pickerSeason, media.type)) }
                    catch (_: Exception) { coroutineContext.ensureActive(); LoadState(error = "Couldn’t load episodes.") }
                }
            }
            if (seasons.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(seasons) { item -> FilterPill(item.name, item.number == pickerSeason, { pickerSeason = item.number }) }
                }
                Spacer(Modifier.height(10.dp))
            }
            when {
                results.loading -> CircularProgressIndicator(Modifier.size(26.dp), color = Color.White)
                results.data.isNullOrEmpty() -> TextButton(onClick = { retry++ }) {
                    Text("${results.error ?: "No episodes found."} Try again", color = Color.White)
                }
                else -> androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(results.data.orEmpty()) { item ->
                        val available = episodeAvailable(item)
                        SecondaryButton(onClick = {
                            if (available) {
                                season = pickerSeason; episode = item.number; picker = false; leaveFullscreen()
                            }
                        }, enabled = available, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("${item.number}. ${item.title}", Modifier.weight(1f))
                            if (pickerSeason == season && episode == item.number) Icon(Icons.Rounded.Check, "Current episode")
                            else if (!available) Text(item.date)
                        }
                    }
                }
            }
        }
    }
}
