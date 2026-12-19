// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
package com.danyfy.engine.android

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/** Publishes samples of the sink's playback head without extrapolating through silence. */
internal class AudioOutputClock {
    internal class Position(val trackUri: String, val startMs: Long) {
        @Volatile var playedMs = startMs
    }

    @Volatile private var current: Position? = null
    @Volatile var decodedAheadMs = C.TIME_UNSET
    private var rendering: Position? = null
    private var firstMs: Long? = null

    fun expect(trackUri: String, startMs: Long): Position = Position(trackUri, startMs).also { current = it }

    /** Called on the playback looper after the source or seek operation is dispatched. */
    fun activate(position: Position) {
        rendering = position
        firstMs = null
    }

    fun record(positionMs: Long) {
        val position = rendering ?: return
        val baseline = firstMs
        if (baseline == null) firstMs = positionMs
        else if (positionMs > baseline && positionMs > position.playedMs) position.playedMs = positionMs
    }

    fun positionMs(trackUri: String): Long? = current?.takeIf { it.trackUri == trackUri }?.playedMs

    fun started(): Boolean = current?.let { it.playedMs > it.startMs } == true
}

@UnstableApi
internal class ClockedAudioSink(sink: AudioSink, private val outputClock: AudioOutputClock) : ForwardingAudioSink(sink) {
    private var streamOffsetUs = C.TIME_UNSET
    private var lastSubmittedUs = C.TIME_UNSET

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamOffsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val hadAudio = buffer.hasRemaining()
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { consumed ->
            if (hadAudio && consumed) lastSubmittedUs = presentationTimeUs
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val positionUs = super.getCurrentPositionUs(sourceEnded)
        // Estimate the decoded lead from the most recent buffer timestamp and output position.
        outputClock.decodedAheadMs =
            if (lastSubmittedUs == C.TIME_UNSET || positionUs == AudioSink.CURRENT_POSITION_NOT_SET) C.TIME_UNSET
            else (lastSubmittedUs - positionUs).coerceAtLeast(0L) / 1_000L
        if (positionUs != AudioSink.CURRENT_POSITION_NOT_SET && streamOffsetUs != C.TIME_UNSET) {
            outputClock.record((positionUs - streamOffsetUs) / 1_000L)
        }
        return positionUs
    }

    override fun flush() {
        lastSubmittedUs = C.TIME_UNSET
        outputClock.decodedAheadMs = C.TIME_UNSET
        super.flush()
    }
}
