package com.streamify.app.data

import android.content.SharedPreferences
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import org.json.JSONArray

data class ProfileState(val profiles: List<AppProfile>, val activeID: String, val owner: String?,
    val requiresSelection: Boolean = true, val canEdit: Boolean = true, val status: String = "Saved on this device", val busy: Boolean = false) {
    val active get() = profiles.first { it.id == activeID }
    val context get() = "${owner ?: "guest"}:$activeID"
}

interface ProfileSyncBackend {
    suspend fun load(uid: String): ProfileCloudDocument?
    suspend fun create(uid: String, payload: ProfileCloudPayload): ProfileCloudDocument
    suspend fun commit(uid: String, revision: Long, payload: ProfileCloudPayload): ProfileCloudDocument
    suspend fun legacyPreferences(uid: String): Pair<Set<String>?, Set<String>?> = null to null
}

/** Uses the existing iOS document and optimistic revision; never overwrites another device's edits. */
class FirebaseProfileSyncBackend(private val auth: FirebaseAuth, private val db: FirebaseFirestore) : ProfileSyncBackend {
    private fun checkOwner(uid: String) { check(auth.currentUser?.takeUnless { it.isAnonymous }?.uid == uid) { "Account changed. Retry profile sync." } }
    private fun reference(uid: String) = db.collection("users").document(uid).collection("profileSettings").document("native-v1")
    override suspend fun load(uid: String): ProfileCloudDocument? = withTimeout(15_000) {
        checkOwner(uid)
        val document = reference(uid).get(Source.SERVER).await()
        checkOwner(uid)
        if (document.exists()) ProfileCloudDocument.decode(document.data.orEmpty()) else null
    }
    override suspend fun create(uid: String, payload: ProfileCloudPayload) = write(uid, null, payload)
    override suspend fun commit(uid: String, revision: Long, payload: ProfileCloudPayload) = write(uid, revision, payload)
    override suspend fun legacyPreferences(uid: String): Pair<Set<String>?, Set<String>?> = withTimeout(15_000) {
        checkOwner(uid)
        val root = db.collection("users").document(uid)
        val document = root.get(Source.SERVER).await()
        val teams = root.collection("favoriteTeams").get(Source.SERVER).await()
        checkOwner(uid)
        val genres = (document.get("favoriteGenres") as? List<*>)?.mapNotNull { (it as? Number)?.toInt() ?: (it as? String)?.toIntOrNull() }?.filter { it > 0 }?.map { it.toString() }?.toSet()
        val keys = teams.documents.mapNotNull { team ->
            val league = League.entries.firstOrNull { it.name.equals(team.get("league") as? String, true) } ?: return@mapNotNull null
            val abbreviation = team.get("abbrev") as? String ?: return@mapNotNull null
            val id = runCatching { withTimeout(4_000) { SportsData.teams(league).firstOrNull { webTeamAbbreviation(league, it.team.abbreviation) == webTeamAbbreviation(league, abbreviation) }?.team?.id } }.getOrElse { ensureActive(); null }
            id?.let { "${league.profileKey}:$it" } ?: teamCloudKey(league, abbreviation)
        }.toSet()
        genres to keys
    }
    private suspend fun write(uid: String, revision: Long?, payload: ProfileCloudPayload): ProfileCloudDocument = withTimeout(15_000) {
        checkOwner(uid)
        val encoded = payload.encode()
        val ref = reference(uid)
        val result = db.runTransaction { transaction ->
            checkOwner(uid)
            val snapshot = transaction.get(ref)
            if (snapshot.exists()) {
                val remote = ProfileCloudDocument.decode(snapshot.data.orEmpty())
                if (revision == null) return@runTransaction remote
                check(remote.revision == revision) { PROFILE_CONFLICT }
            } else check(revision == null) { PROFILE_CONFLICT }
            val next = (revision ?: 0L) + 1
            checkOwner(uid)
            transaction.set(ref, mapOf("schemaVersion" to 1, "revision" to next, "payload" to encoded, "updatedAt" to FieldValue.serverTimestamp()))
            ProfileCloudDocument(next, payload, createdNew = revision == null)
        }.await()
        checkOwner(uid)
        result
    }
}

const val PROFILE_CONFLICT = "Profiles changed on another device. Reload account profiles to use those changes. Your edits are still saved here."

