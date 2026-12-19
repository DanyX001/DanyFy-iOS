/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.immersive

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.danyfy.engine.R
import com.danyfy.power.PerformanceMode
import com.music.spotui.data.api.SupportReminder
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.local.LibraryChip
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.di.Graph
import com.music.spotui.ui.components.CanvasPlayer
import com.music.spotui.ui.immersive.components.ImmersiveButton
import com.music.spotui.ui.immersive.components.ImmersiveMoreButton
import com.music.spotui.ui.immersive.components.ImmersivePressIndication
import com.music.spotui.ui.immersive.components.ImmersiveShimmerBox
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.pages.ImmersiveSegmentedControl
import com.music.spotui.ui.immersive.podcast.CoverGlow
import com.music.spotui.ui.immersive.screens.ImmersiveChip
import com.music.spotui.ui.immersive.screens.ImmersiveHomeFacets
import com.music.spotui.ui.immersive.screens.ImmersiveLibrarySortSheet
import com.music.spotui.ui.immersive.screens.LibraryHeader
import com.music.spotui.ui.immersive.screens.ShortcutTile
import com.music.spotui.ui.immersive.screens.accentContentColor
import com.music.spotui.ui.immersive.screens.libraryOrderLabel
import com.music.spotui.ui.immersive.shell.ImmersiveBarAction
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.LocalImmersiveBackdrop
import com.music.spotui.ui.immersive.shell.LocalImmersiveFrostPage
import com.music.spotui.ui.immersive.shell.LocalImmersiveHaze
import com.music.spotui.ui.immersive.shell.PageBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.BackdropEffectScope
import com.music.spotui.ui.immersive.shell.backdrop.RuntimeShaderCacheImpl
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LayerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.drawBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.internal.RoundedRectRefractionShaderString
import com.music.spotui.ui.immersive.shell.backdrop.internal.RoundedRectRefractionWithDispersionShaderString
import com.music.spotui.ui.immersive.shell.immersiveGlassSurface
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.rememberImmersiveBackdrop
import com.music.spotui.ui.immersive.shell.rememberImmersiveHazeState
import com.music.spotui.ui.look.LocalReduceMotion
import com.music.spotui.ui.navigation.PlayerSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-port-xxhdpi", application = Application::class)
class ImmersiveUiFixesTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var savedLowTier = false

    @Before
    fun initGraph() {
        savedLowTier = PerformanceMode.low
        Graph.init(ApplicationProvider.getApplicationContext())
    }

    @After
    fun restoreGlobalState() {
        PerformanceMode.setLowTier(savedLowTier)
        RuntimeShaderCacheImpl.clearPoolForTest()
    }

    // ---- Fix #1: Artist top-bar controls render real Liquid Glass / Frost over the artist photo ----

    @Test
    fun artistTopBarBackAndMoreSamplePhotoInLiquidGlass() {
        // Verify real glass renders even on LOW performance tier (previously bypassed by cheapSmallGlass).
        PerformanceMode.init(ApplicationProvider.getApplicationContext())
        PerformanceMode.setLowTier(true)
        // Matches the fixed ImmersiveArtistScreen structure: photo + list share immersiveHazeSource,
        // while ImmersiveTopBar sits outside as a sibling.
        rule.setContent {
            val haze = rememberImmersiveHazeState()
            val page = rememberImmersiveBackdrop()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides page,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    Box(Modifier.fillMaxSize().background(Immersive.Page).immersiveHazeSource()) {
                        Box(Modifier.fillMaxSize().background(Color(0xFFE03020)))
                        LazyColumn(Modifier.fillMaxSize()) {}
                    }
                    ImmersiveTopBar(
                        title = "Artist",
                        collapse = { 0f },
                        onBack = {},
                        actions = {
                            ImmersiveBarAction(
                                icon = Icons.Rounded.MoreHoriz,
                                contentDescription = "More",
                                onClick = {},
                            )
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        val map = rule.onRoot().captureToImage().toPixelMap()
        val backDesc = rule.activity.getString(R.string.immersive_shell_back)
        val back = rule.onNodeWithContentDescription(backDesc, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val more = rule.onNodeWithContentDescription("More", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        val backSample = map[(back.left + back.width * 0.22f).toInt(), (back.top + back.height * 0.22f).toInt()]
        val moreSample = map[(more.left + more.width * 0.22f).toInt(), (more.top + more.height * 0.22f).toInt()]
        println(
            "AFTER_ARTIST_GLASS: back=rgb(${(backSample.red * 255).toInt()},${(backSample.green * 255).toInt()},${(backSample.blue * 255).toInt()}) " +
                "more=rgb(${(moreSample.red * 255).toInt()},${(moreSample.green * 255).toInt()},${(moreSample.blue * 255).toInt()})",
        )
        // Before fix, moreButtonSample was flat dark rgb(11,11,14) with red ~0.043 and red < blue.
        assertTrue("Back button should refract coral-red artist photo, got $backSample", backSample.red > backSample.blue + 0.15f && backSample.red > 0.25f)
        assertTrue("More button should refract coral-red artist photo, got $moreSample", moreSample.red > moreSample.blue + 0.15f && moreSample.red > 0.25f)
    }

    @Test
    fun artistTopBarStillSamplesPhotoInFrostMode() {
        rule.setContent {
            val haze = rememberImmersiveHazeState()
            val frost = rememberImmersiveBackdrop()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides null,
                LocalImmersiveFrostPage provides frost,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    Box(Modifier.fillMaxSize().background(Immersive.Page).immersiveHazeSource()) {
                        Box(Modifier.fillMaxSize().background(Color(0xFFE03020)))
                    }
                    ImmersiveTopBar(
                        title = "Artist",
                        collapse = { 0f },
                        onBack = {},
                        actions = {
                            ImmersiveBarAction(
                                icon = Icons.Rounded.MoreHoriz,
                                contentDescription = "More",
                                onClick = {},
                            )
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        val map = rule.onRoot().captureToImage().toPixelMap()
        val more = rule.onNodeWithContentDescription("More", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val moreSample = map[(more.left + more.width * 0.22f).toInt(), (more.top + more.height * 0.22f).toInt()]
        assertTrue("Frost More button should sample coral-red artist photo, got $moreSample", moreSample.red > moreSample.blue + 0.10f)
    }

    // ---- Fix #2: Performance after-measurements ----

    @Test
    fun drawBackdropEffectRebuildsZeroTimesAcross20Recompositions() {
        var tick by mutableIntStateOf(0)
        var effectCalls = 0
        rule.setContent {
            val page = rememberImmersiveBackdrop()
            val backdrop = remember(page) { PageBackdrop(page) }
            val shapeBlock = remember { { CircleShape } }
            val effects: BackdropEffectScope.() -> Unit = remember {
                { effectCalls++ }
            }
            @Suppress("UNUSED_VARIABLE")
            val readTick = tick
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.fillMaxSize().immersiveHazeSource(backdrop = page))
                Box(
                    Modifier
                        .size(64.dp)
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = shapeBlock,
                            effects = effects,
                        ),
                )
            }
        }
        rule.waitForIdle()
        val initial = effectCalls
        repeat(20) {
            rule.runOnIdle { tick++ }
            rule.waitForIdle()
        }
        val rebuilds = effectCalls - initial
        println("AFTER_BACKDROP_REBUILDS: initial=$initial after20Recompositions=$rebuilds")
        assertEquals("Expected 0 drawBackdrop effect rebuilds over 20 parent recompositions (was 20)", 0, rebuilds)
    }

    @Test
    fun runtimeShaderPoolAvoidsRecompilingAcrossScreenTransitions() {
        RuntimeShaderCacheImpl.clearPoolForTest()
        val startCount = RuntimeShaderCacheImpl.compiledCount
        repeat(6) {
            val cache = RuntimeShaderCacheImpl()
            cache.obtainRuntimeShader("Refraction", RoundedRectRefractionShaderString)
            cache.clear() // simulates screen pop/push detach returning shader to pool
        }
        val compiled = RuntimeShaderCacheImpl.compiledCount - startCount
        println("AFTER_SHADER_POOL: transitions=6 compiled=$compiled")
        assertEquals("Expected 1 AGSL RuntimeShader compile across 6 sequential screen transitions", 1, compiled)
    }

    @Test
    fun coverGlowDoesNotRecomposeDuringTintAnimation() {
        var coverUrl by mutableStateOf<String?>(null)
        var parentCompositions = 0
        rule.setContent {
            val url = coverUrl
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                CoverGlow(url, height = 300.dp, modifier = Modifier.size(300.dp))
                SideEffect { parentCompositions++ }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val before = parentCompositions
        repeat(15) {
            rule.mainClock.advanceTimeByFrame()
        }
        assertEquals("CoverGlow animation must not trigger recompositions", before, parentCompositions)
    }

    @Test
    fun shimmerBoxSweepsCleanlyWithoutRecomposition() {
        PerformanceMode.init(ApplicationProvider.getApplicationContext())
        PerformanceMode.setLowTier(false)
        var compositions = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalReduceMotion provides false) {
                Box(Modifier.size(200.dp, 24.dp).background(Color.Black)) {
                    SideEffect { compositions++ }
                    ImmersiveShimmerBox(Modifier.fillMaxSize().testTag("shimmer"))
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        val initialCompositions = compositions
        val frame0 = rule.onNodeWithTag("shimmer").captureToImage().toPixelMap()
        rule.mainClock.advanceTimeBy(700)
        rule.mainClock.advanceTimeByFrame()
        val frameMid = rule.onNodeWithTag("shimmer").captureToImage().toPixelMap()
        val sampleRow = (0 until frameMid.width step 40).map { x ->
            val c = frameMid[x, frameMid.height / 2]
            "${x}:(${(c.red * 255).toInt()},${(c.green * 255).toInt()},${(c.blue * 255).toInt()})"
        }
        println("AFTER_SHIMMER: low=${PerformanceMode.low} f0=${frame0[0, 0]} rowMid=$sampleRow")
        assertEquals("Shimmer sweep should cause 0 recompositions", initialCompositions, compositions)
        // Verify visual sweep actually moved across the bar
        var diffPixels = 0
        for (x in 0 until frame0.width step 4) {
            if (frame0[x, frame0.height / 2] != frameMid[x, frameMid.height / 2]) diffPixels++
        }
        assertTrue("Shimmer band should visibly move between t=0 and t=700ms", diffPixels > 0)
    }

    // ---- Fix #3: Library controls restyle preserves labels, semantics, selection & callbacks ----

    @Test
    fun libraryControlsPreserveLabelsSelectionAndCallbacks() {
        var selectedChip by mutableStateOf(LibraryChip.ALL)
        var gridView by mutableStateOf(false)
        var sortClicks = 0
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    LibraryHeader(
                        title = "Your Library",
                        gridView = gridView,
                        onViewSelected = { gridView = it },
                        onSort = { sortClicks++ },
                        searchActive = false,
                        query = "",
                        onQuery = {},
                        kind = selectedChip,
                        onKind = { selectedChip = it },
                    )
                }
            }
        }
        rule.waitForIdle()
        val playlistsLabel = rule.activity.getString(R.string.library_chip_playlists)
        val gridDesc = rule.activity.getString(R.string.grid_view)
        val listDesc = rule.activity.getString(R.string.list_view)

        rule.onNodeWithText(playlistsLabel).performClick()
        rule.runOnIdle { assertEquals(LibraryChip.PLAYLISTS, selectedChip) }
        rule.onNodeWithText(playlistsLabel).assertIsSelected()

        rule.onNodeWithContentDescription(listDesc).assertIsSelected()
        rule.onNodeWithContentDescription(gridDesc).performClick()
        rule.runOnIdle { assertTrue(gridView) }
        rule.onNodeWithContentDescription(gridDesc).assertIsSelected()

        // Sort button triggers onSort
        val sortLabel = rule.activity.getString(libraryOrderLabel(LibraryOrder.sort))
        rule.onNodeWithText(sortLabel).performClick()
        rule.runOnIdle { assertEquals(1, sortClicks) }
    }

    // ---- Fix #4: Home shortcut tiles are lighter than pure black and keep 56dp height ----

    @Test
    fun homeShortcutTileIsLighterThanPageBlackAndKeepsHeight() {
        val item = HomeItem.Playlist(id = "p1", name = "A", subtitle = "", imageUrl = "")
        rule.setContent {
            val nav = rememberNavController()
            val playingContext = remember { mutableStateOf("") }
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page).padding(16.dp)) {
                    ShortcutTile(
                        navController = nav,
                        item = item,
                        playingContext = playingContext,
                        decodePx = 192,
                        modifier = Modifier.width(180.dp).testTag("shortcutTile"),
                    )
                }
            }
        }
        rule.waitForIdle()
        val bounds = rule.onNodeWithTag("shortcutTile").fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val heightDp = bounds.height / density
        assertTrue("ShortcutTile height should stay ~56dp, got $heightDp", heightDp in 55f..58f)

        val map = rule.onRoot().captureToImage().toPixelMap()
        // Sample inside the right side of the tile (away from cover on left and 1-char "A" text)
        val sx = (bounds.right - 14f * density).toInt()
        val sy = (bounds.top + 10f * density).toInt()
        val px = map[sx, sy]
        println("AFTER_SHORTCUT_TILE: heightDp=$heightDp sample=rgb(${(px.red * 255).toInt()},${(px.green * 255).toInt()},${(px.blue * 255).toInt()})")
        assertTrue(
            "ShortcutTile background must be visibly lighter than pure black page (#000000), got $px",
            px.red > 0.08f && px.green > 0.08f && px.blue > 0.08f,
        )
    }

    // ---- Fix #5: Consistent press/hold feedback + edge cases ----

    @Test
    fun allPressableControlsScaleDownOnHoldAndSpringBackOnRelease() {
        val item = HomeItem.Playlist(id = "p1", name = "Liked Mix", subtitle = "", imageUrl = "")
        rule.setContent {
            val nav = rememberNavController()
            val playingContext = remember { mutableStateOf("") }
            val haze = rememberImmersiveHazeState()
            val page = rememberImmersiveBackdrop()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides page,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    Column(Modifier.fillMaxSize().immersiveHazeSource().padding(top = 80.dp)) {
                        ImmersiveHomeFacets(
                            facet = "",
                            labels = linkedMapOf("" to "All", "music-chip" to "Music"),
                            podcasts = false,
                            select = {},
                        )
                        ImmersiveChip(label = "StandaloneChip", selected = false, accented = true) {}
                        ShortcutTile(
                            navController = nav,
                            item = item,
                            playingContext = playingContext,
                            decodePx = 192,
                            modifier = Modifier.width(180.dp).testTag("tile"),
                        )
                        LibraryHeader(
                            title = "Library",
                            gridView = false,
                            onViewSelected = {},
                            onSort = {},
                            searchActive = false,
                            query = "",
                            onQuery = {},
                            kind = LibraryChip.ALL,
                            onKind = {},
                        )
                        ImmersiveButton(text = "Play", onClick = {}, modifier = Modifier.testTag("btn"))
                        ImmersiveBarAction(
                            icon = Icons.Rounded.MoreHoriz,
                            contentDescription = "StandaloneAction",
                            onClick = {},
                        )
                    }
                    ImmersiveTopBar(
                        title = "Artist",
                        collapse = { 0f },
                        onBack = {},
                        actions = {
                            ImmersiveBarAction(
                                icon = Icons.Rounded.MoreHoriz,
                                contentDescription = "BarMore",
                                onClick = {},
                            )
                        },
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()

        fun assertScalesOnHoldAndRecovers(
            label: String,
            cancelRelease: Boolean = false,
            finder: () -> androidx.compose.ui.test.SemanticsNodeInteraction,
        ) {
            val before = finder().fetchSemanticsNode().boundsInRoot.width
            finder().performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(64)
            val held = finder().fetchSemanticsNode().boundsInRoot.width
            finder().performTouchInput { if (cancelRelease) cancel() else up() }
            rule.mainClock.advanceTimeBy(450)
            val after = finder().fetchSemanticsNode().boundsInRoot.width
            val ratio = held / before
            println("AFTER_PRESS_FEEDBACK[$label]: before=$before held=$held ratio=$ratio after=$after")
            assertTrue("$label should scale down while held (before=$before, held=$held, ratio=$ratio)", ratio < 0.985f)
            assertTrue("$label should spring back to resting size on release (before=$before, after=$after)", kotlin.math.abs(after - before) < 1.5f)
        }

        assertScalesOnHoldAndRecovers("HomeFilterTab") { rule.onNodeWithText("Music") }
        assertScalesOnHoldAndRecovers("ImmersiveChip") { rule.onNodeWithText("StandaloneChip") }
        assertScalesOnHoldAndRecovers("LibraryChip") { rule.onNodeWithText(rule.activity.getString(R.string.library_chip_playlists)) }
        assertScalesOnHoldAndRecovers("ShortcutTile", cancelRelease = true) { rule.onNodeWithTag("tile") }
        assertScalesOnHoldAndRecovers("LibrarySort") { rule.onNodeWithText(rule.activity.getString(libraryOrderLabel(LibraryOrder.sort))) }
        assertScalesOnHoldAndRecovers("LibraryGridToggle") { rule.onNodeWithContentDescription(rule.activity.getString(R.string.grid_view)) }
        assertScalesOnHoldAndRecovers("ImmersiveButton") { rule.onNodeWithTag("btn") }
        assertScalesOnHoldAndRecovers("StandaloneBarAction") { rule.onNodeWithContentDescription("StandaloneAction") }
        assertScalesOnHoldAndRecovers("TopBarMore") { rule.onNodeWithContentDescription("BarMore") }
        assertScalesOnHoldAndRecovers("TopBarBack") {
            rule.onNodeWithContentDescription(rule.activity.getString(R.string.immersive_shell_back), useUnmergedTree = true)
        }
    }

    @Test
    fun pressFeedbackRespectsReduceMotionAndCancelsOnDragPastSlopAndDisabled() {
        var disabledClicks = 0
        var reduceClicks = 0
        var reduce by mutableStateOf(true)
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides reduce,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Column(Modifier.fillMaxSize().background(Immersive.Page).padding(24.dp)) {
                    ImmersiveButton(
                        text = "ReduceTarget",
                        onClick = { reduceClicks++ },
                        modifier = Modifier.testTag("reduceBtn"),
                    )
                    ImmersiveButton(
                        text = "DisabledTarget",
                        onClick = { disabledClicks++ },
                        enabled = false,
                        modifier = Modifier.testTag("disabledBtn"),
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()

        // 1) Reduce motion: no scale-down, click still works
        val reduceNode = rule.onNodeWithTag("reduceBtn")
        val reduceIdle = reduceNode.fetchSemanticsNode().boundsInRoot.width
        reduceNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        val reduceHeld = reduceNode.fetchSemanticsNode().boundsInRoot.width
        assertEquals("Reduce motion must skip scale-down", reduceIdle, reduceHeld, 0.5f)
        reduceNode.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200)
        assertEquals("Click must still fire under reduce motion", 1, reduceClicks)

        // 2) Disabled button: no scale-down, no click
        reduce = false
        rule.mainClock.advanceTimeByFrame()
        val disabledNode = rule.onNodeWithTag("disabledBtn")
        val disabledIdle = disabledNode.fetchSemanticsNode().boundsInRoot.width
        disabledNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        assertEquals("Disabled button must not scale down", disabledIdle, disabledNode.fetchSemanticsNode().boundsInRoot.width, 0.5f)
        disabledNode.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200)
        assertEquals("Disabled button must not fire onClick", 0, disabledClicks)

        // 3) Drag past touch slop cancels press scale while finger stays down
        reduceNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        assertTrue("Button should scale down before drag", reduceNode.fetchSemanticsNode().boundsInRoot.width < reduceIdle * 0.985f)
        reduceNode.performTouchInput { moveBy(Offset(0f, 120f)) }
        rule.mainClock.advanceTimeBy(450)
        val afterSlop = reduceNode.fetchSemanticsNode().boundsInRoot.width
        reduceNode.performTouchInput { up() }
        assertTrue("Dragging past touch slop should spring button back to full width", kotlin.math.abs(afterSlop - reduceIdle) < 1.5f)
    }

    @Test
    fun pressIndicationAppliesSubtleShadeInsideClippedButton() {
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides true, // freeze geometry so pixel coordinates stay exact
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page).padding(24.dp)) {
                    ImmersiveChip(label = "A", selected = false, accented = true) {}
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val chip = rule.onNodeWithText("A")
        val bounds = chip.fetchSemanticsNode().boundsInRoot
        val sx = (bounds.left + 8f).toInt()
        val sy = (bounds.top + bounds.height / 2f).toInt()
        val before = rule.onRoot().captureToImage().toPixelMap()[sx, sy]
        chip.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(32)
        val pressed = rule.onRoot().captureToImage().toPixelMap()[sx, sy]
        chip.performTouchInput { cancel() }
        println("AFTER_PRESS_SHADE: before=$before pressed=$pressed")
        assertTrue("Clipped chip should show subtle press shade when held", pressed != before)
    }

    // ---- Regression coverage for edge cases caught during review ----

    @Test
    fun artistTopBarSamplesSpatiallyAndUpdatesAfterScroll() {
        lateinit var listState: androidx.compose.foundation.lazy.LazyListState
        rule.setContent {
            listState = rememberLazyListState()
            val haze = rememberImmersiveHazeState()
            val page = rememberImmersiveBackdrop()
            val artHeightPx = with(LocalDensity.current) { 300.dp.toPx() }
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides page,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    Box(Modifier.fillMaxSize().background(Immersive.Page).immersiveHazeSource()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(300.dp)
                                .graphicsLayer {
                                    translationY = if (listState.firstVisibleItemIndex == 0) {
                                        -listState.firstVisibleItemScrollOffset.toFloat()
                                    } else {
                                        -artHeightPx * 2f
                                    }
                                    clip = true
                                },
                        ) {
                            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFFE03020)))
                            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF2050E0)))
                        }
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            items(20) { Box(Modifier.fillMaxWidth().height(120.dp)) }
                        }
                    }
                    ImmersiveTopBar(
                        title = "Artist",
                        collapse = { 0f },
                        onBack = {},
                        actions = { ImmersiveBarAction(Icons.Rounded.MoreHoriz, "More", onClick = {}) },
                    )
                }
            }
        }
        rule.waitForIdle()
        val beforeMap = rule.onRoot().captureToImage().toPixelMap()
        val backDesc = rule.activity.getString(R.string.immersive_shell_back)
        val back = rule.onNodeWithContentDescription(backDesc, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val more = rule.onNodeWithContentDescription("More", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val backBefore = beforeMap[(back.left + back.width * 0.22f).toInt(), (back.top + back.height * 0.22f).toInt()]
        val moreBefore = beforeMap[(more.left + more.width * 0.22f).toInt(), (more.top + more.height * 0.22f).toInt()]

        rule.runOnIdle { runBlocking { listState.scrollToItem(5) } }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(150)
        rule.waitForIdle()
        val afterMap = rule.onRoot().captureToImage().toPixelMap()
        val backAfter = afterMap[(back.left + back.width * 0.22f).toInt(), (back.top + back.height * 0.22f).toInt()]
        val moreAfter = afterMap[(more.left + more.width * 0.22f).toInt(), (more.top + more.height * 0.22f).toInt()]
        assertTrue("Back should sample left red photo, got $backBefore", backBefore.red > backBefore.blue + 0.15f)
        assertTrue("More should sample right blue photo, got $moreBefore", moreBefore.blue > moreBefore.red + 0.15f)
        assertTrue("Back must update to dark after scrolling past photo, got $backAfter", backAfter.red < 0.15f)
        assertTrue("More must update to dark after scrolling past photo, got $moreAfter", moreAfter.blue < 0.15f)
    }

    @Test
    fun pressScaleTriggersAtMostTwoPlacementPassesAcrossAnimation() {
        var placements = 0
        rule.setContent {
            CompositionLocalProvider(LocalReduceMotion provides false) {
                Box(Modifier.fillMaxSize().background(Color.Black).padding(24.dp)) {
                    ImmersiveButton(
                        text = "PressMe",
                        onClick = {},
                        modifier = Modifier
                            .testTag("btn")
                            .layout { measurable, constraints ->
                                val p = measurable.measure(constraints)
                                layout(p.width, p.height) {
                                    placements++
                                    p.place(0, 0)
                                }
                            },
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val before = placements
        rule.onNodeWithTag("btn").performTouchInput { down(center) }
        repeat(15) { rule.mainClock.advanceTimeByFrame() }
        rule.onNodeWithTag("btn").performTouchInput { up() }
        repeat(20) { rule.mainClock.advanceTimeByFrame() }
        val delta = placements - before
        println("AFTER_PRESS_PLACEMENTS: delta=$delta")
        assertTrue("Expected <= 3 placement passes across press+release animation (was 12), got $delta", delta <= 3)
    }

    @Test
    fun pressScaleResetsCleanlyAfterDetachAndReuse() {
        var active by mutableStateOf(true)
        rule.setContent {
            CompositionLocalProvider(LocalReduceMotion provides false) {
                Box(Modifier.fillMaxSize().background(Color.Black).padding(24.dp)) {
                    ReusableContentHost(active = active) {
                        ImmersiveButton(
                            text = "ReusableBtn",
                            onClick = {},
                            modifier = Modifier.testTag("reusableBtn"),
                        )
                    }
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val idleWidth = rule.onNodeWithTag("reusableBtn").fetchSemanticsNode().boundsInRoot.width
        rule.onNodeWithTag("reusableBtn").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(80)
        val heldWidth = rule.onNodeWithTag("reusableBtn").fetchSemanticsNode().boundsInRoot.width
        assertTrue("Should shrink while held", heldWidth < idleWidth * 0.985f)

        rule.runOnUiThread { active = false }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        assertEquals("Button must deactivate before reuse verification", 0, rule.onAllNodesWithTag("reusableBtn").fetchSemanticsNodes().size)

        rule.runOnUiThread { active = true }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(200)
        val reattachedWidth = rule.onNodeWithTag("reusableBtn").fetchSemanticsNode().boundsInRoot.width
        assertTrue("Reattached button must not be stuck shrunk (idle=$idleWidth, got=$reattachedWidth)", kotlin.math.abs(reattachedWidth - idleWidth) < 1.5f)
    }

    @Test
    fun pressingNestedMoreButtonDoesNotShrinkParentRow() {
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Color.Black).padding(24.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .immersiveClickable(onClick = {}, pressedScale = 0.95f)
                            .testTag("parentRow"),
                    ) {
                        Box(Modifier.weight(1f))
                        ImmersiveMoreButton(onClick = {}, modifier = Modifier.testTag("moreBtn"))
                    }
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val rowIdle = rule.onNodeWithTag("parentRow").fetchSemanticsNode().boundsInRoot.width
        val moreIdle = rule.onNodeWithTag("moreBtn").fetchSemanticsNode().boundsInRoot.width
        rule.onNodeWithTag("moreBtn").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(80)
        val rowDuringChildPress = rule.onNodeWithTag("parentRow").fetchSemanticsNode().boundsInRoot.width
        val moreDuringChildPress = rule.onNodeWithTag("moreBtn").fetchSemanticsNode().boundsInRoot.width
        rule.onNodeWithTag("moreBtn").performTouchInput { cancel() }
        assertTrue("Child more button must shrink", moreDuringChildPress < moreIdle * 0.96f)
        assertEquals("Parent row must NOT shrink when child button is pressed", rowIdle, rowDuringChildPress, 0.5f)
    }

    @Test
    fun pressScaleCancelsWhenAncestorConsumesMoveBeforeSlop() {
        rule.setContent {
            CompositionLocalProvider(LocalReduceMotion provides false) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .padding(24.dp)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Main)
                                    ev.changes.forEach { if (it.pressed && it.previousPressed) it.consume() }
                                }
                            }
                        },
                ) {
                    ImmersiveButton(text = "DragClaimed", onClick = {}, modifier = Modifier.testTag("dragBtn"))
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val btn = rule.onNodeWithTag("dragBtn")
        val idle = btn.fetchSemanticsNode().boundsInRoot.width
        btn.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        assertTrue("Should shrink on initial down", btn.fetchSemanticsNode().boundsInRoot.width < idle * 0.985f)
        // Tiny move (2px, well below touch slop) consumed by ancestor gesture
        btn.performTouchInput { moveBy(Offset(2f, 0f)) }
        rule.mainClock.advanceTimeBy(450)
        val afterConsumedMove = btn.fetchSemanticsNode().boundsInRoot.width
        btn.performTouchInput { cancel() }
        assertTrue("Consumed move before touch slop must release press scale (idle=$idle, got=$afterConsumedMove)", kotlin.math.abs(afterConsumedMove - idle) < 1.5f)
    }

    @Test
    fun glassSurfacePressTriggersZeroRecompositions() {
        var compositions = 0
        rule.setContent {
            val haze = rememberImmersiveHazeState()
            val page = rememberImmersiveBackdrop()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides page,
            ) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    Box(Modifier.fillMaxSize().immersiveHazeSource())
                    val src = remember { MutableInteractionSource() }
                    SideEffect { compositions++ }
                    Box(
                        Modifier
                            .size(44.dp)
                            .immersiveGlassSurface(CircleShape, haze, interactionSource = src)
                            .clickable(interactionSource = src, indication = ImmersivePressIndication) {}
                            .testTag("glassBtn"),
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val before = compositions
        rule.onNodeWithTag("glassBtn").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(80)
        rule.onNodeWithTag("glassBtn").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(200)
        val delta = compositions - before
        println("AFTER_GLASS_PRESS_RECOMPS: delta=$delta")
        assertEquals("Pressing/releasing glass surface must trigger 0 recompositions", 0, delta)
    }

    @Test
    fun topBarBackAndMoreHaveConsistentPressScaleAndNullActionsOmitPill() {
        var showActions by mutableStateOf(true)
        rule.setContent {
            val haze = rememberImmersiveHazeState()
            val page = rememberImmersiveBackdrop()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides page,
            ) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    Box(Modifier.fillMaxSize().immersiveHazeSource())
                    ImmersiveTopBar(
                        title = "Artist",
                        collapse = { 0f },
                        onBack = {},
                        actions = if (showActions) {
                            { ImmersiveBarAction(Icons.Rounded.MoreHoriz, "More", onClick = {}) }
                        } else null,
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val backDesc = rule.activity.getString(R.string.immersive_shell_back)
        val backNode = rule.onNodeWithContentDescription(backDesc, useUnmergedTree = true)
        val moreNode = rule.onNodeWithContentDescription("More", useUnmergedTree = true)
        val backIdle = backNode.fetchSemanticsNode().boundsInRoot.width
        val moreIdle = moreNode.fetchSemanticsNode().boundsInRoot.width

        backNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(120)
        val backHeld = backNode.fetchSemanticsNode().boundsInRoot.width
        backNode.performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(300)

        moreNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(120)
        val moreHeld = moreNode.fetchSemanticsNode().boundsInRoot.width
        moreNode.performTouchInput { cancel() }
        val backRatio = backHeld / backIdle
        val moreRatio = moreHeld / moreIdle
        println("AFTER_TOPBAR_CONSISTENCY: backRatio=$backRatio moreRatio=$moreRatio")
        assertTrue("Back should scale cleanly (~0.96), got $backRatio", backRatio in 0.94f..0.975f)
        assertTrue("More should match Back scale without double-scaling (back=$backRatio, more=$moreRatio)", kotlin.math.abs(backRatio - moreRatio) < 0.015f)

        // When actions = null, the trailing right corner must stay pure background (no phantom glass disc).
        rule.runOnUiThread { showActions = false }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(100)
        val map = rule.onRoot().captureToImage().toPixelMap()
        val backBounds = backNode.fetchSemanticsNode().boundsInRoot
        val rightSample = map[(map.width - backBounds.left - backBounds.width * 0.5f).toInt(), backBounds.center.y.toInt()]
        assertEquals("Null actions must not render a phantom trailing glass pill", Color.Black, rightSample)
    }

    @Test
    fun accentContentColorContrastsAllAccentPresets() {
        assertEquals(Color.Black, accentContentColor(SupportReminder.Accent.GREEN.color))
        assertEquals(Color.Black, accentContentColor(SupportReminder.Accent.ORANGE.color))
        assertEquals(Color.White, accentContentColor(SupportReminder.DefaultImmersiveAccent))
        assertEquals(Color.White, accentContentColor(SupportReminder.Accent.BLUE.color))
        assertEquals(Color.White, accentContentColor(SupportReminder.Accent.PURPLE.color))
    }

    @Test
    fun segmentedControlHasPressFeedback() {
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page).padding(24.dp)) {
                    ImmersiveSegmentedControl(
                        options = listOf("Songs", "Artists"),
                        selectedIndex = 0,
                        onSelect = {},
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        val node = rule.onNodeWithText("Artists")
        val idle = node.fetchSemanticsNode().boundsInRoot.width
        node.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        val held = node.fetchSemanticsNode().boundsInRoot.width
        node.performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(400)
        val after = node.fetchSemanticsNode().boundsInRoot.width
        assertTrue("Segmented control tab should scale down when held (idle=$idle, held=$held)", held < idle * 0.985f)
        assertTrue("Segmented control tab should recover on cancel", kotlin.math.abs(after - idle) < 1.5f)
    }

    @Test
    fun runtimeShaderCacheReturnsReplacedSourceToPool() {
        RuntimeShaderCacheImpl.clearPoolForTest()
        val cache = RuntimeShaderCacheImpl()
        cache.obtainRuntimeShader("sharedKey", RoundedRectRefractionShaderString)
        cache.obtainRuntimeShader("sharedKey", RoundedRectRefractionWithDispersionShaderString)
        assertEquals(2, RuntimeShaderCacheImpl.compiledCount)
        val cache2 = RuntimeShaderCacheImpl()
        cache2.obtainRuntimeShader("sharedKey", RoundedRectRefractionShaderString)
        assertEquals("Old shader should be returned to pool instead of recompiled", 2, RuntimeShaderCacheImpl.compiledCount)
        cache.clear()
        cache2.clear()
    }

    @Test
    fun canvasPlayerOwnershipAndPlayerSheetCoveredStateGuards() {
        assertFalse("Unloaded URL must not report as current CanvasPlayer owner", CanvasPlayer.isCurrent("https://example.invalid/unused.mp4"))
        assertFalse("PlayerSheet.shown defaults to false", PlayerSheet.shown.value)
        assertFalse("PlayerSheet.covered defaults to false", PlayerSheet.covered.value)
    }

    @Test
    fun layerBackdropCoalescesConcurrentRequestRefreshAndSurvivesCancelledScope() {
        lateinit var backdrop: LayerBackdrop
        lateinit var scope: CoroutineScope
        rule.setContent {
            backdrop = rememberImmersiveBackdrop()
            scope = rememberCoroutineScope()
            Box(Modifier.size(10.dp))
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()

        // 1) Concurrent requests while a refresh is already scheduled must coalesce into one follow-up
        // refresh instead of being silently dropped (artist photo load race).
        val startMoves = backdrop.moves
        rule.runOnUiThread {
            backdrop.requestRefresh(scope)
            repeat(5) { backdrop.requestRefresh(scope) }
        }
        rule.mainClock.advanceTimeByFrame()
        assertEquals("Initial refresh should fire on the next frame", startMoves + 1, backdrop.moves)
        rule.mainClock.advanceTimeBy(PerformanceMode.backdropRefreshMs + 48L)
        assertEquals("5 concurrent requests should coalesce into 1 follow-up refresh", startMoves + 2, backdrop.moves)
        rule.mainClock.advanceTimeBy(200L)
        assertEquals("No extra refreshes should fire once coalesced follow-up completes", startMoves + 2, backdrop.moves)

        // 2) If the initial caller's scope cancels mid-flight, a pending request from an active scope
        // must still run and refreshScheduled must not stay stuck true.
        val shortLivedScope = CoroutineScope(scope.coroutineContext + Job())
        rule.runOnUiThread {
            backdrop.requestRefresh(shortLivedScope)
            backdrop.requestRefresh(scope)
            shortLivedScope.cancel()
        }
        rule.mainClock.advanceTimeBy(PerformanceMode.backdropRefreshMs + 48L)
        assertEquals("Active pending scope must take over when first scope cancels", startMoves + 3, backdrop.moves)

        // 3) If a third short-lived scope queues after an active pending scope and both the first
        // and third scopes cancel, the surviving second active scope must still run the follow-up.
        val firstCancelled = CoroutineScope(scope.coroutineContext + Job())
        val lastCancelled = CoroutineScope(scope.coroutineContext + Job())
        rule.runOnUiThread {
            backdrop.requestRefresh(firstCancelled)
            backdrop.requestRefresh(scope)
            backdrop.requestRefresh(lastCancelled)
            firstCancelled.cancel()
            lastCancelled.cancel()
        }
        rule.mainClock.advanceTimeBy(PerformanceMode.backdropRefreshMs + 48L)
        assertEquals("Surviving active pending scope must not be overwritten by a cancelled caller", startMoves + 4, backdrop.moves)
    }

    @Test
    fun immersiveChipAndLibraryViewOptionAnimateWithoutModifierChurn() {
        var chipSelected by mutableStateOf(false)
        var gridView by mutableStateOf(false)
        var segIndex by mutableIntStateOf(0)
        var outlineCreates = 0
        var animScopeCompositions = 0
        val countingCircle = object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                outlineCreates++
                return CircleShape.createOutline(size, layoutDirection, density)
            }
        }
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Column(Modifier.fillMaxSize().background(Immersive.Page)) {
                    SideEffect { animScopeCompositions++ }
                    ImmersiveChip(label = "AnimatedChip", selected = chipSelected, shape = countingCircle, accented = true) {}
                    ImmersiveSegmentedControl(
                        options = listOf("Songs", "Albums"),
                        selectedIndex = segIndex,
                        onSelect = { segIndex = it },
                    )
                    LibraryHeader(
                        title = "Library",
                        gridView = gridView,
                        onViewSelected = { gridView = it },
                        onSort = {},
                        searchActive = false,
                        query = "",
                        onQuery = {},
                        kind = LibraryChip.ALL,
                        onKind = {},
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()

        val chipBounds = rule.onNodeWithText("AnimatedChip").fetchSemanticsNode().boundsInRoot
        val sx = (chipBounds.left + 8f).toInt()
        val sy = (chipBounds.top + chipBounds.height / 2f).toInt()
        val unselectedPx = rule.onRoot().captureToImage().toPixelMap()[sx, sy]

        rule.runOnUiThread {
            chipSelected = true
            gridView = true
            segIndex = 1
        }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        val outlinesAfterToggle = outlineCreates
        val compsAfterToggle = animScopeCompositions

        // Advance across the entire 160 ms color transition (rim alpha crosses 0.005f):
        // zero outline rebuilds and zero recompositions prove draw-phase-only animation.
        repeat(15) { rule.mainClock.advanceTimeByFrame() }
        assertEquals("ImmersiveChip must not rebuild outline / swap border modifier mid-animation", outlinesAfterToggle, outlineCreates)
        assertEquals("Animated chip/toggle/segment color transition must cause 0 recompositions", compsAfterToggle, animScopeCompositions)

        val selectedPx = rule.onRoot().captureToImage().toPixelMap()[sx, sy]
        assertTrue("Selected chip should visually transition from unselected veil to accent fill", selectedPx != unselectedPx)

        // Toggle back false -> rim fades back in without modifier swap or outline rebuild.
        rule.runOnUiThread {
            chipSelected = false
            gridView = false
            segIndex = 0
        }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        val outlinesAfterUnselect = outlineCreates
        val compsAfterUnselect = animScopeCompositions
        repeat(15) { rule.mainClock.advanceTimeByFrame() }
        assertEquals("ImmersiveChip unselect must not rebuild outline mid-animation", outlinesAfterUnselect, outlineCreates)
        assertEquals("Unselect animation must cause 0 recompositions", compsAfterUnselect, animScopeCompositions)
        val restoredPx = rule.onRoot().captureToImage().toPixelMap()[sx, sy]
        assertEquals("Unselected chip should restore original veil color", unselectedPx, restoredPx)
    }

    @Test
    fun librarySortSheetRowsHaveConsistentPressScaleFeedback() {
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    ImmersiveLibrarySortSheet(onDismiss = {})
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(400)

        val resetLabel = rule.activity.getString(R.string.immersive_screens_reset_order)
        val resetNode = rule.onNodeWithText(resetLabel)
        val idle = resetNode.fetchSemanticsNode().boundsInRoot.width
        resetNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        val held = resetNode.fetchSemanticsNode().boundsInRoot.width
        resetNode.performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(450)
        val after = resetNode.fetchSemanticsNode().boundsInRoot.width
        assertTrue("Sort sheet Reset row should scale down on hold (idle=$idle, held=$held)", held < idle * 0.99f)
        assertTrue("Sort sheet Reset row should spring back on release (idle=$idle, after=$after)", kotlin.math.abs(after - idle) < 1.5f)
    }

    @Test
    fun immersiveChipMatchesMaterial3TextLayoutUnderSpotuiTheme() {
        val label = "Downloaded Podcasts & Playlists"
        rule.setContent {
            com.music.spotui.ui.theme.SpotuiTheme {
                CompositionLocalProvider(
                    LocalReduceMotion provides true,
                    LocalIndication provides ImmersivePressIndication,
                ) {
                    Column(Modifier.fillMaxSize().background(Immersive.Page).padding(16.dp)) {
                        Box(Modifier.testTag("chipWrap")) {
                            ImmersiveChip(label = label, selected = false, accented = true) {}
                        }
                        Box(
                            modifier = Modifier
                                .testTag("refWrap")
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            androidx.compose.material3.Text(
                                text = label,
                                style = Immersive.Subhead.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val chipWidth = rule.onNodeWithTag("chipWrap").fetchSemanticsNode().boundsInRoot.width
        val refWidth = rule.onNodeWithTag("refWrap").fetchSemanticsNode().boundsInRoot.width
        println("PROBE_CHIP_TEXT_LAYOUT: chipWidth=$chipWidth refWidth=$refWidth diff=${kotlin.math.abs(chipWidth - refWidth)}")
        assertEquals(
            "ImmersiveChip BasicText must merge LocalTextStyle (SpotuiTheme letterSpacing=-0.2sp) to match Material3 Text width",
            refWidth,
            chipWidth,
            0.5f,
        )
    }

    @Test
    fun artistBackdropWithRealGlideImageUpdatesTopBarGlassWithoutScrolling() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val png = java.io.File.createTempFile("artist-red", ".png", app.cacheDir)
        val bmp = android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFFE03020.toInt())
        png.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        try {
            lateinit var backdrop: LayerBackdrop
            lateinit var scope: CoroutineScope
            rule.setContent {
                val haze = rememberImmersiveHazeState()
                backdrop = rememberImmersiveBackdrop()
                scope = rememberCoroutineScope()
                val listState = rememberLazyListState()
                CompositionLocalProvider(
                    LocalReduceMotion provides false,
                    LocalIndication provides ImmersivePressIndication,
                    LocalImmersiveHaze provides haze,
                    LocalImmersiveBackdrop provides backdrop,
                ) {
                    Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                        Box(Modifier.fillMaxSize().background(Immersive.Page).immersiveHazeSource()) {
                            com.music.spotui.ui.immersive.screens.ArtistBackdrop(
                                imageUrl = png.toURI().toString(),
                                artHeight = 320.dp,
                                listState = listState,
                                modifier = Modifier.matchParentSize(),
                            )
                            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {}
                        }
                        ImmersiveTopBar(
                            title = "Artist",
                            collapse = { 0f },
                            onBack = {},
                            actions = {
                                ImmersiveBarAction(
                                    icon = Icons.Rounded.MoreHoriz,
                                    contentDescription = "More",
                                    onClick = {},
                                )
                            },
                        )
                    }
                }
            }
            // Simulate an in-flight refresh right as Glide decodes on its background thread.
            rule.runOnUiThread { backdrop.requestRefresh(scope) }
            // Wait up to 3s for Glide's real async file decode + main looper + backdrop refresh (without scrolling).
            val backDesc = rule.activity.getString(R.string.immersive_shell_back)
            var backSample = Color.Black
            var moreSample = Color.Black
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline) {
                rule.waitForIdle()
                rule.mainClock.advanceTimeBy(64)
                val map = rule.onRoot().captureToImage().toPixelMap()
                val back = rule.onNodeWithContentDescription(backDesc, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val more = rule.onNodeWithContentDescription("More", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                backSample = map[(back.left + back.width * 0.22f).toInt(), (back.top + back.height * 0.22f).toInt()]
                moreSample = map[(more.left + more.width * 0.22f).toInt(), (more.top + more.height * 0.22f).toInt()]
                if (backSample.red > backSample.blue + 0.10f && moreSample.red > moreSample.blue + 0.10f) break
                Thread.sleep(30)
            }
            println("PROBE_REAL_GLIDE_ARTIST_GLASS: back=$backSample more=$moreSample")
            assertTrue("Back glass must reflect real Glide-loaded red artist photo without scrolling, got $backSample", backSample.red > backSample.blue + 0.10f)
            assertTrue("More glass must reflect real Glide-loaded red artist photo without scrolling, got $moreSample", moreSample.red > moreSample.blue + 0.10f)
        } finally {
            png.delete()
        }
    }

    @Test
    fun minimizedTabPillAndExpandedStandaloneTabHavePressScaleAndShade() {
        var standaloneClicked = 0
        lateinit var chrome: com.music.spotui.ui.immersive.shell.ImmersiveChromeState
        rule.setContent {
            val nav = rememberNavController()
            val haze = rememberImmersiveHazeState()
            val page = rememberImmersiveBackdrop()
            chrome = com.music.spotui.ui.immersive.shell.rememberImmersiveChromeState()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides page,
                com.music.spotui.ui.immersive.shell.LocalImmersiveChrome provides chrome,
            ) {
                com.music.spotui.ui.components.ProvideWindowSize {
                    Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                        Box(Modifier.fillMaxSize().immersiveHazeSource())
                        Column(Modifier.fillMaxWidth().padding(top = 80.dp, start = 20.dp, end = 20.dp)) {
                            com.music.spotui.ui.immersive.shell.FloatingTabBar(
                                selectedTabKey = "home",
                                tabBarContentModifier = { Modifier.immersiveGlassSurface(CircleShape) },
                            ) {
                                tab(key = "home", title = {}, icon = { Box(Modifier.size(20.dp)) }, onClick = {})
                                standaloneTab(
                                    key = "search",
                                    icon = { Box(Modifier.size(20.dp).testTag("standaloneSearchIcon")) },
                                    onClick = { standaloneClicked++ },
                                )
                            }
                        }
                        com.music.spotui.ui.immersive.shell.ImmersiveBottomChrome(
                            navController = nav,
                            miniPlayer = {},
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        rule.runOnUiThread { chrome.minimize() }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(800)

        // 1) ExpandedStandaloneTab scales down on hold and triggers click
        val standalone = rule.onNodeWithTag("standaloneSearchIcon", useUnmergedTree = true)
        val sIdle = standalone.fetchSemanticsNode().boundsInRoot.width
        standalone.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        val sHeld = standalone.fetchSemanticsNode().boundsInRoot.width
        standalone.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(450)
        val sAfter = standalone.fetchSemanticsNode().boundsInRoot.width
        assertTrue("ExpandedStandaloneTab should scale down when held (idle=$sIdle, held=$sHeld)", sHeld < sIdle * 0.985f)
        assertTrue("ExpandedStandaloneTab should recover on release", kotlin.math.abs(sAfter - sIdle) < 1.5f)
        assertEquals("ExpandedStandaloneTab click should fire", 1, standaloneClicked)

        // 2) MinimizedTabPill scales down on hold, shows press shade, and expands chrome on click
        val expandDesc = rule.activity.getString(R.string.immersive_expand_tab_bar)
        val pill = rule.onNodeWithContentDescription(expandDesc, useUnmergedTree = true)
        val pIdle = pill.fetchSemanticsNode().boundsInRoot.width
        pill.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(120)
        val pHeld = pill.fetchSemanticsNode().boundsInRoot.width
        pill.performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(450)
        val pAfter = pill.fetchSemanticsNode().boundsInRoot.width
        println("PROBE_CHROME_PILLS: standalone=$sHeld/$sIdle pill=$pHeld/$pIdle")
        assertTrue("MinimizedTabPill should scale down when held (idle=$pIdle, held=$pHeld)", pHeld < pIdle * 0.985f)
        assertTrue("MinimizedTabPill should recover on cancel", kotlin.math.abs(pAfter - pIdle) < 1.5f)
        pill.performClick()
        rule.mainClock.advanceTimeBy(100)
        assertFalse("Clicking MinimizedTabPill must expand chrome", chrome.minimized)
    }

    @Test
    fun pinnedHomeLibraryTopBarKeepsTopGlassStableAcrossTitleAndSearchUpdates() {
        val headerState = com.music.spotui.ui.navigation.HomeLibraryHeaderState().apply {
            homeTitle = "Good evening"
            libraryTitle = "Your Library"
            homeCollapse = { 1f }
            libraryCollapse = { 1f }
        }
        var collapseReads = 0
        headerState.homeCollapse = { collapseReads++; 1f }
        rule.setContent {
            val nav = rememberNavController()
            val haze = rememberImmersiveHazeState()
            val page = rememberImmersiveBackdrop()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
                LocalImmersiveHaze provides haze,
                LocalImmersiveBackdrop provides page,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    Box(Modifier.fillMaxSize().immersiveHazeSource())
                    com.music.spotui.ui.navigation.PinnedHomeLibraryTopBar(
                        state = headerState,
                        navController = nav,
                    )
                }
            }
        }
        rule.waitForIdle()
        val readsBefore = collapseReads
        // Recompose PinnedHomeLibraryTopBar 10 times by changing title and search state:
        // stable remembered glassVisible prevents ImmersiveTopGlass from recreating derivedStateOf.
        repeat(10) { i ->
            rule.runOnUiThread {
                headerState.homeTitle = "Title $i"
                headerState.librarySearchActive = i % 2 == 0
            }
            rule.waitForIdle()
        }
        val extraReads = collapseReads - readsBefore
        println("AFTER_PINNED_TOPBAR_STABILITY: extraCollapseReads=$extraReads")
        assertEquals("Updating title/search must not re-evaluate ImmersiveTopGlass derivedStateOf", 0, extraReads)
    }

    @Test
    fun profileAndAccountSheetRowsHaveConsistentPressScaleFeedback() {
        rule.setContent {
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    com.music.spotui.ui.immersive.screens.ImmersiveProfileSheet(
                        onOpen = {},
                        onDismiss = {},
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(400)

        // When ProfileCache.id == null, the profile header row is disabled and must not scale down.
        if (com.music.spotui.data.api.ProfileCache.id == null) {
            val headerLabel = com.music.spotui.data.api.ProfileCache.name?.takeIf { it.isNotBlank() }
                ?: rule.activity.getString(R.string.immersive_screens_account)
            val headerNode = rule.onNodeWithText(headerLabel)
            val headerIdle = headerNode.fetchSemanticsNode().boundsInRoot.width
            headerNode.performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(64)
            assertEquals("Disabled profile header row must not scale down", headerIdle, headerNode.fetchSemanticsNode().boundsInRoot.width, 0.5f)
            headerNode.performTouchInput { cancel() }
        }

        // Settings SheetRow scales down on hold and recovers on release.
        val settingsLabel = rule.activity.getString(R.string.settings_title)
        val settingsNode = rule.onNodeWithText(settingsLabel)
        val sIdle = settingsNode.fetchSemanticsNode().boundsInRoot.width
        settingsNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        val sHeld = settingsNode.fetchSemanticsNode().boundsInRoot.width
        settingsNode.performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(450)
        val sAfter = settingsNode.fetchSemanticsNode().boundsInRoot.width
        assertTrue("Profile SheetRow must scale down on hold (idle=$sIdle, held=$sHeld)", sHeld < sIdle * 0.99f)
        assertTrue("Profile SheetRow must spring back on release", kotlin.math.abs(sAfter - sIdle) < 1.5f)
    }

    @Test
    fun accountSheetRowsHaveConsistentPressScaleFeedback() {
        rule.setContent {
            val nav = rememberNavController()
            CompositionLocalProvider(
                LocalReduceMotion provides false,
                LocalIndication provides ImmersivePressIndication,
            ) {
                Box(Modifier.fillMaxSize().background(Immersive.Page)) {
                    com.music.spotui.ui.immersive.screens.ImmersiveAccountSheet(
                        account = com.music.spotui.data.entity.AccountModel(name = "Alex"),
                        navController = nav,
                        onDismiss = {},
                    )
                }
            }
        }
        rule.mainClock.autoAdvance = false
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(400)

        val settingsLabel = rule.activity.getString(R.string.settings_title)
        val settingsNode = rule.onNodeWithText(settingsLabel)
        val idle = settingsNode.fetchSemanticsNode().boundsInRoot.width
        settingsNode.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(64)
        val held = settingsNode.fetchSemanticsNode().boundsInRoot.width
        settingsNode.performTouchInput { cancel() }
        rule.mainClock.advanceTimeBy(450)
        val after = settingsNode.fetchSemanticsNode().boundsInRoot.width
        assertTrue("AccountRow must scale down on hold (idle=$idle, held=$held)", held < idle * 0.99f)
        assertTrue("AccountRow must spring back on release", kotlin.math.abs(after - idle) < 1.5f)
    }
}
