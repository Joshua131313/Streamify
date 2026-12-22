package com.streamify.app.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Real production transport scheduling, using only injected local connections. */
class SportsSourceTransportTest {
    @Test fun collegeEndpointsGetDedicatedReadBudgetsWhileOtherProvidersKeepTheirOriginalTimeout() = runBlocking {
        for ((address, expected) in listOf(
            "https://streamify.watch/api/official-streams?league=mens-college-basketball&gameId=401911707" to 13_000,
            "https://streamify.watch/api/streams?league=mens-college-basketball&gameId=401911707" to 24_000,
            "https://streamify.watch/api/streams?league=womens-college-basketball&gameId=401918849" to 24_000,
            "https://streamify.watch/api/streams?league=nba&gameId=401911707" to 3_500,
            "https://player.example/embed" to 3_500)) {
            val observed = AtomicInteger()
            val body = requestSportsSource(address, openConnection = {
                object : HttpURLConnection(URL(it)) {
                    override fun connect() {}
                    override fun usingProxy() = false
                    override fun getResponseCode(): Int {
                        observed.set(readTimeout)
                        assertEquals(3_500, connectTimeout)
                        if (expected > 3_500) assertFalse(instanceFollowRedirects)
                        return 200
                    }
                    override fun getInputStream(): InputStream = ByteArrayInputStream("[]".toByteArray())
                    override fun disconnect() {}
                }
            })
            assertEquals("[]", body)
            assertEquals(expected, observed.get())
        }
    }

    @Test fun matchoraHTTPFailureRetainsOnlyABoundedErrorBodyAndClosesItsConnection() = runBlocking {
        val address = "https://matchora.to/api/v1/events/es185797"
        val body = "{\"error\":\"unknown fixture\"}" + " ".repeat(9000)
        val closed = AtomicBoolean()
        try {
            requestSportsSource(address, openConnection = {
                object : HttpURLConnection(URL(it)) {
                    override fun connect() {}
                    override fun usingProxy() = false
                    override fun getResponseCode() = 502
                    override fun getErrorStream(): InputStream = ByteArrayInputStream(body.toByteArray())
                    override fun disconnect() { closed.set(true) }
                }
            })
            fail("An HTTP failure must not become a successful document")
        } catch (error: SportsSourceHTTPException) {
            assertEquals(502, error.status)
            assertEquals(8192, error.responseBody.toByteArray().size)
        }
        assertTrue(closed.get())
    }

    @Test fun moreThanSixSimultaneousRequestsQueueAndAllCompleteWithSixWorkersAtMost() = runBlocking {
        supervisorScope {
            val fixture = HeldConnections()
            val requests = (0 until 14).map { index ->
                async(start = CoroutineStart.UNDISPATCHED) {
                    requestSportsSource(address(index), openConnection = fixture::open)
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    assertTrue("The first six worker connections must start", fixture.firstWave.await(5, TimeUnit.SECONDS))
                }
                // UNDISPATCHED submits all fourteen before this assertion. The
                // first six stay blocked, so the other eight must remain queued.
                assertEquals(6, fixture.opened.get())
                assertEquals(6, fixture.active.get())
                fixture.release.countDown()
                assertEquals((0 until 14).map { "source-$it" }, withTimeout(10_000) { requests.awaitAll() })
                assertEquals(14, fixture.opened.get())
                assertEquals("Fanout must not create extra socket workers", 6, fixture.peak.get())
            } finally {
                fixture.release.countDown()
                withContext(NonCancellable) {
                    requests.forEach { it.cancel() }
                    requests.joinAll()
                    fixture.assertIdle()
                }
            }
        }
    }

    @Test fun cancellingAQueuedRequestNeverOpensItsConnectionOrBlocksFollowingWork() = runBlocking {
        supervisorScope {
            val fixture = HeldConnections()
            val workers = (0 until 6).map { index ->
                async(start = CoroutineStart.UNDISPATCHED) { requestSportsSource(address(index), openConnection = fixture::open) }
            }
            val cancelledOpens = AtomicInteger()
            var queued: kotlinx.coroutines.Deferred<String>? = null
            var following: kotlinx.coroutines.Deferred<String>? = null
            try {
                withContext(Dispatchers.IO) { assertTrue(fixture.firstWave.await(5, TimeUnit.SECONDS)) }
                val cancelled = async(start = CoroutineStart.UNDISPATCHED) {
                    requestSportsSource(address(99)) {
                        cancelledOpens.incrementAndGet()
                        fixture.open(it)
                    }
                }
                queued = cancelled
                cancelled.cancelAndJoin()
                assertTrue(cancelled.isCancelled)
                assertEquals("Cancellation while queued must never invoke the connection factory", 0, cancelledOpens.get())
                val follow = async(start = CoroutineStart.UNDISPATCHED) { requestSportsSource(address(6), openConnection = fixture::open) }
                following = follow
                assertEquals(6, fixture.opened.get())
                fixture.release.countDown()
                assertEquals((0 until 6).map { "source-$it" }, withTimeout(10_000) { workers.awaitAll() })
                assertEquals("source-6", withTimeout(10_000) { follow.await() })
                assertEquals(0, cancelledOpens.get())
                assertEquals(7, fixture.opened.get())
                assertEquals(6, fixture.peak.get())
            } finally {
                fixture.release.countDown()
                withContext(NonCancellable) {
                    queued?.cancelAndJoin()
                    following?.cancelAndJoin()
                    workers.forEach { it.cancel() }
                    workers.joinAll()
                    fixture.assertIdle()
                }
            }
        }
    }

    private fun address(index: Int) = "https://sports-source.fixture.test/source/$index"

    private class HeldConnections {
        val firstWave = CountDownLatch(6)
        val release = CountDownLatch(1)
        val opened = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        fun open(address: String): HttpURLConnection {
            opened.incrementAndGet()
            val running = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, running) }
            return object : HttpURLConnection(URL(address)) {
                private val closed = AtomicBoolean()
                override fun connect() {}
                override fun usingProxy() = false
                override fun getResponseCode(): Int {
                    firstWave.countDown()
                    if (!release.await(10, TimeUnit.SECONDS)) throw IOException("Local test connection was not released")
                    return 200
                }
                override fun getInputStream(): InputStream = ByteArrayInputStream("source-${url.path.substringAfterLast('/')}".toByteArray())
                override fun disconnect() { if (closed.compareAndSet(false, true)) active.decrementAndGet() }
            }
        }
        suspend fun assertIdle() = withContext(Dispatchers.IO) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (active.get() != 0 && System.nanoTime() < deadline) Thread.sleep(5)
            assertEquals("Every test-owned connection must be disconnected", 0, active.get())
        }
    }
}
