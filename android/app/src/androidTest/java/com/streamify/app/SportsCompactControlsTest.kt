package com.streamify.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicReference

/** Local-only Compose fixture: no MainActivity, account, chat, or schedule network calls. */
@RunWith(AndroidJUnit4::class)
class SportsCompactControlsTest {
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    @Test fun statusCountsUpdateWithScopeAndKeepDateAndMenuReachable() {
        Configurator.getInstance().waitForIdleTimeout = 100
        val selectedScope = mutableStateOf<League?>(null)
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { StreamifyTheme { Surface {
                val league = selectedScope.value
                var status by remember { mutableStateOf("Live") }
                var requestedDate by remember { mutableStateOf(false) }
                Column(Modifier.fillMaxSize().systemBarsPadding()) {
                    SportsCompactToolbar(league?.let(::setOf) ?: League.entries.toSet(), LocalDate.now(), status, false, false, 0,
                        chooseScope = { chosen, _ -> selectedScope.value = chosen }, chooseStatus = { status = it }, chooseDate = { requestedDate = true }, chooseLayout = {},
                        overview = {}, channels = {}, multiWatch = {}, refresh = {},
                        statusCounts = if (league == League.NBA) mapOf("Live" to 1, "Pregame" to 0, "Upcoming" to 1, "Final" to 2)
                            else mapOf("Live" to 6, "Pregame" to 3, "Upcoming" to 4, "Final" to 12))
                    if (requestedDate) Text("Calendar requested")
                }
            } } } }
            assertCountFits("Live", 6); assertCountFits("Pregame", 3)
            scenario.onActivity { selectedScope.value = League.NBA }
            refresh()
            assertCountFits("Live", 1); assertCountFits("Pregame", 0)
            val y = required(By.desc("Live games")).visibleBounds.centerY()
            device.swipe((device.displayWidth * .58).toInt(), y, (device.displayWidth * .08).toInt(), y, 20)
            assertCountFits("Upcoming", 1); assertCountFits("Final", 2)
            required(By.desc("Final games")).click()
            device.swipe((device.displayWidth * .08).toInt(), y, (device.displayWidth * .58).toInt(), y, 20)
            required(By.desc("Live games"))
            required(By.desc("Choose sports date")).click()
            required(By.text("Calendar requested"))
            assertTrue(required(By.desc("More sports options")).isEnabled)
            screenshot("android-sports-status-counts.png")
        }
    }
    private fun assertCountFits(title: String, count: Int) {
        val node = tabControl("$title games")
        fun texts(item: UiObject2): List<String> = listOfNotNull(item.text) + item.children.flatMap(::texts)
        val rendered = texts(node).joinToString(" ")
        assertTrue("The tab label remains visible", rendered.contains(title))
        if (count > 0) assertTrue("The count appears beside its label", rendered.split(Regex("\\s+")).contains(count.toString()))
        else assertFalse("Zero counts do not show a badge", rendered.contains("0"))
        assertFalse("Counts are displayed without parentheses", rendered.contains("("))
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        val paint = android.graphics.Paint().apply {
            textSize = 12 * metrics.scaledDensity
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        val labelWidth = paint.measureText(title)
        paint.textSize = 10 * metrics.scaledDensity
        val badgeWidth = if (count > 0) maxOf(18 * metrics.density, paint.measureText(count.toString()) + 10 * metrics.density) + 6 * metrics.density else 0f
        assertTrue("The label and badge fit visually", node.visibleBounds.width() >= (labelWidth + badgeWidth) * .95f)
    }
    private class State {
        val leagues = AtomicReference(League.entries.toSet())
        val day = AtomicReference(LocalDate.now())
        val status = AtomicReference("Live")
        val following = AtomicReference(false)
        val destination = AtomicReference("")
        val followed = AtomicReference(emptySet<String>())
        val followEvents = AtomicReference(emptyList<String>())
    }

    @Test fun singleLeagueRailStatusTabsAndCalendarKeepOneScopeAndFutureDatePolicy() {
        Configurator.getInstance().waitForIdleTimeout = 100
        val state = State()
        val future = LocalDate.now().plusDays(4)
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { StreamifyTheme { Surface { Fixture(state, future) } } } }
            val live = required(By.desc("Live games"))
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            assertTrue(live.visibleBounds.height() >= 43 * density)
            assertEquals("Live", state.status.get())
            required(By.desc("NFL league")).click()
            required(By.desc("NBA league")).click()
            awaitState("Selecting NBA replaces NFL") { state.leagues.get() == setOf(League.NBA) }
            assertEquals(setOf(League.NBA), state.leagues.get())
            required(By.desc("Pregame games")).click()
            awaitState("Pregame tab activation must complete") { state.status.get() == "Pregame" }
            assertEquals("Pregame", state.status.get())
            required(By.desc("Final games")).click()
            awaitState("Final tab activation must complete") { state.status.get() == "Final" }
            assertEquals("Final", state.status.get())
            required(By.desc("Live games")).click()
            awaitState("Live tab activation must complete") { state.status.get() == "Live" }
            screenshot("android-sports-single-league-live.png")
            required(By.desc("Choose sports date")).click()
            val prefix = future.format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))
            val date = required(By.descStartsWith(prefix))
            val originalBounds = date.visibleBounds
            assertTrue(date.contentDescription.contains("NBA games"))
            required(By.text("NFL")).click()
            awaitState("Calendar NFL replaces NBA") { state.leagues.get() == setOf(League.NFL) }
            assertEquals(setOf(League.NFL), state.leagues.get())
            assertTrue(required(By.descStartsWith(prefix)).contentDescription.contains("NFL games"))
            assertFalse(required(By.descStartsWith(prefix)).contentDescription.contains("NBA games"))
            assertEquals(originalBounds, required(By.descStartsWith(prefix)).visibleBounds)
            required(By.text("NFL")).click()
            awaitState("Tapping selected calendar league restores All") { state.leagues.get() == League.entries.toSet() }
            assertEquals(League.entries.toSet(), state.leagues.get())
            required(By.text("NBA")).click()
            awaitState("Calendar NBA selects one league") { state.leagues.get() == setOf(League.NBA) }
            required(By.descStartsWith(prefix)).click()
            assertNotNull(required(By.text("Game calendar")))
            awaitState("Date selection updates while the calendar remains open") { state.day.get() == future && state.status.get() == "Upcoming" }
            required(By.text("Done")).click()
            assertTrue(device.wait(Until.gone(By.text("Game calendar")), 5000))
            assertEquals(future, state.day.get())
            assertEquals("Upcoming", state.status.get())
            assertNotNull(required(By.desc("Upcoming games")))
            diagnostics("android-sports-future-live-state", "day=${state.day.get()} status=${state.status.get()}")
            assertTrue("Live remains available on future dates", tabControl("Live games").isEnabled)
            screenshot("android-sports-future-upcoming.png")
            required(By.desc("Live games")).click()
            awaitState("Live returns to today's games") { state.day.get() == LocalDate.now() && state.status.get() == "Live" }
            refresh()
            assertEquals("Live", state.status.get())
            assertEquals("Live preserves the selected league", setOf(League.NBA), state.leagues.get())
            assertFalse(state.following.get())
            diagnostics("android-sports-today-live-state", "day=${state.day.get()} status=${state.status.get()}")
            assertTrue(tabControl("Live games").isEnabled)
            assertNotNull(required(By.desc("Pregame games")))
            required(By.desc("Followed teams")).click()
            awaitState("Followed teams activates its own scope") { state.following.get() && state.leagues.get() == League.entries.toSet() }
            assertTrue(state.following.get())
            assertEquals(League.entries.toSet(), state.leagues.get())
            required(By.desc("Choose sports date")).click()
            required(By.descStartsWith(prefix)).click()
            assertNotNull(required(By.text("Game calendar")))
            required(By.text("Done")).click()
            assertTrue(device.wait(Until.gone(By.text("Game calendar")), 5000))
            awaitState("Followed scope reaches the future date") { state.day.get() == future && state.following.get() }
            refresh()
            assertTrue(tabControl("Live games").isEnabled)
            required(By.desc("Live games")).click()
            awaitState("Live preserves Followed teams while returning today") { state.day.get() == LocalDate.now() && state.status.get() == "Live" && state.following.get() }
            refresh()
            assertEquals(League.entries.toSet(), state.leagues.get())
            screenshot("android-sports-followed-live-today.png")
            required(By.desc("NBA league")).click()
            awaitState("NBA replaces the Followed scope") { !state.following.get() && state.leagues.get() == setOf(League.NBA) }
            assertFalse(state.following.get())
            assertEquals(setOf(League.NBA), state.leagues.get())
            // Drag only the schedule's noninteractive heading. The toolbar stays still.
            val toolbarBounds = required(By.desc("Choose sports date")).visibleBounds
            val heading = required(By.desc("Sports schedule heading")).visibleBounds
            diagnostics("android-sports-before-heading-swipe", "heading=$heading day=${state.day.get()} status=${state.status.get()}")
            device.swipe((device.displayWidth * .75).toInt(), heading.centerY(), (device.displayWidth * .15).toInt(), heading.centerY(), 24)
            awaitState("Heading swipe advances exactly one day") { state.day.get() == LocalDate.now().plusDays(1) }
            refresh()
            try { assertNotNull(required(By.desc("Upcoming games"))) }
            catch (error: AssertionError) {
                diagnostics("android-sports-after-heading-swipe", "heading=$heading day=${state.day.get()} status=${state.status.get()} destination=${state.destination.get()}")
                throw error
            }
            assertEquals(LocalDate.now().plusDays(1), state.day.get())
            assertEquals(setOf(League.NBA), state.leagues.get())
            assertEquals(toolbarBounds.top, required(By.desc("Choose sports date")).visibleBounds.top)
            assertEquals("", state.destination.get())
            device.swipe((device.displayWidth * .15).toInt(), heading.centerY(), (device.displayWidth * .75).toInt(), heading.centerY(), 24)
            awaitState("Reverse heading swipe returns today") { state.day.get() == LocalDate.now() }
            refresh()
            assertNotNull(required(By.desc("Pregame games")))
            assertEquals(LocalDate.now(), state.day.get())
            device.swipe((device.displayWidth * .15).toInt(), heading.centerY(), (device.displayWidth * .75).toInt(), heading.centerY(), 24)
            awaitState("Reverse heading swipe reaches yesterday's Final results") { state.day.get() == LocalDate.now().minusDays(1) && state.status.get() == "Final" }
            required(By.desc("More sports options")).click()
            required(By.text("Sports channels")).click()
            assertNotNull(required(By.text("Destination: Channels")))
            required(By.desc("More sports options")).click()
            required(By.text("Multi-watch · 0/4")).click()
            assertNotNull(required(By.text("Destination: Multi-watch")))
        }
    }

    @Test fun calendarAllowsOnlyTwoHistoricalDaysSelectsFinalAndLiveRetainsScope() {
        Configurator.getInstance().waitForIdleTimeout = 100
        val state = State()
        val today = LocalDate.now()
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { StreamifyTheme { Surface { Fixture(state, today.minusDays(1)) } } } }
            required(By.desc("NBA league")).click()
            for (offset in listOf(1L, 2L)) {
                required(By.desc("Choose sports date")).click()
                val past = today.minusDays(offset)
                val prefix = past.format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))
                if (!device.hasObject(By.descStartsWith(prefix))) required(By.desc("Previous month")).click()
                val date = required(By.descStartsWith(prefix))
                assertTrue(date.isEnabled)
                date.click()
                awaitState("Historical date selects Final results") { state.day.get() == past && state.status.get() == "Final" }
                required(By.text("Done")).click()
                assertTrue(device.wait(Until.gone(By.text("Game calendar")), 5000))
                assertFalse(device.hasObject(By.desc("Watch TOR vs BOS")))
                assertTrue(tabControl("Live games").isEnabled)
                assertEquals(setOf(League.NBA), state.leagues.get())
                screenshot("android-sports-results-past-$offset.png")
            }
            val heading = required(By.desc("Sports schedule heading")).visibleBounds
            device.swipe((device.displayWidth * .15).toInt(), heading.centerY(), (device.displayWidth * .75).toInt(), heading.centerY(), 24)
            refresh()
            assertEquals("The two-day history boundary must hold", today.minusDays(2), state.day.get())
            required(By.desc("Live games")).click()
            awaitState("Live restores Today and selected league") { state.day.get() == today && state.status.get() == "Live" }
            assertEquals(setOf(League.NBA), state.leagues.get())
            required(By.desc("Followed teams")).click()
            required(By.desc("Choose sports date")).click()
            val prefix = today.minusDays(1).format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))
            if (!device.hasObject(By.descStartsWith(prefix))) required(By.desc("Previous month")).click()
            required(By.descStartsWith(prefix)).click()
            required(By.text("Done")).click()
            assertTrue(device.wait(Until.gone(By.text("Game calendar")), 5000))
            required(By.desc("Live games")).click()
            awaitState("Live preserves Followed teams") { state.day.get() == today && state.status.get() == "Live" && state.following.get() }
            screenshot("android-sports-history-to-followed-live.png")
        }
    }

    @Test fun teamHoldsAreIndependentCancelDoesNotNavigateAndWatchIsRightOfTrack() {
        val state = State()
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { StreamifyTheme { Surface { Fixture(state, LocalDate.now().plusDays(4)) } } } }
            required(By.desc("NBA league")).click()
            val home = required(By.descStartsWith("Boston Harbor, "))
            val away = required(By.descStartsWith("Toronto Towers, "))
            val awayBounds = away.visibleBounds
            assertFalse(device.hasObject(By.text("NBA League Pass")))
            val watch = required(By.desc("Watch TOR vs BOS"))
            val track = required(By.text("Track game"))
            assertFalse("The whole card opens Game Center without another Gamecast button", device.hasObject(By.text("Gamecast")))
            assertTrue(watch.visibleBounds.centerX() > track.visibleBounds.centerX())
            home.longClick()
            assertNotNull(required(By.text("Follow Boston Harbor")))
            assertFalse(device.hasObject(By.text("Follow Toronto Towers")))
            assertEquals("", state.destination.get())
            screenshot("android-sports-home-team-hold.png")
            device.pressBack()
            assertTrue(device.wait(Until.gone(By.text("Follow Boston Harbor")), 5000))
            assertEquals(awayBounds, required(By.descStartsWith("Toronto Towers, ")).visibleBounds)
            assertEquals("", state.destination.get())
            required(By.descStartsWith("Toronto Towers, ")).longClick()
            assertNotNull(required(By.text("Follow Toronto Towers")))
            assertFalse(device.hasObject(By.text("Follow Boston Harbor")))
            val followChoice = required(By.text("Follow Toronto Towers"))
            diagnostics("android-sports-before-away-follow", "choiceBounds=${followChoice.visibleBounds}")
            followChoice.click()
            assertTrue(device.wait(Until.gone(By.text("Follow Toronto Towers")), 5000))
            try {
                awaitState("Following must update the chosen team") { state.followed.get() == setOf("away") }
            } catch (error: AssertionError) {
                diagnostics("android-sports-after-away-follow", "events=${state.followEvents.get()} followed=${state.followed.get()} destination=${state.destination.get()}")
                throw error
            }
            assertEquals(setOf("away"), state.followed.get())
            required(By.descStartsWith("Boston Harbor, ")).click()
            assertNotNull(required(By.text("Destination: Game Center")))
            required(By.descStartsWith("Boston Harbor, ")).longClick()
            required(By.text("View Boston Harbor")).click()
            assertNotNull(required(By.text("Destination: Boston Harbor")))
            required(By.descStartsWith("Toronto Towers, ")).longClick()
            required(By.text("Unfollow Toronto Towers")).click()
            assertTrue(device.wait(Until.gone(By.text("Unfollow Toronto Towers")), 5000))
            awaitState("Unfollowing must remove the chosen team") { state.followed.get().isEmpty() }
            assertTrue(state.followed.get().isEmpty())
            required(By.desc("NBA, Toronto Towers vs Boston Harbor, Game Center")).click()
            assertNotNull(required(By.text("Destination: Game Center")))
            required(By.desc("Watch TOR vs BOS")).click()
            assertNotNull(required(By.text("Destination: Watch")))
        }
    }

    @Test fun footballFieldsFlipTogetherWhenPossessionChanges() {
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                var homeBall by remember { mutableStateOf(true) }
                Column(Modifier.fillMaxSize().systemBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (league in listOf(League.NFL, League.NCAAF)) {
                        Text(league.name)
                        val game = fixtureGame(league)
                        SportsLiveSituationStrip(game.copy(liveSituation = game.liveSituation!!.copy(
                            possessionTeamId = if (homeBall) "home" else "away", fieldProgress = if (homeBall) .46 else .54)))
                    }
                    androidx.compose.material3.Button(onClick = { homeBall = !homeBall }) { Text("Switch possession") }
                }
            } } } }
            required(By.descContains("advancing left"))
            assertEquals(2, device.findObjects(By.descContains("advancing left")).size)
            screenshot("football-home-left.png")
            required(By.text("Switch possession")).click()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
            required(By.descContains("advancing right"))
            assertEquals(2, device.findObjects(By.descContains("advancing right")).size)
            screenshot("football-away-right.png")
        }
    }

    @Test fun footballFieldAndBaseballDiamondRenderKnownDataAtRealFieldPositions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("streamify", android.content.Context.MODE_PRIVATE)
        val originalTheme = prefs.getString("theme", "Dark")
        val appearance = InstrumentationRegistry.getArguments().getString("appearance") ?: "Dark"
        prefs.edit().putString("theme", appearance).commit()
        try {
        val baseballGame = mutableStateOf(fixtureGame(League.MLB))
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                LazyColumn(Modifier.fillMaxSize().systemBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { GameCard(fixtureGame(League.NFL)) {} }
                    item { GameCard(baseballGame.value) {} }
                }
            } } } }
            assertNotNull(required(By.descStartsWith("Football field: 46 yards")))
            val first = required(By.desc("First base")).visibleBounds
            val second = required(By.desc("Second base")).visibleBounds
            val third = required(By.desc("Third base")).visibleBounds
            assertTrue(first.centerX() > second.centerX())
            assertTrue(third.centerX() < second.centerX())
            assertEquals(first.centerY(), third.centerY())
            assertTrue(second.centerY() < first.centerY())
            assertEquals((first.centerX() - second.centerX()).toDouble(), (second.centerX() - third.centerX()).toDouble(), 2.0)
            assertFalse(device.hasObject(By.desc("Home plate")))
            val balls = required(By.desc("2 balls")).visibleBounds
            val strikes = required(By.desc("1 strike")).visibleBounds
            val outs = required(By.desc("1 out")).visibleBounds
            assertTrue(balls.centerY() < strikes.centerY())
            assertTrue(strikes.centerY() < outs.centerY())
            val diamond = required(By.desc("Baseball diamond")).visibleBounds
            val watch = device.findObjects(By.desc("Watch TOR vs BOS")).last().visibleBounds
            val inline = diamond.top >= watch.top && diamond.bottom <= watch.bottom
            assertTrue("Baseball context stays alongside or above the actions", inline || diamond.bottom <= watch.top)
            assertFalse(android.graphics.Rect.intersects(diamond, watch))
            if (inline) assertTrue(diamond.right < watch.left)
            assertFalse(device.hasObject(By.text("Balls")))
            assertFalse(device.hasObject(By.text("Strikes")))
            assertFalse(device.hasObject(By.text("Outs")))
            screenshot("android-sports-football-and-baseball-${appearance.lowercase()}.png")
            scenario.onActivity {
                baseballGame.value = baseballGame.value.copy(baseball = baseballGame.value.baseball!!.copy(
                    first = false, second = true, third = false, balls = 0, strikes = 2, outs = 0))
            }
            refresh()
            assertNotNull(required(By.desc("0 balls")))
            assertNotNull(required(By.desc("2 strikes")))
            assertNotNull(required(By.desc("0 outs")))
            screenshot("android-baseball-runner-on-second-no-outs-${appearance.lowercase()}.png")
            scenario.onActivity {
                baseballGame.value = baseballGame.value.copy(baseball = baseballGame.value.baseball!!.copy(outs = 2))
            }
            refresh()
            assertNotNull(required(By.desc("2 outs")))
            screenshot("android-baseball-two-outs-${appearance.lowercase()}.png")
        }
        } finally { prefs.edit().putString("theme", originalTheme).commit() }
    }

    @Test fun hockeyStrengthDetailsStayClearOfCardActions() {
        val base = fixtureGame(League.NHL)
        val game = base.copy(status = "P3 02:18", liveSituation = base.liveSituation!!.copy(period = 3,
            hockey = HockeySituation(5, 3, "away", setOf("home"), "0:42", 0)))
        var navigations = 0
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                LazyColumn(Modifier.fillMaxSize().systemBarsPadding(), contentPadding = PaddingValues(vertical = 16.dp)) {
                    item { GameCard(game) { navigations++ } }
                }
            } } } }
            val tag = required(By.desc("5 on 3 TOR PP BOS EN 0:42"))
            val watch = required(By.desc("Watch TOR vs BOS"))
            assertFalse(android.graphics.Rect.intersects(tag.visibleBounds, watch.visibleBounds))
            screenshot("android-spotlight-nhl-strength-collapsed.png")
            tag.click()
            val timer = required(By.text("Strength timer"))
            val expandedWatch = required(By.desc("Watch TOR vs BOS"))
            assertTrue("Expanded details sit above the actions", timer.visibleBounds.bottom < expandedWatch.visibleBounds.top)
            assertTrue(expandedWatch.visibleBounds.right <= device.displayWidth - 8)
            assertEquals("Expanding strength must not open Game Center", 0, navigations)
            screenshot("android-spotlight-nhl-strength-expanded.png")
            required(By.desc("5 on 3 TOR PP BOS EN 0:42")).click()
            assertTrue(device.wait(Until.gone(By.text("Strength timer")), 5000))
            assertEquals(0, navigations)
        }
    }

    @Composable private fun Fixture(state: State, target: LocalDate) {
        var leagues by remember { mutableStateOf(League.entries.toSet()) }
        var day by remember { mutableStateOf(LocalDate.now()) }
        var status by remember { mutableStateOf("Live") }
        var following by remember { mutableStateOf(false) }
        var layout by remember { mutableStateOf("List") }
        var calendar by remember { mutableStateOf(false) }
        var destination by remember { mutableStateOf("") }
        var followed by remember { mutableStateOf(emptySet<String>()) }
        fun chooseDay(value: LocalDate) { day = value; status = sportsStatusForSelectedDay(value) }
        // Observe in composition: reads made only inside the child callback or
        // SideEffect do not invalidate this fixture's publication effect.
        val renderedFollowed = followed
        SideEffect { state.leagues.set(leagues); state.day.set(day); state.status.set(status); state.following.set(following); state.destination.set(destination); state.followed.set(renderedFollowed) }
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            SportsCompactToolbar(leagues, day, status, following, false, 0, layout,
                chooseScope = { league, favorites -> leagues = league?.let(::setOf) ?: League.entries.toSet(); following = favorites },
                chooseStatus = { if (it == "Live") chooseDay(LocalDate.now()) else status = it }, chooseDate = { calendar = true }, chooseLayout = { layout = it },
                overview = { destination = "League overview" }, channels = { destination = "Channels" }, multiWatch = { destination = "Multi-watch" }, refresh = {})
            SportsDaySwipeRegion(day, true, ::chooseDay) { swipeModifier ->
                Column(swipeModifier) {
                    SportsScheduleHeading(if (following) "Followed teams" else leagues.singleOrNull()?.name ?: "All leagues", 1, status)
                    Spacer(Modifier.height(8.dp))
                    val game = fixtureGame(leagues.singleOrNull() ?: League.NBA).let {
                        if (day < LocalDate.now()) it.copy(date = day.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toString(), state = "post", status = "Final") else it
                    }
                    GameCard(game,
                        onTeam = { destination = it.name }, isFollowing = { it.id in followed },
                        toggleFollow = { state.followEvents.set(state.followEvents.get() + it.id); followed = if (it.id in followed) followed - it.id else followed + it.id }, onWatch = { destination = "Watch" }) { destination = "Game Center" }
                    Text("Destination: $destination", Modifier.padding(20.dp))
                }
            }
        }
        if (calendar) SportsDateSheet(day, leagues, false, { calendar = false }, { chooseDay(it) },
            changeLeagues = { leagues = it; following = false }, loadEvents = { CalendarEvents(mapOf(target to setOf(League.NFL, League.NBA, League.NCAAF)), emptySet()) })
    }

    private fun fixtureGame(league: League): Game = Game("compact", league, "2026-10-01T16:00Z", "in", "Q4 02:18",
        Team("home", "Boston Harbor", "BOS", "", "105", "", primaryColorHex = "13294B"),
        Team("away", "Toronto Towers", "TOR", "", "100", "", primaryColorHex = "BF0D3E"), "", if (league == League.NBA) "NBA League Pass" else "", "",
        baseball = if (league == League.MLB) BaseballLive(true, false, true, 2, 1, 1, "", "", "", inning = 7, half = BaseballInningHalf.BOTTOM) else null,
        liveSituation = SportsLiveSituation(period = 4, clock = "02:18", possessionTeamId = "home", downDistance = if (league.sport == "football") "3rd & 3" else null,
            fieldPosition = if (league.sport == "football") "BOS 46" else null, fieldProgress = if (league.sport == "football") .46 else null))

    private fun required(selector: BySelector): UiObject2 = device.wait(Until.findObject(selector), 5000) ?: throw AssertionError("Missing $selector")
    private fun tabControl(description: String): UiObject2 {
        // Compose can expose the description on the clickable node when enabled,
        // and as its semantic child when disabled. Inspect the actual owner.
        var node = required(By.desc(description))
        repeat(6) {
            // Accessibility suppresses the click action for an already-selected
            // tab, while keeping its selected/enabled state on that same owner.
            if (node.isClickable || node.isSelected || !node.isEnabled) return node
            node = node.parent ?: throw AssertionError("No control owns $description")
        }
        throw AssertionError("No clickable control owns $description")
    }
    private fun awaitState(message: String, condition: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 5000
        while (!condition() && android.os.SystemClock.uptimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            android.os.SystemClock.sleep(25)
        }
        assertTrue(message, condition())
    }
    private fun screenshot(name: String) { device.takeScreenshot(File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), name)) }
    private fun diagnostics(name: String, state: String) {
        val folder = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
        device.takeScreenshot(File(folder, "$name.png"))
        device.dumpWindowHierarchy(File(folder, "$name.xml"))
        File(folder, "$name.txt").writeText(state)
    }
    private fun refresh() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        device.waitForIdle()
        // UiAutomator can retain old Compose labels after an in-place day swipe.
        if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
    }
}
