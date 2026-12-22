package com.streamify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import com.streamify.app.data.upcomingReleaseLabel
import com.streamify.app.downloads.DownloadButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaActionsSheet(media:Media, dismiss:()->Unit, info:()->Unit, season:Int=1, episode:Int=1, remove:(()->Unit)?=null) {
    ModalBottomSheet(onDismissRequest=dismiss,containerColor=Panel) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=28.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            RemoteImage(media.image(wide = true), media.title, Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(14.dp)), fallbackUrl = media.image())
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(media.title,Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                IconButton(onClick=hapticClick(dismiss)) {Icon(Icons.Rounded.Close,"Close actions")}
            }
            TextButton(onClick=hapticClick {dismiss();info()},modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.onSurface)) {
                Icon(Icons.Rounded.Info,null);Spacer(Modifier.width(16.dp));Text("More info",Modifier.weight(1f))
            }
            val releaseNotice = media.upcomingReleaseLabel()
            if (releaseNotice == null) {
                DownloadButton(media, if (media.type == MediaType.MOVIE) 0 else season.coerceAtLeast(1),
                    if (media.type == MediaType.MOVIE) 0 else episode.coerceAtLeast(1))
            } else {
                Text(releaseNotice, color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            remove?.let { action ->
                TextButton(onClick=hapticClick {dismiss();action()},modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.onSurface)) {
                    Icon(Icons.Rounded.Close,null);Spacer(Modifier.width(16.dp));Text("Remove from row",Modifier.weight(1f))
                }
            }
        }
    }
}
