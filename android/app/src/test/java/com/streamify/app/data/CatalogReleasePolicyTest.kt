package com.streamify.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CatalogReleasePolicyTest {
    private val today = LocalDate.of(2026, 12, 14)
    private fun movie(id: Int, date: String) = Media(id, MediaType.MOVIE, "Movie $id", date = date)

    @Test fun releaseDayBelongsToTheLocalCalendarAndExistingSeriesStayAvailable() {
        assertTrue(movie(1, "2026-12-14").releasedForBrowsing(today))
        assertTrue(Media(1, MediaType.TV, "Returning show", date = "2022-09-01").releasedForBrowsing(today))
        assertFalse(movie(1, "2026-12-15").releasedForBrowsing(today))
        assertFalse(Media(1, MediaType.TV, "Announced show", date = "2027-01-01").releasedForBrowsing(today))
    }

    @Test fun unknownAndMalformedDatesNeverAdvertiseAvailability() {
        listOf("", "2026", "2026-12", "2026-02-30", "0000-01-01", "+2026-12-01", "not-a-date").forEach { date ->
            assertFalse(date, movie(1, date).releasedForBrowsing(today))
            assertEquals("Release date TBA", movie(1, date).releaseLabel(today))
        }
    }

    @Test fun laterEpisodeHistoryCanResumeFromTheStartWithoutReleaseMetadata() {
        val episode = History(Media(20, MediaType.TV, "From"), season = 1, episode = 2)
        assertTrue(episode.showInContinueWatching(today))
        assertTrue(episode.copy(season = 2, episode = 1, durationSeconds = 2_400.0).showInContinueWatching(today))
        assertFalse(episode.copy(episode = 1).showInContinueWatching(today))
        assertFalse(episode.copy(media = movie(20, "")).showInContinueWatching(today))
        assertFalse(episode.media.releasedForBrowsing(today))
    }

    @Test fun continueWatchingStillExcludesCompletedAndUnreleasedEntries() {
        val episode = History(Media(20, MediaType.TV, "From"), season = 1, episode = 2)
        assertFalse(episode.copy(positionSeconds = 2_390.0, durationSeconds = 2_400.0).showInContinueWatching(today))
        assertFalse(episode.copy(media = episode.media.copy(date = "2027-01-01")).showInContinueWatching(today))
        assertFalse(episode.copy(media = episode.media.copy(date = "2027")).showInContinueWatching(today))
        val upcomingAnime = episode.media.copy(type = MediaType.ANIME, releaseStatus = "NOT_YET_RELEASED")
        assertFalse(episode.copy(media = upcomingAnime).showInContinueWatching(today))
    }

    @Test fun futureAndUnknownTitlesRemainAvailableToSearchAndUpcoming() {
        val titles = listOf(movie(1, "2026-12-14"), movie(2, "2027-02-01"), movie(3, ""))
        assertEquals(listOf(1), titles.filter { CatalogVisibility.RELEASED.includes(it, today) }.map { it.id })
        assertEquals(listOf(2, 3), titles.filter { CatalogVisibility.UPCOMING.includes(it, today) }.map { it.id })
        assertEquals(titles, titles.filter { CatalogVisibility.ALL.includes(it, today) })
        assertEquals("Coming February 1, 2027", titles[1].releaseLabel(today))
    }

    @Test fun detailsPreserveSparseHistoryButSuppressExplicitFuturePlayback() {
        val announced = Media(1, MediaType.TV, "Announced show", date = "2026-12-15")
        val sparse = announced.copy(date = "")
        val released = announced.copy(date = "2026-12-14")
        val episodeLabel = upcomingDateLabel(announced.date, today)
        assertNotNull(episodeLabel)
        assertEquals(episodeLabel, announced.upcomingReleaseLabel(today = today))
        assertEquals(episodeLabel, sparse.upcomingReleaseLabel(announced, today))
        assertNull(released.upcomingReleaseLabel(announced, today))
        assertNull(sparse.upcomingReleaseLabel(today = today))
        assertNull(upcomingDateLabel("2026-12-14", today))
        assertNull(upcomingDateLabel("2026-02-30", today))
        assertEquals("Release date TBA", sparse.copy(type = MediaType.ANIME, releaseStatus = "NOT_YET_RELEASED")
            .upcomingReleaseLabel(today = today))
    }

    @Test fun animeKeepsCompleteDateAndExplicitReleaseStatusAcrossLocalPersistence() {
        val future = AnimeCatalog.media(JSONObject("""{"id":5,"title":{"english":"Future"},"status":"NOT_YET_RELEASED","startDate":{"year":2027,"month":3,"day":8}}"""))
        assertEquals("2027-03-08", future.date)
        assertFalse(future.releasedForBrowsing(today))
        assertEquals(future, Media.parse(future.json()))
        val old = AnimeCatalog.media(JSONObject("""{"id":6,"title":{"english":"Older show"},"status":"FINISHED","startDate":{"year":1998}}"""))
        assertEquals("1998", old.date)
        assertTrue(old.releasedForBrowsing(today))
        assertEquals(old, Media.parse(old.json()))
        assertFalse(old.copy(releaseStatus = "NOT_YET_RELEASED").releasedForBrowsing(today))
    }

    @Test fun discoverFiltersUseTheCorrectMovieOrTvDateField() {
        assertEquals(mapOf("primary_release_date.lte" to "2026-12-14"), catalogReleaseParameters(MediaType.MOVIE, CatalogVisibility.RELEASED, today))
        val tv = catalogReleaseParameters(MediaType.TV, CatalogVisibility.UPCOMING, today)
        assertEquals("2026-12-15", tv["first_air_date.gte"])
        assertEquals("popularity.desc", tv["sort_by"])
        assertEquals("false", tv["include_null_first_air_dates"])
        assertEquals("popularity.desc", catalogReleaseParameters(MediaType.MOVIE, CatalogVisibility.UPCOMING, today)["sort_by"])
        assertFalse(tv.keys.any { it.startsWith("vote_") || it == "with_original_language" })
        assertTrue(catalogReleaseParameters(MediaType.TV, CatalogVisibility.ALL, today).isEmpty())
    }

    @Test fun upcomingRanksPopularityAcrossMoviesAndShowsRatherThanTheNearestDateOrRating() {
        val popularLater = movie(1, "2028-06-01").copy(popularity = 900.0, rating = 0.0)
        val nearButObscure = movie(2, "2026-12-15").copy(popularity = 2.0, rating = 9.5)
        val show = Media(3, MediaType.TV, "Popular upcoming series", date = "2027-05-01", popularity = 500.0)
        val released = movie(4, "2025-01-01").copy(popularity = 1000.0)
        assertEquals(listOf(popularLater, show, nearButObscure), upcomingCatalogItems(listOf(listOf(popularLater, nearButObscure, released), listOf(show)), today))
    }

    @Test fun missingPopularityPreservesBalancedFeedRankAndMovieShowIdentity() {
        val firstMovie = movie(1, "2028-01-01")
        val secondMovie = movie(2, "2027-01-01")
        val firstShow = Media(1, MediaType.TV, "First show", date = "2028-01-01")
        val secondShow = Media(2, MediaType.TV, "Second show", date = "2027-01-01")
        assertEquals(listOf(firstMovie, firstShow, secondMovie, secondShow),
            upcomingCatalogItems(listOf(listOf(firstMovie, secondMovie), listOf(firstShow, secondShow)), today))
    }

    @Test fun tmdbPopularitySurvivesParsingAndLocalPersistence() {
        val media = Media.parse(JSONObject("""{"id":5,"media_type":"movie","title":"Upcoming","release_date":"2027-01-01","popularity":713.25,"vote_average":0}"""))!!
        assertEquals(713.25, media.popularity, 0.0)
        assertEquals(media, Media.parse(media.json()))
        assertEquals(0.0, Media.parse(media.json().put("popularity", -1))!!.popularity, 0.0)
    }

    @Test fun legacyAnimeRetainsOlderSavedYearsWithoutInventingCurrentReleaseDays() {
        val old = Media(1, MediaType.ANIME, "Legacy saved anime", date = "1998")
        assertTrue(old.releasedForBrowsing(today))
        assertFalse(old.copy(date = "2026").releasedForBrowsing(today))
        assertFalse(old.copy(date = "2027").releasedForBrowsing(today))
        assertFalse(old.copy(releaseStatus = "NOT_YET_RELEASED").releasedForBrowsing(today))
        assertTrue(old.copy(date = "", releaseStatus = "HIATUS").releasedForBrowsing(today))
        assertFalse(old.copy(date = "2027-01-01", releaseStatus = "HIATUS").releasedForBrowsing(today))
        assertFalse(movie(1, "1998").releasedForBrowsing(today))
    }

    @Test fun filteringAdvancesTheProviderCursorAcrossAnEmptyPage() = runBlocking {
        val requested = mutableListOf<Int>()
        val page = visibleCatalogPage(1, CatalogVisibility.RELEASED, today) { cursor ->
            requested += cursor
            MediaPage(if (cursor == 1) listOf(movie(1, "2028-01-01")) else listOf(movie(2, "2020-01-01")), cursor, 7)
        }
        assertEquals(listOf(1, 2), requested)
        assertEquals(2, page.page)
        assertEquals(7, page.pages)
        assertEquals(listOf(2), page.items.map { it.id })
    }

    @Test fun emptyCatalogDoesNotCauseAnUnboundedFetchOrHideTheNextCursor() = runBlocking {
        val requested = mutableListOf<Int>()
        val page = visibleCatalogPage(8, CatalogVisibility.RELEASED, today) { cursor ->
            requested += cursor
            MediaPage(listOf(movie(cursor, "2030-01-01")), cursor, 500)
        }
        assertEquals(listOf(8, 9, 10), requested)
        assertEquals(10, page.page)
        assertTrue(page.items.isEmpty())
        assertTrue(page.page < page.pages)
    }

    @Test fun emptyFinalPageStopsAndSearchNeverScansForReleasedMatches() = runBlocking {
        var calls = 0
        val ended = visibleCatalogPage(2, CatalogVisibility.RELEASED, today) { cursor ->
            calls++; MediaPage(listOf(movie(1, "2030-01-01")), cursor, 2)
        }
        assertEquals(1, calls)
        assertEquals(2, ended.page)
        val search = visibleCatalogPage(1, CatalogVisibility.ALL, today) { cursor ->
            calls++; MediaPage(listOf(movie(1, "2030-01-01"), movie(2, "")), cursor, 100)
        }
        assertEquals(2, calls)
        assertEquals(2, search.items.size)
    }
}
