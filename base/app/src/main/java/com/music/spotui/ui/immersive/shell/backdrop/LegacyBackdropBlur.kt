/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.immersive.shell.backdrop

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.exp

/** A separable Gaussian over the captured strip, recorded into two reusable hardware layers. */
internal class LegacyBackdropBlur(private val graphics: GraphicsContext) {
    private val horizontal = graphics.createGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
    val output = graphics.createGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }

    private class Tap(val offset: Float, weight: Float) {
        val paint = Paint().apply {
            alpha = weight
            blendMode = BlendMode.Plus
            filterQuality = FilterQuality.Low
        }
    }

    private var radiusPx = Float.NaN
    private var taps = emptyList<Tap>()
    private var inputSize = IntSize.Zero
    private var bounds = Rect.Zero
    private var padding = 0
    private lateinit var input: GraphicsLayer
    private val horizontalPass: DrawScope.() -> Unit = { drawPass(input, horizontal = true) }
    private val verticalPass: DrawScope.() -> Unit = { drawPass(horizontal, horizontal = false) }

    fun configure(radius: Float): Int {
        if (radius == radiusPx) return padding
        radiusPx = radius
        // Android's blur radius is approximately sqrt(3) times the Gaussian standard deviation.
        val sigma = (radius * 0.57735f).coerceAtLeast(0.5f)
        val edge = ceil(sigma * 2.7f).toInt().coerceIn(1, 8)
        val weights = FloatArray(edge + 1) { x -> exp(-0.5f * (x / sigma) * (x / sigma)) }
        val total = weights[0] + 2f * (1..edge).sumOf { weights[it].toDouble() }.toFloat()
        taps = buildList {
            add(Tap(0f, weights[0] / total))
            // Adjacent samples combine into one linearly filtered lookup on each side.
            for (i in 1..edge step 2) {
                val adjacent = weights.getOrElse(i + 1) { 0f }
                val combined = weights[i] + adjacent
                val offset = i + adjacent / combined
                add(Tap(-offset, combined / total))
                add(Tap(offset, combined / total))
            }
        }
        padding = edge + 1
        return padding
    }

    fun record(source: GraphicsLayer, scope: DrawScope) {
        input = source
        val size = source.size
        if (size != inputSize) {
            inputSize = size
            bounds = Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())
        }
        horizontal.record(scope, scope.layoutDirection, size, horizontalPass)
        output.record(scope, scope.layoutDirection, size, verticalPass)
    }

    private fun DrawScope.drawPass(source: GraphicsLayer, horizontal: Boolean) {
        val canvas = drawContext.canvas
        for (i in taps.indices) {
            val tap = taps[i]
            canvas.saveLayer(bounds, tap.paint)
            canvas.translate(if (horizontal) tap.offset else 0f, if (horizontal) 0f else tap.offset)
            drawLayer(source)
            canvas.restore()
        }
    }

    fun release() {
        graphics.releaseGraphicsLayer(output)
        graphics.releaseGraphicsLayer(horizontal)
    }
}
