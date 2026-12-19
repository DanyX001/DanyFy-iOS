package com.music.spotui.di

import androidx.compose.runtime.snapshotFlow
import com.music.spotui.ui.components.UserTouch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Whether the player activity is on screen. */
object AppForeground {
    @Volatile private var visible = false
    private val _foreground = MutableStateFlow(false)
    private val idleWork = Mutex()

    /** The app is in front. */
    val inForeground: Boolean get() = visible

    /** Reactive foreground flag so UI warmers pause and resume cleanly with activity visibility. */
    val foreground: StateFlow<Boolean> get() = _foreground

    /** The activity came to the front. */
    fun onForeground() {
        visible = true
        _foreground.value = true
    }

    /** The activity went to the background. */
    fun onBackground() {
        visible = false
        _foreground.value = false
    }

    /** Run one optional load after a quiet period. A touch, playback, or leaving cancels it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun runWhenIdle(quietMs: Long, work: suspend () -> Unit) {
        val audioBusy = snapshotFlow { Graph.currentSongState.playingState.value || SongPlayer.isBuffering }
        combine(foreground, UserTouch.lastAt, audioBusy) { onScreen, lastTouch, busy ->
            lastTouch.takeIf { onScreen && !busy }
        }.distinctUntilChanged().transformLatest { idle ->
            if (idle != null) {
                delay(quietMs)
                idleWork.withLock { work() }
                emit(Unit)
            }
        }.first()
    }
}
