package com.streamify.app.data

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SharedHistoryTest {
    private fun jsonFields(value: JSONObject): Map<String, Any?> = value.keys().asSequence().associateWith { key ->
        value.opt(key).let { if (it === JSONObject.NULL) null else it }
    }
    private fun jsonTree(value: Any?): Any? = when (value) {
        is JSONObject -> jsonFields(value).mapValues { jsonTree(it.value) }
        is JSONArray -> (0 until value.length()).map { jsonTree(value.opt(it)) }
        is Number -> value.toDouble()
        JSONObject.NULL -> null
        else -> value
    }
    private val fixture get() = JSONObject(javaClass.getResourceAsStream("/history-sync.json")!!.bufferedReader().use { it.readText() })
    private val media = Media(1399, MediaType.TV, "Show")
    private val id = "history:tv:1399"
    private fun entry(stamp: Long = 1000, position: Double = 120.0, episode: Int = 3) = History(media, 2, episode, stamp, position, 3600.0)
    private fun record(entry: History) = SharedHistoryRecord(encodeHistory(entry), entry.watchedAt.toDouble())

    @Test fun goldenSwiftWebPayloadRoundTripsWithCanonicalProfilePathAndEpisodeProgress() {
        val golden = fixture
        val decoded = decodeHistory(golden.getString("documentID"), golden.getJSONObject("entry").toString())!!
        assertEquals(1234.5, decoded.positionSeconds, 0.0)
        assertEquals(2, decoded.season); assertEquals(3, decoded.episode)
        assertEquals(1793583000000, decoded.watchedAt)
        assertEquals(jsonTree(golden.getJSONObject("entry")), jsonTree(JSONObject(encodeHistory(decoded))))
        assertEquals("users/synthetic-user/profileLibraries/${golden.getString("canonicalProfileID")}/items",
            historyProfilePath("synthetic-user", golden.getString("profileID")))
        val envelope = record(decoded)
        assertEquals(envelope, SharedHistoryRecord.decode(id, envelope.fields()))
        assertTrue(decoded.resumable)
        assertTrue(decoded.copy(positionSeconds = 3420.0).completed)
    }

    @Test fun malformedRemoteDocumentsCannotEnterTheLibrary() {
        val valid = record(entry())
        for (bad in listOf("history:tv:0", "history:tv:01399", "history:movie:1399", "history:tv:2147483648", "saved:tv:1399"))
            assertNull(bad, SharedHistoryRecord.decode(bad, valid.fields()))
        for ((key, value) in listOf("schemaVersion" to 2, "updatedAt" to Double.NaN, "updatedAt" to -1, "deleted" to "false", "payload" to "{}"))
            assertNull("$key=$value", SharedHistoryRecord.decode(id, valid.fields() + (key to value)))
        assertNull(SharedHistoryRecord.decode(id, valid.copy(deleted = true).fields()))
        val badProgress = JSONObject(valid.payload).put("positionSeconds", -1).toString()
        assertNull(decodeHistory(id, badProgress))
        val badEpisode = JSONObject(valid.payload).put("episode", "3").toString()
        assertNull(decodeHistory(id, badEpisode))
        val wrongID = JSONObject(valid.payload).apply { getJSONObject("media").put("id", 1400) }.toString()
        assertNull(decodeHistory(id, wrongID))
        assertNotNull(SharedHistoryRecord.decode(id, SharedHistoryRecord("null", 1000.0, true).fields()))
    }

    @Test fun migrationUsesOriginalTimestampsAndCannotReplaceNewerProgressOrTombstones() {
        val ledger = SharedHistoryLedger(clock = { 9000 })
        ledger.receive(mapOf(id to record(entry(3000, 900.0))))
        ledger.import(entry(1000, 0.0))
        assertEquals(900.0, ledger.entries().single().positionSeconds, 0.0)
        assertTrue(ledger.pending.isEmpty())
        ledger.import(entry(4000, 950.0))
        assertEquals(4000.0, ledger.pending[id]!!.record.updatedAt, 0.0)
        ledger.remove(media)
        assertTrue(ledger.entries().isEmpty())
        val restored = SharedHistoryLedger(ledger.journal())
        restored.import(entry(4000, 950.0))
        assertTrue(restored.entries().isEmpty())
        assertTrue(restored.pending[id]!!.record.deleted)
    }

    @Test fun migrationMarkerNeverFansLegacyHistoryIntoAReplacementFirstProfile() {
        val original = "123e4567-e89b-12d3-a456-426614174000"
        val replacement = "123e4567-e89b-12d3-a456-426614174001"
        val target = historyMigrationTarget(null, original)
        assertEquals(original.uppercase(), target)
        val marker = mapOf("schemaVersion" to 1, "profileID" to target)
        assertEquals(target, historyMigrationTarget(marker, replacement))
        assertNotEquals(canonicalHistoryProfileID(replacement), historyMigrationTarget(marker, replacement))
        assertTrue(runCatching { historyMigrationTarget(marker + ("schemaVersion" to 2), replacement) }.isFailure)
    }

    @Test fun importsNeverResurrectAnOlderCanonicalDeletionWhetherSeenBeforeOrAfterQueuing() {
        val deleted = SharedHistoryRecord("null", 1000.0, true)
        val newerLegacy = entry(2000, 800.0)
        val seen = SharedHistoryLedger().apply { receive(mapOf(id to deleted)); import(newerLegacy) }
        assertTrue(seen.entries().isEmpty()); assertTrue(seen.pending.isEmpty())
        val unseen = SharedHistoryLedger().apply { import(newerLegacy) }
        val sent = unseen.pending[id]!!
        assertTrue(sent.importOnly)
        assertEquals(deleted, resolveHistoryWrite(id, deleted, sent))
        val restarted = SharedHistoryLedger(unseen.journal())
        assertTrue(restarted.pending[id]!!.importOnly)
        restarted.receive(mapOf(id to deleted))
        assertTrue(restarted.entries().isEmpty()); assertTrue(restarted.pending.isEmpty())
        // Explicit playback after deletion is a user action, not another migration attempt.
        restarted.put(entry(3000, 900.0))
        assertFalse(restarted.pending[id]!!.importOnly)
        assertFalse(resolveHistoryWrite(id, deleted, restarted.pending[id]!!).deleted)
    }

    @Test fun legacyProgressImportsImmediatelyWithoutCatalogAndMissingFieldsPreserveRichCanonicalMedia() {
        val legacy = jsonFields(fixture.getJSONObject("legacy"))
        val imported = legacyHistoryEntry(legacy, 1793583000000)!!
        assertTrue(imported.media.title.startsWith("Unavailable title #"))
        assertEquals(1234.5, imported.positionSeconds, 0.0)
        assertEquals(3, imported.episode)
        assertEquals(1793583000000, imported.watchedAt)
        val rich = entry(1000, 1200.0).copy(media = media.copy(title = "Real title", poster = "/poster.jpg", backdrop = "/backdrop.jpg", overview = "Synopsis", rating = 8.0))
        val missingProgress = legacyHistoryEntry(legacy - "positionSeconds" - "durationSeconds", 1793583000000)!!
        val merged = resolveHistoryWrite(id, record(rich), HistoryMutation(record(missingProgress), preserveProgress = true, importOnly = true))
        val decoded = decodeHistory(id, merged.payload)!!
        assertEquals("Real title", decoded.media.title)
        assertEquals("/poster.jpg", decoded.media.poster)
        assertEquals("Synopsis", decoded.media.overview)
        assertEquals(1200.0, decoded.positionSeconds, 0.0)
        assertEquals(1793583000000, decoded.watchedAt)
        val withoutPosition = legacyHistoryEntry(legacy - "positionSeconds", 1793583000000)!!
        val ledger = SharedHistoryLedger().apply { import(withoutPosition) }
        val preserved = resolveHistoryWrite(id, record(rich), ledger.pending[id]!!)
        assertEquals(1200.0, decodeHistory(id, preserved.payload)!!.positionSeconds, 0.0)
    }

    @Test fun metadataOnlyOpensPreserveCurrentProgressWhileEpisodeChangesAndExplicitCheckpointsRemainExplicit() {
        val current = record(entry(1000, 1200.0))
        val open = HistoryMutation(record(entry(2000, 0.0)), preserveProgress = true)
        assertEquals(1200.0, decodeHistory(id, resolveHistoryWrite(id, current, open).payload)!!.positionSeconds, 0.0)
        val nextEpisode = open.copy(record = record(entry(2000, 0.0, episode = 4)))
        assertEquals(0.0, decodeHistory(id, resolveHistoryWrite(id, current, nextEpisode).payload)!!.positionSeconds, 0.0)
        assertEquals(0.0, decodeHistory(id, resolveHistoryWrite(id, current, open.copy(preserveProgress = false)).payload)!!.positionSeconds, 0.0)
        assertEquals(current, resolveHistoryWrite(id, current, HistoryMutation(record(entry(500, 1300.0)))))
    }

    @Test fun delayedAcknowledgmentsNeverOverwriteANewerLocalCheckpointAndTiesFavorDeletion() {
        var now = 2000L
        val ledger = SharedHistoryLedger(clock = { now })
        ledger.put(entry(2000, 200.0)); val sent = ledger.pending[id]!!
        now = 3000; ledger.put(entry(3000, 300.0))
        ledger.acknowledge(id, sent, sent.record)
        assertEquals(300.0, ledger.entries().single().positionSeconds, 0.0)
        assertEquals(3000.0, ledger.pending[id]!!.record.updatedAt, 0.0)
        val tombstone = SharedHistoryRecord("null", 3000.0, true)
        assertEquals(tombstone, newerHistory(ledger.records[id], tombstone))
        ledger.receive(mapOf(id to tombstone))
        assertTrue(ledger.entries().isEmpty()); assertTrue(ledger.pending.isEmpty())
    }

    @Test fun metadataReopenKeepsQueuedRealProgressAndItsVersionWhileExplicitEpisodeSwitchStillWorks() {
        var now = 2000L
        val ledger = SharedHistoryLedger(clock = { now })
        ledger.put(entry(2000, 300.0))
        val checkpoint = ledger.pending[id]!!
        now = 3000
        ledger.put(entry(3000, 100.0), preserveProgress = true)
        assertEquals(checkpoint, ledger.pending[id])
        val server = record(entry(1000, 100.0))
        assertEquals(300.0, decodeHistory(id, resolveHistoryWrite(id, server, ledger.pending[id]!!).payload)!!.positionSeconds, 0.0)
        ledger.put(entry(3000, 0.0, episode = 4), preserveProgress = true)
        assertEquals(4, ledger.entries().single().episode)
        assertTrue(ledger.pending[id]!!.preserveProgress)
        assertEquals(0.0, decodeHistory(id, resolveHistoryWrite(id, server, ledger.pending[id]!!).payload)!!.positionSeconds, 0.0)
    }

    @Test fun restoringAndMigratingCannotDemoteQueuedExplicitRewatchOrDeletion() {
        val ledger = SharedHistoryLedger(clock = { 2000 }).apply { put(entry(2000, 300.0)) }
        val explicit = ledger.pending[id]!!
        val restored = SharedHistoryLedger(ledger.journal())
        restored.import(entry(3000, 350.0))
        restored.import(entry(4000, 900.0, episode = 2))
        assertEquals(explicit, restored.pending[id])
        assertFalse(restored.pending[id]!!.importOnly)
        val olderDeletion = SharedHistoryRecord("null", 1000.0, true)
        assertFalse(resolveHistoryWrite(id, olderDeletion, restored.pending[id]!!).deleted)
        restored.remove(media)
        val deletion = restored.pending[id]!!
        val restoredDeletion = SharedHistoryLedger(restored.journal())
        restoredDeletion.import(entry(5000, 1200.0))
        assertEquals(deletion, restoredDeletion.pending[id])
        assertTrue(restoredDeletion.entries().isEmpty())
    }

    @Test fun swiftLegacyPlaceholderTitlesCannotReplaceRealCanonicalMetadata() {
        val rich = media.copy(title = "Actual series", poster = "/poster.jpg", overview = "Synopsis")
        for (placeholder in listOf("Series 1399", "Movie 1399", "Anime 1399", "Unavailable title #1399", "")) {
            val imported = media.copy(title = placeholder)
            val merged = mergeHistoryMedia(imported, rich)
            assertEquals(placeholder, "Actual series", merged.title)
            assertEquals("/poster.jpg", merged.poster)
            assertEquals("Synopsis", merged.overview)
        }
    }

    @Test fun metadataOpenCannotResurrectSeenUnseenOrQueuedTombstonesButRealPlaybackCan() {
        val deleted = SharedHistoryRecord("null", 1000.0, true)
        val open = HistoryMutation(record(entry(3000, 0.0)), preserveProgress = true)
        assertEquals(deleted, resolveHistoryWrite(id, deleted, open))

        val seen = SharedHistoryLedger(clock = { 3000 }).apply { receive(mapOf(id to deleted)) }
        seen.put(entry(3000, 0.0), preserveProgress = true)
        assertTrue(seen.entries().isEmpty()); assertTrue(seen.pending.isEmpty())

        var now = 2000L
        val queued = SharedHistoryLedger(clock = { now }).apply { remove(media) }
        val deletion = queued.pending[id]!!
        now = 3000
        queued.put(entry(3000, 0.0), preserveProgress = true)
        assertEquals(deletion, queued.pending[id])
        assertTrue(queued.entries().isEmpty())

        now = 4000
        queued.put(entry(4000, 10.0))
        val playback = queued.pending[id]!!
        assertFalse(playback.preserveProgress)
        assertFalse(resolveHistoryWrite(id, deleted, playback).deleted)
        assertEquals(10.0, queued.entries().single().positionSeconds, 0.0)
    }
}
