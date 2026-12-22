package com.streamify.app.data

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class MoviePickTest {
    private val today = LocalDate.of(2026, 10, 28)
    private fun movie(id: Int, date: String = "2024-05-20", genres: List<Int> = listOf(28, 878), type: MediaType = MediaType.MOVIE) =
        Media(id, type, "Movie $id", poster = "/poster.jpg", rating = 8.0, date = date, genreIds = genres)
    @Test fun excludesOldFutureAndInvalidReleaseDates() {
        val items = listOf(movie(1,"1975-01-01"), movie(2,"1999-12-31"), movie(3,"2000-01-01"), movie(4,"2027-01-01"), movie(5,""), movie(6,"2025-02-30"), movie(7))
        assertEquals(listOf(3,7), MoviePickPolicy.candidates(items,28,emptyList(),today).map { it.id })
    }
    @Test fun retainsGenreAndMovieConstraintWithRecommendationsAndDeduplicates() {
        assertEquals(listOf(4), MoviePickPolicy.candidates(listOf(movie(1),movie(2,genres=listOf(35)),movie(3,type=MediaType.TV),movie(4),movie(4)),28,listOf(History(movie(1))),today).map { it.id })
    }
    @Test fun historiesAreIsolatedForEachProfile() {
        val items=listOf(movie(1),movie(2))
        assertEquals(listOf(2),MoviePickPolicy.candidates(items,28,listOf(History(movie(1))),today).map { it.id })
        assertEquals(listOf(1),MoviePickPolicy.candidates(items,28,listOf(History(movie(2))),today).map { it.id })
    }
    @Test fun historyBoostsRelatedTitlesButKeepsDiscoveryPossible() {
        val history=listOf(History(movie(1,genres=listOf(878))))
        val similar=movie(2);val different=movie(3,genres=listOf(28,35));val items=listOf(similar,different)
        assertTrue(MoviePickPolicy.weight(similar,history,emptySet())>MoviePickPolicy.weight(different,history,emptySet()))
        assertEquals(2,MoviePickPolicy.choose(items,history,emptySet(),emptySet(),0.0)?.id)
        assertEquals(3,MoviePickPolicy.choose(items,history,emptySet(),emptySet(),1.0)?.id)
    }
    @Test fun rerollsCannotRepeatAndExhaustionIsExplicit() {
        val items=listOf(movie(1),movie(2))
        assertEquals(2,MoviePickPolicy.choose(items,emptyList(),emptySet(),setOf("movie:1"),0.0)?.id)
        assertNull(MoviePickPolicy.choose(items,emptyList(),emptySet(),setOf("movie:1","movie:2")))
        assertNotNull(MoviePickPolicy.choose(items,emptyList(),emptySet(),emptySet(),Double.NaN))
    }
    @Test fun discoverUsesOriginalReleaseDateBoundsAndQualityThreshold() {
        val params=MoviePickPolicy.parameters(18,today)
        assertEquals("2000-01-01",params["primary_release_date.gte"])
        assertEquals("2026-10-28",params["primary_release_date.lte"])
        assertEquals("18",params["with_genres"])
        assertEquals("80",params["vote_count.gte"])
    }
}
