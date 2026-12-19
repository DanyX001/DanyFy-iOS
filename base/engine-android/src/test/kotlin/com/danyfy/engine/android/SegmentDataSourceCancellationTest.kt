package com.danyfy.engine.android

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.danyfy.engine.Http
import com.danyfy.engine.HttpRequest
import com.danyfy.engine.HttpResponse
import com.danyfy.engine.PlayableMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SegmentDataSourceCancellationTest {
    private fun media(
        fileId: String = "file123",
        cdnUrls: List<String> = listOf("https://cdn1.example/audio", "https://cdn2.example/audio"),
    ) = PlayableMedia(
        trackUri = "spotify:track:test",
        fileId = fileId,
        format = 10,
        codec = "mp4a.40.2",
        bitrate = 128_000,
        cdnUrls = cdnUrls,
        cdnHeaders = emptyMap(),
        initRange = 0L..99L,
        firstSegmentOffset = 100L,
        timescale = 44100,
        segments = listOf(PlayableMedia.Segment(100L..199L, 0L, 44100L)),
        widevinePssh = null,
        durationMs = 1_000L,
        gainDb = null,
        expiresAtMs = Long.MAX_VALUE,
    )

    @Test
    fun aDemandReadDoesNotWaitForTheRestOfThePreload() {
        val payload = ByteArray(100) { it.toByte() }
        val item = CdnItem(media(), object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse =
                HttpResponse(206, emptyMap(), payload)
        }) {}
        val otherWarmup = CompletableDeferred<Unit>()
        item.prefetchJob = otherWarmup
        val source = SegmentDataSource { item }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val read = pool.submit<ByteArray> {
                source.open(DataSpec.Builder().setUri(item.uri).setPosition(100L).setLength(100L).build())
                val bytes = ByteArray(100)
                val size = source.read(bytes, 0, bytes.size)
                source.close()
                bytes.copyOf(size)
            }
            assertTrue(read.get(3, TimeUnit.SECONDS).contentEquals(payload))
            assertTrue(otherWarmup.isActive)
        } finally {
            item.cancel()
            pool.shutdownNow()
        }
    }

    @Test
    fun cancelAbortsBlockingChunkOpenWithoutTryingFallbackUrls() {
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val attempts = AtomicInteger(0)
        val failure = AtomicReference<Throwable?>(null)
        val cancelledHttp = CompletableDeferred<Unit>()
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                attempts.incrementAndGet()
                started.countDown()
                try {
                    awaitCancellation()
                } finally {
                    cancelledHttp.complete(Unit)
                }
            }
        }
        val item = CdnItem(media(), http) {}
        val ds = SegmentDataSource { uri -> if (uri == item.uri) item else null }
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit {
                try {
                    ds.open(DataSpec.Builder().setUri(item.uri).setPosition(0L).setLength(100L).build())
                } catch (t: Throwable) {
                    failure.set(t)
                } finally {
                    finished.countDown()
                }
            }
            assertTrue("request did not start", started.await(3, TimeUnit.SECONDS))
            item.cancel()
            assertTrue("open did not abort promptly", finished.await(3, TimeUnit.SECONDS))
            assertTrue(failure.get() is CancelledAudioException)
            assertEquals(1, attempts.get())
            assertTrue(cancelledHttp.isCompleted)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun cancelAbortsBlockingDirectOpen() {
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val attempts = AtomicInteger(0)
        val failure = AtomicReference<Throwable?>(null)
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                attempts.incrementAndGet()
                started.countDown()
                awaitCancellation()
            }
        }
        val item = CdnItem(media(), http) {}
        val ds = SegmentDataSource { uri -> if (uri == item.uri) item else null }
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit {
                try {
                    // Partial range hits fetchDirect instead of fetchChunk.
                    ds.open(DataSpec.Builder().setUri(item.uri).setPosition(10L).setLength(20L).build())
                } catch (t: Throwable) {
                    failure.set(t)
                } finally {
                    finished.countDown()
                }
            }
            assertTrue("request did not start", started.await(3, TimeUnit.SECONDS))
            item.cancel()
            assertTrue("open did not abort promptly", finished.await(3, TimeUnit.SECONDS))
            assertTrue(failure.get() is CancelledAudioException)
            assertEquals(1, attempts.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun hungCdnUrlTimesOutAndFailsOverToHealthyMirror() {
        val attempts = AtomicInteger(0)
        val payload = ByteArray(100) { (it + 1).toByte() }
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                val n = attempts.incrementAndGet()
                if (n == 1) {
                    assertTrue(request.url.startsWith("https://cdn1.example"))
                    awaitCancellation()
                }
                assertTrue(request.url.startsWith("https://cdn2.example"))
                return HttpResponse(206, emptyMap(), payload)
            }
        }
        val item = CdnItem(media(), http) {}.apply { requestTimeoutMs = 150L }
        val ds = SegmentDataSource { uri -> if (uri == item.uri) item else null }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val future = pool.submit<ByteArray> {
                val opened = ds.open(DataSpec.Builder().setUri(item.uri).setPosition(0L).setLength(100L).build())
                assertEquals(100L, opened)
                val out = ByteArray(100)
                val read = ds.read(out, 0, 100)
                ds.close()
                out.copyOf(read)
            }
            val readBytes = future.get(3, TimeUnit.SECONDS)
            assertEquals(2, attempts.get())
            assertTrue(readBytes.contentEquals(payload))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun transientNetworkFailureRetriesAcrossRoundsAndWakesOnNetworkSignal() {
        val initAttempts = AtomicInteger(0)
        val round0Failed = CountDownLatch(2)
        val payload = ByteArray(100) { (it + 3).toByte() }
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                if (request.headers["range"] == "bytes=0-99") {
                    val n = initAttempts.incrementAndGet()
                    if (n <= 2) {
                        round0Failed.countDown()
                        throw java.io.IOException("net::ERR_NETWORK_CHANGED")
                    }
                }
                return HttpResponse(206, emptyMap(), payload)
            }
        }
        val item = CdnItem(media(), http) {}.apply { retryDelaysMs = longArrayOf(3_000L, 3_000L) }
        val ds = SegmentDataSource { uri -> if (uri == item.uri) item else null }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val t0 = System.currentTimeMillis()
            val future = pool.submit<ByteArray> {
                ds.open(DataSpec.Builder().setUri(item.uri).setPosition(0L).setLength(100L).build())
                val out = ByteArray(100)
                val read = ds.read(out, 0, 100)
                ds.close()
                out.copyOf(read)
            }
            assertTrue("initial mirrors did not run", round0Failed.await(3, TimeUnit.SECONDS))
            Thread.sleep(60)
            CdnNetworkSignal.notifyNetworkChanged()
            val readBytes = future.get(3, TimeUnit.SECONDS)
            val elapsedMs = System.currentTimeMillis() - t0
            assertTrue("expected immediate wake via CdnNetworkSignal (<1500ms), was ${elapsedMs}ms", elapsedMs < 1_500L)
            assertEquals(3, initAttempts.get())
            assertTrue(readBytes.contentEquals(payload))
        } finally {
            item.cancel()
            pool.shutdownNow()
        }
    }

    @Test
    fun handoffCancelsAnInFlightRangeAndReadsTheSameBytesOnTheNewNetwork() {
        val connected = CountDownLatch(1)
        val oldRequestCancelled = CountDownLatch(1)
        val ranges = mutableListOf<String?>()
        val payload = ByteArray(100) { it.toByte() }
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                ranges.add(request.headers["range"])
                if (ranges.size == 1) {
                    connected.countDown()
                    try {
                        awaitCancellation()
                    } finally {
                        oldRequestCancelled.countDown()
                    }
                }
                return HttpResponse(206, emptyMap(), payload)
            }
        }
        val item = CdnItem(media(), http) {}
        val pool = Executors.newSingleThreadExecutor()
        try {
            val fetch = pool.submit<ByteArray> { runBlocking { item.fetch(100L..199L) } }
            assertTrue(connected.await(3, TimeUnit.SECONDS))
            CdnNetworkSignal.notifyNetworkChanged()
            assertTrue(fetch.get(2, TimeUnit.SECONDS).contentEquals(payload))
            assertTrue(oldRequestCancelled.await(0, TimeUnit.SECONDS))
            assertEquals(listOf("bytes=100-199", "bytes=100-199"), ranges)
        } finally {
            item.cancel()
            pool.shutdownNow()
        }
    }

    @Test
    fun permanentHttpErrorDoesNotRetryBeyondFirstMirrorPass() {
        val attempts = AtomicInteger(0)
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                attempts.incrementAndGet()
                return HttpResponse(403, emptyMap(), ByteArray(0))
            }
        }
        val item = CdnItem(media(), http) {}.apply { retryDelaysMs = longArrayOf(5_000L, 5_000L) }
        val ds = SegmentDataSource { uri -> if (uri == item.uri) item else null }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val t0 = System.currentTimeMillis()
            val error = runCatching {
                pool.submit {
                    ds.open(DataSpec.Builder().setUri(item.uri).setPosition(0L).setLength(100L).build())
                }.get(3, TimeUnit.SECONDS)
            }.exceptionOrNull()
            assertTrue("expected failure from permanent 403", error != null)
            assertTrue("permanent HTTP 403 must not wait on retry backoff", System.currentTimeMillis() - t0 < 1_500L)
            assertEquals(2, attempts.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun triggerLookaheadPrefetchesThreeUpcomingChunks() {
        val fetchedStarts = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
        val multiSegMedia = PlayableMedia(
            trackUri = "spotify:track:test3",
            fileId = "file3",
            format = 10,
            codec = "mp4a.40.2",
            bitrate = 128_000,
            cdnUrls = listOf("https://cdn1.example/audio"),
            cdnHeaders = emptyMap(),
            initRange = 0L..99L,
            firstSegmentOffset = 100L,
            timescale = 44100,
            segments = listOf(
                PlayableMedia.Segment(100L..199L, 0L, 44100L),
                PlayableMedia.Segment(200L..299L, 44100L, 44100L),
                PlayableMedia.Segment(300L..399L, 88200L, 44100L),
                PlayableMedia.Segment(400L..499L, 132300L, 44100L),
                PlayableMedia.Segment(500L..599L, 176400L, 44100L),
            ),
            widevinePssh = null,
            durationMs = 5_000L,
            gainDb = null,
            expiresAtMs = Long.MAX_VALUE,
        )
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                val start = request.headers["range"]!!.removePrefix("bytes=").substringBefore('-').toLong()
                fetchedStarts += start
                return HttpResponse(206, emptyMap(), ByteArray(100) { 1 })
            }
        }
        val item = CdnItem(multiSegMedia, http) {}
        try {
            item.triggerLookahead(100L)
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline && fetchedStarts.size < 3) {
                Thread.sleep(15)
            }
            assertEquals(setOf(200L, 300L, 400L), fetchedStarts)
        } finally {
            item.cancel()
        }
    }

    @Test
    fun stalledPrimaryCdnHedgesOntoFastNonQuicMirrorAndRemembersItForNextTrack() {
        val urls = listOf(
            "https://audio-fa.scdn.co/audio/track",
            "https://audio-fa-quic.spotifycdn.com/audio/track",
            "https://audio-fa-tls13.spotifycdn.com/audio/track",
        )
        val payload = ByteArray(100) { (it + 7).toByte() }
        val primaryCancelled = CountDownLatch(1)
        val seenHosts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                val host = CdnHostPreference.hostOf(request.url)
                seenHosts += host
                if (host == "audio-fa.scdn.co") {
                    try {
                        awaitCancellation()
                    } finally {
                        primaryCancelled.countDown()
                    }
                }
                return HttpResponse(206, emptyMap(), payload)
            }
        }
        val pref = CdnHostPreference()
        val firstMedia = media(fileId = "file123", cdnUrls = urls)
        val first = CdnItem(firstMedia, http, pref) {}.apply {
            requestTimeoutMs = 5_000L
            hedgeDelayMs = 120L
        }
        val secondMedia = media(fileId = "file456", cdnUrls = urls)
        val second = CdnItem(secondMedia, http, pref) {}.apply {
            requestTimeoutMs = 5_000L
            hedgeDelayMs = 120L
        }
        try {
            val t0 = System.currentTimeMillis()
            val bytes1 = runBlocking { first.fetch(0L..99L) }
            val elapsedMs = System.currentTimeMillis() - t0
            assertTrue(bytes1.contentEquals(payload))
            assertTrue("expected hedge to finish well before 5s timeout, took ${elapsedMs}ms", elapsedMs < 2_000L)
            assertTrue("hung primary should be cancelled once hedge wins", primaryCancelled.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("audio-fa.scdn.co", "audio-fa-tls13.spotifycdn.com"), seenHosts.toList())

            // Next track starts straight on the fast host without stalling on audio-fa.scdn.co again.
            seenHosts.clear()
            val bytes2 = runBlocking { second.fetch(0L..99L) }
            assertTrue(bytes2.contentEquals(payload))
            assertEquals(listOf("audio-fa-tls13.spotifycdn.com"), seenHosts.toList())

            // Network change clears the host preference so the new network probes cleanly.
            CdnNetworkSignal.notifyNetworkChanged()
            assertEquals(urls, pref.order(urls, 0))
        } finally {
            first.cancel()
            second.cancel()
        }
    }

    @Test
    fun stallingFastlyCdnHedgesImmediatelyOntoDifferentProviderAkamaiAndTracksInFlight() {
        val urls = listOf(
            "https://audio-fa-tls13.spotifycdn.com/audio/track",
            "https://audio-fa-tls130.spotifycdn.com/audio/track",
            "https://audio-fa-quic0.spotifycdn.com/audio/track",
            "https://audio-ak.spotifycdn.com/audio/track",
        )
        val payload = ByteArray(100) { (it + 3).toByte() }
        val seenHosts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val firstSawInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
        lateinit var item: CdnItem
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                val host = CdnHostPreference.hostOf(request.url)
                seenHosts += host
                if (item.hasActiveFetch()) firstSawInFlight.set(true)
                if (host != "audio-ak.spotifycdn.com") {
                    awaitCancellation()
                }
                return HttpResponse(206, emptyMap(), payload)
            }
        }
        val pref = CdnHostPreference()
        item = CdnItem(media(fileId = "file-ak", cdnUrls = urls), http, pref) {}.apply {
            requestTimeoutMs = 5_000L
            hedgeDelayMs = 80L
        }
        try {
            val bytes = runBlocking { item.fetchChunk(0L) }
            assertTrue(bytes.contentEquals(payload))
            assertTrue("expected in-flight CDN fetch to be reported", firstSawInFlight.get())
            assertFalse("finished fetch should clear active status", item.hasActiveFetch())
            assertEquals(listOf("audio-fa-tls13.spotifycdn.com", "audio-ak.spotifycdn.com"), seenHosts.toList())
        } finally {
            item.cancel()
        }
    }
}
