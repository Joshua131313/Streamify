package com.streamify.app

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.streamify.app.data.*
import com.streamify.app.player.SportsPlayerSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.io.File

@RunWith(AndroidJUnit4::class)
class SportsAutomaticPlaybackTest {
    private fun web(view:View):WebView?=if(view is WebView)view else (view as? ViewGroup)?.let {g->(0 until g.childCount).firstNotNullOfOrNull {web(g.getChildAt(it))}}
    private fun await(check:()->Boolean):Boolean {val end=SystemClock.elapsedRealtime()+10000;while(SystemClock.elapsedRealtime()<end){if(check())return true;Thread.sleep(100)};return false}
    @Test fun watchAutoplaysCrossOriginVideoAndHomeEntersSystemPiPWithoutFullscreen() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val source="https://127.0.0.1:44443/local"
        val game=Game("local-auto",League.NBA,Instant.now().toString(),"in","Q3",Team("1","Toronto","TOR","","70",""),Team("2","Boston","BOS","","68",""),"","","")
        val clip=InstrumentationRegistry.getInstrumentation().context.assets.open("multiwatch-player.mp4").use {Base64.encodeToString(it.readBytes(),Base64.NO_WRAP)}
        PlayerActivity.sportsSessionFactoryForTests={initial,selected->SportsPlayerSession(initial,loadGames={Schedule(listOf(initial))},loadStreams={listOf(Stream("Local",source))},selected=selected)}
        try {ActivityScenario.launch<PlayerActivity>(PlayerActivity.gameIntent(context,game)).use {scenario->
            var original:WebView?=null
            scenario.onActivity {activity->
                activity.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                original=web(activity.window.decorView)
                original!!.webViewClient=object:WebViewClient(){override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse {
                    val html=if(request.url.host=="sports-fixture.invalid")"<html><body style='margin:0;background:black;color:white'><video controls preload='none' loop playsinline onplay=\"document.getElementById('state').textContent='Local sports video playing'\" style='width:100vw;height:85vh' src='data:video/mp4;base64,$clip'></video><p id='state'>Waiting for autoplay</p></body></html>"
                        else "<html><body style='margin:0'><iframe src='https://sports-fixture.invalid/frame' allow='autoplay; picture-in-picture' style='border:0;width:100vw;height:100vh'></iframe></body></html>"
                    return WebResourceResponse("text/html","UTF-8",html.byteInputStream())
                }}
                original!!.loadUrl(source)
            }
            try {device.wait(Until.findObject(By.text("Got it")),1500)?.click()}catch(_:androidx.test.uiautomator.StaleObjectException){ /* Optional system tip already disappeared. */ }
            val started=device.wait(Until.findObject(By.text("Local sports video playing")),10000)
            if(started==null){device.takeScreenshot(File(context.getExternalFilesDir(null),"sports-autoplay-failure.png"));device.dumpWindowHierarchy(File(context.getExternalFilesDir(null),"sports-autoplay-failure.xml"));scenario.onActivity {web(it.window.decorView)?.evaluateJavascript("document.documentElement.outerHTML") {html->println("LOCAL AUTOPLAY DOCUMENT: "+html.take(4000))}}}
            assertNotNull("The actual iframe video must autoplay",started)
            device.pressHome()
            assertTrue("Home enters system PiP without using provider fullscreen",await {var pip=false;scenario.onActivity {pip=it.isInPictureInPictureMode;assertSame(original,web(it.window.decorView))};pip})
        }}finally{PlayerActivity.sportsSessionFactoryForTests=null;device.setOrientationNatural();device.unfreezeRotation()}
    }
}
