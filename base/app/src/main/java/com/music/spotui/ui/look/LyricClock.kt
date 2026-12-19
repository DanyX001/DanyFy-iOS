/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/LyricClock.kt at edc1e6f.
 * Modified for DanyFy, 2026-10.
 *
 * Changes: the playback engine supplies the position between its reports.
 * The lyrics clamp small backward jitter in those samples.
 */
package com.music.spotui.ui.look

/** Follows the audio's clock, with a short tolerance for backward report jitter. */
internal class LyricClock(startMs: Long) {
    private var displayedMs = startMs.coerceAtLeast(0)

    fun frame(positionMs: Long, moving: Boolean, jumped: Boolean = false): Long {
        val actual = positionMs.coerceAtLeast(0)
        if (!moving || jumped || actual >= displayedMs || displayedMs - actual > BACKWARD_JITTER_MS) {
            displayedMs = actual
        }
        return displayedMs
    }

    private companion object {
        const val BACKWARD_JITTER_MS = 80L
    }
}
