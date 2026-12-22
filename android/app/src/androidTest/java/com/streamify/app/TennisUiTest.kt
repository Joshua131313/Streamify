package com.streamify.app

import android.content.pm.ActivityInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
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

/** Production tour picker, grouping and card/scoreboard components with local
 * callbacks only: no ViewModel, account, provider, or network is created. */
@RunWith(AndroidJUnit4::class)
class TennisUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun capture(name: String) = device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png"))
    private fun game(id: String, tour: TennisTour, tournament: String, away: String, home: String, doubles: Boolean = false) =
        Game(id, League.TENNIS, "2026-10-28T12:00:00Z", "post", "Final",
            Team("$id-home", home, home, "", "2", ""), Team("$id-away", away, away, "", "1", ""), "Court 1", "", "",
            tennis = TennisMatchInfo(tour, tournament, tournament, "Round of 16", if (doubles) "Doubles" else "Singles",
                homeSets = listOf("6", "3", "6"), awaySets = listOf("4", "6", "2"), winnerId = "$id-home"))

    @Test fun allToursGroupByTournamentAndFilteringKeepsCardsAndDetailSetScores() {
        val priorIdle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 100
        val games = listOf(
            game("espn-atp-1", TennisTour.ATP, "Vienna Open", "Taylor Fritz", "Jannik Sinner"),
            game("espn-wta-2", TennisTour.WTA, "Tokyo Open", "Maya Joint", "Cristina Bucsa"),
            game("challenger-3", TennisTour.CHALLENGER, "Seoul Challenger", "Reynolds / Watt", "Kwon / Chung", true))
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    activity.setContent {
                        var tour by remember { mutableStateOf<TennisTour?>(null) }
                        var selected by remember { mutableStateOf<Game?>(null) }
                        StreamifyTheme { Surface {
                            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                                if (selected == null) {
                                    Text("Tennis", Modifier.padding(16.dp), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                    TennisTourPicker(tour) { tour = it }
                                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                                        groupTennisGames(games).filter { tour == null || it.tour == tour }.forEach { group ->
                                            item { Text(group.tour.title, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge) }
                                            item { Text(group.title, Modifier.padding(horizontal = 16.dp), color = Muted) }
                                            items(group.games, key = { it.key }) { current -> TennisGameCard(current, null, select = { selected = current }) }
                                        }
                                    }
                                } else {
                                    TextButton(onClick = { selected = null }) { Text("Back to tennis") }
                                    Text("Match center", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                                    Text(selected!!.tennis!!.tournamentName, Modifier.padding(16.dp))
                                    Column(Modifier.padding(horizontal = 16.dp)) { TennisScoreboard(selected!!, null) }
                                }
                            }
                        } }
                    }
                }
                assertNotNull(device.wait(Until.findObject(By.text("Vienna Open")), 5000))
                assertNotNull(device.findObject(By.text("Tokyo Open")))
                capture("tennis-all-tours")
                device.findObjects(By.text("WTA")).first().click()
                assertNotNull(device.wait(Until.findObject(By.text("Cristina Bucsa")), 5000))
                assertTrue(device.wait(Until.gone(By.text("Vienna Open")), 3000))
                capture("tennis-wta-filter")
                device.findObjects(By.text("Challenger")).first().click()
                assertNotNull(device.wait(Until.findObject(By.text("Seoul Challenger")), 5000))
                assertNotNull(device.findObject(By.text("Kwon / Chung")))
                assertTrue(device.wait(Until.gone(By.text("Cristina Bucsa")), 3000))
                capture("tennis-challenger-doubles")
                device.findObject(By.text("Kwon / Chung")).click()
                assertNotNull(device.wait(Until.findObject(By.text("Match center")), 5000))
                assertFalse(device.hasObject(By.text("PLAYER")))
                assertFalse(device.hasObject(By.text("SETS")))
                assertNotNull(device.findObject(By.text("Reynolds / Watt")))
                assertTrue(device.findObjects(By.text("6")).isNotEmpty())
                assertNotNull(device.findObject(By.desc("Kwon / Chung won")))
                capture("tennis-match-set-scoreboard")
                device.findObject(By.text("Back to tennis")).click()
                device.wait(Until.findObject(By.text("All tours")), 5000)!!.click()
                assertNotNull(device.wait(Until.findObject(By.text("Vienna Open")), 5000))
            }
        } finally { Configurator.getInstance().waitForIdleTimeout = priorIdle; device.setOrientationNatural(); device.unfreezeRotation() }
    }
}
