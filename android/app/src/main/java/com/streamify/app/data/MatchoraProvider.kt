package com.streamify.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

internal const val MATCHORA_SCHEDULE = "https://matchora.to/api/v1/schedule?watchable=1"
// Official embed hosts published by Matchora; the metadata API stays on .to.
private val matchoraEmbedHosts = setOf("matchora.to", "matchora.pro", "es.matchora.pro")

/** Public schedule/event metadata only. Never construct a player from a team
 * slug, open a player during discovery, or fetch a protected provider API. */
internal class MatchoraProvider(
    private val fetch: suspend (String) -> String,
    private val now: () -> Instant = Instant::now
) {
    private val catalogMutex = Mutex()
    private var catalog: JSONObject? = null
    private var catalogExpiry = Instant.MIN

    suspend fun streams(game: Game): List<Stream> {
        coroutineContext.ensureActive()
        if (!game.canWatch(now())) return emptyList()
        tennisMatchoraEventID(game)?.let { id ->
            try {
                val event = matchoraObject(fetch("https://matchora.to/api/v1/events/$id"))
                coroutineContext.ensureActive()
                return if (matchoraEventMatches(event, game, now())) matchoraSources(event) else emptyList()
            } catch (error: SportsSourceHTTPException) {
                coroutineContext.ensureActive()
                if (missingMatchoraTennisEvent(error.status, error.responseBody, id)) return emptyList()
                if (error.status !in 500..599) throw error
                try {
                    val published = schedule().optJSONArray("events").objects().firstOrNull { matchoraEventMatches(it, game, now()) }
                        ?: throw TimStreamsException("The tennis stream provider is temporarily unavailable. Please try again shortly.")
                    return matchoraSources(published)
                } catch (fallback: Exception) {
                    if (fallback is CancellationException) throw fallback
                    coroutineContext.ensureActive()
                    throw TimStreamsException("The tennis stream provider is temporarily unavailable. Please try again shortly.")
                }
            }
        }
        val schedule = schedule()
        val reference = now()
        val start = parseTimestamp(game.date) ?: return emptyList()
        val selected = schedule.optJSONArray("events").objects()
            .filter { matchoraEventMatches(it, game, reference) }
            .minByOrNull { abs(matchoraStart(it)!!.epochSecond - start.epochSecond) } ?: return emptyList()
        val id = selected.opt("id") as String
        // The schedule may stay warm for 30 seconds; exact event metadata and
        // its published channel addresses are refreshed on every Watch.
        val event = matchoraObject(fetch("https://matchora.to/api/v1/events/$id"))
        coroutineContext.ensureActive()
        if (event.opt("id") != id || !matchoraEventMatches(event, game, now())) {
            throw TimStreamsException("The stream provider returned a different game. Please retry.")
        }
        return matchoraSources(event)
    }

    private suspend fun schedule(): JSONObject = catalogMutex.withLock {
        coroutineContext.ensureActive()
        catalog?.takeIf { now().isBefore(catalogExpiry) }?.let { return@withLock it }
        val result = matchoraObject(fetch(MATCHORA_SCHEDULE))
        coroutineContext.ensureActive()
        if (result.opt("events") !is org.json.JSONArray) {
            throw TimStreamsException("The stream provider returned an unreadable response. Please retry.")
        }
        catalog = result
        catalogExpiry = now().plusSeconds(30)
        result
    }
}

internal fun missingMatchoraTennisEvent(status: Int, body: String, id: String): Boolean {
    if (status == 404) return true
    if (status != 502 || body.length > 8192) return false
    val message = runCatching { JSONObject(body).opt("error") as? String }.getOrNull() ?: return false
    val prefix = "edge /sports/event/$id -> 404 "
    if (!message.startsWith(prefix)) return false
    return runCatching { JSONObject(message.removePrefix(prefix)).opt("detail") == "unknown fixture" }.getOrDefault(false)
}

internal fun tennisMatchoraEventID(game: Game): String? {
    val info = game.tennis ?: return null
    val id = info.competitionId ?: return null
    return "es$id".takeIf { game.league == League.TENNIS && info.espnTour in setOf("atp", "wta") && matchoraID(id) }
}

