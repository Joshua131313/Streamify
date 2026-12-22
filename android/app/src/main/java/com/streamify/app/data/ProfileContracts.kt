package com.streamify.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ProfileAvatar(val key: String, val title: String) {
    CRIMSON("crimson", "Crimson"), OCEAN("ocean", "Dragon"), FOREST("forest", "Panda"),
    VIOLET("violet", "Astronaut"), GOLD("gold", "Fox"), SLATE("slate", "Robot");
    companion object { fun parse(key: String) = entries.firstOrNull { it.key == key } ?: error("Unknown profile avatar.") }
}
data class AppProfile(val id: String = UUID.randomUUID().toString(), val name: String, val avatar: ProfileAvatar = ProfileAvatar.CRIMSON) {
    fun validated(): AppProfile {
        require(id.length == 36 && UUID.fromString(id).toString().equals(id, ignoreCase = true)) { "Invalid profile identifier." }
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.codePointCount(0, clean.length) <= 24 && clean.none { it.isISOControl() }) { "Use a profile name between 1 and 24 characters." }
        return copy(id = UUID.fromString(id).toString(), name = clean)
    }
    fun json() = JSONObject().put("id", id).put("name", name).put("avatar", avatar.key)
    companion object {
        fun parse(value: JSONObject) = AppProfile(value.getString("id"), value.getString("name"), ProfileAvatar.parse(value.getString("avatar"))).validated()
    }
}
data class ProfileCloudEntry(val profile: AppProfile, val appearance: String = "Dark", val serverID: String = "streamex",
    val favoriteGenres: List<Int> = emptyList(), val followedTeams: List<String> = emptyList()) {
    fun validated(): ProfileCloudEntry {
        require(appearance in listOf("Dark", "Light", "System") && serverID.isNotEmpty() && serverID.length <= 80)
        require(favoriteGenres.size <= 100 && favoriteGenres.all { it > 0 })
        require(followedTeams.size <= 500 && followedTeams.all { it.isNotEmpty() && it.length <= 160 })
        return copy(profile = profile.validated())
    }
    fun json() = JSONObject().put("profile", profile.json()).put("appearance", appearance).put("serverID", serverID)
        .put("favoriteGenres", JSONArray(favoriteGenres)).put("followedTeams", JSONArray(followedTeams))
}
/** Wire format is shared with iOS users/{uid}/profileSettings/native-v1. */
data class ProfileCloudPayload(val profiles: List<ProfileCloudEntry>) {
    fun validated(): ProfileCloudPayload {
        require(profiles.size in 1..5)
        val valid = profiles.map { it.validated() }
        require(valid.map { it.profile.id }.toSet().size == valid.size)
        return copy(profiles = valid)
    }
    fun encode(): String = JSONObject().put("profiles", JSONArray(validated().profiles.map { it.json() })).toString().also {
        require(it.toByteArray(Charsets.UTF_8).size <= 65_536)
    }
    companion object {
        fun decode(raw: String): ProfileCloudPayload {
            require(raw.toByteArray(Charsets.UTF_8).size <= 65_536)
            val array = JSONObject(raw).getJSONArray("profiles")
            return ProfileCloudPayload((0 until array.length()).map { index ->
                val entry = array.getJSONObject(index)
                val genres = entry.getJSONArray("favoriteGenres")
                val teams = entry.getJSONArray("followedTeams")
                ProfileCloudEntry(AppProfile.parse(entry.getJSONObject("profile")), entry.getString("appearance"), entry.getString("serverID"),
                    (0 until genres.length()).map { (genres.get(it) as? Number)?.let { number ->
                        number.toInt().also { require(it.toDouble() == number.toDouble()) }
                    } ?: error("Invalid genre identifier.") }, (0 until teams.length()).map { teams.get(it) as? String ?: error("Invalid team identifier.") })
            }).validated()
        }
    }
}
data class ProfileCloudDocument(val revision: Long, val payload: ProfileCloudPayload, val createdNew: Boolean = false) {
    companion object {
        fun decode(fields: Map<String, Any>): ProfileCloudDocument {
            require((fields["schemaVersion"] as? Number)?.toDouble() == 1.0)
            val number = fields["revision"] as? Number ?: error("Missing profile revision.")
            val revision = number.toLong()
            require(number.toDouble().isFinite() && revision.toDouble() == number.toDouble())
            require(revision in 1 until Long.MAX_VALUE)
            return ProfileCloudDocument(revision, ProfileCloudPayload.decode(fields["payload"] as? String ?: error("Missing profile data.")))
        }
    }
}
