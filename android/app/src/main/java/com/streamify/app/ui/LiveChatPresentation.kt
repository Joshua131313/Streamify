package com.streamify.app.ui

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/** The dialog owns keyboard insets; its thread receives only the remaining height. */
@Composable
internal fun LiveChatDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    // Let Compose measure the real window, not the display metrics used by its
    // legacy non-default-width dialog path. The window itself is full width.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = true, dismissOnBackPress = false)) {
        val view = LocalView.current
        DisposableEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window
            val previousMode = window?.attributes?.softInputMode
            // Resize only this dialog, leaving the underlying player untouched.
            // The dialog decor fits system/IME insets; do not pad them twice below.
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            view.requestApplyInsets()
            onDispose { if (previousMode != null) window.setSoftInputMode(previousMode) }
        }
        ChatKeyboardBackHandler(onDismiss)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val compact = maxHeight < 240.dp
                Column(Modifier.fillMaxSize()) {
                    ChatPresentationHeader(title, onDismiss, compact)
                    content()
                }
            }
        }
    }
}

/** A partial sheet would lay out the composer below the visible part of the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveChatSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.(focusComposer: Boolean) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false)) {
        ChatKeyboardBackHandler(onDismiss)
        BoxWithConstraints(Modifier.fillMaxHeight().statusBarsPadding().imePadding().padding(bottom = 8.dp)) {
            val compact = maxHeight < 240.dp
            Column(Modifier.fillMaxSize()) {
                ChatPresentationHeader("Game chat", onDismiss, compact)
                // Request the keyboard only after the sheet has reached its visible anchor.
                content(sheet.currentValue == SheetValue.Expanded)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatKeyboardBackHandler(onDismiss: () -> Unit) {
    val keyboardVisible = WindowInsets.isImeVisible
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    BackHandler {
        if (keyboardVisible) {
            keyboard?.hide()
            focus.clearFocus()
        } else onDismiss()
    }
}

@Composable
private fun ChatPresentationHeader(title: String, onDismiss: () -> Unit, compact: Boolean) {
    Row(Modifier.fillMaxWidth().height(if (compact) 44.dp else 52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(44.dp))
        Text(title, Modifier.weight(1f), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        IconButton(onClick = hapticClick(onDismiss), modifier = Modifier.size(44.dp)) {
            Icon(Icons.Rounded.Close, "Close chat", Modifier.size(18.dp))
        }
    }
}
