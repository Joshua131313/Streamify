package com.streamify.app

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.*
import com.streamify.app.data.*
import com.streamify.app.player.SportsPlayerSession
import com.streamify.app.ui.GameCard
import com.streamify.app.ui.StreamifyTheme
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class SportsPlayerDismissalTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun web(view: View): WebView? = if (view is WebView) view else (view as? ViewGroup)?.let { group ->
        (0 until group.childCount).firstNotNullOfOrNull { web(group.getChildAt(it)) }
    }
    private fun player(action: (PlayerActivity) -> Unit): Boolean {
        var found = false
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<PlayerActivity>().firstOrNull()?.let { found = true; action(it) }
        }
        return found
    }
    @Test fun horizontalMotionKeepsVideoAndDownwardDragReturnsToTheTappedCard() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val game = Game("dismissal", League.NBA, Instant.now().toString(), "in", "Q3 · 4:12",
            Team("home", "Toronto", "TOR", "", "70", ""), Team("away", "Boston", "BOS", "", "68", ""), "", "", "")
        PlayerActivity.sportsSessionFactoryForTests = { initial, selected -> SportsPlayerSession(initial,
            loadGames = { Schedule(listOf(initial)) }, loadStreams = { listOf(Stream("Local", "https://127.0.0.1:1/local")) }, selected = selected) }
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        device.setOrientationNatural()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { source ->
                source.onActivity { activity ->
                    activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    activity.setContent { StreamifyTheme { Surface { Column(Modifier.fillMaxSize().systemBarsPadding()) { GameCard(game) {} } } } }
                }
                val watch = device.wait(Until.findObject(By.desc("Watch BOS vs TOR")), 10000)
                assertNotNull(watch); watch!!.click()
                assertNotNull(device.wait(Until.findObject(By.desc("Choose live game")), 10000))
                var original: WebView? = null
                assertTrue(player { activity ->
                    activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    original = web(activity.window.decorView)
                    original!!.loadDataWithBaseURL("https://127.0.0.1:1/local",
                        "<html><body style='margin:0;background:#121216;color:white'>Retained local dismissal video</body></html>", "text/html", "UTF-8", null)
                })
                assertNotNull(device.wait(Until.findObject(By.text("Retained local dismissal video")), 5000))
                device.swipe(device.displayWidth * 3 / 4, device.displayHeight / 2,
                    device.displayWidth / 4, device.displayHeight / 2, 20)
                assertTrue("Horizontal motion cannot close the sports player", player { activity ->
                    assertFalse(activity.isFinishing); assertSame(original, web(activity.window.decorView))
                })
                val x = device.displayWidth * .6f
                val start = device.displayHeight * .38f
                val downTime = SystemClock.uptimeMillis()
                fun touch(action: Int, y: Float) {
                    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                    instrumentation.sendPointerSync(event); event.recycle()
                }
                touch(MotionEvent.ACTION_DOWN, start)
                touch(MotionEvent.ACTION_MOVE, start + device.displayHeight * .16f)
                instrumentation.waitForIdleSync()
                device.takeScreenshot(File(context.getExternalFilesDir(null), "sports-player-down-card-drag.png"))
                touch(MotionEvent.ACTION_MOVE, start + device.displayHeight * .38f)
                touch(MotionEvent.ACTION_UP, start + device.displayHeight * .38f)
                assertNotNull("Closing returns to the real source card", device.wait(Until.findObject(By.desc("Watch BOS vs TOR")), 7000))
                assertFalse("The full player activity is closed", player { })
                device.takeScreenshot(File(context.getExternalFilesDir(null), "sports-player-returned-to-card.png"))
            }
        } finally {
            PlayerActivity.sportsSessionFactoryForTests = null
            Configurator.getInstance().waitForIdleTimeout = oldIdle
            device.setOrientationNatural(); device.unfreezeRotation()
        }
    }
}