internal fun matchoraEventMatches(event: JSONObject, game: Game, now: Instant = Instant.now()): Boolean {
    val id = event.opt("id") as? String ?: return false
    val home = event.opt("home") as? String ?: return false
    val away = event.opt("away") as? String ?: return false
    val league = event.opt("league") as? String ?: return false
    val start = matchoraStart(event) ?: return false
    val expected = parseTimestamp(game.date) ?: return false
    val identity = if (game.league == League.TENNIS) {
        val info = game.tennis ?: return false
        event.text("sport").equals("Tennis", true) && matchoraEventID(id) &&
            if (info.matchoraEventId != null) id == info.matchoraEventId
            else normalizeTeam(league) == normalizeTeam(info.tournamentName)
    } else matchoraID(id) && providerLeagueMatches(league, game.league, event.opt("sport") as? String)
    return identity && event.opt("finished") != true &&
        providerTeamsMatch(home, away, game) && abs(start.epochSecond - expected.epochSecond) <= 4 * 3600 &&
        abs(start.epochSecond - now.epochSecond) <= 18 * 3600
}

/** Only exact first-party embeds actually returned for their event/channel ID. */
internal fun matchoraEmbedURL(raw: String, kind: String, id: String): String? {
    if (kind !in setOf("channel", "match") || !(if (kind == "match") matchoraEventID(id) else matchoraID(id))) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    return raw.takeIf {
        uri.scheme.equals("https", true) && uri.host?.lowercase(Locale.ROOT) in matchoraEmbedHosts && uri.rawUserInfo == null &&
            uri.port in listOf(-1, 443) && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath == "/embed/$kind/$id"
    }
}

internal fun matchoraSources(event: JSONObject): List<Stream> {
    val eventID = (event.opt("id") as? String)?.takeIf { matchoraID(it) || (event.text("sport").equals("Tennis", true) && matchoraEventID(it)) } ?: return emptyList()
    data class Channel(val id: String, val url: String, val name: String, val language: String,
        val english: Boolean, val playing: Boolean, val index: Int)
    val channels = event.optJSONArray("channels").objects().mapIndexedNotNull { index, value ->
        if (value.opt("dead") == true) return@mapIndexedNotNull null
        val id = value.opt("id") as? String ?: return@mapIndexedNotNull null
        val url = (value.opt("embed_url") as? String)?.let { matchoraEmbedURL(it, "channel", id) } ?: return@mapIndexedNotNull null
        val language = (value.opt("lang") as? String).orEmpty().trim()
        val english = language.lowercase(Locale.ROOT) in setOf("english", "en", "eng")
        val name = (value.opt("name") as? String).orEmpty().trim().split(Regex("\\s+")).joinToString(" ")
            .ifBlank { "Channel ${index + 1}" }.take(90)
        Channel(id, url, name, language, english, value.opt("playing") == true, index)
    }.sortedWith(compareByDescending<Channel> { it.english }.thenByDescending { it.playing }.thenBy { it.index })
        .distinctBy { it.id }.take(10)
    val result = channels.map { channel ->
        val language = if (channel.english || channel.language.isEmpty() || channel.language == "Other") "" else " · ${channel.language}"
        Stream("Matchora · ${channel.name}$language", channel.url)
    }.toMutableList()
    val count = (event.opt("channel_count") as? Number)?.toInt() ?: 0
    if (result.isNotEmpty() || count > 0) {
        (event.opt("embed_url") as? String)?.let { matchoraEmbedURL(it, "match", eventID) }?.let {
            result += Stream("Matchora · Match player", it)
        }
    }
    return result
}

private fun matchoraID(value: String) = value.length in 1..18 && value.all { it in '0'..'9' }
private fun matchoraEventID(value: String) = matchoraID(value) || (value.startsWith("es") && matchoraID(value.removePrefix("es")))

private fun matchoraStart(event: JSONObject): Instant? {
    val seconds = (event.opt("kickoff") as? Number)?.toDouble() ?: return null
    if (!seconds.isFinite() || seconds <= 0 || seconds >= 10_000_000_000) return null
    return Instant.ofEpochSecond(seconds.toLong())
}

private fun matchoraObject(raw: String): JSONObject = try { JSONObject(raw) }
catch (_: JSONException) { throw TimStreamsException("The stream provider is currently unavailable. Please retry.") }
