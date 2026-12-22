package com.streamify.app.data
import org.junit.Test
import org.junit.Assert.*
class PlaybackCheckpointTest {
    private val media = Media(1, MediaType.MOVIE, "Test")
    @Test fun frequentEventsProduceMinuteCloudWritesAndFinalFlush() {
        var now = 1_000_000L
        val writes = mutableListOf<Pair<History,Boolean>>()
        val tracker = PlaybackCheckpoint(History(media), { entry, cloud -> writes += entry to cloud }, { now })
        repeat(125) { i -> now += 1000; tracker.sample(i+5.0, 3600.0) }
        assertEquals(3, writes.count { it.second })
        tracker.flush(); tracker.flush()
        assertEquals(4, writes.count { it.second })
        assertEquals(129.0, writes.last().first.positionSeconds, .001)
        assertTrue(writes.size <= 27)
    }
    @Test fun invalidLiveAndLoadingSamplesNeverEraseResume() {
        val writes = mutableListOf<History>()
        val tracker = PlaybackCheckpoint(History(media, positionSeconds=700.0, durationSeconds=3600.0), { entry, _ -> writes += entry })
        tracker.sample(0.0,3600.0); tracker.sample(Double.NaN,3600.0); tracker.sample(20.0,Double.POSITIVE_INFINITY)
        tracker.sample(50.0,30.0);tracker.sample(4000.0,3600.0);tracker.flush()
        assertTrue(writes.isEmpty())
        tracker.sample(710.0,3600.0)
        assertEquals(710.0,writes.single().positionSeconds,.001)
    }
    @Test fun completionAndEpisodeIdentityAreExplicit() {
        val entry = History(Media(2,MediaType.TV,"Show"),2,3,positionSeconds=950.0,durationSeconds=1000.0)
        assertTrue(entry.completed); assertFalse(entry.resumable)
        assertTrue(entry.copy(positionSeconds=500.0).resumable)
        assertEquals(3,entry.episode)
    }

    @Test fun pausedSeekIsAvailableForImmediateHandoffWithoutForcingEachWrite() {
        var now = 1_000_000L
        val saved = History(media, positionSeconds = 180.0, durationSeconds = 1000.0)
        val writes = mutableListOf<Pair<History, Boolean>>()
        val tracker = PlaybackCheckpoint(History(media), { entry, cloud -> writes += entry to cloud }, { now })
        tracker.sample(180.0, 1000.0, force = true)
        repeat(40) { index ->
            now += 10
            val position = 240.0 - index * 4
            tracker.sample(position, 1000.0)
            assertEquals(position, tracker.resumePosition(saved), 0.0)
        }
        assertEquals(1, writes.size)
        tracker.flush()
        tracker.flush()
        assertEquals(2, writes.count { it.second })
        assertEquals(84.0, writes.last().first.positionSeconds, 0.0)
    }

    @Test fun invalidSamplesCannotReplaceASeekOrReviveACompletedCheckpoint() {
        val saved = History(media, positionSeconds = 180.0, durationSeconds = 1000.0)
        val tracker = PlaybackCheckpoint(History(media), { _, _ -> })
        tracker.sample(0.0, 1000.0)
        assertEquals(180.0, tracker.resumePosition(saved), 0.0)
        assertEquals(0.0, tracker.resumePosition(saved.copy(durationSeconds = Double.POSITIVE_INFINITY)), 0.0)
        tracker.sample(90.0, 1000.0)
        tracker.sample(Double.NaN, 1000.0)
        tracker.sample(40.0, 45.0)
        assertEquals(90.0, tracker.resumePosition(saved), 0.0)
        tracker.sample(950.0, 1000.0)
        assertEquals(0.0, tracker.resumePosition(saved), 0.0)
        tracker.sample(1100.0, 1000.0)
        assertEquals(0.0, tracker.resumePosition(saved), 0.0)
        tracker.sample(0.0, 1000.0)
        assertEquals(0.0, tracker.resumePosition(saved), 0.0)
    }
}
