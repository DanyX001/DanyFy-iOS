package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.danyfy.engine.BuildConfig
import com.danyfy.engine.R
import com.danyfy.extensions.Catalog
import com.music.spotui.di.Graph
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.ui.look.ProvideLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
class ExtensionMarketTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
    }

    @Test fun `official market points to self-hosted portal and resolves preview media URLs`() {
        assertEquals("http://5.252.101.69:8096/extensions/index.json", ExtensionStore.OFFICIAL_REPO)
        assertFalse(ExtensionStore.OFFICIAL_REPO.contains("github", ignoreCase = true))
        assertTrue(BuildConfig.UPDATE_REPO.isEmpty())

        assertTrue(ExtensionStore.isOfficialMediaUrl("http://5.252.101.69:8096/extensions/motion-canvas-preview.png"))
        assertTrue(ExtensionStore.isOfficialMediaUrl("https://cdn.example.com/preview.png"))
        assertFalse(ExtensionStore.isOfficialMediaUrl("http://example.com/preview.png"))
        assertFalse(ExtensionStore.isOfficialMediaUrl(null))

        val entry = Catalog.Entry(
            id = "io.danyfy.motioncanvas",
            name = "Motion Canvas",
            version = "1.0.6",
            versionCode = 7,
            author = "DanyFy Visuals Lab",
            url = "DanyFy-MotionCanvas-v1.0.6.zip",
            sha256 = "abc",
            iconUrl = "motion-canvas-icon.png",
            previewUrl = "motion-canvas-preview.png",
            screenshots = listOf("motion-canvas-preview.png"),
        )
        assertEquals(
            listOf("http://5.252.101.69:8096/extensions/motion-canvas-preview.png"),
            previewsOf(ExtensionStore.OFFICIAL_REPO, entry),
        )
    }

    @Test fun `extensions setup step hides GitHub GitLab and Codeberg wording`() {
        rule.setContent {
            MaterialTheme {
                ProvideLook {
                    ExtensionsStep(onBrowse = {}, onLater = {})
                }
            }
        }
        rule.onNodeWithText(app.getString(R.string.setup_ext_title)).assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.setup_ext_browse)).assertIsDisplayed()
        rule.onAllNodesWithText(app.getString(R.string.setup_ext_where)).assertCountEquals(0)
        rule.onAllNodesWithText("GitHub", substring = true, ignoreCase = true).assertCountEquals(0)
        rule.onAllNodesWithText("GitLab", substring = true, ignoreCase = true).assertCountEquals(0)
        rule.onAllNodesWithText("Codeberg", substring = true, ignoreCase = true).assertCountEquals(0)
    }

    @Test fun `user-facing app strings exclude GitHub code hosts and open-source notices`() {
        val checked = listOf(
            R.string.about_detail,
            R.string.about_github,
            R.string.about_github_detail,
            R.string.about_free,
            R.string.support_row_detail,
            R.string.support_github_action,
            R.string.setup_ext_where,
            R.string.settings_update_rate_limited,
            R.string.extensions_github_title,
            R.string.extensions_github_note,
            R.string.extension_rated,
            R.string.extension_signin_title,
            R.string.extension_signin_open,
            R.string.extension_detail_github,
            R.string.extension_detail_ref,
            R.string.extensions_guide,
        )
        val forbidden = listOf("github", "gitlab", "codeberg", "open source", "source code")
        for (res in checked) {
            val text = app.getString(res).lowercase()
            for (term in forbidden) {
                assertFalse("Unexpected '$term' in $res: $text", text.contains(term))
            }
        }
    }

    @Test fun `preview gallery renders without GitHub author suffix`() {
        var resolvedAuthor = ""
        rule.setContent {
            MaterialTheme {
                ProvideLook {
                    resolvedAuthor = authorLine("DanyFy Visuals Lab", null)
                    StorePreviewGallery(
                        urls = listOf("http://5.252.101.69:8096/extensions/motion-canvas-preview.png"),
                        compact = true,
                    )
                }
            }
        }
        assertEquals("by DanyFy Visuals Lab", resolvedAuthor)
        assertFalse(resolvedAuthor.contains("not verified", ignoreCase = true))
        rule.onNodeWithContentDescription(app.getString(R.string.extension_preview)).assertIsDisplayed()
        // Tapping opens the full-screen preview dialog (second image node with the same description).
        rule.onNodeWithContentDescription(app.getString(R.string.extension_preview)).performClick()
        rule.waitForIdle()
        rule.onAllNodesWithContentDescription(app.getString(R.string.extension_preview)).assertCountEquals(2)
    }
}
