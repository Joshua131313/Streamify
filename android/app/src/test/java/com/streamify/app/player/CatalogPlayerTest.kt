package com.streamify.app.player

import androidx.media3.common.MimeTypes
import com.streamify.app.data.Media
import com.streamify.app.data.MediaType
import com.streamify.app.downloads.OfflineSubtitles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogPlayerTest {
    private val clip = Media(23, MediaType.TV, "Fixture")
    private val video = "/api/player/media?token=header.payload_4-signed"
    private val response get() = JSONObject().put("type", "hls").put("provider", "framex").put("label", "FrameX")
        .put("expiresAt", 345_678L).put("url", video)
    private val marker get() = JSONObject().put("media_type", "tv").put("is_movie", false)
        .put("imdb_id", "tt1234567").put("season", 2).put("episode", 4)
        .put("intro", JSONObject().put("start_sec", 10).put("end_sec", 110).put("confidence", .9).put("submission_count", 1))
        .put("outro", JSONObject().put("start_sec", 2350).put("end_sec", 2395).put("confidence", .8).put("submission_count", 2))

    @Test fun lookupTargetsOnlyExactMovieAndSeriesEpisodes() {
        assertEquals("https://streamify.watch/api/player/source?id=23&kind=tv&provider=framex&season=2&episode=4",
            catalogRequestUrl(clip, 2, 4, "framex"))
        assertEquals("https://streamify.watch/api/player/source?id=23&kind=movie&provider=streamex",
            catalogRequestUrl(clip.copy(type = MediaType.MOVIE), 2, 4, "streamex"))
        assertNull(catalogRequestUrl(clip.copy(type = MediaType.ANIME), 2, 4, "framex"))
        assertNull(catalogRequestUrl(clip, 0, 4, "framex"))
        assertNull(catalogRequestUrl(clip, 2, 4, "unsupported"))
    }

    @Test fun originalAndUnsupportedProvidersNeverEnterNativeFallbackChain() {
        assertEquals(CatalogPlayerMode.STREAMIFY, CatalogPlayerMode.saved(null))
        assertEquals(listOf("framex", "streamex"), CatalogPlayerMode.STREAMIFY.candidates("framex"))
        assertEquals(listOf("streamex"), CatalogPlayerMode.STREAMIFY.candidates("streamex"))
        assertTrue(CatalogPlayerMode.STREAMIFY.candidates("cinemaos").isEmpty())
        assertTrue(CatalogPlayerMode.saved("ORIGINAL").candidates("framex").isEmpty())
    }

    @Test fun explicitSourceAndSettingsChoicesOverrideOnlyTheImplicitStreamExDefault() {
        val mode = CatalogPlayerMode.STREAMIFY
        assertEquals("framex", mode.launchProvider("streamex", null, "streamex"))
        assertEquals("streamex", mode.launchProvider("streamex", "streamex", "streamex"))
        assertEquals("framex", mode.launchProvider("vidy", "framex", "vidy"))
        assertEquals("cinemaos", mode.launchProvider("cinemaos", "framex", "streamex"))
        assertEquals("vidy", mode.launchProvider(null, null, "vidy"))
        assertEquals("streamex", CatalogPlayerMode.ORIGINAL.launchProvider("streamex", null, "streamex"))
    }

    @Test fun switchingPlayerModesRestoresTheirIndependentProviderChoices() {
        assertEquals("vidy", CatalogPlayerMode.ORIGINAL.providerWhenSwitching("streamex", "vidy", "framex"))
        assertEquals("streamex", CatalogPlayerMode.STREAMIFY.providerWhenSwitching("vidy", "streamex", "framex"))
        assertEquals("framex", CatalogPlayerMode.STREAMIFY.providerWhenSwitching("vidy", "cinemaos", "framex"))
        assertEquals("framex", CatalogPlayerMode.ORIGINAL.providerWhenSwitching("framex", null, "streamex"))
    }

    @Test fun sourceMustBeTimelyAndBelongToRequestedProviderAndRelay() {
        fun parse(json: JSONObject) = parseCatalogSource(json, "framex", 300_000)
        assertEquals("https://streamify.watch$video", parse(response)?.url)
        assertEquals(MimeTypes.APPLICATION_M3U8, parse(response)?.mime)
        assertEquals(MimeTypes.VIDEO_MP4, parse(response.put("type", "mp4"))?.mime)
        assertNull(parse(response.put("provider", "streamex")))
        assertNull(parse(response.put("type", "html")))
        assertNull(parse(response.put("transport", "browser-leaf")))
        assertNull(parse(response.put("expiresAt", 300_000)))
        assertNull(parse(response.put("expiresAt", "bad timestamp")))
        for (bad in listOf("https://outside.invalid$video", "http://streamify.watch$video",
            "https://guest@streamify.watch$video", "$video&token=other", "$video#fragment",
            "/api/player/media?token=", "/api/player/source?token=abc", "$video&redirect=1", video + "x".repeat(32_769))) {
            assertNull(bad.take(100), parse(response.put("url", bad)))
        }
    }

    @Test fun brokenOrDuplicateSubtitleRecordsCannotSuppressValidPlayback() {
        val track = JSONObject().put("label", "English").put("language", "en-GB").put("url", "${video}sub")
            .put("forced", true).put("default", true)
        val tracks = JSONArray().put(track).put(track).put(JSONObject(track.toString()).put("url", "https://outside.invalid/file"))
            .put(JSONObject(track.toString()).put("url", "${video}bad").put("label", "Invalid\nTrack"))
        val source = parseCatalogSource(response.put("subtitles", tracks), "framex", 300_000)!!
        assertEquals(1, source.subtitles.size)
        assertEquals("en-gb", source.subtitles.single().language)
        assertTrue(source.subtitles.single().forced)
        assertFalse(source.subtitles.single().default)
    }

    @Test fun timingsMatchOnlyTheRequestedEpisode() {
        assertNull(parseSegments(marker, "tt1234567", 2, 5))
        assertNull(parseSegments(marker, "tt1234567", 3, 4))
        assertNull(parseSegments(marker, "tt1234568", 2, 4))
        assertNull(parseSegments(marker.put("is_movie", true), "tt1234567", 2, 4))
        assertNull(parseSegments(marker.put("episode", "4"), "tt1234567", 2, 4))
    }

    @Test fun introAndNextPromptsFollowVerifiedMarkersAndRuntime() {
        val segments = parseSegments(marker, "tt1234567", 2, 4)!!
        assertNull(segments.introEnd(9.0, 2400.0))
        assertEquals(110.0, segments.introEnd(10.0, 2400.0)!!, .001)
        assertNull(segments.introEnd(20.0, 2400.0))
        assertNull(segments.introEnd(10.0, 175.0))
        assertFalse(segments.isOutro(2349.0, 2400.0))
        assertTrue(segments.isOutro(2350.0, 2400.0))
        assertFalse(segments.isOutro(2350.0, 2600.0))
        assertFalse(segments.isOutro(2350.0, 2375.0))
    }

    @Test fun lowConfidenceAndExplicitNegativesDisablePrompts() {
        val data = marker.put("no_intro", true)
        data.getJSONObject("outro").put("confidence", .79)
        val segments = parseSegments(data, "tt1234567", 2, 4)!!
        assertNull(segments.intro)
        assertNull(segments.outro)
    }

    @Test fun timelineShowsHoursAndNeverNegativeTime() {
        assertEquals("0:00", playerTime(-1_000L))
        assertEquals("4:05", playerTime(245_550L))
        assertEquals("1:02:03", playerTime(3_723_000L))
        assertEquals("1×", speedLabel(1f))
        assertEquals("1.25×", speedLabel(1.25f))
    }

    @Test fun localCaptionsSupportSrtAndWebVttWithoutRenderingMarkup() {
        for (text in listOf("1\n00:00:01,000 --> 00:00:02,500\n<i>Résumé</i>",
            "WEBVTT\n\n00:01.000 --> 00:02.500 align:start\n<i>Résumé</i>")) {
            val bytes = text.byteInputStream().use(OfflineSubtitles::read)
            val cues = OfflineSubtitles.parse(bytes.toString(Charsets.UTF_8))
            assertEquals("", OfflineSubtitles.at(cues, 999))
            assertEquals("Résumé", OfflineSubtitles.at(cues, 1_000))
            assertEquals("Résumé", OfflineSubtitles.at(cues, 2_499))
            assertEquals("", OfflineSubtitles.at(cues, 2_500))
        }
    }

    @Test fun localCaptionSizeIsBoundedBeforeDecoding() {
        assertEquals(2_000_000, OfflineSubtitles.read(ByteArray(2_000_000).inputStream()).size)
        assertThrows(IllegalArgumentException::class.java) { OfflineSubtitles.read(ByteArray(2_000_001).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { OfflineSubtitles.parse("not a caption file") }
    }
}
