package com.streamify.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.*
import com.streamify.app.ui.*
import java.io.File
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Native components with in-memory callbacks; no account or provider traffic. */
@RunWith(AndroidJUnit4::class)
class SportsFollowupDesignTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun required(selector: BySelector): UiObject2 {
        val value = device.wait(Until.findObject(selector), 5000)
        assertNotNull("Missing $selector", value)
        return value!!
    }
    private fun capture(name: String) = device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png"))
    private val away = Team("away", "Jakub Mensik", "J. Mensik", "", "1", "Seed 8")
    private val home = Team("home", "Adrian Mannarino", "A. Mannarino", "", "0", "")

    @Test fun tennisHasOnlyThreeStatusesOptionalDoublesInlineSeedAndServingRacket() {
        val toggled = AtomicBoolean(false)
        val prior = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    var doubles by remember { mutableStateOf(false) }
                    StreamifyTheme { Surface { Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                        SportsCompactToolbar(setOf(League.TENNIS), LocalDate.now(), "Live", false, false, 0,
                            chooseScope = { _, _ -> }, chooseStatus = {}, chooseDate = {}, chooseLayout = {},
                            overview = {}, channels = {}, multiWatch = {}, refresh = {}, showTennisDoubles = doubles,
                            chooseTennisDoubles = { doubles = it; toggled.set(it) })
                        TennisGameCard(Game("serve-fixture", League.TENNIS, "2026-10-28T16:45:00Z", "in", "2nd Set", home, away, "", "", "",
                            tennis = TennisMatchInfo(TennisTour.ATP, "vienna", "Vienna", discipline = "Men's Singles",
                                homeSets = listOf("4", "2"), awaySets = listOf("6", "3"), serverId = away.id)), null, select = {})
                    } } }
                } }
                required(By.text("Jakub Mensik (8)"))
                required(By.desc("Jakub Mensik serving"))
                assertNull(device.findObject(By.desc("Adrian Mannarino serving")))
                assertNull(device.findObject(By.desc("All games games")))
                assertNull(device.findObject(By.text("Seed 8")))
                required(By.desc("More sports options")).click()
                required(By.text("Display options")).click()
                val toggle = required(By.desc("Show doubles"))
                assertFalse(toggled.get())
                toggle.click()
                assertTrue(device.wait(Until.findObject(By.desc("Show doubles").checked(true)), 3000) != null)
                assertTrue(toggled.get())
                required(By.text("Done")).click()
                assertTrue(device.wait(Until.gone(By.text("Display options")), 3000))
                capture("tennis-optional-doubles-inline-seed-serve")
            }
        } finally { Configurator.getInstance().waitForIdleTimeout = prior }
    }

    @Test fun compactWhiteBasesAndStackedCountsKeepBasketballPossessionVisible() {
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                StreamifyTheme { Surface { Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GameCard(Game("baseball", League.MLB, "2026-10-28T16:00:00Z", "in", "Bot 7th",
                        home.copy(name = "Tampa Bay Rays", abbreviation = "TB", score = "2", record = ""), away.copy(name = "Milwaukee Brewers", abbreviation = "MIL", score = "2", record = ""), "", "", "",
                        baseball = BaseballLive(true, false, true, 2, 1, 1, batter = "", headshot = "", summary = "")), select = {})
                    GameCard(Game("basketball", League.NBA, "2026-10-28T16:00:00Z", "in", "Q2 8:15",
                        home.copy(name = "Houston Rockets", abbreviation = "HOU", score = "31", record = ""), away.copy(name = "Atlanta Hawks", abbreviation = "ATL", score = "34", record = ""), "", "", "",
                        liveSituation = SportsLiveSituation(possessionTeamId = away.id)), select = {})
                } } }
            } }
            required(By.desc("First base")); required(By.desc("Second base")); required(By.desc("Third base"))
            required(By.desc("2 balls")); required(By.desc("1 strike")); required(By.desc("1 out"))
            required(By.desc("Atlanta Hawks possession"))
            assertNull(device.findObject(By.desc("Houston Rockets possession")))
            capture("compact-mlb-diamond-and-basketball-possession")
        }
    }
}
