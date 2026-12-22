package com.streamify.app.downloads

import android.content.Context
import android.content.Intent
import android.media.MediaCodecList
import android.media.MediaFormat
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class DownloadItem(val key: String, val id: Int, val title: String, val poster: String = "", val season: Int = 0, val episode: Int = 0,
    val state: String = "queued", val bytes: Long = 0, val total: Long = 0, val url: String = "", val validator: String = "", val error: String = "", val episodeTitle: String = "", val landscape: String = "", val quality: Int = 1080,
    val animeTarget: AnimeDownloadEpisode? = null, val cinejoyOption: String = "", val cinejoyStatusURL: String = "",
    val cinejoyPhase: String = "", val cinejoyFraction: Double? = null) {
    val mediaType get() = when {
        key.startsWith("anime_") -> MediaType.ANIME
        season > 0 -> MediaType.TV
        else -> MediaType.MOVIE
    }
    val seriesKey get() = if (season > 0) "${mediaType.path}_$id" else null
    val subtitle get() = downloadEpisodeLabel(mediaType, season, episode)
    fun json() = JSONObject().put("key",key).put("id",id).put("title",title).put("poster",poster).put("season",season).put("episode",episode)
        .put("state",state).put("bytes",bytes).put("total",total).put("url",url).put("validator",validator).put("error",error).put("episodeTitle",episodeTitle).put("landscape",landscape).put("quality",quality)
        .put("animeTarget", animeTarget?.let { JSONObject().put("id", it.tmdbID).put("season", it.season).put("episode", it.episode) })
        .put("cinejoyOption", cinejoyOption)
        .put("cinejoyStatusURL", cinejoyStatusURL).put("cinejoyPhase", cinejoyPhase).put("cinejoyFraction", cinejoyFraction)
    companion object {
        fun parse(j: JSONObject) = DownloadItem(j.getString("key"),j.getInt("id"),j.getString("title"),j.optString("poster"),j.optInt("season"),j.optInt("episode"),j.optString("state"),j.optLong("bytes"),j.optLong("total"),j.optString("url"),j.optString("validator"),j.optString("error"),j.optString("episodeTitle"),j.optString("landscape"),j.optInt("quality",1080),
            j.optJSONObject("animeTarget")?.let { target ->
                runCatching { AnimeDownloadEpisode(target.getInt("id"), target.getInt("season"), target.getInt("episode")) }.getOrNull()
            }, j.optString("cinejoyOption"), j.optString("cinejoyStatusURL"), j.optString("cinejoyPhase"),
            (j.opt("cinejoyFraction") as? Number)?.toDouble()?.takeIf { it in 0.0..1.0 })
    }
}

internal fun DownloadItem.cinejoyProgressLabel(): String? {
    if (cinejoyOption.isBlank() || state != "resolving") return null
    val phase = when (cinejoyPhase) {
        "fetching" -> "Fetching Cinejoy file"
        "converting" -> "Converting video"
        else -> "Preparing Cinejoy file"
    }
    return cinejoyFraction?.let { "$phase · ${(it * 100).toInt()}%" } ?: "$phase…"
}

internal enum class DownloadProgressAction(val command: String, val label: String) {
    Pause("pause", "Pause download"), Resume("resume", "Resume download"), Retry("resume", "Retry download")
}

internal fun DownloadItem.progressAction(): DownloadProgressAction? = when (state) {
    "queued", "resolving", "downloading" -> DownloadProgressAction.Pause
    "paused" -> DownloadProgressAction.Resume
    "error", "failed" -> DownloadProgressAction.Retry
    else -> null
}

internal fun DownloadItem.afterProgressCommand(action: String): DownloadItem = when {
    action == "pause" && progressAction() == DownloadProgressAction.Pause -> copy(state = "paused")
    action == "resume" && progressAction()?.command == action -> copy(state = "queued", error = "")
    else -> this
}

