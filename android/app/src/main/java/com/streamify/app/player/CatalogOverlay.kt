package com.streamify.app.player

import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.streamify.app.R
import com.streamify.app.downloads.EpisodeAutoplayState
import com.streamify.app.downloads.HoldUnlockView
import com.streamify.app.downloads.SkipControl
import com.streamify.app.ui.openCastToTv
import kotlinx.coroutines.delay

internal data class CatalogControls(
    val title: String, val source: String, val episode: String?,
    val panelOpen: Boolean, val nextEnabled: Boolean, val hasNext: Boolean,
    val autoplay: EpisodeAutoplayState,
    val onClose: () -> Unit, val onPip: () -> Unit, val onFill: (Boolean) -> Unit,
    val onSources: () -> Unit, val onEpisodes: () -> Unit, val onNext: () -> Unit,
    val segments: EpisodeSegments? = null,
)

/** The movie/series equivalent of the downloaded player. Media3 only owns decoding and subtitles. */
@Composable
internal fun CatalogOverlay(player: ExoPlayer, controls: CatalogControls, foreground: Boolean,
                            rendered: Boolean, fill: Boolean, onVisibility: (Boolean) -> Unit) {
    val activity = LocalActivity.current ?: return
    var visible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var holding by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    var scrubbing by remember { mutableStateOf(false) }
    var offerVisible by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf(PlaybackDisplay(player)) }
    val current by rememberUpdatedState(controls)

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                state = PlaybackDisplay(player)
                if (!locked && (!player.playWhenReady || state.ended)) visible = true
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val blocked = panel != null || controls.panelOpen || !foreground
    LaunchedEffect(visible, interaction, locked, holding, state.playing, blocked, scrubbing) {
        if (visible && !holding && !blocked && !scrubbing && (locked || state.playing)) {
            delay(3_000)
            visible = false
        }
    }
    val show = foreground && visible && !locked
    val captions = remember(player) { CatalogCaptions() }
    LocalCaptionText(player, captions, show)
    SideEffect { onVisibility(show) }
    BackHandler(enabled = locked) { visible = true; interaction++ }
    fun skip(delta: Int) {
        interaction++
        if (player.isCurrentMediaItemSeekable) {
            player.seekTo((player.currentPosition + delta * 1_000L).coerceIn(0, player.duration.coerceAtLeast(0)))
        }
    }
    if (!foreground) {
        LaunchedEffect(Unit) { panel = null; scrubbing = false; visible = true }
        return
    }

    // Align to the video, not the asymmetric safe-area rectangle in landscape.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrow = maxWidth < 500.dp
        val viewportHeight = maxHeight
        val short = viewportHeight < 350.dp
        val actionSpace = maxWidth.value / LocalDensity.current.fontScale
        val shortLabels = actionSpace < if (controls.episode == null) 450 else 690
        val compactActions = actionSpace < if (controls.episode == null) 330 else 490
        Box(Modifier.fillMaxSize()
            .pointerInput(locked) {
                if (locked) {
                    detectTapGestures(onTap = { visible = !visible; interaction++ })
                    return@pointerInput
                }
                detectTapGestures(onPress = {
                    // Don't spend the last part of a countdown waiting for a potential double tap.
                    if (offerVisible && tryAwaitRelease()) current.autoplay.cancelAutomaticPlayback()
                }, onTap = {
                    if (offerVisible) {
                        current.autoplay.cancelAutomaticPlayback()
                        visible = true
                    } else visible = !visible
                    interaction++
                }, onDoubleTap = { point ->
                    visible = true
                    skip(if (point.x < size.width / 2f) -10 else 10)
                })
            }
            .pointerInput(locked) {
                if (!locked) detectTransformGestures { _, _, scale, _ ->
                    if (scale > 1.015f || scale < .985f) { current.onFill(scale > 1f); interaction++ }
                }
            })
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            if (!locked) androidx.compose.animation.AnimatedVisibility(show, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.75f), Color.Transparent)))
                        .padding(horizontal = if (narrow) 4.dp else 16.dp, vertical = if (short) 2.dp else 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = controls.onClose) { Icon(painterResource(R.drawable.player_close), "Close player") }
                        if (!narrow) Image(painterResource(R.drawable.streamify_logo), "Streamify", Modifier.padding(horizontal = 8.dp).size(34.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                            Text(controls.title, color = Color.White, fontSize = 16.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            controls.episode?.let { Text(it, color = Color.White.copy(.78f), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        IconButton(onClick = controls.onSources) { Icon(Icons.Rounded.VideoSettings, "Player and source", Modifier.size(22.dp)) }
                        IconButton(onClick = { interaction++; controls.onFill(!fill) }) {
                            Icon(if (fill) Icons.Rounded.ZoomInMap else Icons.Rounded.ZoomOutMap, if (fill) "Fit screen" else "Fill screen", Modifier.size(22.dp))
                        }
                        IconButton(onClick = { openCastToTv(activity) }) { Icon(painterResource(R.drawable.player_cast), "Cast to TV") }
                        IconButton(onClick = { locked = true; visible = false }) { Icon(painterResource(R.drawable.player_lock), "Lock screen") }
                        if (activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                            IconButton(onClick = controls.onPip) { Icon(painterResource(R.drawable.player_pip), "Picture-in-picture") }
                        }
                    }
                    if (rendered && !scrubbing) {
                        Row(Modifier.align(Alignment.Center).offset(y = if (short) (-14).dp else 0.dp)
                            .padding(horizontal = 58.dp).widthIn(max = 360.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically) {
                            SkipButton(false, Modifier.weight(1f), ::skip)
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                if (state.buffering && state.wantsPlay) CircularProgressIndicator(Modifier.size(34.dp), Color.White, strokeWidth = 2.dp)
                                IconButton(onClick = {
                                    interaction++
                                    if (state.wantsPlay) player.pause() else player.playOrRestart()
                                }, modifier = Modifier.size(64.dp)) {
                                    Icon(painterResource(if (state.wantsPlay) R.drawable.pip_pause else R.drawable.pip_play),
                                        if (state.wantsPlay) "Pause" else "Play", Modifier.size(if (state.buffering) 24.dp else 40.dp))
                                }
                            }
                            SkipButton(true, Modifier.weight(1f), ::skip)
                        }
                        if (viewportHeight >= 275.dp) {
                            val length = (viewportHeight - 203.dp).coerceIn(60.dp, 114.dp)
                            val side = Modifier.offset(y = if (short) (-15).dp else (-7).dp).padding(horizontal = if (narrow) 4.dp else 16.dp)
                            SideControl(activity, true, side.align(Alignment.CenterStart), length) { holding = it; interaction++ }
                            SideControl(activity, false, side.align(Alignment.CenterEnd), length) { holding = it; interaction++ }
                        }
                    }
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.82f))))
                        .padding(start = 24.dp, end = 24.dp, top = if (short) 0.dp else 12.dp, bottom = if (short) 2.dp else 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        CatalogTimeline(player, scrubbing, onScrub = { scrubbing = it; interaction++ })
                        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            PlayerAction("Speed", if (shortLabels) speedLabel(state.speed) else "Speed (${speedLabel(state.speed)})",
                                compactActions, { Icon(Icons.Rounded.Speed, null) }) { panel = PlayerPanel.SPEED }
                            PlayerAction("Audio & Subtitles", "Audio & Subtitles", compactActions,
                                { Icon(Icons.Rounded.Subtitles, null) }) { panel = PlayerPanel.TRACKS }
                            PlayerAction("Quality", if (shortLabels) state.quality else "Quality · ${state.quality}",
                                compactActions, { Icon(Icons.Rounded.HighQuality, null) }) { panel = PlayerPanel.QUALITY }
                            if (controls.episode != null) {
                                PlayerAction("Episodes", "Episodes", compactActions, { Icon(painterResource(R.drawable.player_episodes), null) }, showIcon = true, action = controls.onEpisodes)
                                PlayerAction("Next episode", if (shortLabels) "Next" else "Next Episode", compactActions, { Icon(painterResource(R.drawable.player_next_episode), null) },
                                    showIcon = true, enabled = controls.nextEnabled, action = controls.onNext)
                            }
                        }
                    }
                }
            }
            if (locked && visible) {
                Box(Modifier.fillMaxSize().background(Color(0x55000000)))
                AndroidView(factory = { HoldUnlockView(it, { holding = true }, { holding = false; interaction++ },
                    { locked = false; holding = false; visible = true; interaction++ }) },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp).size(140.dp, 100.dp))
            }
            if (!rendered) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 2.dp)
                Text("Loading ${controls.source}…", color = Color.White)
            }
            if (controls.episode != null) {
                // Clear the volume slider and timeline even with the transport visible.
                val end = if (show && viewportHeight >= 275.dp) 72.dp else 22.dp
                val bottom = when { !show -> 24.dp; short -> 94.dp; else -> 108.dp }
                EpisodePrompts(player, controls, rendered && !blocked && !locked && !scrubbing, state,
                    Modifier.align(Alignment.BottomEnd).padding(end = end, bottom = bottom)) { offerVisible = it }
            }
        }
    }
    panel?.let { CatalogSettings(it, player, state, captions) { panel = null; interaction++ } }
}

