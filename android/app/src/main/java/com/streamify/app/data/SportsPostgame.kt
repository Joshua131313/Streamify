package com.streamify.app.data

import org.json.JSONObject
import java.time.Instant

private const val postgameSeconds = 30 * 60L
private val unfinishedStatus = Regex("(?i)abandon|cancel|postpon|suspend|forfeit|walk.?over|retir|no.?contest|not.?played")
private val completedStatus = Regex("(?i)^STATUS_(?:FINAL|FULL_TIME)(?:_|$)|^final\\b")
private val terminalPlay = Regex("(?i)^(?:end (?:of (?:the )?)?(?:game|match)|(?:game|match) (?:over|end))\\W*$")

internal fun String.isUnplayedResult(): Boolean = unfinishedStatus.containsMatchIn(this)

internal fun sportsResultDetail(type: JSONObject?): String {
    val detail = type?.text("shortDetail").orEmpty().ifBlank { type?.text("description").orEmpty() }
    val code = type?.text("name").orEmpty()
    if (detail.isUnplayedResult()) return detail
    val reason = sequenceOf(type?.text("description"), type?.text("detail"), code).filterNotNull()
        .firstOrNull { it.isUnplayedResult() } ?: return detail
    return if (reason == code) reason.removePrefix("STATUS_").replace('_', ' ').lowercase().replaceFirstChar(Char::uppercaseChar) else reason
}

private fun Game.completedAt(now: Instant): Instant? {
    if (state != "post" || status.isUnplayedResult()) return null
    val start = parseTimestamp(date) ?: return null
    return endedAt?.let(::parseTimestamp)?.takeIf { it > start && it <= now }
}

internal fun Game.postgameWatchUntil(now: Instant): Instant? = completedAt(now)?.plusSeconds(postgameSeconds)
    ?.takeIf { it > now }

internal fun Game.withCompetitionEnd(competition: JSONObject, status: JSONObject?, now: Instant = Instant.now()): Game {
    val type = status?.optJSONObject("type") ?: return this
    if (state != "post" || this.status.isUnplayedResult() ||
        (type.opt("completed") != true && !completedStatus.containsMatchIn(type.text("name")) && !completedStatus.containsMatchIn(this.status)))
        return copy(endedAt = null)
    val end = sequenceOf(competition.text("endedAt"), competition.text("endDate"), status.text("endedAt"), endedAt)
        .filterNotNull().firstNotNullOfOrNull { value -> copy(endedAt = value).completedAt(now) }
    return copy(endedAt = end?.toString())
}

/** Only an existing summary may contribute a terminal play's real-world time. */
internal fun Game.withSummaryEnd(summary: JSONObject, now: Instant): Game {
    if (state != "post" || status.isUnplayedResult() || completedAt(now) != null) return this
    val plays = summary.optJSONArray("plays").objects() +
        summary.optJSONObject("drives")?.optJSONArray("previous").objects().flatMap { it.optJSONArray("plays").objects() }
    val end = plays.asSequence().filter { play ->
        sequenceOf(play.text("text"), play.text("shortText"), play.optJSONObject("type")?.text("text").orEmpty())
            .any { terminalPlay.matches(it.trim()) }
    }.mapNotNull { play ->
        val timestamp = play.text("wallclock").ifBlank { play.text("wallClock") }
        copy(endedAt = timestamp).completedAt(now)
    }.maxOrNull() ?: summary.optJSONObject("meta")?.takeIf { it.text("gameState") == "post" }
        ?.let { copy(endedAt = it.text("lastPlayWallClock")).completedAt(now) }
    return if (end == null) this else copy(endedAt = end.toString())
}

private data class SportsFixture(val key: String, val start: Instant)
private fun Game.fixture() = parseTimestamp(date)?.let { SportsFixture(key, it) }

/** A completed fixture cannot get a new window by being refreshed or opened again. */
internal class SportsFinishObserver {
    private data class Observation(val lastLive: Instant?, val final: Game? = null)
    private val recent = LinkedHashMap<SportsFixture, Observation>()

    @Synchronized
    fun observe(game: Game, now: Instant): Game {
        val fixture = game.fixture() ?: return game
        if (fixture.start > now || fixture.start < now.minusSeconds(86_400)) return game
        val previous = recent[fixture]
        val result = when {
            game.live -> {
                previous?.final?.let { return it }
                remember(fixture, Observation(maxOf(now, previous?.lastLive ?: now)))
                game
            }
            game.state == "post" -> {
                val time = if (game.status.isUnplayedResult()) null else game.completedAt(now)
                    ?: previous?.final?.completedAt(now)
                    ?: previous?.lastLive?.takeIf { previous.final == null && it <= now && it >= now.minusSeconds(600) }?.let { now }
                val final = game.copy(endedAt = time?.toString())
                remember(fixture, Observation(null, final))
                final
            }
            else -> previous?.final ?: game
        }
        return result
    }

    @Synchronized
    fun latest(game: Game): Game = recent[game.fixture()]?.final ?: game

    private fun remember(fixture: SportsFixture, observation: Observation) {
        recent.remove(fixture)
        recent[fixture] = observation
        while (recent.size > 1536) recent.remove(recent.keys.first())
    }
}

internal val sportsFinishObserver = SportsFinishObserver()
internal val recentSportsSources = RecentSportsSources()

internal fun List<Game>.observeSportsFinishes(now: Instant): List<Game> =
    mergeSportsSnapshots(this).map { sportsFinishObserver.observe(it, now) }

/** Reuse already resolved provider URLs if the event leaves the provider schedule during postgame. */
internal class RecentSportsSources {
    private data class Snapshot(val fetched: Instant, val streams: List<Stream>)
    private val sources = LinkedHashMap<SportsFixture, Snapshot>()

    @Synchronized
    fun remember(game: Game, streams: List<Stream>, now: Instant) {
        val fixture = game.fixture() ?: return
        if (streams.isEmpty()) return
        sources.remove(fixture)
        sources[fixture] = Snapshot(now, streams)
        while (sources.size > 48) sources.remove(sources.keys.first())
    }

    @Synchronized
    fun postgame(game: Game, now: Instant): List<Stream> {
        if (game.postgameWatchUntil(now) == null) return emptyList()
        return sources[game.fixture()]?.takeIf { it.fetched <= now && it.fetched >= now.minusSeconds(43_200) }
            ?.streams.orEmpty()
    }
}
