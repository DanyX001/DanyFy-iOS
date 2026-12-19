// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
package com.danyfy.engine.android

import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.DefaultAudioTrackProvider

/**
 * Configures Media3's PCM [AudioTrack] for deep-buffer hardware mixing (`PERFORMANCE_MODE_POWER_SAVING`)
 * sized so two concurrent crossfade tracks stay inside AudioFlinger's 1 MB per-process shared heap
 * while surviving multi-second GC/scheduling pauses in the app process.
 */
@UnstableApi
object PcmAudioOutput {
    /**
     * Out-of-process AudioFlinger deep-buffer sizes:
     * - Single track (no crossfade) on SDK 31+ (where `setStartThresholdInFrames` keeps startup at 250 ms):
     *   3.6 s (~635 KB at 44.1 kHz / ~691 KB at 48 kHz), surviving multi-second app-process freezes/GC.
     * - Crossfade (two concurrent tracks) on SDK 31+: 2.4 s per track (~423 KB × 2 = 846 KB < 1 MB heap).
     * - SDK 26-30 (no start-threshold API): 2.4 s single-track / 2.0 s crossfade for snappy startup.
     */
    internal const val SINGLE_TRACK_PCM_BUFFER_DURATION_US = 3_600_000
    internal const val CROSSFADE_PCM_BUFFER_DURATION_US = 2_400_000
    internal const val LEGACY_MIN_PCM_BUFFER_DURATION_US = 2_000_000
    internal const val MAX_PCM_BUFFER_DURATION_US = 4_000_000

    /** 250 ms playback start threshold so startup and seeks stay snappy while the full buffer fills behind it. */
    internal const val START_THRESHOLD_MS = 250

    /** Set true whenever user crossfade > 0s so two overlapping AudioTracks stay inside AudioFlinger's 1 MB heap. */
    @Volatile var crossfadeActive: Boolean = false

    @Volatile private var recoveringUntilMs = 0L
    val recovering: Boolean get() = SystemClock.elapsedRealtime() < recoveringUntilMs

    /** Human-readable summary of the most recently created PCM AudioTrack for underrun diagnostics. */
    @Volatile var lastTrackInfo: String = "uninitialized"
        private set

    fun noteUnderrun() {
        recoveringUntilMs = SystemClock.elapsedRealtime() + 10_000L
    }

    internal fun targetBufferDurationUs(crossfade: Boolean, sdkInt: Int = Build.VERSION.SDK_INT): Int = when {
        sdkInt >= 31 && !crossfade -> SINGLE_TRACK_PCM_BUFFER_DURATION_US
        sdkInt >= 31 && crossfade -> CROSSFADE_PCM_BUFFER_DURATION_US
        !crossfade -> CROSSFADE_PCM_BUFFER_DURATION_US
        else -> LEGACY_MIN_PCM_BUFFER_DURATION_US
    }

    private val singleTrackSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
        .setMinPcmBufferDurationUs(SINGLE_TRACK_PCM_BUFFER_DURATION_US)
        .setMaxPcmBufferDurationUs(MAX_PCM_BUFFER_DURATION_US)
        .build()

    private val crossfadeSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
        .setMinPcmBufferDurationUs(CROSSFADE_PCM_BUFFER_DURATION_US)
        .setMaxPcmBufferDurationUs(CROSSFADE_PCM_BUFFER_DURATION_US + 250_000)
        .build()

    private val legacySizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
        .setMinPcmBufferDurationUs(LEGACY_MIN_PCM_BUFFER_DURATION_US)
        .setMaxPcmBufferDurationUs(2_500_000)
        .build()

    val bufferSizeProvider = DefaultAudioSink.AudioTrackBufferSizeProvider {
        minBufferSizeInBytes, encoding, outputMode, pcmFrameSize, sampleRate, bitrate, maxAudioTrackPlaybackSpeed ->
        val delegate = when (targetBufferDurationUs(crossfadeActive)) {
            SINGLE_TRACK_PCM_BUFFER_DURATION_US -> singleTrackSizeProvider
            CROSSFADE_PCM_BUFFER_DURATION_US -> crossfadeSizeProvider
            else -> legacySizeProvider
        }
        delegate.getBufferSizeInBytes(
            minBufferSizeInBytes, encoding, outputMode, pcmFrameSize, sampleRate, bitrate, maxAudioTrackPlaybackSpeed,
        )
    }

    private val deepBufferTrackProvider = object : DefaultAudioTrackProvider() {
        override fun customizeAudioTrackBuilder(builder: AudioTrack.Builder): AudioTrack.Builder {
            if (Build.VERSION.SDK_INT >= 26) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
            }
            return builder
        }
    }

    private fun safeFallbackConfig(config: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig): androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig {
        val frameBytes = Util.getPcmFrameSize(config.encoding, Integer.bitCount(config.channelConfig).coerceAtLeast(1)).coerceAtLeast(4)
        val safe2s = ((config.sampleRate.toLong() * 2L) * frameBytes).toInt().coerceAtLeast(frameBytes * 64)
        val clamped = minOf(config.bufferSize, safe2s)
        return androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig(
            config.encoding, config.sampleRate, config.channelConfig, config.tunneling, config.offload, clamped,
        )
    }

    val trackProvider = DefaultAudioSink.AudioTrackProvider { config, attributes, sessionId, context ->
        val useDeepBuffer = shouldUseDeepBuffer(config)
        val track = if (useDeepBuffer) {
            try {
                deepBufferTrackProvider.getAudioTrack(config, attributes, sessionId, context)
            } catch (_: Throwable) {
                try {
                    deepBufferTrackProvider.getAudioTrack(safeFallbackConfig(config), attributes, sessionId, context)
                } catch (_: Throwable) {
                    DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionId, context)
                }
            }
        } else {
            DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionId, context)
        }
        if (useDeepBuffer) {
            var appliedStartFrames = -1
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching {
                    val threshold = startThresholdFrames(config.sampleRate, track.bufferSizeInFrames)
                    track.setStartThresholdInFrames(threshold)
                    appliedStartFrames = threshold
                }
            }
            val frames = runCatching { track.bufferSizeInFrames }.getOrDefault(0)
            val actualMs = if (config.sampleRate > 0 && frames > 0) (frames * 1_000L) / config.sampleRate else -1L
            val perfMode = if (Build.VERSION.SDK_INT >= 26) {
                when (runCatching { track.performanceMode }.getOrDefault(-1)) {
                    AudioTrack.PERFORMANCE_MODE_POWER_SAVING -> "deep-buffer"
                    AudioTrack.PERFORMANCE_MODE_LOW_LATENCY -> "low-latency"
                    AudioTrack.PERFORMANCE_MODE_NONE -> "normal"
                    else -> "unknown"
                }
            } else {
                "legacy"
            }
            lastTrackInfo = "${actualMs}ms (${frames}f, $perfMode, start=${appliedStartFrames}f)"
        }
        track
    }

    internal fun shouldUseDeepBuffer(config: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig): Boolean =
        Build.VERSION.SDK_INT >= 26 &&
            !config.offload &&
            !config.tunneling &&
            Util.isEncodingLinearPcm(config.encoding)

    internal fun startThresholdFrames(sampleRate: Int, bufferFrames: Int): Int {
        val target = ((sampleRate.toLong() * START_THRESHOLD_MS) / 1_000L).toInt()
        return target.coerceIn(1, bufferFrames.coerceAtLeast(1))
    }
}
