package com.streamify.app.downloads

import com.streamify.app.BuildConfig
import com.streamify.app.data.MediaType
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

internal data class CinejoyVariant(val id: String, val quality: Int, val size: Long, val label: String)
internal data class CinejoyPreparation(val statusURL: String, val phase: String = "", val fraction: Double? = null)
internal class CinejoyHttpError(val status: Int, message: String) : IllegalStateException(message)

internal object CinejoyDownloads {
    private val optionID = Regex("[a-zA-Z0-9_-]{1,128}")
    private val qualities = setOf(1080, 2160)
    private val localHosts = setOf("127.0.0.1", "localhost", "10.0.2.2")
    private val origin = BuildConfig.CINEJOY_PREVIEW_URL.trim().trimEnd('/')

    val enabled get() = BuildConfig.DEBUG && allowedOrigin(origin)

    internal fun allowedOrigin(address: String): Boolean = runCatching {
        val uri = URI(address)
        uri.host != null && uri.userInfo == null && uri.fragment == null && uri.query == null &&
            uri.path in listOf("", "/") && (uri.scheme == "https" || uri.scheme == "http" && uri.host in localHosts)
    }.getOrDefault(false)

    internal fun jobURL(address: String, operation: String, configuredOrigin: String = origin): String? = runCatching {
        val uri = URI(configuredOrigin).resolve(address)
        val sameOrigin = URI(configuredOrigin).let { local ->
            local.scheme == uri.scheme && local.host == uri.host && local.port == uri.port
        }
        uri.takeIf {
            sameOrigin && allowedOrigin(configuredOrigin) && it.userInfo == null && it.query == null && it.fragment == null &&
                it.rawPath.matches(Regex("/api/cinejoy/[a-zA-Z0-9_-]{1,128}/${Regex.escape(operation)}"))
        }?.toASCIIString()
    }.getOrNull()

    private fun identity(type: MediaType, id: Int, season: Int, episode: Int): String {
        require(id > 0 && type != MediaType.ANIME && (type == MediaType.MOVIE || season in 1..999 && episode in 1..9999)) {
            "Choose a movie or an exact season and episode."
        }
        return "source=cinejoy&kind=${type.path}&id=$id" +
            if (type == MediaType.TV) "&season=$season&episode=$episode" else ""
    }

    private fun metadata(address: String, method: String = "GET", optionalList: Boolean = false): JSONObject {
        check(enabled) { "Cinejoy is available in the local review build." }
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 12_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Accept", "application/json")
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val result = stream?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    check(output.size() + count <= 256 * 1024) { "The Cinejoy response is too large." }
                    output.write(buffer, 0, count)
                }
                runCatching { JSONObject(output.toString(Charsets.UTF_8.name())) }.getOrNull()
            }
            if (status == 404 && optionalList) return JSONObject()
            if (status !in 200..299 || result == null) throw CinejoyHttpError(status,
                result?.optString("error")?.trim()?.take(240)?.takeIf(String::isNotBlank)
                    ?: "The Cinejoy download service is unavailable. Try again.")
            return result
        } finally {
            connection.disconnect()
        }
    }

    internal fun variants(payload: JSONObject): List<CinejoyVariant> {
        val options = payload.optJSONArray("options") ?: return emptyList()
        return (0 until minOf(options.length(), 100)).mapNotNull { index ->
            val option = options.optJSONObject(index) ?: return@mapNotNull null
            val id = option.optString("id")
            val quality = option.optInt("quality")
            val size = option.optLong("sizeBytes")
            val label = option.optString("label").trim().take(200)
            if (option.optString("container") == "mkv" && optionID.matches(id) && quality in qualities && size > 0 && label.isNotBlank())
                CinejoyVariant(id, quality, size, label)
            else null
        }.distinctBy(CinejoyVariant::id)
    }

    fun load(type: MediaType, id: Int, season: Int, episode: Int) =
        variants(metadata("$origin/api/media-download-options?${identity(type, id, season, episode)}", optionalList = true))

    internal fun preparation(result: JSONObject, statusURL: String): CinejoyPreparation = CinejoyPreparation(
        statusURL,
        result.optString("phase").takeIf { it == "fetching" || it == "converting" }.orEmpty(),
        (result.opt("fraction") as? Number)?.toDouble()?.takeIf { it in 0.0..1.0 },
    )

    suspend fun resolve(item: DownloadItem, active: () -> Boolean, update: (CinejoyPreparation) -> Unit, configuredOrigin: String = origin,
        request: (String, String) -> JSONObject = { address, method -> metadata(address, method) }): String {
        check(allowedOrigin(configuredOrigin)) { "Cinejoy is available in the local review build." }
        check(optionID.matches(item.cinejoyOption) && item.quality in qualities) { "Choose an available Cinejoy file." }
        val query = identity(item.mediaType, item.id, item.season, item.episode) +
            "&quality=${item.quality}&option=${item.cinejoyOption}"
        val cachedStatusURL = jobURL(item.cinejoyStatusURL, "status", configuredOrigin)
        val saved = cachedStatusURL?.let { address ->
            try { request(address, "GET") }
            catch (error: CinejoyHttpError) { if (error.status in listOf(404, 410)) null else throw error }
        }
        if (saved?.optString("status") == "failed") release(item.cinejoyStatusURL)
        val reused = saved?.takeIf { it.optString("status") != "failed" }
        var result = reused ?: request("$configuredOrigin/api/media-download?$query", "POST")
        val statusURL = jobURL(result.optString("statusURL"), "status", configuredOrigin) ?: cachedStatusURL.takeIf { reused != null }
        while (result.optString("status") == "preparing") {
            check(statusURL != null) { "The source returned an unsupported preparation address." }
            update(preparation(result, statusURL))
            if (!active()) throw kotlinx.coroutines.CancellationException("Download paused or removed")
            delay(2000)
            if (!active()) throw kotlinx.coroutines.CancellationException("Download paused or removed")
            result = request(statusURL, "GET")
        }
        check(result.optString("status") == "ready") {
            result.optString("error").trim().take(240).ifBlank { "Cinejoy could not prepare this video." }
        }
        check(result.optString("container") == "mp4" && result.optInt("quality") == item.quality && result.optLong("sizeBytes") > 0) {
            "The source returned an unexpected download format."
        }
        val video = jobURL(result.optString("url"), "video.mp4", configuredOrigin) ?: error("The source returned an unsupported video address.")
        update(CinejoyPreparation(video.removeSuffix("/video.mp4") + "/status"))
        return video
    }

    fun release(statusURL: String) {
        val address = jobURL(statusURL, "status") ?: return
        if (!enabled) return
        runCatching {
            val connection = URL(address).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "DELETE"
                connection.connectTimeout = 2000
                connection.readTimeout = 2000
                connection.instanceFollowRedirects = false
                connection.responseCode
            } finally { connection.disconnect() }
        }
    }

    fun allowedTransferURL(address: URL): Boolean = enabled && jobURL(address.toExternalForm(), "video.mp4") != null
}
