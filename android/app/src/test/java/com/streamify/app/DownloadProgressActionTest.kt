package com.streamify.app

import com.streamify.app.downloads.DownloadItem
import com.streamify.app.downloads.DownloadProgressAction
import com.streamify.app.downloads.afterProgressCommand
import com.streamify.app.downloads.progressAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DownloadProgressActionTest {
    private val downloading = DownloadItem("tv_1396_2_3", 1396, "Breaking Bad", season = 2, episode = 3,
        state = "downloading", bytes = 512, total = 4096, url = "https://example.test/video.mp4", validator = "\"sample\"")

    @Test fun tapPausesAndResumesWithoutDiscardingPartialTransferIdentity() {
        assertEquals(DownloadProgressAction.Pause, downloading.progressAction())
        val paused = downloading.afterProgressCommand("pause")
        assertEquals(downloading.copy(state = "paused"), paused)
        assertEquals(DownloadProgressAction.Resume, paused.progressAction())
        assertEquals(downloading.copy(state = "queued"), paused.afterProgressCommand("resume"))
    }

    @Test fun pendingDownloadsCanPauseAndTerminalStatesIgnoreStaleControls() {
        listOf("queued", "resolving").forEach { state ->
            assertEquals("paused", downloading.copy(state = state).afterProgressCommand("pause").state)
        }
        listOf("complete", "deleting").forEach { state ->
            val item = downloading.copy(state = state)
            assertNull(item.progressAction())
            assertSame(item, item.afterProgressCommand("pause"))
            assertSame(item, item.afterProgressCommand("resume"))
        }
    }
}
