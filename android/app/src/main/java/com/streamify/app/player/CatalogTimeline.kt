package com.streamify.app.player

import android.content.res.ColorStateList
import android.view.TextureView
import android.widget.SeekBar
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import kotlinx.coroutines.delay
import java.util.Locale

internal fun playerTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    return if (seconds >= 3_600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

private const val SEEK_STEPS = 10_000

@Composable
internal fun CatalogTimeline(player: ExoPlayer, scrubbing: Boolean, onScrub: (Boolean) -> Unit) {
    var duration by remember { mutableLongStateOf(0) }
    var position by remember { mutableLongStateOf(0) }
    var preview by remember { mutableLongStateOf(0) }
    val currentScrub by rememberUpdatedState(onScrub)
    LaunchedEffect(player) {
        while (true) {
            duration = player.duration.coerceAtLeast(0)
            position = player.currentPosition.coerceIn(0, duration)
            delay(250)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BoxWithConstraints(Modifier.weight(1f).height(40.dp)) {
            AndroidView(factory = { context ->
                SeekBar(context).apply {
                    contentDescription = "Seek"
                    max = SEEK_STEPS
                    progressTintList = ColorStateList.valueOf(0xFFE50914.toInt())
                    thumbTintList = progressTintList
                    progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        private var dragging = false
                        override fun onStartTrackingTouch(bar: SeekBar) {
                            dragging = true
                            preview = duration * bar.progress / SEEK_STEPS
                            currentScrub(true)
                        }
                        override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                            if (!fromUser) return
                            preview = duration * value / SEEK_STEPS
                            // Keyboard and accessibility adjustments don't receive touch callbacks.
                            if (!dragging) { player.seekTo(preview); currentScrub(false) }
                        }
                        override fun onStopTrackingTouch(bar: SeekBar) {
                            dragging = false
                            position = duration * bar.progress / SEEK_STEPS
                            player.seekTo(position)
                            currentScrub(false)
                        }
                    })
                }
            }, modifier = Modifier.fillMaxWidth().height(40.dp), update = {
                it.isEnabled = duration > 0 && player.isCurrentMediaItemSeekable
                if (!scrubbing && duration > 0) it.progress = (position * SEEK_STEPS / duration).toInt()
            })
            if (scrubbing && duration > 0) {
                val width = minOf(maxWidth, 152.dp)
                val x = ((maxWidth - 32.dp) * (preview.toFloat() / duration) + 16.dp - width / 2).coerceIn(0.dp, maxWidth - width)
                // An offset keeps the preview floating without moving the timeline under the finger.
                Box(Modifier.wrapContentHeight(Alignment.Bottom, unbounded = true).offset(x, (-36).dp)
                    .width(width).aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp)).background(Color.Black)
                    .border(1.dp, Color.White.copy(.5f), RoundedCornerShape(8.dp))) {
                    player.currentMediaItem?.let { ScrubVideo(it, preview) }
                    Text(playerTime(preview), Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(.7f))
                        .padding(horizontal = 8.dp, vertical = 2.dp), color = Color.White, fontSize = 12.sp)
                }
            }
        }
        Text(playerTime(duration - if (scrubbing) preview else position), color = Color.White, fontSize = 12.sp,
            textAlign = TextAlign.End, modifier = Modifier.width(85.dp))
    }
}

/** Only exists while dragging. Use the lowest rendition and never move the main decoder until release. */
@OptIn(UnstableApi::class)
@Composable
private fun ScrubVideo(item: MediaItem, position: Long) {
    var preview by remember { mutableStateOf<ExoPlayer?>(null) }
    AndroidView(factory = { context ->
        TextureView(context).apply {
            preview = ExoPlayer.Builder(context).build().also { player ->
                player.volume = 0f
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .setForceLowestBitrate(true).build()
                player.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                player.setVideoTextureView(this)
                player.setMediaItem(item.buildUpon().setSubtitleConfigurations(emptyList()).build(), position)
                player.prepare()
            }
        }
    }, modifier = Modifier.fillMaxSize(), onRelease = {
        preview?.clearVideoTextureView(it)
        preview?.release()
        preview = null
    })
    val target by rememberUpdatedState(position)
    LaunchedEffect(preview) {
        val decoder = preview ?: return@LaunchedEffect
        var previous = target
        while (true) {
            delay(150)
            if (target != previous) { previous = target; decoder.seekTo(target) }
        }
    }
}