class DownloadStore private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("downloads-v1", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(runCatching {
        val array = JSONArray(prefs.getString("items","[]"))
        List(array.length()) { DownloadItem.parse(array.getJSONObject(it)) }.map {
            if (it.state in listOf("queued","downloading","resolving")) it.copy(state="paused") else it
        }
    }.getOrDefault(emptyList()))
    var preferredQuality:Int
        get()=prefs.getInt("quality",1080)
        set(value) {prefs.edit().putInt("quality",value).apply()}
    val items = mutable.asStateFlow()
    val directory = File(context.filesDir,"downloads").apply { mkdirs() }
    fun file(key: String) = File(directory, "${key.replace(Regex("[^a-zA-Z0-9_-]"),"_")}.mp4")
    fun subtitleFile(key:String)=File(directory,file(key).nameWithoutExtension+".vtt")
    @Synchronized fun get(key: String) = mutable.value.firstOrNull { it.key == key }
    @Synchronized fun update(item: DownloadItem) {
        mutable.value = if(mutable.value.any {it.key==item.key}) mutable.value.map {if(it.key==item.key) item else it} else mutable.value+item
        prefs.edit().putString("items",JSONArray(mutable.value.map { it.json() }).toString()).apply()
    }
    @Synchronized fun change(key: String, action: (DownloadItem) -> DownloadItem) { get(key)?.let { update(action(it)) } }
    @Synchronized fun claimQueued(): DownloadItem? {
        val next = mutable.value.firstOrNull { it.state == "queued" } ?: return null
        return next.copy(state = "resolving", error = "").also(::update)
    }
    @Synchronized fun markDeleting(keys:Set<String>) {
        mutable.value=mutable.value.map {if(it.key in keys) it.copy(state="deleting") else it}
        prefs.edit().putString("items",JSONArray(mutable.value.map {it.json()}).toString()).apply()
    }
    @Synchronized fun remove(key: String) = removeAll(setOf(key))
    @Synchronized fun removeAll(keys:Set<String>) {
        if(keys.isEmpty()) return
        mutable.value = mutable.value.filterNot { it.key in keys }
        prefs.edit().putString("items",JSONArray(mutable.value.map { it.json() }).toString()).apply()
        keys.forEach {key->file(key).delete();subtitleFile(key).delete()}
    }
    @Synchronized fun enqueue(media: Media, season: Int = 0, episode: Int = 0, episodeTitle: String = "", thumbnail: String? = null,
        quality: Int = preferredQuality, cinejoyOption: String = ""): String {
        require(media.type != MediaType.ANIME || validAnimeDownloadRequest(media.id, season, episode)) { "Choose a released anime episode." }
        val key = "${media.type.path}_${media.id}_${season}_$episode"
        val old = get(key)
        if (old == null) update(DownloadItem(key,media.id,media.title,thumbnail ?: media.image(true).orEmpty(),season,episode,episodeTitle=episodeTitle,quality=quality,landscape=media.backdrop.takeIf {it.isNotBlank()}?.let {media.image(true)}.orEmpty(),cinejoyOption=cinejoyOption))
        else if (old.state !in listOf("complete","resolving","downloading")) update(old.copy(state="queued",error=""))
        command(context,"start",key)
        return key
    }
    companion object {
        @Volatile private var instance: DownloadStore? = null
        fun get(context: Context): DownloadStore = instance ?: synchronized(this) { instance ?: DownloadStore(context.applicationContext).also { instance=it } }
        fun delete(context:Context,keys:List<String>) {
            if(keys.isEmpty()) return
            try {context.startForegroundService(Intent(context,DownloadService::class.java).setAction("delete").putStringArrayListExtra("keys",ArrayList(keys)))}
            catch(e:Exception) {android.widget.Toast.makeText(context,"Could not delete downloads. Please try again.",android.widget.Toast.LENGTH_LONG).show()}
        }
        fun command(context: Context, action: String, key: String) {
            val store = get(context)
            try { context.startForegroundService(Intent(context, DownloadService::class.java).setAction(action).putExtra("key",key)) }
            catch (_: Exception) {
                store.change(key) { if (it.progressAction() != null) it.copy(state = "paused", error = "Open Downloads to resume.") else it }
            }
        }
    }
}

/** Enforce exact byte identity before appending, never append a full HTTP 200 response. */
object DownloadRange {
    fun valid(status: Int, range: String?, offset: Long, total: Long): Boolean {
        val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(range.orEmpty()) ?: return false
        return status == 206 && match.groupValues[1].toLong() == offset && match.groupValues[2].toLong() >= offset && match.groupValues[3].toLong() == total
    }
}

/** Native adapter for the MP4 source verified by the Amayembed experiment. */
object DownloadResolver {
    private val availableQualities = listOf(1080, 720, 480, 360)
    private const val verifiedDirectFileHost = "bcdn.hakunaymatata.com"

