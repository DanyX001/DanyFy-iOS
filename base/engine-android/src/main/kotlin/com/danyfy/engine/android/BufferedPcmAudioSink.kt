// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.danyfy.engine.android

import android.media.AudioDeviceInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Decouples decoded PCM production (`MediaCodec` / Widevine / Extractor on ExoPlayer's playback
 * thread) from `AudioTrack` output via an off-heap direct-memory ring buffer (~8 seconds) drained
 * on a dedicated `URGENT_AUDIO` [HandlerThread].
 *
 * All calls into [delegate] (`DefaultAudioSink`, plus any inner wrappers such as `BeatSyncSink`)
 * run strictly on the dedicated output [Looper] so Media3's single-looper invariants, audio
 * routing/capabilities receivers, EQ/Spatial DSP, Beat Haptics timing, and speaker-synchronized
 * playback timestamps remain intact. Non-PCM formats (hardware audio offload, passthrough, or
 * tunneled playback) transparently bypass the ring buffer while still executing on the single
 * output looper.
 */
@OptIn(UnstableApi::class)
class BufferedPcmAudioSink(
    private val delegate: AudioSink,
    name: String = "audio-sink-out",
    private val bufferDurationMs: Long = DEFAULT_BUFFER_DURATION_MS,
) : AudioSink {

    private data class TimestampAnchor(
        val byteOffset: Long,
        val ptsUs: Long,
        val discontinuity: Boolean,
    )

    private data class PendingConfig(
        val byteOffset: Long,
        val format: Format,
        val specifiedBufferSize: Int,
        val outputChannels: IntArray?,
        val sampleRate: Int,
        val bytesPerFrame: Int,
    )

    private val sinkThread = object : HandlerThread(name, Process.THREAD_PRIORITY_URGENT_AUDIO) {
        init {
            isDaemon = true
        }

        override fun onLooperPrepared() {
            runCatching { DanyFyRustBridge.boostAudioThread() }
        }
    }.apply { start() }

    private val sinkLooper: Looper = sinkThread.looper
    private val sinkHandler = Handler(sinkLooper)

    private val ringLock = Any()

    // Ring buffer state (protected by ringLock).
    private var ringBuffer: ByteBuffer? = null
    private var producerView: ByteBuffer? = null
    private var consumerView: ByteBuffer? = null
    private var ringCapacity = 0
    private var readPos = 0
    private var writePos = 0
    private var bufferedBytes = 0
    private var totalWrittenBytes = 0L
    private var totalReadBytes = 0L
    @Volatile private var flushGeneration = 0L
    private var drainGeneration = 0L

    // Format tracking for producer & consumer sides (protected by ringLock).
    @Volatile private var ringActive = false
    private var producerSampleRate = 0
    private var producerBytesPerFrame = 0
    private var drainSampleRate = 0
    private var drainBytesPerFrame = 0
    private var discontinuityPending = false
    private var forceNextAnchor = false
    private var eosQueued = false
    @Volatile private var eosForwarded = false
    @Volatile private var eosFailed = false
    private var pendingNonPcmConfig: PendingConfig? = null

    private val anchors = ArrayDeque<TimestampAnchor>()
    private val configChanges = ArrayDeque<PendingConfig>()

    // Sink-thread-only drain state (hasPendingDrainChunk also synchronized via ringLock for visibility).
    private var drainScratch: ByteBuffer = ByteBuffer.allocateDirect(DRAIN_SCRATCH_BYTES).order(ByteOrder.nativeOrder())
    @Volatile private var hasPendingDrainChunk = false
    private var pendingDrainPtsUs = C.TIME_UNSET
    private var pendingDrainChunkBytes = 0
    private var activeAnchor: TimestampAnchor? = null
    private var sinkListener: AudioSink.Listener? = null

    private data class PositionSnapshot(
        val positionUs: Long,
        val sampledAtNs: Long,
        val speed: Float,
        val generation: Long,
        val advancing: Boolean,
    )

    // Shared volatile state for fast lock-free queries & safe shutdown.
    @Volatile private var playing = false
    @Volatile private var released = false
    @Volatile private var tunnelingEnabled = false
    @Volatile private var cachedPlaybackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
    @Volatile private var cachedSkipSilence: Boolean = false
    @Volatile private var cachedAudioAttributes: AudioAttributes = AudioAttributes.DEFAULT
    @Volatile private var positionSnapshot: PositionSnapshot? = null
    private val positionRefreshPending = AtomicBoolean(false)
    private val positionRefreshRunnable = Runnable {
        positionRefreshPending.set(false)
        samplePositionOnSinkThread()
    }
    private val pendingError = AtomicReference<Throwable?>(null)

    /** Approximate milliseconds of decoded PCM currently held in the off-heap ring buffer. */
    val bufferedDurationMs: Long
        get() = synchronized(ringLock) {
            val sr = drainSampleRate
            val bpf = drainBytesPerFrame
            if (!ringActive || sr <= 0 || bpf <= 0) 0L
            else ((bufferedBytes.toLong() / bpf) * 1_000L) / sr
        }

    private val drainScheduled = AtomicBoolean(false)
    private val drainBackoffActive = AtomicBoolean(false)
    private val drainRunnable = Runnable {
        drainScheduled.set(false)
        drainBackoffActive.set(false)
        drainOnSinkThread()
    }

    private fun isPcmFormat(format: Format): Boolean =
        !tunnelingEnabled &&
            MimeTypes.AUDIO_RAW == format.sampleMimeType &&
            Util.isEncodingLinearPcm(format.pcmEncoding) &&
            format.sampleRate > 0 &&
            format.channelCount > 0

    private fun computeRingBytes(sampleRate: Int, bytesPerFrame: Int): Int {
        val raw = (sampleRate.toLong() * bytesPerFrame.toLong() * bufferDurationMs) / 1_000L
        val minBytes = if (bufferDurationMs >= 1_000L) MIN_RING_BYTES.toLong() else (bytesPerFrame * 64L)
        val target = raw.coerceIn(minBytes, MAX_RING_BYTES.toLong()).toInt()
        val aligned = (target / bytesPerFrame) * bytesPerFrame
        return aligned.coerceAtLeast(bytesPerFrame * 64)
    }

    private fun ensureRingBufferLocked(requiredBytes: Int) {
        val existing = ringBuffer
        if (existing != null && existing.capacity() >= requiredBytes) {
            ringCapacity = existing.capacity()
            return
        }
        val floor = if (bufferDurationMs >= DEFAULT_BUFFER_DURATION_MS) DEFAULT_RING_BYTES else requiredBytes
        val allocBytes = maxOf(requiredBytes, floor).coerceAtMost(MAX_RING_BYTES)
        val buf = ByteBuffer.allocateDirect(allocBytes).order(ByteOrder.nativeOrder())
        ringBuffer = buf
        producerView = buf.duplicate().order(ByteOrder.nativeOrder())
        consumerView = buf.duplicate().order(ByteOrder.nativeOrder())
        ringCapacity = allocBytes
    }

    private fun resetRingStateLocked() {
        flushGeneration++
        positionSnapshot = null
        readPos = 0
        writePos = 0
        bufferedBytes = 0
        totalWrittenBytes = 0L
        totalReadBytes = 0L
        anchors.clear()
        configChanges.clear()
        activeAnchor = null
        discontinuityPending = false
        forceNextAnchor = false
        eosQueued = false
        eosForwarded = false
        eosFailed = false
        pendingNonPcmConfig = null
    }

    private fun framesToUs(bytes: Long, sampleRate: Int, bytesPerFrame: Int): Long {
        if (sampleRate <= 0 || bytesPerFrame <= 0) return 0L
        val frames = bytes / bytesPerFrame
        return (frames * C.MICROS_PER_SECOND) / sampleRate
    }

    private fun <T> runOnSinkThread(fallback: T, timeoutMs: Long = 0L, block: () -> T): T {
        if (released) return fallback
        if (Looper.myLooper() === sinkLooper) return block()
        val latch = CountDownLatch(1)
        val result = AtomicReference<T>(fallback)
        val error = AtomicReference<Throwable?>(null)
        val posted = sinkHandler.post {
            try {
                result.set(block())
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return fallback
        if (timeoutMs > 0L) {
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        } else {
            var interrupted = false
            while (latch.count > 0L) {
                if (!sinkThread.isAlive) break
                try {
                    if (latch.await(250L, TimeUnit.MILLISECONDS)) break
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
        error.get()?.let { throw it }
        return result.get()
    }

    private fun postToSinkThread(block: () -> Unit) {
        if (released) return
        if (Looper.myLooper() === sinkLooper) {
            block()
            return
        }
        sinkHandler.post {
            if (!released) block()
        }
    }

    private fun scheduleDrain(delayMs: Long = 0L) {
        if (released) return
        if (delayMs <= 0L) {
            // Avoid cancelling/reposting on every 23 ms frame when a drain is already pending or waiting on AudioTrack backoff.
            if (drainBackoffActive.get()) return
            if (drainScheduled.compareAndSet(false, true)) {
                if (!sinkHandler.post(drainRunnable)) {
                    drainScheduled.set(false)
                }
            }
        } else {
            sinkHandler.removeCallbacks(drainRunnable)
            drainScheduled.set(true)
            drainBackoffActive.set(true)
            if (!sinkHandler.postDelayed(drainRunnable, delayMs)) {
                drainScheduled.set(false)
                drainBackoffActive.set(false)
            }
        }
    }

    private fun cancelScheduledDrain() {
        sinkHandler.removeCallbacks(drainRunnable)
        drainScheduled.set(false)
        drainBackoffActive.set(false)
    }

    private fun rethrowPendingErrorIfAny() {
        val err = pendingError.getAndSet(null) ?: return
        when (err) {
            is AudioSink.InitializationException -> throw err
            is AudioSink.WriteException -> throw err
            is RuntimeException -> throw err
            is Error -> throw err
            else -> throw RuntimeException(err)
        }
    }

    private fun recordPositionSnapshot(posUs: Long, gen: Long) {
        if (posUs == AudioSink.CURRENT_POSITION_NOT_SET || flushGeneration != gen) return
        val prev = positionSnapshot?.takeIf { it.generation == gen }
        val isAdvancing = prev != null && (prev.advancing || posUs > prev.positionUs)
        positionSnapshot = PositionSnapshot(
            positionUs = posUs,
            sampledAtNs = System.nanoTime(),
            speed = cachedPlaybackParameters.speed.coerceIn(0.25f, 4f),
            generation = gen,
            advancing = isAdvancing,
        )
    }

    private fun samplePositionOnSinkThread() {
        if (released || !ringActive) return
        val gen = flushGeneration
        val posUs = runCatching { delegate.getCurrentPositionUs(false) }
            .getOrDefault(AudioSink.CURRENT_POSITION_NOT_SET)
        recordPositionSnapshot(posUs, gen)
    }

    private fun maybeRefreshPositionOnSinkThread() {
        if (!playing || !ringActive || released) return
        val snap = positionSnapshot
        val now = System.nanoTime()
        if (snap == null || snap.generation != flushGeneration || now - snap.sampledAtNs >= POSITION_REFRESH_INTERVAL_NS) {
            samplePositionOnSinkThread()
        }
    }

    private fun drainOnSinkThread() {
        if (released) return
        val gen = flushGeneration
        if (drainGeneration != gen) {
            drainGeneration = gen
            hasPendingDrainChunk = false
            pendingDrainPtsUs = C.TIME_UNSET
            pendingDrainChunkBytes = 0
            drainScratch.clear()
        }
        var chunksWritten = 0
        while (!released && chunksWritten < MAX_CHUNKS_PER_PASS) {
            if (flushGeneration != gen) return
            // 1. Finish any previously popped chunk that DefaultAudioSink only partially consumed.
            if (hasPendingDrainChunk) {
                val consumed = try {
                    delegate.handleBuffer(drainScratch, pendingDrainPtsUs, 1)
                } catch (t: Throwable) {
                    handleSinkDrainException(t)
                    return
                }
                if (!consumed) {
                    maybeRefreshPositionOnSinkThread()
                    if (playing) scheduleDrain(DRAIN_POLL_MS)
                    return
                }
                hasPendingDrainChunk = false
                pendingDrainPtsUs = C.TIME_UNSET
                pendingDrainChunkBytes = 0
                drainScratch.clear()
                chunksWritten++
                continue
            }

            // 2. Inspect ring state for config barriers, discontinuity boundaries, next PCM chunk, or EOS.
            var applyConfig: PendingConfig? = null
            var applyNonPcmConfig: PendingConfig? = null
            var sendDiscontinuity = false
            var chunkBytes = 0
            var chunkPtsUs = C.TIME_UNSET
            var shouldSendEos = false

            synchronized(ringLock) {
                if (!ringActive) return

                // Apply any queued gapless PCM configuration once every preceding byte has been drained.
                val nextCfg = configChanges.peekFirst()
                if (nextCfg != null && nextCfg.byteOffset <= totalReadBytes) {
                    configChanges.removeFirst()
                    drainSampleRate = nextCfg.sampleRate
                    drainBytesPerFrame = nextCfg.bytesPerFrame
                    applyConfig = nextCfg
                } else if (bufferedBytes == 0) {
                    val nonPcm = pendingNonPcmConfig
                    if (nonPcm != null) {
                        pendingNonPcmConfig = null
                        ringActive = false
                        applyNonPcmConfig = nonPcm
                    } else if (eosQueued) {
                        shouldSendEos = true
                    }
                } else {
                    // Advance active timestamp anchor to the latest anchor <= totalReadBytes.
                    while (anchors.isNotEmpty() && anchors.peekFirst()!!.byteOffset <= totalReadBytes) {
                        val next = anchors.removeFirst()
                        activeAnchor = next
                        if (next.discontinuity) {
                            sendDiscontinuity = true
                        }
                    }

                    val bpf = drainBytesPerFrame.coerceAtLeast(1)
                    val sr = drainSampleRate.coerceAtLeast(1)
                    val targetChunkBytes = (((sr.toLong() * CHUNK_DURATION_MS) / 1_000L) * bpf.toLong())
                        .coerceIn(bpf.toLong(), DRAIN_SCRATCH_BYTES.toLong())
                        .toInt()
                        .let { (it / bpf) * bpf }
                        .coerceAtLeast(bpf)

                    var available = bufferedBytes
                    // Stop cleanly at the next gapless format boundary.
                    if (nextCfg != null) {
                        val untilCfg = (nextCfg.byteOffset - totalReadBytes).coerceAtLeast(0L)
                        if (untilCfg < available) available = untilCfg.toInt()
                    }
                    // Stop cleanly before any future discontinuity anchor so samples never mix across it.
                    val futureDisc = anchors.firstOrNull { it.discontinuity }
                    if (futureDisc != null) {
                        val untilDisc = (futureDisc.byteOffset - totalReadBytes).coerceAtLeast(0L)
                        if (untilDisc < available) available = untilDisc.toInt()
                    }

                    val alignedAvailable = (available / bpf) * bpf
                    chunkBytes = minOf(alignedAvailable, targetChunkBytes)
                    if (chunkBytes > 0) {
                        val anchor = activeAnchor
                        chunkPtsUs = if (anchor != null) {
                            anchor.ptsUs + framesToUs(totalReadBytes - anchor.byteOffset, sr, bpf)
                        } else {
                            0L
                        }
                        copyFromRingLocked(chunkBytes)
                        totalReadBytes += chunkBytes
                        bufferedBytes -= chunkBytes
                    }
                }
            }

            applyConfig?.let { cfg ->
                try {
                    delegate.configure(cfg.format, cfg.specifiedBufferSize, cfg.outputChannels)
                } catch (t: Throwable) {
                    handleSinkDrainException(t)
                    return
                }
                continue
            }

            applyNonPcmConfig?.let { cfg ->
                try {
                    delegate.configure(cfg.format, cfg.specifiedBufferSize, cfg.outputChannels)
                } catch (t: Throwable) {
                    handleSinkDrainException(t)
                    return
                }
                return
            }

            if (sendDiscontinuity) {
                delegate.handleDiscontinuity()
            }

            if (chunkBytes > 0) {
                hasPendingDrainChunk = true
                pendingDrainPtsUs = chunkPtsUs
                pendingDrainChunkBytes = chunkBytes
                val consumed = try {
                    delegate.handleBuffer(drainScratch, chunkPtsUs, 1)
                } catch (t: Throwable) {
                    handleSinkDrainException(t)
                    return
                }
                if (!consumed) {
                    maybeRefreshPositionOnSinkThread()
                    if (playing) scheduleDrain(DRAIN_POLL_MS)
                    return
                }
                hasPendingDrainChunk = false
                pendingDrainPtsUs = C.TIME_UNSET
                pendingDrainChunkBytes = 0
                drainScratch.clear()
                chunksWritten++
                continue
            }

            if (shouldSendEos) {
                try {
                    delegate.playToEndOfStream()
                    eosForwarded = true
                } catch (t: Throwable) {
                    handleSinkDrainException(t, duringEos = true)
                    return
                }
                if (!delegate.isEnded() && playing) {
                    scheduleDrain(DRAIN_POLL_MS)
                }
                return
            }

            // Nothing left in the ring buffer right now.
            if (chunksWritten > 0) maybeRefreshPositionOnSinkThread()
            return
        }

        if (chunksWritten > 0) maybeRefreshPositionOnSinkThread()
        // More bytes remain and delegate is still accepting: yield to Looper so control messages stay instant.
        if (!released && hasBufferedWork()) {
            scheduleDrain(0L)
        }
    }

    private fun copyFromRingLocked(length: Int) {
        val view = consumerView ?: return
        if (drainScratch.capacity() < length) {
            drainScratch = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder())
        }
        drainScratch.clear()
        val cap = ringCapacity
        val firstLen = minOf(length, cap - readPos)
        view.limit(readPos + firstLen)
        view.position(readPos)
        drainScratch.put(view)
        val secondLen = length - firstLen
        if (secondLen > 0) {
            view.limit(secondLen)
            view.position(0)
            drainScratch.put(view)
            readPos = secondLen
        } else {
            readPos = (readPos + firstLen) % cap
        }
        drainScratch.flip()
    }

    private fun copyIntoRingLocked(src: ByteBuffer, length: Int) {
        val view = producerView ?: return
        val cap = ringCapacity
        val firstLen = minOf(length, cap - writePos)
        val origLimit = src.limit()
        src.limit(src.position() + firstLen)
        view.limit(writePos + firstLen)
        view.position(writePos)
        view.put(src)
        val secondLen = length - firstLen
        if (secondLen > 0) {
            src.limit(src.position() + secondLen)
            view.limit(secondLen)
            view.position(0)
            view.put(src)
            writePos = secondLen
        } else {
            writePos = (writePos + firstLen) % cap
        }
        src.limit(origLimit)
    }

    private fun hasBufferedWork(): Boolean = synchronized(ringLock) {
        ringActive && (bufferedBytes > 0 || configChanges.isNotEmpty() || pendingNonPcmConfig != null || eosQueued)
    }

    private fun handleSinkDrainException(t: Throwable, duringEos: Boolean = false) {
        pendingError.compareAndSet(null, t)
        val isRecoverable = when (t) {
            is AudioSink.InitializationException -> t.isRecoverable
            is AudioSink.WriteException -> t.isRecoverable
            else -> false
        }
        if (duringEos) {
            if (t is Exception) {
                runCatching { sinkListener?.onAudioSinkError(t) }
            }
            if (!isRecoverable) {
                eosFailed = true
                return
            }
        }
        if (isRecoverable && playing) {
            scheduleDrain(DRAIN_POLL_MS)
        }
    }

    // ------------------------------------------------------------------ AudioSink API

    override fun setListener(listener: AudioSink.Listener) {
        val callerLooper = Looper.myLooper()?.takeIf { it !== sinkLooper }
        val wrapped = MarshallingListener(listener, callerLooper?.let(::Handler))
        postToSinkThread {
            sinkListener = wrapped
            delegate.setListener(wrapped)
        }
    }

    override fun setPlayerId(playerId: PlayerId?) {
        postToSinkThread { delegate.setPlayerId(playerId) }
    }

    override fun setClock(clock: Clock) {
        postToSinkThread { delegate.setClock(clock) }
    }

    override fun supportsFormat(format: Format): Boolean =
        runOnSinkThread(false) { delegate.supportsFormat(format) }

    override fun getFormatSupport(format: Format): Int =
        runOnSinkThread(AudioSink.SINK_FORMAT_UNSUPPORTED) { delegate.getFormatSupport(format) }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        runOnSinkThread(AudioOffloadSupport.DEFAULT_UNSUPPORTED) { delegate.getFormatOffloadSupport(format) }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val delegateSourceEnded = if (ringActive) {
            sourceEnded && eosForwarded && isRingDrained()
        } else {
            sourceEnded
        }
        // Avoid blocking ExoPlayer's playback/decoder thread on a CountDownLatch 50-100x/sec
        // while steady PCM playback is running: extrapolate from the sink thread's recent hardware
        // playhead snapshot and refresh asynchronously on sinkThread.
        if (ringActive && playing && !delegateSourceEnded && !released) {
            val snap = positionSnapshot
            val gen = flushGeneration
            if (snap != null && snap.generation == gen && snap.advancing) {
                val ageNs = (System.nanoTime() - snap.sampledAtNs).coerceAtLeast(0L)
                if (ageNs <= POSITION_SNAPSHOT_MAX_AGE_NS) {
                    if (ageNs >= POSITION_REFRESH_INTERVAL_NS && positionRefreshPending.compareAndSet(false, true)) {
                        if (!sinkHandler.post(positionRefreshRunnable)) positionRefreshPending.set(false)
                    }
                    val deltaUs = ((ageNs / 1_000L) * snap.speed).toLong()
                    return snap.positionUs + deltaUs
                }
            }
        }
        val pos = runOnSinkThread(AudioSink.CURRENT_POSITION_NOT_SET) {
            delegate.getCurrentPositionUs(delegateSourceEnded)
        }
        if (ringActive && playing && !delegateSourceEnded) {
            recordPositionSnapshot(pos, flushGeneration)
        }
        return pos
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val pcm = isPcmFormat(inputFormat)
        val channelsCopy = outputChannels?.copyOf()
        val bpf = if (pcm) Util.getPcmFrameSize(inputFormat.pcmEncoding, inputFormat.channelCount) else 0

        val deferOnRing = synchronized(ringLock) {
            val hasQueuedPcm = ringActive && (bufferedBytes > 0 || hasPendingDrainChunk)
            if (hasQueuedPcm) {
                if (pcm) {
                    val required = computeRingBytes(inputFormat.sampleRate, bpf)
                    if (ringBuffer == null) ensureRingBufferLocked(required)
                    producerSampleRate = inputFormat.sampleRate
                    producerBytesPerFrame = bpf
                    forceNextAnchor = true
                    eosQueued = false
                    eosForwarded = false
                    eosFailed = false
                    configChanges.addLast(
                        PendingConfig(
                            byteOffset = totalWrittenBytes,
                            format = inputFormat,
                            specifiedBufferSize = specifiedBufferSize,
                            outputChannels = channelsCopy,
                            sampleRate = inputFormat.sampleRate,
                            bytesPerFrame = bpf,
                        ),
                    )
                } else {
                    pendingNonPcmConfig = PendingConfig(
                        byteOffset = totalWrittenBytes,
                        format = inputFormat,
                        specifiedBufferSize = specifiedBufferSize,
                        outputChannels = channelsCopy,
                        sampleRate = inputFormat.sampleRate,
                        bytesPerFrame = 0,
                    )
                }
                true
            } else {
                false
            }
        }

        if (deferOnRing) {
            scheduleDrain(0L)
            return
        }

        // Ring is empty: configure delegate synchronously on sinkThread so any ConfigurationException surfaces immediately.
        runOnSinkThread(Unit) {
            hasPendingDrainChunk = false
            pendingDrainPtsUs = C.TIME_UNSET
            pendingDrainChunkBytes = 0
            drainScratch.clear()
            activeAnchor = null
            delegate.configure(inputFormat, specifiedBufferSize, channelsCopy)
        }

        synchronized(ringLock) {
            resetRingStateLocked()
            pendingError.set(null)
            if (pcm) {
                val required = computeRingBytes(inputFormat.sampleRate, bpf)
                ensureRingBufferLocked(required)
                producerSampleRate = inputFormat.sampleRate
                producerBytesPerFrame = bpf
                drainSampleRate = inputFormat.sampleRate
                drainBytesPerFrame = bpf
                ringActive = true
            } else {
                producerSampleRate = 0
                producerBytesPerFrame = 0
                drainSampleRate = 0
                drainBytesPerFrame = 0
                ringActive = false
            }
        }
    }

    override fun play() {
        playing = true
        runOnSinkThread(Unit) { delegate.play() }
        if (hasBufferedWork() || hasPendingDrainChunk) {
            cancelScheduledDrain()
            scheduleDrain(0L)
        }
    }

    override fun handleDiscontinuity() {
        val buffered = synchronized(ringLock) {
            if (ringActive) {
                discontinuityPending = true
                true
            } else {
                false
            }
        }
        if (!buffered) {
            postToSinkThread { delegate.handleDiscontinuity() }
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (released) return true
        rethrowPendingErrorIfAny()

        if (!ringActive) {
            return runOnSinkThread(false) {
                delegate.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
        }

        val remaining = buffer.remaining()
        if (remaining == 0) return true

        var directPassthrough = false
        val accepted = synchronized(ringLock) {
            if (!ringActive) {
                directPassthrough = true
                return@synchronized false
            }
            if (pendingNonPcmConfig != null) {
                // Waiting for preceding PCM audio to finish draining before switching to non-PCM offload.
                return@synchronized false
            }
            if (remaining > ringCapacity) {
                // Oversized single PCM frame: wait for ring to empty, then hand straight to delegate.
                if (bufferedBytes > 0 || hasPendingDrainChunk) return@synchronized false
                directPassthrough = true
                return@synchronized false
            }
            val freeBytes = ringCapacity - bufferedBytes
            if (freeBytes < remaining) {
                return@synchronized false
            }

            val writeOffset = totalWrittenBytes
            val lastAnchor = anchors.peekLast() ?: activeAnchor
            val sr = producerSampleRate.coerceAtLeast(1)
            val bpf = producerBytesPerFrame.coerceAtLeast(1)
            val anchorRefreshBytes = (sr.toLong() * bpf.toLong()) / 2L // ~500 ms
            val needsAnchor = lastAnchor == null ||
                discontinuityPending ||
                forceNextAnchor ||
                (writeOffset - lastAnchor.byteOffset) >= anchorRefreshBytes ||
                abs(presentationTimeUs - (lastAnchor.ptsUs + framesToUs(writeOffset - lastAnchor.byteOffset, sr, bpf))) > PTS_TOLERANCE_US

            if (needsAnchor) {
                anchors.addLast(
                    TimestampAnchor(
                        byteOffset = writeOffset,
                        ptsUs = presentationTimeUs,
                        discontinuity = discontinuityPending,
                    ),
                )
                discontinuityPending = false
                forceNextAnchor = false
            }

            copyIntoRingLocked(buffer, remaining)
            totalWrittenBytes += remaining
            bufferedBytes += remaining
            eosQueued = false
            eosForwarded = false
            eosFailed = false
            true
        }

        if (directPassthrough) {
            return runOnSinkThread(false) {
                delegate.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
        }

        if (accepted) {
            scheduleDrain(0L)
        }
        return accepted
    }

    override fun playToEndOfStream() {
        if (released) return
        rethrowPendingErrorIfAny()
        val buffered = synchronized(ringLock) {
            if (ringActive) {
                eosQueued = true
                true
            } else {
                false
            }
        }
        if (buffered) {
            scheduleDrain(0L)
        } else {
            runOnSinkThread(Unit) { delegate.playToEndOfStream() }
        }
    }

    private fun isRingDrained(): Boolean = synchronized(ringLock) {
        bufferedBytes == 0 && !hasPendingDrainChunk && configChanges.isEmpty() && pendingNonPcmConfig == null
    }

    override fun isEnded(): Boolean {
        if (released) return true
        if (!ringActive) {
            return runOnSinkThread(true) { delegate.isEnded() }
        }
        val readyForDelegateEnd = synchronized(ringLock) {
            eosQueued && bufferedBytes == 0 && configChanges.isEmpty() && pendingNonPcmConfig == null
        }
        if (!readyForDelegateEnd) return false
        if (eosFailed) return true
        if (!eosForwarded) return false
        return runOnSinkThread(false) { !hasPendingDrainChunk && delegate.isEnded() }
    }

    override fun hasPendingData(): Boolean {
        if (released) return false
        val ringHasData = synchronized(ringLock) {
            ringActive && (bufferedBytes > 0 || configChanges.isNotEmpty() || pendingNonPcmConfig != null)
        }
        if (ringHasData) return true
        return runOnSinkThread(false) { hasPendingDrainChunk || delegate.hasPendingData() }
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        cachedPlaybackParameters = playbackParameters
        positionSnapshot = null
        postToSinkThread { delegate.setPlaybackParameters(playbackParameters) }
    }

    override fun getPlaybackParameters(): PlaybackParameters = cachedPlaybackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        cachedSkipSilence = skipSilenceEnabled
        postToSinkThread { delegate.setSkipSilenceEnabled(skipSilenceEnabled) }
    }

    override fun getSkipSilenceEnabled(): Boolean = cachedSkipSilence

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        cachedAudioAttributes = audioAttributes
        postToSinkThread { delegate.setAudioAttributes(audioAttributes) }
    }

    override fun getAudioAttributes(): AudioAttributes = cachedAudioAttributes

    override fun setAudioSessionId(audioSessionId: Int) {
        postToSinkThread { delegate.setAudioSessionId(audioSessionId) }
    }

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {
        postToSinkThread { delegate.setAuxEffectInfo(auxEffectInfo) }
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        postToSinkThread { delegate.setPreferredDevice(audioDeviceInfo) }
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        postToSinkThread { delegate.setOutputStreamOffsetUs(outputStreamOffsetUs) }
    }

    override fun getAudioTrackBufferSizeUs(): Long =
        runOnSinkThread(C.TIME_UNSET) { delegate.getAudioTrackBufferSizeUs() }

    override fun enableTunnelingV21() {
        tunnelingEnabled = true
        postToSinkThread { delegate.enableTunnelingV21() }
    }

    override fun disableTunneling() {
        tunnelingEnabled = false
        postToSinkThread { delegate.disableTunneling() }
    }

    override fun setOffloadMode(offloadMode: Int) {
        postToSinkThread { delegate.setOffloadMode(offloadMode) }
    }

    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) {
        postToSinkThread { delegate.setOffloadDelayPadding(delayInFrames, paddingInFrames) }
    }

    override fun setVolume(volume: Float) {
        postToSinkThread { delegate.setVolume(volume) }
    }

    override fun pause() {
        playing = false
        positionSnapshot = null
        cancelScheduledDrain()
        runOnSinkThread(Unit) {
            cancelScheduledDrain()
            delegate.pause()
        }
    }

    override fun flush() {
        synchronized(ringLock) {
            resetRingStateLocked()
        }
        pendingError.set(null)
        cancelScheduledDrain()
        runOnSinkThread(Unit) {
            cancelScheduledDrain()
            hasPendingDrainChunk = false
            pendingDrainPtsUs = C.TIME_UNSET
            pendingDrainChunkBytes = 0
            drainScratch.clear()
            activeAnchor = null
            delegate.flush()
        }
    }

    override fun reset() {
        playing = false
        tunnelingEnabled = false
        synchronized(ringLock) {
            resetRingStateLocked()
            ringActive = false
            producerSampleRate = 0
            producerBytesPerFrame = 0
            drainSampleRate = 0
            drainBytesPerFrame = 0
        }
        pendingError.set(null)
        cancelScheduledDrain()
        runOnSinkThread(Unit) {
            cancelScheduledDrain()
            hasPendingDrainChunk = false
            pendingDrainPtsUs = C.TIME_UNSET
            pendingDrainChunkBytes = 0
            drainScratch.clear()
            activeAnchor = null
            delegate.reset()
        }
    }

    override fun release() {
        if (released) return
        playing = false
        cancelScheduledDrain()
        synchronized(ringLock) {
            resetRingStateLocked()
            ringActive = false
        }
        pendingError.set(null)
        runOnSinkThread(Unit, timeoutMs = RELEASE_TIMEOUT_MS) {
            cancelScheduledDrain()
            hasPendingDrainChunk = false
            pendingDrainPtsUs = C.TIME_UNSET
            pendingDrainChunkBytes = 0
            drainScratch.clear()
            activeAnchor = null
            delegate.release()
        }
        released = true
        sinkThread.quitSafely()
    }

    /**
     * Marshals renderer-thread-affine [AudioSink.Listener] callbacks back onto the caller's
     * playback looper asynchronously while forwarding thread-safe dispatcher callbacks directly.
     */
    private class MarshallingListener(
        private val delegate: AudioSink.Listener,
        private val rendererHandler: Handler?,
    ) : AudioSink.Listener {
        private fun onRendererThread(action: () -> Unit) {
            val h = rendererHandler
            if (h == null || Looper.myLooper() === h.looper) action() else h.post(action)
        }

        override fun onPositionDiscontinuity() = onRendererThread { delegate.onPositionDiscontinuity() }

        override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) =
            delegate.onPositionAdvancing(playoutStartSystemTimeMs)

        override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
            delegate.onUnderrun(bufferSize, bufferSizeMs, elapsedSinceLastFeedMs)

        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
            delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)

        override fun onOffloadBufferEmptying() = delegate.onOffloadBufferEmptying()

        override fun onOffloadBufferFull() = delegate.onOffloadBufferFull()

        override fun onAudioSinkError(audioSinkError: Exception) = delegate.onAudioSinkError(audioSinkError)

        override fun onAudioCapabilitiesChanged() = onRendererThread { delegate.onAudioCapabilitiesChanged() }

        override fun onAudioTrackInitialized(audioTrackConfig: AudioSink.AudioTrackConfig) =
            delegate.onAudioTrackInitialized(audioTrackConfig)

        override fun onAudioTrackReleased(audioTrackConfig: AudioSink.AudioTrackConfig) =
            delegate.onAudioTrackReleased(audioTrackConfig)

        override fun onSilenceSkipped() = onRendererThread { delegate.onSilenceSkipped() }

        override fun onAudioSessionIdChanged(audioSessionId: Int) =
            delegate.onAudioSessionIdChanged(audioSessionId)
    }

    companion object {
        /** 12 seconds of decoded PCM buffered off-heap ahead of AudioTrack's deep buffer (~14-15 s total). */
        const val DEFAULT_BUFFER_DURATION_MS = 12_000L

        /** 12 s of 48 kHz stereo 16-bit PCM: fits both 44.1 kHz and 48 kHz stereo without reallocation. */
        private const val DEFAULT_RING_BYTES = 2_304_000
        private const val MIN_RING_BYTES = 262_144
        private const val MAX_RING_BYTES = 6 * 1024 * 1024

        /** 80 ms chunks halve JNI/AudioTrack write overhead while keeping EQ/Spatial/BeatSync responsive. */
        private const val CHUNK_DURATION_MS = 80L
        private const val DRAIN_SCRATCH_BYTES = 64 * 1024
        private const val DRAIN_POLL_MS = 20L
        /** Burst up to 16 chunks (~1.28 s) per Looper pass to keep AudioTrack pinned at 100% full. */
        private const val MAX_CHUNKS_PER_PASS = 16
        private const val POSITION_REFRESH_INTERVAL_NS = 40_000_000L
        private const val POSITION_SNAPSHOT_MAX_AGE_NS = 500_000_000L
        private const val PTS_TOLERANCE_US = 2_000L
        private const val RELEASE_TIMEOUT_MS = 1_500L
    }
}
