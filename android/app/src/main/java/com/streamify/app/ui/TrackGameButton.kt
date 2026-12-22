package com.streamify.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.data.*

@Composable
internal fun TrackGameButton(game:Game) {
    val context=LocalContext.current
    val tracked by SportsGameTracking.tracked.collectAsState()
    val selected=game.key in tracked
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){allowed->if(allowed)SportsGameTracking.toggle(context,game)}
    OutlinedButton(onClick=hapticClick {
        if(!selected&&Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        else SportsGameTracking.toggle(context,game)
    },modifier=Modifier.height(36.dp).excludeSportsDaySwipe().semantics {contentDescription=if(selected)"Stop tracking game" else "Track game on Lock Screen"},
        shape=RoundedCornerShape(10.dp),contentPadding=PaddingValues(horizontal=12.dp),
        border=BorderStroke(1.dp,MaterialTheme.colorScheme.onSurface.copy(alpha=.12f)),
        colors=ButtonDefaults.outlinedButtonColors(containerColor=MaterialTheme.colorScheme.onSurface.copy(alpha=.06f),contentColor=MaterialTheme.colorScheme.onSurface)) {
        Icon(Icons.Rounded.PushPin,null,Modifier.size(13.dp));Spacer(Modifier.width(5.dp));Text(if(selected)"Tracking" else "Track game",fontSize=12.sp)
    }
}
