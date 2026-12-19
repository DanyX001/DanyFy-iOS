/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.app.Application
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppForegroundIdleTest {
    @Test
    fun optionalWorkLeavesPlaybackAndTheBackgroundClear() = runTest {
        AppForeground.onBackground()
        setPlaying(false)
        var starts = 0
        var completions = 0
        val load = launch {
            AppForeground.runWhenIdle(500) {
                starts++
                delay(1_000)
                completions++
            }
        }
        try {
            advanceTimeBy(1_000)
            assertEquals(0, starts)

            AppForeground.onForeground()
            advanceTimeBy(501)
            assertEquals(1, starts)
            setPlaying(true)
            advanceTimeBy(2_000)
            assertEquals(1, starts)
            assertEquals(0, completions)

            setPlaying(false)
            advanceTimeBy(501)
            assertEquals(2, starts)
            AppForeground.onBackground()
            advanceTimeBy(2_000)
            assertEquals(0, completions)

            AppForeground.onForeground()
            advanceTimeBy(1_501)
            runCurrent()
            assertEquals(3, starts)
            assertEquals(1, completions)
            load.join()
        } finally {
            load.cancel()
            AppForeground.onBackground()
            setPlaying(false)
        }
    }

    private fun setPlaying(playing: Boolean) {
        Graph.currentSongState.updatePlayingState(playing)
        Snapshot.sendApplyNotifications()
    }
}
