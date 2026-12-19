package com.music.spotui.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.preferences.ActiveHolidayState
import com.music.spotui.data.preferences.HolidayEventPref
import com.music.spotui.data.preferences.HolidayKind
import com.music.spotui.data.preferences.HolidayMode
import com.music.spotui.di.Graph
import com.music.spotui.ui.look.LocalReduceMotion
import org.junit.Assert.assertEquals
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
class SeasonalOverlayTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setup() {
        Graph.init(ApplicationProvider.getApplicationContext())
        HolidayEventPref.set(ApplicationProvider.getApplicationContext(), HolidayMode.AUTO)
    }

    @Test
    fun seasonalOverlayAndHolidayAvatarHatsRenderCleanlyAcrossModesAndReduceMotion() {
        var holiday by mutableStateOf(HolidayKind.WINTER)
        var suppressed by mutableStateOf(false)
        var reduce by mutableStateOf(false)

        rule.mainClock.autoAdvance = false
        try {
            rule.setContent {
                CompositionLocalProvider(LocalReduceMotion provides reduce) {
                    Box(Modifier.size(360.dp, 640.dp)) {
                        HolidayPersonalAvatar(holiday = holiday, modifier = Modifier.size(44.dp).testTag("avatarHat")) {
                            Box(Modifier.size(44.dp).clip(CircleShape).background(Color.Green))
                        }
                        SeasonalParticleOverlay(
                            holiday = holiday,
                            suppressed = suppressed,
                            modifier = Modifier.fillMaxSize().testTag("seasonalParticles"),
                        )
                    }
                }
            }

            repeat(5) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithTag("avatarHat").assertIsDisplayed()

            holiday = HolidayKind.HALLOWEEN
            repeat(5) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithTag("avatarHat").assertIsDisplayed()

            suppressed = true
            repeat(3) { rule.mainClock.advanceTimeByFrame() }

            suppressed = false
            reduce = true
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        // With Reduce Motion enabled, SeasonalParticleOverlay leaves composition and becomes idle cleanly.
        rule.waitForIdle()
    }

    @Test
    fun holidayEventPrefTogglesActiveHolidayImmediately() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val october = java.time.LocalDateTime.of(2026, 10, 31, 12, 0)
        ActiveHolidayState.refresh(october)
        assertEquals(HolidayKind.HALLOWEEN, ActiveHolidayState.current)
        org.junit.Assert.assertTrue(HolidayEventPref.inSeason())

        HolidayEventPref.set(ctx, HolidayMode.OFF)
        ActiveHolidayState.refresh(october)
        assertEquals(HolidayKind.NONE, ActiveHolidayState.current)
        org.junit.Assert.assertTrue(HolidayEventPref.inSeason())
        ActiveHolidayState.refresh(java.time.LocalDateTime.of(2026, 7, 1, 12, 0))
        org.junit.Assert.assertFalse(HolidayEventPref.inSeason())

        HolidayEventPref.set(ctx, HolidayMode.AUTO)
        assertEquals(HolidayEventPref.resolve(), ActiveHolidayState.current)
    }

    @Test
    fun seasonalSpritesRemainVisibleAgainstOledBlackWithoutOpaqueness() {
        val bank = SeasonalSpriteBank()
        try {
            fun countVisiblePixels(bmp: android.graphics.Bitmap): Pair<Int, Int> {
                var visible = 0
                var maxChannel = 0
                for (y in 0 until bmp.height) {
                    for (x in 0 until bmp.width) {
                        val px = bmp.getPixel(x, y)
                        val a = android.graphics.Color.alpha(px)
                        if (a >= 96) {
                            val ch = maxOf(
                                android.graphics.Color.red(px),
                                android.graphics.Color.green(px),
                                android.graphics.Color.blue(px),
                            )
                            if (ch >= 140) visible++
                            if (ch > maxChannel) maxChannel = ch
                        }
                    }
                }
                return visible to maxChannel
            }

            val (batVisible, batMaxCh) = countVisiblePixels(bank.hwBat)
            val (amberVisible, amberMaxCh) = countVisiblePixels(bank.hwAmber)
            val (violetVisible, violetMaxCh) = countVisiblePixels(bank.hwViolet)
            org.junit.Assert.assertTrue("bat silhouette rim/eyes must be visible on black ($batVisible, max=$batMaxCh)", batVisible >= 25 && batMaxCh >= 180)
            org.junit.Assert.assertTrue("amber embers must stand out cleanly on black ($amberVisible, max=$amberMaxCh)", amberVisible >= 20 && amberMaxCh >= 200)
            org.junit.Assert.assertTrue("violet particles must stand out cleanly on black ($violetVisible, max=$violetMaxCh)", violetVisible >= 20 && violetMaxCh >= 200)
        } finally {
            bank.recycle()
        }
    }

    @Test
    fun halloweenSpawnsMultipleBatsFlyingInVariedRandomDirections() {
        val sim = KotlinSeasonalFallback(72, seed = 20261204L)
        val out = FloatArray(72 * 5)

        val nSaver = sim.step(16, style = 1, wPx = 1080f, hPx = 2400f, density = 3f, dtSec = 0.016f, t = 0.5f, out = out)
        val saverBats = (0 until nSaver).count { out[it * 5 + 4].toInt() == 4 }
        org.junit.Assert.assertTrue("expected at least 3 bats even on Battery Saver ($saverBats)", saverBats >= 3)

        val nNormal = sim.step(28, style = 1, wPx = 1080f, hPx = 2400f, density = 3f, dtSec = 0.016f, t = 1.0f, out = out)
        val batIndices = (0 until nNormal).filter { out[it * 5 + 4].toInt() == 4 }
        org.junit.Assert.assertTrue("expected >= 4 bats on normal viewport, got ${batIndices.size}", batIndices.size >= 4)
        val startX = batIndices.map { out[it * 5] }
        val startRadii = batIndices.map { out[it * 5 + 2] }

        sim.step(28, style = 1, wPx = 1080f, hPx = 2400f, density = 3f, dtSec = 0.032f, t = 1.032f, out = out)
        val endX = batIndices.map { out[it * 5] }
        val endRadii = batIndices.map { out[it * 5 + 2] }

        assertEquals("bat scales must stay static across frames", startRadii, endRadii)
        val movedLeft = startX.zip(endX).any { (a, b) -> b < a }
        val movedRight = startX.zip(endX).any { (a, b) -> b > a }
        org.junit.Assert.assertTrue("bats must fly both left and right randomly ($startX -> $endX)", movedLeft && movedRight)
    }
}
