package com.streamify.app

import android.content.Context
import android.net.ConnectivityManager
import android.provider.Settings
import android.view.ViewGroup
import android.widget.VideoView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import com.streamify.app.data.LocalStore
import com.streamify.app.data.StreamifyRepository
import com.streamify.app.downloads.DownloadResolver
import com.streamify.app.downloads.AnimeDownloadEpisode
import com.streamify.app.downloads.DownloadItem
import com.streamify.app.downloads.verifyAnimeDownloadEpisode
import com.streamify.app.downloads.DownloadStore
import com.streamify.app.downloads.DownloadsActivity
import com.streamify.app.downloads.OfflinePlayerActivity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnimeDownloadFlowTest {
    @Test fun verifiesTheExactGenericEpisodeAndKeepsItsAniListIdentity() = runBlocking {
        val mapping = JSONObject("""{
            "mappings":{"anilist_id":527,"themoviedb_id":"60572","thetvdb_id":76703,"type":"TV"},
            "episodes":{"83":{"episode":"83","tvdbShowId":76703,"tvdbId":208400,"seasonNumber":2,"episodeNumber":1}}
        }""")
        val result = JSONObject("""{"tv_episode_results":[
            {"media_type":"tv_episode","id":1054738,"show_id":60572,"season_number":2,"episode_number":1}
        ]}""")
        val target = verifyAnimeDownloadEpisode(527, 1, 83, { id ->
            assertEquals(527, id)
            mapping
        }) { path, params ->
            assertEquals("find/208400", path)
            assertEquals(mapOf("external_source" to "tvdb_id"), params)
            result
        }
        assertEquals(AnimeDownloadEpisode(60572, 2, 1), target)
        val saved = DownloadItem("anime_527_1_83", 527, "Pokémon", season = 1, episode = 83, animeTarget = target)
        assertEquals(saved, DownloadItem.parse(saved.json()))
        assertEquals("Episode 83", saved.subtitle)
        assertNull(verifyAnimeDownloadEpisode(527, 1, 84, { mapping }) { _, _ -> error("No source match was requested") })
        result.getJSONArray("tv_episode_results").getJSONObject(0).put("show_id", 220150)
        assertNull(verifyAnimeDownloadEpisode(527, 1, 83, { mapping }) { _, _ -> result })
    }

    @Test fun verifiesStandaloneAnimeMoviesByTheExactImdbIdentity() = runBlocking {
        val mapping = JSONObject("""{
            "mappings":{"anilist_id":199,"themoviedb_id":"129","imdb_id":"tt0245429","type":"MOVIE"},
            "episodes":{"1":{"episode":"1"},"2":{"episode":"2"}}
        }""")
        val target = verifyAnimeDownloadEpisode(199, 1, 1, { mapping }) { path, _ ->
            assertEquals("movie/129/external_ids", path)
            JSONObject("""{"id":129,"imdb_id":"tt0245429"}""")
        }
        assertEquals(AnimeDownloadEpisode(129, 0, 0), target)
        assertNull(verifyAnimeDownloadEpisode(199, 1, 2, { mapping }) { _, _ -> error("Movie extras cannot use the feature file") })
        assertNull(verifyAnimeDownloadEpisode(199, 1, 1, { mapping }) { _, _ -> JSONObject("""{"id":129,"imdb_id":"tt0012345"}""") })
    }

    @Test fun usesOnlyCompatibleCodecsAndKnownDirectFilesWithinSelectedQuality() {
        val qualities = JSONObject("""{
            "1080": {"url":"https://media.invalid/full.mp4","codecName":"hevc"},
            "720": [{"url":"https://media.invalid/proxy.mp4","codecName":"h264","requiresProxy":true},
                    {"url":"https://media.invalid/medium.mp4","codecName":"hvc1"}],
            "480": [{"url":"http://media.invalid/clear.mp4","codecName":"avc1.4d401f"},
                    {"url":"https://bcdn.hakunaymatata.com/standard.mp4","codecName":"H.264","requiresProxy":true}]
        }""")
        assertEquals("https://bcdn.hakunaymatata.com/standard.mp4", DownloadResolver.preferredAnimeQualityUrl(qualities, 1080) { false })
        assertEquals("https://media.invalid/medium.mp4", DownloadResolver.preferredAnimeQualityUrl(qualities, 720) { true })
    }

    @Test fun downloadsAnimeAndPlaysFromDownloadsOffline() {
        // Opt-in because this device test requires the live provider plus a fresh emulator.
        val sample = InstrumentationRegistry.getArguments().getString("liveAnimeDownload")
        assumeTrue(sample in listOf("true", "demon-slayer"))
        val generic = sample == "demon-slayer"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val store = DownloadStore.get(context)
        val title = if (generic) Media(101922, MediaType.ANIME, "Demon Slayer: Kimetsu no Yaiba")
            else Media(16498, MediaType.ANIME, "Attack on Titan")
        val key = "anime_${title.id}_1_1"
        val target = AnimeDownloadEpisode(if (generic) 85937 else 1429, 1, 1)
        assertNull("Use an emulator without an existing download for this episode", store.get(key))
        val previousQuality = store.preferredQuality
        val wasAirplaneMode = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val wasWiFiEnabled = Settings.Global.getInt(context.contentResolver, "wifi_on", 0) == 1
        val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try {
            ActivityScenario.launch(DownloadTestActivity::class.java).use { screen ->
                screen.onActivity {
                    store.preferredQuality = if (generic) 1080 else 480
                    assertEquals(key, store.enqueue(title, season = 1, episode = 1))
                }
                assertTrue("The episode never finished saving", awaitCondition(240_000) {
                    val item = store.get(key) ?: return@awaitCondition false
                    check(item.state != "error" && item.state != "paused") { item.error.ifBlank { item.state } }
                    item.state == "complete" && store.file(key).length() > 1_000_000
                })
                assertEquals(target, store.get(key)?.animeTarget)
                if (!generic) assertTrue("The provider's English captions must be saved", store.subtitleFile(key).length() > 0L)
            }
            device.executeShellCommand("svc wifi disable")
            device.executeShellCommand("cmd connectivity airplane-mode enable")
            assertTrue("The emulator must disconnect before playback", awaitCondition(25_000) { network.activeNetwork == null })
            ActivityScenario.launch(DownloadsActivity::class.java).use {
                requireNotNull(device.wait(Until.findObject(By.text(title.title)), 10_000)) { "The anime release is missing from Downloads" }.click()
                requireNotNull(device.wait(Until.findObject(By.desc("Play ${title.title}, episode 1")), 10_000)) { "Offline episode play button is missing" }.click()
                assertTrue("The locally saved video must play with no connection", awaitCondition(30_000) {
                    var progress = false
                    instrumentation.runOnMainSync {
                        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<OfflinePlayerActivity>().firstOrNull() ?: return@runOnMainSync
                        val content = activity.findViewById<ViewGroup>(android.R.id.content)
                        val player = (content.getChildAt(0) as? ViewGroup)?.getChildAt(0) as? VideoView
                        progress = player != null && player.isPlaying && player.currentPosition > 1000
                    }
                    progress
                })
                device.pressBack()
            }
        } finally {
            device.executeShellCommand("cmd connectivity airplane-mode ${if (wasAirplaneMode) "enable" else "disable"}")
            device.executeShellCommand("svc wifi ${if (wasWiFiEnabled) "enable" else "disable"}")
            store.preferredQuality = previousQuality
            store.remove(key)
        }
    }

    @Test fun verifiesPokemonCatalogIdentityWithTheLiveApi() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveAnimeDownload") == "pokemon")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = StreamifyRepository(LocalStore(context))
        assertEquals(AnimeDownloadEpisode(60572, 1, 1), repository.animeDownload(527, 1, 1))
        assertEquals(AnimeDownloadEpisode(60572, 2, 1), repository.animeDownload(527, 1, 83))
    }

    private fun awaitCondition(timeout: Long, check: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeout
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (check()) return true
            Thread.sleep(350)
        }
        return check()
    }
}
