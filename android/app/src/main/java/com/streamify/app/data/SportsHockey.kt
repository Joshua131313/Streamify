package com.streamify.app.data

import org.json.JSONObject
import java.time.Instant

data class HockeySituation(val awaySkaters:Int,val homeSkaters:Int,val powerPlayTeamId:String?,
    val emptyNetTeamIds:Set<String>,val strengthTime:String?,val observedAt:Long):java.io.Serializable

private fun normalizeHockey(value:String):String=when(value.uppercase()) {
    "LA"->"LAK";"NJ"->"NJD";"SJ"->"SJS";"TB"->"TBL";"MON"->"MTL";"UTAH"->"UTA";else->value.uppercase()
}
internal fun matchesHockey(raw:JSONObject,game:Game):Boolean {
    val start=parseTimestamp(raw.text("startTimeUTC"))?:return false
    val date=parseTimestamp(game.date)?:return false
    return game.league==League.NHL && game.away.abbreviation.isNotBlank() && game.home.abbreviation.isNotBlank() &&
        normalizeHockey(raw.optJSONObject("awayTeam")?.text("abbrev").orEmpty())==normalizeHockey(game.away.abbreviation) &&
        normalizeHockey(raw.optJSONObject("homeTeam")?.text("abbrev").orEmpty())==normalizeHockey(game.home.abbreviation) &&
        kotlin.math.abs(start.epochSecond-date.epochSecond)<6*3600 && raw.text("gameState") in setOf("LIVE","CRIT")
}
internal fun parseHockeySituation(raw:JSONObject,game:Game,now:Instant):HockeySituation? {
    if(!game.live || !matchesHockey(raw,game))return null
    val situation=raw.optJSONObject("situation")
    val away=situation?.optJSONObject("awayTeam");val home=situation?.optJSONObject("homeTeam")
    val code=raw.text("situationCode").takeIf {it.length==4&&it.all {c->c in '0'..'9'}}
    val awaySkaters=boundedInt(away?.opt("strength"),3..6)?:code?.get(1)?.digitToInt()?.takeIf {it in 3..6}?:return null
    val homeSkaters=boundedInt(home?.opt("strength"),3..6)?:code?.get(2)?.digitToInt()?.takeIf {it in 3..6}?:return null
    fun tags(side:JSONObject?):Set<String> {
        val a=side?.optJSONArray("situationDescriptions")?:return emptySet()
        return (0 until a.length()).map {a.optString(it).uppercase()}.toSet()
    }
    val awayTags=tags(away);val homeTags=tags(home)
    val empty=buildSet {if("EN" in awayTags || code?.get(0)=='0')add(game.away.id);if("EN" in homeTags || code?.get(3)=='0')add(game.home.id)}
    val pp=listOf(game.away.id to awayTags,game.home.id to homeTags).filter {"PP" in it.second}.singleOrNull()?.first
    return HockeySituation(awaySkaters,homeSkaters,pp,empty,situation?.text("timeRemaining")?.takeIf {it.matches(Regex("[0-9]{1,2}:[0-5][0-9]"))},now.toEpochMilli())
}
val Game.hockeySummary:String? get() {
    if(!live || league!=League.NHL)return null
    val h=liveSituation?.hockey?:return null
    val pp=listOf(away,home).firstOrNull {it.id==h.powerPlayTeamId}
    val empty=listOf(away,home).filter {it.id in h.emptyNetTeamIds}
    if(pp==null&&empty.isEmpty()&&h.awaySkaters==5&&h.homeSkaters==5)return null
    val first=if(pp?.id==home.id)h.homeSkaters else h.awaySkaters
    val second=if(pp?.id==home.id)h.awaySkaters else h.homeSkaters
    return (listOf("$first on $second") + listOfNotNull(pp?.let {"${it.abbreviation} PP"}) + empty.map {"${it.abbreviation} EN"} +
        listOfNotNull(h.strengthTime?.takeIf {pp!=null})).joinToString(" ")
}
