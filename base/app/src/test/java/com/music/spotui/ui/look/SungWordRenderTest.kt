/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.look

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class SungWordRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(sdk = [29, 30, 35])
    fun reducedMotionKeepsTheGlowOnStationaryLetters() {
        val line = SweptLine(1_000, "MMM        MMM", listOf(
            SweptWord(1_000, 1_400, "MMM"), SweptWord(1_700, 2_100, "MMM"),
        ))
        val clock = mutableLongStateOf(900L)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides true) {
                SweptLyricLine(
                    line = line, clock = clock,
                    style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold),
                    dimAlpha = UNSUNG_ALPHA,
                    modifier = Modifier.width(310.dp).background(Color.Black).testTag("lyrics"),
                    textInset = LYRIC_TEXT_INSET,
                    feather = true,
                )
            }
        }
        val lyrics = rule.onNodeWithTag("lyrics")
        fun frameAt(timeMs: Long): PixelMap {
            rule.runOnIdle { clock.longValue = timeMs }
            return lyrics.captureToImage().toPixelMap()
        }

        val dim = frameAt(900)
        val early = frameAt(1_080)
        val middle = frameAt(1_200)
        val gap = frameAt(1_600)
        val second = frameAt(1_840)
        val lit = frameAt(2_100)
        val sweepFrames = listOf(early, middle, gap, second)
        var firstEarly = 0f
        var firstMiddle = 0f
        var secondGain = 0f
        for (y in 0 until lit.height) for (x in 0 until lit.width) {
            if (lit[x, y].red < 0.01f) {
                for (frame in sweepFrames) {
                    assertTrue("The wave should stay inside the text at ($x, $y)", frame[x, y].red < 0.02f)
                }
            }
            if (x < 125) {
                firstEarly += early[x, y].red - dim[x, y].red
                firstMiddle += middle[x, y].red - dim[x, y].red
                assertTrue(abs(gap[x, y].red - lit[x, y].red) < 0.025f)
            } else {
                assertTrue(
                    "The next word should stay dim at ($x, $y): ${dim[x, y].red} to ${middle[x, y].red}",
                    abs(middle[x, y].red - dim[x, y].red) < 0.025f,
                )
                assertTrue("The next word should stay dim in the gap", abs(gap[x, y].red - dim[x, y].red) < 0.025f)
                secondGain += second[x, y].red - dim[x, y].red
            }
        }
        assertTrue(firstEarly > 20f)
        assertTrue(firstMiddle > firstEarly + 20f)
        assertTrue(secondGain > 20f)
    }

    @Test
    @Config(sdk = [29, 30, 35])
    fun theMotionCrestTravelsAcrossTheWordAndFollowsTheGlowThroughASeek() {
        val line = SweptLine(1_000, "MMM        MMM", listOf(
            SweptWord(1_000, 1_500, "MMM"), SweptWord(1_500, 2_000, "MMM"),
        ))
        val clock = mutableLongStateOf(1_000L)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides false) {
                SweptLyricLine(
                    line = line, clock = clock,
                    style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold),
                    dimAlpha = UNSUNG_ALPHA,
                    modifier = Modifier.width(310.dp).background(Color.Black).testTag("lyrics"),
                    textInset = LYRIC_TEXT_INSET,
                    feather = true,
                )
            }
        }
        val lyrics = rule.onNodeWithTag("lyrics")
        fun frameAt(timeMs: Long): PixelMap {
            rule.runOnIdle { clock.longValue = timeMs }
            return lyrics.captureToImage().toPixelMap()
        }

        fun PixelMap.inkRows(columns: IntRange): IntRange {
            val rows = (0 until height).filter { y -> columns.any { this[it, y].red > 0.2f } }
            return rows.first()..rows.last()
        }

        // Normalizing each column by its ink separates subpixel motion from the varying glow.
        fun PixelMap.inkCenter(x: Int): Float? {
            var ink = 0f
            var weightedY = 0f
            for (y in 0 until height) {
                val brightness = this[x, y].red
                ink += brightness
                weightedY += brightness * y
            }
            return if (ink >= 3f) weightedY / ink else null
        }

        fun peakRise(frame: PixelMap, baseline: PixelMap, columns: IntRange): Float =
            columns.maxOf { x ->
                val before = baseline.inkCenter(x)
                val after = frame.inkCenter(x)
                if (before != null && after != null) before - after else 0f
            }

        val firstWord = 0 until 125
        val nextWord = 125 until 310
        val start = frameAt(1_000)
        val early = frameAt(1_110)
        val middle = frameAt(1_250)
        val late = frameAt(1_390)
        val handoff = frameAt(1_500)
        val nextCrest = frameAt(1_750)
        val rested = frameAt(2_000)

        val firstInk = firstWord.filter { x -> (0 until rested.height).any { y -> rested[x, y].red > 0.2f } }
        val thirdWidth = (firstInk.last() - firstInk.first() + 1) / 3
        val leading = firstInk.first() until firstInk.first() + thirdWidth
        val trailing = firstInk.last() - thirdWidth + 1..firstInk.last()
        val earlyRise = peakRise(early, start, leading)
        val lateRise = peakRise(late, rested, trailing)
        assertTrue("The leading crest should lift subtly ($earlyRise px)", earlyRise in 0.35f..1.45f)
        assertTrue("The trailing crest should lift subtly ($lateRise px)", lateRise in 0.35f..1.45f)
        assertTrue("The crest should leave trailing letters still at first", peakRise(early, start, trailing) < 0.3f)
        assertTrue("The leading letters should settle as the crest passes", peakRise(late, rested, leading) < 0.3f)
        assertEquals(start.inkRows(nextWord), middle.inkRows(nextWord))
        assertEquals(rested.inkRows(firstWord), handoff.inkRows(firstWord))
        assertEquals(rested.inkRows(firstWord), nextCrest.inkRows(firstWord))
        val nextRise = peakRise(nextCrest, rested, nextWord)
        assertTrue("The next word should keep the same subtle lift ($nextRise px)", nextRise in 0.35f..1.55f)

        val sought = frameAt(1_250)
        var brightest = 0f
        for (y in 0 until middle.height) for (x in 0 until middle.width) {
            assertEquals("Seeking back should restore the same frame at ($x, $y)", middle[x, y], sought[x, y])
            if (x in firstWord) brightest = maxOf(brightest, sought[x, y].red)
        }
        assertTrue("The glow should still brighten the crest", brightest > 0.9f)
    }

    @Test
    @Config(sdk = [29, 30, 35])
    fun theSoftCrestTravelsAndFadesWithoutABrightSeam() {
        // One wide glyph makes the two sides of the crest easy to measure.
        val text = "█"
        val line = SweptLine(1_000, text, listOf(SweptWord(1_000, 2_000, text)))
        val clock = mutableLongStateOf(2_000L)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                SweptLyricLine(
                    line = line, clock = clock,
                    style = TextStyle(fontSize = 108.sp),
                    dimAlpha = UNSUNG_ALPHA,
                    modifier = Modifier.width(290.dp).background(Color.Black).testTag("lyrics"),
                    feather = true,
                )
            }
        }
        val lyrics = rule.onNodeWithTag("lyrics")
        val settled = lyrics.captureToImage().toPixelMap()
        val middle = settled.height / 2
        val stroke = (0 until settled.width).filter { settled[it, middle].red >= 0.78f }

        fun frameAt(time: Long): PixelMap {
            rule.runOnIdle { clock.longValue = time }
            return lyrics.captureToImage().toPixelMap()
        }

        var previousCrest = -10.0
        for (time in listOf(1_315L, 1_500L, 1_685L)) {
            val frame = frameAt(time)
            val brightest = stroke.maxOf { frame[it, middle].red }
            assertTrue("The wave should rise above the resting letters at $time ms", brightest > 0.9f)
            val crest = stroke.filter { frame[it, middle].red >= brightest - 0.015f }.average()
            assertTrue("The crest should travel with the lyric cue at $time ms", crest > previousCrest + 8.0)
            previousCrest = crest

            for (x in stroke.drop(1)) {
                val brightness = frame[x, middle].red
                assertTrue("The crest should have smooth edges at $x ($time ms)", abs(brightness - frame[x - 1, middle].red) < 0.07f)
            }
        }

        val ending = frameAt(1_960)
        assertTrue("The crest should settle before the word ends", stroke.maxOf { ending[it, middle].red } < 0.82f)
    }
}
