package com.music.spotui.data.api

import android.app.Application
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.LyricWord
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.entity.LyricsColors
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** What the sources give besides the words: translations, romanizations, who sings, backing vocals. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class LyricsSourcesParseTest {
    // A real pull parser needs kxml2 (android.jar only has stubs): without it these tests are skipped.
    private fun ttml(xml: String): Lyrics? {
        val parser = runCatching { Class.forName("org.kxml2.io.KXmlParser").getDeclaredConstructor().newInstance() as XmlPullParser }.getOrNull()
        assumeTrue("kxml2 is not on the test classpath", parser != null)
        return LyricsApi.parseTtml(xml) { parser!! }
    }

    private val head = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:lrc="http://lrc.red/lyric-ttml-internal" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">"""

    @Test fun headTranslationAndTransliterationAreAttachedByLineKey() {
        val l = ttml("""$head<head><metadata><ttm:agent type="person" xml:id="v1"/>
            <sourceMetadata><translations><translation xml:lang="en-US"><text for="L1">If it were a dream</text><text for="L2">Still now</text></translation></translations>
            <transliterations><transliteration xml:lang="ja-Latn"><text for="L1"><span begin="0.0" end="1.0">yume</span> <span begin="1.0" end="2.0">naraba</span><span ttm:role="x-bg"><span begin="2.0" end="3.0">(ah)</span></span></text></transliteration></transliterations>
            </sourceMetadata></metadata></head>
            <body><div><p begin="0:01.000" end="0:03.000" lrc:key="L1" ttm:agent="v1"><span begin="0:01.000" end="0:02.000">夢</span><span begin="0:02.000" end="0:03.000">ならば</span></p>
            <p begin="0:04.000" end="0:06.000" lrc:key="L2" ttm:agent="v2"><span begin="0:04.000" end="0:06.000">今でも</span></p></div></body></tt>""")!!
        assertEquals(2, l.lines.size)
        assertEquals("夢ならば", l.lines[0].text)
        assertEquals("If it were a dream", l.lines[0].translation)
        assertEquals("yume naraba", l.lines[0].romanization)
        assertEquals("Still now", l.lines[1].translation)
        assertNull(l.lines[1].romanization)
        assertEquals("en-US", l.translationLanguage)
        assertEquals(listOf(1, 2), l.lines.map { it.voice })
        assertTrue(l.hasDuet)
        assertEquals(1000L, l.lines[0].timeMs)
    }

    @Test fun backingVocalsAreKeptApartFromTheLine() {
        val l = ttml("""$head<body><div><p begin="1.000" end="4.000" ttm:agent="v1"><span begin="1.000" end="2.000">I'm</span> <span begin="2.000" end="3.000">ready</span> <span ttm:role="x-bg"><span begin="3.000" end="3.500">(Woo-</span><span begin="3.500" end="4.000">hoo)</span></span></p></div></body></tt>""")!!
        val line = l.lines.single()
        assertEquals("I'm ready", line.text)
        assertEquals(listOf("I'm ", "ready "), line.words!!.map { it.text }.map { it.trimEnd() + " " })
        assertEquals("Woo-hoo", line.background)
        assertEquals(listOf(3000L to 3500L, 3500L to 4000L), line.backgroundWords!!.map { it.startMs to it.endMs })
        assertNull(l.translationLanguage)
    }

    @Test fun inlineTranslationAndRomanSpansAreTaken() {
        val l = ttml("""$head<body><div><p begin="1.0" end="3.0"><span begin="1.0" end="3.0">안녕</span><span ttm:role="x-translation" xml:lang="en">Hello</span><span ttm:role="x-roman">annyeong</span></p></div></body></tt>""")!!
        assertEquals("안녕", l.lines[0].text)
        assertEquals("Hello", l.lines[0].translation)
        assertEquals("annyeong", l.lines[0].romanization)
        assertEquals("en", l.translationLanguage)
    }

    @Test fun aTransliterationThatIsTheLineItselfIsDropped() {
        val l = ttml("""$head<head><metadata><transliterations><transliteration xml:lang="ko-Latn"><text for="L1"><span begin="0" end="1">Hello there</span></text></transliteration></transliterations></metadata></head>
            <body><div><p begin="1.0" end="3.0" lrc:key="L1"><span begin="1.0" end="3.0">Hello there</span></p></div></body></tt>""")!!
        assertNull(l.lines[0].romanization)
    }

    @Test fun lyricsPlusKeepsBackingVocalsVoicesAndTranslations() {
        val o = JSONObject("""{"metadata":{"source":"qApple","language":"ja"},"lyrics":[
            {"time":1000,"duration":2000,"text":"I'm ready (Woo-hoo)","syllabus":[{"time":1000,"duration":500,"text":"I'm "},{"time":1500,"duration":500,"text":"ready "},{"time":2000,"duration":300,"text":"(Woo-","isBackground":true},{"time":2300,"duration":300,"text":"hoo)","isBackground":true}],
             "element":{"singer":"v2"},"translation":{"text":"Je suis prêt","lang":"fr"},"transliteration":{"text":"aimu redi"}},
            {"time":5000,"duration":1000,"text":"(Ooh)","syllabus":[{"time":5000,"duration":1000,"text":"(Ooh)","isBackground":true}],"element":{"singer":"v1000"}}]}""")
        val l = LyricsApi.lyricsPlusLines(o)!!
        val a = l.lines[0]
        assertEquals("I'm ready", a.text)
        assertEquals(2, a.words!!.size)
        assertEquals("Woo-hoo", a.background)
        assertEquals(2, a.voice)
        assertEquals("Je suis prêt", a.translation)
        assertEquals("aimu redi", a.romanization)
        assertEquals("fr", l.translationLanguage)
        // A line of backing vocals only is a line of its own, sung by everyone.
        val b = l.lines[1]
        assertEquals("(Ooh)", b.text)
        assertNull(b.background)
        assertEquals(0, b.voice)
        assertEquals("Apple Music · LyricsPlus", l.provider)
    }

    @Test fun lyricsPlusWithoutExtrasIsAsBefore() {
        val l = LyricsApi.lyricsPlusLines(JSONObject("""{"lyrics":[{"time":0,"duration":1000,"text":"a b","syllabus":[{"time":0,"duration":500,"text":"a "},{"time":500,"duration":500,"text":"b"}]}]}"""))!!
        val line = l.lines.single()
        assertEquals("a b", line.text)
        assertNull(line.translation); assertNull(line.voice); assertNull(line.background)
        assertNull(l.translationLanguage)
    }

    @Test fun appleWordTimingFollowsTheSpotifyRecordingIncludingBackingVocals() {
        val apple = timedLyrics("Apple Music · LyricsPlus")
        val spotify = timedLyrics("Spotify", offsetMs = 300).copy(colors = LyricsColors(1, 2, 3))

        val selected = LyricsApi.appleWordsForPlayback(apple, spotify)!!

        assertEquals(apple.provider, selected.provider)
        assertEquals(spotify.colors, selected.colors)
        assertEquals(spotify.lines, selected.lines)
    }

    @Test fun onlyMatchingAppleWordTimingsGetPriority() {
        val apple = timedLyrics("Apple Music · lrc.red")
        val lineTimed = apple.copy(lines = apple.lines.map { it.copy(words = null, backgroundWords = null) })

        assertEquals(apple, LyricsApi.appleWordsForPlayback(apple, null))
        assertNull(LyricsApi.appleWordsForPlayback(lineTimed, null))
        assertNull(LyricsApi.appleWordsForPlayback(apple.copy(provider = "LyricsPlus"), null))
        assertNull(LyricsApi.appleWordsForPlayback(apple, timedLyrics("Spotify", offsetMs = 30_000)))
    }

    @Test fun appleCanKeepItsTimingWhileAnExtensionSuppliesTranslations() {
        val apple = timedLyrics("Apple Music · LyricsPlus")
        val extension = timedLyrics("Extension", offsetMs = 40).let { lyrics ->
            lyrics.copy(lines = lyrics.lines.map { it.copy(translation = "Translated ${it.text}") }, translationLanguage = "fr")
        }

        val selected = LyricsApi.chooseResolvedLyrics(apple, extension, wordByWord = true)!!

        assertEquals(apple.provider, selected.provider)
        assertEquals(apple.lines, selected.lines.map { it.copy(translation = null) })
        assertEquals(extension.lines.map { it.translation }, selected.lines.map { it.translation })
        assertEquals("fr", selected.translationLanguage)
        assertEquals(extension.provider, LyricsApi.chooseResolvedLyrics(apple, extension, wordByWord = false)?.provider)
    }

    private fun timedLyrics(provider: String, offsetMs: Long = 0): Lyrics {
        val lines = listOf("First words", "Second words", "Third words").mapIndexed { index, text ->
            val start = 1_000L + index * 2_000L + offsetMs
            LyricLine(
                timeMs = start,
                text = text,
                words = listOf(LyricWord(start, start + 250, text.substringBefore(' ') + " "), LyricWord(start + 250, start + 500, "words")),
                background = "Ah",
                backgroundWords = listOf(LyricWord(start + 500, start + 750, "Ah")),
            )
        }
        return Lyrics(lines, synced = true, provider = provider)
    }

    @Test fun voiceNames() {
        assertEquals(1, LyricsApi.voiceOf("v1")); assertEquals(0, LyricsApi.voiceOf("v1000"))
        assertNull(LyricsApi.voiceOf("narrator")); assertNull(LyricsApi.voiceOf(null))
    }

    @Test fun neteaseYrcGivesWordTimedLinesAndLeavesCreditsOut() {
        val yrc = """{"t":0,"c":[{"tx":"作词: "},{"tx":"Someone"}]}
            |[1000,2000](1000,500,0)One (1500,500,0)more (2000,1000,0)time
            |[4000,1000](4000,1000,0)Music
            |[5000,500](5000,500,0)作词 : Someone""".trimMargin()
        val l = LyricsApi.parseYrc(yrc)
        assertEquals(2, l.size)
        assertEquals("One more time", l[0].text)
        assertEquals(1000L, l[0].timeMs)
        assertEquals(listOf(1000L, 1500L, 2000L), l[0].words!!.map { it.startMs })
        assertEquals(3000L, l[0].words!!.last().endMs)
        assertEquals("Music", l[1].text)
    }

    @Test fun leadingTitleArtistHeaderAndChineseCreditsAreStrippedWithoutDroppingRealLyrics() {
        val raw = Lyrics(
            lines = listOf(
                LyricLine(0L, "Timeless (Explicit) - The Weeknd (威肯)/Playboi Carti"),
                LyricLine(500L, "作词：Abel Tesfaye / Jordan Carter"),
                LyricLine(12_000L, "Ever since I was a jit knew I was the ****"),
                LyricLine(16_000L, "Shorty keep wanna come 'round she wanna get hit"),
            ),
            synced = true,
            provider = "LyricsPlus",
        )
        val cleaned = LyricsApi.stripLeadingMetadataLines(raw, "Timeless (feat. Playboi Carti)", "The Weeknd, Playboi Carti")
        assertEquals(2, cleaned.lines.size)
        assertEquals("Ever since I was a jit knew I was the ****", cleaned.lines[0].text)

        // Reverse "Artist - Title" order is stripped too.
        val reversed = raw.copy(
            lines = listOf(
                LyricLine(0L, "The Weeknd - Timeless"),
                LyricLine(12_000L, "Ever since I was a jit knew I was the ****"),
            ),
        )
        assertEquals(1, LyricsApi.stripLeadingMetadataLines(reversed, "Timeless", "The Weeknd, Playboi Carti").lines.size)

        // A real opening lyric that only repeats the title word must NEVER be stripped.
        val realOpening = Lyrics(
            lines = listOf(
                LyricLine(1_000L, "Timeless"),
                LyricLine(4_000L, "Ever since I was a jit"),
            ),
            synced = true,
        )
        assertEquals(2, LyricsApi.stripLeadingMetadataLines(realOpening, "Timeless (feat. Playboi Carti)", "The Weeknd, Playboi Carti").lines.size)
    }
}
