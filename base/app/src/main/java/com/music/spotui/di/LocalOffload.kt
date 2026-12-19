package com.music.spotui.di

/** When the local player may hand its audio to the phone's DSP (see LocalPlayer.offload); pure, unit-tested. */
internal object LocalOffload {
    /**
     * Only when no stage of ours changes the samples, as Media3 leaves them out in offload:
     * the equalizer off or flat, no spatial width (null or 1), the crossfade off, the
     * speed at 1, no silence skipping.
     */
    fun allowed(
        eqFlat: Boolean,
        spatialWidth: Float?,
        crossfadeSeconds: Int,
        speed: Float,
        skipSilence: Boolean,
    ): Boolean =
        eqFlat && (spatialWidth == null || spatialWidth <= 1f) && crossfadeSeconds <= 0 &&
            speed == 1f && !skipSilence
}
