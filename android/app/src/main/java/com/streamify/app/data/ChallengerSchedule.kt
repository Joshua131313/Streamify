package com.streamify.app.data

import org.jsoup.Jsoup
import java.io.IOException
import java.net.URI
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

internal fun challengerScheduleURL(day: LocalDate) = "https://www.tennisexplorer.com/matches/?type=all&year=${day.year}&month=${day.monthValue}&day=${day.dayOfMonth}"

/** Read only published match rows; odds, sponsored rows and navigation are ignored. */
internal fun parseChallengerSchedule(html: String): List<Game> {
    val document = Jsoup.parse(html, "https://www.tennisexplorer.com/")
    val offsetHours = Regex("GMT\\s*([+-]\\d{1,2})", RegexOption.IGNORE_CASE)
        .find(document.selectFirst("span.timezone")?.text().orEmpty())?.groupValues?.get(1)?.toIntOrNull()
        ?.takeIf { it in -12..14 } ?: throw IOException("The Challenger feed did not include its time zone.")
    val offset = ZoneOffset.ofHours(offsetHours)
    val result = mutableListOf<Game>()
    val datePattern = Regex("(\\d{1,2})\\.\\s*(\\d{1,2})\\.\\s*(\\d{4})")
    val boxes = document.select("div.box.tbl")
    if (boxes.isEmpty()) throw IOException("The Challenger schedule is unavailable.")
    for (box in boxes) {
        val dateParts = datePattern.find(box.selectFirst("ul.tabs li.set span.tab")?.text().orEmpty())?.groupValues ?: continue
        val day = runCatching { LocalDate.of(dateParts[3].toInt(), dateParts[2].toInt(), dateParts[1].toInt()) }.getOrNull() ?: continue
        val table = box.selectFirst("table.result") ?: continue
        var tournamentId: String? = null
        var tournamentName = ""
        var discipline = "Singles"
        val rows = table.select("tr")
        for (row in rows) {
            if (row.hasClass("head")) {
                val anchor = row.selectFirst("td.t-name a[href]")
                val uri = anchor?.absUrl("href")?.let { runCatching { URI(it) }.getOrNull() }
                val path = uri?.path.orEmpty()
                tournamentId = path.takeIf { uri?.host == "www.tennisexplorer.com" && it.matches(Regex("/[a-z0-9-]+-challenger/\\d{4}/atp-men/")) }
                tournamentName = anchor?.text().orEmpty().trim()
                discipline = if (row.hasClass("men4") || uri?.query?.split('&')?.contains("type=double") == true) "Doubles" else "Singles"
                continue
            }
            val tournament = tournamentId ?: continue
            val rowId = row.id().takeIf { it.matches(Regex("r[0-9]+")) } ?: continue
            val partner = row.nextElementSibling()?.takeIf { it.tagName() == "tr" && it.id() == "${rowId}b" } ?: continue
            val matchLink = row.select("a[href]").firstOrNull { it.attr("href").matches(Regex("/match-detail/\\?id=[0-9]{1,18}")) } ?: continue
            val matchId = matchLink.attr("href").substringAfter("id=")
            val time = row.selectFirst("td.first.time")?.ownText()?.trim()?.takeIf { it.matches(Regex("[0-2][0-9]:[0-5][0-9]")) }
                ?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: continue
            fun player(value: org.jsoup.nodes.Element): Team? {
                val nameLink = value.selectFirst("td.t-name a[href^=/player/], td.t-name a[href^=/doubles-team/]") ?: return null
                val slug = nameLink.attr("href").takeIf { it.matches(Regex("/(?:player/[a-z0-9-]+|doubles-team/[a-z0-9-]+/[a-z0-9-]+)/")) } ?: return null
                val name = nameLink.attr("title").ifBlank { nameLink.text() }.trim().takeIf { it.isNotEmpty() } ?: return null
                val total = value.selectFirst("td.result")?.ownText()?.trim().orEmpty().takeIf { it.matches(Regex("[0-5]")) }.orEmpty()
                return Team("te-$slug", name, name, "", total, "", streamNames = listOf(name))
            }
            val away = player(row) ?: continue
            val home = player(partner) ?: continue
            if (away.id == home.id) continue
            fun sets(value: org.jsoup.nodes.Element) = value.select("td.score").map { it.ownText().trim() }
                .filter { it.isNotEmpty() }.map { if (it.matches(Regex("[0-9]{1,2}"))) it else "—" }
            val marker = listOf(row, partner).flatMap { it.select("td.result, td.status, td.info").map { cell -> cell.ownText().trim().lowercase() } }
            val terminal = when {
                marker.any { it in setOf("ret", "ret.", "retired") } -> "Retired"
                marker.any { it in setOf("w.o.", "wo", "walkover") } -> "Walkover"
                marker.any { it in setOf("cancelled", "canceled", "can.") } -> "Cancelled"
                marker.any { it in setOf("abandoned", "abd.") } -> "Abandoned"
                else -> null
            }
            val completed = away.score.isNotEmpty() && home.score.isNotEmpty()
            // This source does not expose a verified live-state marker. Past
            // scheduled times alone never turn a match into a live event.
            val state = if (completed || terminal != null) "post" else "pre"
            val winner = if (terminal != null || !completed || away.score == home.score) null else if (away.score.toInt() > home.score.toInt()) away.id else home.id
            result += Game("challenger-$matchId", League.TENNIS, day.atTime(time).toInstant(offset).toString(), state,
                terminal ?: if (completed) "Final" else "Scheduled", home, away, "", "", "https://www.tennisexplorer.com${matchLink.attr("href")}",
                tennis = TennisMatchInfo(TennisTour.CHALLENGER, "te-$tournament", tournamentName, discipline = discipline,
                    homeSets = sets(partner), awaySets = sets(row), winnerId = winner))
        }
    }
    return result.distinctBy { it.key }
}
