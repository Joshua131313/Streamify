package com.streamify.app.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val MAX_CATALOG_KEY_LENGTH = 512

internal fun catalogCredentialValue(value: String): String? = value.trim().takeIf { it.length <= MAX_CATALOG_KEY_LENGTH }

internal fun decodeCatalogCredential(data: Map<String, Any>?): String? {
    if (data == null || (data["schemaVersion"] as? Number)?.toDouble() != 1.0) return null
    val key = data["tmdbKey"] as? String ?: return null
    return catalogCredentialValue(key)?.takeIf { it == key }
}

/** No credential is included in observable/loggable UI state. */
internal data class CatalogCredentialState(
    val owner: String?,
    val revision: Int = 0,
    val loading: Boolean = false,
    val pending: Boolean = false,
    val error: String? = null
)

internal class CatalogCredentialSync(private val auth: FirebaseAuth, private val db: FirebaseFirestore, private val store: LocalStore) {
    private val _state = MutableStateFlow(CatalogCredentialState(owner()))
    val state = _state.asStateFlow()
    private var listener: ListenerRegistration? = null
    private var connected = false
    @Volatile private var generation = 0
    private var saveSequence = 0
    private var localSave: Int? = null
    private var failedSave: String? = null
    private var migrating = false
    @Volatile private var closed = false

    private fun owner() = auth.currentUser?.takeUnless { it.isAnonymous }?.uid
    private fun reference(uid: String) = db.collection("catalogCredentials").document(uid)
    private fun fields(key: String) = mapOf("schemaVersion" to 1, "tmdbKey" to key)
    private fun current(uid: String?, version: Int) = !closed && owner() == uid && generation == version

    fun connect(uid: String?, retry: Boolean = false) {
        if (closed || owner() != uid || (connected && _state.value.owner == uid && (!retry || localSave != null))) return
        if (!connected) store.resolveLegacyCatalogCredential(uid)
        connected = true
        val version = ++generation
        listener?.remove()
        listener = null
        localSave = null
        failedSave = null
        migrating = false
        _state.value = CatalogCredentialState(uid, _state.value.revision + 1, loading = uid != null)
        if (uid == null) return
        val document = reference(uid)
        listener = document.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (!current(uid, version)) return@addSnapshotListener
            if (error != null) {
                _state.value = _state.value.copy(loading = false, error = "Could not sync the catalog key.")
                return@addSnapshotListener
            }
            if (snapshot == null) return@addSnapshotListener
            val pending = snapshot.metadata.hasPendingWrites()
            val fromCache = snapshot.metadata.isFromCache
            val data = snapshot.data
            val key = decodeCatalogCredential(data)
            if (localSave != null || failedSave != null) return@addSnapshotListener
            if (key != null && (!fromCache || pending)) {
                apply(uid, key)
                if (!fromCache && !pending) store.discardLegacyCatalogCredential(uid)
            } else if (!snapshot.exists() && !fromCache && !pending && !migrating) {
                val legacy = store.legacyCatalogCredential(uid)
                if (legacy != null) migrate(uid, version, legacy)
                else apply(uid, null)
            }
            _state.value = _state.value.copy(loading = fromCache && !snapshot.exists() && _state.value.loading,
                pending = pending, error = if (snapshot.exists() && key == null) "The synced catalog key could not be read." else null)
        }
    }

    fun save(expectedOwner: String?, raw: String): String? {
        val value = catalogCredentialValue(raw) ?: return "Enter a catalog key of up to $MAX_CATALOG_KEY_LENGTH characters."
        if (closed || owner() != expectedOwner) return "The account changed. Open settings and try again."
        connect(expectedOwner)
        if (expectedOwner == null) {
            apply(null, value)
            return null
        }
        val version = generation
        val sequence = ++saveSequence
        failedSave = null
        localSave = sequence
        apply(expectedOwner, value)
        _state.value = _state.value.copy(loading = false, pending = true, error = null)
        val document = reference(expectedOwner)
        document.set(fields(value)).addOnCompleteListener { task ->
            if (!current(expectedOwner, version) || localSave != sequence) return@addOnCompleteListener
            localSave = null
            if (task.isSuccessful) {
                store.discardLegacyCatalogCredential(expectedOwner)
                _state.value = _state.value.copy(pending = false)
                // Replay the authoritative document after acknowledging our write.
                // This also covers a concurrent change delivered while save was pending.
                connect(expectedOwner, retry = true)
            } else {
                failedSave = value
                _state.value = _state.value.copy(pending = false, error = "Could not sync the catalog key.")
            }
        }
        return null
    }

    fun retry() {
        val uid = owner()
        val key = failedSave.takeIf { uid == _state.value.owner }
        if (key != null) save(uid, key) else connect(uid, retry = true)
    }

    private fun apply(uid: String?, key: String?) {
        val before = store.catalogOverride(uid)
        store.cacheCatalogCredential(uid, key)
        if (before != store.catalogOverride(uid)) {
            _state.value = _state.value.copy(revision = _state.value.revision + 1)
        }
    }

    private fun migrate(uid: String, version: Int, key: String) {
        migrating = true
        val document = reference(uid)
        val sequence = saveSequence
        db.runTransaction { transaction ->
            check(current(uid, version)) { "Account changed." }
            if (!transaction.get(document).exists()) transaction.set(document, fields(key))
            true
        }.addOnCompleteListener { task ->
            if (!current(uid, version)) return@addOnCompleteListener
            migrating = false
            if (localSave != null || saveSequence != sequence) return@addOnCompleteListener
            if (task.isSuccessful) {
                store.discardLegacyCatalogCredential(uid)
                connect(uid, retry = true)
            } else {
                _state.value = _state.value.copy(loading = false, error = "Could not sync the catalog key.")
            }
        }
    }

    fun close() {
        closed = true
        listener?.remove()
        listener = null
    }
}
