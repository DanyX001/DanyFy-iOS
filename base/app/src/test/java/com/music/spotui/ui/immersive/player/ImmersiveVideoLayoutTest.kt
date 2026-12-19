package com.music.spotui.ui.immersive.player

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import com.danyfy.engine.R
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.ui.components.ProvideWindowSize
import com.music.spotui.ui.navigation.LocalPageSettled
import com.music.spotui.ui.theme.SpotuiTheme
import com.music.spotui.video.AudioAlign
import com.music.spotui.video.MusicVideoController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h915dp-xxhdpi")
class ImmersiveVideoLayoutTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @After
    fun tearDown() {
        MusicVideoController.on.value = false
        MusicVideoController.fullscreen.value = false
        MusicVideoController.state.value = MusicVideoController.State.Idle
        MusicVideoController.aspect.floatValue = 16f / 9f
    }

    @Test
    fun portraitVideoCardFits16By9WithoutSquareLetterboxAndKeepsFullscreenInsideVideo() {
        val trackId = "0VjIjW4GlUZAMYd2vXMi3b"
        MusicVideoPref.set(rule.activity, true)
        MusicVideoController.aspect.floatValue = 16f / 9f
        MusicVideoController.state.value = MusicVideoController.State.Ready(
            trackId = trackId,
            videoUrl = "https://www.youtube.com/watch?v=4NRXx6U8ABQ",
            map = AudioAlign.TimeMap(listOf(AudioAlign.Segment(0L, 200_000L, 0L)), score = 0.9),
            mapComplete = true,
        )
        MusicVideoController.on.value = true
        MusicVideoController.fullscreen.value = false

        rule.setContent {
            SpotuiTheme {
                ProvideWindowSize {
                    CompositionLocalProvider(LocalPageSettled provides mutableStateOf(true)) {
                        ImmersivePlayer(
                            state = ImmersivePlayerState(
                                title = "Blinding Lights",
                                artist = "The Weeknd",
                                trackId = trackId,
                                actualTitle = "Blinding Lights",
                                actualArtist = "The Weeknd",
                                actualDurationMs = 200_000L,
                                durationMs = 200_000L,
                                playing = true,
                            ),
                            actions = ImmersivePlayerActions(),
                        )
                    }
                }
            }
        }

        val slot = rule.onNodeWithTag("portraitArtwork", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val card = rule.onNodeWithTag("immersiveVideoCard", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val fullscreen = rule.onNodeWithContentDescription(
            rule.activity.getString(R.string.video_fullscreen_enter),
            useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot

        // Video card matches 16:9 width-to-height ratio instead of filling the 1:1 square slot.
        assertEquals(slot.width, card.width, 2f)
        assertEquals(16f / 9f, card.width / card.height, 0.05f)
        assertTrue("Expected 16:9 card height (${card.height}) < square slot height (${slot.height})", card.height < slot.height * 0.7f)

        // Fullscreen icon sits inside the 16:9 video's bottom-right corner, not below it in a black bar.
        assertTrue(fullscreen.top >= card.top - 1f)
        assertTrue(fullscreen.bottom <= card.bottom + 1f)
        assertTrue(fullscreen.right <= card.right + 1f)
    }

    @Test
    fun crossfadeStateKeepsConfirmedTrackMetadataSeparateFromOutgoingWords() {
        val state = ImmersivePlayerState(
            title = "Paint The Town Red",
            artist = "Doja Cat",
            trackId = "0VjIjW4GlUZAMYd2vXMi3b",
            actualTitle = "Blinding Lights",
            actualArtist = "The Weeknd",
            actualDurationMs = 200_000L,
            durationMs = 231_000L,
        )
        assertEquals("Paint The Town Red", state.title)
        assertEquals("Doja Cat", state.artist)
        assertEquals("Blinding Lights", state.actualTitle)
        assertEquals("The Weeknd", state.actualArtist)
        assertEquals(200_000L, state.actualDurationMs)
    }
}
