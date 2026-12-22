package com.streamify.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.streamify.app.data.*
import com.streamify.app.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

@RunWith(AndroidJUnit4::class)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class GameCenterRefinementTest {
    private val device get()=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun game()=Game("local-game",League.NHL,Instant.now().toString(),"in","P2 8:42",
        Team("1","Boston Bruins","BOS","","91",""),Team("2","Toronto Maple Leafs","TOR","","84",""),"","", "",
        liveSituation=SportsLiveSituation(hockey=HockeySituation(5,4,"2",emptySet(),"0:42",System.currentTimeMillis())))
    private fun capture(name:String){device.takeScreenshot(File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),name+".png"))}
    @Test fun wholeCardOpensGamecastWhileTeamHoldAndPowerPlayRemainIndependent() {
        Configurator.getInstance().waitForIdleTimeout=100
        ActivityScenario.launch(DownloadTestActivity::class.java).use {scenario->
            scenario.onActivity {activity->activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;activity.setContent {
                var selected by remember {mutableStateOf(0)};var opened by remember {mutableStateOf(0)};var followed by remember {mutableStateOf(false)}
                StreamifyTheme {Surface {Column(Modifier.fillMaxSize().statusBarsPadding().semantics {testTagsAsResourceId=true}) {
                    GameCard(game(),onTeam={opened++},isFollowing={followed},toggleFollow={followed=!followed},onWatch={},select={selected++})
                    Text("Gamecast opens $selected");Text("Team info opens $opened");Text(if(followed)"Following team" else "Not following")
                }}}
            }}
            val tag=device.wait(Until.findObject(By.text("5 on 4 TOR PP 0:42")),8000)!!
            tag.click();assertNotNull(device.wait(Until.findObject(By.text("Strength timer")),3000))
            assertNotNull(device.findObject(By.text("Gamecast opens 0")))
            tag.click()
            val team=device.findObject(By.descContains("Toronto Maple Leafs, 84"))!!
            team.longClick()
            assertNotNull(device.wait(Until.findObject(By.text("Follow Toronto Maple Leafs")),3000))
            device.findObject(By.text("Follow Toronto Maple Leafs")).click()
            assertNotNull(device.wait(Until.findObject(By.text("Following team")),3000))
            assertNotNull(device.findObject(By.text("Gamecast opens 0")))
            device.findObject(By.descContains("Toronto Maple Leafs, 84")).click()
            assertNotNull(device.wait(Until.findObject(By.text("Gamecast opens 1")),3000))
            assertNotNull(device.findObject(By.text("Team info opens 0")))
            capture("game-card-refined-actions")
        }
    }
    @Test fun playersAndExpandablePeriodsUseTheGameDataTables() {
        ActivityScenario.launch(DownloadTestActivity::class.java).use {scenario->
            scenario.onActivity {activity->activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;activity.setContent {
                var players by remember {mutableStateOf(false)}
                StreamifyTheme {Surface {Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).semantics {testTagsAsResourceId=true}) {
                    Button(onClick={players=!players}){Text(if(players)"Show plays" else "Show players")}
                    if(players)GamePlayers(game(),listOf(
                        PlayerStatGroup("2:0","2","Skaters",listOf("G","A","PTS"),emptyList(),listOf(PlayerStatLine("p1","Jordan Hayes","7","C","",listOf("2","1","3"),false))),
                        PlayerStatGroup("1:0","1","Skaters",listOf("G","A","PTS"),emptyList(),listOf(PlayerStatLine("p2","Sam Rivera","22","C","",listOf("1","2","3"),false)))
                    )) else GamePlayByPlay(game(),listOf(
                        GamePlayPeriod(1,listOf(GamePlay("one",1,"8:10","First period goal","1","0","2",true))),
                        GamePlayPeriod(2,listOf(GamePlay("two",2,"5:12","Second period penalty","1","0","1",false)))
                    ))
                }}}
            }}
            assertNotNull(device.wait(Until.findObject(By.text("First period goal")),5000))
            device.findObject(By.res("game-play-group-2")).click()
            assertNotNull(device.wait(Until.findObject(By.text("Second period penalty")),3000))
            capture("game-play-by-play-periods")
            device.findObject(By.text("Show players")).click()
            assertNotNull(device.wait(Until.findObject(By.text("Jordan Hayes")),3000))
            device.wait(Until.findObject(By.res("game-players-team-1")),3000)!!.click()
            val otherPlayer=device.wait(Until.findObject(By.text("Sam Rivera")),5000)
            if(otherPlayer==null){capture("player-table-switch-failure");device.dumpWindowHierarchy(File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"player-table-switch-failure.xml"))}
            assertNotNull(otherPlayer)
            capture("game-player-statistics")
        }
    }
    @Test fun rosterUsesAlignedPlayerPositionAndNumberColumns() {
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                Column(Modifier.fillMaxSize().statusBarsPadding().semantics { testTagsAsResourceId = true }) {
                    SportsRosterTable(listOf(
                        RosterPlayer("Jordan Hayes", "7", "C", "6′ 8″", id = "p1"),
                        RosterPlayer("Sam Rivera", "22", "PG", "", id = "p2"),
                        RosterPlayer("Alex Woods", "", "", "", id = "p3")
                    ), Modifier.padding(16.dp))
                }
            } } } }
            assertNotNull(device.wait(Until.findObject(By.res("sports-team-roster")), 5000))
            listOf("PLAYER", "POS", "#", "Jordan Hayes", "Sam Rivera", "Alex Woods", "C", "PG", "7", "22").forEach {
                assertNotNull("Roster must display $it", device.findObject(By.text(it)))
            }
            val first = device.findObject(By.res("sports-roster-player-p1"))
            val second = device.findObject(By.res("sports-roster-player-p2"))
            assertEquals("Rows share one table width", first.visibleBounds.width(), second.visibleBounds.width())
            assertEquals("Position column stays aligned", device.findObject(By.text("C")).visibleBounds.left, device.findObject(By.text("PG")).visibleBounds.left)
            assertEquals("Number column stays aligned", device.findObject(By.text("7")).visibleBounds.left, device.findObject(By.text("22")).visibleBounds.left)
            assertEquals("Missing position and number use explicit dashes", 2, device.findObjects(By.text("—")).size)
            capture("team-roster-table")
        }
    }
}
