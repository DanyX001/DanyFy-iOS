/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.ui.viewmodel.LyricsViewModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleFeaturesAndDspTest {
    private fun stereoPcm16Buffer(frames: Int, sampleRate: Int, freqHz: Double, ampL: Double, ampR: Double): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = sin(2.0 * PI * freqHz * i / sampleRate)
            val sl = (s * ampL * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            val sr = (s * ampR * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            buf.putShort(sl)
            buf.putShort(sr)
        }
        buf.flip()
        return buf
    }

    private fun drainRms(out: ByteBuffer, skipFrames: Int = 512): Double {
        out.order(ByteOrder.nativeOrder())
        val totalFrames = out.remaining() / 4
        var sumSq = 0.0
        var count = 0
        for (i in 0 until totalFrames) {
            val l = out.short / 32768.0
            val r = out.short / 32768.0
            if (i >= skipFrames) {
                sumSq += 0.5 * (l * l + r * r)
                count++
            }
        }
        return if (count == 0) 0.0 else sqrt(sumSq / count)
    }

    @Test
    fun listenHistorySessionRecordsDeduplicatesAndExcludesPlayingTrack() {
        ListenHistory.recordSession(
            ListenHistory.Listen(1L, "spotify:track:a", "Track A", "Artist A", "Album A", "", 0L, ListenHistory.Source.SPOTIFY),
        )
        ListenHistory.recordSession(
            ListenHistory.Listen(2L, "spotify:track:b", "Track B", "Artist B", "Album B", "", 0L, ListenHistory.Source.SPOTIFY),
        )
        ListenHistory.recordSession(
            ListenHistory.Listen(3L, "spotify:track:a", "Track A", "Artist A", "Album A", "", 0L, ListenHistory.Source.SPOTIFY),
        )
        val combined = ListenHistory.recentCombined(excludeKey = "spotify:track:b")
        assertTrue(combined.any { it.key == "spotify:track:a" })
        assertTrue(combined.none { it.key == "spotify:track:b" })
        assertEquals("spotify:track:a", combined.first().key)
    }

    @Test
    fun translationButtonHidesEnglishSameLanguageAndUntranslatableLyrics() {
        val sampleLines = listOf(LyricLine(0L, "Line one"), LyricLine(2000L, "Line two"))
        val instrumental = listOf(LyricLine(0L, "♪"))
        val baseLyrics = Lyrics(lines = sampleLines, synced = true, language = "en")
        val roLyrics = Lyrics(lines = sampleLines, synced = true, language = "ro")
        val jaLyrics = Lyrics(lines = sampleLines, synced = true, language = "ja")
        val instLyrics = Lyrics(lines = instrumental, synced = false, language = "ro")
        val uncheckedNull = Lyrics(lines = sampleLines, synced = true, language = null)

        // English lyrics stay hidden regardless of target language.
        assertEquals(
            false,
            LyricsViewModel.shouldOfferTranslation(
                LyricsViewModel.State.Loaded(baseLyrics, sourceLanguage = "en", translationChecked = true),
                targetLanguage = "ro",
            ),
        )
        // Untranslatable / unchecked / instrumental stay hidden.
        assertEquals(
            false,
            LyricsViewModel.shouldOfferTranslation(
                LyricsViewModel.State.Loaded(uncheckedNull, sourceLanguage = null, translationChecked = false),
                targetLanguage = "en",
            ),
        )
        assertEquals(
            false,
            LyricsViewModel.shouldOfferTranslation(
                LyricsViewModel.State.Loaded(instLyrics, sourceLanguage = "ro", translationChecked = true),
                targetLanguage = "en",
            ),
        )
        // Same language as target stays hidden.
        assertEquals(
            false,
            LyricsViewModel.shouldOfferTranslation(
                LyricsViewModel.State.Loaded(roLyrics, sourceLanguage = "ro", translationChecked = true),
                targetLanguage = "ro",
            ),
        )
        // Non-English foreign lyrics when target != source DO show Translate.
        assertEquals(
            true,
            LyricsViewModel.shouldOfferTranslation(
                LyricsViewModel.State.Loaded(jaLyrics, sourceLanguage = "ja", translationChecked = true),
                targetLanguage = "en",
            ),
        )
        assertEquals(
            true,
            LyricsViewModel.shouldOfferTranslation(
                LyricsViewModel.State.Loaded(roLyrics, sourceLanguage = "ro", translationChecked = true),
                targetLanguage = "en",
            ),
        )
    }
}
