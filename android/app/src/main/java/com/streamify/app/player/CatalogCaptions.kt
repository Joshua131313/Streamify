package com.streamify.app.player

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.streamify.app.downloads.OfflineSubtitles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local files stay in memory for this playback session, separate from downloaded titles. */
internal class CatalogCaptions {
    var cues by mutableStateOf(emptyList<OfflineSubtitles.Cue>())
    var enabled by mutableStateOf(false)
}

@Composable
internal fun rememberSubtitleImport(player: Player, captions: CatalogCaptions, onImported: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var resume by remember { mutableStateOf(false) }
    val complete by rememberUpdatedState(onImported)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (resume) player.play()
        if (uri != null) scope.launch {
            try {
                captions.cues = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use(OfflineSubtitles::read)
                        ?: error("Could not open subtitle file.")
                    OfflineSubtitles.parse(bytes.toString(Charsets.UTF_8))
                }
                complete()
            } catch (_: Exception) {
                coroutineContext.ensureActive()
                Toast.makeText(context, "Choose a UTF-8 SRT or VTT file up to 2 MB.", Toast.LENGTH_LONG).show()
            }
        }
    }
    return {
        // Pause before opening Documents so Android doesn't send playback into PiP.
        resume = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        player.pause()
        try {
            picker.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            if (resume) player.play()
            Toast.makeText(context, "No file picker available.", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun LocalCaptionText(player: Player, captions: CatalogCaptions, controlsVisible: Boolean) {
    if (!captions.enabled) return
    var text by remember { mutableStateOf("") }
    LaunchedEffect(player, captions.cues) {
        while (true) {
            text = OfflineSubtitles.at(captions.cues, player.currentPosition)
            delay(150)
        }
    }
    if (text.isNotBlank()) BoxWithConstraints(Modifier.fillMaxSize()) {
        val inset = if (controlsVisible) 108.dp else maxHeight * .08f
        Text(text, Modifier.align(Alignment.BottomCenter).padding(horizontal = 28.dp).padding(bottom = inset)
            .background(Color.Black.copy(.75f)).padding(horizontal = 8.dp, vertical = 2.dp),
            color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center)
    }
}
