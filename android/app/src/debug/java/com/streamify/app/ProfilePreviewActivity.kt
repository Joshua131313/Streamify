package com.streamify.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.streamify.app.data.*
import com.streamify.app.ui.*

/** Debug-only UI fixture. No app ViewModel, auth instance, account read, or network service. */
class ProfilePreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val light = intent.getBooleanExtra("light", false)
            MaterialTheme(colorScheme = if (light) lightColorScheme() else darkColorScheme()) {
                var state by remember { mutableStateOf(ProfileState(listOf(
                    AppProfile("11f48fb2-85c3-42f1-b690-643d2e361e4b", "Joshua", ProfileAvatar.CRIMSON),
                    AppProfile("6e81d45a-83e2-4436-87f7-ae75ac4b0ec9", "Maya", ProfileAvatar.OCEAN),
                    AppProfile("0b35b9bd-207f-4d31-a2c1-32659c5c224f", "Guest", ProfileAvatar.FOREST)),
                    "11f48fb2-85c3-42f1-b690-643d2e361e4b", null)) }
                var entered by remember { mutableStateOf(false) }
                var tab by remember { mutableStateOf("Home") }
                fun select(id: String) { state = state.copy(activeID = id, requiresSelection = false); entered = true }
                Box(Modifier.fillMaxSize().background(if (light) Color(0xFFF6F7FA) else Color(0xFF0B0D10))) {
                    Column(Modifier.fillMaxSize().statusBarsPadding().padding(24.dp)) {
                        Text("Profile home: ${state.active.name}", style = MaterialTheme.typography.headlineSmall)
                        Button(onClick = hapticClick { state = state.copy(requiresSelection = true) }) { Text("Switch profiles") }
                        repeat(10) { index -> Box(Modifier.fillMaxWidth().height(92.dp).padding(vertical = 5.dp).background(
                            if (light) Color(0xFFE4DDEC) else Color(0xFF312638))) { Text("Feed row ${index + 1}", Modifier.padding(20.dp)) } }
                    }
                    StreamifyBottomBar(tab, Modifier.align(Alignment.BottomCenter), state.active, state.profiles,
                        onProfile = ::select, switchProfiles = { state = state.copy(requiresSelection = true) }) { tab = it }
                    AnimatedVisibility(state.requiresSelection, enter = fadeIn(tween(360)), exit = fadeOut(tween(340))) {
                        ProfileChooserContent(state, isSwitching = entered, cancel = { state = state.copy(requiresSelection = false) }, select = ::select,
                            add = { name, avatar -> state = state.copy(profiles = state.profiles + AppProfile(name = name, avatar = avatar).validated()) },
                            update = { id, name, avatar -> state = state.copy(profiles = state.profiles.map { if (it.id == id) AppProfile(id, name, avatar).validated() else it }) },
                            remove = { id -> val remaining = state.profiles.filterNot { it.id == id }; state = state.copy(profiles = remaining, activeID = state.activeID.takeUnless { it == id } ?: remaining.first().id) })
                    }
                }
            }
        }
    }
}
