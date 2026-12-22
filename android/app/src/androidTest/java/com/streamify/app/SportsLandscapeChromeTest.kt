package com.streamify.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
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
import java.io.File
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class SportsLandscapeChromeTest {
    private fun web(view:View):WebView?=if(view is WebView)view else (view as? ViewGroup)?.let {g->(0 until g.childCount).firstNotNullOfOrNull {web(g.getChildAt(it))}}
    @Test fun automaticLandscapeFillsVideoAndOptionsFadeWithoutReloadingDocument() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        Configurator.getInstance().waitForIdleTimeout=100
        val game=Game("local-landscape",League.NBA,Instant.now().toString(),"in","Q3 4:12",Team("1","Toronto","TOR","","105",""),Team("2","Boston","BOS","","98",""),"","","")
        PlayerActivity.sportsSessionFactoryForTests={initial,selected->SportsPlayerSession(initial,loadGames={Schedule(listOf(initial))},loadStreams={listOf(Stream("Local source","https://127.0.0.1:1/local"))},selected=selected)}
        try {
            device.setOrientationNatural()
            ActivityScenario.launch<PlayerActivity>(PlayerActivity.gameIntent(context,game)).use {scenario->
                // A headless emulator can retain its virtual accelerometer's
                // landscape pose after unfreezing the previous test.
                scenario.onActivity {it.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}
                device.wait(Until.findObject(By.text("Got it")),1000)?.click()
                val initialSource=device.wait(Until.findObject(By.desc("Choose source")),10000)
                if(initialSource==null){device.takeScreenshot(File(context.getExternalFilesDir(null),"sports-landscape-start-failure.png"));device.dumpWindowHierarchy(File(context.getExternalFilesDir(null),"sports-landscape-start-failure.xml"))}
                assertNotNull(initialSource)
                var original:WebView?=null
                scenario.onActivity {activity->original=web(activity.window.decorView);original!!.loadDataWithBaseURL("https://127.0.0.1:1/local","<html><body style='background:#111;color:white'>Retained local sports document</body></html>","text/html","UTF-8",null)}
                scenario.onActivity {it.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED}
                device.setOrientationLeft()
                device.wait(Until.findObject(By.text("Got it")),1500)?.click()
                device.click(device.displayWidth/2,device.displayHeight/2)
                assertNotNull(device.wait(Until.findObject(By.desc("Show player options")),3000))
                var faded=false
                val idleDeadline=android.os.SystemClock.elapsedRealtime()+12000
                while(android.os.SystemClock.elapsedRealtime()<idleDeadline) {
                    // Android can post its first-use immersive tip after the
                    // rotation has completed. It covers the app's live tree.
                    try {device.findObject(By.text("Got it"))?.click()}catch(_:StaleObjectException){ /* System tip dismissed while its node was read. */ }
                    if(device.findObject(By.desc("Show player options"))==null){faded=true;break}
                    Thread.sleep(100)
                }
                if(!faded){device.takeScreenshot(File(context.getExternalFilesDir(null),"sports-landscape-idle-failure.png"));device.dumpWindowHierarchy(File(context.getExternalFilesDir(null),"sports-landscape-idle-failure.xml"))}
                assertTrue("Landscape options fade after idle",faded)
                device.click(device.displayWidth/2,device.displayHeight/2)
                val options=device.wait(Until.findObject(By.desc("Show player options")),3000)
                assertNotNull("A video touch reveals the options affordance",options)
                options!!.click()
                assertNotNull(device.wait(Until.findObject(By.desc("Choose source")),3000))
                scenario.onActivity {activity->
                    val current=web(activity.window.decorView)!!
                    assertSame(original,current)
                    assertTrue("Landscape video fills the available width",current.width>=device.displayWidth-4)
                    assertTrue("Landscape video fills the available height",current.height>=device.displayHeight-4)
                }
                device.takeScreenshot(File(context.getExternalFilesDir(null),"sports-landscape-overlay.png"))
                device.setOrientationNatural()
                assertNotNull(device.wait(Until.findObject(By.desc("Choose live game")),5000))
                scenario.onActivity {assertSame(original,web(it.window.decorView))}
            }
        }finally{PlayerActivity.sportsSessionFactoryForTests=null;device.setOrientationNatural();device.unfreezeRotation()}
    }
}
