/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.immersive.lyrics

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.di.Graph
import com.music.spotui.ui.immersive.player.PLAYER_GUTTER
import com.music.spotui.ui.immersive.player.lyricsControlsFrost
import com.music.spotui.ui.immersive.player.revealLyricsControlsBelow
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.layerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.rememberLayerBackdrop
import com.music.spotui.ui.look.LYRIC_TEXT_INSET
import com.music.spotui.ui.look.LocalReduceMotion
import com.music.spotui.ui.theme.SpotuiTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

private const val SIMULATED_CONTROLS_HEIGHT_DP = 260

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-port-xxhdpi", application = Application::class)
class ImmersiveLyricsPanelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun initGraph() {
        Graph.init(ApplicationProvider.getApplicationContext())
        rule.mainClock.autoAdvance = false
    }

    @Test
    fun backingVocalsDropBelowTheirLeadThenRetractAsTheNextLineCenters() {
        val position = mutableLongStateOf(1_200L)
        showLyrics(position)
        val panel = rule.onNodeWithTag("focusedLyrics").fetchSemanticsNode().boundsInRoot
        val firstTop = bounds("First lead").top
        assertTrue((firstTop - panel.top) / panel.height in 0.15f..0.21f)
        rule.onNodeWithText("First echo").assertDoesNotExist()
        rule.onNodeWithText("Second echo").assertDoesNotExist()

        movePlayhead(position, 1_700L, 420)
        rule.onNodeWithText("First echo", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(bounds("First echo").top > firstTop)
        val secondBefore = bounds("Second lead").top

        // Once the backing vocal finishes singing (2050 ms), it disappears immediately rather than waiting for the next line (3000 ms).
        movePlayhead(position, 2_100L, 420)
        rule.onNodeWithText("First echo").assertDoesNotExist()
        assertTrue(abs(bounds("First lead").top - firstTop) < 8f * density)

        movePlayhead(position, 2_500L, 200)
        val secondInMotion = bounds("Second lead").top
        assertTrue("The next row should still be travelling after 200 ms", secondInMotion in firstTop..secondBefore)
        rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText("First echo").assertDoesNotExist()
        assertTrue(abs(bounds("Second lead").top - firstTop) < 8f * density)
        rule.onNodeWithText("Second echo").assertDoesNotExist()

        movePlayhead(position, 3_050L, 420)
        rule.onNodeWithText("Second echo", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun wrappedActiveLyricSitsOneTextLineHigherInPortrait() {
        val line = "I see the daylight coming through the window again"
        showLyrics(mutableLongStateOf(1_200L), firstLead = line, panelTop = 124.dp, panelHeight = 758.dp)

        val lyric = bounds(line)
        val panel = rule.onNodeWithTag("focusedLyrics").fetchSemanticsNode().boundsInRoot
        val screen = rule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("Expected a wrapped lyric, height was ${lyric.height / density} dp", lyric.height > 120f * density)
        val inset = 12f * density
        val previousTop = panel.top + inset + (panel.height - 2 * inset) * 0.23f + LYRIC_TEXT_INSET.value * density
        assertEquals("Expected a full 45 sp lyric line of lift at the default font scale", 45f * density, previousTop - lyric.top, 3f)
        val center = (lyric.center.y - screen.top) / screen.height
        assertTrue("Expected the wrapped lyric above the middle, center was $center", center in 0.31f..0.41f)
    }

    @Test
    fun upcomingLyricStaysBlurredThroughScrollUntilItsVocalStarts() {
        val position = mutableLongStateOf(1_200L)
        showLyrics(position)
        movePlayhead(position, 2_500L, 800)
        val before = rule.onRoot().captureToImage().toPixelMap()
        val upcoming = lyricEdgeContrast(before, "Second lead")
        val lead = lyricEdgeContrast(before, "First lead")
        assertTrue("Upcoming lyric should look softer than the current lead", upcoming < lead * 0.6f)

        movePlayhead(position, 3_050L, 800)
        val after = rule.onRoot().captureToImage().toPixelMap()
        val nextActive = lyricEdgeContrast(after, "Second lead")
        assertTrue("Upcoming lyric sharpened early ($upcoming vs $nextActive)", upcoming < nextActive * 0.6f)
    }

    @Test
    fun previousLyricsStaySoftWhenOpeningOnALaterLine() {
        showLyrics(mutableLongStateOf(3_050L))
        val frame = rule.onRoot().captureToImage().toPixelMap()
        val previous = lyricEdgeContrast(frame, "First lead")
        val active = lyricEdgeContrast(frame, "Second lead")
        assertTrue("Previous lyric stayed sharp ($previous vs $active)", previous < active * 0.6f)
    }

    @Test
    fun aTapOverLowerLyricsRevealsControlsAndALowerSwipeStillScrolls() {
        val seeks = mutableListOf<Long>()
        var reveals = 0
        showLyrics(mutableLongStateOf(1_200L), onSeek = { seeks += it }, onReveal = { reveals++ })

        val upper = bounds("First lead")
        val lower = bounds("Fourth lead")
        val panel = rule.onNodeWithTag("focusedLyrics").fetchSemanticsNode().boundsInRoot
        val controlsTop = panel.bottom - SIMULATED_CONTROLS_HEIGHT_DP * density
        assertTrue(upper.center.y < controlsTop)
        assertTrue(lower.center.y >= controlsTop)
        rule.onRoot().performTouchInput { click(lower.center) }
        rule.runOnIdle {
            assertEquals(1, reveals)
            assertTrue(seeks.isEmpty())
        }
        rule.onRoot().performTouchInput { click(upper.center) }
        rule.runOnIdle { assertEquals(listOf(1_000L), seeks) }

        rule.onRoot().performTouchInput {
            swipe(lower.center, lower.center - Offset(0f, 80f * density), durationMillis = 460)
        }
        rule.mainClock.advanceTimeBy(500)
        assertTrue(bounds("First lead").top < upper.top - 40f * density)
        rule.runOnIdle {
            assertEquals(1, reveals)
            assertEquals(listOf(1_000L), seeks)
        }
    }

    @Test
    @Config(sdk = [29, 35])
    fun controlsFrostBlursBothSourcesWithAFeatheredEdgeAndKeepsTheControlsSharp() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                val backdrop = rememberLayerBackdrop()
                Box(Modifier.size(300.dp, 240.dp).testTag("lyricsFrostFixture")) {
                    Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(Color(0xFF602800)))
                    Box(Modifier.fillMaxSize().layerBackdrop(backdrop).drawBehind {
                        drawRect(Color.White, topLeft = Offset(150f, 0f), size = Size(150f, size.height))
                    })
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(110.dp)
                        .lyricsControlsFrost(backdrop))
                    Box(Modifier.align(Alignment.BottomStart).size(24.dp).background(Color.White))
                }
            }
        }
        rule.mainClock.advanceTimeBy(200)
        val pixels = rule.onNodeWithTag("lyricsFrostFixture").captureToImage().toPixelMap()
        assertTrue(pixels[154, 125].blue > 0.95f)
        assertTrue(pixels[154, 132].blue > 0.85f)
        assertTrue(pixels[146, 193].blue > 0.10f)
        assertTrue(pixels[154, 193].blue < 0.55f)
        assertTrue(pixels[40, 193].red > 0.16f)
        assertTrue(pixels[20, 230].blue > 0.95f)
        assertTrue(pixels[26, 230].blue < 0.05f)
    }

    private val density: Float get() = rule.activity.resources.displayMetrics.density

    private fun bounds(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun lyricEdgeContrast(pixels: PixelMap, text: String): Float {
        val bounds = bounds(text)
        val left = bounds.left.toInt().coerceIn(0, pixels.width - 1)
        val right = bounds.right.toInt().coerceAtMost(pixels.width)
        val top = bounds.top.toInt().coerceAtLeast(0)
        val bottom = bounds.bottom.toInt().coerceAtMost(pixels.height)
        var brightest = 0f
        var strongestEdge = 0f
        for (y in top until bottom) {
            var last = pixels[left, y].red
            for (x in left + 1 until right) {
                val value = pixels[x, y].red
                brightest = maxOf(brightest, value)
                strongestEdge = maxOf(strongestEdge, abs(value - last))
                last = value
            }
        }
        assertTrue("Expected visible lyrics for $text at $bounds", brightest > 0f)
        return strongestEdge / brightest
    }

    private fun movePlayhead(position: MutableLongState, time: Long, animationTime: Long) {
        rule.runOnIdle { position.longValue = time }
        // The newly visible vocals need a layout pass before their height can animate.
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(animationTime)
    }

    private fun showLyrics(
        position: MutableLongState,
        onSeek: (Long) -> Unit = {},
        onReveal: (() -> Unit)? = null,
        firstLead: String = "First lead",
        panelTop: Dp = 0.dp,
        panelHeight: Dp = 620.dp,
    ) {
        val lyrics = Lyrics(
            synced = true,
            lines = listOf(
                LyricLine(
                    1_000, firstLead, background = "First echo",
                    backgroundWords = listOf(LyricWord(1_600, 2_050, "First echo")),
                ),
                LyricLine(3_000, "Second lead", background = "Second echo"),
                LyricLine(5_000, "Third lead"),
                LyricLine(7_000, "Fourth lead"),
                LyricLine(9_000, "Last lead"),
            ),
        )
        rule.setContent {
            SpotuiTheme {
                CompositionLocalProvider(LocalReduceMotion provides false) {
                    val controlHeight = with(LocalDensity.current) { SIMULATED_CONTROLS_HEIGHT_DP.dp.roundToPx() }
                    Box(Modifier.fillMaxWidth().padding(top = panelTop).height(panelHeight)
                        .background(Color.Black).testTag("focusedLyrics")) {
                        LyricsList(
                            lyrics = lyrics,
                            trackKey = "fixture",
                            clock = position,
                            modifier = Modifier.fillMaxSize().then(
                                if (onReveal != null) Modifier.revealLyricsControlsBelow({ controlHeight }, onReveal)
                                else Modifier,
                            ),
                            contentPadding = PaddingValues(horizontal = PLAYER_GUTTER, vertical = 12.dp),
                            vm = viewModel(),
                            portraitPlayer = true,
                            onSeek = onSeek,
                        )
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1_000)
    }
}
