/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt at edc1e6f.
 * Modified for DanyFy, 2026-10.
 *
 * Changes: the audio engine is the source of the song position.
 */
package com.music.spotui.ui.immersive.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.danyfy.power.EnergySettings
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.look.LyricClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal class LyricsPlayhead(startMs: Long) {
    val clock = mutableLongStateOf(startMs.coerceAtLeast(0))
    private val engine = LyricClock(startMs)
    private var playerJump = SongPlayer.clockJumpSeq

    fun sample(positionMs: Long, moving: Boolean) {
        val jump = SongPlayer.clockJumpSeq
        clock.longValue = engine.frame(positionMs, moving, jumped = jump != playerJump)
        playerJump = jump
    }
}

private const val PAUSED_POLL_MS = 250L
internal const val LYRICS_WORD_FPS = 60
internal const val LYRICS_LINE_FPS = 20

/** Read the same position the transport displays. Freeze when the audio clock stops. */
@Composable
internal fun rememberLyricsPlayhead(
    synced: Boolean,
    playing: Boolean,
    fps: Int,
    position: () -> Long,
    moving: () -> Boolean,
): LyricsPlayhead {
    val latestPosition by rememberUpdatedState(position)
    val latestMoving by rememberUpdatedState(moving)
    val head = remember { LyricsPlayhead(position()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val energy by EnergySettings.state.collectAsStateWithLifecycle()
    val periodNs = 1_000_000_000L / minOf(fps, energy.policy.lyricsFps).coerceAtLeast(1)
    LaunchedEffect(synced, playing, lifecycle, periodNs) {
        if (!synced) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!playing) {
                while (isActive) {
                    head.sample(latestPosition(), moving = false)
                    delay(PAUSED_POLL_MS)
                }
            } else {
                var nextAtNs = Long.MIN_VALUE
                while (isActive) {
                    withFrameNanos { now ->
                        if (now + periodNs / 4 >= nextAtNs) {
                            head.sample(latestPosition(), latestMoving())
                            nextAtNs = if (nextAtNs == Long.MIN_VALUE || now - nextAtNs > periodNs) {
                                now + periodNs
                            } else {
                                nextAtNs + periodNs
                            }
                        }
                    }
                    if (periodNs > 20_000_000L) delay(periodNs / 1_000_000L - 4)
                }
            }
        }
    }
    return head
}
