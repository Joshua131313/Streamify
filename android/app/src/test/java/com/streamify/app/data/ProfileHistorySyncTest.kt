package com.streamify.app.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ProfileHistorySyncTest {
    private val media = Media(1399, MediaType.TV, "Show")
    private val id = historyDocumentID(media)
    private val entry = History(media, 2, 3, 1000, 1234.5, 3600.0)
    private class Backend : HistorySyncBackend {
        val records = mutableMapOf<String, SharedHistoryRecord>()
        var receiver: ((Map<String, SharedHistoryRecord>) -> Unit)? = null
        var failureCount = 0
        var attempts = 0
        var removed = false
        var legacyEntries = emptyList<History>()
        var gate: CompletableDeferred<Unit>? = null
        override fun listen(receive: (Map<String, SharedHistoryRecord>) -> Unit, failed: (Exception) -> Unit): () -> Unit {
            receiver = receive; receive(records.toMap()); return { removed = true }
        }
        override suspend fun commit(id: String, mutation: HistoryMutation): SharedHistoryRecord {
            attempts++; gate?.await()
            if (failureCount-- > 0) throw IOException("Synthetic offline transport")
            return resolveHistoryWrite(id, records[id], mutation).also { records[id] = it }
        }
        override suspend fun legacy() = legacyEntries
    }
    private suspend fun eventually(test: () -> Boolean) { withTimeout(3000) { while (!test()) delay(2) } }

    @Test fun offlineJournalRetriesAndASecondDeviceReceivesEpisodeAndResumeThenDeletion() = runBlocking {
        val backend = Backend().also { it.failureCount = 1 }
        var journal = ""
        var visible = emptyList<History>()
        val sync = ProfileHistorySync(backend, null, listOf(entry), this, { true }, { journal = it }, { visible = it }, { _, _ -> }, retryMillis = 10)
        try {
            eventually { backend.records.containsKey(id) }
            assertTrue(backend.attempts >= 2)
            assertEquals(1234.5, decodeHistory(id, backend.records[id]!!.payload)!!.positionSeconds, 0.0)
            assertEquals(3, visible.single().episode)
            assertTrue(SharedHistoryLedger(journal).pending.isEmpty())
            val second = entry.copy(watchedAt = 4000, episode = 4, positionSeconds = 500.0)
            backend.receiver!!.invoke(mapOf(id to SharedHistoryRecord(encodeHistory(second), 4000.0)))
            assertEquals(4, visible.single().episode)
            sync.remove(media)
            eventually { backend.records[id]?.deleted == true }
            assertTrue(visible.isEmpty())
            assertTrue(SharedHistoryLedger(journal).records[id]!!.deleted)
        } finally { sync.stop() }
    }

    @Test fun restartingOfflineSessionKeepsPendingChangesAndRemoteTombstonesPreventLegacyResurrection() = runBlocking {
        val ledger = SharedHistoryLedger().apply { put(entry) }
        val backend = Backend().also { it.records[id] = SharedHistoryRecord("null", Double.MAX_VALUE, true); it.legacyEntries = listOf(entry) }
        var visible = listOf(entry)
        val sync = ProfileHistorySync(backend, ledger.journal(), listOf(entry), this, { true }, {}, { visible = it }, { _, _ -> }, retryMillis = 10)
        try {
            eventually { sync.ledger.legacyImported && sync.ledger.pending.isEmpty() }
            assertTrue(visible.isEmpty())
            assertTrue(sync.ledger.records[id]!!.deleted)
        } finally { sync.stop() }
    }

    @Test fun stoppedOrSwitchedSessionCannotPublishLateSnapshotsOrAcknowledgments() = runBlocking {
        val backend = Backend().also { it.gate = CompletableDeferred() }
        var current = true
        var published = emptyList<History>()
        val sync = ProfileHistorySync(backend, null, listOf(entry), this, { current }, {}, { published = it }, { _, _ -> })
        eventually { backend.attempts > 0 }
        val saved = published
        current = false; sync.stop()
        backend.receiver!!.invoke(mapOf(id to SharedHistoryRecord("null", 2000.0, true)))
        backend.gate!!.complete(Unit)
        delay(10)
        assertEquals(saved, published)
        assertTrue(backend.removed)
    }
}
