package com.streamify.app

import com.streamify.app.downloads.CinejoyDownloads
import com.streamify.app.downloads.CinejoyHttpError
import com.streamify.app.downloads.DownloadItem
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URL

class CinejoyDownloadTest {
    @Test fun limitsDisplayToSupportedQualityAndExactOpaqueOptions() {
        val response = JSONObject("""{"options":[
            {"id":"four-k","quality":2160,"sizeBytes":8192000000,"label":"4K Blu-ray","container":"mkv"},
            {"id":"hd","quality":1080,"sizeBytes":3050000000,"label":"HD","container":"mkv"},
            {"id":"hd","quality":1080,"sizeBytes":3050000000,"label":"Duplicate","container":"mkv"},
            {"id":"../bad","quality":2160,"sizeBytes":100,"label":"Unsafe ID","container":"mkv"},
            {"id":"720","quality":720,"sizeBytes":100,"label":"720p","container":"mkv"},
            {"id":"nonsized","quality":2160,"sizeBytes":0,"label":"Unknown size","container":"mkv"}
        ]}""")
        val options = CinejoyDownloads.variants(response)
        assertEquals(listOf("four-k", "hd"), options.map { it.id })
        assertEquals(listOf(2160, 1080), options.map { it.quality })
        assertEquals(8192000000L, options.first().size)
    }

    @Test fun restrictsStatusAndMediaToTheReviewService() {
        val origin = "http://127.0.0.1:5185"
        assertFalse(CinejoyDownloads.allowedOrigin(""))
        assertTrue(CinejoyDownloads.allowedOrigin(origin))
        assertEquals("$origin/api/cinejoy/abc1/status", CinejoyDownloads.jobURL("/api/cinejoy/abc1/status", "status", origin))
        assertEquals("$origin/api/cinejoy/abc1/video.mp4", CinejoyDownloads.jobURL("/api/cinejoy/abc1/video.mp4", "video.mp4", origin))
        listOf("https://example.com/api/cinejoy/abc1/status", "/api/cinejoy/abc1/status?extra=1",
            "http://127.0.0.1:5186/api/cinejoy/abc1/status", "/api/cinejoy/%2e%2e/status", "/api/cinejoy/abc1/video.mp4"
        ).forEach { address -> assertNull(address, CinejoyDownloads.jobURL(address, "status", origin)) }
    }

    @Test fun requiresAnExplicitPreviewOriginForThePickerAndTransfers() {
        val configured = BuildConfig.CINEJOY_PREVIEW_URL.trim().trimEnd('/')
        assertEquals(BuildConfig.DEBUG && CinejoyDownloads.allowedOrigin(configured), CinejoyDownloads.enabled)
        val preview = configured.ifEmpty { "http://127.0.0.1:5185" }
        if (CinejoyDownloads.allowedOrigin(preview)) {
            assertEquals(CinejoyDownloads.enabled, CinejoyDownloads.allowedTransferURL(URL("$preview/api/cinejoy/job/video.mp4")))
        }
    }

    @Test fun restoresVariantAndResolutionAcrossPausesAndOldDownloads() {
        val item = DownloadItem("tv_9_1_3", 9, "Example", season = 1, episode = 3, state = "paused", quality = 2160, cinejoyOption = "four-k",
            cinejoyStatusURL = "/api/cinejoy/pending/status", cinejoyPhase = "fetching", cinejoyFraction = .16)
        assertEquals(item, DownloadItem.parse(item.json()))
        val old = item.json().apply { remove("cinejoyOption") }
        assertEquals("", DownloadItem.parse(old).cinejoyOption)
    }

    @Test fun resumeReusesLeaseAndExpiredLeaseStartsOnlyTheSameEpisodeAndFile() = runBlocking {
        val origin = "http://127.0.0.1:5185"
        val item = DownloadItem("tv_9_1_3", 9, "Example", season = 1, episode = 3, quality = 2160, cinejoyOption = "four-k",
            cinejoyStatusURL = "/api/cinejoy/pending/status")
        fun prepared(token: String) = JSONObject().put("status", "ready").put("url", "/api/cinejoy/$token/video.mp4")
            .put("quality", 2160).put("sizeBytes", 2400).put("container", "mp4")
        val first = CinejoyDownloads.resolve(item, { true }, {}, configuredOrigin = origin) { address, method ->
            assertEquals("GET", method)
            assertEquals(item.cinejoyStatusURL, URI(address).path)
            prepared("pending")
        }
        assertEquals("/api/cinejoy/pending/video.mp4", URI(first).path)
        val methods = mutableListOf<String>()
        val second = CinejoyDownloads.resolve(item, { true }, {}, configuredOrigin = origin) { address, method ->
            methods += method
            if (method == "GET") throw CinejoyHttpError(404, "Expired")
            val url = URI(address)
            assertEquals("/api/media-download", url.path)
            assertEquals("source=cinejoy&kind=tv&id=9&season=1&episode=3&quality=2160&option=four-k", url.query)
            prepared("new-work")
        }
        assertEquals(listOf("GET", "POST"), methods)
        assertEquals("/api/cinejoy/new-work/video.mp4", URI(second).path)
    }

    @Test fun acceptsOnlyKnownPhasesAndFractionsWithinTheExpectedRange() {
        val progress = CinejoyDownloads.preparation(JSONObject("""{"phase":"converting","fraction":0.34}"""), "/api/cinejoy/job/status")
        assertEquals("converting", progress.phase)
        assertEquals(.34, progress.fraction)
        val invalid = CinejoyDownloads.preparation(JSONObject("""{"phase":"sent","fraction":1.34}"""), "/api/cinejoy/job/status")
        assertEquals("", invalid.phase)
        assertNull(invalid.fraction)
    }
}
