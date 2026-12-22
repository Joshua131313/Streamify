package com.streamify.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.streamify.app.data.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Revision/session tests use only an in-memory backend and local identity; no Firebase sign-in or database. */
@RunWith(AndroidJUnit4::class)
class ProfileSyncTest {
    private class IsolatedContext(context: Context) : ContextWrapper(context) {
        private val prefix = "profile-sync-test-${UUID.randomUUID()}-"
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = baseContext.getSharedPreferences(prefix + name, mode)
    }
    private class Identity(@Volatile var uid: String? = "local-account-a")
    private class MemoryBackend : ProfileSyncBackend {
        val documents = ConcurrentHashMap<String, ProfileCloudDocument>()
        @Volatile var writes = 0
        var dropNextAcknowledgment = false
        var blockedOwner: String? = null
        val releaseLoad = CompletableDeferred<Unit>()
        override suspend fun load(uid: String): ProfileCloudDocument? {
            if (uid == blockedOwner) withContext(NonCancellable) { releaseLoad.await() }
            return documents[uid]
        }
        override suspend fun create(uid: String, payload: ProfileCloudPayload): ProfileCloudDocument = documents[uid] ?: ProfileCloudDocument(1, payload, true).also { documents[uid] = it; writes++ }
        override suspend fun commit(uid: String, revision: Long, payload: ProfileCloudPayload): ProfileCloudDocument {
            check(documents[uid]?.revision == revision) { PROFILE_CONFLICT }
            val next = ProfileCloudDocument(revision + 1, payload)
            documents[uid] = next; writes++
            if (dropNextAcknowledgment) { dropNextAcknowledgment = false; throw IOException("Simulated lost acknowledgment") }
            return next
        }
    }
    private val first = AppProfile("c4d90ed0-69e7-4a23-9514-0bb868b9dd96", "Account A", ProfileAvatar.OCEAN)
    private val second = AppProfile("080a0062-03b9-4e57-bf9d-a117454d5c9b", "Account B", ProfileAvatar.FOREST)
    private fun remote(profile: AppProfile, revision: Long = 1) = ProfileCloudDocument(revision,
        ProfileCloudPayload(listOf(ProfileCloudEntry(profile, "Light", "vidy", listOf(18), listOf("nba:13")))))

    private suspend fun localSession(setup: (LocalStore, MemoryBackend, Identity) -> Unit = { _, _, _ -> },
        body: suspend (ProfileRepository, LocalStore, MemoryBackend, Identity) -> Unit) {
        val context = IsolatedContext(ApplicationProvider.getApplicationContext())
        val app = FirebaseApp.initializeApp(context, FirebaseOptions.Builder().setProjectId("demo-streamify-profiles")
            .setApplicationId("1:123456789:android:profile-sync").setApiKey("demo-local-only").build(), "profile-sync-${UUID.randomUUID()}")
        val identity = Identity()
        val store = LocalStore(context) { identity.uid }
        val backend = MemoryBackend().also { it.documents[identity.uid!!] = remote(first) }
        var repository: ProfileRepository? = null
        try {
            withContext(Dispatchers.Main) {
                setup(store, backend, identity)
                repository = ProfileRepository(store, FirebaseAuth.getInstance(app), backend) { identity.uid }
            }
            body(requireNotNull(repository), store, backend, identity)
        } finally {
            backend.releaseLoad.complete(Unit)
            withContext(Dispatchers.Main) { repository?.close() }
            app.delete()
        }
    }
    private suspend fun eventually(condition: () -> Boolean) { withTimeout(7_000) { while (!condition()) delay(30) } }

    @Test fun existingIosProfilesPreserveLegacyLibraryAndCommitProfilePreferences() = runBlocking {
        val movie = Media(157336, MediaType.MOVIE, "Interstellar")
        localSession(setup = { store, _, _ -> store.saved = listOf(movie) }) { profiles, store, backend, owner ->
            eventually { !profiles.state.value.busy }
            withContext(Dispatchers.Main) {
                assertEquals(first, profiles.state.value.active)
                assertEquals(listOf(movie), store.saved)
                assertEquals("Light", store.theme); assertEquals("vidy", store.serverId)
                assertEquals(setOf("18"), store.favoriteGenres); assertEquals(setOf("nba:13"), store.favorites)
                profiles.select(first.id)
                profiles.update(first.id, "New name", ProfileAvatar.GOLD)
                store.theme = "System"; store.favoriteGenres = setOf("878")
            }
            eventually { backend.documents[owner.uid]!!.revision == 2L && !profiles.state.value.busy }
            val entry = backend.documents[owner.uid]!!.payload.profiles.single()
            assertEquals("New name", entry.profile.name); assertEquals(ProfileAvatar.GOLD, entry.profile.avatar)
            assertEquals("System", entry.appearance); assertEquals(listOf(878), entry.favoriteGenres)
            assertEquals(listOf("nba:13"), entry.followedTeams)
        }
    }

    @Test fun remoteConflictPreservesBothCopiesUntilUserExplicitlyReloads() = runBlocking {
        localSession { profiles, _, backend, owner ->
            eventually { !profiles.state.value.busy }
            withContext(Dispatchers.Main) {
                backend.documents[owner.uid!!] = remote(first.copy(name = "Other device"), 5)
                profiles.update(first.id, "Local edit", ProfileAvatar.GOLD)
            }
            eventually { profiles.state.value.status == PROFILE_CONFLICT }
            assertEquals("Local edit", profiles.state.value.active.name)
            assertEquals("Other device", backend.documents[owner.uid]!!.payload.profiles.single().profile.name)
            assertEquals(0, backend.writes)
            withContext(Dispatchers.Main) { profiles.reloadRemote() }
            eventually { profiles.state.value.active.name == "Other device" && !profiles.state.value.busy }
            assertEquals(0, backend.writes)
        }
    }

    @Test fun lostWriteAcknowledgmentIsReconciledBeforeSendingNewerEdit() = runBlocking {
        localSession { profiles, _, backend, owner ->
            eventually { !profiles.state.value.busy }
            withContext(Dispatchers.Main) {
                backend.dropNextAcknowledgment = true
                profiles.update(first.id, "First edit", ProfileAvatar.GOLD)
            }
            eventually { backend.documents[owner.uid]!!.revision == 2L && !profiles.state.value.busy }
            withContext(Dispatchers.Main) { profiles.update(first.id, "Second edit", ProfileAvatar.VIOLET) }
            eventually { backend.documents[owner.uid]!!.revision == 3L && !profiles.state.value.busy }
            assertEquals("Second edit", backend.documents[owner.uid]!!.payload.profiles.single().profile.name)
            assertEquals("Profile preferences synced", profiles.state.value.status)
            assertEquals(2, backend.writes)
        }
    }

    @Test fun accountSwitchIgnoresAnOldLoadThatCompletesAfterCancellation() = runBlocking {
        localSession(setup = { _, backend, _ ->
            backend.blockedOwner = "local-account-a"
            backend.documents["local-account-b"] = remote(second)
        }) { profiles, store, backend, owner ->
            withContext(Dispatchers.Main) { owner.uid = "local-account-b"; profiles.refreshAccountIdentity() }
            eventually { profiles.state.value.owner == owner.uid && !profiles.state.value.busy }
            backend.releaseLoad.complete(Unit)
            delay(150)
            assertEquals("local-account-b", profiles.state.value.owner)
            assertEquals(second, profiles.state.value.active)
            assertEquals("local-account-b:${second.id}", store.profileContext)
            assertEquals(0, backend.writes)
        }
    }
}
