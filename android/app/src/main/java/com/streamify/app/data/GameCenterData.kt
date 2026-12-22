package com.streamify.app.data

import org.json.JSONArray
import org.json.JSONObject

data class GamePlay(val id: String, val period: Int, val clock: String, val text: String,
    val awayScore: String, val homeScore: String, val teamId: String, val scoring: Boolean)
data class GamePlayPeriod(val number: Int, val plays: List<GamePlay>)
data class PlayerStatLine(val id: String, val name: String, val number: String, val position: String,
    val photo: String, val values: List<String>, val didNotPlay: Boolean)
data class PlayerStatGroup(val id: String, val teamId: String, val title: String, val labels: List<String>,
    val descriptions: List<String>, val players: List<PlayerStatLine>)

fun League.periodTitle(period: Int): String {
    if (this == League.MLB) return "Inning $period"
    val regulation = if (this == League.NHL) 3 else if (this == League.NCAAM) 2 else 4
    return if (period > regulation) if (period == regulation + 1) "Overtime" else "Overtime ${period-regulation}"
        else "${if (this == League.NHL) "Period" else if (this == League.NCAAM) "Half" else "Quarter"} $period"
}

internal fun League.scoringPeriodLabel(period: Int): String = when {
    this == League.MLB -> period.toString()
    this == League.NHL && period <= 3 -> "P$period"
    this == League.NHL -> if (period == 4) "OT" else "OT${period - 3}"
    this == League.NCAAM && period <= 2 -> "H$period"
    this == League.NCAAM -> if (period == 3) "OT" else "OT${period - 2}"
    period <= 4 -> "Q$period"
    period == 5 -> "OT"
    else -> "OT${period - 4}"
}

private fun JSONArray?.texts(): List<String> = this?.let { array -> (0 until array.length()).map { i ->
    when (val raw = array.opt(i)) { is String -> raw; is Number -> raw.toString(); else -> "" }
} }.orEmpty()

internal fun parseGamePlays(json: JSONObject): List<GamePlayPeriod> {
    val drives = json.optJSONObject("drives")
    val raw = json.optJSONArray("plays").objects() + drives?.optJSONArray("previous").objects().flatMap { it.optJSONArray("plays").objects() } +
        drives?.optJSONObject("current")?.optJSONArray("plays").objects()
    val seen = mutableSetOf<String>()
    return raw.mapIndexedNotNull { index, item ->
        val period = boundedInt(item.optJSONObject("period")?.opt("number"), 1..50) ?: return@mapIndexedNotNull null
        val text = item.text("text").trim().takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
        val clock = item.optJSONObject("clock")?.text("displayValue").orEmpty()
        val id = item.text("id").ifBlank { "$period:$clock:$text" }
        if (!seen.add(id)) return@mapIndexedNotNull null
        val play = GamePlay(id,period,clock,text,item.text("awayScore"),item.text("homeScore"),
            item.optJSONObject("team")?.text("id").orEmpty(),item.opt("scoringPlay") == true)
        Triple(item.text("sequenceNumber").toDoubleOrNull()?.takeIf { it.isFinite() } ?: index.toDouble(),index,play)
    }.sortedWith(compareBy({it.first},{it.second})).map { it.third }.groupBy { it.period }.toSortedMap()
        .map { (number,plays) -> GamePlayPeriod(number,plays) }
}

internal fun parsePlayerStatistics(json: JSONObject, game: Game): List<PlayerStatGroup> =
    json.optJSONObject("boxscore")?.optJSONArray("players").objects().flatMap { side ->
        val teamId = side.optJSONObject("team")?.text("id").orEmpty()
        if (teamId !in setOf(game.away.id,game.home.id)) return@flatMap emptyList()
        side.optJSONArray("statistics").objects().mapIndexedNotNull { index, table ->
            val labels = (table.optJSONArray("labels") ?: table.optJSONArray("names")).texts()
            if (labels.isEmpty()) return@mapIndexedNotNull null
            val seen = mutableSetOf<String>()
            val players = table.optJSONArray("athletes").objects().mapNotNull { row ->
                val athlete = row.optJSONObject("athlete") ?: return@mapNotNull null
                val id = athlete.text("id"); val name = athlete.text("displayName")
                if (id.isBlank() || name.isBlank() || !seen.add(id)) return@mapNotNull null
                val stats = row.optJSONArray("stats").texts()
                PlayerStatLine(id,name,athlete.text("jersey"),athlete.optJSONObject("position")?.text("abbreviation").orEmpty(),
                    athlete.optJSONObject("headshot")?.text("href").orEmpty(),labels.indices.map { stats.getOrNull(it)?.ifBlank { "—" } ?: "—" },row.opt("didNotPlay") == true)
            }
            if (players.isEmpty()) null else PlayerStatGroup("$teamId:$index",teamId,
                table.text("displayName").ifBlank { table.text("name").replaceFirstChar(Char::uppercaseChar) },
                labels,table.optJSONArray("descriptions").texts(),players)
        }
    }
