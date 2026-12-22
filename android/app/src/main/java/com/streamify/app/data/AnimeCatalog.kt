package com.streamify.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** AniList IDs occupy their own namespace; never pass these to TMDB providers. */
val animeServers = listOf("sub", "dub").flatMap { language ->
    listOf("323" to "HD-1", "e54" to "Vidstream-2", "1a7" to "Vidstream-1").map { (id, name) ->
        MediaServer("anime-anikoto-$id-$language", "$name · ${language.uppercase()}", "", "")
    }
}

object AnimeCatalog {
    private const val fields = "id idMal title { english romaji } description(asHtml: false) coverImage { large } bannerImage averageScore startDate { year month day } episodes status nextAiringEpisode { episode } duration genres trailer { id site }"
    private val requestLock = Mutex()
    private val responses = linkedMapOf<String, Pair<Long, String>>()
    private var nextRequestAt = 0L
    private suspend fun query(query: String, variables: JSONObject): JSONObject = requestLock.withLock {
        val key = query + variables.toString()
        responses[key]?.takeIf { System.currentTimeMillis() - it.first < 300_000 }?.let { return@withLock JSONObject(it.second) }
        delay((nextRequestAt - System.currentTimeMillis()).coerceAtLeast(0))
        try {
            val result = request(query, variables)
            responses[key] = System.currentTimeMillis() to result.toString()
            if (responses.size > 80) responses.remove(responses.keys.first())
            result
        } finally { nextRequestAt = maxOf(nextRequestAt, System.currentTimeMillis() + 2100) }
    }
    private suspend fun request(query: String, variables: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val connection = URL("https://graphql.anilist.co").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 12000; connection.readTimeout = 20000
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.doOutput = true
            connection.outputStream.use { it.write(JSONObject().put("query", query).put("variables", variables).toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status == 429) {
                val seconds = connection.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1, 300) ?: 60L
                nextRequestAt = System.currentTimeMillis() + seconds * 1000
                error("Anime catalog is busy. Please retry in $seconds seconds.")
            }
            check(status in 200..299) { when (status) {
                403 -> "AniList declined this network connection. Try another network, then retry."
                in 500..599 -> "AniList is temporarily unavailable. Please retry shortly."
                else -> "Anime catalog request failed ($status). Please retry."
            } }
            val result = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            check(!result.has("errors")) { "Anime catalog could not complete this request." }
            result.getJSONObject("data")
        } finally { connection.disconnect() }
    }
    internal fun media(json: JSONObject): Media = Media(json.getInt("id"), MediaType.ANIME,
        json.optJSONObject("title")?.text("english").orEmpty().ifBlank { json.optJSONObject("title")?.text("romaji").orEmpty() },
        json.text("description").replace(Regex("<[^>]+>"), ""), json.optJSONObject("coverImage")?.text("large").orEmpty(),
        json.text("bannerImage"), json.optDouble("averageScore", 0.0) / 10,
        json.optJSONObject("startDate")?.let { start ->
            val year = start.optInt("year")
            val month = start.optInt("month")
            val day = start.optInt("day")
            runCatching { java.time.LocalDate.of(year, month, day).takeIf { year > 0 }?.toString() }.getOrNull()
                ?: year.takeIf { it > 0 }?.toString().orEmpty()
        }.orEmpty(), releaseStatus = json.text("status"))
    internal fun episodeCount(json: JSONObject): Int {
        if (json.text("status") == "NOT_YET_RELEASED") return 0
        val next = json.optJSONObject("nextAiringEpisode")?.optInt("episode") ?: 0
        return (if (next > 0) next - 1 else json.optInt("episodes")).coerceIn(0, 3000)
    }
    suspend fun catalog(page: Int, search: String, topRated: Boolean, genre: String? = null): MediaPage {
        val sort = if (topRated) "SCORE_DESC" else "POPULARITY_DESC"
        val visibility = if (search.isBlank()) CatalogVisibility.RELEASED else CatalogVisibility.ALL
        val releaseFilter = if (search.isBlank()) ",status_not:NOT_YET_RELEASED" else ""
        return visibleCatalogPage(page, visibility, java.time.LocalDate.now()) { cursor ->
            val data = query("query(\$page:Int,\$search:String,\$genre:String){Page(page:\$page,perPage:24){pageInfo{hasNextPage} media(type:ANIME,isAdult:false,search:\$search,genre:\$genre,sort:$sort$releaseFilter){$fields}}}",
                JSONObject().put("genre", genre ?: JSONObject.NULL).put("page", cursor).put("search", search.takeIf { it.isNotBlank() } ?: JSONObject.NULL)).getJSONObject("Page")
            MediaPage(data.optJSONArray("media").objects().map(::media), cursor, if (data.getJSONObject("pageInfo").optBoolean("hasNextPage")) cursor + 1 else cursor)
        }
    }
    private suspend fun title(id: Int) = query("query(\$id:Int){Media(id:\$id,type:ANIME,isAdult:false){$fields}}", JSONObject().put("id", id)).getJSONObject("Media")
    suspend fun identity(id: Int): AnimeIdentity {
        val json = title(id)
        val names = json.getJSONObject("title")
        return AnimeIdentity(json.optInt("idMal"), listOf(names.text("english"), names.text("romaji")))
    }
    suspend fun details(id: Int): Details {
        val json = title(id)
        val genres = json.optJSONArray("genres")
        val trailer = json.optJSONObject("trailer")
        return Details(media(json), (0 until (genres?.length() ?: 0)).joinToString(" · ") { genres!!.getString(it) },
            json.optInt("duration").takeIf { it > 0 }?.let { "$it min" }.orEmpty(),
            listOf(Season(1, "Episodes", episodeCount(json))), emptyList(), emptyList(),
            trailer?.takeIf { it.text("site") == "youtube" }?.text("id")?.takeIf { Regex("[A-Za-z0-9_-]+").matches(it) }?.let { "https://www.youtube.com/watch?v=$it" })
    }
    suspend fun episodes(id: Int): List<Episode> {
        val json = title(id)
        return (1..episodeCount(json)).map { Episode(it, "Episode $it", "", "", "", json.optInt("duration")) }
    }
}
