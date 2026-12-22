package com.streamify.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.streamify.app.data.AccountRepository
import com.streamify.app.data.History
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import com.streamify.app.downloads.DownloadItem
import com.streamify.app.downloads.DownloadStore
import com.streamify.app.downloads.OfflinePlayerActivity
import com.streamify.app.player.CatalogRoute
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the actual activity and decoder. Only source discovery is replaced. */
@RunWith(AndroidJUnit4::class)
class NativeCatalogPlayerUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val movie = Media(2_147_482_922, MediaType.MOVIE, "The Last Lighthouse")
    private val series = Media(2_147_482_923, MediaType.TV, "A Voyage Across the Northern Sea")
    private val fixture = File(context.cacheDir, "native-catalog-ui.mp4")
    private val captions = File(context.cacheDir, "native-catalog-ui.vtt")
    // The fixture has a sync frame every 25 seconds. VideoView seeks to the previous one.
    private val resumeMs = 125_000
    private val originalTimeout = Configurator.getInstance().waitForIdleTimeout

    @Before fun setUp() {
        Configurator.getInstance().waitForIdleTimeout = 100
        instrumentation.context.assets.open("multiwatch-player.mp4").use { input ->
            fixture.outputStream().use { output -> input.copyTo(output) }
        }
        captions.writeText("WEBVTT\n\n00:00:00.000 --> 00:09:59.000\nThe lighthouse is in sight.\n")
    }

    @After fun cleanUp() {
        PlayerActivity.catalogResolverForTests = null
        PlayerActivity.catalogFetchForTests = null
        Configurator.getInstance().waitForIdleTimeout = originalTimeout
        fixture.delete()
        captions.delete()
    }

    private fun capture(name: String) {
        val directory = File(context.getExternalFilesDir(null), "native-player-review").apply { mkdirs() }
        // The accessibility tree exposes dialogs and bottom sheets before they finish moving.
        SystemClock.sleep(450)
        assertTrue("Could not capture $name", device.takeScreenshot(File(directory, "$name.png")))
    }

    private fun control(label: String, timeout: Long = 5_000) =
        device.wait(Until.findObject(By.desc(label)), timeout) ?: error("Missing control: $label")

    private fun pauseOnEntry() {
        // Fresh emulators can display Android's immersive-mode tutorial over the first movie.
        device.wait(Until.findObject(By.text("Got it").pkg("com.android.systemui")), 800)?.click()
        if (!device.wait(Until.hasObject(By.desc("Pause")), 2_000)) {
            device.click(device.displayWidth / 2, device.displayHeight / 3)
        }
        control("Pause", 10_000).click()
    }

    private fun text(label: String) =
        device.wait(Until.findObject(By.text(label)), 5_000) ?: error("Missing label: $label")

    private fun verifyDialog(title: String) {
        val done = text("Done").visibleBounds
        val heading = text(title).visibleBounds
        val density = context.resources.displayMetrics.density
        // The Done button may report either its touch target or the inset text bounds.
        assertEquals("The $title panel should be centered on the video", device.displayWidth / 2f,
            (heading.left + done.right) / 2f, 12 * density)
    }

    private fun verifySpeedSheet() {
        val slider = control("Playback speed").visibleBounds
        assertEquals("Speed slider should be centered", device.displayWidth / 2f, slider.exactCenterX(), 2f)
        assertTrue(control("Close playback settings").visibleBounds.bottom < slider.top)
    }

    private fun verifyTrackSheet() {
        val audio = text("Audio").visibleBounds
        val subtitles = text("Subtitles").visibleBounds
        assertTrue("Audio and subtitle columns should not overlap", audio.right < subtitles.left)
        assertTrue(control("Close playback settings").visibleBounds.centerX() > subtitles.centerX())
        text("Import subtitle file")
    }

    private fun verifyPlayerLayout(exit: String) {
        assertTrue("Video should open in landscape", device.displayWidth > device.displayHeight)
        val rewind = control("Rewind 10 seconds").visibleBounds
        val play = control("Play").visibleBounds
        val forward = control("Forward 10 seconds").visibleBounds
        assertTrue("Transport controls overlap", rewind.right <= play.left && play.right <= forward.left)
        assertEquals("Transport row should be centered", device.displayWidth / 2f, play.exactCenterX(), 2f)
        assertEquals("Transport row should be vertically centered", device.displayHeight / 2f, play.exactCenterY(), device.displayHeight * .1f)
        assertTrue(control(exit).visibleBounds.bottom < play.top)
        assertTrue(control("Lock screen").visibleBounds.bottom < play.top)
        assertTrue(control("Player brightness").visibleBounds.centerX() < rewind.left)
        assertTrue(control("Player volume").visibleBounds.centerX() > forward.right)
    }

    private fun verifyLock(prefix: String) {
        control("Lock screen").click()
        assertTrue("Lock should hide transport", device.wait(Until.gone(By.desc("Play")), 3_000))
        device.click(device.displayWidth / 2, device.displayHeight / 3)
        control("Hold to unlock screen")
        capture("$prefix-locked")
        assertFalse("Tap should not unlock the controls", device.hasObject(By.desc("Play")))
        control("Hold to unlock screen").click(1_500)
        control("Play")
    }

    @Test fun captureOfflineReferenceWithSameMovieAndControls() {
        val store = DownloadStore.get(context)
        val item = DownloadItem("native_ui_reference", movie.id, movie.title, state = "complete")
        store.update(item)
        fixture.copyTo(store.file(item.key), overwrite = true)
        try {
            context.getSharedPreferences("offline-positions", 0).edit().putInt(item.key, resumeMs).apply()
            val intent = Intent(context, OfflinePlayerActivity::class.java).putExtra("key", item.key)
            ActivityScenario.launch<OfflinePlayerActivity>(intent).use {
                pauseOnEntry()
                verifyPlayerLayout("Exit offline player")
                capture("offline-movie")
                verifyLock("offline")
                device.wait(Until.findObject(By.textStartsWith("Speed (")), 3_000)!!.click()
                verifySpeedSheet()
                capture("offline-speed")
                control("Close playback settings").click()
                device.wait(Until.findObject(By.text("Audio & Subtitles")), 3_000)!!.click()
                verifyTrackSheet()
                capture("offline-tracks")
            }
        } finally {
            store.remove(item.key)
            context.getSharedPreferences("offline-positions", 0).edit().remove(item.key).apply()
        }
    }

    private fun View.findMediaPlayer(): Player? {
        if (this is PlayerView) return player
        if (this is ViewGroup) for (index in 0 until childCount) {
            getChildAt(index).findMediaPlayer()?.let { return it }
        }
        return null
    }

    private fun ActivityScenario<PlayerActivity>.awaitPlayer(message: String, predicate: (Player) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            var success = false
            onActivity { activity -> success = activity.window.decorView.findMediaPlayer()?.let(predicate) == true }
            if (success) return
            SystemClock.sleep(100)
        }
        capture("failed-player")
        fail(message)
    }

    private fun withCatalog(media: Media = movie, missingFirstSource: Boolean = false, block: (ActivityScenario<PlayerActivity>) -> Unit) {
        val accounts = AccountRepository.get(context)
        assumeTrue("Only run catalog fixtures in a guest profile", accounts.auth.currentUser?.isAnonymous != false)
        val store = accounts.store
        val previous = listOf("mode", "provider", "lastNative").associateWith(store::catalogPlaybackPreference)
        val history = store.history
        val needsFixtureKey = media.type == MediaType.TV && store.tmdbKey.isBlank()
        try {
            store.setCatalogPlaybackPreference("mode", "STREAMIFY")
            store.setCatalogPlaybackPreference("provider", "framex")
            store.setCatalogPlaybackPreference("lastNative", "")
            if (needsFixtureKey) store.tmdbKey = "local-test"
            store.history = listOf(History(media, positionSeconds = resumeMs / 1_000.0, durationSeconds = 600.0)) + history
            PlayerActivity.catalogFetchForTests = { url, _ ->
                when {
                    "/season/1" in url -> """{"episodes":[
                        {"episode_number":1,"name":"The Journey","air_date":"2020-01-01"},
                        {"episode_number":2,"name":"The Passage","air_date":"2020-01-02"}
                    ]}"""
                    "/external_ids" in url -> "{}"
                    else -> """{"id":${series.id},"name":"${series.title}","seasons":[{"season_number":1,"name":"Season 1","episode_count":2}]}"""
                }
            }
            val subtitle = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(captions))
                .setMimeType(MimeTypes.TEXT_VTT).setLanguage("en").setLabel("English").build()
            val attempts = mutableListOf<String>()
            PlayerActivity.catalogResolverForTests = { _, _, _, provider, index ->
                attempts.add(provider)
                val source = if (missingFirstSource && provider == "framex") File(context.cacheDir, "missing-native-ui.mp4") else fixture
                CatalogRoute.Native(provider, index, Uri.fromFile(source).toString(), MimeTypes.VIDEO_MP4, listOf(subtitle))
            }
            val intent = PlayerActivity.mediaIntent(context, media, 1, 1, "framex")
            ActivityScenario.launch<PlayerActivity>(intent).use { scenario ->
                try {
                    scenario.awaitPlayer("Native video never started") { it.isPlaying && it.videoSize.width > 0 }
                    if (missingFirstSource) assertEquals(listOf("framex", "streamex"), attempts)
                    block(scenario)
                } catch (failure: Throwable) {
                    capture("failure")
                    throw failure
                }
            }
        } finally {
            if (needsFixtureKey) store.tmdbKey = ""
            store.history = history
            store.dataPreferences.edit().apply {
                for ((key, value) in previous) putString("catalogPlayback.$key", value)
            }.apply()
        }
    }

    @Test fun brokenFirstSourceFallsBackToPlayableNativeStream() = withCatalog(missingFirstSource = true) { scenario ->
        pauseOnEntry()
        scenario.awaitPlayer("Backup stream should resume the same movie") { !it.isPlaying && it.currentPosition >= resumeMs }
        assertEquals("streamex", AccountRepository.get(context).store.catalogPlaybackPreference("lastNative"))
    }

    @Test fun movieResumesAndNativeTransportControlsOperateOnRealVideo() = withCatalog { scenario ->
        pauseOnEntry()
        scenario.awaitPlayer("Expected to resume at the saved position and pause") {
            !it.isPlaying && it.currentPosition - resumeMs in 0L..14_999L
        }
        verifyPlayerLayout("Close player")
        capture("online-movie")
        var position = 0L
        scenario.onActivity { position = it.window.decorView.findMediaPlayer()!!.currentPosition }
        control("Forward 10 seconds").click()
        scenario.awaitPlayer("Forward skip should preserve pause") { !it.isPlaying && kotlin.math.abs(it.currentPosition - position - 10_000) < 1_200 }
        control("Rewind 10 seconds").click()
        scenario.awaitPlayer("Rewind should return to the prior time") { !it.isPlaying && kotlin.math.abs(it.currentPosition - position) < 1_200 }
        control("Fill screen").click()
        control("Fit screen").click()
        control("Play").click()
        scenario.awaitPlayer("Resume should advance playback") { it.isPlaying && it.currentPosition > position + 300 }
        assertTrue("Idle chrome should hide", device.wait(Until.gone(By.desc("Close player")), 7_000))
        device.click(device.displayWidth / 2, device.displayHeight / 3)
        control("Pause").click()
        scenario.awaitPlayer("Revealed controls should pause playback") { !it.isPlaying }
        control("Close player")
        assertFalse("Paused chrome should not auto-hide", device.wait(Until.gone(By.desc("Close player")), 3_700))
        verifyLock("online")
        val timeline = control("Seek").visibleBounds
        device.click(timeline.centerX(), timeline.centerY())
        scenario.awaitPlayer("Timeline should seek to halfway without restarting playback") {
            !it.isPlaying && kotlin.math.abs(it.currentPosition - it.duration / 2) < 1_500
        }
    }

    @Test fun settingsChangePlaybackAndTracks() = withCatalog { scenario ->
        pauseOnEntry()
        control("Play")
        control("Speed").click()
        verifySpeedSheet()
        capture("online-speed")
        text("1.25×").click()
        scenario.awaitPlayer("Selected rate did not reach Media3") { it.playbackParameters.speed == 1.25f }

        control("Quality").click()
        verifyDialog("Quality")
        text("Auto")
        capture("online-quality")
        var height = 0
        scenario.onActivity { height = it.window.decorView.findMediaPlayer()!!.videoSize.height }
        text("${height}p").click()
        scenario.awaitPlayer("Explicit video quality selection was ignored") { player ->
            player.trackSelectionParameters.overrides.values.any { it.type == C.TRACK_TYPE_VIDEO }
        }
        control("Quality").click()
        text("Auto").click()
        scenario.awaitPlayer("Automatic quality did not reset the manual override") { player ->
            player.trackSelectionParameters.overrides.values.none { it.type == C.TRACK_TYPE_VIDEO }
        }

        control("Audio & Subtitles").click()
        verifyTrackSheet()
        capture("online-tracks")
        text("English").click()
        scenario.awaitPlayer("Subtitle selection was ignored") { it.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT) }
        text("Off").click()
        scenario.awaitPlayer("Disabling text tracks was ignored") { C.TRACK_TYPE_TEXT in it.trackSelectionParameters.disabledTrackTypes }
        control("Close playback settings").click()
        control("Play")
        control("Player and source").click()
        text("Streamify player")
        text("Original player")
        capture("online-sources")
        device.pressBack()
        control("Play")
    }

    @Test fun importedSubtitleDisplaysAndCanBeTurnedOff() = withCatalog { scenario ->
        pauseOnEntry()
        control("Audio & Subtitles").click()
        val pickDocument = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("*/*")
        }
        val result = Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(captions)))
        val monitor = instrumentation.addMonitor(pickDocument, result, true)
        try {
            text("Import subtitle file").click()
            text("The lighthouse is in sight.")
            capture("online-imported-subtitles")
            scenario.awaitPlayer("Import should preserve pause") { !it.playWhenReady }
            control("Audio & Subtitles").click()
            text("Imported subtitles")
            text("Off").click()
            control("Close playback settings").click()
            control("Play")
            assertTrue(device.wait(Until.gone(By.text("The lighthouse is in sight.")), 3_000))
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun seriesAllowsNextEpisodeAndEpisodePicker() = withCatalog(series) { scenario ->
        pauseOnEntry()
        verifyPlayerLayout("Close player")
        text("Season 1 · Episode 1")
        val labels = listOf("Speed", "Audio & Subtitles", "Quality", "Episodes", "Next episode")
        val bounds = labels.map { control(it).visibleBounds }
        assertTrue("Actions should not overlap", bounds.zipWithNext().all { (left, right) -> left.right <= right.left })
        capture("online-series")
        control("Next episode").click()
        text("Season 1 · Episode 2")
        scenario.awaitPlayer("New episode should start from the beginning") { it.isPlaying && it.currentPosition < 15_000 }
        control("Pause").click()
        control("Episodes").click()
        verifyDialog("Choose an episode")
        text("1. The Journey")
        capture("online-episodes")
        text("1. The Journey").click()
        text("Season 1 · Episode 1")
        scenario.awaitPlayer("Switching back should reload the first episode") { it.isPlaying && it.videoSize.width > 0 }
    }

    private fun ActivityScenario<PlayerActivity>.finishEpisode(): android.graphics.Point {
        // onActivity waits for main-thread idle, which can miss the entire animated countdown.
        val ended = CountDownLatch(1)
        onActivity { activity ->
            val player = checkNotNull(activity.window.decorView.findMediaPlayer())
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        player.removeListener(this)
                        ended.countDown()
                    }
                }
            })
            player.seekTo(player.duration)
            player.play()
        }
        assertTrue("Expected the end of the first episode", ended.await(15, TimeUnit.SECONDS))
        return checkNotNull(device.wait(Until.findObject(By.descStartsWith("Next episode playing in ")), 5_000)) {
            "Expected a countdown"
        }.visibleCenter
    }

    @Test fun automaticNextEpisodeStartsAtEnd() = withCatalog(series) { scenario ->
        scenario.finishEpisode()
        capture("online-countdown")
        scenario.awaitPlayer("Countdown should start the next episode") { it.isPlaying && it.currentPosition < 15_000 }
        text("Season 1 · Episode 2")
    }

    @Test fun tappingVideoCancelsCountdownButKeepsNextAvailable() = withCatalog(series) { scenario ->
        scenario.finishEpisode()
        device.click(device.displayWidth / 2, device.displayHeight / 3)
        // Wait for the actionable state. A disappearing countdown label alone
        // could also mean automatic playback advanced or the controls hid.
        control("Play next episode")
        SystemClock.sleep(5_500)
        text("Watch Credits")
        text("Season 1 · Episode 1")
        control("Play next episode").click()
        scenario.awaitPlayer("Manual Next should still work") { it.isPlaying && it.videoSize.width > 0 && it.currentPosition < 15_000 }
        text("Season 1 · Episode 2")
    }
}
