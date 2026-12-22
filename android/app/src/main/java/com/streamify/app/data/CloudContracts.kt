package com.streamify.app.data

import java.util.Locale

data class CloudMediaRef(val id: Int, val type: MediaType) {
    val key get() = "${type.path}:$id"
    val documentId get() = "${type.path}-$id"
    companion object {
        fun parse(data: Map<String, Any?>): CloudMediaRef? {
            val id = (data["mediaId"] as? Number)?.toInt()?.takeIf { it > 0 } ?: return null
            val type = MediaType.entries.firstOrNull { it.path == data["mediaType"] } ?: return null
            return CloudMediaRef(id, type)
        }
    }
}

fun webTeamAbbreviation(league: League, abbreviation: String): String {
    val value = abbreviation.uppercase(Locale.ROOT)
    return when (league) {
        League.NHL -> mapOf("LAK" to "LA", "NJD" to "NJ", "SJS" to "SJ", "TBL" to "TB", "UTAH" to "UTA")[value] ?: value
        League.MLB -> mapOf("CWS" to "CHW", "WSN" to "WSH", "OAK" to "ATH")[value] ?: value
        League.NBA -> mapOf("NYK" to "NY", "GSW" to "GS", "SAS" to "SA", "NOP" to "NO", "UTA" to "UTAH")[value] ?: value
        else -> value
    }
}
fun teamCloudKey(league: League, abbreviation: String): String {
    val value = webTeamAbbreviation(league, abbreviation)
    return "${league.name}:${if (league == League.TENNIS) encode(value) else value}"
}
fun chatRoomId(game: Game): String {
    if (game.league.isCollegeBasketball) {
        require(game.id.matches(Regex("[0-9]{1,32}"))) { "Invalid college basketball game identity" }
        return "${game.league.name}-${game.id}"
    }
    if (game.league == League.TENNIS) {
        require(game.id.matches(Regex("(?:espn-(?:atp|wta)-|challenger-)[0-9]{1,18}"))) { "Invalid tennis match identity" }
        return "TENNIS-${game.id.uppercase(Locale.ROOT)}"
    }
    return "${webTeamAbbreviation(game.league, game.away.abbreviation)}-${webTeamAbbreviation(game.league, game.home.abbreviation)}"
}
