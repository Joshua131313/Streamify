package com.streamify.app

import com.streamify.app.downloads.AnimeDownloadEpisode
import com.streamify.app.downloads.DownloadItem
import com.streamify.app.downloads.animeDownloadEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnimeDownloadIdentityTest {
    @Test fun animePartsUseTheirVerifiedTmdbEpisodeNumbers() {
        assertEquals(AnimeDownloadEpisode(1429, 1, 25), animeDownloadEpisode(16498, 1, 25))
        assertEquals(AnimeDownloadEpisode(1429, 2, 12), animeDownloadEpisode(20958, 1, 12))
        assertEquals(AnimeDownloadEpisode(1429, 3, 12), animeDownloadEpisode(99147, 1, 12))
        assertEquals(AnimeDownloadEpisode(1429, 3, 13), animeDownloadEpisode(104578, 1, 1))
        assertEquals(AnimeDownloadEpisode(1429, 4, 16), animeDownloadEpisode(110277, 1, 16))
        assertEquals(AnimeDownloadEpisode(1429, 4, 17), animeDownloadEpisode(131681, 1, 1))
    }

    @Test fun unverifiedReleasesAndEpisodesNeverReachTmdbProviders() {
        assertNull(animeDownloadEpisode(146984, 1, 1))
        assertNull(animeDownloadEpisode(1429, 1, 1))
        assertNull(animeDownloadEpisode(104578, 1, 11))
        assertNull(animeDownloadEpisode(104578, 3, 1))
    }

    @Test fun offlineAnimeEntriesKeepTheirAnimeIdentityAndEpisodeNumber() {
        val anime = DownloadItem("anime_104578_1_1", 104578, "Attack on Titan Season 3 Part 2", season = 1, episode = 1)
        val series = anime.copy(key = "tv_104578_1_1")
        val legacy = anime.copy(key = "legacy_part")
        assertEquals("anime_104578", anime.seriesKey)
        assertNotEquals(series.seriesKey, anime.seriesKey)
        assertEquals(series.seriesKey, legacy.seriesKey)
        assertEquals("Episode 1", anime.subtitle)
        assertEquals("Season 1 · Episode 1", series.subtitle)
    }
}
