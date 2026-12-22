package com.streamify.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.*
import com.streamify.app.player.SportsPlayerSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SportsPlayerSelectionTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun web(view: View): WebView? = if (view is WebView) view else (view as? ViewGroup)?.let { group ->
        (0 until group.childCount).firstNotNullOfOrNull { web(group.getChildAt(it)) }
    }
    private fun game(id: String, league: League) = Game(id, league, Instant.now().toString(), "in", "Q3 · 4:12",
        Team("home", "Toronto", "TOR", "", "", ""), Team("away", "Boston", "BOS", "", "", ""), "", "", "")

    @Test fun gameAndServerSwitchesReuseOneWebViewAndKeepSameChannelDocument() {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        val nba = game("nba", League.NBA)
        val nfl = game("nfl", League.NFL)
        val alpha = Stream("Alpha", "https://127.0.0.1:1/alpha")
        val bravo = Stream("Bravo", "https://127.0.0.1:1/bravo")
        lateinit var session: SportsPlayerSession
        PlayerActivity.sportsSessionFactoryForTests = { initial, selected ->
            SportsPlayerSession(initial, loadGames = { Schedule(listOf(nba, nfl, nba.copy(id = "final", state = "post"))) },
                loadStreams = { listOf(alpha, bravo) }, selected = selected).also { session = it }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            ActivityScenario.launch<PlayerActivity>(PlayerActivity.gameIntent(context, nba)).use { scenario ->
                scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                assertNotNull(device.wait(Until.findObject(By.desc("Choose live game")), 10_000))
                var original: WebView? = null
                scenario.onActivity { original = web(it.window.decorView); assertNotNull(original) }
                device.findObject(By.desc("Choose source")).click()
                device.wait(Until.findObject(By.text("Bravo")), 5_000)!!.click()
                assertTrue(device.wait(Until.gone(By.desc("Selected stream")), 5_000))
                scenario.onActivity { assertEquals(bravo.url, session.selection?.url); assertSame(original, web(it.window.decorView)) }
                device.findObject(By.desc("Choose live game")).click()
                assertNull(device.findObject(By.descContains("final")))
                device.wait(Until.findObject(By.desc("Watch NFL: Boston vs Toronto")), 5_000)!!.click()
                assertTrue(device.wait(Until.gone(By.desc("Watch NFL: Boston vs Toronto")), 5_000))
                scenario.onActivity { assertEquals(nfl.key, session.selection?.game?.key); assertEquals(alpha.url, session.selection?.url); assertSame(original, web(it.window.decorView)) }
                device.findObject(By.desc("Choose source")).click()
                device.wait(Until.findObject(By.text("Bravo")), 5_000)!!.click()
                assertTrue(device.wait(Until.gone(By.desc("Selected stream")), 5_000))
                scenario.onActivity { activity ->
                    web(activity.window.decorView)!!.loadDataWithBaseURL(bravo.url,
                        "<html><body>Retained shared channel<script>window.retainedChannel='same-document';</script></body></html>", "text/html", "UTF-8", null)
                }
                assertNotNull(device.wait(Until.findObject(By.text("Retained shared channel")), 5_000))
                device.findObject(By.desc("Choose live game")).click()
                device.wait(Until.findObject(By.desc("Watch NBA: Boston vs Toronto")), 5_000)!!.click()
                assertTrue(device.wait(Until.gone(By.desc("Watch NBA: Boston vs Toronto")), 5_000))
                scenario.onActivity { assertEquals(nba.key, session.selection?.game?.key); assertEquals(bravo.url, session.selection?.url); assertSame(original, web(it.window.decorView)) }
                val marker = CountDownLatch(1)
                var value: String? = null
                scenario.onActivity { activity -> web(activity.window.decorView)!!.evaluateJavascript("window.retainedChannel") { value = it; marker.countDown() } }
                assertTrue(marker.await(3, TimeUnit.SECONDS)); assertEquals("\"same-document\"", value)
                scenario.moveToState(Lifecycle.State.STARTED); scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity { assertSame(original, web(it.window.decorView)); assertEquals(bravo.url, session.selection?.url) }
                val density = context.resources.displayMetrics.density
                for (label in listOf("Reload", "Direct mode", "Browser")) {
                    val button = device.findObject(By.text(label))
                    assertNotNull(button)
                    val touch = if (button.isClickable) button else button.parent
                    assertTrue("$label has a 44dp touch target", touch.visibleBounds.height() >= 43 * density)
                }
                scenario.onActivity { activity ->
                    val retained = web(activity.window.decorView)!!
                    val delegate = retained.webViewClient
                    retained.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (request.url.host != "127.0.0.1") return null
                            return WebResourceResponse("text/html", "UTF-8", "<html><body>Local provider document<script>window.providerMarker='provider';</script></body></html>".byteInputStream())
                        }
                        override fun onPageStarted(view: WebView, address: String?, favicon: android.graphics.Bitmap?) = delegate.onPageStarted(view, address, favicon)
                        override fun onPageFinished(view: WebView, address: String?) = delegate.onPageFinished(view, address)
                    }
                }
                assertTrue(awaitModeState("Embedded rendering"))
                device.findObject(By.desc("Playback mode")).click()
                assertTrue(awaitModeState("Direct rendering"))
                assertNotNull(device.wait(Until.findObject(By.text("Embed mode")), 5_000))
                assertTrue(awaitJavaScript(scenario, "window.providerMarker === 'provider' && document.querySelectorAll('iframe').length === 0"))
                scenario.onActivity { assertSame(original, web(it.window.decorView)) }
                device.waitForIdle()
                if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
                device.wait(Until.findObject(By.desc("Playback mode")), 5_000)!!.click()
                assertTrue(awaitModeState("Embedded rendering"))
                val embedToggle = device.wait(Until.findObject(By.text("Direct mode")), 5_000)
                if (embedToggle == null) {
                    device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "sports-player-mode-toggle-failure.png"))
                    device.dumpWindowHierarchy(java.io.File(context.getExternalFilesDir(null), "sports-player-mode-toggle-failure.xml"))
                }
                assertNotNull(embedToggle)
                assertTrue(awaitJavaScript(scenario, "document.querySelectorAll('iframe').length === 1"))
                scenario.onActivity { assertSame(original, web(it.window.decorView)) }
                // Rotation is the app's full-canvas presentation. Streamify must
                // not add a second fullscreen button for a sports provider.
                assertNull(device.findObject(By.desc("Enter fullscreen")))
                scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
                device.setOrientationLeft()
                device.wait(Until.findObject(By.text("Got it")), 1500)?.click()
                device.click(device.displayWidth / 2, device.displayHeight / 2)
                val options = device.wait(Until.findObject(By.desc("Show player options")), 5000)
                assertNotNull(options); options!!.click()
                assertNotNull(device.wait(Until.findObject(By.desc("Choose source")), 5000))
                scenario.onActivity { assertSame(original, web(it.window.decorView)) }
                device.setOrientationNatural()
                scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                assertNotNull(device.wait(Until.findObject(By.desc("Choose live game")), 5000))
                device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "sports-player-selectors.png"))
            }
        } finally {
            PlayerActivity.sportsSessionFactoryForTests = null
            Configurator.getInstance().waitForIdleTimeout = oldIdle
            device.setOrientationNatural(); device.unfreezeRotation()
        }
    }
    private fun awaitJavaScript(scenario: ActivityScenario<PlayerActivity>, expression: String): Boolean {
        repeat(30) {
            val response = CountDownLatch(1)
            var result: String? = null
            scenario.onActivity { activity -> web(activity.window.decorView)!!.evaluateJavascript(expression) { result = it; response.countDown() } }
            if (response.await(2, TimeUnit.SECONDS) && result == "true") return true
            Thread.sleep(100)
        }
        return false
    }

    private fun awaitModeState(expected: String): Boolean {
        repeat(50) {
            val nodes = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow?.let(nodes::add)
            var actual: String? = null
            var index = 0
            while (index < nodes.size) {
                val node = nodes[index++]
                if (node.contentDescription?.toString() == "Playback mode") actual = node.stateDescription?.toString()
                for (child in 0 until node.childCount) node.getChild(child)?.let(nodes::add)
            }
            nodes.forEach { @Suppress("DEPRECATION") it.recycle() }
            if (actual == expected) return true
            Thread.sleep(100)
        }
        return false
    }

}
