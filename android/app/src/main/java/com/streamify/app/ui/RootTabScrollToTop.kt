package com.streamify.app.ui

import androidx.compose.runtime.*
import com.streamify.app.StreamifyViewModel

@Composable
internal fun RootTabScrollToTop(vm: StreamifyViewModel, scroll: suspend () -> Unit) {
    var handled by remember { mutableIntStateOf(vm.rootScrollRequest) }
    LaunchedEffect(vm.rootScrollRequest) {
        if (handled != vm.rootScrollRequest) {
            handled = vm.rootScrollRequest
            scroll()
        }
    }
}
