package com.danyfy.engine.android

import android.media.AudioDeviceInfo
import android.os.Looper
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BufferedPcmAudioSinkTest {

    private data class RecordedChunk(
        val bytes: ByteArray,
        val ptsUs: Long,
        val accessUnits: Int,
        val afterDiscontinuity: Boolean,
        val configIndex: Int,
    )

    private class FakeAudioSink : AudioSink {
        val delegateLooper = AtomicReference<Looper?>(null)
        val multipleLoopersDetected = AtomicBoolean(false)
        val delegatePriority = AtomicInteger(Int.MIN_VALUE)
        val configuredFormats = CopyOnWriteArrayList<Format>()
        val chunks = CopyOnWriteArrayList<RecordedChunk>()
        val listenerRef = AtomicReference<AudioSink.Listener?>(null)

        @Volatile var acceptingBuffers = true
        @Volatile var partialWriteOnce = false
        @Volatile var endAfterEosCalls = 1
        @Volatile var nextWriteError: Throwable? = null
        @Volatile var reportedPositionUs = AudioSink.CURRENT_POSITION_NOT_SET

        private var lastPartialBuffer: ByteBuffer? = null
        val samePartialBufferVerified = AtomicBoolean(false)
        val wrongPartialBufferDetected = AtomicBoolean(false)

        val playCalls = AtomicInteger(0)
        val pauseCalls = AtomicInteger(0)
        val flushCalls = AtomicInteger(0)
        val resetCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)
        val discontinuityCalls = AtomicInteger(0)
        val eosCalls = AtomicInteger(0)
        val positionCalls = AtomicInteger(0)

        private var pendingDiscontinuity = false
        @Volatile var pendingData = false
        private var playbackParams = PlaybackParameters.DEFAULT
        private var skipSilence = false
        private var attrs = AudioAttributes.DEFAULT

        private fun checkSingleLooper() {
            val looper = Looper.myLooper()
            val prev = delegateLooper.compareAndSet(null, looper)
            if (!prev && delegateLooper.get() !== looper) {
                multipleLoopersDetected.set(true)
            }
            if (delegatePriority.get() == Int.MIN_VALUE) {
                delegatePriority.set(Process.getThreadPriority(Process.myTid()))
            }
        }

        override fun setListener(listener: AudioSink.Listener) {
            checkSingleLooper()
            listenerRef.set(listener)
        }

        override fun supportsFormat(format: Format): Boolean {
            checkSingleLooper()
            return true
        }

        override fun getFormatSupport(format: Format): Int {
            checkSingleLooper()
            return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }

        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport {
            checkSingleLooper()
            return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
            checkSingleLooper()
            positionCalls.incrementAndGet()
            return reportedPositionUs
        }

        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            checkSingleLooper()
            configuredFormats.add(inputFormat)
        }

        override fun play() {
            checkSingleLooper()
            playCalls.incrementAndGet()
        }

        override fun handleDiscontinuity() {
            checkSingleLooper()
            discontinuityCalls.incrementAndGet()
            pendingDiscontinuity = true
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            checkSingleLooper()
            nextWriteError?.let { err ->
                nextWriteError = null
                throw err
            }
            val prevPartial = lastPartialBuffer
            if (prevPartial != null) {
                if (prevPartial === buffer) samePartialBufferVerified.set(true)
                else wrongPartialBufferDetected.set(true)
            }
            if (!acceptingBuffers) {
                lastPartialBuffer = buffer
                return false
            }
            if (partialWriteOnce && buffer.remaining() > 8) {
                partialWriteOnce = false
                val half = (buffer.remaining() / 2) and -4
                val part = ByteArray(half)
                buffer.get(part)
                chunks.add(RecordedChunk(part, presentationTimeUs, encodedAccessUnitCount, pendingDiscontinuity, configuredFormats.size - 1))
                pendingDiscontinuity = false
                lastPartialBuffer = buffer
                return false
            }
            lastPartialBuffer = null
            val out = ByteArray(buffer.remaining())
            buffer.get(out)
            chunks.add(RecordedChunk(out, presentationTimeUs, encodedAccessUnitCount, pendingDiscontinuity, configuredFormats.size - 1))
            pendingDiscontinuity = false
            return true
        }

        override fun playToEndOfStream() {
            checkSingleLooper()
            eosCalls.incrementAndGet()
        }

        override fun isEnded(): Boolean {
            checkSingleLooper()
            return eosCalls.get() >= endAfterEosCalls && !pendingData
        }

        override fun hasPendingData(): Boolean {
            checkSingleLooper()
            return pendingData
        }

        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
            checkSingleLooper()
            playbackParams = playbackParameters
        }

        override fun getPlaybackParameters(): PlaybackParameters = playbackParams

        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
            checkSingleLooper()
            skipSilence = skipSilenceEnabled
        }

        override fun getSkipSilenceEnabled(): Boolean = skipSilence

        override fun setAudioAttributes(audioAttributes: AudioAttributes) {
            checkSingleLooper()
            attrs = audioAttributes
        }

        override fun getAudioAttributes(): AudioAttributes = attrs

        override fun setAudioSessionId(audioSessionId: Int) = checkSingleLooper()
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = checkSingleLooper()
        override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = checkSingleLooper()
        override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) = checkSingleLooper()
        override fun getAudioTrackBufferSizeUs(): Long {
            checkSingleLooper()
            return 2_000_000L
        }

        override fun enableTunnelingV21() = checkSingleLooper()
        override fun disableTunneling() = checkSingleLooper()
        override fun setOffloadMode(offloadMode: Int) = checkSingleLooper()
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = checkSingleLooper()
        override fun setVolume(volume: Float) = checkSingleLooper()

        override fun pause() {
            checkSingleLooper()
            pauseCalls.incrementAndGet()
        }

        override fun flush() {
            checkSingleLooper()
            lastPartialBuffer = null
            pendingDiscontinuity = false
            flushCalls.incrementAndGet()
        }

        override fun reset() {
            checkSingleLooper()
            lastPartialBuffer = null
            pendingDiscontinuity = false
            resetCalls.incrementAndGet()
        }

        override fun release() {
            checkSingleLooper()
            lastPartialBuffer = null
            releaseCalls.incrementAndGet()
        }

        fun collectedBytes(): ByteArray {
            val out = ByteArrayOutputStream()
            for (c in chunks) out.write(c.bytes)
            return out.toByteArray()
        }
    }

    private fun pcmFormat(sampleRate: Int = 48_000, channels: Int = 2): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelCount(channels)
            .build()

    private fun waitUntil(fake: FakeAudioSink? = null, timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            fake?.delegateLooper?.get()?.let { looper ->
                shadowOf(looper).idleFor(java.time.Duration.ofMillis(25))
            }
            Thread.sleep(5)
        }
        assertTrue("Timed out waiting for condition", condition())
    }

    @Test
    fun drainsByteExactWrappedPcmOnDedicatedUrgentAudioLooper() {
        val fake = FakeAudioSink()
        // Small 200 ms ring (38,400 bytes at 48kHz stereo 16-bit) to force multiple circular wraps.
        val sink = BufferedPcmAudioSink(fake, name = "test-audio-out", bufferDurationMs = 200L)
        try {
            sink.configure(pcmFormat(48_000, 2), 0, null)
            sink.play()

            val expected = ByteArrayOutputStream()
            val frameBytes = 4_096 // 1024 frames = 21,333 us
            var ptsUs = 1_000_000L
            for (i in 0 until 40) { // ~160 KB > 4x ring capacity
                val payload = ByteArray(frameBytes) { idx -> ((i * 31 + idx) and 0xFF).toByte() }
                expected.write(payload)
                val buf = ByteBuffer.wrap(payload)
                waitUntil(fake) { sink.handleBuffer(buf, ptsUs, 1) }
                assertFalse("consumed buffer must have no remaining bytes", buf.hasRemaining())
                ptsUs += (1024L * 1_000_000L) / 48_000L
            }

            sink.playToEndOfStream()
            waitUntil(fake) { sink.isEnded() }

            assertFalse("delegate must only ever be accessed on one single Looper", fake.multipleLoopersDetected.get())
            assertNotSame(Looper.getMainLooper(), fake.delegateLooper.get())
            assertEquals("test-audio-out", fake.delegateLooper.get()?.thread?.name)
            assertEquals(Process.THREAD_PRIORITY_URGENT_AUDIO, fake.delegatePriority.get())
            assertArrayEquals(expected.toByteArray(), fake.collectedBytes())
            assertEquals(1_000_000L, fake.chunks.first().ptsUs)
        } finally {
            sink.release()
        }
    }

    @Test
    fun partialWritePreservesSameByteBufferInstanceAndResumesWhenDelegateAccepts() {
        val fake = FakeAudioSink().apply { partialWriteOnce = true }
        val sink = BufferedPcmAudioSink(fake, name = "test-partial", bufferDurationMs = 500L)
        try {
            sink.configure(pcmFormat(48_000, 2), 0, null)
            sink.play()

            val payload = ByteArray(8_192) { (it * 7 and 0xFF).toByte() }
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(payload), 500_000L, 1))
            sink.playToEndOfStream()
            waitUntil(fake) { sink.isEnded() }

            assertTrue("partial write must pass exact same ByteBuffer instance on retry", fake.samePartialBufferVerified.get())
            assertFalse("must never swap ByteBuffer while delegate holds partial inputBuffer", fake.wrongPartialBufferDetected.get())
            assertArrayEquals(payload, fake.collectedBytes())
        } finally {
            sink.release()
        }
    }

    @Test
    fun backpressuresWhenFullAndDiscardsStaleAudioOnFlush() {
        val fake = FakeAudioSink().apply { acceptingBuffers = false }
        // 100 ms at 48 kHz stereo 16-bit = 19,200 bytes.
        val sink = BufferedPcmAudioSink(fake, name = "test-flush", bufferDurationMs = 100L)
        try {
            sink.configure(pcmFormat(48_000, 2), 0, null)
            sink.play()

            // Fill ring until backpressure kicks in.
            var accepted = 0
            while (accepted < 20) {
                val buf = ByteBuffer.wrap(ByteArray(4_096) { 0x11 })
                if (!sink.handleBuffer(buf, accepted * 20_000L, 1)) {
                    assertEquals("rejected buffer must not be consumed", 4_096, buf.remaining())
                    break
                }
                accepted++
            }
            assertTrue("ring should accept several chunks before backpressuring", accepted in 1..10)
            assertTrue("hasPendingData must be true while ring has buffered PCM", sink.hasPendingData())
            assertTrue("bufferedDurationMs must reflect queued PCM", sink.bufferedDurationMs > 0L)

            // Flush must immediately discard all queued stale audio before resuming acceptance.
            sink.flush()
            assertEquals(0L, sink.bufferedDurationMs)
            assertFalse(sink.hasPendingData())

            fake.acceptingBuffers = true
            val postSeekPayload = ByteArray(2_048) { 0x5A }
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(postSeekPayload), 9_000_000L, 1))
            sink.playToEndOfStream()
            waitUntil(fake) { sink.isEnded() }

            assertArrayEquals("only post-flush bytes should reach delegate", postSeekPayload, fake.collectedBytes())
            assertEquals(9_000_000L, fake.chunks.single().ptsUs)
        } finally {
            sink.release()
        }
    }

    @Test
    fun preservesDiscontinuityBoundariesAndGaplessSampleRateChange() {
        val fake = FakeAudioSink().apply { acceptingBuffers = false }
        val sink = BufferedPcmAudioSink(fake, name = "test-gapless", bufferDurationMs = 500L)
        try {
            val fmt44 = pcmFormat(44_100, 2)
            val fmt48 = pcmFormat(48_000, 2)
            sink.configure(fmt44, 0, null)
            sink.play()

            val part1 = ByteArray(1_600) { 0x01 }
            val part2 = ByteArray(1_600) { 0x02 }
            val track2 = ByteArray(2_000) { 0x03 }

            assertTrue(sink.handleBuffer(ByteBuffer.wrap(part1), 100_000L, 1))
            sink.handleDiscontinuity()
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(part2), 5_000_000L, 1))

            // Gapless transition to 48 kHz while Track 1 is still buffered in the ring!
            sink.configure(fmt48, 0, null)
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(track2), 10_000_000L, 1))
            sink.playToEndOfStream()

            // Release the delegate and verify exact ordering, discontinuity, and format switch boundary.
            fake.acceptingBuffers = true
            waitUntil(fake) { sink.isEnded() }

            assertEquals(listOf(fmt44, fmt48), fake.configuredFormats)
            assertEquals(1, fake.discontinuityCalls.get())
            assertArrayEquals(part1 + part2 + track2, fake.collectedBytes())

            val discChunk = fake.chunks.first { it.afterDiscontinuity }
            assertEquals(5_000_000L, discChunk.ptsUs)
            assertEquals(0, discChunk.configIndex)

            val track2Chunk = fake.chunks.first { it.configIndex == 1 }
            assertEquals(10_000_000L, track2Chunk.ptsUs)
            assertArrayEquals(track2, track2Chunk.bytes)
        } finally {
            sink.release()
        }
    }

    @Test
    fun nonPcmOffloadFormatBypassesRingBufferTransparently() {
        val fake = FakeAudioSink()
        val sink = BufferedPcmAudioSink(fake, name = "test-offload", bufferDurationMs = 500L)
        try {
            val aacFormat = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setSampleRate(48_000)
                .setChannelCount(2)
                .build()
            sink.configure(aacFormat, 0, null)
            sink.play()

            val encoded = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte())
            assertTrue(sink.handleBuffer(ByteBuffer.wrap(encoded), 42_000L, 1))
            assertEquals(0L, sink.bufferedDurationMs)
            assertEquals(1, fake.chunks.size)
            assertArrayEquals(encoded, fake.chunks.single().bytes)
            assertEquals(42_000L, fake.chunks.single().ptsUs)
            assertFalse(fake.multipleLoopersDetected.get())
        } finally {
            sink.release()
        }
    }

    @Test
    fun marshalsRendererCallbacksOntoCallerLooperAndTerminatesThreadOnRelease() {
        val fake = FakeAudioSink()
        val sink = BufferedPcmAudioSink(fake, name = "test-listener", bufferDurationMs = 200L)
        val discontinuityThread = AtomicReference<Thread?>()
        val silenceThread = AtomicReference<Thread?>()
        val capsThread = AtomicReference<Thread?>()
        val callbackLatch = CountDownLatch(3)

        sink.setListener(object : AudioSink.Listener {
            override fun onPositionDiscontinuity() {
                discontinuityThread.set(Thread.currentThread())
                callbackLatch.countDown()
            }

            override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {}
            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) {}

            override fun onSilenceSkipped() {
                silenceThread.set(Thread.currentThread())
                callbackLatch.countDown()
            }

            override fun onAudioCapabilitiesChanged() {
                capsThread.set(Thread.currentThread())
                callbackLatch.countDown()
            }
        })

        // Wait for setListener to register on sinkThread.
        sink.configure(pcmFormat(), 0, null)
        val registered = requireNotNull(fake.listenerRef.get())
        val sinkThread = requireNotNull(fake.delegateLooper.get()?.thread)

        // Fire callbacks from the sink thread (as DefaultAudioSink does).
        registered.onPositionDiscontinuity()
        registered.onSilenceSkipped()
        registered.onAudioCapabilitiesChanged()

        // Drive caller's Robolectric main looper so marshalled callbacks execute on main thread.
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(callbackLatch.await(1, TimeUnit.SECONDS))
        assertSame(Looper.getMainLooper().thread, discontinuityThread.get())
        assertSame(Looper.getMainLooper().thread, silenceThread.get())
        assertSame(Looper.getMainLooper().thread, capsThread.get())

        // Verify WriteException propagates cleanly to caller.
        fake.nextWriteError = AudioSink.WriteException(-32, pcmFormat(), /* isRecoverable = */ false)
        assertTrue(sink.handleBuffer(ByteBuffer.allocateDirect(1_024).order(ByteOrder.nativeOrder()), 0L, 1))
        waitUntil(fake) {
            try {
                sink.handleBuffer(ByteBuffer.allocateDirect(1_024), 10_000L, 1)
                false
            } catch (e: AudioSink.WriteException) {
                assertEquals(-32, e.errorCode)
                true
            }
        }

        // Release must quit the dedicated HandlerThread cleanly.
        sink.release()
        assertEquals(1, fake.releaseCalls.get())
        sinkThread.join(2_000L)
        assertFalse("sink thread must terminate cleanly on release()", sinkThread.isAlive)
    }

    @Test
    fun getCurrentPositionUsAvoidsCrossThreadBlockingOnceHardwareClockAdvances() {
        val fake = FakeAudioSink()
        val sink = BufferedPcmAudioSink(fake, name = "test-pos", bufferDurationMs = 500L)
        try {
            sink.configure(pcmFormat(48_000, 2), 0, null)
            sink.play()

            // Before hardware clock advances, synchronous reads keep startup clock accurate.
            fake.reportedPositionUs = 1_000_000L
            assertEquals(1_000_000L, sink.getCurrentPositionUs(false))
            fake.reportedPositionUs = 1_020_000L
            assertEquals(1_020_000L, sink.getCurrentPositionUs(false))

            // Once advancing, rapid queries extrapolate lock-free without calling delegate synchronously.
            val beforeCalls = fake.positionCalls.get()
            var last = 1_020_000L
            repeat(20) {
                val pos = sink.getCurrentPositionUs(false)
                assertTrue("extrapolated position must stay monotonic ($pos >= $last)", pos >= last)
                last = pos
            }
            assertEquals("steady queries should not synchronously hit sinkThread", beforeCalls, fake.positionCalls.get())

            // Pause invalidates the snapshot so paused reads hit delegate synchronously again.
            sink.pause()
            fake.reportedPositionUs = 2_500_000L
            assertEquals(2_500_000L, sink.getCurrentPositionUs(false))
            assertTrue(fake.positionCalls.get() > beforeCalls)
        } finally {
            sink.release()
        }
    }
}
