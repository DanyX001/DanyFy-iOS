package com.music.spotui.di

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offload is allowed only when playback needs no processing from the local player. */
class LocalOffloadTest {
    private fun allowed(
        eqFlat: Boolean = true,
        spatial: Float? = null,
        crossfade: Int = 0,
        speed: Float = 1f,
        skip: Boolean = false,
    ) =
        LocalOffload.allowed(eqFlat, spatial, crossfade, speed, skip)

    @Test fun plainPlaybackIsOffloaded() = assertTrue(allowed())

    @Test fun anyStageOfOursKeepsTheAudioHere() {
        assertFalse(allowed(eqFlat = false))
        assertFalse(allowed(spatial = 1.6f))
        assertFalse(allowed(crossfade = 6))
        assertFalse(allowed(speed = 1.25f))
        assertFalse(allowed(skip = true))
        assertTrue(allowed(spatial = 1f))
    }
}
