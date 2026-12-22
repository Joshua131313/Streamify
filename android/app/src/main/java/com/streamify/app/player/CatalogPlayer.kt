package com.streamify.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import com.streamify.app.data.request
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.net.URI

internal enum class CatalogPlayerMode(val title: String, val providerPreference: String) {
    STREAMIFY("Streamify player", "provider.streamify"), ORIGINAL("Original player", "provider.original");

    fun launchProvider(requested: String?, savedSource: String?, profileDefault: String): String {
        // Watch passes the profile default. A different explicit request (e.g. continuing
        // on a provider) wins, followed by an in-player source or explicit Settings choice.
        requested?.takeIf { it.isNotBlank() && it != profileDefault }?.let { return it }
        savedSource?.takeIf { it.isNotBlank() }?.let { return it }
        // Older profiles use StreamEx as their implicit default.
        return if (this == STREAMIFY && profileDefault == "streamex") "framex" else profileDefault
    }

    fun candidates(provider: String) = if (this == STREAMIFY) providers.dropWhile { it != provider } else emptyList()

    fun providerWhenSwitching(current: String, remembered: String?, lastNative: String?): String {
        if (this == ORIGINAL) return remembered ?: current
        return remembered?.takeIf { it in providers }
            ?: current.takeIf { it in providers }
            ?: lastNative?.takeIf { it in providers }
            ?: "framex"
    }

    companion object {
        val providers = listOf("framex", "streamex")
        fun saved(value: String?) = entries.firstOrNull { it.name == value } ?: STREAMIFY
    }
}

internal sealed interface CatalogRoute {
    data object Original : CatalogRoute
    data class Native(val provider: String, val index: Int, val url: String, val mime: String,
                      val subtitles: List<MediaItem.SubtitleConfiguration>) : CatalogRoute
}

private val catalogOrigin = URI("https://streamify.watch")
private val signedQuery = Regex("token=[A-Za-z0-9._~%+-]+")

private fun catalogMediaUrl(value: String): URI? = value.takeIf { it.length <= 32_768 }
    ?.let { runCatching { catalogOrigin.resolve(it) }.getOrNull() }?.takeIf {
    it.scheme == "https" && it.host == catalogOrigin.host && it.port == -1 && it.userInfo == null &&
        it.fragment == null && it.rawPath == "/api/player/media" && it.rawQuery?.matches(signedQuery) == true
}

internal fun catalogRequestUrl(media: Media, season: Int, episode: Int, provider: String): String? {
    if (media.id <= 0 || provider !in CatalogPlayerMode.providers) return null
    val endpoint = "$catalogOrigin/api/player/source?id=${media.id}&kind=${media.type.path}&provider=$provider"
    return when (media.type) {
        MediaType.MOVIE -> endpoint
        MediaType.TV -> if (season > 0 && episode > 0) "$endpoint&season=$season&episode=$episode" else null
        MediaType.ANIME -> null
    }
}

internal data class CatalogSubtitle(val url: String, val label: String, val language: String, val forced: Boolean, val default: Boolean)
internal data class CatalogSource(val url: String, val mime: String, val subtitles: List<CatalogSubtitle>)

private val languageTag = Regex("[a-z]{2,3}(?:-[a-z0-9]{2,8}){0,2}", RegexOption.IGNORE_CASE)

/** Only accept the production, same-origin, signed media contract. Bad captions needn't suppress video. */
internal fun parseCatalogSource(result: JSONObject, provider: String, now: Long): CatalogSource? {
    if (provider !in CatalogPlayerMode.providers || result.opt("provider") != provider ||
        result.opt("label") !is String || result.has("transport")) return null
    if (result.has("expiresAt")) {
        val expiry = (result.opt("expiresAt") as? Number)?.toDouble() ?: return null
        if (!expiry.isFinite() || expiry <= now) return null
    }
    val url = catalogMediaUrl(result.optString("url")) ?: return null
    val mime = when (result.optString("type")) {
        "hls" -> MimeTypes.APPLICATION_M3U8
        "mp4" -> MimeTypes.VIDEO_MP4
        else -> return null
    }
    val tracks = result.optJSONArray("subtitles")
    val subtitles = (0 until (tracks?.length() ?: 0).coerceAtMost(64)).mapNotNull { trackIndex ->
        val track = tracks?.optJSONObject(trackIndex) ?: return@mapNotNull null
        val trackUrl = catalogMediaUrl(track.optString("url")) ?: return@mapNotNull null
        val language = track.opt("language") as? String ?: return@mapNotNull null
        val label = track.opt("label") as? String ?: return@mapNotNull null
        if (!language.matches(languageTag) || label.length > 160 || label.any { it.isISOControl() }) return@mapNotNull null
        val forced = track.opt("forced") == true
        CatalogSubtitle(trackUrl.toString(), label.ifBlank { language }, language.lowercase(), forced, !forced && track.opt("default") == true)
    }.distinctBy { it.url }.take(32)
    return CatalogSource(url.toString(), mime, subtitles)
}

