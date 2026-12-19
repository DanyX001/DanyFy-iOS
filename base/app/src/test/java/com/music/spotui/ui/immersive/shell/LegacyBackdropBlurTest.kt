/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.immersive.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.immersive.shell.backdrop.Backdrop
import com.music.spotui.ui.immersive.shell.backdrop.drawBackdrop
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
class LegacyBackdropBlurTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun softensBothAxesAndFollowsChangesInTheBackdrop() {
        val edge = mutableIntStateOf(90)
        val source = object : Backdrop {
            override val isCoordinatesDependent = false

            override fun DrawScope.drawBackdrop(
                density: Density,
                coordinates: LayoutCoordinates?,
                layerBlock: (GraphicsLayerScope.() -> Unit)?,
            ) {
                drawRect(Color.Black, topLeft = Offset(-250f, -250f), size = Size(600f, 600f))
                drawRect(Color.White, topLeft = Offset(edge.intValue.toFloat(), 60f), size = Size(250f, 250f))
            }
        }
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(
                    Modifier.size(180.dp, 120.dp).testTag("frost")
                        .drawBackdrop(
                            backdrop = source,
                            shape = { RectangleShape },
                            effects = {},
                            highlight = null,
                            shadow = null,
                            backdropScale = 0.2f,
                            legacyBlurDp = ChromeFrostBlur,
                        ),
                )
            }
        }

        val frost = rule.onNodeWithTag("frost")
        val pixels = frost.captureToImage().toPixelMap()
        assertTrue(pixels[20, 100].red < 0.06f)
        assertTrue(pixels[80, 100].red in 0.10f..0.48f)
        assertTrue(pixels[100, 100].red in 0.52f..0.95f)
        assertTrue(pixels[155, 100].red > 0.92f)
        assertTrue(pixels[155, 50].red in 0.10f..0.48f)
        assertTrue(pixels[155, 70].red in 0.52f..0.95f)

        rule.runOnIdle { edge.intValue = 130 }
        val moved = frost.captureToImage().toPixelMap()
        assertTrue(moved[100, 100].red < pixels[100, 100].red - 0.5f)
        assertTrue(moved[120, 100].red in 0.10f..0.48f)
    }
}
