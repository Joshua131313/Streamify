package com.streamify.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.ChatMessage
import com.streamify.app.data.ChatState
import com.streamify.app.ui.LiveChatContent
import com.streamify.app.ui.LiveChatDialog
import com.streamify.app.ui.LiveChatSheet
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Actual chat windows with in-memory content: no account, repository, or network. */
@RunWith(AndroidJUnit4::class)
class ChatPresentationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun required(selector: BySelector): UiObject2 =
        device.wait(Until.findObject(selector), 5000).also { assertNotNull("Missing $selector", it) }!!

    private fun keyboardBounds(): Rect? = instrumentation.uiAutomation.windows
        .firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { Rect().also(it::getBoundsInScreen) }

    private fun awaitCondition(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12000
        while (SystemClock.uptimeMillis() < deadline) {
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            if (condition()) return
            SystemClock.sleep(80)
        }
        device.takeScreenshot(File(context.getExternalFilesDir(null), "chat-presentation-failure.png"))
        device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "chat-presentation-failure.xml"))
        assertTrue(message, condition())
    }

    private fun verifyPresentation(sheet: Boolean, landscape: Boolean = false, title: String = "Game chat", light: Boolean = false) {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        val service = instrumentation.uiAutomation.serviceInfo
        val oldFlags = service.flags
        val addIncomingMessage = AtomicReference<() -> Unit>({})
        Configurator.getInstance().waitForIdleTimeout = 100
        service.flags = service.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        instrumentation.uiAutomation.serviceInfo = service
        try {
            if (landscape) device.setOrientationLeft() else device.setOrientationNatural()
            ActivityScenario.launch<ProfilePreviewActivity>(Intent(context, ProfilePreviewActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                awaitCondition("Fixture rotation has settled") { (device.displayWidth > device.displayHeight) == landscape }
                scenario.onActivity { activity ->
                    // Match the main screen: chat must handle its own Dialog/Sheet window.
                    val transparent = android.graphics.Color.TRANSPARENT
                    val bars = if (light) SystemBarStyle.light(transparent, transparent) else SystemBarStyle.dark(transparent)
                    activity.enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
                    activity.setContent {
                        MaterialTheme(colorScheme = if (light) lightColorScheme() else darkColorScheme()) {
                            var open by remember { mutableStateOf(false) }
                            var incoming by remember { mutableIntStateOf(0) }
                            SideEffect { addIncomingMessage.set { incoming++ } }
                            Surface(Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Button(onClick = { open = true }) { Text("Open local chat") }
                                }
                            }
                            if (open) {
                                val thread: @Composable ColumnScope.(Boolean) -> Unit = { focusComposer ->
                                    LiveChatContent("TOR vs BOS", ChatState(List(35 + incoming) { index ->
                                        ChatMessage("$index", "Local fixture message $index", "Fan $index", "fan-$index", 0)
                                    }, loading = false), "me", Modifier.weight(1f), expanded = true, focusComposer = focusComposer,
                                        onRetry = {}, onSend = { _, _, _ -> error("This fixture never sends messages") }, onReact = { _, _ -> })
                                }
                                if (sheet) LiveChatSheet(onDismiss = { open = false }, content = thread)
                                else LiveChatDialog(title = title, onDismiss = { open = false }) { thread(true) }
                            }
                        }
                    }
                }
                required(By.text("Open local chat")).click()
                awaitCondition("Opening chat focuses the composer and shows the keyboard") {
                    keyboardBounds() != null && device.findObject(By.clazz("android.widget.EditText"))?.isFocused == true
                }
                fun assertComposerVisible() {
                    awaitCondition("The composer and send action settle above the keyboard without a swipe") {
                        val keyboard = keyboardBounds()
                        val editor = device.findObject(By.clazz("android.widget.EditText"))?.visibleBounds
                        val send = device.findObject(By.desc("Send message"))?.visibleBounds
                        keyboard != null && editor != null && send != null && editor.height() > 0 &&
                            editor.bottom <= keyboard.top && send.height() > 0 && send.bottom <= keyboard.top
                    }
                    val keyboard = keyboardBounds()!!
                    val editor = required(By.clazz("android.widget.EditText")).visibleBounds
                    val send = required(By.desc("Send message")).visibleBounds
                    assertTrue("Composer is fully above the keyboard: $editor / $keyboard", editor.bottom <= keyboard.top)
                    assertTrue("Composer has visible height", editor.height() > 0)
                    assertTrue("Send action is above the keyboard: $send / $keyboard", send.bottom <= keyboard.top)
                }
                assertComposerVisible() // No swipe or tap on the composer has occurred.
                required(By.clazz("android.widget.EditText")).text = "Unsent local draft\nSecond line\nThird line"
                instrumentation.waitForIdleSync()
                assertComposerVisible()
                val screenshotName = "chat-${if (sheet) "player" else if (title == "Match chat") "tennis" else "game"}-${if (landscape) "landscape" else "portrait"}${if (light) "-light" else ""}"
                device.takeScreenshot(File(context.getExternalFilesDir(null), "$screenshotName.png"))
                device.pressBack()
                awaitCondition("Back hides the keyboard without closing chat") { keyboardBounds() == null }
                required(By.desc("Close chat"))
                assertTrue(required(By.clazz("android.widget.EditText")).text.contains("Unsent local draft"))
                scenario.onActivity { addIncomingMessage.get().invoke() }
                SystemClock.sleep(300)
                assertNull("A recomposition must not immediately reopen the keyboard", keyboardBounds())
                device.takeScreenshot(File(context.getExternalFilesDir(null), "$screenshotName-keyboard-hidden.png"))
                required(By.desc("Close chat")).click()
                required(By.text("Open local chat")).click()
                awaitCondition("Explicitly reopening chat focuses its new composer") {
                    keyboardBounds() != null && device.findObject(By.clazz("android.widget.EditText"))?.isFocused == true
                }
                assertComposerVisible()
                required(By.desc("Close chat")).click()
                required(By.text("Open local chat"))
                awaitCondition("Closing chat dismisses its keyboard") { keyboardBounds() == null }
            }
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
            service.flags = oldFlags
            instrumentation.uiAutomation.serviceInfo = service
            Configurator.getInstance().waitForIdleTimeout = oldIdle
        }
    }

    @Test fun playerSheetOpensWithComposerAboveKeyboard() = verifyPresentation(sheet = true)
    @Test fun gameDialogOpensWithComposerAboveKeyboard() = verifyPresentation(sheet = false)
    @Test fun tennisDialogOpensWithComposerAboveKeyboard() = verifyPresentation(sheet = false, title = "Match chat")
    @Test fun landscapePlayerSheetKeepsMultilineComposerVisible() = verifyPresentation(sheet = true, landscape = true)
    @Test fun landscapeGameDialogKeepsMultilineComposerVisible() = verifyPresentation(sheet = false, landscape = true)
    @Test fun lightGameDialogKeepsComposerAndSystemBarsVisible() = verifyPresentation(sheet = false, light = true)
}