internal suspend fun resolveCatalogStream(media: Media, season: Int, episode: Int, provider: String, index: Int): CatalogRoute.Native? {
    val endpoint = catalogRequestUrl(media, season, episode, provider) ?: return null
    // Cold source discovery can use up to 55 seconds on the Worker.
    val result = JSONObject(request(endpoint, maximumBytes = 262_144, readTimeoutMs = 60_000))
    val source = parseCatalogSource(result, provider, System.currentTimeMillis()) ?: return null
    val subtitles = source.subtitles.map { track ->
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.url)).setMimeType(MimeTypes.TEXT_VTT)
            .setLabel(track.label).setLanguage(track.language)
            .setSelectionFlags(when { track.forced -> C.SELECTION_FLAG_FORCED; track.default -> C.SELECTION_FLAG_DEFAULT; else -> 0 })
            .build()
    }
    return CatalogRoute.Native(provider, index, source.url, source.mime, subtitles)
}

@OptIn(UnstableApi::class)
@Composable
internal fun CatalogVideo(
    source: CatalogRoute.Native, lifecycle: Lifecycle, retainPlayback: () -> Boolean, resumeSeconds: Double,
    modifier: Modifier = Modifier, fill: Boolean, useControls: Boolean, controls: CatalogControls,
    onStarted: () -> Unit, onFailure: () -> Unit, onPlaying: (Boolean) -> Unit,
    onCommand: (((Boolean) -> Unit)?) -> Unit, onProgress: (Double, Double, Boolean, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val started by rememberUpdatedState(onStarted)
    val failure by rememberUpdatedState(onFailure)
    val playing by rememberUpdatedState(onPlaying)
    val command by rememberUpdatedState(onCommand)
    val progress by rememberUpdatedState(onProgress)
    val preserve by rememberUpdatedState(retainPlayback)
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var rendered by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(true) }
    var keepAwake by remember { mutableStateOf(true) }

    fun failOnce() {
        if (!failed) { failed = true; failure() }
    }

    fun checkpoint(active: ExoPlayer, force: Boolean = false) {
        val duration = active.duration
        if (!rendered || duration == C.TIME_UNSET || duration <= 0) return
        val ended = active.playbackState == Player.STATE_ENDED
        val position = if (ended) duration else active.currentPosition
        progress(position / 1000.0, duration / 1000.0, force, ended)
    }

    DisposableEffect(source, lifecycle) {
        val session = ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000).build()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                keepAwake = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            }
            override fun onRenderedFirstFrame() {
                if (!rendered && !failed) { rendered = true; started() }
            }
            override fun onPlayerError(error: PlaybackException) {
                checkpoint(session, force = true)
                failOnce()
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) checkpoint(session, force = true)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing(isPlaying)
                if (!isPlaying) checkpoint(session, force = true)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) checkpoint(session, force = true)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) checkpoint(session, force = true)
            if (event == Lifecycle.Event.ON_STOP && !preserve()) session.pause()
        }
        lifecycle.addObserver(observer)
        command { play -> if (play) session.playOrRestart() else session.pause() }
        session.addListener(listener)
        val item = MediaItem.Builder().setUri(source.url).setMimeType(source.mime)
            .setSubtitleConfigurations(source.subtitles).build()
        session.setMediaItem(item, (resumeSeconds * 1000).toLong())
        session.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        session.prepare()
        player = session
        onDispose {
            checkpoint(session, force = true)
            lifecycle.removeObserver(observer)
            command(null)
            playing(false)
            session.removeListener(listener)
            session.release()
        }
    }
    LaunchedEffect(rendered, lifecycle) {
        if (!rendered) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(12_000)
            if (!rendered) failOnce()
        }
    }
    LaunchedEffect(player) {
        val active = player ?: return@LaunchedEffect
        while (true) {
            delay(1_000)
            if (active.isPlaying) checkpoint(active)
        }
    }
    Box(modifier.background(Color.Black)) {
        AndroidView(factory = { PlayerView(it).apply {
            useController = false
            contentDescription = "Streamify video surface"
        } }, modifier = Modifier.fillMaxSize(), update = { view ->
            view.player = player
            view.keepScreenOn = keepAwake
            view.resizeMode = if (fill && useControls) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            view.subtitleView?.setBottomPaddingFraction(if (chromeVisible && useControls) .26f else .08f)
        }, onRelease = { it.player = null })
        player?.let { active ->
            CatalogOverlay(active, controls, useControls, rendered, fill) { chromeVisible = it }
        }
    }
}

internal fun Player.playOrRestart() {
    if (playbackState == Player.STATE_ENDED) seekToDefaultPosition()
    play()
}