@Composable
private fun SkipButton(forward: Boolean, modifier: Modifier, skip: (Int) -> Unit) {
    val latest by rememberUpdatedState(skip)
    AndroidView(factory = { SkipControl(it, forward) { delta -> latest(delta) } }, modifier = modifier.height(64.dp))
}

@Composable
private fun PlayerAction(description: String, label: String, compact: Boolean, icon: @Composable () -> Unit,
                         showIcon: Boolean = false, enabled: Boolean = true, action: () -> Unit) {
    TextButton(onClick = action, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
        colors = ButtonDefaults.textButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(.5f)),
        contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 14.dp)) {
        if (compact || showIcon) icon()
        if (!compact) {
            if (showIcon) Spacer(Modifier.width(6.dp))
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Normal, maxLines = 1)
        }
    }
}

@Composable
private fun SideControl(activity: Activity, brightness: Boolean, modifier: Modifier, length: Dp, onTouch: (Boolean) -> Unit) {
    val audio = remember { activity.getSystemService(AudioManager::class.java) }
    val stream = AudioManager.STREAM_MUSIC
    val maximum = remember { if (brightness) 100 else audio.getStreamMaxVolume(stream).coerceAtLeast(1) }
    fun read() = if (brightness) activity.window.attributes.screenBrightness.takeIf { it >= 0 }
        ?: (Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
        else audio.getStreamVolume(stream) / maximum.toFloat()
    var level by remember { mutableFloatStateOf(read()) }
    LaunchedEffect(brightness) {
        if (!brightness) while (true) { delay(500); level = read() }
    }
    fun setLevel(value: Float) {
        level = value.coerceIn(0f, 1f)
        if (brightness) activity.window.attributes = activity.window.attributes.apply { screenBrightness = level.coerceAtLeast(.02f) }
        else if (!audio.isVolumeFixed) audio.setStreamVolume(stream, (level * maximum + .5f).toInt(), 0)
    }
    Column(modifier.width(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(48.dp, 28.dp), contentAlignment = Alignment.TopCenter) {
            if (brightness) Text("☼", Modifier.offset(y = (-7).dp), color = Color.White, fontSize = 22.sp, lineHeight = 23.sp)
            else Icon(if (level == 0f) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                null, Modifier.offset(y = (-3).dp).size(22.dp))
        }
        Canvas(Modifier.size(48.dp, length).progressSemantics(level).semantics {
            contentDescription = if (brightness) "Player brightness" else "Player volume"
            setProgress { value -> setLevel(value); onTouch(false); true }
        }.pointerInput(maximum) {
            awaitEachGesture {
                val down = awaitFirstDown()
                onTouch(true)
                try {
                    setLevel(1f - down.position.y / size.height)
                    down.consume()
                    while (true) {
                        val move = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!move.pressed) break
                        setLevel(1f - move.position.y / size.height)
                        move.consume()
                    }
                } finally { onTouch(false) }
            }
        }) {
            val start = Offset(center.x, size.height)
            drawLine(Color.White.copy(.33f), start, Offset(center.x, 0f), 5.dp.toPx(), StrokeCap.Round)
            if (level > 0f) drawLine(Color.White, start, Offset(center.x, size.height * (1f - level)), 5.dp.toPx(), StrokeCap.Round)
        }
    }
}
