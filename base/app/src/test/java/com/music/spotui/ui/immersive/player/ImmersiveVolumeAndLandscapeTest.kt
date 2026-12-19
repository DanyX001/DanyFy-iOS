/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.immersive.player

import android.app.Application
import android.graphics.Bitmap
import android.media.AudioManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.danyfy.engine.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.CanvasResolver
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.Look
import com.music.spotui.data.preferences.PlayerSourceLinePref
import com.music.spotui.di.Graph
import com.music.spotui.di.Spatial
import com.music.spotui.ui.components.ProvideWindowSize
import com.music.spotui.ui.look.LocalLook
import com.music.spotui.ui.look.ScrubSpeed
import com.music.spotui.ui.look.ThinSlider
import com.music.spotui.ui.look.scrubSpeedForVerticalDp
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.theme.SpotuiTheme
import com.music.spotui.ui.viewmodel.LyricsViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w891dp-h411dp-land-xxhdpi", application = Application::class)
class ImmersiveVolumeAndLandscapeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun initGraph() {
        Graph.init(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun swipeOnlySliderIgnoresTapAndTriggersGrabBounceOnHoldBeforeRelativeSwipe() {
        var volume by mutableFloatStateOf(0.35f)
        val grabs = mutableListOf<Boolean>()
        var calls = 0

        rule.setContent {
            Box(Modifier.width(300.dp)) {
                ThinSlider(
                    value = { volume },
                    onValueChange = {
                        volume = it
                        calls++
                    },
                    swipeOnly = true,
                    onGrabChanged = { grabs.add(it) },
                    modifier = Modifier.testTag("vol"),
                )
            }
        }

        val node = rule.onNodeWithTag("vol")
        // Bare click near 85% width must NOT jump volume or trigger a grab bounce.
        node.performTouchInput { click(Offset(width * 0.85f, centerY)) }
        rule.waitForIdle()
        assertEquals(0.35f, volume, 0.001f)
        assertEquals(0, calls)
        assertTrue(grabs.isEmpty())

        // Press and hold past hold-grab delay -> latches grab animation without altering value,
        // then swiping right applies relative delta instead of snapping to finger X.
        node.performTouchInput { down(Offset(width * 0.20f, centerY)) }
        rule.mainClock.advanceTimeBy(180)
        rule.waitForIdle()
        assertEquals(listOf(true), grabs)
        assertEquals(0.35f, volume, 0.001f)

        node.performTouchInput {
            moveBy(Offset(width * 0.30f, 0f))
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf(true, false), grabs)
        assertTrue("Volume should increase moderately by relative drag, not snap to 0.50: $volume", volume > 0.50f && volume < 0.72f)
    }

    @Test
    fun swipeOnlySliderYieldsVerticalSwipe() {
        var volume by mutableFloatStateOf(0.42f)
        rule.setContent {
            Box(Modifier.width(300.dp)) {
                ThinSlider(
                    value = { volume },
                    onValueChange = { volume = it },
                    swipeOnly = true,
                    modifier = Modifier.testTag("vol"),
                )
            }
        }
        rule.onNodeWithTag("vol").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 140f)
        }
        rule.waitForIdle()
        assertEquals(0.42f, volume, 0.001f)
    }

    @Test
    fun playerVolumeDragTracksSnapshotAndThrottlesToStep() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val audio = ctx.getSystemService(AudioManager::class.java)!!
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val vol = PlayerVolume(audio, scope)
            assertFalse(vol.dragging)

            vol.drag(0.50f)
            assertTrue(vol.dragging)
            assertEquals(0.50f, vol.dragFraction, 0.001f)
            assertEquals(kotlin.math.round(0.50f * max).toInt(), audio.getStreamVolume(AudioManager.STREAM_MUSIC))

            vol.drag(0.80f)
            assertEquals(0.80f, vol.dragFraction, 0.001f)
            assertEquals(kotlin.math.round(0.80f * max).toInt(), audio.getStreamVolume(AudioManager.STREAM_MUSIC))

            vol.release()
            assertFalse(vol.dragging)
            assertEquals(0.80f, vol.level.value, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun landscapePlayerKeepsItsArtworkAndCreditsInPlaceWhileLyricsAndQueueOpen() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            SpotuiTheme {
                CompositionLocalProvider(
                    LocalLook provides Look.IMMERSIVE,
                    androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides rule.activity,
                ) {
                    ProvideWindowSize {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            ImmersivePlayer(
                                state = ImmersivePlayerState(
                                    title = "Magnolia",
                                    artist = "Playboi Carti",
                                    album = "Playboi Carti",
                                    explicit = true,
                                    playing = true,
                                    liked = false,
                                    positionMs = { 42_000L },
                                    durationMs = 181_000L,
                                ),
                                actions = ImmersivePlayerActions(),
                            )
                        }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(600)

        // Controls panel shows Pause and Volume bar unclipped even on 411dp tall landscape phone.
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        rule.onNodeWithContentDescription("Volume down").assertIsDisplayed()
        rule.onNodeWithTag("landscapeArtwork").assertIsDisplayed()
        val volNode = rule.onNodeWithContentDescription("Volume down").fetchSemanticsNode()
        val viewport = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val rootHeight = viewport.height
        assertTrue("Volume row should fit inside 411dp landscape viewport: ${volNode.boundsInRoot.bottom} <= $rootHeight", volNode.boundsInRoot.bottom <= rootHeight)
        val cover = rule.onNodeWithTag("landscapeArtwork")
        val credits = rule.onNodeWithTag("landscapeCredits")
        val originalCover = cover.fetchSemanticsNode().boundsInRoot
        val originalCredits = credits.fetchSemanticsNode().boundsInRoot
        assertTrue(originalCredits.left - originalCover.right >= viewport.width * 0.06f)
        val originalPause = rule.onNodeWithContentDescription("Pause").fetchSemanticsNode().boundsInRoot

        // Lyrics uses the same header and cover geometry and hides both transport and action buttons for maximum lyric room.
        rule.onNodeWithContentDescription("Lyrics").performClick()
        rule.mainClock.advanceTimeBy(600)

        rule.onNodeWithTag("landscapeArtwork").assertIsDisplayed()
        rule.onNodeWithText("Magnolia").assertIsDisplayed()
        rule.onNodeWithText("Playboi Carti").assertIsDisplayed()
        val splitArt = rule.onNodeWithTag("landscapeArtwork").fetchSemanticsNode().boundsInRoot
        val splitTitle = rule.onNodeWithText("Magnolia").fetchSemanticsNode().boundsInRoot
        assertEquals(originalCover, splitArt)
        assertEquals(originalCredits, credits.fetchSemanticsNode().boundsInRoot)
        assertTrue("Left artwork stays cleanly left of right-pane credits: ${splitArt.right} < ${splitTitle.left}", splitArt.right < splitTitle.left)
        assertTrue("Track title stays pinned near top of right column: ${splitTitle.top} < ${rootHeight * 0.35f}", splitTitle.top < rootHeight * 0.35f)
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Pause")).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Volume down")).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Close the lyrics")).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(rule.activity.getString(R.string.immersive_player_devices))).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(rule.activity.getString(R.string.immersive_player_queue))).fetchSemanticsNodes().isEmpty())

        // Tapping the middle of the lyrics panel does NOT reveal playback controls.
        rule.onNodeWithTag("landscapePanelContent").performTouchInput { click() }
        rule.mainClock.advanceTimeBy(400)
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasTestTag("landscapeSplitControls")).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Pause")).fetchSemanticsNodes().isEmpty())

        // Tapping left artwork (outside lyrics) shows controls + action buttons ON THE LYRICS (RIGHT) SIDE for ~2.8s, then auto-hides all of them.
        rule.onNodeWithTag("landscapeArtwork").performClick()
        rule.mainClock.advanceTimeBy(400)
        rule.onNodeWithTag("landscapeSplitControls").assertIsDisplayed()
        val controlsBounds = rule.onNodeWithTag("landscapeSplitControls").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Temporary controls must appear on the right/lyrics side (to the right of left artwork): ${controlsBounds.left} >= ${splitArt.right}",
            controlsBounds.left >= splitArt.right,
        )
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        assertEquals(originalPause, rule.onNodeWithContentDescription("Pause").fetchSemanticsNode().boundsInRoot)
        rule.onNodeWithContentDescription("Volume down").assertIsDisplayed()
        rule.onNodeWithContentDescription("Close the lyrics").assertIsDisplayed()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.immersive_player_devices)).assertIsDisplayed()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.immersive_player_queue)).assertIsDisplayed()

        // After ~3 seconds with no input, controls AND action buttons fade back out cleanly.
        rule.mainClock.advanceTimeBy(3100)
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Pause")).fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Close the lyrics")).fetchSemanticsNodes().isEmpty())

        // The artwork side / bare edge can reveal controls again and switch to Queue from the revealed action row.
        val rootBounds = rule.onRoot().fetchSemanticsNode().boundsInRoot
        rule.onRoot().performTouchInput { click(Offset(6f, rootBounds.height * 0.5f)) }
        rule.mainClock.advanceTimeBy(400)
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.immersive_player_queue)).performClick()
        rule.mainClock.advanceTimeBy(600)
        assertEquals(originalCover, cover.fetchSemanticsNode().boundsInRoot)
        assertEquals(originalCredits, credits.fetchSemanticsNode().boundsInRoot)
        rule.mainClock.autoAdvance = true
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.immersive_player_queue_close)).performClick()
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        rule.onNodeWithContentDescription("Volume down").assertIsDisplayed()
    }

    @Test
    fun landscapeCanvasFillsTheLeftSideAndRemainsVisibleWithLyrics() {
        val trackId = "0123456789abcdefghijAB"
        val file = File.createTempFile("landscape-canvas", ".png", rule.activity.cacheDir)
        val bitmap = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(40, 130, 230))
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val resolver = ReflectionHelpers.getStaticField<CanvasResolver>(Api::class.java, "canvasResolver")
        runBlocking {
            resolver.getOrFetch(trackId, isReady = { true }) {
                com.danyfy.api.Canvas("fixture", file.toURI().toString(), "IMAGE")
            }
        }
        try {
            rule.setContent {
                SpotuiTheme {
                    ProvideWindowSize {
                        ImmersivePlayer(
                            state = ImmersivePlayerState(title = "A song", artist = "An artist", trackId = trackId),
                            actions = ImmersivePlayerActions(),
                        )
                    }
                }
            }
            val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
            val canvas = rule.onNodeWithTag("landscapeCanvas", useUnmergedTree = true)
            val frame = canvas.fetchSemanticsNode().boundsInRoot
            assertEquals(root.left, frame.left, 1f)
            assertEquals(root.top, frame.top, 1f)
            assertEquals(root.bottom, frame.bottom, 1f)
            val credits = rule.onNodeWithTag("landscapeCredits").fetchSemanticsNode().boundsInRoot
            assertTrue(credits.left - frame.right >= root.width * 0.025f)
            fun framePixels() = rule.onRoot().captureToImage().toPixelMap()
            val left = (root.width * 0.08f).toInt()
            val nearEdge = (frame.right - root.width * 0.014f).toInt()
            val middle = root.center.y.toInt()
            rule.waitUntil(5_000) { framePixels()[left, middle].blue > 0.8f }
            assertTrue(framePixels()[nearEdge, middle].blue < 0.4f)

            rule.runOnIdle {
                val vm = ViewModelProvider(rule.activity)[LyricsViewModel::class.java]
                ReflectionHelpers.getField<MutableStateFlow<LyricsViewModel.State>>(vm, "_state").value =
                    LyricsViewModel.State.Loaded(Lyrics(listOf(LyricLine(0L, "The current line")), synced = true))
            }
            rule.onNodeWithContentDescription("Lyrics").performClick()
            rule.onNodeWithText("The current line").assertIsDisplayed()
            assertEquals(frame, canvas.fetchSemanticsNode().boundsInRoot)
            assertTrue(framePixels()[left, middle].blue > 0.8f)
        } finally {
            Api.clearCanvasCache()
            file.delete()
        }
    }

    @Test
    @Config(sdk = [29])
    fun landscapePlayerHidesAndRestoresTheStatusBar() {
        rule.setContent {
            SpotuiTheme {
                ProvideWindowSize { ImmersivePlayerOverlay(rememberNavController()) }
            }
        }
        val decor = rule.activity.window.decorView
        fun statusHidden() = decor.systemUiVisibility and android.view.View.SYSTEM_UI_FLAG_FULLSCREEN != 0
        fun navHidden() = decor.systemUiVisibility and android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0
        rule.runOnIdle {
            assertFalse(statusHidden())
            assertFalse(navHidden())
        }
        try {
            rule.runOnIdle { PlayerSheet.show() }
            rule.waitForIdle()
            rule.runOnIdle {
                assertTrue(statusHidden())
                assertTrue(navHidden())
            }
        } finally {
            rule.runOnIdle { PlayerSheet.close() }
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertFalse(statusHidden())
            assertFalse(navHidden())
        }
    }

    @Test
    fun landscapeTopEdgeSwipeForStatusBarDoesNotDismissPlayerWhileLowerSwipeDoes() {
        rule.setContent {
            SpotuiTheme {
                CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                    ProvideWindowSize {
                        Box(Modifier.fillMaxSize()) { ImmersivePlayerOverlay(rememberNavController()) }
                    }
                }
            }
        }
        try {
            rule.runOnIdle { PlayerSheet.show() }
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
            val density = rule.activity.resources.displayMetrics.density
            val root = rule.onRoot().fetchSemanticsNode().boundsInRoot

            // Pulling down or tapping near the top status-bar/clock edge must NOT close the player.
            val handle = rule.onNodeWithTag("landscapeDismissHandle", useUnmergedTree = true).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertTrue("Landscape dismiss handle must leave top-edge clearance for the status bar", handle.top >= 12f * density)

            rule.onRoot().performTouchInput {
                swipeDown(startY = 6f * density, endY = 220f * density, durationMillis = 500)
            }
            rule.mainClock.advanceTimeBy(800)
            rule.runOnIdle { assertTrue("Top-edge status bar swipe must not dismiss landscape player", PlayerSheet.open.value) }
            rule.onRoot().performTouchInput {
                click(Offset(48f * density, 10f * density))
            }
            rule.mainClock.advanceTimeBy(400)
            rule.runOnIdle { assertTrue("Top-corner status bar tap must not dismiss landscape player", PlayerSheet.open.value) }

            // Dragging the centered grab handle bar down MUST dismiss the landscape player.
            rule.onRoot().performTouchInput {
                swipe(
                    start = handle.center,
                    end = Offset(handle.center.x, root.bottom - 10f),
                    durationMillis = 500,
                )
            }
            rule.mainClock.advanceTimeBy(800)
            rule.runOnIdle { assertFalse("Dragging the landscape grab handle bar must dismiss player", PlayerSheet.open.value) }

            // Re-open and verify dragging lower on the artwork/body also dismisses cleanly.
            rule.runOnIdle { PlayerSheet.show() }
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
            val art = rule.onNodeWithTag("landscapeArtwork", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            rule.onRoot().performTouchInput {
                swipeDown(startY = maxOf(art.top + 48f * density, 80f * density), endY = root.bottom - 10f, durationMillis = 500)
            }
            rule.mainClock.advanceTimeBy(800)
            rule.runOnIdle { assertFalse("Normal downward drag should still dismiss landscape player", PlayerSheet.open.value) }
        } finally {
            rule.runOnIdle { PlayerSheet.close() }
        }
    }

    @Test
    fun landscapeLyricsKeepVideoVisibleSideBySideWhenSwitchedToVideo() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val trackId = "1158ckiB5S4cpsdYHDB9IF"
        val mv = com.music.spotui.video.MusicVideoController
        val prevPref = com.music.spotui.data.preferences.MusicVideoPref.on
        val prevOn = mv.on.value
        val prevState = mv.state.value
        val prevFullscreen = mv.fullscreen.value
        com.music.spotui.data.preferences.MusicVideoPref.set(ctx, true)
        mv.state.value = com.music.spotui.video.MusicVideoController.State.Ready(
            trackId = trackId,
            videoUrl = "https://example.invalid/video.mp4",
            map = com.music.spotui.video.AudioAlign.TimeMap(
                segments = listOf(com.music.spotui.video.AudioAlign.Segment(0L, 200_000L, 0L)),
                score = 1.0,
            ),
            mapComplete = true,
        )
        mv.on.value = true
        mv.fullscreen.value = false
        try {
            rule.setContent {
                SpotuiTheme {
                    CompositionLocalProvider(
                        LocalLook provides Look.IMMERSIVE,
                        androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides rule.activity,
                    ) {
                        ProvideWindowSize {
                            ImmersivePlayer(
                                state = ImmersivePlayerState(
                                    title = "My Own Summer (Shove It)",
                                    artist = "Deftones",
                                    trackId = trackId,
                                    playing = true,
                                    positionMs = { 10_000L },
                                    durationMs = 214_000L,
                                ),
                                actions = ImmersivePlayerActions(),
                            )
                        }
                    }
                }
            }
            rule.runOnIdle {
                val vm = ViewModelProvider(rule.activity)[LyricsViewModel::class.java]
                ReflectionHelpers.getField<MutableStateFlow<LyricsViewModel.State>>(vm, "_state").value =
                    LyricsViewModel.State.Loaded(Lyrics(listOf(LyricLine(0L, "Come, shove it")), synced = true))
            }
            rule.waitForIdle()
            val enterFullscreenDesc = rule.activity.getString(R.string.video_fullscreen_enter)
            rule.onNodeWithContentDescription(enterFullscreenDesc, useUnmergedTree = true).assertIsDisplayed()

            // Open lyrics while video is on: BOTH the video frame on the left AND lyrics on the right stay visible.
            rule.onNodeWithContentDescription("Lyrics").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Come, shove it").assertIsDisplayed()
            rule.onNodeWithContentDescription(enterFullscreenDesc, useUnmergedTree = true).assertIsDisplayed()
        } finally {
            mv.fullscreen.value = prevFullscreen
            mv.on.value = prevOn
            mv.state.value = prevState
            com.music.spotui.data.preferences.MusicVideoPref.set(ctx, prevPref)
        }
    }

    @Test
    fun variableScrubSpeedAndAudioQualityBadgeMapCleanly() {
        assertEquals(ScrubSpeed.FULL, scrubSpeedForVerticalDp(10f))
        assertEquals(ScrubSpeed.HALF, scrubSpeedForVerticalDp(40f))
        assertEquals(ScrubSpeed.QUARTER, scrubSpeedForVerticalDp(85f))
        assertEquals(ScrubSpeed.FINE, scrubSpeedForVerticalDp(130f))

        assertEquals("Lossless", formatQualityBadge("Download · FLAC 44.1 kHz", 44_100, 16, spatialOn = false)?.text)
        assertEquals("Hi-Res Lossless", formatQualityBadge("Local · FLAC 96 kHz", 96_000, 24, spatialOn = false)?.text)
        assertEquals("Spatial Audio", formatQualityBadge("", 0, 16, spatialOn = true)?.text)
        assertEquals("AAC · 256 kbps", formatQualityBadge("Spotify · AAC · 256 kbit/s", 0, 16, spatialOn = false)?.text)
    }

    @Test
    fun qualityPillAppearsOnlyUnderScrubberAndNotUnderSongTitle() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val prevSpatialPref = com.music.spotui.data.preferences.EqualizerPref.spatial
        val prevSpatial = Spatial.current
        val prevSourcePref = PlayerSourceLinePref.on
        com.music.spotui.data.preferences.EqualizerPref.setSpatial(ctx, true)
        Spatial.current = Spatial.DEFAULT_WIDTH
        PlayerSourceLinePref.set(ctx, true)
        try {
            var sourceClicks = 0
            rule.setContent {
                SpotuiTheme {
                    CompositionLocalProvider(
                        LocalLook provides Look.IMMERSIVE,
                        androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides rule.activity,
                        LocalPlayerTint provides Color.White,
                    ) {
                        ProvideWindowSize {
                            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(Color.Black)) {
                                Box(Modifier.weight(1f)) {
                                    ImmersivePlayer(
                                        state = ImmersivePlayerState(
                                            title = "Magnolia",
                                            artist = "Playboi Carti",
                                            album = "Playboi Carti",
                                            playing = true,
                                            positionMs = { 30_000L },
                                            durationMs = 180_000L,
                                        ),
                                        actions = ImmersivePlayerActions(),
                                    )
                                }
                                Box(Modifier.width(360.dp).testTag("scrubberWrap")) {
                                    PlayerScrubber(
                                        state = ImmersivePlayerState(
                                            title = "Magnolia",
                                            artist = "Playboi Carti",
                                            positionMs = { 30_000L },
                                            durationMs = 180_000L,
                                        ),
                                        onSeek = {},
                                        onSource = { sourceClicks++ },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            rule.mainClock.advanceTimeBy(600)

            // One "Spatial Audio" pill in ImmersivePlayer + one in the standalone PlayerScrubber below (none under Title/Artist).
            val nodes = rule.onAllNodes(androidx.compose.ui.test.hasText("Spatial Audio")).fetchSemanticsNodes()
            assertEquals(2, nodes.size)
            val playerTitleBottom = rule.onNodeWithText("Magnolia").fetchSemanticsNode().boundsInRoot.bottom
            val scrubberBadge = nodes[0]
            assertTrue("Quality badge should sit below title/artist, not inside header credits: ${scrubberBadge.boundsInRoot.top} > $playerTitleBottom", scrubberBadge.boundsInRoot.top > playerTitleBottom)

            rule.onAllNodes(androidx.compose.ui.test.hasText("Spatial Audio"))[1].performClick()
            assertEquals(1, sourceClicks)

            // Turning off "Source and quality in the player" hides the pill cleanly.
            PlayerSourceLinePref.set(ctx, false)
            rule.mainClock.advanceTimeBy(200)
            assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText("Spatial Audio")).fetchSemanticsNodes().isEmpty())
        } finally {
            com.music.spotui.data.preferences.EqualizerPref.setSpatial(ctx, prevSpatialPref)
            Spatial.current = prevSpatial
            PlayerSourceLinePref.set(ctx, prevSourcePref)
        }
    }

    @Test
    fun dockArtTransformAlignsCoverWithMiniPlayerAndShareCardRendersCleanly() {
        val miniRect = androidx.compose.ui.geometry.Rect(30f, 1820f, 150f, 1940f) // 120x120 px at bottom-left
        val atRest = computeDockArtTransform(
            restLeftInSheet = 100f,
            restTopInSheet = 240f,
            restWidth = 800f,
            restHeight = 800f,
            miniArtInWindow = miniRect,
            sheetTranslationY = 0f,
            dockFraction = 0f,
        )
        assertEquals(1f, atRest.scale, 0.001f)
        assertEquals(0f, atRest.translationX, 0.001f)
        assertEquals(0f, atRest.translationY, 0.001f)

        val docked = computeDockArtTransform(
            restLeftInSheet = 100f,
            restTopInSheet = 240f,
            restWidth = 800f,
            restHeight = 800f,
            miniArtInWindow = miniRect,
            sheetTranslationY = 1800f,
            dockFraction = 1f,
        )
        // Mini size / rest size = 120 / 800 = 0.15; rest center = (500, 640); mini center in sheet = (90, 1880 - 1800 = 80)
        assertEquals(0.15f, docked.scale, 0.001f)
        assertEquals(-410f, docked.translationX, 0.001f)
        assertEquals(-560f, docked.translationY, 0.001f)

        // Missing mini-art falls back to identity transform.
        val fallback = computeDockArtTransform(100f, 240f, 800f, 800f, null, 1800f, 1f)
        assertEquals(1f, fallback.scale, 0.001f)
        assertEquals(0f, fallback.translationX, 0.001f)

        // ShareCard renders both album story card and lyric quote card cleanly at 1080x1920.
        val sampleBmp = android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888)
        val trackCard = com.music.spotui.ui.components.ShareCard.render("Magnolia", "Playboi Carti", sampleBmp, "DanyFy")
        assertEquals(1080, trackCard.width)
        assertEquals(1920, trackCard.height)
        val quoteCard = com.music.spotui.ui.components.ShareCard.renderLyricsCard(
            "Magnolia",
            "Playboi Carti",
            sampleBmp,
            listOf("In New York I Milly Rock", "Hide it in my sock", "Running from an opp"),
            "DanyFy",
        )
        assertEquals(1080, quoteCard.width)
        assertEquals(1920, quoteCard.height)
    }

    @Test
    fun playBarSwipeOnlyIgnoresTapAndMovesSmoothlyOnHoldOrSwipe() {
        var progress by mutableFloatStateOf(0.20f)
        val grabs = mutableListOf<Boolean>()
        var changes = 0
        var finishes = 0

        rule.setContent {
            Box(Modifier.width(300.dp)) {
                ThinSlider(
                    value = { progress },
                    onValueChange = {
                        progress = it
                        changes++
                    },
                    onValueChangeFinished = { finishes++ },
                    swipeOnly = true,
                    variableScrubSpeed = true,
                    onGrabChanged = { grabs.add(it) },
                    modifier = Modifier.testTag("scrub"),
                )
            }
        }

        val node = rule.onNodeWithTag("scrub")
        // Bare tap at 80% must NOT jump playback position or fire callbacks.
        node.performTouchInput { click(Offset(width * 0.80f, centerY)) }
        rule.waitForIdle()
        assertEquals(0.20f, progress, 0.001f)
        assertEquals(0, changes)
        assertEquals(0, finishes)
        assertTrue(grabs.isEmpty())

        // Quick horizontal swipe WITHOUT waiting 120ms moves smoothly by relative delta from 0.20f.
        node.performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveBy(Offset(width * 0.25f, 0f))
            up()
        }
        rule.waitForIdle()
        assertTrue("Swipe should advance progress smoothly without snapping to finger X: $progress", progress > 0.35f && progress < 0.48f)
        assertEquals(1, finishes)
        assertEquals(listOf(true, false), grabs)

        // Pressing and holding >= 120ms latches grab without jumping until finger moves.
        grabs.clear()
        val beforeHold = progress
        node.performTouchInput { down(Offset(width * 0.15f, centerY)) }
        rule.mainClock.advanceTimeBy(180)
        rule.waitForIdle()
        assertEquals(listOf(true), grabs)
        assertEquals(beforeHold, progress, 0.001f)

        node.performTouchInput {
            moveBy(Offset(width * 0.20f, 0f))
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf(true, false), grabs)
        assertEquals(beforeHold + 0.20f, progress, 0.03f)
        assertEquals(2, finishes)
    }

    @Test
    fun volumeRowIgnoresTapAndSwipesSmoothlyWithoutEchoSnapBack() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val audio = ctx.getSystemService(AudioManager::class.java)!!
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val volume = PlayerVolume(audio, scope)
        try {
            rule.setContent {
                SpotuiTheme {
                    CompositionLocalProvider(LocalPlayerTint provides Color.White) {
                        Box(Modifier.width(300.dp).testTag("volWrap")) {
                            VolumeRow(volume)
                        }
                    }
                }
            }

            val startLevel = volume.level.value
            val wrap = rule.onNodeWithTag("volWrap")

            // Bare tap on VolumeRow must NOT jump volume.
            wrap.performTouchInput { click(Offset(width * 0.85f, centerY)) }
            rule.waitForIdle()
            assertEquals(startLevel, volume.level.value, 0.001f)

            // Hold >= 120ms + smooth swipe updates volume monotonically without stepping back.
            wrap.performTouchInput { down(Offset(width * 0.20f, centerY)) }
            rule.mainClock.advanceTimeBy(180)
            rule.waitForIdle()
            wrap.performTouchInput {
                moveBy(Offset(width * 0.30f, 0f))
                up()
            }
            rule.waitForIdle()
            assertFalse(volume.dragging)
            val afterDrag = volume.level.value
            assertTrue("Volume should increase smoothly on hold+swipe: $startLevel -> $afterDrag", afterDrag > startLevel + 0.15f)

            // System broadcast echoing the same quantized step must NOT overwrite the smooth bar position.
            val quantizedEcho = kotlin.math.round(afterDrag * max).toFloat() / max
            volume.onSystemVolumeChanged(quantizedEcho)
            rule.waitForIdle()
            assertEquals(afterDrag, volume.level.value, 0.0001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun coverSwipeDoesNotSkipOrRewindTrack() {
        var nextCalls = 0
        var prevCalls = 0
        rule.setContent {
            SpotuiTheme {
                CompositionLocalProvider(
                    LocalLook provides Look.IMMERSIVE,
                    androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides rule.activity,
                    LocalPlayerTint provides Color.White,
                ) {
                    ProvideWindowSize {
                        ImmersivePlayer(
                            state = ImmersivePlayerState(
                                title = "Party",
                                artist = "Bad Bunny",
                                album = "Un Verano Sin Ti",
                                playing = true,
                                positionMs = { 10_000L },
                                durationMs = 220_000L,
                            ),
                            actions = ImmersivePlayerActions(
                                next = { nextCalls++ },
                                previous = { prevCalls++ },
                            ),
                        )
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(400)
        rule.onNodeWithTag("landscapeArtwork").performTouchInput {
            swipeLeft(startX = width * 0.85f, endX = width * 0.15f, durationMillis = 200)
        }
        rule.mainClock.advanceTimeBy(200)
        rule.onNodeWithTag("landscapeArtwork").performTouchInput {
            swipeRight(startX = width * 0.15f, endX = width * 0.85f, durationMillis = 200)
        }
        rule.mainClock.advanceTimeBy(200)
        assertEquals(0, nextCalls)
        assertEquals(0, prevCalls)
    }
}
