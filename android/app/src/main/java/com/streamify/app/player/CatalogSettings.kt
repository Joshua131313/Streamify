package com.streamify.app.player

import android.content.res.ColorStateList
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.SeekBar
import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.streamify.app.R
import java.util.Locale

internal enum class PlayerPanel(val title: String) { SPEED("Speed"), QUALITY("Quality"), TRACKS("Audio & Subtitles") }

internal fun speedLabel(rate: Float) = rate.toString().removeSuffix(".0") + "×"

internal data class PlaybackDisplay(
    val playing: Boolean, val wantsPlay: Boolean, val ended: Boolean, val buffering: Boolean,
    val speed: Float, val tracks: Tracks, val quality: String,
) {
    @OptIn(UnstableApi::class)
    constructor(player: Player) : this(player.isPlaying, player.playWhenReady && player.playbackState != Player.STATE_ENDED,
        player.playbackState == Player.STATE_ENDED, player.playbackState == Player.STATE_BUFFERING,
        player.playbackParameters.speed, player.currentTracks,
        player.trackSelectionParameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
            ?.let { choice -> choice.trackIndices.firstOrNull()?.let { choice.mediaTrackGroup.getFormat(it).height } }
            ?.takeIf { it > 0 }?.let { "${it}p" } ?: "Auto")
}

private data class Choice(val group: Tracks.Group, val index: Int) {
    val format get() = group.getTrackFormat(index)
    val selected get() = group.isTrackSelected(index)
    fun label(fallback: String): String = format.label?.takeIf { it.isNotBlank() }
        ?: format.language?.takeUnless { it.isBlank() || it == "und" }?.let { Locale.forLanguageTag(it).displayName } ?: fallback
}

private fun Tracks.choices(type: Int) = groups.filter { it.type == type }.flatMap { group ->
    (0 until group.length).filter(group::isTrackSupported).map { Choice(group, it) }
}

@Composable
@OptIn(UnstableApi::class)
internal fun CatalogSettings(panel: PlayerPanel, player: Player, state: PlaybackDisplay,
                            captions: CatalogCaptions, close: () -> Unit) {
    fun select(type: Int, choice: Choice?) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type)
            .setTrackTypeDisabled(type, choice == null && type == C.TRACK_TYPE_TEXT)
            .apply { if (choice != null) setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, choice.index)) }
            .build()
        if (type == C.TRACK_TYPE_TEXT) captions.enabled = false
    }
    when (panel) {
        PlayerPanel.SPEED -> PlaybackSheet(bottom = true, close) {
            SpeedOptions(state.speed) { player.setPlaybackSpeed(it); close() }
        }
        PlayerPanel.QUALITY -> PlayerDialog(panel.title, close) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ChoiceRow("Auto", state.quality == "Auto") { select(C.TRACK_TYPE_VIDEO, null); close() }
                val levels = state.tracks.choices(C.TRACK_TYPE_VIDEO).filter { it.format.height > 0 }
                    .sortedByDescending { it.format.bitrate }.distinctBy { it.format.height }.sortedByDescending { it.format.height }
                levels.forEach { level ->
                    val label = "${level.format.height}p"
                    ChoiceRow(label, state.quality == label) { select(C.TRACK_TYPE_VIDEO, level); close() }
                }
                if (levels.isEmpty()) Text("No other qualities available", color = Color.LightGray)
            }
        }
        PlayerPanel.TRACKS -> PlaybackSheet(bottom = false, close) {
            fun useImported() {
                select(C.TRACK_TYPE_TEXT, null)
                captions.enabled = true
            }
            val chooseFile = rememberSubtitleImport(player, captions) { useImported(); close() }
            Row(Modifier.fillMaxWidth()) {
                val audio = state.tracks.choices(C.TRACK_TYPE_AUDIO)
                val subtitles = state.tracks.choices(C.TRACK_TYPE_TEXT)
                TrackColumn("Audio") {
                    audio.forEachIndexed { index, item ->
                        ChoiceRow(item.label("Audio ${index + 1}"), item.selected) { select(C.TRACK_TYPE_AUDIO, item) }
                    }
                    if (audio.isEmpty()) EmptyRow("No alternate audio tracks")
                }
                TrackColumn("Subtitles") {
                    ChoiceRow("Off", !captions.enabled && subtitles.none { it.selected }) { select(C.TRACK_TYPE_TEXT, null) }
                    if (captions.cues.isNotEmpty()) ChoiceRow("Imported subtitles", captions.enabled) { useImported() }
                    ChoiceRow("Import subtitle file", false, chooseFile)
                    subtitles.forEachIndexed { index, item ->
                        ChoiceRow(item.label("Track ${index + 1}"), !captions.enabled && item.selected) { select(C.TRACK_TYPE_TEXT, item) }
                    }
                    if (subtitles.isEmpty()) EmptyRow("No embedded subtitles")
                }
            }
        }
    }
}

