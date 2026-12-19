package com.danyfy.engine.android

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * [DefaultRenderersFactory] that leaves Media3's Android 15 (SDK 35+)
 * [androidx.media3.exoplayer.mediacodec.LoudnessCodecController] disabled
 * (`loudnessCodecController = null`).
 *
 * On Android 15 devices, resetting or releasing an active audio decoder invokes
 * `android.media.LoudnessCodecController.removeMediaCodec` into `libmedia_jni.so`.
 * Because the app already performs loudness normalization in DSP, disabling the platform
 * loudness controller avoids SDK 35 codec-teardown calls without affecting audio playback
 * or optional extension renderers.
 */
@OptIn(UnstableApi::class)
open class NoLoudnessRenderersFactory(
    context: Context,
    private val bufferMusicAhead: Boolean = false,
) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) {
            out.add(
                createAudioRenderer(
                    context,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    audioSink,
                    eventHandler,
                    eventListener,
                ),
            )
            return
        }
        val built = ArrayList<Renderer>()
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            built,
        )
        // Construct our replacement after super so its AudioSink.Listener remains registered last.
        val safeRenderer = createAudioRenderer(
            context,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
        )
        var replaced = false
        for (renderer in built) {
            if (renderer is MediaCodecAudioRenderer && !replaced) {
                out.add(safeRenderer)
                replaced = true
            } else {
                out.add(renderer)
            }
        }
        if (!replaced) out.add(0, safeRenderer)
    }

    private fun createAudioRenderer(
        context: Context,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
    ): MediaCodecAudioRenderer = object : MediaCodecAudioRenderer(
        context,
        if (bufferMusicAhead) AacCodecFactory(codecAdapterFactory) else codecAdapterFactory,
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        audioSink,
        /* loudnessCodecController = */ null,
    ) {
        override fun getDurationToProgressUs(
            positionUs: Long,
            elapsedRealtimeUs: Long,
            isOnBufferAvailableListenerRegistered: Boolean,
        ): Long {
            val delayUs = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs, isOnBufferAvailableListenerRegistered)
            // Codec callbacks can wake the player sooner. Keep the audible clock fresh even when AudioTrack is full.
            return if (bufferMusicAhead && state == Renderer.STATE_STARTED) minOf(delayUs, 20_000L) else delayUs
        }
    }
}

/** Give common AAC decoders room to refill the PCM buffer faster than real time. */
@OptIn(UnstableApi::class)
internal class AacCodecFactory(private val delegate: MediaCodecAdapter.Factory) : MediaCodecAdapter.Factory {
    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        val format = configuration.format
        if (format.sampleMimeType != MimeTypes.AUDIO_AAC || format.sampleRate !in 1..48_000 ||
            format.channelCount !in 1..2
        ) return delegate.createAdapter(configuration)

        val key = MediaFormat.KEY_OPERATING_RATE
        val targetRate = 4f * format.sampleRate
        if (configuration.mediaFormat.getFloat(key, 0f) >= targetRate) return delegate.createAdapter(configuration)

        val mediaFormat = MediaFormat(configuration.mediaFormat).apply {
            setFloat(key, targetRate)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        val withHeadroom = MediaCodecAdapter.Configuration.createForAudioDecoding(
            configuration.codecInfo, mediaFormat, format, configuration.crypto, configuration.loudnessCodecController,
        )
        return try {
            delegate.createAdapter(withHeadroom)
        } catch (error: RuntimeException) {
            // A vendor codec can reject the optional operating rate. Retry with Media3's original request.
            if (error !is IllegalArgumentException && error !is MediaCodec.CodecException) throw error
            delegate.createAdapter(configuration)
        }
    }
}
