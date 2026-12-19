package com.music.spotui.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.data.preferences.FpsCounterPref
import kotlinx.coroutines.isActive
import java.util.Locale
import kotlin.math.roundToInt

/** Snapshot emitted by [FpsMeter] after accumulating enough recent frame intervals. */
internal data class FpsSample(
    val fps: Double,
    val frameTimeMs: Double,
    val worstFrameMs: Double,
    val sampleCount: Int,
)

/**
 * Pure nanosecond rolling frame-rate calculator driven by vsync timestamps from
 * [Choreographer.FrameCallback]. Keeps zero allocations per frame via a fixed ring buffer and
 * ignores idle gaps larger than [maxFrameDeltaNs] (background/screen off).
 */
internal class FpsMeter(
    private val windowNs: Long = 1_000_000_000L,
    private val publishIntervalNs: Long = 300_000_000L,
    private val maxFrameDeltaNs: Long = 500_000_000L,
    private val minSamplesBeforeFirstPublish: Int = 4,
) {
    private val capacity = 180
    private val intervals = LongArray(capacity)
    private var head = 0
    private var count = 0
    private var totalWindowNs = 0L
    private var lastFrameNs = 0L
    private var sincePublishNs = 0L
    private var hasPublished = false

    fun reset() {
        head = 0
        count = 0
        totalWindowNs = 0L
        lastFrameNs = 0L
        sincePublishNs = 0L
        hasPublished = false
    }

    /**
     * Records a rendered frame timestamp in nanoseconds and returns an updated [FpsSample]
     * when the publish cadence elapses (or once [minSamplesBeforeFirstPublish] frames land).
     */
    fun onFrame(frameTimeNanos: Long): FpsSample? {
        if (lastFrameNs == 0L) {
            lastFrameNs = frameTimeNanos
            return null
        }
        val dt = frameTimeNanos - lastFrameNs
        lastFrameNs = frameTimeNanos
        if (dt <= 0L || dt > maxFrameDeltaNs) {
            // Returning from pause/background shouldn't pull down the rolling FPS average.
            sincePublishNs = 0L
            return null
        }

        val tail = (head + count) % capacity
        if (count == capacity) {
            totalWindowNs -= intervals[head]
            intervals[head] = dt
            head = (head + 1) % capacity
        } else {
            intervals[tail] = dt
            count++
        }
        totalWindowNs += dt

        while (count > minSamplesBeforeFirstPublish && totalWindowNs > windowNs) {
            totalWindowNs -= intervals[head]
            head = (head + 1) % capacity
            count--
        }

        sincePublishNs += dt
        val shouldPublish = (!hasPublished && count >= minSamplesBeforeFirstPublish) ||
            (sincePublishNs >= publishIntervalNs && count > 0)
        if (!shouldPublish) return null

        hasPublished = true
        sincePublishNs = 0L

        var worstDt = 0L
        for (i in 0 until count) {
            val sample = intervals[(head + i) % capacity]
            if (sample > worstDt) worstDt = sample
        }
        val avgDeltaNs = totalWindowNs.toDouble() / count
        return FpsSample(
            fps = 1_000_000_000.0 / avgDeltaNs,
            frameTimeMs = avgDeltaNs / 1_000_000.0,
            worstFrameMs = worstDt / 1_000_000.0,
            sampleCount = count,
        )
    }
}

internal fun formatFpsLabel(sample: FpsSample?): String {
    if (sample == null) return "-- FPS"
    val roundedFps = sample.fps.roundToInt().coerceAtLeast(0)
    val msFormatted = String.format(Locale.US, "%.1f", sample.frameTimeMs)
    return "$roundedFps FPS · ${msFormatted}ms"
}

internal fun fpsHealthColor(fps: Double, displayRefreshHz: Float): Color {
    val target = displayRefreshHz.coerceAtLeast(60f).toDouble()
    return when {
        fps >= target * 0.85 -> Color(0xFF30D158)
        fps >= target * 0.55 -> Color(0xFFFFD60A)
        else -> Color(0xFFFF453A)
    }
}

private val BadgeShape = RoundedCornerShape(percent = 50)
private val BadgeStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 11.sp,
    fontWeight = FontWeight.SemiBold,
    fontFeatureSettings = "tnum",
    color = Color.White,
)

/**
 * Compact pass-through FPS HUD badge toggleable in Settings -> App.
 * Runs a [Choreographer.FrameCallback] only while enabled and resumed (zero overhead when off).
 */
@Composable
fun FpsCounterOverlay(
    modifier: Modifier = Modifier,
    suppressed: Boolean = false,
) {
    if (!FpsCounterPref.on || suppressed) return

    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    var sample by remember { mutableStateOf<FpsSample?>(null) }
    var targetRefreshHz by remember { mutableStateOf(60f) }

    LaunchedEffect(lifecycleOwner, view) {
        val meter = FpsMeter()
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            meter.reset()
            sample = null
            targetRefreshHz = (view.display?.refreshRate ?: 60f).coerceAtLeast(30f)
            while (isActive) {
                val frameTimeNanos = withFrameNanos { it }
                meter.onFrame(frameTimeNanos)?.let { updated ->
                    sample = updated
                    targetRefreshHz = (view.display?.refreshRate ?: 60f).coerceAtLeast(30f)
                }
            }
        }
    }

    val current = sample
    val dotColor = if (current != null) fpsHealthColor(current.fps, targetRefreshHz) else Color.White.copy(alpha = 0.5f)
    Box(
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 6.dp, end = 12.dp)
            .testTag("fps_counter_overlay")
            // The sample lands ~3x a second; its own layer keeps those ticks from re-recording
            // everything drawn beneath the badge.
            .graphicsLayer()
            .background(Color.Black.copy(alpha = 0.72f), BadgeShape)
            .border(0.75.dp, Color.White.copy(alpha = 0.16f), BadgeShape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape),
            )
            Text(
                text = formatFpsLabel(current),
                style = BadgeStyle,
                maxLines = 1,
            )
        }
    }
}

/** Holding App for five seconds toggles diagnostics. Releasing earlier is an ordinary click. */
internal fun Modifier.fpsCounterHold(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        val completedHold = withTimeoutOrNull(5_000L) {
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val touch = event.changes.firstOrNull { it.id == down.id }
                if (touch == null || !touch.pressed || touch.isConsumed ||
                    event.changes.count { it.pressed } != 1 ||
                    (touch.position - down.position).getDistance() > viewConfiguration.touchSlop
                ) break
            } while (true)
            false
        } == null
        if (completedHold) {
            FpsCounterPref.set(!FpsCounterPref.on)
            com.music.spotui.di.Haptics.light()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}
