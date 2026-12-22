package com.streamify.app

import android.animation.ValueAnimator
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import com.streamify.app.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** Local artwork placeholders keep transition coverage independent of catalog/video services. */
@RunWith(AndroidJUnit4::class)
class DetailCardTransitionTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val media = Media(991731, MediaType.MOVIE, "Transition fixture")

    private class Harness {
        val transitions = MediaCardTransitions()
        val showing = mutableStateOf(false)
        val selectedTab = mutableStateOf("Search")
        val closes = AtomicInteger(0)
        val dismissCountAfterCloseCall = AtomicInteger(-1)
        val list = AtomicReference<LazyListState>()
        val rootList = AtomicReference<LazyListState>()
        val close = AtomicReference<() -> Unit>()
    }

    @Composable
    private fun Fixture(harness: Harness) {
        val rootList = rememberLazyListState(initialFirstVisibleItemIndex = 8)
        SideEffect { harness.rootList.set(rootList) }
        CompositionLocalProvider(LocalMediaCardTransitions provides harness.transitions) {
            Box(Modifier.fillMaxSize().background(Canvas).statusBarsPadding().navigationBarsPadding()) {
                Column(Modifier.fillMaxSize().then(
                    if (harness.showing.value) Modifier.clearAndSetSemantics { } else Modifier
                )) {
                    Text("${harness.selectedTab.value} selected", Modifier.padding(20.dp))
                    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = rootList) {
                        items(10) { index -> Text("Search row $index", Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 20.dp)) }
                        item {
                            MediaPoster(media, { harness.showing.value = true }, Modifier.padding(horizontal = 20.dp).width(112.dp))
                        }
                        items(30) { index -> Text("Search result $index", Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 20.dp)) }
                    }
                }
                if (harness.showing.value) {
                    val list = rememberLazyListState()
                    SideEffect { harness.list.set(list) }
                    MediaDetailCard(media, list, {
                        harness.closes.incrementAndGet()
                        harness.showing.value = false
                    }) { modifier, close, _ ->
                        SideEffect { harness.close.set(close) }
                        LazyColumn(modifier.background(Canvas), state = list) {
                            item {
                                IconButton(onClick = {
                                    close()
                                    harness.dismissCountAfterCloseCall.set(harness.closes.get())
                                }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Rounded.Close, "Close details")
                                }
                                Text("Detail heading", Modifier.padding(20.dp))
                            }
                            items(50) { index ->
                                Text("Detail row $index", Modifier.fillMaxWidth().height(64.dp).padding(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun withHarness(block: (ActivityScenario<DownloadTestActivity>, Harness) -> Unit) {
        val configurator = Configurator.getInstance()
        val previousIdleTimeout = configurator.waitForIdleTimeout
        configurator.waitForIdleTimeout = 100
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                val harness = Harness()
                scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Fixture(harness) } } }
                assertNotNull(device.wait(Until.findObject(By.text("Search selected")), 5_000))
                assertNotNull(device.wait(Until.findObject(By.text(media.title)), 5_000))
                block(scenario, harness)
            }
        } finally {
            configurator.waitForIdleTimeout = previousIdleTimeout
        }
    }

    private fun open(harness: Harness) {
        device.wait(Until.findObject(By.text(media.title)), 5_000)!!.click()
        assertNotNull(device.wait(Until.findObject(By.desc("Close details")), 5_000))
        assertNotNull(device.wait(Until.findObject(By.text("Detail row 0")), 5_000))
        // Do not begin a gesture during the entrance spring.
        SystemClock.sleep(750)
        assertTrue(harness.showing.value)
    }

    private fun eventually(message: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!condition() && SystemClock.uptimeMillis() < end) SystemClock.sleep(20)
        assertTrue(message, condition())
    }

    private fun screenshot(name: String) {
        device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), name))
    }

    @Test
    fun shortPullReboundsAndDeepScrollDoesNotDismiss() = withHarness { scenario, harness ->
        val sourceBefore = device.findObject(By.text(media.title)).visibleBounds
        open(harness)
        val rowBefore = device.findObject(By.text("Detail row 0")).visibleBounds
        val density = instrumentation.targetContext.resources.displayMetrics.density
        val x = device.displayWidth / 2
        val start = (device.displayHeight * .36f).roundToInt()
        // Slow 28dp movement cannot cross the card's dismissal distance/velocity thresholds.
        assertTrue(device.swipe(x, start, x, start + (28 * density).roundToInt(), 45))
        SystemClock.sleep(800)
        assertEquals("A short pull must rebound without popping details", 0, harness.closes.get())
        val rowAfter = device.findObject(By.text("Detail row 0")).visibleBounds
        assertTrue("A cancelled pull returns to its original position", kotlin.math.abs(rowBefore.top - rowAfter.top) <= 2)
        screenshot("detail-card-rebounded.png")

        runBlocking { withContext(Dispatchers.Main) { harness.list.get().scrollToItem(16) } }
        assertNotNull(device.wait(Until.findObject(By.text("Detail row 15")), 5_000))
        assertTrue(device.swipe(x, start, x, (device.displayHeight * .68f).roundToInt(), 45))
        SystemClock.sleep(700)
        assertEquals("Scrolling within a long detail page must not dismiss it", 0, harness.closes.get())
        scenario.onActivity { assertTrue(harness.list.get().canScrollBackward) }

        runBlocking { withContext(Dispatchers.Main) { harness.list.get().scrollToItem(0) } }
        assertNotNull(device.wait(Until.findObject(By.text("Detail row 0")), 5_000))
        assertTrue(device.swipe(x, (device.displayHeight * .28f).roundToInt(), x, (device.displayHeight * .78f).roundToInt(), 45))
        eventually("An intentional pull at the top dismisses exactly once") { harness.closes.get() == 1 }
        assertNotNull(device.wait(Until.findObject(By.text("Search selected")), 5_000))
        val sourceAfter = device.wait(Until.findObject(By.text(media.title)), 5_000)!!.visibleBounds
        assertEquals("The exact tapped source stays in its original screen position", sourceBefore, sourceAfter)
        scenario.onActivity {
            assertEquals("Search", harness.selectedTab.value)
            assertEquals(8, harness.rootList.get().firstVisibleItemIndex)
            assertEquals(0, harness.rootList.get().firstVisibleItemScrollOffset)
        }
        screenshot("detail-card-original-source.png")
    }

    @Test
    fun closeButtonAndSystemBackFinishBeforeRemovingPresentation() = withHarness { scenario, harness ->
        open(harness)
        device.findObject(By.desc("Close details")).click()
        if (ValueAnimator.areAnimatorsEnabled()) {
            assertEquals("The close button starts animation before removing the card", 0, harness.dismissCountAfterCloseCall.get())
        }
        eventually("The close button finishes the card animation") { harness.closes.get() == 1 }
        assertNotNull(device.wait(Until.findObject(By.text("Search selected")), 5_000))

        open(harness)
        scenario.onActivity {
            harness.close.get().invoke()
            if (ValueAnimator.areAnimatorsEnabled()) {
                assertEquals("Starting close must not synchronously remove the detail card", 1, harness.closes.get())
            }
            // Repeated close requests must share one completion.
            harness.close.get().invoke()
        }
        eventually("Repeated close requests finish only once") { harness.closes.get() == 2 }
        assertNotNull(device.wait(Until.findObject(By.text("Search selected")), 5_000))
        open(harness)
        device.pressBack()
        eventually("System Back closes the card through its own handler") { harness.closes.get() == 3 }
        assertNotNull(device.wait(Until.findObject(By.text("Search selected")), 5_000))
        assertEquals("Back must not finish the underlying activity", Lifecycle.State.RESUMED, scenario.state)
        scenario.onActivity {
            assertEquals("Search", harness.selectedTab.value)
            assertEquals(8, harness.rootList.get().firstVisibleItemIndex)
        }
    }

    @Test
    fun duplicateTitlesCaptureTheTappedImageRatherThanTheLastComposedCard() {
        val transitions = MediaCardTransitions()
        val captured = AtomicReference<MediaCardOrigin?>()
        val leftBounds = AtomicReference<Rect>()
        val rightBounds = AtomicReference<Rect>()
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme {
                CompositionLocalProvider(LocalMediaCardTransitions provides transitions) {
                    Row(Modifier.fillMaxSize().background(Canvas).statusBarsPadding().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Box(Modifier.onGloballyPositioned { leftBounds.set(it.boundsInWindow()) }.semantics(mergeDescendants = true) { contentDescription = "Source left" }) {
                            MediaPoster(media, { captured.set(transitions.consume(media.key)) }, Modifier.width(112.dp))
                        }
                        Box(Modifier.onGloballyPositioned { rightBounds.set(it.boundsInWindow()) }.semantics(mergeDescendants = true) { contentDescription = "Source right" }) {
                            MediaPoster(media, { captured.set(transitions.consume(media.key)) }, Modifier.width(112.dp))
                        }
                    }
                }
            } } }
            for ((label, expectedBounds) in listOf("Source left" to leftBounds, "Source right" to rightBounds, "Source left" to leftBounds)) {
                captured.set(null)
                device.wait(Until.findObject(By.descContains(label)), 5_000)!!.click()
                eventually("Tapping $label captures an origin") { captured.get() != null }
                val origin = captured.get()!!
                val expected = expectedBounds.get()
                assertEquals(media.key, origin.mediaKey)
                assertEquals(expected.left, origin.boundsInWindow.left, 1f)
                assertEquals(expected.top, origin.boundsInWindow.top, 1f)
                assertEquals(expected.width, origin.boundsInWindow.width, 1f)
                assertEquals("Only the image, without the title text, is the return target", expected.width * 1.5f, origin.boundsInWindow.height, 1f)
                assertEquals(8f, origin.cornerDp, 0f)
                assertNull("Each source opening can be consumed only once", transitions.consume(media.key))
            }
        }
    }
}
