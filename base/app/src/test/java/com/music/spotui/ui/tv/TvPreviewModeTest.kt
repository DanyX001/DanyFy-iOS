package com.music.spotui.ui.tv

import android.app.Application
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danyfy.engine.R
import com.github.takahirom.roborazzi.captureRoboImage
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.di.BeatHapticsEngine
import com.music.spotui.ui.immersive.player.ImmersivePlayerActions
import com.music.spotui.ui.immersive.player.ImmersivePlayerState
import com.music.spotui.ui.immersive.player.ImmersiveRepeat
import com.music.spotui.ui.look.MeshPalette
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w840dp-h390dp-land-xhdpi", application = Application::class)
class TvPreviewModeTest {
    @get:Rule val rule = createComposeRule()

    @After
    fun tearDown() {
        val ctx = RuntimeEnvironment.getApplication()
        Tv.setPreview(ctx, false)
        Tv.resetForTest()
        TvCaps.setForTest(tvHardware = false, weak = false)
        BeatHapticsEngine.resetStateForTest()
    }

    @Test
    fun previewToggleActivatesTvModePausesBeatHapticsAndPersistsCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        Tv.resetForTest()
        BeatHapticsEngine.isTvDevice = { Tv.isTv(ctx) }

        assertFalse(Tv.isRealTv(ctx))
        assertFalse(Tv.isPreview(ctx))
        assertFalse(Tv.isTv(ctx))

        // On phone normally, Beat Haptics can activate.
        BeatHapticsEngine.configure(enabled = true, mode = "rhythm_hybrid", extensionId = "io.danyfy.beathaptics")
        assertTrue(BeatHapticsEngine.enabled)
        assertTrue(BeatHapticsEngine.needsPcm)

        // Turning TV preview ON enables TV mode while keeping isRealTv false and immediately stops haptics.
        Tv.setPreview(ctx, true)
        assertFalse(Tv.isRealTv(ctx))
        assertTrue(Tv.isPreview(ctx))
        assertTrue(Tv.isTv(ctx))
        assertFalse(BeatHapticsEngine.enabled)
        assertFalse(BeatHapticsEngine.needsPcm)

        // Trying to turn haptics back on while previewing TV is rejected.
        BeatHapticsEngine.configure(enabled = true, mode = "rhythm_hybrid", extensionId = "io.danyfy.beathaptics")
        assertFalse(BeatHapticsEngine.enabled)

        // Persists across cold init.
        Tv.resetForTest()
        Tv.init(ctx)
        assertTrue(Tv.preview)
        assertTrue(Tv.isPreview(ctx))

