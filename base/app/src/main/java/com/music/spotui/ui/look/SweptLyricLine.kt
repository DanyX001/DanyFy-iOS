/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt at edc1e6f
 * (SweptLyricLine, its drawing helpers and the constants they use) and
 * sharedUi/src/androidMain/kotlin/com/music/bitchord/ui/player/PlayerPlatformUi.android.kt
 * (clipShiftedDown). Modified for DanyFy, 2026-10.
 *
 * Changes: drawn from SweptLine (see SweptLyricModel.kt), with a light and motion
 * wave shared by both player looks. The translation particles are left out.
 */
package com.music.spotui.ui.look

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Returns true if most of the strongly directional characters in [text] are right-to-left. */
private fun isRtl(text: String): Boolean {
    var rtlCount = 0
    var ltrCount = 0
    for (ch in text) {
        val code = ch.code
        // Hebrew presentation forms
        if (code in 0xFB1D..0xFB4F) return true
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtlCount++
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltrCount++
        }
    }
    return rtlCount > ltrCount
}

/** Whether this text should align to the right end of its box. */
private fun alignsRight(text: String, alignEnd: Boolean, laneLocked: Boolean): Boolean =
    if (laneLocked) alignEnd else isRtl(text)

/** How far back the part of the playing line that hasn't been sung yet is held. */
const val UNSUNG_ALPHA = 0.45f

/**
 * How the stack falls away either side of the line being sung, indexed by
 * distance from it. The two lines around the playing one stay legible so you
 * can read ahead and behind; the last entry stands for everything further out.
 */
val LINE_FALLOFF_ALPHA = floatArrayOf(1f, 0.8f, 0.7f, 0.58f, 0.46f)
val LINE_FALLOFF_BLUR = arrayOf(0.dp, 1.dp, 1.dp, 1.7.dp, 2.4.dp)

/** The playing line sits at 1; the rest sit fractionally back from it. */
const val INACTIVE_SCALE = 0.98f

/**
 * The curve every handover runs on: away quickly, in slowly and softly. One
 * curve for the lot — dimming, blurring, scaling and the scroll — so a line
 * handing over reads as a single movement rather than four.
 */
val LYRIC_EASING = CubicBezierEasing(0.41f, 0f, 0.12f, 0.99f)
const val LYRIC_SETTLE_MS = 400

val LYRIC_TEXT_INSET = 10.dp

private const val PHASE_BEFORE = 0
private const val PHASE_MOVING = 1
private const val PHASE_AFTER = 2

private val WAVE_RADIUS = 28.dp

/** Leaves room for a brighter crest above the already-sung letters. */
internal fun sungLyricColor(color: Color): Color = color.copy(alpha = color.alpha * 0.8f)

/** Draws the timed light and motion wave using the line's measured glyphs. */
@Composable
internal fun SweptLyricLine(
    line: SweptLine,
    clock: MutableLongState,
    style: TextStyle,
    dimAlpha: Float,
    modifier: Modifier = Modifier,
    textInset: Dp = 0.dp,
    feather: Boolean = false,
    ripple: Boolean = true,
    alignEnd: Boolean = false,
    laneLocked: Boolean = false,
    color: Color = Color.White,
) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val position = remember(clock) { { clock.longValue } }
    val dimColor = color.copy(alpha = dimAlpha)
    val right = alignsRight(line.text, alignEnd, laneLocked)
    Box(
        modifier.padding(textInset),
        contentAlignment = if (right) AbsoluteAlignment.TopRight else AbsoluteAlignment.TopLeft,
    ) {
        Text(
            text = line.text,
            style = style,
            color = dimColor,
            onTextLayout = { layout = it },
            modifier = Modifier.sweptLyricHighlight(line, position, { layout }, dimColor, color, feather, ripple),
        )
    }
}

/** Shares the draw-only lyric animation with Classic's own text layout and colors. */
@Composable
internal fun Modifier.sweptLyricHighlight(
    line: SweptLine,
    position: () -> Long,
    layout: () -> TextLayoutResult?,
    dimColor: Color,
    highlight: Color,
    wave: Boolean = true,
    ripple: Boolean = true,
): Modifier {
    val phase = remember(line, position) {
        val startMs = line.words.firstOrNull()?.startMs ?: line.timeMs
        derivedStateOf(structuralEqualityPolicy()) {
            val now = position()
            when {
                now >= line.endMs -> PHASE_AFTER
                now <= startMs -> PHASE_BEFORE
                else -> PHASE_MOVING
            }
        }
    }
    val sung = if (wave) sungLyricColor(highlight) else highlight
    val gradients = if (wave) remember(dimColor, sung, highlight) { LyricWave(dimColor, sung, highlight) } else null
    val spans = line.sweepSpans
    val rippleCache = if (wave && ripple && line.isWordSynced && !rememberReduceMotion()) {
        remember(line) { LyricRippleCache() }
    } else null
    return drawWithCache {
        val text = layout()
        val ripples = if (text != null) rippleCache?.forLayout(text, line.wordSpans, density).orEmpty() else emptyList()
        onDrawWithContent {
            if (text == null) {
                drawContent()
                return@onDrawWithContent
            }
            when (phase.value) {
                PHASE_BEFORE -> drawContent()
                PHASE_AFTER -> drawText(text, color = sung)
                else -> {
                    val now = position()
                    val revealed = line.revealedChars(now)
                    val span = spans.firstOrNull { revealed >= it.first && revealed < it.last + 1 }
                    val word = if (ripples.isEmpty()) -1 else line.wordIndexAt(now)
                    val ripple = ripples.getOrNull(word)
                    val motion = if (ripple.isNullOrEmpty()) 0f else line.wordRippleScaleAt(word, now)
                    sweepTo(text, revealed, span, dimColor, sung, gradients, ripple, motion)
                }
            }
        }
    }
}

