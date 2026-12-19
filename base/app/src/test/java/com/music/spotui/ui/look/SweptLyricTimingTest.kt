package com.music.spotui.ui.look

import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Test

/** How long the sweep takes a word to be sung, its end known or not. */
class SweptLyricTimingTest {
    @Test fun aWordWithNoEndDoesNotFillAcrossThePauseAfterIt() {
        // Spotify's word timings: starts only (end = start). "Stay" is followed by 4 s of silence.
        val line = LyricLine(1_000, "Stay here", listOf(LyricWord(1_000, 1_000, "Stay "), LyricWord(5_000, 5_000, "here")))
        val swept = line.toSwept(nextLineMs = 9_000)
        assertEquals(1_700L, swept.words[0].endMs)
        assertEquals(5_700L, swept.words[1].endMs)
        // Fully lit well before the next word, not only as it starts.
        assertEquals(4f, swept.revealedChars(1_700), 0.01f)
    }

    @Test fun aWordWithNoEndStillEndsAtTheNextOneWhenItComesSooner() {
        val line = LyricLine(0, "one two", listOf(LyricWord(0, 0, "one "), LyricWord(300, 0, "two")))
        val swept = line.toSwept(nextLineMs = 400)
        assertEquals(300L, swept.words[0].endMs)
        assertEquals(400L, swept.words[1].endMs)
    }

    @Test fun aKnownEndIsKeptEvenWhenLong() {
        val line = LyricLine(0, "Oh", listOf(LyricWord(0, 3_000, "Oh")))
        assertEquals(3_000L, line.toSwept(nextLineMs = 5_000).words[0].endMs)
    }

    @Test fun theSweepReachesEachWordAtItsCueEvenWhenTimestampsOverlap() {
        val line = SweptLine(500, "one two three", listOf(
            SweptWord(500, 800, "one"), SweptWord(750, 950, "two"), SweptWord(1_200, 1_500, "three"),
        ))
        assertEquals(1.5f, line.revealedChars(625), 0.01f)
        assertEquals(4f, line.revealedChars(750), 0.01f)
        assertEquals(5.5f, line.revealedChars(850), 0.01f)
        assertEquals(7.5f, line.revealedChars(1_075), 0.01f)
        assertEquals(8f, line.revealedChars(1_200), 0.01f)
    }

    @Test fun syllableTimestampsSetThePaceAndHoldTheSweepDuringPauses() {
        val word = SweptWord(1_000, 1_800, "hello", listOf(
            SweptSyllable(1_000, 1_200, 0, 2), SweptSyllable(1_500, 1_800, 2, 5),
        ))
        val line = SweptLine(1_000, word.text, listOf(word))
        assertEquals(1f, line.revealedChars(1_100), 0.01f)
        assertEquals(2f, line.revealedChars(1_350), 0.01f)
        assertEquals(3.5f, line.revealedChars(1_650), 0.01f)
        assertEquals(5f, line.revealedChars(1_800), 0.01f)
    }

    @Test fun theRippleStaysInsideItsCueAndScalesDownForFastWords() {
        val line = SweptLine(1_000, "one two go", listOf(
            SweptWord(1_000, 1_450, "one"),
            SweptWord(1_400, 1_800, "two"),
            SweptWord(1_950, 2_050, "go"),
        ))
        assertEquals(-1, line.wordIndexAt(999))
        assertEquals(0f, line.wordRippleScaleAt(0, 1_000), 0f)
        assertEquals(1f, line.wordRippleScaleAt(0, 1_200), 0f)
        assertEquals(1, line.wordIndexAt(1_400))
        assertEquals(0f, line.wordRippleScaleAt(0, 1_400), 0f)
        assertEquals(0f, line.wordRippleScaleAt(1, 1_400), 0f)
        assertEquals(1, line.wordIndexAt(1_900))
        assertEquals(0f, line.wordRippleScaleAt(1, 1_900), 0f)
        assertEquals(2, line.wordIndexAt(2_000))
        assertEquals(0.5f, line.wordRippleScaleAt(2, 2_000), 0f)
    }

    @Test fun playheadHoldsDuringAStallAndResumesAtTheReportedPosition() {
        val clock = LyricClock(1_000)
        assertEquals(1_016L, clock.frame(1_016, moving = true))
        assertEquals(1_032L, clock.frame(1_032, moving = true))
        repeat(120) { assertEquals(1_032L, clock.frame(1_032, moving = false)) }
        assertEquals(1_048L, clock.frame(1_048, moving = true))
        assertEquals(1_064L, clock.frame(1_064, moving = true))
    }

    @Test fun smallBackwardJitterHoldsButAnExplicitSeekApplies() {
        val clock = LyricClock(3_100)
        assertEquals(3_100L, clock.frame(3_050, moving = true))
        assertEquals(3_050L, clock.frame(3_050, moving = true, jumped = true))
        assertEquals(1_000L, clock.frame(1_000, moving = true))
    }
}