    private fun json(url: String, provider: Boolean = false): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout=10000; connection.readTimeout=15000
        if (provider) { connection.setRequestProperty("Origin","https://vidlink.pro");connection.setRequestProperty("Referer","https://vidlink.pro/");connection.setRequestProperty("User-Agent","Mozilla/5.0") }
        try {
            val status = connection.responseCode
            if (provider && status == 404) return JSONObject()
            check(status == 200) { "Download source is unavailable. Try again later." }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            if (provider && body.trim() == "null") return JSONObject()
            return runCatching { JSONObject(body) }.getOrElse { error("The download source returned an unreadable response.") }
        } finally { connection.disconnect() }
    }
    internal fun preferredQualityUrl(qualities: JSONObject, maximum:Int=1080):String =
        listOf("1080","720","480","360").filter {it.toInt()<=maximum}.firstNotNullOfOrNull { qualities.optJSONObject(it)?.optString("url")?.takeIf(String::isNotBlank) }
            ?: error("No download available at this quality. Select a higher resolution and try again.")

    internal fun preferredAnimeQualityUrl(qualities: JSONObject, maximum: Int, canPlayHevc: (Int) -> Boolean): String {
        for (quality in availableQualities.filter { it <= maximum }) {
            val versions = when (val version = qualities.opt(quality.toString())) {
                is JSONObject -> listOf(version)
                is JSONArray -> (0 until version.length()).mapNotNull(version::optJSONObject)
                else -> emptyList()
            }
            val codecs = versions.groupBy { version ->
                val codec = version.optString("codecName").lowercase().replace(Regex("[^a-z0-9]"), "")
                when {
                    codec.startsWith("avc") || codec.startsWith("h264") -> "avc"
                    listOf("hevc", "h265", "hvc1", "hev1").any { codec.startsWith(it) } -> "hevc"
                    else -> "unsupported"
                }
            }
            fun directURL(codec: String): String? = codecs[codec]?.firstNotNullOfOrNull { version ->
                val uri = runCatching { URI(version.optString("url")) }.getOrNull()
                uri?.takeIf { it.scheme == "https" && it.host != null && it.userInfo == null && it.port == -1 && it.fragment == null }
                    // VidLink marks its direct file URL as proxy-required for the web player.
                    ?.takeIf { !version.optBoolean("requiresProxy") || it.host.equals(verifiedDirectFileHost, ignoreCase = true) }
                    ?.toString()
            }
            directURL("avc")?.let { return it }
            directURL("hevc")?.let { if (canPlayHevc(quality)) return it }
        }
        error("No compatible download is available at this quality.")
    }

    private fun canPlayHevc(quality: Int): Boolean = runCatching {
        val width = if (quality == 480) 854 else quality * 16 / 9
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, quality)
        MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format) != null
    }.getOrDefault(false)

    private fun stream(item: DownloadItem): JSONObject {
        val anime = if (item.mediaType == MediaType.ANIME) {
            item.animeTarget ?: animeDownloadEpisode(item.id, item.season, item.episode)
                ?: error("A verified download is unavailable for this anime episode.")
        } else null
        val token = json("https://enc-dec.app/api/enc-vidlink?text=${anime?.tmdbID ?: item.id}").optString("result")
        check(token.isNotBlank()) { "Could not find a download for this title." }
        val season = anime?.season ?: item.season
        val path = if(season > 0) "tv/$token/$season/${anime?.episode ?: item.episode}" else "movie/$token"
        return json("https://vidlink.pro/api/b/$path",true).optJSONObject("stream") ?: error(
            if (anime != null) "No downloadable file is available for this anime episode." else "No stream available."
        )
    }
    internal fun englishCaption(captions:JSONArray?):String? {
        if(captions==null) return null
        return (0 until captions.length()).mapNotNull {captions.optJSONObject(it)}.firstOrNull {
            val language=it.optString("language").lowercase(java.util.Locale.ROOT)
            (language=="en" || language=="eng" || language.startsWith("english")) && it.optString("type").lowercase() in listOf("srt","vtt") && it.optString("url").startsWith("https://")
        }?.optString("url")
    }
    fun subtitle(item:DownloadItem):String? = englishCaption(stream(item).optJSONArray("captions"))
    fun resolve(item: DownloadItem, captions:(String?)->Unit = {}): String {
        val stream=stream(item)
        check(stream.optString("type") == "file") { "This title is available for streaming only; no MP4 download is available." }
        val qualities = stream.optJSONObject("qualities") ?: error("No download available at this quality. Select a higher resolution and try again.")
        val link = if (item.mediaType == MediaType.ANIME) preferredAnimeQualityUrl(qualities, item.quality, ::canPlayHevc)
            else preferredQualityUrl(qualities, item.quality)
        check(URL(link).protocol == "https") { "Unsupported download source." }
        captions(englishCaption(stream.optJSONArray("captions")))
        return link
    }
}
