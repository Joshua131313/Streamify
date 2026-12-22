package com.streamify.app

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.streamify.app.data.*
import com.streamify.app.player.SportsPlayerSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SportsPopupProtectionTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun web(view: View): WebView? = if (view is WebView) view else (view as? ViewGroup)?.let { group ->
        (0 until group.childCount).firstNotNullOfOrNull { web(group.getChildAt(it)) }
    }

    @Test fun embeddedPlayerBlocksAdsPopupFallbackAndForeignRedirectWhileControlsKeepWorking() {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clip = InstrumentationRegistry.getInstrumentation().context.assets.open("multiwatch-player.mp4")
            .use { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
        val first = Stream("Local A", "https://127.0.0.1:44443/embed/channel/1")
        val second = Stream("Local B", "https://127.0.0.1:44443/embed/channel/2")
        val game = Game("popup-local", League.NBA, Instant.now().toString(), "in", "Q3",
            Team("1", "Toronto", "TOR", "", "70", ""), Team("2", "Boston", "BOS", "", "68", ""), "", "", "")
        PlayerActivity.sportsSessionFactoryForTests = { initial, selected ->
            SportsPlayerSession(initial, loadGames = { Schedule(listOf(initial)) },
                loadStreams = { listOf(first, second) }, selected = selected)
        }
        try {
            ActivityScenario.launch<PlayerActivity>(PlayerActivity.gameIntent(context, game)).use { scenario ->
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                assertNotNull(device.wait(Until.findObject(By.desc("Choose source")), 10_000))
                var retained: WebView? = null
                scenario.onActivity { activity ->
                    retained = web(activity.window.decorView)!!
                    val delegate = retained!!.webViewClient
                    retained!!.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                            delegate.shouldOverrideUrlLoading(view, request)
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            delegate.shouldInterceptRequest(view, request)?.let { return it }
                            // All requests are local responses, including the fake ad script.
                            // The real production interceptor must block it before this branch.
                            val html = if (request.url.host == "acscdn.com") "window.adExecuted=true;"
                                else if (request.url.host == "127.0.0.1") fixture(clip)
                                else ""
                            val mime = if (request.url.host == "acscdn.com") "application/javascript" else "text/html"
                            return WebResourceResponse(mime, "UTF-8", html.byteInputStream())
                        }
                        override fun onPageStarted(view: WebView, address: String?, favicon: Bitmap?) = delegate.onPageStarted(view, address, favicon)
                        override fun onPageFinished(view: WebView, address: String?) = delegate.onPageFinished(view, address)
                    }
                }
                device.wait(Until.findObject(By.text("Reload")), 5000)!!.click()
                assertTrue(awaitJavaScript(scenario, "document.querySelectorAll('iframe').length===1"))
                assertNotNull(device.wait(Until.findObject(By.text("Local video playing")), 10_000))
                assertTrue(awaitJavaScript(scenario, "!document.querySelector('iframe').contentWindow.adExecuted"))

                tapProvider("Attempt popup")
                assertTrue(awaitJavaScript(scenario, "document.querySelector('iframe').contentDocument.getElementById('state').textContent==='Popup blocked'"))
                assertTrue(awaitJavaScript(scenario, "document.querySelector('iframe').contentDocument.querySelector('video').currentTime>0"))
                scenario.onActivity { assertSame(retained, web(it.window.decorView)) }
                tapProvider("Provider quality")
                // A changing WebView subtree may retain its old accessibility
                // text. Assert the actual result of the real control tap.
                assertTrue(awaitJavaScript(scenario, "document.querySelector('iframe').contentDocument.getElementById('state').textContent==='Quality menu visible'"))

                tapProvider("Provider fullscreen")
                assertTrue(awaitJavaScript(scenario, "!!document.querySelector('iframe').contentDocument.fullscreenElement"))
                device.pressBack()
                assertTrue(awaitJavaScript(scenario, "!document.querySelector('iframe').contentDocument.fullscreenElement"))
                assertNotNull(device.wait(Until.findObject(By.desc("Choose source")), 5000))

                device.findObject(By.desc("Playback mode")).click()
                assertTrue(awaitJavaScript(scenario, "document.querySelectorAll('iframe').length===0 && !!document.querySelector('video')"))
                device.findObject(By.desc("Choose source")).click()
                device.wait(Until.findObject(By.text("Local B")), 5000)!!.click()
                assertTrue(awaitJavaScript(scenario, "document.querySelector('iframe')?.src==='${second.url}'"))
                assertNotNull(device.wait(Until.findObject(By.text("Local video playing")), 10_000))
                scenario.onActivity { assertSame(retained, web(it.window.decorView)) }
            }
        } finally {
            PlayerActivity.sportsSessionFactoryForTests = null
            Configurator.getInstance().waitForIdleTimeout = oldIdle
            device.setOrientationNatural(); device.unfreezeRotation()
        }
    }

    private fun fixture(clip: String) = """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <script src="https://acscdn.com/script/aclib.js"></script>
        <style>html,body{margin:0;height:100%;background:#090909;color:white;font:14px sans-serif}body{display:flex;flex-direction:column}video{width:100%;flex:1;min-height:0}nav{display:flex;justify-content:center}button{min-height:44px;margin:3px}p{margin:4px;text-align:center}</style></head><body>
        <video controls playsinline muted loop preload="none" src="data:video/mp4;base64,$clip" onplay="document.getElementById('play').textContent='Local video playing'"></video>
        <p id="play">Waiting for video</p><p id="state">Provider ready</p><nav>
        <button onclick="const popup=window.open('https://ads.example.invalid/popup','_blank');const a=document.createElement('a');a.href='https://ads.example.invalid/fallback';a.target='_blank';document.body.appendChild(a);a.click();a.remove();document.getElementById('state').textContent=popup===null?'Popup blocked':'Popup opened';top.location='https://ads.example.invalid/replace'">Attempt popup</button>
        <button onclick="document.getElementById('state').textContent='Quality menu visible'">Provider quality</button>
        <button onclick="document.documentElement.requestFullscreen()">Provider fullscreen</button>
        </nav></body></html>
    """.trimIndent()

    private fun awaitJavaScript(scenario: ActivityScenario<PlayerActivity>, expression: String): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val response = CountDownLatch(1)
            var result: String? = null
            scenario.onActivity { activity -> web(activity.window.decorView)!!.evaluateJavascript(expression) { result = it; response.countDown() } }
            if (response.await(2, TimeUnit.SECONDS) && result == "true") return true
            Thread.sleep(100)
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = instrumentation.targetContext.getExternalFilesDir(null)
        device.takeScreenshot(File(directory, "sports-popup-failure.png"))
        device.dumpWindowHierarchy(File(directory, "sports-popup-failure.xml"))
        val diagnostic = CountDownLatch(1)
        scenario.onActivity { activity -> web(activity.window.decorView)?.evaluateJavascript("""
            (()=>{try{const f=document.querySelector('iframe'),d=f?f.contentDocument:document,v=d?.querySelector('video');
            return JSON.stringify({url:location.href,frame:f?.src,state:d?.getElementById('state')?.textContent,
              ad:f?.contentWindow?.adExecuted,ready:v?.readyState,paused:v?.paused,time:v?.currentTime,
              buttons:Array.from(d?.querySelectorAll('button')||[]).map(b=>{const r=b.getBoundingClientRect();return {text:b.textContent,x:r.x,y:r.y,w:r.width,h:r.height,hit:d.elementFromPoint(r.x+r.width/2,r.y+r.height/2)?.outerHTML.slice(0,180)}})});
            }catch(e){return String(e)}})()
        """.trimIndent()) { value ->
            File(directory, "sports-popup-failure.txt").writeText("$expression\n$value")
            println("SPORTS POPUP FIXTURE: $expression\n$value")
            diagnostic.countDown()
        } ?: diagnostic.countDown() }
        diagnostic.await(3, TimeUnit.SECONDS)
        return false
    }

    private fun tapProvider(label: String) {
        if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
        val button = device.wait(Until.findObject(By.text(label)), 5000)
        assertNotNull("Provider control must remain visible: $label", button)
        button!!.click()
    }
}
