package com.streamify.app

import android.app.Application
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.Stream
import com.streamify.app.ui.MultiWatchScreen
import com.streamify.app.ui.StreamifyTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MultiWatchAudioFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private fun videos(view: View): List<WebView> = if (view is WebView) listOf(view) else
        (view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { videos(group.getChildAt(it)) } }.orEmpty()
    private fun js(web: WebView, source: String): String {
        val latch = CountDownLatch(1); var result = ""
        instrumentation.runOnMainSync { web.evaluateJavascript(source) { result = it; latch.countDown() } }
        assertTrue("JavaScript callback", latch.await(3, TimeUnit.SECONDS)); return result
    }
    private fun waitJS(web: WebView, condition: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) { if (js(web, condition) == "true") return; Thread.sleep(50) }
        capture("multiwatch-audio-failure.png")
        File(instrumentation.targetContext.getExternalFilesDir(null), "multiwatch-audio-failure.txt").writeText(
            "$condition\n" + js(web, "JSON.stringify({installed:window.__streamifyAudioInstalled,bridge:typeof window.streamifyAudioBridge,childInstalled:frames[0]?.__streamifyAudioInstalled,paused:frames[0]?.document.querySelector('video')?.paused,muted:frames[0]?.document.querySelector('video')?.muted})"))
        fail("Condition not reached: $condition; actual: ${js(web, condition)}")
    }
    private fun capture(name: String) = device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), name))
    private fun audioButton(description: String): UiObject2? {
        val deadline=System.currentTimeMillis()+5000
        while (System.currentTimeMillis()<deadline) {
            // WebView's constantly updating video subtree can leave Compose's old
            // content description cached after its icon has already changed.
            if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
            device.findObject(By.desc(description))?.let { return it }
            Thread.sleep(50)
        }
        return null
    }

    @Test fun rotationRetainsBothDocumentsAndAudioSwitchWaitsForNestedFrameMute() {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        val vm = StreamifyViewModel(ApplicationProvider.getApplicationContext<Application>())
        device.setOrientationNatural()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    vm.queueStream(Stream("Game 1", "https://127.0.0.1:1/first"))
                    vm.queueStream(Stream("Game 2", "https://127.0.0.1:1/second"))
                    activity.setContent { StreamifyTheme {
                        Surface(modifier=Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), color=Color.Black, contentColor=Color.White) { MultiWatchScreen(vm) }
                    } }
                }
                assertNotNull(device.wait(Until.findObject(By.text("Game 2")), 5000))
                lateinit var original: List<WebView>
                val video = Base64.encodeToString(instrumentation.context.assets.open("multiwatch-player.mp4").use { it.readBytes() }, Base64.NO_WRAP)
                val child = """<html><body style='margin:0;background:#151923'><video muted autoplay playsinline loop style='width:100%;height:100%' src='data:video/mp4;base64,$video'></video><script>
                    window.pauseCount=0;document.querySelector('video').addEventListener('pause',()=>window.pauseCount++);
                </script></body></html>"""
                scenario.onActivity { activity ->
                    original = videos(activity.window.decorView)
                    assertEquals(2, original.size)
                }
                original.forEachIndexed { index, web ->
                    val source = "https://127.0.0.1:1/" + if (index == 0) "first" else "second"
                    waitJS(web, "document.querySelector('iframe')?.src === '$source'")
                    waitJS(web, "window.__streamifyPopupProtection === true")
                    assertEquals("Multi-watch blocks new-context popups", "true",
                        js(web, "window.open('https://ads.example.invalid/popup','_blank') === null"))
                }
                scenario.onActivity {
                    original.forEachIndexed { index, web ->
                        web.loadDataWithBaseURL("https://127.0.0.1:1/" + if(index == 0) "first" else "second",
                            """<html><body style='margin:0;background:black'><iframe style='border:0;width:100%;height:100vh'></iframe><script>
                                window.documentMarker='retained-$index';window.childHTML=${JSONObject.quote(child)};
                                document.querySelector('iframe').srcdoc=window.childHTML;
                            </script></body></html>""", "text/html", "UTF-8", null)
                    }
                }
                val videoState = "frames[0]?.document.querySelector('video')"
                original.forEach { waitJS(it, "$videoState?.readyState >= 2 && !$videoState.paused") }
                waitJS(original[0], "!$videoState.muted")
                waitJS(original[1], "$videoState.muted")
                val initialAudio = audioButton("Mute stream")
                if (initialAudio == null) {
                    capture("multiwatch-native-ack-failure.png")
                    device.dumpWindowHierarchy(File(instrumentation.targetContext.getExternalFilesDir(null), "multiwatch-native-ack-failure.xml"))
                    File(instrumentation.targetContext.getExternalFilesDir(null), "multiwatch-native-ack-failure.txt").writeText(original.map { js(it, "JSON.stringify({installed:window.__streamifyAudioInstalled,bridge:typeof window.streamifyAudioBridge,childInstalled:frames[0]?.__streamifyAudioInstalled,paused:frames[0]?.document.querySelector('video')?.paused,muted:frames[0]?.document.querySelector('video')?.muted})") }.joinToString("\n"))
                }
                assertNotNull("Initial native audio acknowledgement", initialAudio)
                // Select the second tile, then switch back to the earlier tile: this
                // specifically catches independently ordered Compose unmute effects.
                audioButton("Listen to stream")!!.click()
                waitJS(original[1], "!$videoState.muted"); waitJS(original[0], "$videoState.muted")
                assertNotNull("Second tile native audio acknowledgement", audioButton("Mute stream"))
                js(original[1], """window.originalAudio=window.__streamifySetAudible;
                    window.__streamifySetAudible=async value=>{if(!value){window.muteStarted=true;await new Promise(r=>setTimeout(r,600));}return window.originalAudio(value);};""")
                audioButton("Listen to stream")!!.click()
                waitJS(original[1], "window.muteStarted===true")
                assertEquals("New tile remains muted until the old tile acknowledges", "true", js(original[0], "$videoState.muted"))
                waitJS(original[0], "!$videoState.muted"); waitJS(original[1], "$videoState.muted")
                original.forEach { assertEquals("Switching sound preserves playing video", "0", js(it, "frames[0].pauseCount")) }
                // Replacing a late child document must re-enter the same ordered barrier.
                js(original[0], "document.querySelector('iframe').srcdoc=window.childHTML")
                waitJS(original[0], "$videoState?.readyState >= 2 && !$videoState.paused && !$videoState.muted")

                capture("multiwatch-two-portrait.png")
                device.setOrientationLeft()
                assertTrue(device.wait(Until.findObject(By.text("Game 2")), 5000) != null)
                device.waitForIdle()
                scenario.onActivity { activity ->
                    val current = videos(activity.window.decorView)
                    assertSame(original[0], current[0]); assertSame(original[1], current[1])
                    val left=IntArray(2);val right=IntArray(2)
                    current[0].getLocationOnScreen(left);current[1].getLocationOnScreen(right)
                    assertEquals(left[1],right[1]);assertTrue("Two landscape tiles are side by side",right[0]>left[0])
                }
                original.forEachIndexed { index, web ->
                    assertEquals("\"retained-$index\"", js(web, "window.documentMarker"))
                    assertEquals("No audio switch or rotation paused this video", "0", js(web, "frames[0].pauseCount"))
                    assertEquals("true", js(web, "!$videoState.paused"))
                }
                capture("multiwatch-two-landscape.png")
                device.setOrientationNatural(); device.waitForIdle()
                scenario.onActivity { activity ->
                    val current=videos(activity.window.decorView)
                    assertSame(original[0],current[0]);assertSame(original[1],current[1])
                    val top=IntArray(2);val bottom=IntArray(2)
                    current[0].getLocationOnScreen(top);current[1].getLocationOnScreen(bottom)
                    assertEquals(top[0],bottom[0]);assertTrue(bottom[1]>top[1])
                }
            }
        } finally { device.setOrientationNatural();device.unfreezeRotation();Configurator.getInstance().waitForIdleTimeout=oldIdle }
    }
}
