package com.streamify.app.data

import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** The backend matches current official channel broadcasts to the exact ESPN fixture. */
internal suspend fun loadOfficialCollegeStreams(game: Game, fetch: suspend (String) -> String,
    now: Instant = Instant.now()): List<Stream> {
    if (!game.league.isCollegeBasketball || !game.canWatch(now) || !game.id.matches(Regex("[0-9]{1,32}"))) return emptyList()
    val raw = fetch("https://streamify.watch/api/official-streams?league=${game.league.espnSlug}&gameId=${game.id}")
    coroutineContext.ensureActive()
    return officialCollegeStreams(raw)
}

/** Only this application-owned endpoint gets the longer official-provider socket budget. */
internal fun officialCollegeRequest(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    return uri.scheme == "https" && uri.host == "streamify.watch" && uri.port == -1 && uri.rawUserInfo == null &&
        uri.rawFragment == null && uri.rawPath == "/api/official-streams" &&
        uri.rawQuery?.matches(Regex("league=(?:mens|womens)-college-basketball&gameId=[0-9]{1,32}")) == true
}

/** Only canonical HTTPS YouTube embeds from the matched official response may be offered. */
internal fun officialCollegeEmbedURL(address: String): String? {
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    return address.takeIf {
        uri.scheme == "https" && uri.host?.lowercase(Locale.ROOT) in setOf("www.youtube.com", "youtube.com") &&
            uri.rawUserInfo == null && uri.port == -1 && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath?.matches(Regex("/embed/[A-Za-z0-9_-]{11}")) == true
    }
}

internal fun officialCollegeStreams(raw: String): List<Stream> {
    if (raw.toByteArray(Charsets.UTF_8).size > 4 * 1024 * 1024) throw TimStreamsException("The official stream response is too large. Please retry.")
    val values = try { JSONArray(raw.trimStart('\uFEFF')) } catch (_: JSONException) {
        throw TimStreamsException("Official streams are temporarily unavailable. Please retry or choose another source.")
    }
    return (0 until values.length()).asSequence().mapNotNull { index ->
        val item = values.opt(index) as? JSONObject ?: return@mapNotNull null
        val rawUrl = item.opt("embedUrl") as? String ?: return@mapNotNull null
        val url = officialCollegeEmbedURL(rawUrl)
            ?: rawUrl.takeIf { it.matches(Regex("https://tv\\.swac\\.org/embed/[0-9a-f]{32}")) }
            ?: return@mapNotNull null
        val label = (item.opt("label") as? String)?.trim()?.replace(Regex("\\s+"), " ")?.take(120) ?: return@mapNotNull null
        Stream(label.ifBlank { "Official college basketball" }, url)
    }.distinctBy { it.url }.take(10).toList()
}
