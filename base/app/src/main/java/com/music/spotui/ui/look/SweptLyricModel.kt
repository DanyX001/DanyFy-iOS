/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/lyrics/LyricLine.kt at edc1e6f.
 * Modified for DanyFy, 2026-10.
 *
 * Changes: renamed SweptLine / SweptWord / SweptSyllable so they do not clash with DanyFy's
 * own lyric entities, which they are built from (see toSwept). The answering vocal, duet
 * sides, translation timing and character stripping are left out for now.
 */
package com.music.spotui.ui.look

/**
 * One word of a line, with the stretch of the song it is sung over.
 *
 * Some sources split long words into syllables. The word is still the unit
 * the line is laid out and lit in, so [startMs] is the first
 * syllable's start and [endMs] the last one's end; the sweep follows
 * [syllables] where there are some. Empty for a word nobody split, which is
 * most of them — the word is then its own single syllable.
 */
data class SweptWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<SweptSyllable> = emptyList(),
) {
    /**
     * How many of [text]'s characters have been sung at [positionMs], as a
     * fraction. Each syllable fills its own characters over its own time, and
     * a pause between two of them rests on the boundary rather than creeping
     * into the next one before it is sung.
     */
    fun charsSungAt(positionMs: Long, untilMs: Long = endMs): Float {
        if (positionMs <= startMs) return 0f
        if (positionMs >= untilMs) return text.length.toFloat()
        if (syllables.isEmpty()) {
            val span = (untilMs - startMs).coerceAtLeast(1L)
            return (positionMs - startMs).toFloat() / span * text.length
        }
        for (syllable in syllables) {
            if (positionMs < syllable.startMs) return syllable.startChar.toFloat()
            if (positionMs < syllable.endMs) {
                val span = (minOf(syllable.endMs, untilMs) - syllable.startMs).coerceAtLeast(1L)
                val through = (positionMs - syllable.startMs).toFloat() / span
                return syllable.startChar + through * (syllable.endChar - syllable.startChar)
            }
        }
        return text.length.toFloat()
    }
}

/**
 * One separately timed piece of a [SweptWord]: the characters [startChar]
 * until [endChar] of the word's text, sung from [startMs] to [endMs].
 */
data class SweptSyllable(
    val startMs: Long,
    val endMs: Long,
    val startChar: Int,
    val endChar: Int,
)

/**
 * One synced line. [timeMs] is when it starts; [words] is filled only when
 * the source carries word-level timing, otherwise the line highlights whole.
 * [sungUntilMs] is the line's own end where the source states one.
 */
data class SweptLine(
    val timeMs: Long,
    val text: String,
    val words: List<SweptWord> = emptyList(),
    val sungUntilMs: Long? = null,
) {
    val isGap: Boolean get() = text.isEmpty()

    val isWordSynced: Boolean get() = words.isNotEmpty()

    /**
     * Where each of [words] sits in [text], as character ranges.
     *
     * The search starts where the previous word ended, so repeated words get distinct ranges.
     * Drawing and taps use the same cached ranges.
     */
    val wordSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        var offset = 0
        words.map { word ->
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            offset = end
            start until end
        }
    }

    /**
     * Where a tap at character [offset] of [text] plays from: the start of the word under it,
     * or of the word before when it lands between two. The first word, and a line without
     * word timings, play from where the line starts.
     */
    fun startAtChar(offset: Int): Long {
        val index = wordSpans.indexOfLast { it.first <= offset }
        return if (index <= 0) minOf(timeMs, words.firstOrNull()?.startMs ?: timeMs) else words[index].startMs
    }

    /**
     * Where each separately timed piece of the line sits in [text]: a word's
     * syllables where the source split it, the word itself where it did not.
     * The sweep crosses each of these at a steady pace of its own.
     */
    val sweepSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        words.flatMapIndexed { index, word ->
            val span = wordSpans[index]
            if (word.syllables.isEmpty()) {
                listOf(span)
            } else {
                word.syllables.map { (span.first + it.startChar) until (span.first + it.endChar) }
            }
        }
    }

    /**
     * When the last word finishes — or the line's own end where the source
     * gave one, or [timeMs] when nothing did.
     */
    val endMs: Long
        get() = words.lastOrNull()?.endMs ?: sungUntilMs ?: timeMs

    /** The most recent word cue, including the gap after it. */
    internal fun wordIndexAt(positionMs: Long): Int {
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].startMs <= positionMs) lo = mid + 1 else hi = mid
        }
        return lo - 1
    }

    private fun wordEndMs(index: Int): Long =
        minOf(words[index].endMs, words.getOrNull(index + 1)?.startMs ?: Long.MAX_VALUE)

    /** Reduce the ripple for short cues and keep the text still between words. */
    internal fun wordRippleScaleAt(index: Int, positionMs: Long): Float {
        val start = words[index].startMs
        val duration = wordEndMs(index) - start
        val elapsed = positionMs - start
        if (elapsed <= 0 || elapsed >= duration) return 0f
        return minOf(1f, duration / 200f)
    }

    /**
     * How far through the line the singing has got, as a fractional index
     * into [text]. The sweep reveals up to this character.
     *
     * The highlight moves at the pace of each word's timestamps and crosses the
     * space between words until their next cue.
     */
    fun revealedChars(positionMs: Long): Float {
        if (words.isEmpty()) return if (positionMs >= timeMs) text.length.toFloat() else 0f
        val spans = wordSpans
        words.forEachIndexed { index, word ->
            val start = spans[index].first
            if (positionMs < word.startMs) return start.toFloat()
            val endMs = wordEndMs(index)
            if (positionMs < endMs) return start + word.charsSungAt(positionMs, endMs)
            // Only whitespace fills in the gap between timed words.
            val next = words.getOrNull(index + 1)
            if (next != null && positionMs < next.startMs) {
                val end = spans[index].last + 1
                val gapStart = spans[index + 1].first
                val pause = (next.startMs - endMs).coerceAtLeast(1L)
                val through = (positionMs - endMs).toFloat() / pause
                return end + through * (gapStart - end)
            }
        }
        return text.length.toFloat()
    }
}

/**
 * The longest a word whose end is unknown is taken to be sung. Spotify's own word timings (and
 * an extension's words without `end`) give only starts: run up to the next word, a word before a
 * pause filled slowly across all of it and finished late next to line-timed lyrics (reported).
 */
private const val UNKNOWN_WORD_MAX_MS = 700L

/**
 * DanyFy's lyric line as the sweep draws it. A word whose end is unknown (0) runs until
 * the next word starts, or [nextLineMs] for the last one, for [UNKNOWN_WORD_MAX_MS] at most.
 */
fun com.music.spotui.data.entity.LyricLine.toSwept(nextLineMs: Long? = null): SweptLine {
    val source = words.orEmpty()
    val swept = source.mapIndexed { index, word ->
        val next = source.getOrNull(index + 1)?.startMs ?: nextLineMs ?: (word.startMs + 500L)
        val end = if (word.endMs > word.startMs) word.endMs else minOf(next, word.startMs + UNKNOWN_WORD_MAX_MS)
        SweptWord(word.startMs, end, word.text.trim())
    }.filter { it.text.isNotEmpty() }
    return SweptLine(timeMs, text, swept)
}
