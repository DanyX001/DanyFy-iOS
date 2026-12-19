/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.tv

import android.app.Application
import com.music.spotui.data.api.AppUpdater
import com.music.spotui.data.api.UpdateCheckState
import com.music.spotui.data.api.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TvUpdaterTest {

    @Test
    fun formatTvUpdateBytesFormatsTotalAndPartial() {
        assertEquals("14.5 MB / 30.0 MB", formatTvUpdateBytes(15_204_352L, 31_457_280L))
        assertEquals("5.0 MB", formatTvUpdateBytes(5_242_880L, -1L))
        assertEquals("", formatTvUpdateBytes(0L, -1L))
    }

    @Test
    fun tvUpdateSubtitleReflectsDownloadingReadyAndAvailableStates() {
        val ctx = RuntimeEnvironment.getApplication()
        val checkState = UpdateCheckState(ctx)
        val release = UpdateChecker.Release("1.0.399", "http://5.252.101.69:8096/", "Fixes", "http://5.252.101.69:8096/downloads/test.apk")

        val available = tvUpdateSubtitle(ctx, release, AppUpdater.State.Idle, checkState)
        assertTrue("Expected version in available subtitle, got: $available", "1.0.399" in available)

        val downloading = tvUpdateSubtitle(ctx, release, AppUpdater.State.Downloading(0.58f, 10_000_000L, 17_000_000L), checkState)
        assertTrue("Expected 58% in downloading subtitle, got: $downloading", "58%" in downloading)

        val paused = tvUpdateSubtitle(ctx, release, AppUpdater.State.Paused(0.42f, 7_000_000L, 17_000_000L), checkState)
        assertTrue("Expected 42% in paused subtitle, got: $paused", "42%" in paused)

        val ready = tvUpdateSubtitle(ctx, release, AppUpdater.State.ReadyToInstall("1.0.399", android.content.Intent()), checkState)
        assertTrue("Expected install hint in ready subtitle, got: $ready", ready.contains("install", ignoreCase = true))

        val failed = tvUpdateSubtitle(ctx, release, AppUpdater.State.Failed("network timeout"), checkState)
        assertEquals("network timeout", failed)
    }

    @Test
    fun openInstallSettingsNeverThrowsWhenNoSettingsHandlerExists() {
        val ctx = RuntimeEnvironment.getApplication()
        // Should cleanly try fallback intents without throwing ActivityNotFoundException on Android TV.
        AppUpdater.openInstallSettings(ctx)
    }
}
