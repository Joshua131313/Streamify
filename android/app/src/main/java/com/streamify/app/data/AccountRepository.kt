package com.streamify.app.data

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest
import java.util.Date
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

data class AccountState(
    val uid: String? = null, val name: String = "", val email: String = "", val genres: Set<String> = emptySet(),
    val onboardingComplete: Boolean = true, val loading: Boolean = false, val error: String? = null,
    val pendingWrites: Boolean = false, val offline: Boolean = false
)
data class LibraryState(val saved: List<Media>, val history: List<History>, val favorites: Set<String>, val searches: List<String>)

/** One session per app. Every callback is guarded against account changes. Guest data is never uploaded implicitly. */
class AccountRepository(
    val auth: FirebaseAuth, val db: FirebaseFirestore, val store: LocalStore,
    val profiles: ProfileRepository? = null,
    private val mediaLoader: suspend (Int, MediaType) -> Media
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _account = MutableStateFlow(AccountState())
    val account = _account.asStateFlow()
    private val _library = MutableStateFlow(localLibrary())
    val library = _library.asStateFlow()
    val signInCompleted = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val listeners = mutableListOf<ListenerRegistration>()
    private val snapshots = mutableMapOf<String, List<DocumentSnapshot>>()
    private val metadata = mutableMapOf<String, Pair<Boolean, Boolean>>()
    private val jobs = mutableMapOf<String, Job>()
    private val mediaCache = mutableMapOf<String, Media>()
    private val historyMetadataAttempts = mutableSetOf<String>()
    private val permits = Semaphore(6)
    private val playbackWrites = mutableMapOf<String, Job>()
    private val playbackWriteTimes = mutableMapOf<String, Long>()
    private var generation = 0
    private var profileHistory: ProfileHistorySync? = null
    private var historyPending = false
    private var connectedProfile = store.profileContext
    private var closed = false
    private val catalogCredentialSync = CatalogCredentialSync(auth, db, store)
    internal val catalogCredential = catalogCredentialSync.state
    private val authListener = FirebaseAuth.AuthStateListener { firebase ->
        val user = firebase.currentUser?.takeUnless { it.isAnonymous }
        catalogCredentialSync.connect(user?.uid)
        connect(user)
    }

    init {
        auth.addAuthStateListener(authListener)
        profiles?.let { profileStore -> scope.launch {
            profileStore.state.collect {
                if (connectedProfile != store.profileContext || (profileHistory == null && profileStore.cloudIdentityReady)) connect(auth.currentUser?.takeUnless { user -> user.isAnonymous })
                else { _account.value = _account.value.copy(genres = store.favoriteGenres, onboardingComplete = store.profileSetupComplete); publishLocal() }
            }
        } }
    }
    private fun localLibrary() = LibraryState(store.saved, store.history, store.favorites, store.searches)
    private fun publishLocal() { _library.value = localLibrary() }
    private fun current(uid: String, version: Int) = auth.currentUser?.uid == uid && generation == version && connectedProfile == store.profileContext
    private val localProfile get() = profiles != null && !profiles.isDefaultProfile

    private fun connect(user: FirebaseUser?) {
        if (closed) return
        profileHistory?.stop(); profileHistory = null; historyPending = false
        playbackWrites.values.forEach { it.cancel() }; playbackWrites.clear()
        generation++
        connectedProfile = store.profileContext
        val version = generation
        listeners.forEach { it.remove() }; listeners.clear()
        jobs.values.forEach { it.cancel() }; jobs.clear(); snapshots.clear(); metadata.clear(); mediaCache.clear(); historyMetadataAttempts.clear()
        publishLocal()
        _account.value = AccountState(user?.uid, user?.displayName.orEmpty(), user?.email.orEmpty(), genres = store.favoriteGenres,
            onboardingComplete = if (profiles != null) store.profileSetupComplete else true, loading = user != null)
        if (user == null) return
        val uid = user.uid
        val root = db.collection("users").document(uid)
        listeners += root.addSnapshotListener(MetadataChanges.INCLUDE) { document, error ->
            if (!current(uid, version)) return@addSnapshotListener
            if (error != null) { report(error); _account.value = _account.value.copy(loading = false); return@addSnapshotListener }
            if (document == null) return@addSnapshotListener
            metadata["profile"] = document.metadata.hasPendingWrites() to document.metadata.isFromCache
            val name = listOf((document.get("firstName") as? String), (document.get("lastName") as? String)).filterNotNull().joinToString(" ").trim()
            _account.value = _account.value.copy(name = name.ifBlank { user.displayName.orEmpty() },
                genres = if (profiles != null) store.favoriteGenres else (document.get("favoriteGenres") as? List<*>)?.mapNotNull { it?.toString()?.takeIf { s -> s.toIntOrNull() != null } }?.toSet().orEmpty(),
                onboardingComplete = if (profiles != null) store.profileSetupComplete else (document.get("onboardingComplete") as? Boolean) ?: false,
                loading = !document.exists() && document.metadata.isFromCache)
            updateStatus()
        }
        scope.launch {
            try { ensureProfile(user) } catch (error: Exception) { ensureActive(); if (current(uid, version)) report(error) }
        }
        val profileState = profiles?.state?.value
        if (profiles?.cloudIdentityReady == true && profileState?.owner == uid) {
            val preferences = store.dataPreferences
            val active = profileState.activeID
            val backend = FirebaseHistorySyncBackend(auth, db, uid, active, profileState.profiles.first().id,
                current = { current(uid, version) }, knownMedia = { id, type ->
                    val key = "${type.path}:$id"
                    mediaCache[key] ?: (store.history.map { it.media } + store.saved).firstOrNull { it.key == key }
                })
            profileHistory = ProfileHistorySync(backend, preferences.getString("historyCloudJournalV1", null), store.history,
                scope, current = { current(uid, version) }, persist = { preferences.edit().putString("historyCloudJournalV1", it).apply() },
                publish = { incoming -> if (current(uid, version)) {
                    val known = (store.history.map { it.media } + mediaCache.values).associateBy { it.key }
                    store.history = incoming.map { entry -> known[entry.media.key]?.let { entry.copy(media = mergeHistoryMedia(entry.media, it)) } ?: entry }
                    publishLocal(); repairHistoryMetadata(uid, version)
                } },
                status = { message, pending -> if (current(uid, version)) {
                    historyPending = pending
                    _account.value = _account.value.copy(error = message)
                    updateStatus()
                } })
        }
        val collections = if (localProfile) emptyList() else if (profiles != null) listOf("savedMedia", "searchHistory") else listOf("savedMedia", "watchHistory", "favoriteTeams", "searchHistory")
        collections.forEach { name ->
            val query: Query = when (name) {
                "watchHistory" -> root.collection(name).orderBy("updatedAt", Query.Direction.DESCENDING).limit(200)
                "searchHistory" -> root.collection(name).orderBy("timeStamp", Query.Direction.DESCENDING).limit(100)
                else -> root.collection(name)
            }
            listeners += query.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (!current(uid, version)) return@addSnapshotListener
                if (error != null) { report(error); return@addSnapshotListener }
                if (snapshot == null) return@addSnapshotListener
                metadata[name] = snapshot.metadata.hasPendingWrites() to snapshot.metadata.isFromCache
                snapshots[name] = snapshot.documents
                updateStatus()
                jobs.remove(name)?.cancel()
                jobs[name] = scope.launch {
                  try {
                    when (name) {
                        "savedMedia" -> {
                            val items = hydrate(snapshot.documents)
                            if (current(uid, version)) store.saved = (store.saved.filter { it.type == MediaType.ANIME } + items.map { it.second }).distinctBy { it.key }
                        }
                        "watchHistory" -> {
                            val items = hydrate(snapshot.documents)
                            if (current(uid, version)) store.history = (store.history.filter { it.media.type == MediaType.ANIME } + items.map { (doc, media) -> History(media,
                                cloudPositiveInt(doc.get("season")), cloudPositiveInt(doc.get("episode")),
                                (doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) as? com.google.firebase.Timestamp)?.toDate()?.time ?: 0L,
                                (doc.get("positionSeconds") as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 } ?: 0.0,
                                (doc.get("durationSeconds") as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0 } ?: 0.0)
                            }.map { remote -> store.history.firstOrNull { it.media.key == remote.media.key && it.watchedAt > remote.watchedAt } ?: remote }).sortedByDescending { it.watchedAt }.distinctBy { it.media.key }
                        }
                        "favoriteTeams" -> if (current(uid, version)) store.favorites = snapshot.documents.mapNotNull { doc ->
                            val league = League.entries.firstOrNull { it.name.equals((doc.get("league") as? String), true) } ?: return@mapNotNull null
                            (doc.get("abbrev") as? String)?.takeIf { it.isNotBlank() }?.let { teamCloudKey(league, it) }
                        }.toSet()
                        "searchHistory" -> if (current(uid, version)) store.searches = snapshot.documents.mapNotNull { (it.get("searchValue") as? String) }.distinct().take(12)
                    }
                    if (current(uid, version)) publishLocal()
                  } catch (failure: Exception) { ensureActive(); if (current(uid, version)) report(failure) }
                }
            }
        }
    }

    private suspend fun hydrate(documents: List<DocumentSnapshot>): List<Pair<DocumentSnapshot, Media>> = coroutineScope {
        val known = (_library.value.saved + _library.value.history.map { it.media }).associateBy { it.key }
        documents.map { document -> async {
            val ref = CloudMediaRef.parse(document.data.orEmpty()) ?: return@async null
            val media = known[ref.key]?.takeUnless { it.title.startsWith("Unavailable title #") } ?: mediaCache[ref.key] ?: permits.withPermit {
                try { mediaLoader(ref.id, ref.type).also { mediaCache[ref.key] = it } }
                catch (_: Exception) { ensureActive(); Media(ref.id, ref.type, "Unavailable title #${ref.id}") }
            }
            document to media
        } }.awaitAll().filterNotNull()
    }

    /** Catalog enrichment is optional and bounded; history/episode/progress become available first. */
    private fun repairHistoryMetadata(uid: String, version: Int) {
        store.history.filter { it.media.title.isBlank() || it.media.title.startsWith("Unavailable title #") ||
            (it.media.poster.isBlank() && it.media.backdrop.isBlank()) }.forEach { entry ->
            val key = entry.media.key
            if (!historyMetadataAttempts.add(key)) return@forEach
            jobs["history-metadata:$key"] = scope.launch {
                try {
                    val repaired = permits.withPermit { withTimeout(6_000) { mediaLoader(entry.media.id, entry.media.type) } }
                    ensureActive()
                    if (!current(uid, version)) return@launch
                    mediaCache[key] = repaired
                    // Enrichment changes metadata only, retaining the latest episode, position and original watch timestamp.
                    store.history = store.history.map { latest -> if (latest.media.key == key) latest.copy(media = mergeHistoryMedia(repaired, latest.media)) else latest }
                    publishLocal()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Missing catalog data never blocks playback history synchronization. */ }
            }
        }
    }

    private fun updateStatus() {
        val expected = if (localProfile) 0 else if (profiles != null) 2 else 4
        _account.value = _account.value.copy(loading = snapshots.size < expected || !metadata.containsKey("profile"),
            pendingWrites = historyPending || metadata.values.any { it.first }, offline = metadata.values.any { it.second })
    }
    private fun report(error: Exception) { _account.value = _account.value.copy(loading = false, error = error.localizedMessage ?: "Account sync failed. Please retry.") }
    fun clearError() { _account.value = _account.value.copy(error = null) }
    fun showError(error: Exception) { report(error) }
    internal fun saveCatalogCredential(owner: String?, key: String): String? = catalogCredentialSync.save(owner, key)
    internal fun retryCatalogCredential() = catalogCredentialSync.retry()
    fun retrySync() {
        val user = auth.currentUser?.takeUnless { it.isAnonymous }
        catalogCredentialSync.retry()
        connect(user)
    }
    private fun track(task: Task<Void>, uid: String) {
        val version = generation
        task.addOnFailureListener { if (current(uid, version)) report(it) }
    }
    private fun collection(name: String): CollectionReference? {
        val uid = account.value.uid ?: return null
        if (!snapshots.containsKey(name)) { report(IllegalStateException("Your account data is still loading. Try again shortly.")); return null }
        return db.collection("users").document(uid).collection(name)
    }
    private fun mutate(name: String, action: (CollectionReference, String) -> Task<Void>) {
        val uid = account.value.uid ?: return
        val ref = collection(name) ?: return
        clearError(); track(action(ref, uid), uid)
    }

    fun toggleSaved(media: Media) {
        if (account.value.uid == null || localProfile || media.type == MediaType.ANIME) {
            store.saved = if (store.saved.any { it.key == media.key }) store.saved.filterNot { it.key == media.key } else listOf(media) + store.saved
            publishLocal(); return
        }
        mediaCache[media.key] = media
        mutate("savedMedia") { ref, _ ->
            val existing = snapshots["savedMedia"].orEmpty().filter { CloudMediaRef.parse(it.data.orEmpty())?.key == media.key }
            if (existing.isEmpty()) ref.document("${media.type.path}-${media.id}").set(mapOf("mediaId" to media.id, "mediaType" to media.type.path))
            else db.batch().also { batch -> existing.forEach { batch.delete(it.reference) } }.commit()
        }
    }
    fun record(media: Media, season: Int = 1, episode: Int = 1) {
        val realUid = auth.currentUser?.takeUnless { it.isAnonymous }?.uid
        if (profiles != null) {
            if (realUid != account.value.uid) return
            val old = store.history.firstOrNull { it.media.key == media.key && it.season == season && it.episode == episode }
            val entry = (old ?: History(media, season.coerceAtLeast(1), episode.coerceAtLeast(1))).copy(media = media, watchedAt = System.currentTimeMillis())
            store.history = listOf(entry) + store.history.filterNot { it.media.key == media.key }; publishLocal()
            profileHistory?.put(entry, metadataOnly = true)
            return
        }
        if (realUid != account.value.uid || (realUid != null && !localProfile && !snapshots.containsKey("watchHistory"))) return
        val previous = store.history.firstOrNull { it.media.key == media.key && it.season == season && it.episode == episode }
        if (previous != null || snapshots["watchHistory"].orEmpty().any { doc ->
            CloudMediaRef.parse(doc.data.orEmpty())?.key == media.key && cloudPositiveInt(doc.get("season")) == season && cloudPositiveInt(doc.get("episode")) == episode
        }) return
        val entry = History(media, season, episode)
        if (account.value.uid == null || localProfile || media.type == MediaType.ANIME) { store.history = listOf(entry) + store.history.filterNot { it.media.key == media.key }; publishLocal(); return }
        mediaCache[media.key] = media
        // Preserve existing progress even while media metadata is still being hydrated.
        val uid = account.value.uid ?: return
        val payload = mutableMapOf<String, Any>("mediaId" to media.id, "mediaType" to media.type.path,
            "genreIds" to media.genreIds, "updatedAt" to Timestamp(Date(entry.watchedAt)), "positionSeconds" to 0.0, "durationSeconds" to 0.0, "progressVersion" to 1)
        if (media.type == MediaType.TV) { payload["season"] = season.coerceAtLeast(1); payload["episode"] = episode.coerceAtLeast(1) }
        track(db.collection("users").document(uid).collection("watchHistory").document("${media.type.path}-${media.id}").set(payload, SetOptions.merge()), uid)
    }
    /** Progress is scoped to the identity that opened this player, never a later account. */
    fun savePlayback(entry: History, owner: String?, cloud: Boolean, profileContext: String = store.profileContext) {
        if (auth.currentUser?.takeUnless { it.isAnonymous }?.uid != owner || store.profileContext != profileContext) return
        store.history = listOf(entry) + store.history.filterNot { it.media.key == entry.media.key }
        publishLocal()
        if (profiles != null) { profileHistory?.checkpoint(entry, cloud); return }
        if (!cloud || owner == null || localProfile || entry.media.type == MediaType.ANIME) return
        mediaCache[entry.media.key] = entry.media
        val payload = mapOf("mediaId" to entry.media.id, "mediaType" to entry.media.type.path, "genreIds" to entry.media.genreIds,
            "season" to entry.season, "episode" to entry.episode, "positionSeconds" to entry.positionSeconds,
            "durationSeconds" to entry.durationSeconds, "progressVersion" to 1, "updatedAt" to Timestamp(Date(entry.watchedAt)))
        val key = "$owner:${entry.media.key}"
        playbackWrites.remove(key)?.cancel()
        val version = generation
        playbackWrites[key] = scope.launch {
            delay(((playbackWriteTimes[key] ?: 0L) + 10_000 - System.currentTimeMillis()).coerceAtLeast(0))
            if (!current(owner, version)) return@launch
            playbackWriteTimes[key] = System.currentTimeMillis()
            track(db.collection("users").document(owner).collection("watchHistory").document("${entry.media.type.path}-${entry.media.id}").set(payload, SetOptions.merge()), owner)
        }
    }
    fun removeHistory(media: Media) {
        account.value.uid?.let { playbackWrites.remove("$it:${media.key}")?.cancel() }
        if (profiles != null) {
            if (account.value.uid != null && profileHistory == null) {
                report(IllegalStateException("Your profile history is still loading. Retry when your account profiles are ready.")); return
            }
            store.history = store.history.filterNot { it.media.key == media.key }; publishLocal()
            profileHistory?.remove(media)
            return
        }
        if (account.value.uid == null || localProfile || media.type == MediaType.ANIME) { store.history = store.history.filterNot { it.media.key == media.key }; publishLocal(); return }
        mutate("watchHistory") { ref, _ -> db.batch().also { batch ->
            batch.delete(ref.document("${media.type.path}-${media.id}"))
            snapshots["watchHistory"].orEmpty().filter { CloudMediaRef.parse(it.data.orEmpty())?.key == media.key }.forEach { batch.delete(it.reference) }
        }.commit() }
    }
    fun isFollowing(league: League, team: Team, favorites: Set<String> = library.value.favorites) = teamCloudKey(league, team.abbreviation) in favorites || "${league.name}:${team.id}" in favorites || "${league.profileKey}:${team.id}" in favorites
    fun toggleTeam(league: League, team: Team) {
        val key = teamCloudKey(league, team.abbreviation)
        if (account.value.uid == null || profiles != null) {
            val nativeKey = "${league.profileKey}:${team.id}"
            store.favorites = if (isFollowing(league, team)) store.favorites - key - "${league.name}:${team.id}" - nativeKey else store.favorites + if (profiles != null) nativeKey else key
            publishLocal(); return
        }
        mutate("favoriteTeams") { ref, _ ->
            val existing = snapshots["favoriteTeams"].orEmpty().filter { (it.get("league") as? String).equals(league.name, true) && (it.get("abbrev") as? String)?.let { value -> teamCloudKey(league, value) } == key }
            if (existing.isEmpty()) ref.document(key.replace(':', '-')).set(mapOf("abbrev" to webTeamAbbreviation(league, team.abbreviation), "league" to league.name, "name" to team.name, "timeStamp" to FieldValue.serverTimestamp()))
            else db.batch().also { batch -> existing.forEach { batch.delete(it.reference) } }.commit()
        }
    }
    fun rememberSearch(value: String) {
        val term = value.trim().take(200).takeIf { it.isNotBlank() } ?: return
        if (account.value.uid == null || localProfile) { store.searches = listOf(term) + store.searches.filterNot { it == term }; publishLocal(); return }
        val uid = account.value.uid ?: return
        val key = MessageDigest.getInstance("SHA-256").digest(term.toByteArray()).joinToString("") { "%02x".format(it) }
        track(db.collection("users").document(uid).collection("searchHistory").document(key).set(mapOf("searchValue" to term, "timeStamp" to FieldValue.serverTimestamp())), uid)
    }
    suspend fun clearSearches() {
        val uid = account.value.uid
        if (uid == null || localProfile) { store.searches = emptyList(); publishLocal(); return }
        val profileContext = store.profileContext
        val ref = db.collection("users").document(uid).collection("searchHistory")
        // Read all pages, including entries outside the recent-search listener's limit.
        while (auth.currentUser?.uid == uid && store.profileContext == profileContext) {
            val page = ref.limit(400).get(Source.SERVER).await()
            if (page.isEmpty) break
            check(auth.currentUser?.uid == uid && store.profileContext == profileContext) { "Account or profile changed." }
            db.batch().also { batch -> page.documents.forEach { batch.delete(it.reference) } }.commit().await()
        }
    }
    suspend fun ensureProfile(user: FirebaseUser = auth.currentUser ?: error("Sign in first.")) {
        val ref = db.collection("users").document(user.uid)
        db.runTransaction { tx ->
            if (!tx.get(ref).exists()) {
                val parts = user.displayName.orEmpty().trim().split(" ", limit = 2)
                tx.set(ref, mapOf("userId" to user.uid, "email" to user.email, "firstName" to parts.firstOrNull().orEmpty(),
                    "lastName" to parts.getOrNull(1).orEmpty(), "onboardingComplete" to false,
                    "createdAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp()))
            }
        }.await()
    }
    suspend fun signInGoogle(idToken: String) {
        auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await(); ensureProfile()
        profiles?.finishSignIn(auth.currentUser?.uid ?: error("Account changed."))
        signInCompleted.tryEmit(Unit)
    }
    suspend fun signInWithEmail(email: String, password: String, createAccount: Boolean = false) {
        val address = email.trim()
        require(address.isNotEmpty() && password.isNotEmpty()) { "Enter your email and password." }
        if (createAccount) auth.createUserWithEmailAndPassword(address, password).await()
        else auth.signInWithEmailAndPassword(address, password).await()
        ensureProfile()
        profiles?.finishSignIn(auth.currentUser?.uid ?: error("Account changed."))
        signInCompleted.tryEmit(Unit)
    }

    suspend fun approveDevice(code: String) {
        require(Regex("[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{10}").matches(code)) { "Enter the code shown on your TV." }
        val user = auth.currentUser?.takeUnless { it.isAnonymous } ?: error("Sign in first.")
        val token = user.getIdToken(true).await().token ?: error("Could not verify your account.")
        check(auth.currentUser?.uid == user.uid) { "Account changed. Try again." }
        deviceAuthRequest("approve", JSONObject().put("code", code), token)
    }

    suspend fun receiveDeviceSignIn(token: String) {
        check(auth.currentUser?.isAnonymous != false) { "You’re already signed in." }
        auth.signInWithCustomToken(token).await()
        ensureProfile()
        profiles?.finishSignIn(auth.currentUser?.uid ?: error("Account changed."))
        signInCompleted.tryEmit(Unit)
    }
    suspend fun savePreferences(genres: Set<String>, complete: Boolean = true) {
        if (profiles != null) {
            store.favoriteGenres = genres
            store.profileSetupComplete = complete
            _account.value = _account.value.copy(genres = store.favoriteGenres, onboardingComplete = complete)
            profiles.refreshPreferences()
            return
        }
        val uid = auth.currentUser?.uid ?: error("Sign in first.")
        ensureProfile()
        check(auth.currentUser?.uid == uid) { "Account changed." }
        db.collection("users").document(uid).update(mapOf("favoriteGenres" to genres.filter { it.toIntOrNull() != null }.take(40),
            "onboardingComplete" to complete, "updatedAt" to FieldValue.serverTimestamp())).await()
    }
    fun signOut() { auth.signOut() }
    suspend fun close() = withContext(Dispatchers.Main.immediate) {
        closed = true
        auth.removeAuthStateListener(authListener)
        catalogCredentialSync.close()
        listeners.forEach { it.remove() }; listeners.clear()
        profileHistory?.stop(); profileHistory = null
        scope.cancel()
        profiles?.close()
    }

    companion object {
        @Volatile private var instance: AccountRepository? = null
        fun get(context: Context): AccountRepository = instance ?: synchronized(this) {
            instance ?: LocalStore(context.applicationContext).let { store ->
                val auth = FirebaseAuth.getInstance(); val db = FirebaseFirestore.getInstance()
                val profiles = ProfileRepository(store, auth, FirebaseProfileSyncBackend(auth, db))
                AccountRepository(auth, db, store, profiles,
                { id, type -> StreamifyRepository(store).media(id, type) }).also { instance = it } }
        }
    }
}

internal class DeviceAuthException(val status: Int) : IllegalStateException(when (status) {
    409 -> "This code has already been used or cancelled. Get a new code on your TV."
    410 -> "This code has expired. Get a new code on your TV."
    401 -> "Your account could not be verified. Sign in again and retry."
    429 -> "Too many attempts. Wait a minute and try again."
    else -> "Phone sign-in is temporarily unavailable. Try again later."
})

internal suspend fun deviceAuthRequest(action: String, body: JSONObject, token: String? = null): JSONObject =
    withContext(Dispatchers.IO) {
        val connection = URL("https://streamify.watch/api/device-auth/$action").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status !in 200..299) throw DeviceAuthException(status)
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally { connection.disconnect() }
    }

internal fun cloudPositiveInt(value: Any?): Int = when (value) {
    is Number -> value.toInt()
    is String -> value.toIntOrNull() ?: 1
    else -> 1
}.coerceAtLeast(1)
