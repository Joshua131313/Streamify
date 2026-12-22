package com.streamify.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.*
import com.streamify.app.ui.*
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TennisOverviewInteractionTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun required(text: String) = device.wait(Until.findObject(By.text(text)), 5000) ?: error("Missing $text")
    private fun capture(name: String) = device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png"))

    @Test fun setsExpandIntoGamesThenPointsAndBreaks() {
        val game = Game("test", League.TENNIS, "2026-10-28T22:20:00Z", "in", "1st set",
            Team("b", "Kaylan Bigun", "Bigun", "", "0", ""), Team("a", "Mees Rottgering", "Rottgering", "", "0", ""), "", "", "")
        val sets = listOf(TennisHistorySet(1, listOf(TennisHistoryGame(1, "1–0", "Kaylan Bigun", "Mees Rottgering", true, listOf("15–0", "30–0", "40–0")))),
            TennisHistorySet(2, listOf(TennisHistoryGame(1, "Current game", "Mees Rottgering", null, false, listOf("15–0")))))
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface(Modifier.fillMaxSize()) {
                Column(Modifier.statusBarsPadding()) { TennisHistoryView(game, sets, false) {} }
            } } } }
            required("Set 1").click(); required("Game 1").click()
            required("Point 1"); required("Break"); required("Mees Rottgering won the game")
            capture("tennis-expanded-points")
            required("Game 1").click(); required("Set 2").click(); required("Current game").click()
            required("Mees Rottgering serving"); capture("tennis-current-game")
        }
    }

    @Test fun doubleTapActiveTabScrollsTheExistingViewportToTop() {
        val oldIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                    val list = rememberLazyListState(initialFirstVisibleItemIndex = 20)
                    val scope = rememberCoroutineScope()
                    Box(Modifier.fillMaxSize().statusBarsPadding()) {
                        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 110.dp)) {
                            items((0..60).toList()) { Text("Row $it", Modifier.fillMaxWidth().padding(20.dp)) }
                        }
                        StreamifyBottomBar("Home", Modifier.align(Alignment.BottomCenter), onDoubleTap = { scope.launch { list.animateScrollToItem(0) } }) {}
                    }
                } } } }
                required("Row 20")
                val target = required("Home").visibleBounds
                device.click(target.centerX(), target.centerY()); device.click(target.centerX(), target.centerY())
                required("Row 0"); capture("double-tap-tab-scrolls-home-top")
            }
        } finally { Configurator.getInstance().waitForIdleTimeout = oldIdle }
    }
}
