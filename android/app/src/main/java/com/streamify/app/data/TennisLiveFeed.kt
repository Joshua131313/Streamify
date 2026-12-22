package com.streamify.app.data

import org.jsoup.Jsoup
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.time.Instant
import kotlin.math.abs

/** Public scoreboard state, never live inferred from the scheduled time. */
internal object TennisLiveFeed {
    fun runtime(html: String): JSONObject {
        if (html.toByteArray().size > 4 * 1024 * 1024) throw IOException("Tennis response was too large.")
        val body = Jsoup.parse(html).select("script").firstOrNull { it.data().trimStart().startsWith("window.TENNISLIVE_RUNTIME") }
            ?.data() ?: throw IOException("Tennis scoreboard is unavailable.")
        return JSONObject(body.substring(body.indexOf('{'), body.lastIndexOf('}') + 1))
    }

    fun parse(html: String): List<Game> {
        val raw = runtime(html)
        if (raw.optJSONArray("homepageTournaments") == null) throw IOException("Tennis scoreboard is unavailable.")
        return raw.optJSONArray("homepageTournaments").objects().flatMap { group ->
            val tour = group.text("tour")
            val path = group.text("url")
            if (tour !in setOf("atp", "wta") || group.opt("junior") == true ||
                !path.matches(Regex("/(atp-men|wta-women)/[a-z0-9-]+-[0-9]{4}/")) ||
                Regex("\\b[MW][0-9]{2,3}\\b|junior", RegexOption.IGNORE_CASE).containsMatchIn(group.text("name"))) emptyList()
            else group.optJSONArray("matches").objects().mapNotNull { match ->
                val players = match.optJSONArray("players").objects()
                val state = mapOf("live" to "in", "finished" to "post", "scheduled" to "pre", "upcoming" to "pre")[match.text("state")] ?: return@mapNotNull null
                if (players.size != 2) return@mapNotNull null
                val stamp = (match.opt("startTimestamp") as? Number)?.toLong()?.takeIf { it > 0 } ?: return@mapNotNull null
                val url = historyURL(match.text("url")) ?: return@mapNotNull null
                val a = player(players[0], tour) ?: return@mapNotNull null
                val b = player(players[1], tour) ?: return@mapNotNull null
                val tournament = group.text("tournamentId").takeIf { it.matches(Regex("[0-9]{1,18}")) } ?: return@mapNotNull null
                if (a.id == b.id) return@mapNotNull null
                val server = (match.opt("server") as? Number)?.toInt()
                val winner = match.text("winnerId")
                val playerIds = players.map { it.text("id") }
                val draw = match.text("favoriteKey").split(':').takeIf { parts ->
                    parts.size == 7 && parts.take(3) == listOf("m1", tour, tournament) &&
                        parts.slice(3..4).all { it.matches(Regex("[0-9]{1,8}")) } &&
                        parts.takeLast(2).sorted() == playerIds.sorted()
                }?.slice(3..4)?.joinToString("-")
                val occurrence = "$tour:$tournament:${playerIds.sorted().joinToString("-")}:${draw ?: "time-$stamp"}"
                val info = TennisMatchInfo(if (tour == "wta") TennisTour.WTA else if (path.contains("challenger") || group.optInt("rank") == 1) TennisTour.CHALLENGER else TennisTour.ATP,
                    "tl-$tour-$tournament", group.text("name").replace(Regex("^(ATP|WTA) "), ""),
                    round = tennisRoundName(group.text("stageCode")),
                    discipline = if (match.opt("doubles") == true) "Doubles" else "Singles",
                    awaySets = sets(players[0]), homeSets = sets(players[1]),
                    awayPoints = if (state == "in") tennisPoint(match.optJSONArray("points")?.opt(0)) else "",
                    homePoints = if (state == "in") tennisPoint(match.optJSONArray("points")?.opt(1)) else "",
                    serverId = if (state == "in") when (server) { 0 -> a.id; 1 -> b.id; else -> null } else null,
                    winnerId = if (state == "post") when (winner) { players[0].text("id") -> a.id; players[1].text("id") -> b.id; else -> null } else null,
                    historyURL = url, sourceOccurrence = occurrence)
                Game("tennislive-$tour-$tournament-${players[0].text("id")}-${players[1].text("id")}", League.TENNIS,
                    Instant.ofEpochSecond(stamp).toString(), state, if (state == "post") "Final" else if (state == "in") match.text("setLabel") else "Scheduled",
                    b, a, "", "", url, tennis = info)
            }
        }
    }

