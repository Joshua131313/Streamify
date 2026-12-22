package com.streamify.app

import android.content.Context
import android.content.Intent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.ChatMessage
import com.streamify.app.data.ChatReply
import com.streamify.app.data.ChatState
import com.streamify.app.data.handle
import com.streamify.app.ui.LiveChatContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** In-memory callbacks only: no ViewModel, account, Firebase instance, or network request. */
@RunWith(AndroidJUnit4::class)
class ChatContentDesignTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun required(selector: BySelector): UiObject2 {
        val result = device.wait(Until.findObject(selector), 5000)
        if (result == null) captureState("chat-missing-control")
        assertNotNull("Missing $selector", result)
        return result!!
    }
    private fun refresh() {
        instrumentation.waitForIdleSync()
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
    }
    private fun capture(name: String) = device.takeScreenshot(File(context.getExternalFilesDir(null), name))
    private fun captureState(name: String) {
        capture("$name.png")
        device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "$name.xml"))
    }
    private fun revealInThread(selector: BySelector, direction: Direction): UiObject2 {
        repeat(5) {
            refresh()
            device.findObject(selector)?.let { return it }
            val thread = device.findObjects(By.scrollable(true)).firstOrNull {
                it.visibleBounds.width() > device.displayWidth / 2 && it.visibleBounds.height() > 120
            } ?: return required(selector)
            thread.scroll(direction, .65f)
        }
        return required(selector)
    }

    private fun openMessageOptions(sender: String) {
        revealInThread(By.descStartsWith("Message from $sender:"), Direction.UP).longClick()
        required(By.text("Copy text"))
    }
    private fun messageAction(sender: String, action: String) {
        openMessageOptions(sender)
        required(By.text(action)).click()
    }

    @Test fun replyCancelSendQuoteJumpAndHorizontalReactionsStayLocal() {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        val sent = AtomicReference<Pair<String, ChatMessage?>?>()
        val sendAttempts = AtomicReference(0)
        val reacted = AtomicReference<Pair<String, String?>?>()
        val now = System.currentTimeMillis()
        val original = ChatMessage("m1", "What a finish! That last shot was incredible.", "Maya", "maya", now - 120000)
        try {
            ActivityScenario.launch<ProfilePreviewActivity>(Intent(context, ProfilePreviewActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    activity.setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        var messages by remember { mutableStateOf(listOf(original,
                            ChatMessage("m2", "The whole arena is on its feet.", "Jordan", "jordan", now - 60000))) }
                        Surface(Modifier.fillMaxSize()) {
                            LiveChatContent("TOR vs BOS", ChatState(messages, loading = false), "me", Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(), expanded = true,
                                onRetry = {}, onSend = { id, text, reply ->
                                    sendAttempts.set(sendAttempts.get() + 1)
                                    delay(300)
                                    sent.set(text to reply)
                                    messages = messages + ChatMessage(id, text, "You", "me", System.currentTimeMillis(), reply?.let { ChatReply(it.id, it.sender, it.message) })
                                }, onReact = { id, emoji ->
                                    reacted.set(id to emoji)
                                    messages = messages.map { if (it.id == id) it.copy(votes = if (emoji == null) it.votes - "me" else it.votes + ("me" to emoji)) else it }
                                })
                        }
                    }
                } }
                val headerTop = required(By.text("TOR vs BOS")).visibleBounds.top
                // The icon's accessibility node does not inherit the button's enabled
                // property. Check the disabled action itself instead of that child flag.
                required(By.desc("Send message")).click()
                refresh()
                assertEquals("An empty draft must not trigger sending", 0, sendAttempts.get())
                assertNull(sent.get())
                messageAction("Maya", "Reply")
                required(By.text("Replying to Maya"))
                required(By.clazz("android.widget.EditText")).text = "My unsent draft"
                refresh()
                required(By.text("My unsent draft"))
                device.waitForIdle(1000)
                assertEquals("The keyboard resizes the thread without panning the header", headerTop, required(By.text("TOR vs BOS")).visibleBounds.top)
                capture("chat-reply-dark.png")
                required(By.desc("Cancel reply")).click()
                assertTrue(device.wait(Until.gone(By.text("Replying to Maya")), 5000))
                assertEquals("My unsent draft", required(By.clazz("android.widget.EditText")).text)
                device.pressBack()
                messageAction("Maya", "Reply")
                required(By.desc("Message")).click()
                required(By.clazz("android.widget.EditText")).text = "Exactly! What a game."
                required(By.desc("Send message")).click()
                assertTrue(device.wait(Until.gone(By.desc("Cancel reply")), 5000))
                required(By.textContains("Exactly! What a game."))
                required(By.desc("Send message")) // Wait for delivery, not the optimistic row.
                refresh()
                assertEquals("Exactly! What a game.", sent.get()?.first)
                assertEquals("m1", sent.get()?.second?.id)
                assertEquals(1, sendAttempts.get())
                refresh()
                // Disabling the field while sending may already hide the IME. An
                // unconditional Back here can close the fixture Activity instead.
                // The quote action dismisses the keyboard itself when necessary.
                captureState("chat-sent-reply-before-quote")
                revealInThread(By.desc("Show message from Maya"), Direction.DOWN).click()
                openMessageOptions("Maya")
                val first = required(By.desc("React 👍"))
                val last = required(By.desc("React 👏"))
                assertEquals("Reactions form one horizontal row", first.visibleBounds.centerY(), last.visibleBounds.centerY())
                assertTrue(last.visibleBounds.centerX() > first.visibleBounds.centerX())
                capture("chat-reaction-picker-dark.png")
                first.click()
                required(By.desc("👍, 1 reactions, selected"))
                assertEquals("m1" to "👍", reacted.get())
                required(By.desc("👍, 1 reactions, selected")).click()
                assertTrue(device.wait(Until.gone(By.desc("👍, 1 reactions, selected")), 5000))
                capture("chat-conversation-dark.png")
            }
        } finally { Configurator.getInstance().waitForIdleTimeout = oldIdle }
    }

    @Test fun lightThemeFailedMessageKeepsItsQuoteAndRetriesTheSameID() {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        val attempts = AtomicReference(0)
        val ids = AtomicReference<List<String>>(emptyList())
        val source = ChatMessage("reply", "Who is taking the final shot?", "Alex", "alex", System.currentTimeMillis())
        try {
            ActivityScenario.launch<ProfilePreviewActivity>(Intent(context, ProfilePreviewActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    activity.setContent {
                    MaterialTheme(colorScheme = lightColorScheme()) {
                        var state by remember { mutableStateOf(ChatState(listOf(source), false, "Connection paused.")) }
                        Surface(Modifier.fillMaxSize()) {
                            LiveChatContent("TOR vs BOS", state, "me", Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(), expanded = true,
                                onRetry = { state = state.copy(error = null) },
                                onSend = { id, _, _ -> ids.set(ids.get() + id); attempts.set(attempts.get() + 1); error("Local send failure. Try again.") }, onReact = { _, _ -> })
                        }
                    }
                } }
                messageAction("Alex", "Reply")
                required(By.text("Retry")).click()
                assertTrue(device.wait(Until.gone(By.text("Connection paused.")), 5000))
                required(By.text("Replying to Alex"))
                required(By.desc("Message")).click()
                required(By.clazz("android.widget.EditText")).text = "My draft stays here"
                required(By.desc("Send message")).click()
                required(By.desc("Retry message"))
                assertEquals(1, attempts.get())
                assertEquals("", required(By.clazz("android.widget.EditText")).text.orEmpty())
                required(By.desc("Show message from Alex"))
                required(By.text("Not sent · Retry")).click()
                refresh()
                assertEquals(2, attempts.get())
                assertEquals("Retry must reuse the message ID", ids.get()[0], ids.get()[1])
                device.pressBack()
                capture("chat-reply-light-error.png")
            }
        } finally { Configurator.getInstance().waitForIdleTimeout = oldIdle }
    }

    @Test fun pendingSendPreservesNewReplyAndMentionDraft() {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val calls = AtomicReference<List<Pair<String, ChatMessage?>>>(emptyList())
        val now = System.currentTimeMillis()
        val maya = ChatMessage("maya-message", "That was a great play.", "Maya", "maya", now - 120000)
        val jordan = ChatMessage("jordan-message", "What do you think happens next?", "Jordan", "jordan", now - 60000)
        try {
            ActivityScenario.launch<ProfilePreviewActivity>(Intent(context, ProfilePreviewActivity::class.java)).use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            Surface(Modifier.fillMaxSize()) {
                                LiveChatContent("TOR vs BOS", ChatState(listOf(maya, jordan), loading = false), "me",
                                    Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(), expanded = true,
                                    onRetry = {}, onSend = { _, text, reply ->
                                        val index = calls.get().size
                                        calls.set(calls.get() + (text to reply))
                                        gates[index].await()
                                    }, onReact = { _, _ -> })
                            }
                        }
                    }
                }
                messageAction("Maya", "Reply")
                required(By.clazz("android.widget.EditText")).text = "First reply"
                required(By.desc("Send message")).click()
                assertTrue("Sending must keep the editor enabled", required(By.clazz("android.widget.EditText")).isEnabled)
                assertTrue("Sending must retain keyboard focus", required(By.clazz("android.widget.EditText")).isFocused)
                assertEquals(1, calls.get().size)
                required(By.textContains("First reply"))
                required(By.text("Sending…"))
                assertEquals("", required(By.clazz("android.widget.EditText")).text.orEmpty())
                messageAction("Jordan", "Reply")
                required(By.text("Replying to Jordan"))
                gates[0].complete(Unit)
                assertTrue(required(By.clazz("android.widget.EditText")).wait(Until.enabled(true), 5000))
                refresh()
                assertEquals("Sent text clears while a newly chosen reply remains", "", required(By.clazz("android.widget.EditText")).text.orEmpty())
                required(By.text("Replying to Jordan"))
                assertEquals("First reply", calls.get()[0].first)
                assertEquals(maya.id, calls.get()[0].second?.id)

                required(By.clazz("android.widget.EditText")).text = "Second reply"
                required(By.desc("Send message")).click()
                assertTrue("The second send must also keep the editor enabled", required(By.clazz("android.widget.EditText")).isEnabled)
                assertTrue(required(By.clazz("android.widget.EditText")).isFocused)
                assertEquals(2, calls.get().size)
                messageAction("Maya", "Reply")
                messageAction("Jordan", "Mention")
                val newerDraft = required(By.clazz("android.widget.EditText")).text.orEmpty()
                assertTrue("Mention action creates a newer draft", newerDraft.contains("@${jordan.handle()}"))
                required(By.text("Replying to Maya"))
                gates[1].complete(Unit)
                assertTrue(required(By.clazz("android.widget.EditText")).wait(Until.enabled(true), 5000))
                refresh()
                assertEquals(newerDraft, required(By.clazz("android.widget.EditText")).text)
                required(By.text("Replying to Maya"))
                assertEquals("Second reply", calls.get()[1].first)
                assertEquals(jordan.id, calls.get()[1].second?.id)
                captureState("chat-pending-send-preserves-new-draft")
            }
        } finally {
            gates.forEach { it.cancel() }
            Configurator.getInstance().waitForIdleTimeout = oldIdle
        }
    }

    @Test fun reactionsAppearImmediatelyAndAnOlderRequestCannotRestoreARemovedReaction() {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicReference<List<String?>>(emptyList())
        val original = ChatMessage("reaction", "What a finish!", "Maya", "maya", System.currentTimeMillis(), votes = mapOf("other" to "🔥"))
        try {
            ActivityScenario.launch<ProfilePreviewActivity>(Intent(context, ProfilePreviewActivity::class.java)).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        var messages by remember { mutableStateOf(listOf(original)) }
                        Surface(Modifier.fillMaxSize()) {
                            LiveChatContent("TOR vs BOS", ChatState(messages, false), "me", Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), expanded = true,
                                onRetry = {}, onSend = { _, _, _ -> }, onReact = { id, desired ->
                                    val first = calls.get().isEmpty()
                                    calls.set(calls.get() + desired)
                                    if (first) gate.await()
                                    messages = messages.map { if (it.id != id) it else it.copy(votes = if (desired == null) it.votes - "me" else it.votes + ("me" to desired)) }
                                })
                        }
                    }
                } }
                required(By.desc("🔥, 1 reactions")).click()
                required(By.desc("🔥, 2 reactions, selected"))
                assertFalse("The update appears while the backend is still waiting", gate.isCompleted)
                required(By.desc("🔥, 2 reactions, selected")).click()
                required(By.desc("🔥, 1 reactions"))
                assertEquals("One request per message is in flight", listOf("🔥"), calls.get())
                gate.complete(Unit)
                instrumentation.waitForIdleSync()
                required(By.desc("🔥, 1 reactions"))
                assertFalse(device.hasObject(By.desc("🔥, 2 reactions, selected")))
                assertEquals(listOf("🔥", null), calls.get())
                capture("chat-optimistic-reaction-latest-tap-wins.png")
            }
        } finally { gate.cancel() }
    }
}
