package com.streamify.app

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.streamify.app.data.AccountRepository
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogPlayerFlowTest {
    @Test fun explicitDefaultProviderSupersedesPlayerChoiceWithoutResettingMode() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val accounts = AccountRepository.get(context)
        assumeTrue("Use a guest profile for player fixtures", accounts.auth.currentUser?.isAnonymous != false)
        val store = accounts.store
        val prefs = store.dataPreferences
        val previous = listOf("server", "catalogPlayback.provider", "catalogPlayback.mode", "catalogPlayback.lastNative",
            "catalogPlayback.provider.original", "catalogPlayback.provider.streamify")
            .associateWith { prefs.getString(it, null) }
        try {
            store.setCatalogPlaybackPreference("mode", "STREAMIFY")
            store.setCatalogPlaybackPreference("provider", "vidy")
            store.setCatalogPlaybackPreference("lastNative", "framex")
            store.setCatalogPlaybackPreference("provider.original", "cinemaos")
            store.serverId = "streamex"
            assertEquals("streamex", store.catalogPlaybackPreference("provider"))
            assertEquals("STREAMIFY", store.catalogPlaybackPreference("mode"))
            assertEquals("framex", store.catalogPlaybackPreference("lastNative"))
            assertEquals(null, store.catalogPlaybackPreference("provider.original"))
        } finally {
            prefs.edit().apply { previous.forEach { (key, value) -> putString(key, value) } }.apply()
        }
    }

    @Test fun originalOnlySourceOpensImmediatelyAndPlayerModeIsRemembered() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val accounts = AccountRepository.get(context)
        assumeTrue("Use a guest profile for player fixtures", accounts.auth.currentUser?.isAnonymous != false)
        val store = accounts.store
        val keys = listOf("mode", "provider", "lastNative", "provider.original", "provider.streamify")
        val previous = keys.associateWith { store.catalogPlaybackPreference(it) }
        val preferences = store.dataPreferences
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val show = Media(2_147_483_001, MediaType.TV, "Catalog player fixture")
        val intent = PlayerActivity.mediaIntent(context, show, 3, 6, "cinemaos")
        try {
            store.setCatalogPlaybackPreference("mode", "STREAMIFY")
            ActivityScenario.launch<PlayerActivity>(intent).use {
                assertNotNull(device.wait(Until.findObject(By.text("Season 3 · Episode 6")), 10_000))
                val source = device.wait(Until.findObject(By.text("Original player · CinemaOS")), 5_000)
                assertNotNull(source)
                source.click()
                val mode = device.wait(Until.findObjects(By.text("Original player")), 5_000)
                    ?.minByOrNull { it.visibleBounds.top }
                assertNotNull(mode)
                mode!!.click()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                assertEquals("ORIGINAL", store.catalogPlaybackPreference("mode"))
            }
            val movie = Media(2_147_483_002, MediaType.MOVIE, "Next catalog title fixture")
            val newTitleIntent = PlayerActivity.mediaIntent(context, movie, 1, 1, store.serverId)
            ActivityScenario.launch<PlayerActivity>(newTitleIntent).use {
                assertNotNull(device.wait(Until.findObject(By.text("Original player · CinemaOS")), 5_000))
                assertNotNull(device.findObject(By.text("Next catalog title fixture")))
            }
        } finally {
            preferences.edit().apply {
                for ((key, value) in previous) putString("catalogPlayback.$key", value)
            }.apply()
            store.history = store.history.filterNot { it.media.key == show.key || it.media.id == 2_147_483_002 }
        }
    }
}