    fun merge(scheduled: List<Game>, live: List<Game>): List<Game> {
        val primary = mergeSportsSnapshots(scheduled)
        val challengers = primary.filter { it.id.startsWith("challenger-") }
        var groups = primary.filterNot { it.id.startsWith("challenger-") }.map { listOf(it) }
        // Match one row on each side before applying scores. A rematch or an
        // ambiguous name cannot consume multiple identities from either feed.
        for (feed in listOf(challengers, consolidateLiveOccurrences(live))) {
            val matches = feed.map { snapshot ->
                groups.indices.filter { index -> groups[index].all { sameMatch(it, snapshot) } }
            }
            val targetCounts = matches.flatten().groupingBy { it }.eachCount()
            val matched = mutableMapOf<Int, Game>()
            val unmatched = mutableListOf<List<Game>>()
            feed.forEachIndexed { index, snapshot ->
                val target = matches[index].singleOrNull()
                if (target != null && targetCounts[target] == 1) matched[target] = snapshot
                else unmatched += listOf(snapshot)
            }
            groups = groups.mapIndexed { index, group -> group + listOfNotNull(matched[index]) } + unmatched
        }
        return groups.map { it.reduce(::mergeMatch) }
    }

    private fun consolidateLiveOccurrences(live: List<Game>): List<Game> =
        live.groupBy { it.tennis?.sourceOccurrence ?: it.id }.values.map { copies ->
            val original = copies.first()
            val highestRank = copies.maxOf(::stateRank)
            val freshest = copies.last { stateRank(it) == highestRank }
            if (freshest === original) original else mergeMatch(original, freshest)
        }.groupBy { it.id }.values.flatMap { sameId ->
            sameId.sortedWith(compareBy<Game> { it.date }.thenBy { it.tennis?.sourceOccurrence })
                .mapIndexed { index, game ->
                    val suffix = game.tennis?.sourceOccurrence?.substringAfterLast(':')
                    if (index == 0 || suffix == null) game else game.copy(id = "${game.id}-$suffix")
                }
        }

    private fun stateRank(game: Game) = when (game.state) { "post" -> 2; "in" -> 1; else -> 0 }

    private fun mergeMatch(base: Game, snapshot: Game): Game {
        val previous = base.tennis ?: return base
        val fresh = snapshot.tennis ?: return base
        val aligned = playerOrder(base, snapshot) ?: return base
        val history = fresh.historyURL ?: previous.historyURL
        val occurrence = fresh.sourceOccurrence ?: previous.sourceOccurrence
        if (stateRank(base) > stateRank(snapshot) || snapshot.state == "pre" || base.status.isUnplayedResult())
            return base.copy(tennis = previous.copy(historyURL = history, sourceOccurrence = occurrence))
        val away = if (aligned) snapshot.away else snapshot.home
        val home = if (aligned) snapshot.home else snapshot.away
        fun original(id: String?) = when (id) { away.id -> base.away.id; home.id -> base.home.id; else -> null }
        val awaySets = if (aligned) fresh.awaySets else fresh.homeSets
        val homeSets = if (aligned) fresh.homeSets else fresh.awaySets
        return base.copy(state = snapshot.state, status = snapshot.status.ifBlank { base.status },
            endedAt = snapshot.endedAt ?: base.endedAt,
            away = base.away.copy(score = away.score.ifBlank { base.away.score }),
            home = base.home.copy(score = home.score.ifBlank { base.home.score }),
            tennis = previous.copy(awaySets = awaySets.ifEmpty { previous.awaySets }, homeSets = homeSets.ifEmpty { previous.homeSets },
                awayPoints = if (!snapshot.live) "" else if (aligned) fresh.awayPoints else fresh.homePoints,
                homePoints = if (!snapshot.live) "" else if (aligned) fresh.homePoints else fresh.awayPoints,
                serverId = if (snapshot.live) original(fresh.serverId) else null,
                winnerId = if (snapshot.state == "post") original(fresh.winnerId) ?: previous.winnerId else null,
                historyURL = history, sourceOccurrence = occurrence))
    }

    fun sameMatch(a: Game, b: Game): Boolean {
        val x = a.tennis ?: return false
        val y = b.tennis ?: return false
        val ad = parseTimestamp(a.date) ?: return false
        val bd = parseTimestamp(b.date) ?: return false
        if (x.isDoubles != y.isDoubles || (x.tour == TennisTour.WTA) != (y.tour == TennisTour.WTA)) return false
        val gap = abs(ad.epochSecond - bd.epochSecond)
        if (gap > 90 * 60 || playerOrder(a, b) == null) return false
        val ar = tennisRoundName(x.round)
        val br = tennisRoundName(y.round)
        if (ar.isNotEmpty() && br.isNotEmpty() && ar != br) return false
        if (tournamentMatches(a, b)) return true
        val year = tournamentYear(a) ?: return false
        if (gap > 30 * 60 || !x.timeKnown || !y.timeKnown || x.tour != y.tour || year != tournamentYear(b)) return false
        if (x.tour == TennisTour.WTA && isWtaFinals(a) && isWtaFinals(b)) return true
        return ar.isNotEmpty() && ar == br && (sameVenue(a, b) || sameVenue(b, a))
    }

