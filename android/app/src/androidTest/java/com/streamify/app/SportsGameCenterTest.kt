package com.streamify.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.streamify.app.data.*
import com.streamify.app.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** A local Compose fixture: no MainActivity, account, chat or sports network requests. */
@RunWith(AndroidJUnit4::class)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class SportsGameCenterTest {
    @Test fun compactScoreboardAlignsScoresAndKeepsIndependentTeamActions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        Configurator.getInstance().waitForIdleTimeout = 100
        val opened = AtomicInteger()
        val followed = AtomicInteger()
        val game = Game("local-center", League.NBA, "2026-10-25T22:00:00Z", "in", "Q3 7:06",
            Team("1", "Boston Celtics", "BOS", "", "105", "4-1"),
            Team("2", "Toronto Raptors", "TOR", "", "100", "3-2"), "TD Garden", "", "",
            liveSituation = SportsLiveSituation(period = 3, clock = "7:06", possessionTeamId = "2"))
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                var selected by remember { mutableStateOf(false) }
                StreamifyTheme { Surface {
                    Column(Modifier.fillMaxSize().statusBarsPadding().semantics { testTagsAsResourceId = true }, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        GameCenterScoreboard(game, isFollowing = { selected && it.id == "2" },
                            openTeam = { opened.incrementAndGet() }, follow = { selected = !selected; followed.incrementAndGet() })
                        ScoringTable(game, listOf(StatRow("Period 1", "25", "26", 1), StatRow("Period 3", "28", "29", 3)))
                        Text(if (selected) "Following Toronto" else "Not followed")
                    }
                } }
            } }
            val scoreboard = device.wait(Until.findObject(By.res("game-center-scoreboard")), 5000)
            assertNotNull(scoreboard)
            val density = instrumentation.targetContext.resources.displayMetrics.density
            assertTrue("Scoreboard remains compact", scoreboard.visibleBounds.height() < 280 * density)
            val away = device.findObject(By.res("game-center-score-2"))
            val home = device.findObject(By.res("game-center-score-1"))
            assertNotNull(away); assertNotNull(home)
            assertEquals("Score values share a trailing edge", away.visibleBounds.right, home.visibleBounds.right)
            assertNotNull(device.findObject(By.desc("Toronto Raptors possession")))
            assertFalse(device.hasObject(By.desc("Boston Celtics possession")))
            val scoring = device.findObject(By.res("game-center-scoring"))
            assertTrue("Scoring is one compact table", scoring.visibleBounds.height() < 170 * density)
            assertNotNull(device.findObject(By.text("Q3")))
            device.findObject(By.desc("Follow Toronto Raptors")).click()
            assertNotNull(device.wait(Until.findObject(By.text("Following Toronto")), 3000))
            assertEquals(1, followed.get()); assertEquals(0, opened.get())
            device.findObject(By.text("Boston Celtics")).click()
            assertEquals(1, opened.get())
            device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "game-center-compact.png"))
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                Column(Modifier.fillMaxSize().statusBarsPadding().semantics { testTagsAsResourceId = true }) {
                    GameCenterScoreboard(game.copy(state = "post", status = "Final", liveSituation = null))
                }
            } } } }
            assertNotNull(device.wait(Until.findObject(By.desc("Boston Celtics won")), 3000))
            val finalAway = device.findObject(By.res("game-center-score-2"))
            val finalHome = device.findObject(By.res("game-center-score-1"))
            assertEquals("Winner chevron must not move the final score column", finalAway.visibleBounds.right, finalHome.visibleBounds.right)
            assertFalse(device.hasObject(By.desc("Toronto Raptors possession")))
            device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "game-center-final.png"))
        }
    }
}
