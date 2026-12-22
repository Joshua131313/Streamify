package com.streamify.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.SportsLiveAlerts

@Composable
fun LiveAlertsSetting(vm:StreamifyViewModel) {
    val context=LocalContext.current
    var enabled by remember(vm.account.uid) {mutableStateOf(vm.store.liveTeamAlerts)}
    fun set(value:Boolean){enabled=value;vm.setLiveTeamAlerts(value);SportsLiveAlerts.sync(context.applicationContext,vm.favorites,value)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->set(granted)}
    PagePanel(Modifier.padding(horizontal=20.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text("Followed teams go live",style=MaterialTheme.typography.titleSmall)
                Text(if(SportsLiveAlerts.configured)"An alert when a followed team starts. Tap it to watch." else "Available after the live-alert service is enabled.",style=MaterialTheme.typography.bodySmall,color=Muted)
            }
            Switch(enabled,onCheckedChange={value->
                if(value&&Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else set(value)
            },enabled=SportsLiveAlerts.configured)
        }
    }
}