    private fun playerOrder(a: Game, b: Game): Boolean? {
        val aligned = samePlayer(a.away.name, b.away.name) && samePlayer(a.home.name, b.home.name)
        val reversed = samePlayer(a.away.name, b.home.name) && samePlayer(a.home.name, b.away.name)
        return aligned.takeIf { aligned != reversed }
    }

    fun samePlayer(a: String, b: String): Boolean {
        val pairA = a.split('/', '&')
        val pairB = b.split('/', '&')
        if (pairA.size != 1 || pairB.size != 1) {
            return pairA.size == 2 && pairB.size == 2 &&
                ((sameSinglesPlayer(pairA[0], pairB[0]) && sameSinglesPlayer(pairA[1], pairB[1])) ||
                    (sameSinglesPlayer(pairA[0], pairB[1]) && sameSinglesPlayer(pairA[1], pairB[0])))
        }
        return sameSinglesPlayer(a, b)
    }

    private fun sameSinglesPlayer(a: String, b: String): Boolean {
        val x = words(a)
        val y = words(b)
        // Feeds can omit middle given names, but full given name and surname
        // must still agree. Do not shorten doubles pairs or conflicting middles.
        if (minOf(x.size, y.size) == 2 && maxOf(x.size, y.size) > 2 &&
            x.first() == y.first() && x.last() == y.last() && x.first().length > 1 && x.last().length > 1) return true
        fun abbreviated(s: List<String>, full: List<String>) = s.size >= 2 && full.size >= 2 && s.drop(1).all { it.length == 1 } && s[0] == full.last() && s[1].first() == full.first().first()
        return x.isNotEmpty() && (x == y || abbreviated(x, y) || abbreviated(y, x))
    }
    fun historyURL(value: String): String? {
        val path = value.removePrefix("https://www.tennislive.net")
        return path.takeIf { it.matches(Regex("/(atp|wta)/match/[A-Za-z0-9-]+-VS-[A-Za-z0-9-]+/[a-z0-9-]+-[0-9]{4}/")) }?.let { "https://www.tennislive.net$it" }
    }

    fun history(html: String, game: Game): List<TennisHistorySet> {
        val raw = runtime(html)
        val names = raw.optJSONArray("matchDetailPlayerNames")?.let { (0 until it.length()).map(it::optString) }.orEmpty()
        val date = parseTimestamp(game.date) ?: throw IOException("Unknown match time.")
        if (names.size != 2 || !((samePlayer(names[0], game.away.name) && samePlayer(names[1], game.home.name)) ||
                (samePlayer(names[1], game.away.name) && samePlayer(names[0], game.home.name))) ||
            abs(date.epochSecond - raw.optLong("matchDetailReferenceTimestamp")) >= 36 * 3600) throw IOException("Point history did not match this game.")
        val reversed = !samePlayer(names[0], game.away.name)
        fun orient(score: String) = score.split('–').let { if (reversed && it.size == 2) it.reversed().joinToString("–") else score }
        return Jsoup.parse(html).select("section[data-set-panel]").mapNotNull { panel ->
            val set = panel.attr("data-set-panel").toIntOrNull()?.takeIf { it in 1..5 } ?: return@mapNotNull null
            val games = panel.select(".tl-progress-game").mapIndexed { index, row ->
                val server = row.selectFirst("[data-progress-server-ball]")?.attr("data-player-index")?.toIntOrNull()?.takeIf { it in 0..1 }?.let(names::get)
                val score = row.selectFirst("strong")?.text().orEmpty().replace('-', '–')
                val points = row.selectFirst("div.text-xs")?.text().orEmpty().let { summary ->
                    Regex("(?<![0-9A-Za-z])([0-9]{1,2}|A)-(0|15|30|40|A|[0-9]{1,2})(?![0-9A-Za-z])").findAll(summary).map { orient("${it.groupValues[1]}–${it.groupValues[2]}") }.toList()
                }
                TennisHistoryGame(index + 1, orient(score), server, row.selectFirst("[data-progress-outcome]")?.text()?.removeSuffix(" wins the game"), row.text().contains("Serve lost"), points)
            }
            games.takeIf { it.isNotEmpty() }?.let { TennisHistorySet(set, it) }
        }
    }