/** Local libraries stay per account/profile; the shared native document syncs only profile preferences. */
class ProfileRepository(private val store: LocalStore, private val auth: FirebaseAuth, private val backend: ProfileSyncBackend,
    private val identity: () -> String? = { auth.currentUser?.takeUnless { it.isAnonymous }?.uid }) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var owner = identity()
    private var registry = store.profileRegistry(owner)
    private var generation = 0
    private var applying = false
    private var syncJob: Job? = null
    private var watched: SharedPreferences? = null
    private val _state = MutableStateFlow(restore(owner))
    val state = _state.asStateFlow()
    val isDefaultProfile get() = _state.value.activeID == registry.getString("defaultID", null)
    internal val cloudIdentityReady get() = owner != null && _state.value.owner == owner && _state.value.canEdit &&
        !_state.value.busy && registry.getLong("revision", 0) > 0
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!applying && key in setOf("theme", "server", "favoriteGenres", "favorites")) changed()
    }
    private val authListener = FirebaseAuth.AuthStateListener { refreshAccountIdentity() }

    init {
        activate(_state.value.activeID)
        auth.addAuthStateListener(authListener)
        if (owner != null) retrySync()
    }
    internal fun refreshAccountIdentity() {
        val next = identity()
        if (next != owner) switchAccount(next)
    }
    private fun restore(uid: String?): ProfileState {
        val registry = store.profileRegistry(uid)
        val profiles = runCatching {
            val array = JSONArray(registry.getString("profiles", "[]"))
            (0 until array.length()).map { AppProfile.parse(array.getJSONObject(it)) }.takeIf { it.size in 1..5 && it.map { p -> p.id }.distinct().size == it.size }
        }.getOrNull() ?: listOf(AppProfile(name = "My profile"))
        val active = profiles.firstOrNull { it.id == registry.getString("activeID", null) } ?: profiles.first()
        registry.edit().putString("profiles", JSONArray(profiles.map { it.json() }).toString()).putString("activeID", active.id)
            .also { if (!registry.contains("defaultID")) it.putString("defaultID", profiles.first().id) }.apply()
        return ProfileState(profiles, active.id, uid, canEdit = uid == null || registry.getLong("revision", 0) > 0,
            status = if (uid == null) "Saved on this device" else "Loading account profiles…", busy = uid != null)
    }
    private fun switchAccount(next: String?) {
        generation++; syncJob?.cancel(); syncJob = null
        watched?.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        owner = next; registry = store.profileRegistry(next)
        val restored = restore(next)
        activate(restored.activeID)
        _state.value = restored
        if (next != null) retrySync()
    }
    private fun activate(id: String) {
        watched?.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        store.activateProfile(owner, id, migrateLegacy = id == registry.getString("defaultID", null))
        watched = store.dataPreferences.also { it.registerOnSharedPreferenceChangeListener(preferenceListener) }
        registry.edit().putString("activeID", id).apply()
    }
    fun showChooser() { _state.value = _state.value.copy(requiresSelection = true) }
    fun cancelChooser() { _state.value = _state.value.copy(requiresSelection = false) }
    fun select(id: String) {
        require(_state.value.profiles.any { it.id == id })
        activate(id)
        _state.value = _state.value.copy(activeID = id, requiresSelection = false)
    }
    fun add(name: String, avatar: ProfileAvatar) {
        check(_state.value.canEdit) { "Connect to load account profiles before editing." }
        check(_state.value.profiles.size < 5) { "You can have up to five profiles." }
        val profile = AppProfile(name = name, avatar = avatar).validated()
        _state.value = _state.value.copy(profiles = _state.value.profiles + profile)
        persistProfiles(); changed()
    }
    fun update(id: String, name: String, avatar: ProfileAvatar) {
        check(_state.value.canEdit) { "Connect to load account profiles before editing." }
        val updated = AppProfile(id, name, avatar).validated()
        require(_state.value.profiles.any { it.id == id })
        _state.value = _state.value.copy(profiles = _state.value.profiles.map { if (it.id == id) updated else it })
        persistProfiles(); changed()
    }
    fun remove(id: String) {
        check(_state.value.canEdit) { "Connect to load account profiles before editing." }
        check(_state.value.profiles.size > 1) { "Keep at least one profile." }
        val remaining = _state.value.profiles.filterNot { it.id == id }
        require(remaining.size < _state.value.profiles.size)
        val active = _state.value.activeID.takeUnless { it == id } ?: remaining.first().id
        // Deleting the legacy/default profile must never move its web library into another profile.
        activate(active); store.removeProfile(owner, id)
        _state.value = _state.value.copy(profiles = remaining, activeID = active, requiresSelection = true)
        persistProfiles(); changed()
    }
    private fun persistProfiles() { registry.edit().putString("profiles", JSONArray(_state.value.profiles.map { it.json() }).toString()).apply() }
    private fun payload() = ProfileCloudPayload(_state.value.profiles.map { profile ->
        val prefs = store.profilePrefs(owner, profile.id)
        ProfileCloudEntry(profile, prefs.getString("theme", "Dark") ?: "Dark", prefs.getString("server", "streamex") ?: "streamex",
            prefs.getStringSet("favoriteGenres", emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.filter { it > 0 }.sorted(),
            prefs.getStringSet("favorites", emptySet()).orEmpty().sorted())
    }).validated()
    private fun changed() {
        if (owner == null) { _state.value = _state.value.copy(status = "Saved on this device"); return }
        if (!_state.value.canEdit) return
        registry.edit().putString("pending", payload().encode()).apply()
        _state.value = _state.value.copy(status = "Changes saved here · sync pending")
        if (syncJob?.isActive != true) retrySync(delayMillis = 450)
    }
    fun refreshPreferences() { changed() }
    fun reloadRemote() {
        // Explicit conflict resolution uses the server copy. Local library files remain untouched.
        registry.edit().remove("pending").remove("inFlight").remove("inFlightRevision").apply()
        retrySync()
    }
    fun retrySync(delayMillis: Long = 0) {
        if (syncJob?.isActive == true) return
        val uid = owner ?: return
        val version = generation
        syncJob = scope.launch {
            if (delayMillis > 0) delay(delayMillis)
            _state.value = _state.value.copy(busy = true, status = if (registry.getLong("revision", 0) == 0L) "Loading account profiles…" else "Syncing profile preferences…")
            try {
                var remote = backend.load(uid)
                checkCurrent(uid, version)
                if (registry.getLong("revision", 0) == 0L) {
                    if (remote == null) {
                        val legacy = backend.legacyPreferences(uid)
                        checkCurrent(uid, version)
                        applying = true
                        try {
                            legacy.first?.let { store.favoriteGenres = it }
                            legacy.second?.let { store.favorites = store.favorites + it }
                        } finally { applying = false }
                        remote = backend.create(uid, payload()).also { checkCurrent(uid, version) }
                    }
                    applyRemote(remote!!, importLegacy = true)
                } else {
                    while (true) {
                        checkCurrent(uid, version)
                        val pendingRaw = registry.getString("pending", null)
                        if (pendingRaw == null) { if (remote != null) applyRemote(remote); break }
                        val pending = ProfileCloudPayload.decode(pendingRaw)
                        val current = remote ?: error(PROFILE_CONFLICT)
                        var baseline = registry.getLong("revision", 0)
                        if (current.payload == pending) {
                            registry.edit().putLong("revision", current.revision).remove("pending").remove("inFlight").remove("inFlightRevision").apply()
                            break
                        }
                        val inFlight = registry.getString("inFlight", null)?.let { ProfileCloudPayload.decode(it) }
                        if (current.revision == registry.getLong("inFlightRevision", -2) + 1 && current.payload == inFlight) {
                            baseline = current.revision; registry.edit().putLong("revision", baseline).remove("inFlight").remove("inFlightRevision").apply()
                        }
                        check(current.revision == baseline) { PROFILE_CONFLICT }
                        registry.edit().putString("inFlight", pendingRaw).putLong("inFlightRevision", baseline).apply()
                        remote = backend.commit(uid, baseline, pending)
                        checkCurrent(uid, version)
                        registry.edit().putLong("revision", remote.revision).remove("inFlight").remove("inFlightRevision")
                            .also { if (registry.getString("pending", null) == pendingRaw) it.remove("pending") }.apply()
                        if (!registry.contains("pending")) break
                    }
                }
                _state.value = _state.value.copy(canEdit = true, busy = false, status = "Profile preferences synced")
            } catch (failure: Exception) {
                ensureActive()
                if (owner == uid && generation == version) _state.value = _state.value.copy(busy = false,
                    status = if (failure is TimeoutCancellationException) "Account service did not respond. Changes are saved here; retry sync." else failure.localizedMessage ?: "Profile sync unavailable. Your profiles remain on this device.")
            }
        }
    }
    private fun checkCurrent(uid: String, version: Int) { check(owner == uid && generation == version && identity() == uid) { "Account changed." } }
    private fun applyRemote(document: ProfileCloudDocument, importLegacy: Boolean = false) {
        val previous = _state.value
        val entries = document.payload.validated().profiles
        val profiles = entries.map { it.profile }
        if (importLegacy) store.copyProfileLibrary(owner, previous.profiles.first().id, profiles.first().id)
        applying = true
        try {
            entries.forEach { entry ->
                val prefs = store.profilePrefs(owner, entry.profile.id)
                val previousServer = prefs.getString("server", null)
                prefs.edit().putString("theme", entry.appearance).putString("server", entry.serverID)
                    .also { editor ->
                        if (previousServer != null && previousServer != entry.serverID) {
                            editor.putString("catalogPlayback.provider", entry.serverID)
                        }
                    }
                    .putStringSet("favoriteGenres", entry.favoriteGenres.map { it.toString() }.toSet())
                    .putStringSet("favorites", entry.followedTeams.toSet()).apply()
            }
            val active = profiles.firstOrNull { it.id == previous.activeID }?.id ?: profiles.first().id
            if (importLegacy) registry.edit().putString("defaultID", profiles.first().id).apply()
            activate(active)
            _state.value = previous.copy(profiles = profiles, activeID = active, canEdit = true,
                requiresSelection = previous.requiresSelection || profiles.none { it.id == previous.activeID })
            persistProfiles()
            registry.edit().putLong("revision", document.revision).remove("pending").remove("inFlight").remove("inFlightRevision").apply()
        } finally { applying = false }
    }
    suspend fun finishSignIn(uid: String) {
        withTimeout(50_000) { while (_state.value.owner != uid || _state.value.busy) delay(50) }
        check(_state.value.owner == uid && _state.value.canEdit) { "Your account profiles could not be loaded. Retry from the profile screen." }
        select(_state.value.activeID)
    }
    fun close() { watched?.unregisterOnSharedPreferenceChangeListener(preferenceListener); auth.removeAuthStateListener(authListener); scope.cancel() }
}
