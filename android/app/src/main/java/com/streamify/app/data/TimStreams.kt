package com.streamify.app.data

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.coroutineContext

private val TIMST_ORIGINS = listOf("https://tim-streams.com", "https://timst.top")

class TimStreamsException(message: String) : IOException(message)

/** Uses only an exact ESPN identity and the provider's declared sport/free-event flags. */
internal fun timstEventMatches(item: JSONObject, game: Game): Boolean {
    val expectedGenre = when (game.league) {
        League.TENNIS, League.CFL -> return false // These fixtures use independent provider identities.
        League.NBA, League.WNBA, League.NCAAM, League.NCAAW -> 7
        League.NFL, League.NCAAF -> 8
        League.MLB -> 9
        League.NHL -> 11
    }
    val key = item.text("url")
    return game.id.isNotEmpty() && key.length <= 240 && key.matches(Regex("[A-Za-z0-9-]+")) &&
        key.endsWith("-${game.id}") && item.text("genre").toIntOrNull() == expectedGenre &&
        item.opt("isevent") == true && item.opt("vip") == false
}

internal fun timstStreams(item: JSONObject, game: Game): List<Stream> {
    if (!timstEventMatches(item, game)) return emptyList()
    val seen = mutableSetOf<String>()
    return item.optJSONArray("streams").objects().mapIndexedNotNull { index, source ->
        val url = source.text("url")
        if (source.opt("vip") != false || !httpsUrl(url) || !seen.add(url)) return@mapIndexedNotNull null
        val name = source.text("name").trim().ifBlank { "Stream ${index + 1}" }
        Stream("TimStreams · $name", url)
    }
}

/** Public catalog keys and returned player URLs are never constructed from team names. */
internal suspend fun loadTimStreams(game: Game, hostTimeoutMillis: Long = 3_000,
    fetch: suspend (String) -> String): List<Stream> {
    if (!game.canWatch() || game.league == League.TENNIS) return emptyList()
    var failure: Exception = TimStreamsException("The stream provider is currently unavailable. Please retry.")
    for (origin in TIMST_ORIGINS) {
        try {
            val result = withTimeoutOrNull(hostTimeoutMillis) { loadTimStreamsOrigin(game, origin, fetch) }
            if (result != null) return result
            failure = TimStreamsException("The stream provider took too long to respond. Please retry.")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { coroutineContext.ensureActive(); failure = error }
    }
    throw failure
}

private suspend fun loadTimStreamsOrigin(game: Game, origin: String, fetch: suspend (String) -> String): List<Stream> {
    coroutineContext.ensureActive()
    val catalog = timstObject(fetch("$origin/api/live-upcoming"))
    coroutineContext.ensureActive()
    if (catalog.has("events") && catalog.isNull("events")) {
        // Both official sites use events:null during maintenance. This is an
        // unavailable provider, not a successful empty schedule; try its mirror.
        throw TimStreamsException("The stream provider is currently unavailable. Please retry later.")
    }
    val events = catalog.optJSONArray("events") ?: throw TimStreamsException("The stream provider returned an unreadable response. Please retry.")
    val selected = events.objects().firstOrNull { timstEventMatches(it, game) } ?: return emptyList()
    val key = selected.text("url")
    // Unlike browsing data, the selected event is fetched on every lookup so an
    // old catalog source cannot retain a connection-specific or expired address.
    val response = timstObject(fetch("$origin/api/watch/$key"))
    coroutineContext.ensureActive()
    val item = response.optJSONObject("item")
    if (response.text("type") != "event" || item == null || item.text("url") != key || !timstEventMatches(item, game)) {
        throw TimStreamsException("The stream provider returned an unreadable response. Please retry.")
    }
    return timstStreams(item, game)
}

private fun timstObject(raw: String): JSONObject = try { JSONObject(raw) }
catch (_: JSONException) {
    if (raw.trimStart('\uFEFF', ' ', '\r', '\n', '\t').startsWith("<")) {
        throw TimStreamsException("The stream provider is currently unavailable. Scores and schedules are still available. Try again later.")
    }
    throw TimStreamsException("The stream provider returned an unreadable response. Please retry.")
}
