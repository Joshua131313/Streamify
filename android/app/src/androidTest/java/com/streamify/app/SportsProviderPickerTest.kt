package com.streamify.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.*
import com.streamify.app.player.SportsPlayerSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Production source discovery and actual anchored picker, with local-only
 * metadata/documents. No provider, Firebase account, or live video is contacted. */
@RunWith(AndroidJUnit4::class)
class SportsProviderPickerTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val timURL = "https://127.0.0.1:1/tim-main"
    private val matchoraURL = "https://matchora.to/embed/channel/836356"
    private val freeURL = "https://streamfree.top/embed/basketball/published-game1080p3"
    private val daddyURL = "https://127.0.0.1:1/daddy-advertised"

    @Test fun htmlApiResponseOffersReadableRetryAndRecoversWithoutReopeningThePlayer() {
        val now = Instant.now().truncatedTo(ChronoUnit.MINUTES)
        val game = Game("401909876", League.NBA, now.toString(), "in", "Q3 4:12",
            Team("7", "Denver Nuggets", "DEN", "", "90", ""),
            Team("9", "Golden State Warriors", "GS", "", "88", ""), "", "", "")
        val resolutions = AtomicInteger()
        PlayerActivity.sportsSessionFactoryForTests = { initial, selected ->
            SportsPlayerSession(initial, loadGames = { Schedule(listOf(game)) }, loadStreams = {
                val attempt = resolutions.incrementAndGet()
                loadSportsProviderStreams(game, fetch = { url ->
                    if (attempt > 1) fixture(url, game, now)
                    else if (url == DADDYLIVE_SCHEDULE) throw IOException("Local schedule outage")
                    else "<!doctype html><html>Service unavailable</html>"
                })
            }, selected = selected)
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            ActivityScenario.launch<PlayerActivity>(PlayerActivity.gameIntent(context, game)).use {
                required(By.text("No stream available"))
                assertFalse(device.hasObject(By.text("Field")))
                assertFalse(device.hasObject(By.textContains("java.lang")))
                assertFalse(device.hasObject(By.textContains("<!doctype")))
                capture("sports-provider-readable-retry")
                required(By.text("Try again")).click()
                required(By.desc("Choose source"))
                assertEquals(2, resolutions.get())
                capture("sports-provider-recovered-after-retry")
            }
        } finally { PlayerActivity.sportsSessionFactoryForTests = null }
    }

    @Test fun timStreamsIsDefaultAndAllPublishedProvidersCanBeChosenWithoutResettingManualChoice() {
        val now = Instant.now().truncatedTo(ChronoUnit.MINUTES)
        val game = Game("401909876", League.NBA, now.toString(), "in", "Q3 4:12",
            Team("7", "Denver Nuggets", "DEN", "", "90", ""),
            Team("9", "Golden State Warriors", "GS", "", "88", ""), "", "", "")
        val resolutions = AtomicInteger()
        lateinit var session: SportsPlayerSession
        PlayerActivity.sportsSessionFactoryForTests = { initial, selected ->
            SportsPlayerSession(initial, loadGames = { Schedule(listOf(game)) }, loadStreams = {
                resolutions.incrementAndGet()
                loadSportsProviderStreams(game, fetch = { fixture(it, game, now) })
            }, selected = selected).also { session = it }
        }
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        device.setOrientationNatural()
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            ActivityScenario.launch<PlayerActivity>(PlayerActivity.gameIntent(context, game)).use { scenario ->
                required(By.desc("Choose source"))
                var retained: WebView? = null
                scenario.onActivity { activity ->
                    retained = web(activity.window.decorView)
                    assertNotNull(retained)
                    assertEquals(timURL, session.selection?.url)
                    assertEquals("TimStreams · Main source", session.selection?.sources?.first()?.label)
                    val delegate = retained!!.webViewClient
                    retained!!.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                            WebResourceResponse("text/html", "UTF-8", "<html><body style='background:#111;color:white'>Local selected provider fixture</body></html>".byteInputStream())
                        override fun onPageStarted(view: WebView, address: String?, favicon: android.graphics.Bitmap?) = delegate.onPageStarted(view, address, favicon)
                        override fun onPageFinished(view: WebView, address: String?) = delegate.onPageFinished(view, address)
                    }
                }

                assertFalse(device.hasObject(By.text("Field")))
                required(By.desc("Choose source")).click()
                required(By.text("TimStreams · Main source"))
                required(By.text("Matchora · Published channel"))
                required(By.text("StreamFree · 1080p · Source 3"))
                required(By.text("DaddyLive · Published channel"))
                capture("sports-four-provider-source-menu")
                required(By.text("Matchora · Published channel")).click()
                assertTrue(device.wait(Until.gone(By.desc("Selected stream")), 5000))
                scenario.onActivity { assertEquals(matchoraURL, session.selection?.url); assertSame(retained, web(it.window.decorView)) }
                required(By.desc("Choose source")).click()
                required(By.text("StreamFree · 1080p · Source 3")).click()
                assertTrue(device.wait(Until.gone(By.desc("Selected stream")), 5000))
                scenario.onActivity { assertEquals(freeURL, session.selection?.url); assertSame(retained, web(it.window.decorView)) }
                runBlocking { withContext(Dispatchers.Main) { session.refresh() } }
                scenario.onActivity {
                    assertEquals("Refreshing available games must preserve the manually selected server", freeURL, session.selection?.url)
                    assertEquals("A game-list refresh must not resolve all sources again", 1, resolutions.get())
                    assertSame(retained, web(it.window.decorView))
                }
                capture("sports-manual-streamfree-choice-retained")

                required(By.desc("Choose source")).click()
                required(By.text("DaddyLive · Published channel")).click()
                assertTrue(device.wait(Until.gone(By.desc("Selected stream")), 5000))
                scenario.onActivity { assertEquals(daddyURL, session.selection?.url); assertSame(retained, web(it.window.decorView)) }
                required(By.desc("Choose source")).click()
                required(By.text("TimStreams · Main source")).click()
                assertTrue(device.wait(Until.gone(By.desc("Selected stream")), 5000))
                scenario.onActivity { assertEquals(timURL, session.selection?.url); assertSame(retained, web(it.window.decorView)) }
                capture("sports-returned-to-primary-timstreams")
            }
        } finally {
            PlayerActivity.sportsSessionFactoryForTests = null
            Configurator.getInstance().waitForIdleTimeout = oldIdle
            device.setOrientationNatural(); device.unfreezeRotation()
        }
    }

    @Test fun collegeFootballWatchFindsTimStreamsAndBothIndependentFallbacks() {
        val now=Instant.now().truncatedTo(ChronoUnit.MINUTES)
        val game=Game("401856844",League.NCAAF,now.toString(),"in","Q1",
            Team("2116","UCF Knights","UCF","","7","",streamNames=listOf("UCF")),
            Team("239","Baylor Bears","BAY","","0","",streamNames=listOf("Baylor")),"","","")
        PlayerActivity.sportsSessionFactoryForTests={initial,selected->
            assertEquals(League.NCAAF,initial.league)
            SportsPlayerSession(initial,loadGames={Schedule(listOf(game))},loadStreams={loadSportsProviderStreams(initial,fetch={fixture(it,initial,now)})},selected=selected)
        }
        val prior=Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout=100
        device.setOrientationNatural()
        try {
            ActivityScenario.launch<PlayerActivity>(PlayerActivity.gameIntent(instrumentation.targetContext,game)).use {
                required(By.desc("Choose source")).click()
                required(By.text("TimStreams · Main source"))
                required(By.text("Matchora · Published channel"))
                required(By.text("StreamFree · 1080p · Source 3"))
                capture("cfb-timstreams-matchora-streamfree")
            }
        } finally {PlayerActivity.sportsSessionFactoryForTests=null;Configurator.getInstance().waitForIdleTimeout=prior;device.setOrientationNatural();device.unfreezeRotation()}
    }

    private suspend fun fixture(url: String, game: Game, now: Instant): String {
        val timKey = "published-${game.id}"
        fun timItem() = JSONObject().put("url", timKey).put("genre", if(game.league==League.NCAAF)8 else 7).put("isevent", true).put("vip", false)
            .put("streams", JSONArray().put(JSONObject().put("url", timURL).put("name", "Main source").put("vip", false)))
        fun matchoraItem() = JSONObject().put("id", "2601717").put("league", if(game.league==League.NCAAF)"NCAA Division 1 Football" else "NBA").put("sport",if(game.league==League.NCAAF)"American Football" else "Basketball")
            .put("home", game.home.name).put("away", game.away.name).put("kickoff", now.epochSecond)
            .put("finished", false).put("channels", JSONArray().put(JSONObject()
                .put("id", "836356").put("name", "Published channel").put("lang", "English")
                .put("playing", true).put("embed_url", matchoraURL)))
        return when (url) {
            MATCHORA_SCHEDULE -> JSONObject().put("events", JSONArray().put(matchoraItem())).toString()
            "https://matchora.to/api/v1/events/2601717" -> matchoraItem().toString()
            "https://tim-streams.com/api/live-upcoming" -> {
                delay(80) // Fast secondary providers must not become the default.
                JSONObject().put("events", JSONArray().put(timItem())).toString()
            }
            "https://tim-streams.com/api/watch/$timKey" -> JSONObject().put("type", "event").put("item", timItem()).toString()
            STREAMFREE_CATALOG -> JSONObject().put("streams", JSONArray().put(JSONObject()
                .put("name", "${game.away.name} vs ${game.home.name}").put("stream_key", "published-game")
                .put("league", game.league.name).put("category", game.league.sport).put("is_external", false)
                .put("match_timestamp", now.epochSecond))).toString()
            "https://streamfree.top/api/v1/sources/published-game" -> JSONObject().put("stream_key", "published-game")
                .put("sources", JSONArray().put(if(game.league==League.NCAAF)JSONObject().put("quality","FHD").put("url","https://strmfree.st/embed/football/published-game1080p3") else "https://strmfree.st/embed/basketball/published-game1080p3")).toString()
            DADDYLIVE_SCHEDULE -> {
                val day = now.atZone(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("EEEE d MMM yyyy", Locale.ENGLISH))
                val time = now.atZone(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("HH:mm"))
                """<div class='schedule__day'><div class='schedule__dayTitle'>$day - Schedule Time UK GMT</div>
                    <div class='schedule__event'><span class='schedule__eventTitle'>NBA: ${game.away.name} vs ${game.home.name}</span>
                    <span class='schedule__time'>$time</span><div class='schedule__channels'>
                    <a href='/watch.php?id=12'>Published channel</a></div></div></div>"""
            }
            "https://thedaddy.pk/watch.php?id=12" -> "<iframe id='playerFrame' src='$daddyURL'></iframe>"
            else -> error("Local source fixtures must never request $url")
        }
    }

    private fun required(selector: BySelector): UiObject2 {
        device.waitForIdle()
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        return device.wait(Until.findObject(selector), 8000) ?: error("Missing $selector")
    }
    private fun capture(name: String) { device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png")) }
    private fun web(view: View): WebView? = if (view is WebView) view else (view as? ViewGroup)?.let { group ->
        (0 until group.childCount).firstNotNullOfOrNull { web(group.getChildAt(it)) }
    }
}