/** Gives a caret on this row, including when its offset is at a wrap. */
private fun TextLayoutResult.xOn(offset: Int, row: Int, rtl: Boolean): Float {
    val left = getLineLeft(row)
    val right = getLineRight(row)
    return when {
        offset <= getLineStart(row) -> if (rtl) right else left
        offset >= getLineEnd(row, visibleEnd = true) -> if (rtl) left else right
        else -> getHorizontalPosition(offset, usePrimaryDirection = true).coerceIn(left, right)
    }
}

/** Crosses the timed piece's width at a steady pace, including through uneven glyph widths. */
private fun TextLayoutResult.horizontalAt(chars: Float, row: Int, rtl: Boolean, span: IntRange?): Float {
    val rowStart = getLineStart(row)
    val rowEnd = getLineEnd(row, visibleEnd = true)
    if (span != null && span.first >= rowStart && span.last < rowEnd) {
        val from = xOn(span.first, row, rtl)
        val to = xOn(span.last + 1, row, rtl)
        return from + (to - from) * (chars - span.first) / (span.last + 1 - span.first)
    }
    val index = chars.toInt().coerceIn(rowStart, rowEnd)
    val from = xOn(index, row, rtl)
    val to = xOn(index + 1, row, rtl)
    return from + (to - from) * (chars - index)
}

private fun ContentDrawScope.sweepTo(
    layout: TextLayoutResult,
    revealedChars: Float,
    span: IntRange?,
    dim: Color,
    sung: Color,
    wave: LyricWave?,
    ripples: List<LyricRipple>?,
    motion: Float,
) {
    if (revealedChars <= 0f) {
        drawContent()
        return
    }
    if (revealedChars >= layout.layoutInput.text.length) {
        drawText(layout, color = sung)
        return
    }
    val row = layout.getLineForOffset(revealedChars.toInt())
    val top = layout.getLineTop(row)
    val bottom = layout.getLineBottom(row)
    if (row > 0) clipRect(bottom = top) { drawText(layout, color = sung) }
    if (row + 1 < layout.lineCount) clipRect(top = bottom) { drawText(layout, color = dim) }

    val rtl = layout.getParagraphDirection(layout.getLineStart(row)) == ResolvedTextDirection.Rtl
    val boundary = layout.horizontalAt(revealedChars, row, rtl, span)
        .coerceIn(layout.getLineLeft(row), layout.getLineRight(row))
    val radius = if (wave != null && span != null) {
        // Keep the light within this cue.
        minOf(
            WAVE_RADIUS.toPx(),
            abs(boundary - layout.xOn(span.first, row, rtl)),
            abs(layout.xOn(span.last + 1, row, rtl) - boundary),
        )
    } else 0f
    val signedRadius = if (rtl) -radius else radius
    val cueEdgeProgress = if (radius >= 0.5f && span != null) {
        val progress = (revealedChars - span.first) / (span.last + 1 - span.first)
        minOf(progress, 1f - progress)
    } else 0f
    val crestAlpha = smoothStep((cueEdgeProgress * 4f).coerceAtMost(1f))
    val ripple = if (motion > 0f && cueEdgeProgress > 0f) ripples?.firstOrNull { it.row == row } else null
    // Give the physical crest more time to rise and settle while keeping the glow's timing.
    val motionFade = smoothStep((cueEdgeProgress * 3f).coerceAtMost(1f))
    // Also settle at a wrap within a cue, where the glow radius narrows to the row edge.
    val rowFade = smoothStep(((radius - 0.5f) / 4.dp.toPx()).coerceIn(0f, 1f))
    val lift = (ripple?.height ?: 0f) * motion * motionFade * rowFade

    if (wave != null && ripple != null && lift > 0.02f) {
        clipPath(ripple.mask, ClipOp.Difference) {
            clipRect(top = top, bottom = bottom) {
                drawSweepRow(layout, rtl, boundary, signedRadius, dim, sung, wave, crestAlpha)
            }
        }
        drawIntoCanvas { ripple.draw(it.nativeCanvas, wave, boundary, signedRadius, crestAlpha, lift) }
    } else {
        clipRect(top = top, bottom = bottom) {
            drawSweepRow(layout, rtl, boundary, signedRadius, dim, sung, wave, crestAlpha)
        }
    }
}

private fun DrawScope.drawSweepRow(
    layout: TextLayoutResult,
    rtl: Boolean,
    boundary: Float,
    signedRadius: Float,
    dim: Color,
    sung: Color,
    wave: LyricWave?,
    crestAlpha: Float,
) {
    var leftEdge = boundary
    var rightEdge = boundary
    val radius = abs(signedRadius)
    if (wave != null && radius >= 0.5f) {
        // Use matching pixel edges so the steady text and shader meet without a seam.
        leftEdge = floor(boundary - radius)
        rightEdge = ceil(boundary + radius)
        clipRect(left = leftEdge, right = rightEdge) {
            drawText(layout, brush = wave.revealAt(boundary, signedRadius), alpha = 1f)
            drawText(layout, brush = wave.crestAt(boundary, signedRadius), alpha = crestAlpha)
        }
    }
    clipRect(right = leftEdge) { drawText(layout, color = if (rtl) dim else sung) }
    clipRect(left = rightEdge) { drawText(layout, color = if (rtl) sung else dim) }
}
