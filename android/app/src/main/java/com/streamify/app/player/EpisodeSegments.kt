package com.streamify.app.player

import com.streamify.app.data.StreamifyRepository
import com.streamify.app.data.request
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/** Contains episode timing data from IntroDB (introdb.app), available under the ODbL. */
internal data class Timing(val start: Double, val end: Double)
internal data class EpisodeSegments(val intro: Timing?, val outro: Timing?) {
    fun introEnd(position: Double, duration: Double): Double? = intro?.takeIf {
        duration.isFinite() && it.end <= minOf(600.0, duration * .5) && it.end - it.start <= 300 &&
            position >= it.start && position < it.start + (it.end - it.start) * .1
    }?.end

    fun isOutro(position: Double, duration: Double): Boolean = outro?.let {
        duration.isFinite() && duration > 0 && it.end <= duration + 2 && it.start >= duration * .5 &&
            duration - it.end <= maxOf(30.0, duration * .01) && position >= it.start && position <= duration + 2
    } == true
}

internal fun parseSegments(json: JSONObject, imdb: String, season: Int, episode: Int): EpisodeSegments? {
    if (season <= 0 || episode <= 0 || !imdb.matches(Regex("tt[0-9]{7,8}")) || json.opt("imdb_id") != imdb ||
        json.opt("media_type") != "tv" || json.opt("is_movie") != false ||
        json.opt("season") != season || json.opt("episode") != episode) return null
    fun timing(key: String): Timing? {
        if (json.optBoolean("no_$key")) return null
        val segment = json.optJSONObject(key) ?: return null
        val start = (segment.opt("start_sec") as? Number)?.toDouble() ?: return null
        val end = (segment.opt("end_sec") as? Number)?.toDouble() ?: return null
        val confidence = (segment.opt("confidence") as? Number)?.toDouble() ?: return null
        val votes = segment.opt("submission_count") as? Int ?: return null
        return if (start >= 0 && end > start && end <= 86_400 && confidence in .8..1.0 && votes in 1..999_999_999)
            Timing(start, end) else null
    }
    return EpisodeSegments(timing("intro"), timing("outro"))
}

internal suspend fun StreamifyRepository.episodeSegments(id: Int, season: Int, episode: Int): EpisodeSegments? =
    withTimeoutOrNull(5_500L) {
        try {
            val imdb = seriesImdbId(id) ?: return@withTimeoutOrNull null
            val url = "https://streamify.watch/api/player/segments?imdb_id=$imdb&season=$season&episode=$episode"
            parseSegments(JSONObject(request(url, maximumBytes = 16_384)), imdb, season, episode)
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            null
        }
    }
