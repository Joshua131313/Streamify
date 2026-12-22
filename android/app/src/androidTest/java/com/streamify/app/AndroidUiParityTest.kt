package com.streamify.app

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.streamify.app.data.*
import com.streamify.app.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.time.LocalDate

/** Real Compose screens, local JSON and isolated guest state. No sign-ins, backend calls or media playback. */
@RunWith(AndroidJUnit4::class)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class AndroidUiParityTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val density get() = instrumentation.targetContext.resources.displayMetrics.density

    @Before fun configureUi() { Configurator.getInstance().waitForIdleTimeout = 100 }

    private class IsolatedContext(context: Context) : ContextWrapper(context) {
        private val prefix = "ui-parity-${UUID.randomUUID()}-"
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = baseContext.getSharedPreferences(prefix + name, mode)
    }

    private class NoNetworkBackend : ProfileSyncBackend {
        val calls = AtomicInteger()
        private fun forbidden(): Nothing { calls.incrementAndGet(); error("UI fixtures must not contact a profile backend") }
        override suspend fun load(uid: String): ProfileCloudDocument? = forbidden()
        override suspend fun create(uid: String, payload: ProfileCloudPayload): ProfileCloudDocument = forbidden()
        override suspend fun commit(uid: String, revision: Long, payload: ProfileCloudPayload): ProfileCloudDocument = forbidden()
    }

    private class Session(val app: FirebaseApp, val db: FirebaseFirestore, val accounts: AccountRepository,
                          val backend: NoNetworkBackend, val vm: StreamifyViewModel, val owners: ViewModelStore) {
        suspend fun close() {
            try {
                withContext(Dispatchers.Main) { owners.clear() }
                accounts.close()
                db.terminate().await()
                assertNull("No authentication is performed by these fixtures", accounts.auth.currentUser)
                assertEquals("Guest UI must never contact the profile backend", 0, backend.calls.get())
            } finally { app.delete() }
        }
    }

    private suspend fun session(scheduleLoader: (suspend (League, LocalDate) -> Schedule)? = null, clock: () -> Long = System::currentTimeMillis,
        liveLoader: suspend (List<Game>, LocalDate, Boolean) -> List<Game> = { games, _, _ -> games }): Session = withContext(Dispatchers.Main) {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val fixtureID = UUID.randomUUID().toString().replace("-", "")
        // Firebase Auth's emulator registry is keyed by API key, independently
        // of the named FirebaseApp. Reusing a key can retain a deleted app.
        val app = FirebaseApp.initializeApp(application, FirebaseOptions.Builder().setProjectId("demo-ui-${fixtureID.take(12)}")
            .setApplicationId("1:123456789:android:$fixtureID").setApiKey("demo-local-$fixtureID").build(), "ui-parity-$fixtureID")
        check(app.options.projectId!!.startsWith("demo-"))
        // Guard against accidental future SDK calls as well as the fail-on-contact profile backend.
        val auth = FirebaseAuth.getInstance(app).also { it.useEmulator("127.0.0.1", 65530) }
        val db = FirebaseFirestore.getInstance(app).also { it.useEmulator("127.0.0.1", 65530) }
        val store = LocalStore(IsolatedContext(application)) { auth.currentUser?.takeUnless { it.isAnonymous }?.uid }
        store.tmdbKey = "local-json-only"
        val backend = NoNetworkBackend()
        val profiles = ProfileRepository(store, auth, backend)
        profiles.select(profiles.state.value.activeID)
        store.liveTeamAlerts = false
        val accounts = AccountRepository(auth, db, store, profiles) { id, type -> Media(id, type, "Local title") }
        val repository = StreamifyRepository(store, scheduleLoader = scheduleLoader, liveLoader = liveLoader) { url, _ -> fixtureJson(URI(url).path.removePrefix("/3/")) }
        val vm = StreamifyViewModel(application, accounts, repository, clock)
        val owners = ViewModelStore().also { it.put("ui-parity", vm) }
        Session(app, db, accounts, backend, vm, owners)
    }

    @Test fun searchOpensFromTheFieldHidesRootBarWhileFocusedAndRestoresItOnClose() = runBlocking {
        val session = session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> session.vm.tab = "Browse"; activity.setContent { StreamifyTheme { StreamifyApp(session.vm) } } }
                required(By.text("My list"))
                val origin = required(By.text("Search movies, series & anime")).visibleBounds
                required(By.text("Search movies, series & anime")).click()
                required(By.desc("Close search"))
                required(By.text("Cancel")); required(By.text("All"))
                val input = required(By.clazz("android.widget.EditText").focused(true))
                input.click()
                assertTrue("The dedicated search field receives focus", input.isFocused)
                assertTrue("Root navigation stays hidden while search has focus", device.wait(Until.gone(By.text("My list")), 5000))
                assertTrue("Search opens near the top, above its originating browse field", input.visibleBounds.top < origin.top)
                input.text = "Fixture"
                refresh()
                withContext(Dispatchers.Main) { assertEquals("Fixture", session.vm.query); assertTrue(session.vm.catalogSearchOpen) }
                required(By.text("Fixture Horizon"))
                required(By.text("Series")).click()
                refresh()
                assertEquals("Changing the search scope keeps the typed title", "Fixture", required(By.clazz("android.widget.EditText")).text)
                withContext(Dispatchers.Main) { assertFalse(session.vm.browseAll); assertEquals(MediaType.TV, session.vm.browseType) }
                required(By.text("All")).click()
                capture("android-catalog-search-dialog")
                required(By.desc("Close search")).click()
                assertTrue(device.wait(Until.gone(By.desc("Close search")), 5000))
                required(By.text("My list"))
                withContext(Dispatchers.Main) { assertFalse(session.vm.catalogSearchOpen); assertEquals("", session.vm.query) }
                capture("android-catalog-search-return")
            }
        } finally { session.close() }
        Unit
    }

    @Test fun browseByProviderFollowsTopTenAndOpensTheIndependentBrowseFilter() = runBlocking {
        val session = session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    session.vm.tab = "Home"
                    session.vm.loadHome()
                    activity.setContent { StreamifyTheme { StreamifyApp(session.vm) } }
                }
                required(By.text("Shows"))
                var sawAdjacentShelves = false
                for (attempt in 0 until 14) {
                    val top = device.findObject(By.text("TOP 10 Today"))
                    val browse = device.findObject(By.text("Browse by Provider"))
                    if (top != null && browse != null) {
                        assertTrue(top.visibleBounds.top < browse.visibleBounds.top)
                        device.findObject(By.text("Popular movies"))?.let { popular ->
                            assertTrue(browse.visibleBounds.top < popular.visibleBounds.top)
                        }
                        sawAdjacentShelves = true
                        break
                    }
                    device.swipe(device.displayWidth / 2, (device.displayHeight * .72f).toInt(),
                        device.displayWidth / 2, (device.displayHeight * .52f).toInt(), 24)
                    refresh()
                }
                assertTrue("The provider shelf should appear just below Top 10", sawAdjacentShelves)
                scrollUntil(By.desc("Amazon Prime Video")).click()
                required(By.text("Search movies, series & anime"))
                required(By.text("Amazon Prime Video"))
                withContext(Dispatchers.Main) {
                    assertEquals("Browse", session.vm.tab)
                    assertEquals(9, session.vm.browseProvider)
                    assertFalse(session.vm.catalogSearchOpen)
                }
                device.pressBack()
                scrollUntil(By.text("Trending Today"))
                scrollUntil(By.text("Only on Netflix"))
                scrollUntil(By.desc("Disney Plus")).click()
                required(By.text("Only on Disney Plus"))
                withContext(Dispatchers.Main) {
                    assertEquals("Home", session.vm.tab)
                    assertEquals(9, session.vm.browseProvider)
                }
            }
        } finally { session.close() }
    }

    @Test fun bottomSearchTabStaysUnfocusedAndHeaderSearchExplicitlyOpensInput() = runBlocking {
        val session=session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { StreamifyTheme { StreamifyApp(session.vm) } } }
                repeat(2) {
                    required(By.text("Search")).click()
                    required(By.text("Search movies, series & anime"))
                    assertFalse(device.hasObject(By.clazz("android.widget.EditText").focused(true)))
                    withContext(Dispatchers.Main) { assertFalse(session.vm.catalogSearchOpen) }
                    required(By.desc("Search")).click()
                    required(By.desc("Close search"))
                    required(By.clazz("android.widget.EditText").focused(true)).text="Temporary search"
                    required(By.desc("Close search")).click()
                    required(By.text("My list"))
                    required(By.text("Search movies, series & anime"))
                    withContext(Dispatchers.Main){assertEquals("",session.vm.query)}
                    required(By.text("Home")).click()
                }
            }
        } finally { session.close() }
        Unit
    }

    @Test fun leagueSwitchesKeepUiResponsiveAndDoNotRestartFreshRequests() = runBlocking {
        val calls=ConcurrentHashMap<League,AtomicInteger>()
        val blockedMain=AtomicBoolean()
        fun checkMainCanRespond() {
            val heartbeat=CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post { heartbeat.countDown() }
            if(!heartbeat.await(1500,TimeUnit.MILLISECONDS))blockedMain.set(true)
        }
        val session=session(scheduleLoader={ league,day ->
            calls.computeIfAbsent(league){AtomicInteger()}.incrementAndGet()
            checkMainCanRespond()
            kotlinx.coroutines.delay(250)
            Schedule(listOf(liveFixture(league,day)))
        },liveLoader={ games,_,_ -> checkMainCanRespond();games })
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> session.vm.tab="Sports";session.vm.chooseLeague(League.NHL);activity.setContent { StreamifyTheme { StreamifyApp(session.vm) } } }
                required(By.text("Toronto Maple Leafs"))
                listOf(League.NBA,League.WNBA,League.NFL,League.NCAAF).forEach { league ->
                    required(By.desc("${league.displayName} league")).click()
                    required(By.text(liveFixture(league,LocalDate.now()).away.name))
                    assertEquals("A league tap starts one request, not a lifecycle cancel/restart",1,calls[league]?.get())
                }
                repeat(12) { index ->
                    val league=if(index%2==0)League.NBA else League.NFL
                    required(By.desc("${league.displayName} league")).click()
                }
                required(By.text("Dallas Cowboys"))
                required(By.text("Search")).click()
                required(By.text("Search movies, series & anime"))
                required(By.text("Sports")).click()
                required(By.text("Dallas Cowboys"))
                assertFalse("Schedule parsing and live enrichment must leave the UI thread responsive",blockedMain.get())
                assertEquals(1,calls[League.NBA]?.get());assertEquals(1,calls[League.NFL]?.get())
            }
        } finally { session.close() }
        Unit
    }

    @Test fun teamPageFollowUpdatesImmediatelyAndPersistsAfterReturning() = runBlocking {
        val session=session()
        val team=liveFixture(League.NBA,LocalDate.now()).away
        val destination=Destination.TeamDetail(League.NBA,team)
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                fun showTeam(){scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                    TeamScreen(destination,session.vm,loadProfile={_,_->TeamProfile(team,"","",emptyList(),emptyList(),false,false)})
                } } } }}
                showTeam()
                required(By.text("Follow team")).click()
                required(By.text("Following"))
                withContext(Dispatchers.Main){assertTrue(session.vm.store.favorites.contains("nba:${team.id}"))}
                capture("android-team-following-updates-immediately")
                showTeam()
                required(By.text("Following")).click()
                required(By.text("Follow team"))
                withContext(Dispatchers.Main){assertFalse(session.vm.store.favorites.contains("nba:${team.id}"))}
            }
        }finally{session.close()}
        Unit
    }

    @Test fun historyThumbnailResumesAndKeepsProgressAndTitleActionsIndependent() {
        ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface {
                var details by remember { mutableIntStateOf(0) }
                var resumed by remember { mutableIntStateOf(0) }
                var actions by remember { mutableIntStateOf(0) }
                val entry = History(Media(102, MediaType.TV, "Local history"), season = 2, episode = 3,
                    positionSeconds = 300.0, durationSeconds = 1200.0)
                Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp)) {
                    WatchHistoryRow(entry, { details++ }, { resumed++ }, { actions++ }, rememberMediaCardSource(entry.media))
                    Text("Details $details · Resume $resumed · Actions $actions")
                }
            } } } }
            required(By.text("S2 · E3 · 15 min left"))
            val thumbnail = required(By.desc("Resume Local history"))
            val bounds = thumbnail.visibleBounds
            assertEquals("Thumbnail uses the compact landscape width", 128 * density, bounds.width().toFloat(), 2f)
            assertEquals("Thumbnail uses the compact landscape height", 72 * density, bounds.height().toFloat(), 2f)
            val screenshot = capture("android-history-compact-progress")
            val bitmap = BitmapFactory.decodeFile(screenshot.path)
            try {
                val y = bounds.bottom - (7.5f * density).toInt()
                fun redAt(fraction: Float): Boolean {
                    val x = bounds.left + (8 * density + (bounds.width() - 16 * density) * fraction).toInt()
                    val pixel = bitmap.getPixel(x, y)
                    return android.graphics.Color.red(pixel) > android.graphics.Color.green(pixel) + 60 && android.graphics.Color.red(pixel) > android.graphics.Color.blue(pixel) + 40
                }
                assertTrue("The watched quarter is visibly filled", redAt(.12f))
                assertFalse("The remaining progress track is unfilled", redAt(.70f))
            } finally { bitmap.recycle() }
            thumbnail.click()
            required(By.text("Details 0 · Resume 1 · Actions 0"))
            required(By.text("Local history")).click()
            required(By.text("Details 1 · Resume 1 · Actions 0"))
            required(By.desc("Resume Local history")).longClick()
            required(By.text("Details 1 · Resume 1 · Actions 1"))
            required(By.desc("Actions for Local history")).click()
            required(By.text("Details 1 · Resume 1 · Actions 2"))
        }
    }

    @Test fun genresUseEqualColumnsAndAccountOffersEmailAndGoogle() = runBlocking {
        val session = session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface(Modifier.fillMaxSize().statusBarsPadding()) {
                    PreferencesScreen(session.vm, loadTeams = { emptyList() })
                } } } }
                val action = clickableOwner(required(By.text("Action")))
                val adventure = clickableOwner(required(By.text("Adventure")))
                val comedy = clickableOwner(required(By.text("Comedy")))
                val drama = clickableOwner(required(By.text("Drama")))
                assertEquals("Genre columns have equal widths", action.visibleBounds.width(), adventure.visibleBounds.width())
                assertEquals("Both columns begin at the same height", action.visibleBounds.top, adventure.visibleBounds.top)
                assertEquals("Each following row preserves the two-column alignment", comedy.visibleBounds.left, action.visibleBounds.left)
                assertEquals("Each following row preserves the trailing column", drama.visibleBounds.right, adventure.visibleBounds.right)
                assertTrue("Genre tiles retain a generous touch height", action.visibleBounds.height() >= 63 * density)
                action.click()
                required(By.text("1 selected"))
                assertEquals("Selection does not move the tile", action.visibleBounds, clickableOwner(required(By.text("Action"))).visibleBounds)
                capture("android-favorite-genres-grid")
                scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface(Modifier.fillMaxSize().statusBarsPadding()) { AccountScreen(session.vm) } } } }
                required(By.text("Email")); required(By.text("Password"))
                val signIn = scrollUntil(By.text("Sign in"))
                var signInControl = signIn
                repeat(6) {
                    if (signInControl.isEnabled && signInControl.className != "android.widget.Button") signInControl.parent?.let { signInControl = it }
                }
                assertFalse("Blank email/password cannot submit", signInControl.isEnabled)
                scrollUntil(By.text("Continue with Google"))
                capture("android-account-email-google")
                // Buttons are inspected only. No identity chooser or auth request is launched.
            }
        } finally { session.close() }
        Unit
    }

    @Test fun castOpensAVerticalSheetAndClosesWithoutAddingAStackDestination() = runBlocking {
        val session = session()
        val media = Media(101, MediaType.MOVIE, "Fixture Horizon")
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> session.vm.selected = media; activity.setContent { StreamifyTheme { Surface(Modifier.fillMaxSize().statusBarsPadding()) {
                    DetailScreen(media, session.vm, active = false) { session.vm.back() }
                } } } }
                scrollUntil(By.text("Alex Parker")).click()
                required(By.text("Cast profile"))
                refresh()
                withContext(Dispatchers.Main) { assertEquals(1, session.vm.navigationEntries.size); assertEquals(media, session.vm.selected) }
                capture("android-cast-profile-sheet")
                required(By.desc("Back")).click()
                assertTrue(device.wait(Until.gone(By.text("Cast profile")), 5000))
                withContext(Dispatchers.Main) { assertEquals("Closing cast preserves the media page", 1, session.vm.navigationEntries.size); assertEquals(media, session.vm.selected) }
                scrollUntil(By.text("Alex Parker")).click()
                required(By.text("Cast profile"))
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.text("Cast profile")), 5000))
                withContext(Dispatchers.Main) { assertEquals("System Back closes only the sheet", 1, session.vm.navigationEntries.size) }
            }
        } finally { session.close() }
        Unit
    }

    @Test fun moviePickWatchIsAboveDetailsAndLaunchesTheSelectedMovie() = runBlocking {
        val session = session()
        val monitor = instrumentation.addMonitor(PlayerActivity::class.java.name, null, false)
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { StreamifyTheme { Surface(Modifier.fillMaxSize().statusBarsPadding()) {
                    MoviePickShortcut(session.vm)
                } } } }
                required(By.text("Pick for me")).click()
                val actionTile=clickableOwner(required(By.text("Action")))
                val adventureTile=clickableOwner(required(By.text("Adventure")))
                assertEquals("Genre tiles share the available width",actionTile.visibleBounds.width(),adventureTile.visibleBounds.width())
                capture("android-pick-genres-ios-parity")
                required(By.text("Action")).click()
                required(By.text("Pick for me").clazz("android.widget.TextView"))
                // The draw button is the second Pick for me label, below the sheet title.
                val draws = device.findObjects(By.text("Pick for me"))
                draws.maxBy { it.visibleBounds.bottom }.click()
                scrollUntil(By.text("Watch"))
                scrollUntil(By.text("View movie"))
                val watch = required(By.text("Watch"))
                assertTrue(watch.visibleBounds.top < required(By.text("View movie")).visibleBounds.top)
                capture("android-movie-pick-watch-and-secondary-details")
                watch.click()
                val player = instrumentation.waitForMonitorWithTimeout(monitor, 8000)
                assertNotNull("Watch opens the player directly", player)
                assertEquals(101, org.json.JSONObject(player!!.intent.getStringExtra("media")!!).getInt("id"))
                instrumentation.runOnMainSync { player.finish() }
                assertTrue(device.wait(Until.gone(By.text("View movie")), 5000))
            }
        } finally { instrumentation.removeMonitor(monitor); session.close() }
        Unit
    }

    @Test fun homeMovieAndShowCategoryMenusReturnToTheSameRoot() = runBlocking {
        val session = session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    session.vm.returnHome()
                    activity.setContent { StreamifyTheme { StreamifyApp(session.vm) } }
                }
                required(By.text("Movies")); required(By.text("Shows"))
                capture("android-home-root")
                for (category in listOf("Movies", "Shows")) {
                    required(By.text(category)).click()
                    required(By.desc("Back to home"))
                    required(By.text("Categories")).click()
                    required(By.text("Action")).click()
                    required(By.text("Action"))
                    assertFalse("Category selection must not open the search keyboard", device.hasObject(By.clazz("android.widget.EditText").focused(true)))
                    capture("android-category-${category.lowercase()}-selected")
                    required(By.desc("Back to home")).click()
                    required(By.text("Movies")); required(By.text("Shows"))
                    withContext(Dispatchers.Main) { assertEquals("Home", session.vm.tab); assertTrue(session.vm.navigationEntries.isEmpty()) }
                }
            }
        } finally { session.close() }
        Unit
    }

    @Test fun sportsSearchUsesTheLeagueRailAndCancelPreservesTheRootSelection() = runBlocking {
        val session = session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    var searching by remember { mutableStateOf(true) }
                    StreamifyTheme { Surface(Modifier.fillMaxSize().statusBarsPadding()) {
                        Text("Sports root retained")
                        if (searching) SportsSearchDialog(session.vm, { searching = false }, {})
                    } }
                } }
                required(By.text("Teams, games or leagues")); required(By.text("Cancel"))
                required(By.text("All leagues")); required(By.text("NHL")).click()
                required(By.text("Find your next game"))
                capture("android-sports-search-ios-parity")
                required(By.desc("Close sports search")).click()
                assertTrue(device.wait(Until.gone(By.desc("Close sports search")), 5000))
                required(By.text("Sports root retained"))
            }
        } finally { session.close() }
        Unit
    }

    @Test fun historyUsesATypeMenuAndClearRequiresConfirmation() = runBlocking {
        val session = session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    session.vm.record(Media(101, MediaType.MOVIE, "Fixture Horizon", date = "2024-01-01"))
                    activity.setContent { StreamifyTheme { Surface(Modifier.fillMaxSize().statusBarsPadding()) { LibraryScreen(session.vm) } } }
                }
                required(By.text("History · 1")).click()
                required(By.text("All titles")).click()
                required(By.text("Movies")).click()
                required(By.desc("Resume Fixture Horizon"))
                capture("android-history-ios-parity")
                required(By.text("Clear history")).click()
                required(By.text("Clear watch history?"))
                required(By.text("Cancel")).click()
                required(By.desc("Resume Fixture Horizon"))
                withContext(Dispatchers.Main) { assertEquals(1, session.vm.history.size) }
            }
        } finally { session.close() }
        Unit
    }

    @Test fun gameCenterOpensAsASheetAndClosingReturnsToTheSameRoot() = runBlocking {
        val session = session()
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    session.vm.tab = "Library"
                    activity.setContent { StreamifyTheme { StreamifyApp(session.vm) } }
                }
                required(By.text("My list"))
                scenario.onActivity {
                    session.vm.selectedGame = Game("ui-local", League.NBA, java.time.Instant.now().plusSeconds(86400).toString(), "pre", "Tomorrow",
                        Team("1", "Boston Celtics", "BOS", "", "", ""), Team("2", "Toronto Raptors", "TOR", "", "", ""),
                        "Local arena", "", "https://www.espn.com/")
                }
                val heading = required(By.text("Game center"))
                required(By.text("Close")); required(By.text("Toronto Raptors"))
                assertTrue("Sheet title stays centered", kotlin.math.abs(heading.visibleBounds.centerX() - device.displayWidth / 2) < 28 * density)
                capture("android-game-center-sheet-ios-parity")
                required(By.text("Close")).click()
                assertTrue(device.wait(Until.gone(By.text("Game center")), 8000))
                required(By.text("My list"))
                withContext(Dispatchers.Main) { assertEquals("Library", session.vm.tab); assertTrue(session.vm.navigationEntries.isEmpty()) }
            }
        } finally { session.close() }
        Unit
    }

    @Test fun recentLeagueSchedulesAreReusedAndRefreshOrExpiryFetchesAgain() = runBlocking {
        val clock = AtomicLong(1000)
        val calls = ConcurrentHashMap<League, Int>()
        val session = session(scheduleLoader = { league, _ -> calls[league] = (calls[league] ?: 0) + 1; Schedule(emptyList()) }, clock = clock::get)
        suspend fun choose(league: League) {
            withContext(Dispatchers.Main) { session.vm.chooseLeague(league) }
            kotlinx.coroutines.withTimeout(5000) { while (withContext(Dispatchers.Main) { session.vm.sports.loading }) kotlinx.coroutines.delay(25) }
        }
        try {
            choose(League.NBA); choose(League.NFL); choose(League.NBA)
            withContext(Dispatchers.Main) { assertEquals(1, calls[League.NBA]); assertEquals(1, calls[League.NFL]) }
            withContext(Dispatchers.Main) { session.vm.loadSports(refresh = true) }
            kotlinx.coroutines.withTimeout(5000) { while (withContext(Dispatchers.Main) { calls[League.NBA] != 2 }) kotlinx.coroutines.delay(25) }
            clock.addAndGet(31_000)
            choose(League.NFL)
            withContext(Dispatchers.Main) { assertEquals(2, calls[League.NFL]) }
        } finally { session.close() }
        Unit
    }

    @Test fun liveLeagueCardsShowPossessionFieldsAndServingLikeIos() = runBlocking {
        val session = session(scheduleLoader = { league, day -> Schedule(listOf(liveFixture(league, day))) })
        fun choose(label: String) {
            val selector = By.desc("$label league")
            repeat(5) {
                device.findObject(selector)?.let { it.click(); return }
                val rail = device.findObjects(By.scrollable(true)).firstOrNull { it.visibleBounds.height() < 150 * density && it.visibleBounds.width() > device.displayWidth / 2 }
                    ?: throw AssertionError("League rail missing")
                rail.scroll(Direction.RIGHT, .7f)
            }
            throw AssertionError("Missing league $label")
        }
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> session.vm.tab = "Sports"; activity.setContent { StreamifyTheme { StreamifyApp(session.vm) } } }
                required(By.desc("NBA league"))
                choose("NBA")
                required(By.desc("Toronto Raptors possession")); required(By.text("Track game"))
                capture("android-live-nba-ios-parity")
                choose("WNBA")
                required(By.desc("New York Liberty possession"))
                capture("android-live-wnba-ios-parity")
                choose("NFL")
                required(By.desc("Dallas Cowboys possession")); required(By.descContains("Football field:"))
                capture("android-live-nfl-ios-parity")
                choose("CFB")
                required(By.desc("Ohio State Buckeyes possession")); required(By.descContains("Football field:"))
                capture("android-live-cfb-ios-parity")
                choose("Tennis")
                required(By.desc("Alex de Minaur serving")); required(By.text("Alex de Minaur (5)"))
                required(By.text("15"))
                assertFalse(device.hasObject(By.text("PLAYER")))
                assertFalse(device.hasObject(By.text("SETS")))
                capture("android-live-tennis-ios-parity")
            }
        } finally { session.close() }
        Unit
    }

    private fun required(selector: BySelector): UiObject2 {
        if (device.hasObject(By.text("Try out your stylus"))) {
            device.pressBack()
            device.wait(Until.gone(By.text("Try out your stylus")), 3000)
        }
        return device.wait(Until.findObject(selector), 5000) ?: throw AssertionError("Missing $selector")
    }
    private fun clickableOwner(node: UiObject2): UiObject2 {
        var current = node
        repeat(6) { if (current.isClickable) return current; current = current.parent ?: throw AssertionError("No control owns ${node.text}") }
        throw AssertionError("No clickable control owns ${node.text}")
    }
    private fun scrollUntil(selector: BySelector): UiObject2 {
        repeat(8) {
            device.findObject(selector)?.let { return it }
            device.swipe(device.displayWidth / 2, (device.displayHeight * .82f).toInt(), device.displayWidth / 2, (device.displayHeight * .28f).toInt(), 24)
            refresh()
        }
        capture("android-parity-missing-control")
        device.dumpWindowHierarchy(File(instrumentation.targetContext.getExternalFilesDir(null), "android-parity-missing-control.xml"))
        return required(selector)
    }
    private fun capture(name: String): File = File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png").also { assertTrue(device.takeScreenshot(it)) }
    private fun refresh() {
        instrumentation.waitForIdleSync(); device.waitForIdle()
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
    }

    companion object {
        private fun liveFixture(league: League, day: LocalDate): Game {
            val names = when (league) {
                League.NHL -> listOf("Toronto Maple Leafs", "Calgary Flames", "TOR", "CGY")
                League.NBA -> listOf("Toronto Raptors", "Boston Celtics", "TOR", "BOS")
                League.WNBA -> listOf("New York Liberty", "Las Vegas Aces", "NY", "LV")
                League.NFL -> listOf("Dallas Cowboys", "Philadelphia Eagles", "DAL", "PHI")
                League.CFL -> listOf("Montreal Alouettes", "Edmonton Elks", "MTL", "EDM")
                League.NCAAF -> listOf("Ohio State Buckeyes", "Michigan Wolverines", "OSU", "MICH")
                League.NCAAM, League.NCAAW -> listOf("Duke Blue Devils", "North Carolina Tar Heels", "DUKE", "UNC")
                League.MLB -> listOf("Milwaukee Brewers", "Tampa Bay Rays", "MIL", "TB")
                League.TENNIS -> listOf("Alex de Minaur", "Matteo Berrettini", "A. de Minaur", "M. Berrettini")
            }
            val away = Team("away", names[0], names[2], "", "28", if (league == League.TENNIS) "Seed 5" else "", primaryColorHex = if (league == League.NCAAF) "#BB0000" else "#003594")
            val home = Team("home", names[1], names[3], "", "21", "", primaryColorHex = "#004C54")
            return Game("local-${league.name}", league, day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toString(), "in", if (league == League.TENNIS) "2nd Set" else "Q3 4:12", home, away, "", "", "",
                liveSituation = SportsLiveSituation(possessionTeamId = away.id, fieldProgress = .35, downDistance = "1st & 10", fieldPosition = "${names[2]} 35"),
                tennis = if (league == League.TENNIS) TennisMatchInfo(TennisTour.ATP, "vienna", "Erste Bank Open", awaySets = listOf("7", "3"), homeSets = listOf("6", "1"), awayPoints = "15", homePoints = "0", serverId = away.id) else null)
        }
        private fun fixtureJson(path: String): String = when {
            path == "discover/movie" -> """{"page":1,"total_pages":1,"results":[{"id":101,"title":"Fixture Horizon","release_date":"2024-01-01","vote_average":8,"genre_ids":[28],"poster_path":"/local-poster.jpg","backdrop_path":"/local-backdrop.jpg"}]}"""
            path.startsWith("genre/") -> """{"genres":[{"id":28,"name":"Action"},{"id":12,"name":"Adventure"},{"id":35,"name":"Comedy"},{"id":18,"name":"Drama"}]}"""
            path == "person/42" -> """{"name":"Alex Parker","biography":"Local cast biography.","combined_credits":{"cast":[]}}"""
            path == "movie/101" -> """{"id":101,"title":"Fixture Horizon","release_date":"2024-01-01","overview":"An isolated movie fixture.","runtime":100,"credits":{"cast":[{"id":42,"name":"Alex Parker","character":"Captain"}]},"recommendations":{"results":[]},"videos":{"results":[]}}"""
            else -> """{"page":1,"total_pages":1,"results":[{"id":101,"media_type":"movie","title":"Fixture Horizon","release_date":"2024-01-01"}]}"""
        }
    }
}
