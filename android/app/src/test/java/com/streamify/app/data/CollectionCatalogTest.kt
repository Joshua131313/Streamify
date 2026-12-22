package com.streamify.app.data

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CollectionCatalogTest {
    @Test fun middleEarthManifestKeepsOriginalCollectionsAndMovieTvIdentities() {
        val collections = JSONArray(File("src/main/assets/collections.json").readText()).objects().map(Collection::parse)
        assertEquals(17, collections.size)
        val collection = collections.single { it.id == 119 }
        assertEquals("lord-of-the-rings.jpg", collection.backdrop)
        assertEquals(setOf("movie:1362", "movie:123", "movie:1361", "movie:49051", "movie:57158",
            "movie:122917", "tv:84773", "movie:839033"), collection.includes.map { it.key }.toSet())
        assertEquals(8, collection.includes.size)
        assertEquals(MediaType.TV, collection.includes.single { it.id == 84773 }.type)
        assertTrue(collections.filter { it.id != 119 }.all { it.includes.isEmpty() })
    }

    @Test fun mergingDeduplicatesCatalogIdentityKeepsTvAndSortsReleaseDates() {
        val movie = Media(7, MediaType.MOVIE, "Original", date = "2000-01-01")
        val series = Media(7, MediaType.TV, "Series", date = "2000-01-01")
        val undated = Media(8, MediaType.MOVIE, "Undated")
        val merged = mergeCollectionTitles(listOf(movie, movie), listOf(undated, series, movie.copy(title = "Duplicate")))
        assertEquals(listOf("movie:7", "tv:7", "movie:8"), merged.map { it.key })
        assertEquals("Original", merged.first().title)
        assertEquals("2 movies · 1 series", CollectionDetails("", merged).mediaSummary)
    }
}
