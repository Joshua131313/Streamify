package com.streamify.app.data

import android.content.Context
import android.content.SharedPreferences
import com.streamify.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

class LocalStore(private val context: Context, private val accountId: () -> String? = {
    com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid
}) {
    private val prefs = context.getSharedPreferences("streamify", Context.MODE_PRIVATE)
    private var selectedProfile: Pair<String?, String>? = null
    private fun legacyPrefs(owner: String?) = owner?.let { context.getSharedPreferences("streamify-account-$it", Context.MODE_PRIVATE) } ?: prefs
    internal fun profilePrefs(owner: String?, id: String) = context.getSharedPreferences("streamify-profile-${owner ?: "guest"}-$id", Context.MODE_PRIVATE)
    internal fun profileRegistry(owner: String?) = context.getSharedPreferences("streamify-profiles-${owner ?: "guest"}", Context.MODE_PRIVATE)
    internal val currentAccountID get() = accountId()
    internal val dataPreferences: SharedPreferences get() = selectedProfile?.takeIf { it.first == accountId() }?.let { profilePrefs(it.first, it.second) } ?: legacyPrefs(accountId())
    private val dataPrefs get() = dataPreferences
    /** Captured by players/listeners so late callbacks cannot write into a different profile. */
    val profileContext get() = "${accountId() ?: "guest"}:${selectedProfile?.takeIf { it.first == accountId() }?.second ?: "legacy"}"
    internal fun activateProfile(owner: String?, id: String, migrateLegacy: Boolean = false) {
        val target = profilePrefs(owner, id)
        if (migrateLegacy && !target.getBoolean("legacyMigrated", false)) {
            val legacy = legacyPrefs(owner)
            target.edit().also { editor ->
                listOf("saved", "history", "searches", "animeServer").forEach { key -> if (!target.contains(key)) legacy.getString(key, null)?.let { editor.putString(key, it) } }
                if (!target.contains("favorites")) editor.putStringSet("favorites", legacy.getStringSet("favorites", emptySet())?.toSet())
                if (!target.contains("liveTeamAlerts")) editor.putBoolean("liveTeamAlerts", legacy.getBoolean("liveTeamAlerts", false))
                if (!target.contains("theme")) editor.putString("theme", prefs.getString("theme", "Dark"))
                if (!target.contains("server")) editor.putString("server", prefs.getString("server", "streamex"))
                editor.putBoolean("legacyMigrated", true)
            }.apply()
        }
        selectedProfile = owner to id
        // The theme composition observes this presentation key; the profile remains its source of truth.
        prefs.edit().putString("theme", target.getString("theme", "Dark")).apply()
    }
    internal fun copyProfileLibrary(owner: String?, sourceID: String, targetID: String) {
        if (sourceID == targetID) return
        val source = profilePrefs(owner, sourceID); val target = profilePrefs(owner, targetID)
        if (target.getBoolean("libraryImported", false)) return
        target.edit().also { editor ->
            listOf("saved", "history", "searches").forEach { key -> if (!target.contains(key)) source.getString(key, null)?.let { editor.putString(key, it) } }
            editor.putBoolean("libraryImported", true)
        }.apply()
    }
    internal fun removeProfile(owner: String?, id: String) { profilePrefs(owner, id).edit().clear().apply() }
    var favoriteGenres: Set<String>
        get() = dataPrefs.getStringSet("favoriteGenres", emptySet())?.toSet().orEmpty()
        set(value) { dataPrefs.edit().putStringSet("favoriteGenres", value.filter { (it.toIntOrNull() ?: 0) > 0 }.toSet()).apply() }
    var profileSetupComplete: Boolean
        get() = dataPrefs.getBoolean("profileSetupComplete", false) || favoriteGenres.isNotEmpty()
        set(value) { dataPrefs.edit().putBoolean("profileSetupComplete", value).apply() }
    var liveTeamAlerts:Boolean
        get()=dataPrefs.getBoolean("liveTeamAlerts",false)
        set(value){dataPrefs.edit().putBoolean("liveTeamAlerts",value).apply()}
    var theme: String
        get() = dataPrefs.getString("theme", "Dark") ?: "Dark"
        set(value) { dataPrefs.edit().putString("theme", value).apply(); prefs.edit().putString("theme", value).apply() }
    var tmdbKey: String
        get() = catalogOverride(currentAccountID).ifEmpty { BuildConfig.TMDB_API_KEY }
        set(value) { cacheCatalogCredential(currentAccountID, value.trim()) }

    internal fun catalogOverride(owner: String?): String =
        legacyPrefs(owner).getString("catalogKeyV1", null) ?: legacyCatalogCredential(owner).orEmpty()

    internal fun cacheCatalogCredential(owner: String?, key: String?) {
        legacyPrefs(owner).edit().putString("catalogKeyV1", key).apply()
    }

    internal fun resolveLegacyCatalogCredential(owner: String?) {
        if (prefs.getBoolean("catalogKeyUpgradeV1", false)) return
        val legacy = prefs.getString("tmdbKey", null)?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_CATALOG_KEY_LENGTH && it != BuildConfig.TMDB_API_KEY.trim() }
        prefs.edit().putBoolean("catalogKeyUpgradeV1", true).apply {
            if (owner != null && legacy != null && !legacyPrefs(owner).contains("catalogKeyV1")) {
                putString("tmdbKey", legacy)
                putString("catalogKeyLegacyOwnerV1", owner)
            } else {
                if (owner == null && legacy != null && !prefs.contains("catalogKeyV1")) putString("catalogKeyV1", legacy)
                remove("tmdbKey")
            }
        }.apply()
    }

    internal fun legacyCatalogCredential(owner: String?): String? =
        if (owner != null && prefs.getString("catalogKeyLegacyOwnerV1", null) == owner) prefs.getString("tmdbKey", null)
        else null

    internal fun discardLegacyCatalogCredential(owner: String) {
        if (prefs.getString("catalogKeyLegacyOwnerV1", null) == owner) {
            prefs.edit().remove("catalogKeyLegacyOwnerV1").remove("tmdbKey").apply()
        }
    }
    var apiBase: String
        get() = prefs.getString("apiBase", BuildConfig.API_BASE_URL).orEmpty()
        set(value) { prefs.edit().putString("apiBase", value.trim().trimEnd('/')).apply() }
    var serverId: String
        get() = dataPrefs.getString("server", "streamex").orEmpty()
        // An explicit Settings choice supersedes a source picked during playback.
        set(value) {
            dataPrefs.edit().putString("server", value).putString("catalogPlayback.provider", value)
                .remove("catalogPlayback.provider.original").remove("catalogPlayback.provider.streamify").apply()
        }
    var sportsServerPreference: String?
        get() = dataPrefs.getString("sportsServer.v1", null)
        set(value) { dataPrefs.edit().putString("sportsServer.v1", value?.take(256)).apply() }
    fun catalogPlaybackPreference(name: String): String? = dataPrefs.getString("catalogPlayback.$name", null)
    fun setCatalogPlaybackPreference(name: String, value: String) { dataPrefs.edit().putString("catalogPlayback.$name", value).apply() }
    fun rememberCatalogPlayback(mode: String, providerKey: String, provider: String) {
        dataPrefs.edit().putString("catalogPlayback.mode", mode).putString("catalogPlayback.provider", provider)
            .putString("catalogPlayback.$providerKey", provider).apply()
    }
    var animeServerId: String
        get() {
            val saved = dataPrefs.getString("animeServer", "anime-anikoto-323-sub").orEmpty()
            return saved.takeIf { id -> animeServers.any { it.id == id } } ?: "anime-anikoto-323-${if (saved.endsWith("-dub")) "dub" else "sub"}"
        }
        set(value) { if (animeServers.any { it.id == value }) dataPrefs.edit().putString("animeServer", value).apply() }
    var searches: List<String>
        get() = array("searches").let { items -> (0 until items.length()).map { items.optString(it) }.filter { it.isNotBlank() } }
        set(value) { dataPrefs.edit().putString("searches", JSONArray(value.take(12)).toString()).apply() }
    val collections: List<Collection> = context.assets.open("collections.json").bufferedReader().use {
        JSONArray(it.readText()).objects().map(Collection::parse)
    }
    var favorites: Set<String>
        get() = dataPrefs.getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
        set(value) { dataPrefs.edit().putStringSet("favorites", value).apply() }
    var saved: List<Media>
        get() = array("saved").objects().mapNotNull { Media.parse(it) }
        set(value) { dataPrefs.edit().putString("saved", JSONArray(value.map { it.json() }).toString()).apply() }
    var history: List<History>
        get() = array("history").objects().mapNotNull {
            val media = it.optJSONObject("media")?.let { item -> Media.parse(item) } ?: return@mapNotNull null
            History(media, it.optInt("season", 1), it.optInt("episode", 1), it.optLong("watchedAt"), it.optDouble("positionSeconds", 0.0), it.optDouble("durationSeconds", 0.0))
        }
        set(value) {
            dataPrefs.edit().putString("history", JSONArray(value.take(200).map {
                JSONObject().put("media", it.media.json()).put("season", it.season).put("episode", it.episode).put("watchedAt", it.watchedAt).put("positionSeconds", it.positionSeconds).put("durationSeconds", it.durationSeconds)
            }).toString()).apply()
        }
    val servers: List<MediaServer> = context.assets.open("media-servers.json").bufferedReader().use {
        JSONArray(it.readText()).objects().map { server ->
            MediaServer(server.getString("id"), server.getString("label"), server.getString("movie"), server.getString("tv"))
        }
    }
    private fun array(key: String) = runCatching { JSONArray(dataPrefs.getString(key, "[]")) }.getOrElse { JSONArray() }
}
