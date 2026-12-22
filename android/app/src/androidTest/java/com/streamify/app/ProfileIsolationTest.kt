package com.streamify.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.streamify.app.data.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Isolated local preferences and a backend that fails if contacted. No accounts or production reads. */
@RunWith(AndroidJUnit4::class)
class ProfileIsolationTest {
    @Test fun defaultAndroidViewModelFactoryStillFindsApplicationConstructor() {
        assertNotNull(StreamifyViewModel::class.java.getConstructor(android.app.Application::class.java))
    }
    private class IsolatedContext(context: Context) : ContextWrapper(context) {
        private val prefix = "profile-test-${UUID.randomUUID()}-"
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = baseContext.getSharedPreferences(prefix + name, mode)
    }
    private class NoNetworkBackend : ProfileSyncBackend {
        override suspend fun load(uid: String): ProfileCloudDocument? = error("Guest profiles must not contact a backend")
        override suspend fun create(uid: String, payload: ProfileCloudPayload): ProfileCloudDocument = error("No backend writes in local tests")
        override suspend fun commit(uid: String, revision: Long, payload: ProfileCloudPayload): ProfileCloudDocument = error("No backend writes in local tests")
    }
    private val movie = Media(157336, MediaType.MOVIE, "Interstellar")

    @Test fun migratesGuestOnceAndKeepsLibrariesPreferencesAndLateCheckpointsSeparate() = runBlocking {
        val context = IsolatedContext(ApplicationProvider.getApplicationContext())
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setProjectId("demo-streamify-profiles")
            .setApplicationId("1:123456789:android:profiles").setApiKey("demo-local-test").build(), "profiles-${UUID.randomUUID()}")
        check(app.options.projectId!!.startsWith("demo-"))
        val auth = FirebaseAuth.getInstance(app)
        val store = LocalStore(context) { auth.currentUser?.takeUnless { it.isAnonymous }?.uid }
        store.saved = listOf(movie); store.history = listOf(History(movie, positionSeconds = 30.0, durationSeconds = 120.0))
        store.searches = listOf("Arrival"); store.theme = "Light"; store.serverId = "vidy"
        var repository: AccountRepository? = null
        try {
            withContext(Dispatchers.Main) {
                val profiles = ProfileRepository(store, auth, NoNetworkBackend())
                repository = AccountRepository(auth, FirebaseFirestore.getInstance(app), store, profiles) { id, type -> Media(id, type, "Loaded") }
                val repo = repository!!
                val first = profiles.state.value.activeID
                val firstContext = store.profileContext
                assertTrue(profiles.state.value.requiresSelection)
                profiles.select(first)
                assertEquals(movie.id, store.saved.single().id)
                assertEquals("Light", store.theme)
                assertEquals("vidy", store.serverId)
                profiles.add("Second", ProfileAvatar.FOREST)
                val second = profiles.state.value.profiles.last()
                profiles.select(second.id)
                assertTrue(store.saved.isEmpty()); assertTrue(store.history.isEmpty()); assertTrue(store.searches.isEmpty())
                assertEquals("Dark", store.theme)
                store.theme = "System"; store.serverId = "another-provider"; store.favoriteGenres = setOf("18")
                repo.savePlayback(History(movie, positionSeconds = 99.0, durationSeconds = 120.0), null, false, firstContext)
                assertTrue("An old player's checkpoint must not enter the new profile", store.history.isEmpty())
                repo.toggleSaved(Media(11, MediaType.MOVIE, "Second profile title"))
                repo.toggleTeam(League.NBA, Team("13", "Lakers", "LAL", "", "", ""))
                assertEquals(setOf("nba:13"), store.favorites)
                profiles.select(first)
                assertEquals(listOf(movie), store.saved)
                assertEquals(30.0, store.history.single().positionSeconds, 0.0)
                assertEquals(listOf("Arrival"), store.searches)
                assertEquals("Light", store.theme)
                assertTrue(store.favoriteGenres.isEmpty()); assertTrue(store.favorites.isEmpty())
                profiles.select(second.id)
                assertEquals("System", store.theme); assertEquals("another-provider", store.serverId)
                assertEquals(setOf("18"), store.favoriteGenres)
                profiles.update(second.id, "  Panda  ", ProfileAvatar.GOLD)
                assertEquals("Panda", profiles.state.value.active.name)
                assertEquals(ProfileAvatar.GOLD, profiles.state.value.active.avatar)
            }
        } finally {
            repository?.close()
            app.delete()
        }
    }

    @Test fun legacyMigrationNeverCopiesGuestLibraryToAnAccountOrOverwritesRemotePreferences() {
        val context = IsolatedContext(ApplicationProvider.getApplicationContext())
        var owner: String? = null
        val store = LocalStore(context) { owner }
        store.saved = listOf(movie); store.theme = "Light"
        val guest = UUID.randomUUID().toString()
        store.activateProfile(null, guest, migrateLegacy = true)
        owner = "test-account"
        val account = UUID.randomUUID().toString()
        store.profilePrefs(owner, account).edit().putString("theme", "System").putStringSet("favorites", setOf("wnba:3")).apply()
        store.activateProfile(owner, account, migrateLegacy = true)
        assertTrue(store.saved.isEmpty())
        assertEquals("System", store.theme)
        assertEquals(setOf("wnba:3"), store.favorites)
        owner = null
        store.activateProfile(null, guest, migrateLegacy = true)
        assertEquals(listOf(movie), store.saved)
        assertEquals("Light", store.theme)
    }
}
