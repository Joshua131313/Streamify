package com.streamify.app.data

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.jsoup.Jsoup
import java.net.URI
import java.time.Instant
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

internal const val FOX_TREND_SCHEDULE = "https://crackstreams.st/"

/** The public schedule supplies the event path. The event supplies its feed
 * links; the feed page supplies the actual embeds. Never invent a game slug,
 * reuse a generic TV channel, or execute the surrounding advertising scripts. */
internal suspend fun loadFoxTrendStreams(game: Game, fetch: suspend (String) -> String): List<Stream> {
    if (game.league != League.NCAAF || !game.canWatch()) return emptyList()
    val path = foxTrendEventPath(fetch(FOX_TREND_SCHEDULE), game) ?: return emptyList()
    coroutineContext.ensureActive()
    val watches = foxTrendWatchPages(fetch("https://crackstreams.st$path"), path, game).take(3)
    var failure: Exception? = null
    var receivedPage = false
    for (watch in watches) {
        try {
            val sources = foxTrendEmbeds(fetch(watch), path, game)
            coroutineContext.ensureActive()
            receivedPage = true
            if (sources.isNotEmpty()) return sources
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { coroutineContext.ensureActive(); failure = error }
    }
    if (!receivedPage) failure?.let { throw it }
    return emptyList()
}

internal fun foxTrendEventPath(html: String, game: Game, now: Instant = Instant.now()): String? {
    if (game.league != League.NCAAF || html.toByteArray().size > 2 * 1024 * 1024) return null
    val json = Jsoup.parse(html).selectFirst("script#searchIndex[type=application/json]")?.data()
        ?: throw TimStreamsException("The football schedule is temporarily unavailable. Please retry.")
    val rows = try { JSONArray(json) } catch (_: Exception) { throw TimStreamsException("The football schedule is temporarily unavailable. Please retry.") }
    val start = parseTimestamp(game.date) ?: return null
    return rows.objects().filter { item ->
        val milliseconds = (item.opt("w") as? Number)?.toDouble() ?: return@filter false
        val path = item.opt("u") as? String ?: return@filter false
        milliseconds.isFinite() && milliseconds in 1.0..9_999_999_999_999.0 &&
            item.opt("e") == 0 && providerLeagueMatches(item.optString("g"), game.league) &&
            foxTrendTeamsMatch(item.optString("t"), game) && validFoxEventPath(path) &&
            abs(milliseconds / 1000 - start.epochSecond) <= 4 * 3600 &&
            abs(milliseconds / 1000 - now.epochSecond) <= 18 * 3600
    }.minByOrNull { abs((it.opt("w") as Number).toDouble() / 1000 - start.epochSecond) }?.getString("u")
}

internal fun foxTrendWatchPages(html: String, eventPath: String, game: Game): List<String> {
    if (!validFoxEventPath(eventPath) || html.toByteArray().size > 2 * 1024 * 1024) return emptyList()
    val document = Jsoup.parse(html)
    val header = document.selectFirst("section#evHead") ?: return emptyList()
    if (!foxTrendTeamsMatch(header.selectFirst("h1")?.text().orEmpty(), game) ||
        !providerLeagueMatches(header.selectFirst(".eh-lg span")?.text().orEmpty(), game.league) ||
        document.selectFirst(".sl-done") != null) return emptyList()
    return document.select("a.sl-row[href]").mapNotNull { anchor ->
        anchor.attr("href").takeIf { foxTrendWatchURL(it, eventPath) }
    }.distinct().take(8)
}

internal fun foxTrendEmbeds(html: String, eventPath: String, game: Game): List<Stream> {
    if (html.toByteArray().size > 2 * 1024 * 1024) return emptyList()
    val document = Jsoup.parse(html)
    if (!foxTrendTeamsMatch(document.selectFirst("h1")?.text().orEmpty(), game)) return emptyList()
    return document.select("a.sr[href][data-e]").mapNotNull { row ->
        val watch = runCatching { URI("https://fxtrend.st").resolve(row.attr("href")).toString() }.getOrNull() ?: return@mapNotNull null
        if (!foxTrendWatchURL(watch, eventPath)) return@mapNotNull null
        val embed = row.attr("data-e").takeIf(::foxTrendEmbedURL) ?: return@mapNotNull null
        val name = row.selectFirst(".sl")?.text()?.trim()?.takeIf { it.isNotEmpty() }?.take(80) ?: return@mapNotNull null
        // This embed explicitly requires its publisher's page. Keep that real
        // page as the player origin; never forge a referrer for the bare embed.
        Stream("FoxTrend · $name", watch)
    }.distinctBy { it.url }.take(8)
}

private fun foxTrendTeamsMatch(title: String, game: Game): Boolean {
    val sides = title.removeSuffix(" Live Stream").split(Regex("(?i)\\s+(?:vs\\.?|v\\.?|at|versus)\\s+|\\s*@\\s*"))
    return sides.size == 2 && providerTeamsMatch(sides[0], sides[1], game)
}

private fun validFoxEventPath(path: String) = path.matches(Regex("^/event/[a-z0-9][a-z0-9-]{0,200}$"))

private fun foxTrendWatchURL(raw: String, eventPath: String): Boolean = runCatching {
    val url = URI(raw)
    httpsUrl(raw) && url.host == "fxtrend.st" && url.port in listOf(-1, 443) && url.rawQuery == null &&
        url.rawFragment == null && validFoxEventPath(eventPath) &&
        url.rawPath.matches(Regex("^${Regex.escape(eventPath)}/main/[1-9][0-9]?$"))
}.getOrDefault(false)

private fun foxTrendEmbedURL(raw: String): Boolean = runCatching {
    val url = URI(raw)
    httpsUrl(raw) && url.host == "trendy48.site" && url.port in listOf(-1, 443) && url.rawQuery == null &&
        url.rawFragment == null && url.rawPath.matches(Regex("^/(?:embed/[A-Za-z0-9-]{1,160}|aura/[0-9]{1,18})$"))
}.getOrDefault(false)
