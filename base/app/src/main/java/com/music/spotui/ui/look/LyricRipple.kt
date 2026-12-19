/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.look

import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect as AndroidRect
import android.graphics.Region
import android.graphics.RegionIterator
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.MultiParagraph
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal fun smoothStep(t: Float): Float = t * t * (3f - 2f * t)

private val WAVE_STOPS = listOf(0f, 0.125f, 0.25f, 0.375f, 0.5f, 0.625f, 0.75f, 0.875f, 1f)

// The original lyric brushes from SweptLyricLine.kt, adapted from BitChord (GPL-3.0-or-later).
private class SweepGradient(colors: List<Color>) {
    private val shader = LinearGradientShader(
        from = Offset.Zero,
        to = Offset(1f, 0f),
        colors = colors,
        colorStops = WAVE_STOPS,
    )
    private val matrix = Matrix()
    private val brush = ShaderBrush(shader)

    fun at(center: Float, radius: Float): ShaderBrush {
        matrix.setScale(2f * radius, 1f)
        matrix.postTranslate(center - radius, 0f)
        shader.setLocalMatrix(matrix)
        return brush
    }
}

internal class LyricWave(dim: Color, sung: Color, highlight: Color) {
    private val revealColors = WAVE_STOPS.map { lerp(sung, dim, smoothStep(it)) }
    private val crestColors = WAVE_STOPS.map {
        highlight.copy(alpha = highlight.alpha * smoothStep(1f - abs(2f * it - 1f)))
    }
    private val reveal = SweepGradient(revealColors)
    private val crest = SweepGradient(crestColors)
    private val revealArgb = revealColors.map { it.toArgb() }.toIntArray()
    private val crestAlpha = crestColors.map { it.toArgb() ushr 24 }.toIntArray()
    private val crestRgb = highlight.toArgb() and 0x00ffffff

    fun revealAt(center: Float, radius: Float): ShaderBrush = reveal.at(center, radius)
    fun crestAt(center: Float, radius: Float): ShaderBrush = crest.at(center, radius)

    // Sample the same stops as the vector glow, then composite the crest over the reveal.
    fun colorAt(position: Float, strength: Float): Int {
        val stop = position.coerceIn(0f, 1f) * revealArgb.lastIndex
        val index = stop.toInt().coerceAtMost(revealArgb.lastIndex - 1)
        val fraction = stop - index
        val reveal = ColorUtils.blendARGB(revealArgb[index], revealArgb[index + 1], fraction)
        val alpha = ((crestAlpha[index] + (crestAlpha[index + 1] - crestAlpha[index]) * fraction) * strength).roundToInt()
        return if (alpha == 0) reveal else ColorUtils.compositeColors((alpha shl 24) or crestRgb, reveal)
    }
}

/** Keep one glyph texture and reusable mesh buffers for the measured line. */
internal class LyricRippleCache {
    private var paragraph: MultiParagraph? = null
    private var words: List<List<LyricRipple>> = emptyList()

    fun forLayout(layout: TextLayoutResult, spans: List<IntRange>, density: Float): List<List<LyricRipple>> {
        if (paragraph === layout.multiParagraph) return words
        paragraph = layout.multiParagraph
        val (width, height) = layout.size
        // Keep the cache bounded for unusually large type or exceptionally long wrapped lines.
        if (width <= 0 || height <= 0 || width.toLong() * height > 1_048_576L) {
            words = emptyList()
            return words
        }
        val glyphs = ImageBitmap(width, height)
        layout.multiParagraph.paint(Canvas(glyphs), color = Color.White)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            color = android.graphics.Color.WHITE
            shader = BitmapShader(glyphs.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        val text = layout.layoutInput.text.text
        words = spans.map { span ->
            val start = span.first
            val end = span.last + 1
            if (start !in text.indices || end <= start || end > text.length) return@map emptyList()
            // Space next to the word keeps bearings and overhangs in the same texture region.
            val from = if (start > 0 && text[start - 1] == ' ') start - 1 else start
            val to = if (end < text.length && text[end] == ' ') end + 1 else end
            val selection = layout.getPathForRange(from, to).asAndroidPath()
            val firstRow = layout.getLineForOffset(start)
            val lastRow = layout.getLineForOffset(end - 1)
            (firstRow..lastRow).mapNotNull { row ->
                val top = layout.getLineTop(row).roundToInt()
                val bottom = layout.getLineBottom(row).roundToInt()
                val region = Region()
                if (!region.setPath(selection, Region(0, top, width, bottom))) return@mapNotNull null
                val mask = Path()
                val meshes = ArrayList<RippleMesh>(1)
                val bounds = AndroidRect()
                val parts = RegionIterator(region)
                while (parts.next(bounds)) {
                    mask.addRect(Rect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat()))
                    meshes += RippleMesh(bounds, density * 2f)
                }
                LyricRipple(
                    row, mask, paint, meshes,
                    height = minOf(1.25f * density, (bottom - top) * 0.034f),
                    radius = minOf(34f * density, region.bounds.width() * 0.49f),
                )
            }
        }
        return words
    }
}

internal class LyricRipple(
    val row: Int,
    val mask: Path,
    private val paint: Paint,
    private val meshes: List<RippleMesh>,
    val height: Float,
    private val radius: Float,
) {
    fun draw(canvas: AndroidCanvas, wave: LyricWave, center: Float, glowRadius: Float, glow: Float, lift: Float) {
        for (index in meshes.indices) {
            meshes[index].draw(canvas, paint, wave, center, glowRadius, glow, lift, radius)
        }
    }
}

/** Two vertices per column share the same vertical displacement, keeping the glyphs connected. */
internal class RippleMesh(bounds: AndroidRect, step: Float) {
    private val columns = ceil(bounds.width() / step).toInt().coerceIn(4, 128)
    private val edgeFade = step * 2f
    private val texture = FloatArray((columns + 1) * 4)
    private val positions: FloatArray
    private val colors = IntArray((columns + 1) * 2)

    init {
        for (column in 0..columns) {
            val i = column * 4
            val x = bounds.left + bounds.width() * column.toFloat() / columns
            texture[i] = x
            texture[i + 1] = bounds.top.toFloat()
            texture[i + 2] = x
            texture[i + 3] = bounds.bottom.toFloat()
        }
        positions = texture.copyOf()
    }

    fun draw(canvas: AndroidCanvas, paint: Paint, wave: LyricWave, center: Float, glowRadius: Float, glow: Float, lift: Float, radius: Float) {
        for (column in 0..columns) {
            val i = column * 4
            val x = texture[i]
            val dx = x - center
            val edge = minOf(1f, minOf(x - texture[0], texture[columns * 4] - x) / edgeFade)
            val shift = lift * smoothStep(edge) * smoothStep((1f - abs(dx) / radius).coerceAtLeast(0f))
            positions[i + 1] = texture[i + 1] - shift
            positions[i + 3] = texture[i + 3] - shift
            val color = wave.colorAt(0.5f + dx / (2f * glowRadius), glow)
            colors[column * 2] = color
            colors[column * 2 + 1] = color
        }
        canvas.drawVertices(
            AndroidCanvas.VertexMode.TRIANGLE_STRIP,
            positions.size, positions, 0,
            texture, 0, colors, 0, null, 0, 0, paint,
        )
    }
}
