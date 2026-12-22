package com.streamify.app.data

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

enum class CatalogVisibility { RELEASED, UPCOMING, ALL }

private val releaseDayPattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
private val releaseYearPattern = Regex("[0-9]{4}")
private val airedAnimeStatuses = setOf("RELEASING", "FINISHED", "HIATUS")

/** Calendar dates belong to the viewer's day, not midnight in a remote timezone. */
private fun catalogReleaseDate(value: String): LocalDate? =
    value.takeIf { releaseDayPattern.matches(it) }?.let { runCatching { LocalDate.parse(it).takeIf { parsed -> parsed.year > 0 } }.getOrNull() }

fun Media.releasedForBrowsing(today: LocalDate = LocalDate.now()): Boolean {
    if (type == MediaType.ANIME && releaseStatus == "NOT_YET_RELEASED") return false
    val release = catalogReleaseDate(date)
    if (release != null) return !release.isAfter(today)
    if (type != MediaType.ANIME) return false
    if (releaseStatus in airedAnimeStatuses) return true
    // Earlier native versions persisted only the anime's first release year.
    // Keep an older saved title usable, but never infer this year's release day.
    return releaseStatus.isBlank() && releaseYearPattern.matches(date) && (date.toIntOrNull() ?: 0) in 1 until today.year
}

internal fun History.showInContinueWatching(today: LocalDate = LocalDate.now()): Boolean {
    if (completed) return false
    if (media.releasedForBrowsing(today)) return true

    // A saved later episode can resume at 0:00 even if its history entry lacks a release date.
    val laterEpisode = media.type != MediaType.MOVIE && season > 0 && episode > 0 && (season > 1 || episode > 1)
    return laterEpisode && media.releaseStatus != "NOT_YET_RELEASED" && catalogReleaseDate(media.date) == null &&
        (media.year.toIntOrNull() ?: today.year) <= today.year
}

fun Media.releaseLabel(today: LocalDate = LocalDate.now()): String =
    catalogReleaseDate(date)?.let {
        if (it.isAfter(today)) "Coming ${it.month.name.lowercase().replaceFirstChar(Char::uppercase)} ${it.dayOfMonth}, ${it.year}" else year
    } ?: "Release date TBA"

// Old history and direct title links can lack a premiere date. Only explicit
// future dates or an unaired anime status disable playback in details.
internal fun Media.upcomingReleaseLabel(fallback: Media = this, today: LocalDate = LocalDate.now()): String? {
    val premiere = catalogReleaseDate(date) ?: catalogReleaseDate(fallback.date)
    if (premiere != null && premiere.isAfter(today)) return formatUpcomingDate(premiere)
    val status = releaseStatus.ifBlank { fallback.releaseStatus }
    return if (type == MediaType.ANIME && status == "NOT_YET_RELEASED") "Release date TBA" else null
}

internal fun upcomingDateLabel(date: String, today: LocalDate = LocalDate.now()): String? =
    catalogReleaseDate(date)?.takeIf { it.isAfter(today) }?.let(::formatUpcomingDate)

private fun formatUpcomingDate(date: LocalDate): String =
    "Releases ${date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}"

internal fun CatalogVisibility.includes(media: Media, today: LocalDate): Boolean = when (this) {
    CatalogVisibility.RELEASED -> media.releasedForBrowsing(today)
    CatalogVisibility.UPCOMING -> !media.releasedForBrowsing(today)
    CatalogVisibility.ALL -> true
}

internal fun catalogReleaseParameters(type: MediaType, visibility: CatalogVisibility, today: LocalDate): Map<String, String> {
    if (visibility == CatalogVisibility.ALL || type == MediaType.ANIME) return emptyMap()
    val field = if (type == MediaType.MOVIE) "primary_release_date" else "first_air_date"
    return when (visibility) {
        CatalogVisibility.RELEASED -> mapOf("$field.lte" to today.toString())
        CatalogVisibility.UPCOMING -> mapOf("$field.gte" to today.plusDays(1).toString(), "sort_by" to "popularity.desc")
        CatalogVisibility.ALL -> emptyMap()
    } + if (type == MediaType.TV) mapOf("include_null_first_air_dates" to "false") else emptyMap()
}

/** Merge provider popularity, with balanced upstream rank as the stable fallback for ties or missing scores. */
internal fun upcomingCatalogItems(feeds: List<List<Media>>, today: LocalDate): List<Media> {
    val ranked = buildList {
        repeat(feeds.maxOfOrNull { it.size } ?: 0) { index ->
            feeds.forEach { feed -> feed.getOrNull(index)?.let { add(it) } }
        }
    }
    return ranked.distinctBy { it.key }.filter { !it.releasedForBrowsing(today) }
        .sortedByDescending { it.popularity.takeIf { popularity -> popularity.isFinite() && popularity >= 0 } ?: 0.0 }
}

/** Advance the provider cursor across a small empty gap without crawling the catalog. */
internal suspend fun visibleCatalogPage(page: Int, visibility: CatalogVisibility, today: LocalDate,
    load: suspend (Int) -> MediaPage): MediaPage {
    var cursor = page.coerceAtLeast(1)
    repeat(3) { attempt ->
        val result = load(cursor)
        val visible = result.copy(items = result.items.filter { visibility.includes(it, today) }.distinctBy { it.key })
        if (visible.items.isNotEmpty() || result.page >= result.pages || visibility == CatalogVisibility.ALL || attempt == 2) return visible
        cursor = result.page + 1
    }
    error("Catalog cursor did not advance")
}
