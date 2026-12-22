package com.streamify.app.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await

internal interface HistorySyncBackend {
    fun listen(receive: (Map<String, SharedHistoryRecord>) -> Unit, failed: (Exception) -> Unit): () -> Unit
    suspend fun commit(id: String, mutation: HistoryMutation): SharedHistoryRecord
    suspend fun legacy(): List<History>
}

internal class FirebaseHistorySyncBackend(private val auth: FirebaseAuth, private val db: FirebaseFirestore,
    private val uid: String, private val profileID: String, private val firstProfileID: String,
    private val current: () -> Boolean, private val knownMedia: (Int, MediaType) -> Media?) : HistorySyncBackend {
    private val collection = db.collection(historyProfilePath(uid, profileID))
    private fun checkSession() { check(current() && auth.currentUser?.takeUnless { it.isAnonymous }?.uid == uid) { "Account or profile changed." } }
    override fun listen(receive: (Map<String, SharedHistoryRecord>) -> Unit, failed: (Exception) -> Unit): () -> Unit {
        val registration = collection.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (!current()) return@addSnapshotListener
            if (error != null) { failed(error); return@addSnapshotListener }
            if (snapshot != null) receive(snapshot.documents.mapNotNull { doc ->
                SharedHistoryRecord.decode(doc.id, doc.data.orEmpty())?.let { doc.id to it }
            }.toMap())
        }
        return { registration.remove() }
    }
    override suspend fun commit(id: String, mutation: HistoryMutation): SharedHistoryRecord = withTimeout(15_000) {
        checkSession()
        val reference = collection.document(id)
        val result = db.runTransaction { tx ->
            checkSession()
            val old = tx.get(reference).data?.let { SharedHistoryRecord.decode(id, it) }
            val winner = resolveHistoryWrite(id, old, mutation)
            checkSession()
            if (winner != old) tx.set(reference, winner.fields())
            winner
        }.await()
        checkSession(); result
    }
    override suspend fun legacy(): List<History> = withTimeout(30_000) {
        checkSession()
        val root = db.collection("users").document(uid)
        val migration = root.collection("profileSettings").document("history-migration-v1")
        val target = db.runTransaction { tx ->
            checkSession()
            val snapshot = tx.get(migration)
            val id = historyMigrationTarget(snapshot.data, firstProfileID)
            checkSession()
            if (!snapshot.exists()) tx.set(migration, mapOf("schemaVersion" to 1, "profileID" to id))
            id
        }.await()
        checkSession()
        if (!target.equals(profileID, true)) return@withTimeout emptyList()
        val snapshot = root.collection("watchHistory").get(Source.SERVER).await()
        checkSession()
        val values = mutableListOf<History>()
        for (document in snapshot.documents) {
            checkSession()
            val ref = CloudMediaRef.parse(document.data.orEmpty()) ?: continue
            val stamp = (document.get("updatedAt") as? com.google.firebase.Timestamp)?.toDate()?.time ?: continue
            legacyHistoryEntry(document.data.orEmpty(), stamp, knownMedia(ref.id, ref.type))?.let { values += it }
        }
        checkSession(); values
    }
}

/** One active account/profile session; its durable journal survives offline transactions and process exits. */
internal class ProfileHistorySync(private val backend: HistorySyncBackend, rawJournal: String?, local: List<History>,
    parentScope: CoroutineScope, private val current: () -> Boolean, private val persist: (String) -> Unit,
    private val publish: (List<History>) -> Unit, private val status: (String?, Boolean) -> Unit,
    private val retryMillis: Long = 5_000, clock: () -> Long = System::currentTimeMillis) {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    internal val ledger = SharedHistoryLedger(rawJournal, clock)
    private var stopped = false
    private var removeListener: (() -> Unit)? = null
    private var flushJob: Job? = null
    private val localCheckpoints = mutableMapOf<String, History>()
    init {
        local.forEach { ledger.import(it) }
        changed()
        removeListener = backend.listen({ incoming ->
            if (active()) { ledger.receive(incoming); changed(); flush() }
        }, { if (active()) status("History sync unavailable. Changes are saved on this device.", false) })
        if (!ledger.legacyImported) scope.launch {
            while (active() && !ledger.legacyImported) {
                try {
                    val legacy = backend.legacy()
                    if (!active()) break
                    legacy.forEach { ledger.import(it) }; ledger.legacyImported = true; changed(); flush()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (!active()) break
                    status("History is saved here. Older account history will sync when connected.", false)
                    delay(retryMillis)
                }
            }
        }
        flush()
    }
    private fun active() = !stopped && current()
    private fun changed() {
        if (!active()) return
        persist(ledger.journal())
        val entries = ledger.entries().map { remote ->
            val id = historyDocumentID(remote.media)
            localCheckpoints[id]?.takeIf { it.watchedAt.toDouble() > (ledger.records[id]?.updatedAt ?: 0.0) } ?: remote
        }
        publish(entries.sortedByDescending { it.watchedAt })
    }
    fun put(entry: History, metadataOnly: Boolean = false) {
        if (!active()) return
        ledger.put(entry, metadataOnly); changed(); flush()
    }
    fun checkpoint(entry: History, cloud: Boolean) {
        if (!active()) return
        if (cloud) { localCheckpoints.remove(historyDocumentID(entry.media)); put(entry) }
        else { localCheckpoints[historyDocumentID(entry.media)] = entry; changed() }
    }
    fun remove(media: Media) {
        if (!active()) return
        ledger.remove(media); changed(); flush()
    }
    fun retry() { flush() }
    private fun flush() {
        if (!active() || flushJob?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            while (active() && ledger.pending.isNotEmpty()) {
                val (id, mutation) = ledger.pending.entries.first().let { it.key to it.value }
                try {
                    status(null, true)
                    val winner = backend.commit(id, mutation)
                    if (!active()) break
                    ledger.acknowledge(id, mutation, winner); changed()
                    status(null, ledger.pending.isNotEmpty())
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (!active()) break
                    status("History changes are saved here and will sync when connected.", true)
                    delay(retryMillis)
                }
            }
        }
        flushJob = job; job.start()
    }
    fun stop() { stopped = true; removeListener?.invoke(); removeListener = null; scope.cancel() }
}