@Composable
private fun RowScope.TrackColumn(label: String, body: @Composable () -> Unit) {
    Column(Modifier.weight(1f).padding(horizontal = 32.dp)) {
        Text(label, Modifier.padding(bottom = 16.dp).semantics { heading() },
            color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.verticalScroll(rememberScrollState())) { body() }
    }
}

@Composable
private fun EmptyRow(label: String) {
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
        Text(label, color = Color.White, fontSize = 14.sp)
    }
}

/** The same position, header, and scrub-to-select interaction as downloaded playback. */
@Composable
private fun PlaybackSheet(bottom: Boolean, close: () -> Unit, body: @Composable () -> Unit) {
    PlayerWindow(close, bottom) {
        val size = if (bottom) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()
        Surface(modifier = size, color = Color(0xFF1C1C1C)) {
            Column(Modifier.padding(horizontal = 28.dp).padding(top = 12.dp, bottom = 20.dp)) {
                IconButton(onClick = close, modifier = Modifier.align(Alignment.End)) {
                    Icon(painterResource(R.drawable.player_close), "Close playback settings", tint = Color.White)
                }
                body()
            }
        }
    }
}

@Composable
private fun SpeedOptions(speed: Float, chooseRate: (Float) -> Unit) {
    val rates = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    var selected by remember(speed) { mutableIntStateOf(rates.indexOf(speed).coerceAtLeast(0)) }
    val choose by rememberUpdatedState(chooseRate)
    Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
        Text("Playback speed", color = Color.White, fontSize = 14.sp)
    }
    AndroidView(factory = { context ->
        SeekBar(context).apply {
            contentDescription = "Playback speed"
            max = rates.lastIndex
            progressTintList = ColorStateList.valueOf(android.graphics.Color.WHITE)
            thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var dragging = false
                override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    selected = value
                    if (!dragging) choose(rates[value])
                }
                override fun onStopTrackingTouch(bar: SeekBar) {
                    dragging = false
                    choose(rates[bar.progress])
                }
            })
        }
    }, modifier = Modifier.fillMaxWidth().height(40.dp), update = { if (!it.isPressed) it.progress = selected })
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minWidth = 64.dp * LocalDensity.current.fontScale
        val row = if (maxWidth < minWidth * rates.size) Modifier.horizontalScroll(rememberScrollState()).width(minWidth * rates.size)
            else Modifier.fillMaxWidth()
        Row(row) {
            rates.forEachIndexed { index, rate ->
                Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable { chooseRate(rate) },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    if (index == selected) Icon(Icons.Rounded.Check, "Selected", Modifier.size(16.dp), tint = Color.White)
                    Text(speedLabel(rate), color = Color.White, fontSize = 14.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun PlayerWindow(close: () -> Unit, bottom: Boolean = false, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false
    )) {
        // A floating dialog normally centers in the remaining space beside the camera
        // cutout. Match the player's edge-to-edge window so it centers over the video.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(window) {
            window?.setGravity(if (bottom) Gravity.BOTTOM else Gravity.CENTER)
            if (window != null && Build.VERSION.SDK_INT >= 28) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        content()
    }
}

@Composable
internal fun PlayerDialog(title: String, close: () -> Unit, body: @Composable () -> Unit) {
    PlayerWindow(close) {
        Surface(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).widthIn(max = 580.dp)
            .heightIn(max = 440.dp).fillMaxWidth(), color = Color(0xFF1C1C20), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 22.dp).padding(top = 8.dp, bottom = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text("Done", color = Color.White) }
                }
                HorizontalDivider(Modifier.padding(bottom = 14.dp), color = Color.White.copy(.15f))
                body()
            }
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = action), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Color.White, fontSize = 14.sp)
        if (selected) Icon(Icons.Rounded.Check, "Selected", tint = Color.White)
    }
}