    fun pointWinner(previous: String, current: String): Int? {
        val a = previous.split('–'); val b = current.split('–')
        if (a.size != 2 || b.size != 2) return null
        if (a == listOf("A", "40") && b == listOf("40", "40")) return 1
        if (a == listOf("40", "A") && b == listOf("40", "40")) return 0
        return (0..1).firstOrNull { i -> a[1-i] == b[1-i] && ("${a[i]}:${b[i]}" in setOf("0:15", "15:30", "30:40", "40:A") ||
            (a[i].toIntOrNull()?.let { old -> b[i].toIntOrNull() == old + 1 } == true)) }
    }
    private fun words(value: String) = Normalizer.normalize(value.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").split(Regex("[^a-z0-9]+")).filter(String::isNotEmpty)
    private fun tournament(value: String) = words(value).filter { it !in setOf("atp", "wta", "challenger", "open", "tennis", "125") && (it.toIntOrNull() ?: 0) !in 1900..2100 }.distinct().joinToString("")
    private fun tournamentSlug(game: Game): String? = game.tennis?.historyURL?.let(::historyURL)
        ?.trimEnd('/')?.substringAfterLast('/')

    private fun tournamentYear(game: Game): Int? = (tournamentSlug(game) ?: game.tennis?.tournamentId.orEmpty())
        .substringAfterLast('-').toIntOrNull()?.takeIf { it in 1900..2100 }

    private fun isWtaFinals(game: Game): Boolean =
        words(game.tennis?.tournamentName.orEmpty()).windowed(2).any { it == listOf("wta", "finals") } ||
            tournamentSlug(game)?.startsWith("wta-finals-") == true

    private fun sameVenue(espn: Game, snapshot: Game): Boolean {
        if (!espn.id.startsWith("espn-") || !snapshot.id.startsWith("tennislive-")) return false
        val city = words(espn.venue.substringBefore(',').substringBefore('·'))
        if (city.isEmpty() || city.joinToString("").length < 4) return false
        val route = tournamentSlug(snapshot) ?: return false
        return words(route.substringBeforeLast('-')).takeLast(city.size) == city
    }

    private fun tournamentMatches(a: Game, b: Game): Boolean {
        fun aliases(game: Game) = listOf(game.tennis?.tournamentName.orEmpty(), tournamentSlug(game).orEmpty())
            .map(::tournament).filter(String::isNotEmpty)
        return aliases(a).any { x -> aliases(b).any { y -> x == y || (minOf(x.length, y.length) >= 6 && (x.startsWith(y) || y.startsWith(x))) } }
    }
    private fun player(raw: JSONObject, tour: String): Team? {
        val id = raw.text("id").takeIf { it.matches(Regex("[0-9]{1,18}")) } ?: return null
        val name = raw.text("name").takeIf(String::isNotBlank) ?: return null
        return Team("tl-$tour-$id", name, name, "", raw.text("setsWon"), raw.text("seed").toIntOrNull()?.let { "Seed $it" }.orEmpty(), streamNames = listOf(name))
    }
    private fun sets(raw: JSONObject): List<String> = raw.optJSONArray("sets")?.let { list -> (0 until minOf(5, list.length())).map { i ->
        val value = list.opt(i); val number = value as? Number ?: (value as? JSONObject)?.opt("score") as? Number
        number?.toInt()?.takeIf { it in 0..99 }?.toString() ?: "—"
    } }.orEmpty()
}

internal fun tennisPoint(value: Any?): String = when (value) {
    is Number -> value.toDouble().takeIf { it in 0.0..99.0 && it == it.toInt().toDouble() }?.toInt()?.toString().orEmpty()
    is String -> value.trim().uppercase(java.util.Locale.ROOT).let { point ->
        when {
            point in setOf("A", "AD", "ADV") -> "A"
            point.matches(Regex("0|[1-9][0-9]?")) -> point
            else -> ""
        }
    }
    else -> ""
}

private fun tennisRoundName(value: String): String {
    val round = value.trim().lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ")
    return when (round) {
        "group stage", "round robin" -> "Group Stage"
        "quarterfinal", "quarterfinals", "quarter final", "quarter finals", "round of 8" -> "Quarterfinal"
        "semifinal", "semifinals", "semi final", "semi finals", "round of 4" -> "Semifinal"
        "final", "finals" -> "Final"
        "", "match" -> ""
        else -> round.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
    }
}

internal suspend fun loadTennisHistory(game: Game): List<TennisHistorySet> {
    val url = game.tennis?.historyURL?.let(TennisLiveFeed::historyURL) ?: return emptyList()
    return TennisLiveFeed.history(requestSportsSource(url, maxBytes = 4 * 1024 * 1024), game)
}
