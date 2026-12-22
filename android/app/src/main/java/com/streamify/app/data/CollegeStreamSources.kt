package com.streamify.app.data

import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import java.net.URI
import java.time.Instant
import kotlin.coroutines.coroutineContext

/** The shared service matches provider listings to the exact ESPN league and fixture. */
internal suspend fun loadCollegeStreamSources(game: Game, fetch: suspend (String) -> String,
    now: Instant = Instant.now()): List<Stream> {
    if (!game.league.isCollegeBasketball || !game.canWatch(now) || !game.id.matches(Regex("[0-9]{1,32}"))) return emptyList()
    val raw = fetch("https://streamify.watch/api/streams?league=${game.league.espnSlug}&gameId=${game.id}")
    coroutineContext.ensureActive()
    return collegeStreamSources(raw)
}

internal fun collegeStreamRequest(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    return uri.scheme == "https" && uri.host == "streamify.watch" && uri.port == -1 && uri.rawUserInfo == null &&
        uri.rawFragment == null && uri.rawPath == "/api/streams" &&
        uri.rawQuery?.matches(Regex("league=(?:mens|womens)-college-basketball&gameId=[0-9]{1,32}")) == true
}

internal fun collegeStreamSources(raw: String, fallbackLabel: String = "College basketball"): List<Stream> {
    if (raw.toByteArray(Charsets.UTF_8).size > 4 * 1024 * 1024) throw TimStreamsException("The stream response is too large. Please retry.")
    val sources = try { JSONArray(raw.trimStart('\uFEFF')) } catch (_: JSONException) {
        throw TimStreamsException("$fallbackLabel streams are temporarily unavailable. Please retry or choose another source.")
    }
    return (0 until sources.length()).asSequence().mapNotNull { index ->
        val source = sources.optJSONObject(index) ?: return@mapNotNull null
        val address = source.opt("embedUrl") as? String ?: return@mapNotNull null
        val uri = runCatching { URI(address) }.getOrNull() ?: return@mapNotNull null
        if (address.length > 4096 || !httpsUrl(address) || uri.port !in listOf(-1, 443)) return@mapNotNull null
        val label = (source.opt("label") as? String)?.trim()?.replace(Regex("\\s+"), " ")?.take(120)
            ?: return@mapNotNull null
        Stream(label.ifBlank { fallbackLabel }, address)
    }.distinctBy { it.url }.take(50).toList()
}
