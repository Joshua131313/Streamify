package com.streamify.app

import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.AppProfile
import com.streamify.app.data.ProfileAvatar
import com.streamify.app.ui.StreamifyBottomBar
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real rendered production controls and native pointer events, local state only. */
@RunWith(AndroidJUnit4::class)
class BottomBarInteractionTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val profiles = listOf(AppProfile("one", "Joshua", ProfileAvatar.CRIMSON), AppProfile("two", "Maya", ProfileAvatar.OCEAN), AppProfile("three", "Guest", ProfileAvatar.FOREST))
    private val renderedViewer = AtomicReference("")
    private val profileCallbacks = AtomicInteger()
    private var touchActive = false

    @Test fun heldThumbMovesPrimaryLabelWithoutCommittingUntilReleaseAndOutsideCancels() {
        fixture { _ ->
            val home = required("Home").visibleBounds
            val search = required("Search").visibleBounds
            val before = capture("bar-before-thumb")
            val down = pointer()
            down(MotionEvent.ACTION_DOWN, home.centerX(), home.centerY())
            down(MotionEvent.ACTION_MOVE, home.centerX() + home.width(), home.centerY())
            down(MotionEvent.ACTION_MOVE, search.centerX(), search.centerY())
            instrumentation.waitForIdleSync()
            required("Page: Home"); required("Tab commits: 0")
            val held = capture("bar-thumb-held-over-search")
            assertTrue("The actually rendered Search label becomes primary under the held lens",
                brightPixels(held, search) > brightPixels(before, search) + 15)
            down(MotionEvent.ACTION_UP, search.centerX(), search.centerY())
            required("Page: Browse"); required("Tab commits: 1")
            required("Home").click(); required("Page: Home"); required("Tab commits: 2")
            val library = required("My list").visibleBounds
            val cancel = pointer()
            cancel(MotionEvent.ACTION_DOWN, home.centerX(), home.centerY())
            cancel(MotionEvent.ACTION_MOVE, search.centerX(), home.centerY())
            cancel(MotionEvent.ACTION_MOVE, library.centerX(), home.centerY() - 300)
            cancel(MotionEvent.ACTION_UP, library.centerX(), home.centerY() - 300)
            required("Page: Home"); required("Tab commits: 2")
            assertFalse(device.hasObject(By.text("Switch profile")))
            required("Search").click(); required("Page: Browse"); required("Tab commits: 3")
            capture("bar-scrub-cancel-and-next-tap")
        }
    }

    @Test fun heldProfileRowsHighlightWithoutSwitchingThenReleaseOneOrCancelOutside() {
        fixture {
            required("Search").click(); required("Page: Browse")
            val bar = required("My list").visibleBounds
            required("My list").longClick()
            val heading = required("Switch profile")
            assertTrue("The picker stays above its My List anchor", heading.visibleBounds.bottom < bar.top)
            val joshua = menuRow("Joshua"); val maya = menuRow("Maya")
            File(instrumentation.targetContext.getExternalFilesDir(null), "profiles-thumb-geometry.txt").writeText("Joshua=$joshua Maya=$maya")
            val original = capture("profiles-before-row-thumb")
            val track = pointer()
            track(MotionEvent.ACTION_DOWN, joshua.centerX(), joshua.centerY())
            track(MotionEvent.ACTION_MOVE, maya.centerX(), maya.centerY())
            instrumentation.waitForIdleSync()
            // A focusable native popup intentionally hides the underlying page
            // from accessibility. Inspect its actual callback receiver here.
            assertEquals("Joshua", renderedViewer.get()); assertEquals(0, profileCallbacks.get())
            val x = maya.left + 6; val y = maya.top - 8
            assertTrue("The visible held row receives its own highlight before a profile switch",
                awaitRenderedHighlight(original, x, y))
            track(MotionEvent.ACTION_UP, maya.centerX(), maya.centerY())
            required("Viewer: Maya"); required("Profile commits: 1"); required("Page: Browse")
            assertNotNull(device.wait(Until.findObject(By.descContains("Maya profile")), 5000))
            required("My list").longClick(); required("Switch profile")
            val guest = menuRow("Guest"); val from = menuRow("Maya")
            val outsideX = (required("Switch profile").visibleBounds.left - 80 * instrumentation.targetContext.resources.displayMetrics.density).toInt().coerceAtLeast(2)
            val cancel = pointer()
            cancel(MotionEvent.ACTION_DOWN, from.centerX(), from.centerY())
            cancel(MotionEvent.ACTION_MOVE, guest.centerX(), guest.centerY())
            cancel(MotionEvent.ACTION_MOVE, outsideX, guest.centerY())
            cancel(MotionEvent.ACTION_UP, outsideX, guest.centerY())
            assertEquals("Maya", renderedViewer.get()); assertEquals(1, profileCallbacks.get())
            if (device.hasObject(By.text("Switch profile"))) device.pressBack()
            required("Viewer: Maya"); required("Profile commits: 1"); required("Page: Browse")
            capture("profiles-thumb-cancel-retains-maya")
        }
    }

    private fun fixture(body: (ActivityScenario<DownloadTestActivity>) -> Unit) {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        device.setOrientationNatural()
        try {
            renderedViewer.set("Joshua"); profileCallbacks.set(0)
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    var selected by remember { mutableStateOf("Home") }; var tabCommits by remember { mutableIntStateOf(0) }
                    var profile by remember { mutableStateOf(profiles.first()) }; var profileCommits by remember { mutableIntStateOf(0) }
                    MaterialTheme(colorScheme = darkColorScheme()) { Surface { Box(Modifier.fillMaxSize()) {
                        Column(Modifier.statusBarsPadding().padding(20.dp)) {
                            Text("Page: $selected"); Text("Tab commits: $tabCommits"); Text("Viewer: ${profile.name}"); Text("Profile commits: $profileCommits")
                        }
                        StreamifyBottomBar(selected, Modifier.align(Alignment.BottomCenter), profile, profiles,
                            onProfile = { id ->
                                profile = profiles.first { it.id == id }; profileCommits++
                                renderedViewer.set(profile.name); profileCallbacks.incrementAndGet()
                            }) { name -> selected = name; tabCommits++ }
                    } } }
                } }
                required("Page: Home"); body(scenario)
            }
        } finally {
            if (touchActive) {
                val cancel = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                instrumentation.sendPointerSync(cancel); cancel.recycle(); touchActive = false
            }
            Configurator.getInstance().waitForIdleTimeout = oldIdle; device.unfreezeRotation()
        }
    }
    private fun pointer(): (Int, Int, Int) -> Unit {
        val time = SystemClock.uptimeMillis()
        return { action, x, y ->
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            instrumentation.sendPointerSync(event); event.recycle()
            touchActive = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL
        }
    }
    private fun required(text: String): UiObject2 {
        device.waitForIdle()
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        return device.wait(Until.findObject(By.text(text)), 5000) ?: error("Missing $text")
    }
    private fun menuRow(name: String): Rect {
        // Dropdown semantics may group the whole popup. The actual visible
        // text bounds provide an unambiguous native touch target for each row.
        return Rect(required(name).visibleBounds)
    }
    private fun capture(name: String): File = File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png").also { device.takeScreenshot(it) }
    private fun brightPixels(file: File, area: Rect): Int {
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
        var count = 0
        for (y in area.top until area.bottom) for (x in area.left until area.right) if (brightness(bitmap.getPixel(x, y)) > 195) count++
        bitmap.recycle(); return count
    }
    private fun brightness(file: File, x: Int, y: Int): Int = BitmapFactory.decodeFile(file.absolutePath).let { bitmap -> brightness(bitmap.getPixel(x, y)).also { bitmap.recycle() } }
    private fun brightness(pixel: Int) = (((pixel shr 16) and 255) + ((pixel shr 8) and 255) + (pixel and 255)) / 3
    private fun awaitRenderedHighlight(original: File, x: Int, y: Int): Boolean {
        val baseline = brightness(original, x, y)
        // Pointer dispatch can finish before Compose's next rendered frame.
        // Wait for the actual pixel change, without replacing it with model state.
        repeat(30) {
            val rendered = capture("profiles-thumb-held-over-maya")
            if (brightness(rendered, x, y) > baseline + 12) return true
            Thread.sleep(50)
        }
        return false
    }
}
