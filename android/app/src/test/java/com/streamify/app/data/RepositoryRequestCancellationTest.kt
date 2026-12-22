package com.streamify.app.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.InputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class RepositoryRequestCancellationTest {
    private class HeldConnection(url: String, val started: CountDownLatch, val slowDisconnect: Boolean = false) : HttpURLConnection(URL(url)) {
        val released=CountDownLatch(1)
        private val closed=AtomicBoolean()
        override fun connect() {}
        override fun usingProxy()=false
        override fun getResponseCode()=200
        override fun getInputStream()=object:InputStream() {
            override fun read():Int {
                started.countDown()
                if(!released.await(5,TimeUnit.SECONDS))throw IOException("Fixture socket was not cancelled")
                return -1
            }
        }
        override fun disconnect() {
            if(closed.compareAndSet(false,true)) {
                if(slowDisconnect)Thread.sleep(400)
                released.countDown()
            }
        }
    }

    @Test fun cancelledRequestsAbortSocketsWithoutBlockingTheCancellingThread() = runBlocking {
        val began=CountDownLatch(1)
        val connection=HeldConnection("https://scores.fixture.test/held",began,true)
        val job=launch {request(connection.url.toString(),openConnection={connection})}
        try {
            withContext(Dispatchers.IO){assertTrue(began.await(3,TimeUnit.SECONDS))}
            val start=System.nanoTime()
            job.cancel()
            assertTrue("Slow socket disconnect must not run on the UI/cancelling thread",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<250)
            withTimeout(2000){job.join()}
            assertEquals(0,connection.released.count)
        } finally {connection.released.countDown();job.cancelAndJoin()}
    }

    @Test fun leavingAnOldLeagueReleasesScheduleSlotsForTheNextLeague() = runBlocking {
        val began=CountDownLatch(3)
        val day=LocalDate.of(2026,10,30)
        val current=Instant.parse("2026-10-30T20:00:00Z")
        val pending=launch {
            loadSportsSchedule(League.NBA,day,now=current,zone=ZoneOffset.UTC,fetch={url->
                request(url,openConnection={HeldConnection(it,began)})
            })
        }
        try {
            withContext(Dispatchers.IO){assertTrue(began.await(3,TimeUnit.SECONDS))}
            withTimeout(2000){pending.cancelAndJoin()}
            val next=withTimeout(1000){loadSportsSchedule(League.NFL,day,now=current,zone=ZoneOffset.UTC,fetch={"{\"events\":[]}"})}
            assertFalse(next.partial)
        } finally {pending.cancelAndJoin()}
    }
}
