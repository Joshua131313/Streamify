package com.streamify.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

private fun JSONObject.historyFields(): Map<String, Any?> = keys().asSequence().associateWith { key ->
    opt(key).let { if (it === JSONObject.NULL) null else it }
}

/** Shared with the web and iOS profile library. UUID case changes only in Firestore paths. */
internal fun historyProfilePath(uid: String, profileID: String): String {
    require(uid.isNotBlank() && '/' !in uid)
    return "users/$uid/profileLibraries/${canonicalHistoryProfileID(profileID)}/items"
}

internal fun canonicalHistoryProfileID(profileID: String): String {
    require(profileID.length == 36 && UUID.fromString(profileID).toString().equals(profileID, true))
    return profileID.uppercase(Locale.ROOT)
}

/** The marker is never retargeted when the first/default profile is deleted. */
internal fun historyMigrationTarget(existing: Map<String, Any?>?, firstProfileID: String): String {
    if (existing == null) return canonicalHistoryProfileID(firstProfileID)
    require((existing["schemaVersion"] as? Number)?.toDouble() == 1.0) { "Unrecognized history migration version." }
    return canonicalHistoryProfileID(existing["profileID"] as? String ?: error("Missing history migration profile."))
}

internal data class SharedHistoryRecord(val payload: String, val updatedAt: Double, val deleted: Boolean = false) {
    fun fields(): Map<String, Any> = mapOf("schemaVersion" to 1, "payload" to payload, "updatedAt" to updatedAt, "deleted" to deleted)
    fun json() = JSONObject(fields())
    companion object {
        fun decode(id: String, fields: Map<String, Any?>): SharedHistoryRecord? {
            if (historyIdentity(id) == null || (fields["schemaVersion"] as? Number)?.toDouble() != 1.0) return null
            val payload = fields["payload"] as? String ?: return null
            val stamp = (fields["updatedAt"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 } ?: return null
            val deleted = fields["deleted"] as? Boolean ?: return null
            if (payload.toByteArray(Charsets.UTF_8).size > 100_000) return null
            val result = SharedHistoryRecord(payload, stamp, deleted)
            return result.takeIf { if (deleted) payload == "null" else decodeHistory(id, payload) != null }
        }
    }
}

internal fun historyIdentity(id: String): Pair<MediaType, Int>? {
    val match = Regex("history:(movie|tv|anime):([1-9][0-9]{0,9})").matchEntire(id) ?: return null
    val number = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return MediaType.entries.first { it.path == match.groupValues[1] } to number
}

internal fun historyDocumentID(media: Media) = "history:${media.key}"

internal fun encodeHistory(entry: History): String {
    require(entry.media.id > 0 && entry.season > 0 && entry.episode > 0 && entry.watchedAt >= 0)
    require(entry.positionSeconds.isFinite() && entry.positionSeconds >= 0 && entry.durationSeconds.isFinite() && entry.durationSeconds >= 0)
    val media = entry.media
    return JSONObject().put("media", JSONObject().put("id", media.id).put("kind", media.type.path).put("title", media.title)
        .put("overview", media.overview).put("posterPath", media.poster).put("backdropPath", media.backdrop)
        .put("rating", media.rating.takeIf { it.isFinite() } ?: 0.0).put("releaseDate", media.date).put("genreIDs", JSONArray(media.genreIds)))
        .put("season", entry.season).put("episode", entry.episode).put("watchedAt", entry.watchedAt)
        .put("positionSeconds", entry.positionSeconds).put("durationSeconds", entry.durationSeconds).toString()
}

internal fun decodeHistory(id: String, payload: String): History? = runCatching {
    val (kind, number) = historyIdentity(id) ?: return null
    val value = JSONObject(payload)
    val media = value.getJSONObject("media")
    fun positiveInt(raw: Any?): Int? = (raw as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0 && it <= Int.MAX_VALUE && it % 1 == 0.0 }?.toInt()
    fun nonnegative(raw: Any?): Double? = (raw as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
    if (positiveInt(media.opt("id")) != number || media.opt("kind") != kind.path) return null
    val season = positiveInt(value.opt("season")) ?: return null
    val episode = positiveInt(value.opt("episode")) ?: return null
    val watched = nonnegative(value.opt("watchedAt"))?.takeIf { it < Long.MAX_VALUE.toDouble() }?.toLong() ?: return null
    val position = if (value.has("positionSeconds")) nonnegative(value.opt("positionSeconds")) ?: return null else 0.0
    val duration = if (value.has("durationSeconds")) nonnegative(value.opt("durationSeconds")) ?: return null else 0.0
    val rating = (media.opt("rating") as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
    val genres = media.getJSONArray("genreIDs").let { array -> (0 until array.length()).map { positiveInt(array.opt(it)) ?: return null } }
    History(Media(number, kind, media.getString("title"), media.getString("overview"), media.getString("posterPath"),
        media.getString("backdropPath"), rating, media.getString("releaseDate"), genres), season, episode, watched, position, duration)
}.getOrNull()

/** Equal-version tombstones win so a migration cannot resurrect a deletion. */
internal fun newerHistory(first: SharedHistoryRecord?, second: SharedHistoryRecord): SharedHistoryRecord = when {
    first == null -> second
    first.updatedAt > second.updatedAt -> first
    first.updatedAt < second.updatedAt -> second
    first.deleted != second.deleted -> if (first.deleted) first else second
    else -> if (first.payload >= second.payload) first else second
}

internal data class HistoryMutation(val record: SharedHistoryRecord, val preserveProgress: Boolean = false, val importOnly: Boolean = false)

/** Missing legacy/catalog fields cannot replace richer canonical metadata. */
internal fun mergeHistoryMedia(candidate: Media, previous: Media): Media {
    require(candidate.key == previous.key)
    val title = candidate.title.trim()
    val placeholder = title.isEmpty() || title.startsWith("Unavailable title #") ||
        title in listOf("Movie ${candidate.id}", "Series ${candidate.id}", "Anime ${candidate.id}")
    return candidate.copy(
        title = if (placeholder) previous.title else candidate.title,
        overview = candidate.overview.ifBlank { previous.overview }, poster = candidate.poster.ifBlank { previous.poster },
        backdrop = candidate.backdrop.ifBlank { previous.backdrop }, date = candidate.date.ifBlank { previous.date },
        rating = candidate.rating.takeIf { it.isFinite() && it > 0 } ?: previous.rating,
        genreIds = candidate.genreIds.ifEmpty { previous.genreIds })
}

/** Decoding progress never depends on a catalog request or a working TMDB credential. */
internal fun legacyHistoryEntry(fields: Map<String, Any?>, stamp: Long, known: Media? = null): History? {
    val reference = CloudMediaRef.parse(fields) ?: return null
    if (stamp < 0) return null
    fun text(name: String) = (fields[name] as? String).orEmpty()
    val genres = (fields["genreIds"] as? List<*>)?.mapNotNull { (it as? Number)?.toInt()?.takeIf { it > 0 } }.orEmpty()
    val base = Media(reference.id, reference.type, text("title").ifBlank { "Unavailable title #${reference.id}" }, text("overview"),
        text("posterPath"), text("backdropPath"), (fields["rating"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0, text("releaseDate"), genres)
    val media = known?.takeIf { it.key == base.key }?.let { mergeHistoryMedia(base, it) } ?: base
    fun seconds(name: String) = (fields[name] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 } ?: 0.0
    return History(media, cloudPositiveInt(fields["season"]), cloudPositiveInt(fields["episode"]), stamp,
        seconds("positionSeconds"), seconds("durationSeconds"))
}

/** Called inside the remote transaction; metadata-only opens cannot erase the current episode's progress. */
internal fun resolveHistoryWrite(id: String, current: SharedHistoryRecord?, mutation: HistoryMutation): SharedHistoryRecord {
    val candidate = mutation.record
    if ((mutation.importOnly || mutation.preserveProgress) && current?.deleted == true) return current
    if (current != null && newerHistory(current, candidate) == current) return current
    if (current == null || current.deleted || candidate.deleted) return candidate
    val old = decodeHistory(id, current.payload) ?: return candidate
    val next = decodeHistory(id, candidate.payload) ?: return candidate
    val merged = next.copy(media = mergeHistoryMedia(next.media, old.media))
    return if (mutation.preserveProgress && old.season == next.season && old.episode == next.episode && old.durationSeconds > 0) {
        candidate.copy(payload = encodeHistory(merged.copy(positionSeconds = old.positionSeconds, durationSeconds = old.durationSeconds)))
    } else candidate.copy(payload = encodeHistory(merged))
}

/** Durable reducer: remote snapshots, original migration timestamps, pending writes and tombstones share one ordering. */
internal class SharedHistoryLedger(raw: String? = null, private val clock: () -> Long = System::currentTimeMillis) {
    val records = linkedMapOf<String, SharedHistoryRecord>()
    val pending = linkedMapOf<String, HistoryMutation>()
    var legacyImported = false
    init {
        runCatching {
            val journal = JSONObject(raw ?: "{}")
            journal.optJSONObject("records")?.let { values -> values.keys().forEach { id ->
                SharedHistoryRecord.decode(id, values.getJSONObject(id).historyFields())?.let { records[id] = it }
            } }
            journal.optJSONObject("pending")?.let { values -> values.keys().forEach { id ->
                val item = values.getJSONObject(id)
                SharedHistoryRecord.decode(id, item.getJSONObject("record").historyFields())?.let {
                    pending[id] = HistoryMutation(it, item.optBoolean("preserveProgress"), item.optBoolean("importOnly")); records[id] = newerHistory(records[id], it)
                }
            } }
            legacyImported = journal.optBoolean("legacyImported")
        }
    }
    fun journal(): String = JSONObject().put("records", JSONObject(records.mapValues { it.value.json() }))
        .put("pending", JSONObject(pending.mapValues { JSONObject().put("record", it.value.record.json())
            .put("preserveProgress", it.value.preserveProgress).put("importOnly", it.value.importOnly) }))
        .put("legacyImported", legacyImported).toString()
    fun entries(): List<History> = records.mapNotNull { (id, record) -> if (record.deleted) null else decodeHistory(id, record.payload) }
        .sortedByDescending { it.watchedAt }.take(200)
    fun receive(incoming: Map<String, SharedHistoryRecord>) {
        incoming.forEach { (id, record) ->
            if (record.deleted && pending[id]?.importOnly == true) {
                // Even an unseen older canonical tombstone permanently vetoes migration.
                records[id] = record; pending.remove(id); return@forEach
            }
            val winner = newerHistory(records[id], record)
            records[id] = winner
            pending[id]?.let { if (newerHistory(it.record, record) == record) pending.remove(id) }
        }
    }
    fun import(entry: History) {
        val id = historyDocumentID(entry.media)
        // Passive migration/local restoration must never demote a queued user action
        // to an import, or replace that action with a different legacy episode.
        if (pending[id]?.importOnly == false) return
        if (records[id]?.deleted == true) return
        val record = SharedHistoryRecord(encodeHistory(entry), entry.watchedAt.toDouble())
        if (newerHistory(records[id], record) != record || records[id] == record) return
        records[id] = record; pending[id] = HistoryMutation(record, entry.durationSeconds <= 0 || entry.positionSeconds <= 0, importOnly = true)
    }
    fun put(entry: History, preserveProgress: Boolean = false) {
        val id = historyDocumentID(entry.media)
        val queued = pending[id]
        if (preserveProgress && (records[id]?.deleted == true || queued?.record?.deleted == true)) return
        if (preserveProgress && queued != null && !queued.importOnly && !queued.preserveProgress && !queued.record.deleted) {
            val checkpoint = decodeHistory(id, queued.record.payload)
            // A metadata-only reopen cannot turn unsynced real playback into a
            // preserve-server-progress operation, nor relabel its original timestamp.
            if (checkpoint != null && checkpoint.season == entry.season && checkpoint.episode == entry.episode) return
        }
        val record = SharedHistoryRecord(encodeHistory(entry), maxOf(clock().toDouble(), (records[id]?.updatedAt ?: -1.0) + 1))
        records[id] = record; pending[id] = HistoryMutation(record, preserveProgress)
    }
    fun remove(media: Media) {
        val id = historyDocumentID(media)
        val record = SharedHistoryRecord("null", maxOf(clock().toDouble(), (records[id]?.updatedAt ?: -1.0) + 1), true)
        records[id] = record; pending[id] = HistoryMutation(record)
    }
    fun acknowledge(id: String, sent: HistoryMutation, winner: SharedHistoryRecord) {
        // A transaction may preserve remote progress while keeping our candidate's timestamp.
        if (pending[id] == sent) { pending.remove(id); records[id] = winner }
        else records[id] = newerHistory(records[id], winner)
    }
}