        // Exiting preview returns cleanly to phone mode and restores Beat Haptics support.
        Tv.setPreview(ctx, false)
        assertFalse(Tv.isPreview(ctx))
        assertFalse(Tv.isTv(ctx))
        BeatHapticsEngine.configure(enabled = true, mode = "rhythm_hybrid", extensionId = "io.danyfy.beathaptics")
        assertTrue(BeatHapticsEngine.enabled)
    }

    @Test
    fun phoneLandscapeTvPreviewRendersExitButtonAndFitsCompactPlayer() {
        val ctx = RuntimeEnvironment.getApplication()
        Tv.setPreview(ctx, true)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TvFrame(TvTab.NowPlaying, {}) {
                TvPlayerScreen(
                    state = ImmersivePlayerState(
                        title = "Breathe Deeper",
                        artist = "Tame Impala",
                        playing = true,
                        positionMs = { 74_000L },
                        durationMs = 372_000L,
                        shuffle = true,
                        repeatMode = ImmersiveRepeat.ALL,
                        liked = true,
                    ),
                    actions = ImmersivePlayerActions(),
                    palette = MeshPalette(listOf(Color(0xFF5B2A86), Color(0xFFC04A7A), Color(0xFF1F3B73), Color(0xFFE08A4F))),
                    onArtist = {},
                    onDevices = {},
                ) { _, modifier ->
                    Column(modifier.padding(top = 12.dp)) {
                        listOf("I don't know where I'm going", "But I know I'm on my way", "Breathe deeper, feel the night")
                            .forEachIndexed { i, line ->
                                Text(line, color = Color.White.copy(alpha = if (i == 1) 1f else 0.35f), fontSize = 24.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(vertical = 8.dp))
                            }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/tv-phone-preview-player.png")
    }

    @Test
    fun phoneLandscapeTvPreviewIdleExpandsCoverAndCanvas() {
        val ctx = RuntimeEnvironment.getApplication()
        Tv.setPreview(ctx, true)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TvFrame(TvTab.NowPlaying, {}) {
                TvPlayerScreen(
                    state = ImmersivePlayerState(
                        title = "After Hours",
                        artist = "The Weeknd",
                        playing = true,
                        positionMs = { 94_000L },
                        durationMs = 361_000L,
                        shuffle = false,
                        repeatMode = ImmersiveRepeat.OFF,
                        liked = true,
                    ),
                    actions = ImmersivePlayerActions(),
                    palette = MeshPalette(listOf(Color(0xFF1A225A), Color(0xFF0A1432), Color(0xFF10182E), Color(0xFF2B43A0))),
                    onArtist = {},
                    onDevices = {},
                    initialChromeVisible = false,
                ) { _, modifier ->
                    Column(modifier.padding(top = 12.dp)) {
                        listOf("I want you next to me", "This time I'll never leave", "I wanna share babies")
                            .forEachIndexed { i, line ->
                                Text(line, color = Color.White.copy(alpha = if (i == 1) 1f else 0.35f), fontSize = 26.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(vertical = 8.dp))
                            }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/tv-phone-preview-player-idle.png")
    }

    @Test
    fun realTvStartupDetectAndApplyNeverCrashesBeforeGraphInit() {
        val ctx = RuntimeEnvironment.getApplication()
        shadowOf(ctx.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        assertTrue(Tv.isRealTv(ctx))
        // Must succeed even when Graph.init has not run yet (regression for Beta 1.0.350 startup crash).
        TvCaps.detect(ctx)
        assertTrue(TvCaps.isTvHardware)
        TvCaps.apply(ctx)
        shadowOf(ctx.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
    }

    @Test
    fun weakTvFastPathHomeAndPlayerToggleLyricsCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        TvCaps.setForTest(tvHardware = true, weak = true)
        var toggledState: Boolean? = null
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TvFrame(TvTab.NowPlaying, {}) {
                TvPlayerScreen(
                    state = ImmersivePlayerState(
                        title = "Breathe Deeper",
                        artist = "Tame Impala",
                        playing = true,
                        positionMs = { 74_000L },
                        durationMs = 372_000L,
                    ),
                    actions = ImmersivePlayerActions(),
                    palette = MeshPalette(listOf(Color(0xFF5B2A86), Color(0xFFC04A7A), Color(0xFF1F3B73), Color(0xFFE08A4F))),
                    onArtist = {},
                    onDevices = {},
                    initialLyricsVisible = true,
                    onToggleLyrics = { toggledState = it },
                ) { queue, modifier ->
                    Text(if (queue) "TV_QUEUE_PANEL" else "TV_LYRICS_PANEL", modifier = modifier)
                }
            }
        }
        rule.mainClock.advanceTimeBy(400)
        rule.onNodeWithText("TV_LYRICS_PANEL").assertExists()

        // Toggle lyrics OFF -> lyrics panel disappears completely and cover centers.
        val lyricsDesc = ctx.getString(R.string.immersive_player_lyrics)
        rule.onNodeWithContentDescription(lyricsDesc).performClick()
        rule.mainClock.advanceTimeBy(400)
        assertFalse(toggledState ?: true)
        rule.onAllNodesWithText("TV_LYRICS_PANEL").assertCountEquals(0)
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/tv-player-no-lyrics.png")

        // Toggle lyrics back ON -> lyrics panel reappears.
        rule.onNodeWithContentDescription(lyricsDesc).performClick()
        rule.mainClock.advanceTimeBy(400)
        assertTrue(toggledState ?: false)
        rule.onNodeWithText("TV_LYRICS_PANEL").assertExists()
    }

    @Test
    fun weakTvFastPathHomeBackdropAndShelvesRenderWithoutCrash() {
        TvCaps.setForTest(tvHardware = true, weak = true)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TvFrame(TvTab.Home, {}, profileName = "DanyX001") {
                TvHomeShelves(
                    greeting = "Good evening",
                    feedSections = listOf(
                        HomeSection("Popular radio", listOf(HomeItem.Playlist("Radio 1", "", "", id = "r1"))),
                    ),
                    onOpen = {},
                )
            }
        }
        rule.mainClock.advanceTimeBy(400)
        rule.onNodeWithText("Good evening").assertExists()
        rule.onNodeWithText("Popular radio").assertExists()
    }
}
