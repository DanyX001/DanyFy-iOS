/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.music.spotui.ui.look.LocalReduceMotion
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeLibraryLoadingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun openingHomeDoesNotStartLoadingTheLibraryTab() {
        var libraryLoads = 0
        rule.runOnIdle { HomeLibraryPagerState.reset() }
        rule.setContent {
            CompositionLocalProvider(LocalReduceMotion provides true) {
                HomeLibraryPagerHost(
                    homeContent = { Text("Home") },
                    libraryContent = {
                        LaunchedEffect(Unit) { libraryLoads++ }
                        Text("Library")
                    },
                )
            }
        }
        try {
            rule.onNodeWithText("Home").assertIsDisplayed()
            rule.runOnIdle {
                assertEquals(0, libraryLoads)
                HomeLibraryPagerState.select(HomeLibraryPagerState.PAGE_LIBRARY, animate = false)
            }
            rule.onNodeWithText("Library").assertIsDisplayed()
            rule.runOnIdle { assertEquals(1, libraryLoads) }
        } finally {
            rule.runOnIdle { HomeLibraryPagerState.reset() }
        }
    }
}
