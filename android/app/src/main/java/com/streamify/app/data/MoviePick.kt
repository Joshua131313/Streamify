package com.streamify.app.data

import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

object MoviePickPolicy {
    val genres = listOf(28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime",
        99 to "Documentary", 18 to "Drama", 10751 to "Family", 14 to "Fantasy", 36 to "History", 27 to "Horror",
        10402 to "Music", 9648 to "Mystery", 10749 to "Romance", 878 to "Science fiction", 53 to "Thriller", 10752 to "War", 37 to "Western")
    fun parameters(genre: Int, today: LocalDate) = mapOf("with_genres" to "$genre", "primary_release_date.gte" to "2000-01-01",
        "primary_release_date.lte" to today.toString(), "vote_count.gte" to "80", "vote_average.gte" to "6", "sort_by" to "popularity.desc")
    fun candidates(items: List<Media>, genre: Int, history: List<History>, today: LocalDate): List<Media> {
        val watched = history.map { it.media.key }.toSet()
        return items.filter { item ->
            val date = runCatching { LocalDate.parse(item.date) }.getOrNull()
            item.type == MediaType.MOVIE && genre in item.genreIds && item.key !in watched && date != null &&
                date >= LocalDate.of(2000, 1, 1) && date <= today && item.rating >= 6 && item.image() != null && item.title.isNotBlank()
        }.distinctBy { it.key }
    }
    fun weight(item: Media, history: List<History>, recommended: Set<String>): Double {
        val affinity = mutableMapOf<Int, Double>()
        history.sortedByDescending { it.watchedAt }.take(30).forEachIndexed { index, entry ->
            entry.media.genreIds.flatMap { when(it) { 10759 -> listOf(28,12); 10765 -> listOf(878,14); else -> listOf(it) } }.distinct().forEach {
                affinity[it] = (affinity[it] ?: 0.0) + 1.0 / (index + 1)
            }
        }
        return 1 + item.genreIds.sumOf { affinity[it] ?: 0.0 }.coerceAtMost(3.0) +
            (if (item.key in recommended) 2 else 0) + (item.rating - 6).coerceAtLeast(0.0) * .15
    }
    fun choose(items: List<Media>, history: List<History>, recommended: Set<String>, excluding: Set<String>, unit: Double = Random.nextDouble()): Media? {
        val remaining = items.filterNot { it.key in excluding }
        if (remaining.isEmpty()) return null
        val weights = remaining.map { weight(it, history, recommended) }
        var draw = (if(unit.isFinite()) unit else 0.0).coerceIn(0.0, Math.nextDown(1.0)) * weights.sum()
        remaining.zip(weights).forEach { (item, weight) -> if (draw < weight) return item else draw -= weight }
        return remaining.last()
    }
}

data class MoviePickPool(val items: List<Media>, val recommended: Set<String>)

suspend fun StreamifyRepository.moviePickPool(genre: Int, history: List<History>, today: LocalDate = LocalDate.now()): MoviePickPool {
    val params = MoviePickPolicy.parameters(genre, today)
    val first = catalog("discover/movie", MediaType.MOVIE, params = params)
    coroutineContext.ensureActive()
    val items = first.items.toMutableList()
    val recommended = mutableSetOf<String>()
    if (first.pages > 1) {
        val extra = runCatching { catalog("discover/movie", MediaType.MOVIE, page = Random.nextInt(2, minOf(8, first.pages) + 1), params = params) }.getOrNull()
        coroutineContext.ensureActive(); items += extra?.items.orEmpty()
    }
    for (entry in history.filter { it.media.type == MediaType.MOVIE }.sortedByDescending { it.watchedAt }.take(2)) {
        val extra = runCatching { catalog("movie/${entry.media.id}/recommendations", MediaType.MOVIE) }.getOrNull()
        coroutineContext.ensureActive(); items += extra?.items.orEmpty(); recommended += extra?.items.orEmpty().map { it.key }
    }
    return MoviePickPool(MoviePickPolicy.candidates(items, genre, history, today), recommended)
}
