/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class AccentColourWheelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersTheWheelAndContinuesSelectingAfterRecomposition() {
        val hue = mutableFloatStateOf(30f)
        val saturation = mutableFloatStateOf(0.4f)
        rule.setContent {
            AccentColourWheel(
                hue = hue.floatValue,
                saturation = saturation.floatValue,
                preview = Color.hsv(hue.floatValue, saturation.floatValue, 1f),
                modifier = Modifier.testTag("wheel"),
                onSelect = { angle, distance ->
                    hue.floatValue = angle
                    saturation.floatValue = distance
                },
            )
        }

        val wheel = rule.onNodeWithTag("wheel")
        val pixels = wheel.captureToImage().toPixelMap()
        val right = pixels[pixels.width * 4 / 5, pixels.height / 2]
        val left = pixels[pixels.width / 5, pixels.height / 2]
        assertTrue(right.red > 0.9f && right.green < 0.5f && right.blue < 0.5f)
        assertTrue(left.red < 0.5f && left.green > 0.9f && left.blue > 0.9f)

        wheel.performTouchInput { down(Offset(centerX, centerY * 0.5f)) }
        rule.runOnIdle { assertEquals(90f, hue.floatValue, 1f) }
        wheel.performTouchInput {
            moveTo(Offset(-10f, centerY))
            up()
        }
        rule.runOnIdle {
            assertEquals(180f, hue.floatValue, 1f)
            assertEquals(1f, saturation.floatValue, 0.001f)
        }
    }
}
