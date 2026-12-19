/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.immersive.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.danyfy.engine.R
import com.music.spotui.data.preferences.Look
import com.music.spotui.di.Graph
import com.music.spotui.ui.components.ProvideWindowSize
import com.music.spotui.ui.immersive.components.ImmersivePressIndication
import com.music.spotui.ui.look.LocalLook
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.theme.SpotuiTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-port-xxhdpi", application = Application::class)
class ImmersivePlayerDismissTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun openPlayer() {
        Graph.init(ApplicationProvider.getApplicationContext())
        rule.setContent {
            SpotuiTheme {
                CompositionLocalProvider(
                    LocalLook provides Look.IMMERSIVE,
                    LocalIndication provides ImmersivePressIndication,
                ) {
                    ProvideWindowSize {
                        Box(Modifier.fillMaxSize()) { ImmersivePlayerOverlay(rememberNavController()) }
                    }
                }
            }
        }
        rule.runOnIdle { PlayerSheet.show() }
        rule.mainClock.advanceTimeBy(1_000)
    }

    @After
    fun closePlayer() {
        rule.runOnIdle { PlayerSheet.close() }
    }

    @Test
    fun swipeAboveArtworkDismissesPlayer() {
        swipeInGap(aboveArtwork = true, distanceDp = 160f)
        rule.runOnIdle { assertFalse(PlayerSheet.open.value) }
    }

    @Test
    fun swipeBelowArtworkDismissesPlayer() {
        swipeInGap(aboveArtwork = false, distanceDp = 160f)
        rule.runOnIdle { assertFalse(PlayerSheet.open.value) }
    }

    @Test
    fun shortPullBelowArtworkKeepsPlayerOpen() {
        swipeInGap(aboveArtwork = false, distanceDp = 40f)
        rule.runOnIdle { assertTrue(PlayerSheet.open.value) }
    }

    @Test
    fun bounceBackAfterShortPullKeepsCoveredFalseUntilSettled() {
        rule.runOnIdle { assertTrue("Settled open player must report covered=true", PlayerSheet.covered.value) }
        val artwork = rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val start = Offset(artwork.center.x, artwork.bottom + 12f * density)

        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(start)
            moveBy(Offset(0f, 50f * density), delayMillis = 80)
        }
        rule.mainClock.advanceTimeByFrame()
        assertFalse("Dragging player sheet down must clear covered", PlayerSheet.covered.value)

        // Release without crossing dismiss threshold: sheet begins bouncing back to 0f.
        rule.onRoot().performTouchInput { up() }
        rule.mainClock.advanceTimeBy(16)
        assertTrue("Short pull must keep player open", PlayerSheet.open.value)
        assertFalse("covered must stay false mid-bounce while mini-player behind it is still visible", PlayerSheet.covered.value)

        // After the bounce-back spring settles back at 0f, covered flips back to true.
        rule.mainClock.advanceTimeBy(900)
        assertTrue("Player must remain open after bounce-back", PlayerSheet.open.value)
        assertTrue("covered must return to true once bounce-back settles", PlayerSheet.covered.value)
    }

    @Test
    fun closingPlayerWhileDraggingDoesNotFreezeOverlayOnScreen() {
        rule.runOnIdle {
            assertTrue(PlayerSheet.open.value)
            assertTrue(PlayerSheet.shown.value)
        }
        val artwork = rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val start = Offset(artwork.center.x, artwork.bottom + 12f * density)

        rule.mainClock.autoAdvance = false
        // Drag slightly down (< dismiss threshold) and keep finger held.
        rule.onRoot().performTouchInput {
            down(start)
            moveBy(Offset(0f, 40f * density), delayMillis = 80)
        }
        rule.mainClock.advanceTimeByFrame()
        assertFalse("Dragging must clear covered", PlayerSheet.covered.value)

        // External close (Back button / navigation) fires while finger is still holding the sheet.
        rule.runOnUiThread { PlayerSheet.close() }
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(32)

        // User lifts finger after close already started.
        rule.onRoot().performTouchInput { up() }
        rule.mainClock.advanceTimeBy(1_500)

        assertFalse("PlayerSheet.open must stay false", PlayerSheet.open.value)
        assertFalse("Player overlay must finish closing and NOT freeze on screen", PlayerSheet.shown.value)
        assertFalse("PlayerSheet.covered must stay false after close", PlayerSheet.covered.value)
        rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun regrabbingMidBounceAndDraggingPastThresholdDismissesPlayer() {
        val artwork = rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val start = Offset(artwork.center.x, artwork.bottom + 12f * density)

        rule.mainClock.autoAdvance = false
        // Short pull + release -> bounce-back begins.
        rule.onRoot().performTouchInput {
            down(start)
            moveBy(Offset(0f, 50f * density), delayMillis = 80)
            up()
        }
        rule.mainClock.advanceTimeBy(48)
        assertTrue(PlayerSheet.open.value)
        assertFalse("covered must stay false mid-bounce", PlayerSheet.covered.value)

        // Re-grab mid-bounce and drag past dismiss threshold.
        rule.onRoot().performTouchInput {
            down(start)
            moveBy(Offset(0f, 180f * density), delayMillis = 120)
            up()
        }
        rule.mainClock.advanceTimeBy(1_500)
        assertFalse("Re-grabbed drag past threshold must close player", PlayerSheet.open.value)
        assertFalse("Player overlay must unmount after re-grab dismiss", PlayerSheet.shown.value)
        assertFalse("covered must be false after dismiss", PlayerSheet.covered.value)
    }

    @Test
    fun closingPlayerMidBounceBackUnmountsOverlayCleanly() {
        val artwork = rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val start = Offset(artwork.center.x, artwork.bottom + 12f * density)

        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(start)
            moveBy(Offset(0f, 50f * density), delayMillis = 80)
            up()
        }
        rule.mainClock.advanceTimeBy(32)
        assertTrue(PlayerSheet.open.value)
        assertFalse("covered must stay false mid-bounce", PlayerSheet.covered.value)

        // Close mid-bounce (e.g. Back button pressed while sheet is springing back to 0f).
        rule.runOnUiThread { PlayerSheet.close() }
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(1_500)

        assertFalse(PlayerSheet.open.value)
        assertFalse("Overlay must finish closing after mid-bounce close", PlayerSheet.shown.value)
        assertFalse("covered must stay false after mid-bounce close", PlayerSheet.covered.value)
        rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun artworkFollowsTheSamePathForLyricsAndQueue() {
        val artwork = rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true)
        val full = artwork.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        rule.mainClock.autoAdvance = false
        val frames = listOf(16L, 64L, 80L, 96L, 160L, 192L)
        fun motion(button: Int) = buildList {
            rule.onNodeWithContentDescription(rule.activity.getString(button), useUnmergedTree = true).performClick()
            for (elapsed in frames) {
                rule.mainClock.advanceTimeBy(elapsed)
                add(artwork.fetchSemanticsNode().boundsInRoot)
            }
            artwork.performClick()
            rule.mainClock.advanceTimeBy(700)
            assertEquals(full, artwork.fetchSemanticsNode().boundsInRoot)
        }

        val queue = motion(R.string.immersive_player_queue)
        val lyrics = motion(R.string.immersive_player_lyrics)
        assertEquals(queue, lyrics)
        assertTrue(lyrics.first().height > lyrics.last().height)
        assertTrue(lyrics.first().top > lyrics.last().top)
    }

    @Test
    fun pressingPlayLeavesTheArtworkBackdropVisibleThroughTheButton() {
        val play = rule.onNodeWithContentDescription(rule.activity.getString(R.string.immersive_player_play), useUnmergedTree = true)
        val bounds = play.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val x = bounds.left.toInt() + 2
        val y = bounds.top.toInt() + 2
        rule.mainClock.autoAdvance = false
        val before = rule.onRoot().captureToImage().toPixelMap()[x, y]
        play.performTouchInput { down(center) }
        rule.mainClock.advanceTimeByFrame()
        val pressed = rule.onRoot().captureToImage().toPixelMap()[x, y]
        play.performTouchInput { cancel() }
        assertEquals(before, pressed)
    }

    @Test
    fun portraitLyricsControlsAutoHideAndReturnToTheSamePositionOnTap() {
        rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true).assertIsDisplayed()
        rule.mainClock.autoAdvance = false
        val lyricsButton = rule.activity.getString(R.string.immersive_player_lyrics)
        rule.onNodeWithContentDescription(lyricsButton, useUnmergedTree = true).performClick()
        rule.mainClock.advanceTimeBy(800)
        val play = rule.onNodeWithContentDescription(rule.activity.getString(R.string.immersive_player_play), useUnmergedTree = true)
        val original = play.assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        rule.mainClock.advanceTimeBy(2_400)
        play.assertDoesNotExist()
        rule.onRoot().performTouchInput { click(original.center) }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(original, play.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun pressedImmersiveActionDoesNotFlashAWhiteBackground() {
        val play = rule.onNodeWithContentDescription(
            rule.activity.getString(R.string.immersive_player_play), useUnmergedTree = true,
        )
        val bounds = play.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val x = bounds.left.toInt() + 2
        val y = bounds.top.toInt() + 2
        rule.mainClock.autoAdvance = false
        val before = rule.onRoot().captureToImage().toPixelMap()[x, y]
        play.performTouchInput { down(center) }
        rule.mainClock.advanceTimeByFrame()
        val pressed = rule.onRoot().captureToImage().toPixelMap()[x, y]
        play.performTouchInput { cancel() }
        assertEquals(before, pressed)
    }

    private fun swipeInGap(aboveArtwork: Boolean, distanceDp: Float) {
        val artwork = rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val y = if (aboveArtwork) artwork.top - 24f * density else artwork.bottom + 12f * density
        rule.onRoot().performTouchInput {
            val start = Offset(artwork.center.x, y)
            swipe(start, start + Offset(0f, distanceDp * density), durationMillis = 750)
        }
    }
}
