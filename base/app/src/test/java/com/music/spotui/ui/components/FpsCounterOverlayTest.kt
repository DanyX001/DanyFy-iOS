package com.music.spotui.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.preferences.FpsCounterPref
import com.music.spotui.di.Graph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-xxhdpi", application = Application::class)
class FpsCounterOverlayTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        Graph.init(ctx)
        FpsCounterPref.set(false)
    }

    @Test
    fun fpsMeterMeasures120FpsAnd60FpsAccurately() {
        val meter = FpsMeter()
        val step120 = 8_333_333L
        var t = 1_000_000_000L
        var lastSample: FpsSample? = null

        assertNull(meter.onFrame(t))
        repeat(4) {
            t += step120
            lastSample = meter.onFrame(t)
        }
        val sample120 = requireNotNull(lastSample)
        assertEquals(120.0, sample120.fps, 0.5)
        assertEquals(8.33, sample120.frameTimeMs, 0.1)

        meter.reset()
        t = 5_000_000_000L
        val step60 = 16_666_667L
        assertNull(meter.onFrame(t))
        repeat(60) {
            t += step60
            meter.onFrame(t)?.let { lastSample = it }
        }
        val sample60 = requireNotNull(lastSample)
        assertEquals(60.0, sample60.fps, 0.5)
        assertEquals(16.67, sample60.frameTimeMs, 0.1)
    }

    @Test
    fun fpsMeterCapturesFrameDropsAndIgnoresPauseGaps() {
        val meter = FpsMeter(publishIntervalNs = 100_000_000L)
        var t = 10_000_000_000L
        meter.onFrame(t)
        // Steady 120Hz for 5 frames
        repeat(5) {
            t += 8_333_333L
            meter.onFrame(t)
        }
        // Simulate 1.2s background pause (must NOT pull average down)
        t += 1_200_000_000L
        assertNull(meter.onFrame(t))

        // Now simulate a real 42ms frame drop followed by normal 120Hz cadence
        var droppedSample: FpsSample? = null
        t += 42_000_000L
        meter.onFrame(t)?.let { droppedSample = it }
        repeat(15) {
            t += 8_333_333L
            meter.onFrame(t)?.let { droppedSample = it }
        }
        val sample = requireNotNull(droppedSample)
        assertTrue(sample.fps < 120.0)
        assertTrue(sample.worstFrameMs >= 41.5)
    }

    @Test
    fun formatAndHealthThresholdsWorkAcrossRefreshRates() {
        assertEquals("-- FPS", formatFpsLabel(null))
        assertEquals("120 FPS · 8.3ms", formatFpsLabel(FpsSample(119.7, 8.34, 9.1, 60)))
        assertEquals(Color(0xFF30D158), fpsHealthColor(115.0, 120f))
        assertEquals(Color(0xFFFFD60A), fpsHealthColor(75.0, 120f))
        assertEquals(Color(0xFFFF453A), fpsHealthColor(42.0, 120f))
        assertEquals(Color(0xFF30D158), fpsHealthColor(58.0, 60f))
    }

    @Test
    fun overlayRespondsToFpsCounterPrefAndSuppressedState() {
        var suppressed by mutableStateOf(false)

        rule.mainClock.autoAdvance = false
        try {
            rule.setContent {
                Box(Modifier.fillMaxSize()) {
                    FpsCounterOverlay(
                        modifier = Modifier.align(Alignment.TopEnd),
                        suppressed = suppressed,
                    )
                }
            }

            rule.mainClock.advanceTimeByFrame()
            rule.onNodeWithTag("fps_counter_overlay").assertDoesNotExist()

            FpsCounterPref.set(true)
            Snapshot.sendApplyNotifications()
            repeat(5) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithTag("fps_counter_overlay").assertIsDisplayed()

            suppressed = true
            Snapshot.sendApplyNotifications()
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithTag("fps_counter_overlay").assertDoesNotExist()
        } finally {
            rule.mainClock.autoAdvance = true
            FpsCounterPref.set(false)
            Snapshot.sendApplyNotifications()
        }
    }

    @Test
    fun holdingAppTogglesTheCounterWithoutOpeningThePage() {
        var clicks = 0
        rule.mainClock.autoAdvance = false
        try {
            rule.setContent {
                Box(Modifier.size(96.dp).fpsCounterHold().clickable { clicks++ }.testTag("app"))
            }
            rule.mainClock.advanceTimeByFrame()
            val row = rule.onNodeWithTag("app")
            row.performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(4_900)
            assertFalse(FpsCounterPref.on)
            rule.mainClock.advanceTimeBy(150)
            assertTrue(FpsCounterPref.on)
            row.performTouchInput { up() }
            rule.mainClock.advanceTimeByFrame()
            assertEquals(0, clicks)
        } finally {
            FpsCounterPref.set(false)
            rule.mainClock.autoAdvance = true
        }
    }
}
