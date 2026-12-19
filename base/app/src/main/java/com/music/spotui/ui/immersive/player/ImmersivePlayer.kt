/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt at edc1e6f.
 * Modified for DanyFy, 2026-10.
 *
 * Changes: only the portrait layout is taken: the artwork with its step back on pause, the move
 * of the artwork to a small header (title beside it) when the lyrics or the queue open, the
 * title row with its round glyphs, the scrubber, transport, volume and bottom rows, and the
 * sheet's drag to close. The full-bleed banner, Canvas clips, BitChord's track-swipe on the cover,
 * version switching, the lyric strip and the dock are left out. The landscape layout (cover beside
 * the controls), the Canvas behind the player (with the cover opening into it) and the swipe
 * along the cover that changes track (the mini player's) are DanyFy's own.
 */
package com.music.spotui.ui.immersive.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.spotui.ui.navigation.PlayerSheet
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.State
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.danyfy.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.ui.components.DevicesSheet
import com.music.spotui.ui.immersive.sheets.ImmersiveSongOptionsSheet
import com.music.spotui.ui.immersive.sheets.LocalImmersiveSheetTint
import com.music.spotui.ui.immersive.sheets.rememberImmersiveSheetTint
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.lyrics.ImmersiveLyricsPanel
import com.music.spotui.ui.immersive.lyrics.ImmersiveQueuePanel
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LayerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.layerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.rememberLayerBackdrop
import com.music.spotui.ui.immersive.shell.immersivePageFrost
import com.music.spotui.ui.look.CanvasArtworkColors
import com.music.spotui.ui.look.NowPlayingMeshBackground
import com.music.spotui.ui.components.SongBlendCover
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.di.Haptics
import com.music.spotui.ui.look.rememberArtworkColors
import com.music.spotui.ui.look.rememberPauseScale
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Sizes and gaps of the portrait layout, as the player this follows has them.
private val THUMB_SIZE = 54.dp
private val HEADER_HEIGHT = 60.dp
// Covers.large is 640px: the cover is always decoded at that, whatever size the box has right now.
private const val COVER_DECODE_PX = 640
private val PlayerCoverDecode: (com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable>) -> com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> = {
    it.override(COVER_DECODE_PX)
}
private val ART_TITLE_GAP = 20.dp
private val ART_BOX_TOP_PAD = 8.dp
private val DISMISS_STRIP_HEIGHT = 32.dp

/** The player's side margin. Scrollable panels reach back across it. */
internal val PLAYER_GUTTER = 30.dp

/**
 * How wide the player's content is ever allowed to get: a sleeve and a volume slider stretched
 * across a tablet aren't a bigger player, just a coarser one.
 */
internal val PLAYER_MAX_WIDTH = 560.dp

/** How long the sleeve takes to travel between the full player and the header. */
private const val PANEL_TRAVEL_MS = com.music.spotui.ui.immersive.motion.ImmersiveMotion.LONG_MS

private val ArtCorner = RoundedCornerShape(8.dp)

/** What the middle of the player shows. */
private object Panel {
    const val NONE = 0
    const val LYRICS = 1
    const val QUEUE = 2
}

/**
 * The sheet follows a downward drag from the player and carries its release speed.
 */
internal interface PlayerSheetDrag {
    fun drag(delta: Float)
    fun release(velocity: Float)
}

internal val LocalPlayerSheetDrag = staticCompositionLocalOf<PlayerSheetDrag?> { null }

/** Top edge zone ignored by landscape body/artwork drag-to-close so status-bar swipes never dismiss the player. */
private val LANDSCAPE_TOP_BAR_GUARD = 28.dp

/** Clear top-bezel room above the landscape grab handle so swiping from the top edge reveals the status bar. */
private val LANDSCAPE_HANDLE_TOP_CLEARANCE = 14.dp

/**
 * The downward half of a vertical drag on this element, handed to the sheet. Upward is not ours:
 * the crossing of the touch slop is left alone and nothing is consumed, so a tap, a scroll or a
 * child's own gesture keeps working. Touches beginning inside [ignoreTopEdge] of the window top
 * are ignored so pulling down the system status bar in landscape never dismisses the player.
 */
@Composable
internal fun Modifier.dragToClose(ignoreTopEdge: Dp = 0.dp): Modifier {
    val sheet = LocalPlayerSheetDrag.current ?: return this
    val current by rememberUpdatedState(sheet)
    val guardPx = with(LocalDensity.current) { ignoreTopEdge.toPx() }
    val topInRoot = remember { mutableFloatStateOf(0f) }
    return onGloballyPositioned { topInRoot.floatValue = it.positionInRoot().y }
        .pointerInput(guardPx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (guardPx > 0f && topInRoot.floatValue + down.position.y < guardPx) {
                    return@awaitEachGesture
                }
                var pulled = 0f
                val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                    if (overSlop > 0f) {
                        pulled = overSlop
                        change.consume()
                    }
                }
                if (drag == null || pulled <= 0f) return@awaitEachGesture
                val velocity = VelocityTracker()
                velocity.addPointerInputChange(drag)
                current.drag(pulled)
                val finished = verticalDrag(drag.id) { change ->
                    velocity.addPointerInputChange(change)
                    current.drag(change.positionChange().y)
                    change.consume()
                }
                current.release(if (finished) velocity.calculateVelocity().y else 0f)
            }
        }
}

/** The grab handle over the full player: a drag down closes the sheet, and so does a tap. */
@Composable
internal fun PlayerDismissStrip(
    tint: Color,
    handleWidth: Dp = 36.dp,
    onClose: () -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().height(DISMISS_STRIP_HEIGHT).dragToClose()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(handleWidth).height(5.dp).clip(CircleShape).background(tint.copy(alpha = 0.35f)))
    }
}

/**
 * Landscape grab handle: offset below [LANDSCAPE_HANDLE_TOP_CLEARANCE] so pulling down from the
 * top edge reveals the status bar cleanly, while dragging or tapping the centered handle closes
 * the player without blocking the clock/battery corners.
 */
@Composable
private fun LandscapeDismissHandle(
    tint: Color,
    handleWidth: Dp = 54.dp,
    onClose: () -> Unit,
) {
    Box(
        Modifier
            .width(handleWidth + 56.dp)
            .height(24.dp)
            .testTag("landscapeDismissHandle")
            .dragToClose()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(handleWidth).height(5.dp).clip(CircleShape).background(tint.copy(alpha = 0.35f)))
    }
}

/**
 * The Immersive look's player: the cover's colours drifting behind a large cover, the credits,
 * a scrubber, the transport, the volume and a row of lyrics, devices and queue.
 *
 * Opening the lyrics or the queue moves the cover up into a small header with the credits beside
 * it; [ImmersiveLyricsPanel] or [ImmersiveQueuePanel] takes the middle and the controls below
 * stay where they are. [navController] is for the "more" sheet (artist, album, playlists…):
 * without it the button is not shown.
 */
@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ImmersivePlayer(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    modifier: Modifier = Modifier,
    navController: NavController? = null,
) {
    val context = LocalContext.current
    val palette = rememberArtworkColors(state.coverUrl.takeIf { it.isNotBlank() })
    // A crossfade: the colours of the song going out, as they were when it began (the new cover's
    // own come once it is loaded, and rememberArtworkColors keeps the old ones until then).
    val blend = state.blend
    val outgoingPalette = remember(blend) { palette }
    // The tint is the words' colour: it changes with them, half way.
    val tintPalette = if (blend?.outgoingWords == true) outgoingPalette else palette
    val tint by animateColorAsState(playerTintOf(tintPalette), tween(com.music.spotui.ui.immersive.motion.ImmersiveMotion.TINT_MS), label = "playerTint")

    var panel by rememberSaveable { mutableIntStateOf(Panel.NONE) }
    var showMenu by remember { mutableStateOf(false) }
    var showDevices by remember { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(false) }
    var showNerd by remember { mutableStateOf(false) }
    val lyricsOpen = panel == Panel.LYRICS
    val queueOpen = panel == Panel.QUEUE

    // The lyrics view hides the controls a moment after it opens, the way the player it follows
    // does: the words get the whole height, and a tap on the panel brings the transport back for a
    // few seconds. Only ever false while the lyrics are open; every other screen keeps them.
    var lyricsControlsVisible by rememberSaveable { mutableStateOf(true) }
    var lyricsControlsTick by remember { mutableIntStateOf(0) }
    var lyricsControlsInteracting by remember { mutableStateOf(false) }
    LaunchedEffect(lyricsOpen) {
        lyricsControlsVisible = true
        lyricsControlsInteracting = false
    }
    LaunchedEffect(lyricsOpen, lyricsControlsVisible, lyricsControlsTick, lyricsControlsInteracting) {
        if (lyricsOpen && lyricsControlsVisible && !lyricsControlsInteracting) {
            delay(LYRICS_CONTROLS_TIMEOUT_MS)
            lyricsControlsVisible = false
        }
    }

    // 0 with the full player, 1 with the cover in the header. Read at measure, placement and draw.
    val collapse = animateFloatAsState(
        targetValue = if (panel == Panel.NONE) 0f else 1f,
        animationSpec = tween(PANEL_TRAVEL_MS, easing = FastOutSlowInEasing),
        label = "playerCollapse",
    )
    val pauseScale = rememberPauseScale(state.playing)
    val volume = rememberPlayerVolume()

    val mv = com.music.spotui.video.MusicVideoController
    androidx.compose.runtime.DisposableEffect(mv) {
        mv.attachPlayerScreen()
        onDispose { mv.detachPlayerScreen() }
    }
    val mvTrackId = com.music.spotui.ui.components.spotifyCanvasTrackIdFromRaw(state.trackId)
    LaunchedEffect(mvTrackId, state.actualTitle, state.actualArtist, state.buffering, state.adPlaying) {
        if (!state.buffering && !state.adPlaying && com.music.spotui.data.preferences.MusicVideoPref.on &&
            mvTrackId.isNotBlank() && state.actualTitle.isNotBlank() && state.actualArtist.isNotBlank()
        ) {
            mv.prepare(mvTrackId, state.actualTitle, state.actualArtist, state.actualDurationMs)
        }
    }
    LaunchedEffect(com.music.spotui.data.DataSaver.active) {
        if (com.music.spotui.data.DataSaver.active && mv.on.value) mv.setOn(false)
    }
    val remote = state.deviceName != null
    val readyVideo = mv.state.value as? com.music.spotui.video.MusicVideoController.State.Ready
    val videoMatchesTrack = mvTrackId.isNotBlank() && readyVideo?.trackId == mvTrackId
    val videoReady = videoMatchesTrack && !remote && !state.buffering && !state.adPlaying &&
        !com.music.spotui.data.DataSaver.active && com.music.spotui.data.preferences.MusicVideoPref.on
    val videoOn = mv.on.value && videoMatchesTrack && !remote && !state.adPlaying &&
        com.music.spotui.data.preferences.MusicVideoPref.on
    val settled by com.music.spotui.ui.navigation.LocalPageSettled.current
    var mediaReady by remember { mutableStateOf(false) }
    LaunchedEffect(settled) { if (settled) mediaReady = true }
    LaunchedEffect(mv.state.value, remote, state.buffering, mvTrackId) {
        if (videoReady && !state.buffering) mv.warm()
    }
    val showVideoSurface = videoOn && !mv.fullscreen.value && mediaReady

    // The song's Canvas, behind the player once its first frame is drawn. The cover opens into it:
    // the clip fades in from a little closer while the sleeve grows and fades away. The lyrics or
    // the queue close it the same way back: the clip (paused under them) fades out to the cover's
    // backdrop and the sleeve returns as the header's thumbnail, rather than a still clip showing
    // around the panel; closing the panel opens the cover into the clip again.
    val canvasUrl = rememberImmersiveCanvas(state)
    var canvasShown by remember(canvasUrl) {
        mutableStateOf(canvasUrl != null && com.music.spotui.ui.components.CanvasPlayer.isReady(canvasUrl))
    }
    val canvasOn = canvasUrl != null && canvasShown && !state.adPlaying && panel == Panel.NONE && !videoOn
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val backdropVisible = PlayerSheet.open.value && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    // Opening on a clip already showing starts at the end; every later change animates from where it is.
    val canvasOpen = remember { androidx.compose.animation.core.Animatable(if (canvasOn) 1f else 0f) }
    // Opening the player: the heart of the song shown is checked again if its state is old.
    LaunchedEffect(Unit) { com.music.spotui.di.SongPlayer.refreshLikedIfStale() }
    val sheetTint = rememberImmersiveSheetTint(state.coverUrl.takeIf { it.isNotBlank() })
    val dock = LocalPlayerDock.current
    // The full-screen Canvas clip's foot target: the title row's top in the root box's space.
    // Snapshot floats written by layout and read only in the clip's layer, so tracking the
    // collapsing title never recomposes the player.
    val canvasRootTop = remember { mutableFloatStateOf(Float.NaN) }
    val canvasTitleTop = remember { mutableFloatStateOf(Float.NaN) }

    // Back leaves the panel first; the sheet (outside) closes on the next one.
    BackHandler(enabled = panel != Panel.NONE) { panel = Panel.NONE }

    BoxWithConstraints(
        modifier.fillMaxSize()
            .onGloballyPositioned { canvasRootTop.floatValue = it.positionInRoot().y },
    ) {
        // Phones on their side and larger windows can put the cover beside the controls.
        val window = com.music.spotui.ui.components.windowSize()
        // Never a phone held upright, whatever this box measures for a moment (WindowSize.portraitPhone).
        val landscape = window.playerSideBySide(maxWidth, maxHeight)
        val showControls = !lyricsOpen || lyricsControlsVisible
        val controlsVisibility = remember { MutableTransitionState(showControls) }
        controlsVisibility.targetState = showControls
        // Keep both sources through the footer's exit, then release their recordings.
        val lyricsBackdrop = if (!landscape && lyricsOpen && lifecycleState.isAtLeast(Lifecycle.State.STARTED) &&
            (showControls || !controlsVisibility.isIdle)
        ) rememberLayerBackdrop() else null
        val lyricsSource = if (lyricsBackdrop != null) Modifier.layerBackdrop(lyricsBackdrop) else Modifier
        val landscapeCanvas = canvasUrl?.takeUnless { state.adPlaying || videoOn }
        val canvasVisible = if (landscape) canvasShown && landscapeCanvas != null else canvasOn
        val playerWidth = maxWidth
        val fullArtwork = canvasUrl?.takeIf { canvasVisible }
        val imageArtwork = fullArtwork?.let { com.music.spotui.data.api.Api.isImageCanvas(it) } == true
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = dock?.chromeAlpha ?: 1f }
                .then(lyricsSource)
                .background(Color.Black),
        ) {
            val sleevePalette = CanvasArtworkColors.rememberImage(state.coverUrl, backdropVisible, sleeve = true)
            val imagePalette = CanvasArtworkColors.rememberImage(fullArtwork.takeIf { imageArtwork }, backdropVisible)
            val videoPalette = CanvasArtworkColors.rememberVideo(fullArtwork.takeUnless { imageArtwork })
            NowPlayingMeshBackground(
                palette = imagePalette ?: videoPalette ?: sleevePalette,
                visible = backdropVisible && settled,
                drift = panel == Panel.NONE,
            )
        }
        if (!landscape) {
            LaunchedEffect(canvasOn) {
                val target = if (canvasOn) 1f else 0f
                val left = abs(target - canvasOpen.value)
                val ms = if (!canvasOn && panel != Panel.NONE) PANEL_TRAVEL_MS else CANVAS_OPEN_MS
                if (left > 0f) canvasOpen.animateTo(target, tween((ms * left).toInt(), easing = FastOutSlowInEasing))
            }
        }
        if (!landscape && canvasUrl != null && !videoOn) {
            com.music.spotui.ui.screens.CanvasVideo(
                url = canvasUrl,
                onFirstFrame = { canvasShown = true },
                sampleArtworkColors = backdropVisible && settled && fullArtwork != null && !imageArtwork,
                // Still while the sheet is closed, the song paused or a panel covers it.
                playing = PlayerSheet.open.value && state.playing && !state.buffering && panel == Panel.NONE,
                fullScreen = true,
                // Move the clip down until its feathered foot meets the title, keeping its size
                // and quality: only the placement changes.
                fullScreenFootY = { canvasTitleTop.floatValue - canvasRootTop.floatValue },
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val o = canvasOpen.value
                    alpha = o * (dock?.chromeAlpha ?: 1f)
                    // Settles from slightly closer as it opens.
                    val s = 1f + CANVAS_OPEN_ZOOM * (1f - o)
                    scaleX = s
                    scaleY = s
                },
            )
            // The words and the controls read over any clip; darker again under an open panel.
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = canvasOpen.value * (0.55f + 0.45f * collapse.value) * (dock?.chromeAlpha ?: 1f) }
                    .background(CanvasShade),
            )
        }
        Box(Modifier.fillMaxSize()) {
        if (panel == Panel.NONE) {
            // Blank space can start a drag. The controls and artwork get their own touches first.
            Box(Modifier.matchParentSize().dragToClose(ignoreTopEdge = if (landscape) LANDSCAPE_TOP_BAR_GUARD else 0.dp))
        }
        CompositionLocalProvider(LocalPlayerTint provides tint) {
            if (landscape) LandscapePlayer(
                state = state,
                actions = actions,
                tint = tint,
                panel = panel,
                pauseScale = pauseScale,
                volume = volume,
                videoReady = videoReady,
                videoOn = videoOn,
                showVideo = showVideoSurface,
                canvasUrl = landscapeCanvas,
                canvasPlaying = backdropVisible && settled && state.playing && !state.buffering,
                sampleCanvasColors = backdropVisible && settled && canvasVisible && !imageArtwork,
                onCanvasFirstFrame = { canvasShown = true },
                onToggleLyrics = { panel = if (lyricsOpen) Panel.NONE else Panel.LYRICS },
                onToggleQueue = { panel = if (queueOpen) Panel.NONE else Panel.QUEUE },
                onOpenDevices = { showDevices = true },
                onMore = if (navController != null && state.song != null) ({ showMenu = true }) else null,
                onSource = { showQuality = true },
                onSourceLong = { showNerd = true },
                dock = dock,
            ) else Column(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
                    .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility),
            ) {
                // The handle: always hands its drags to the sheet.
                Box(Modifier.graphicsLayer { alpha = dock?.chromeAlpha ?: 1f }) {
                    PlayerDismissStrip(tint) { actions.close() }
                }

                val fullScreenCanvas = canvasOn && panel == Panel.NONE
                val creditsBottomGap by animateDpAsState(if (fullScreenCanvas) 8.dp else 16.dp, tween(300), label = "creditsBottomGap")
                val controlsBottomPad by animateDpAsState(if (fullScreenCanvas) 6.dp else 18.dp, tween(300), label = "controlsBottomPad")
                val showVolume = com.music.spotui.data.preferences.PlayerVolumePref.on
                val hiddenVolumeSpacer by animateDpAsState(
                    targetValue = when {
                        showVolume -> 0.dp
                        fullScreenCanvas -> 16.dp
                        else -> 12.dp - 4.dp + VOLUME_ROW_HEIGHT + 6.dp
                    },
                    animationSpec = tween(300),
                    label = "hiddenVolumeSpacer",
                )

                var controlsHeight by remember { mutableIntStateOf(0) }
                val controlsInset = if (lyricsControlsVisible) with(LocalDensity.current) { controlsHeight.toDp() } else 0.dp
                val revealFromLyrics: () -> Unit = {
                    lyricsControlsVisible = true
                    lyricsControlsTick++
                }

                // Large windows (a portrait tablet): the box below is no taller than the cover and
                // the credits need, and the two are centred with the controls under the handle.
                // Filled, the box's spare height went between the cover and the credits (190 dp).
                // Phones keep the box filling the height (the cap is then never reached).
                val blockMax = if (window.large) minOf(playerWidth - PLAYER_GUTTER * 2, PLAYER_MAX_WIDTH) +
                    ART_BOX_TOP_PAD + ART_TITLE_GAP + HEADER_HEIGHT + creditsBottomGap else Dp.Infinity
                val playerPanel: @Composable () -> Unit = {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val left = (maxWidth - minOf(maxWidth - PLAYER_GUTTER * 2, PLAYER_MAX_WIDTH)) / 2
                        Crossfade(
                            targetState = panel,
                            animationSpec = tween(250),
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = ART_BOX_TOP_PAD + HEADER_HEIGHT)
                                .then(lyricsSource)
                                .graphicsLayer {
                                    alpha = ((collapse.value - 0.6f) / 0.4f).coerceIn(0f, 1f) *
                                        (dock?.chromeAlpha ?: 1f)
                                }
                                .then(
                                    if (lyricsOpen) Modifier.pointerInput(panel) {
                                        detectTapGestures {
                                            lyricsControlsVisible = !lyricsControlsVisible
                                            lyricsControlsTick++
                                        }
                                    } else Modifier,
                                ),
                            label = "playerPanel",
                        ) { shown ->
                            val inset = PaddingValues(start = left, end = left, top = 12.dp, bottom = 12.dp)
                            when (shown) {
                                Panel.LYRICS -> ImmersiveLyricsPanel(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = inset,
                                    controlsTap = if (lyricsOpen && !lyricsControlsVisible) {
                                        Modifier.revealLyricsControlsBelow({ controlsHeight }, revealFromLyrics)
                                    } else Modifier,
                                    controlsInset = controlsInset,
                                    portraitPlayer = true,
                                )
                                Panel.QUEUE -> ImmersiveQueuePanel(Modifier.fillMaxSize(), inset)
                                else -> Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
                val playerBody: @Composable () -> Unit = {
                    BoxWithConstraints(Modifier.heightIn(max = blockMax).fillMaxSize()) {
                        val contentWidth = minOf(maxWidth - PLAYER_GUTTER * 2, PLAYER_MAX_WIDTH)
                        val left = (maxWidth - contentWidth) / 2
                        val fullArt = minOf(contentWidth, maxHeight - ART_BOX_TOP_PAD - ART_TITLE_GAP - HEADER_HEIGHT - creditsBottomGap)
                            .coerceAtLeast(THUMB_SIZE)
                        // While the player is whole the credits sit just above the scrubber and the cover is
                        // centred in the room above them (centred as a pair, the spare height of a tall
                        // phone all went between the credits and the scrubber: reported as the like and
                        // more glyphs sitting far too high).
                        val spare = (maxHeight - ART_BOX_TOP_PAD - fullArt - ART_TITLE_GAP - HEADER_HEIGHT - creditsBottomGap)
                            .coerceAtLeast(0.dp)
                        val groupTop = spare / 2
                        // Functions of the collapse, called at placement and measure: composition never reads them.
                        fun p() = collapse.value
                        fun artSize(): Dp = lerp(fullArt, THUMB_SIZE, p())
                        fun artTop(): Dp = ART_BOX_TOP_PAD + lerp(groupTop, 0.dp, p())
                        fun artStart(): Dp = left + lerp((contentWidth - fullArt) / 2, 0.dp, p())
                        fun titleTop(): Dp = ART_BOX_TOP_PAD + lerp(spare + fullArt + ART_TITLE_GAP, 0.dp, p())
                        fun titleStart(): Dp = lerp(0.dp, THUMB_SIZE + 12.dp, p())
                        // The credits only crawl while they are the screen: over a list they would pull the eye.
                        val scrolls by remember { derivedStateOf { collapse.value < 0.01f } }

                        val showingVideo = showVideoSurface && panel == Panel.NONE
                        // ---- The cover: the whole sleeve, then the header's thumbnail ----
                        var portraitSlotBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(artStart().roundToPx(), artTop().roundToPx()) }
                                .layout { measurable, _ ->
                                    val side = artSize().roundToPx()
                                    val placeable = measurable.measure(Constraints.fixed(side, side))
                                    layout(side, side) { placeable.place(0, 0) }
                                }
                                .onGloballyPositioned { coords -> portraitSlotBounds = measureSlotInSheet(dock, coords) },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("portraitArtwork")
                                    .graphicsLayer {
                                        // The pause step back, let go of as the cover collapses into the header.
                                        // In full-screen Canvas mode, the sleeve opens into the clip: it grows and fades as the
                                        // clip comes in, and is the thumbnail again in the header. In square mode it stays in place.
                                        val dockTx = dockTransformForSlot(dock, portraitSlotBounds)
                                        val opened = canvasOpen.value * (1f - p())
                                        val scale = (pauseScale.value + (1f - pauseScale.value) * p()) *
                                            (1f + CANVAS_COVER_GROW * opened) * dockTx.scale
                                        scaleX = scale
                                        scaleY = scale
                                        translationX = dockTx.translationX
                                        translationY = dockTx.translationY
                                        alpha = 1f - opened
                                        shadowElevation = if (showingVideo) 0f else 10.dp.toPx() * (1f - p()) * (1f - opened) * (dock?.chromeAlpha ?: 1f)
                                        shape = ArtCorner
                                        clip = !showingVideo
                                    }
                                    .then(if (showingVideo) Modifier else Modifier.background(Color.Black.copy(alpha = 0.18f)))
                                    .dragToClose()
                                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                        if (panel != Panel.NONE) panel = Panel.NONE
                                    },
                            ) {
                                if (showingVideo) {
                                    ImmersiveVideoFrame(
                                        shadowElevation = { 10.dp.toPx() * (1f - p()) * (dock?.chromeAlpha ?: 1f) },
                                    )
                                } else {
                                    GlideImage(
                                        model = state.coverUrl.takeIf { it.isNotBlank() },
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        loading = placeholder(R.drawable.placeholder),
                                        failure = placeholder(R.drawable.placeholder),
                                        modifier = Modifier.fillMaxSize(),
                                        // The box shrinks to the 60dp header thumbnail and grows back: Glide sizes the
                                        // request from the constraints it first sees, so without a fixed size a cover
                                        // first measured (or reloaded) while collapsed stays a small bitmap.
                                        requestBuilderTransform = PlayerCoverDecode,
                                    )
                                    SongBlendCover(blend, Modifier.fillMaxSize(), requestBuilderTransform = PlayerCoverDecode)
                                }
                            }
                        }

                        // ---- Title + round glyphs ----
                        Row(
                            modifier = Modifier
                                .offset {
                                    // Collapsed, the row shares the header with the thumbnail and the two
                                    // are not the same height: centred on it.
                                    IntOffset(
                                        left.roundToPx(),
                                        (titleTop() - lerp(0.dp, (HEADER_HEIGHT - THUMB_SIZE) / 2, p())).roundToPx(),
                                    )
                                }
                                .width(contentWidth)
                                .layout { measurable, constraints ->
                                    val start = titleStart().roundToPx()
                                    val placeable = measurable.measure(constraints.offset(horizontal = -start))
                                    layout(
                                        constraints.constrainWidth(placeable.width + start),
                                        constraints.constrainHeight(placeable.height),
                                    ) { placeable.placeRelative(start, 0) }
                                }
                                .height(HEADER_HEIGHT)
                                .onGloballyPositioned { coords -> canvasTitleTop.floatValue = coords.positionInRoot().y }
                                .graphicsLayer { alpha = dock?.chromeAlpha ?: 1f }
                                .dragToClose(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlayerCredits(
                                state = state, actions = actions, tint = tint, scrolls = scrolls, collapse = { p() },
                                onMore = if (navController != null && state.song != null) ({ showMenu = true }) else null,
                            )
                        }
                    }
                }
                val playerControls: @Composable () -> Unit = {
                    AnimatedVisibility(
                        visibleState = controlsVisibility,
                        enter = fadeIn(tween(360, easing = FastOutSlowInEasing)) +
                            slideInVertically(tween(420, easing = FastOutSlowInEasing)) { it / 6 },
                        exit = fadeOut(tween(320, easing = FastOutSlowInEasing)) +
                            slideOutVertically(tween(380, easing = FastOutSlowInEasing)) { it / 6 },
                    ) {
                        Box(
                            Modifier
                                .widthIn(max = PLAYER_MAX_WIDTH + PLAYER_GUTTER * 2)
                                .fillMaxWidth()
                                .graphicsLayer { alpha = dock?.chromeAlpha ?: 1f },
                        ) {
                            if (lyricsBackdrop != null) {
                                Box(Modifier.matchParentSize().lyricsControlsFrost(lyricsBackdrop))
                            }
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    // Let the frost fade in above the scrubber without moving the controls.
                                    .padding(top = if (lyricsBackdrop != null) LyricsControlsFadeHeight else 0.dp)
                                    .onSizeChanged { if (it.height > 0) controlsHeight = it.height }
                                    .then(if (lyricsOpen && !lyricsControlsVisible) {
                                        Modifier.revealLyricsControlsBelow({ controlsHeight }, revealFromLyrics)
                                    } else Modifier)
                                    .padding(horizontal = PLAYER_GUTTER)
                                    // Holding a slider keeps the controls up. Letting go restarts the countdown.
                                    .pointerInput(lyricsOpen) {
                                        if (!lyricsOpen) return@pointerInput
                                        awaitPointerEventScope {
                                            var wasPressed = false
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                val pressed = event.changes.any { it.pressed }
                                                if (pressed != lyricsControlsInteracting) lyricsControlsInteracting = pressed
                                                if (wasPressed && !pressed) lyricsControlsTick++
                                                wasPressed = pressed
                                            }
                                        }
                                    },
                            ) {
                                ImmersiveVideoSwitchSlot(
                                    visible = (videoReady || videoOn) && panel == Panel.NONE,
                                    videoOn = videoOn,
                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                )
                                PlayerControlsBlock(
                                    state = state, actions = actions, volume = volume, lyricsOpen = lyricsOpen, queueOpen = queueOpen,
                                    showVolume = showVolume,
                                    // Lyrics and the queue are two things to show in one place: opening one closes the other.
                                    onToggleLyrics = { panel = if (lyricsOpen) Panel.NONE else Panel.LYRICS },
                                    onToggleQueue = { panel = if (queueOpen) Panel.NONE else Panel.QUEUE },
                                    onOpenDevices = { showDevices = true },
                                    onSource = { showQuality = true },
                                    onSourceLong = { showNerd = true },
                                    bottomPad = controlsBottomPad,
                                )
                                // In Square cover mode, a hidden volume bar keeps its room so the centered sleeve
                                // does not shift; in Full-Screen Canvas mode the bottom stack drops slightly lower.
                                if (hiddenVolumeSpacer > 0.dp) Spacer(Modifier.height(hiddenVolumeSpacer))
                            }
                        }
                    }
                }
                PortraitPlayerLayout(
                    overlayControls = lyricsOpen,
                    controlsOverhang = if (lyricsBackdrop != null) LyricsControlsFadeHeight else 0.dp,
                    lastControlsHeight = { controlsHeight },
                    modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                    body = playerBody,
                    panel = playerPanel,
                    controls = playerControls,
                )
            }
        }
        }
    }

    if (videoOn && mv.fullscreen.value) com.music.spotui.ui.components.MusicVideoFullscreen()
    CompositionLocalProvider(LocalImmersiveSheetTint provides sheetTint) {
        if (showDevices) DevicesSheet { showDevices = false }
        if (showQuality) com.music.spotui.ui.components.QualitySheet { showQuality = false }
        if (showNerd) com.music.spotui.ui.components.StatsForNerdsSheet { showNerd = false }
    }
    val song = state.song
    if (showMenu && song != null && navController != null) {
        ImmersiveSongOptionsSheet(
            song = song,
            navController = navController,
            context = context,
            onDismiss = { showMenu = false },
            nowPlaying = true,
            onOpenQueue = { panel = Panel.QUEUE },
            lyricsOpen = lyricsOpen,
        )
    }
}

/** Measure the cover in the same space for both panels. Only lyrics can extend under the footer. */
@Composable
private fun PortraitPlayerLayout(
    overlayControls: Boolean,
    controlsOverhang: Dp,
    lastControlsHeight: () -> Int,
    modifier: Modifier,
    body: @Composable () -> Unit,
    panel: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            Box { panel() }
            Box { body() }
            Box { controls() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val footer = measurables[2].measure(loose)
        // Reserve the same space even after the lyrics controls hide. The frost is an overhang.
        val overhang = minOf(controlsOverhang.roundToPx(), footer.height)
        val reserved = (footer.height - overhang).takeIf { it > 0 } ?: lastControlsHeight()
        val content = measurables[1].measure(loose.copy(maxHeight = (constraints.maxHeight - reserved).coerceAtLeast(0)))
        val top = ((constraints.maxHeight - content.height - reserved) / 2).coerceAtLeast(0)
        val panelHeight = if (overlayControls) constraints.maxHeight - top else content.height
        val panelContent = measurables[0].measure(loose.copy(maxHeight = panelHeight))
        val bottom = if (overlayControls) constraints.maxHeight - footer.height else top + content.height - overhang
        layout(constraints.maxWidth, constraints.maxHeight) {
            panelContent.placeRelative((constraints.maxWidth - panelContent.width) / 2, top)
            content.placeRelative((constraints.maxWidth - content.width) / 2, top)
            footer.placeRelative((constraints.maxWidth - footer.width) / 2, bottom)
        }
    }
}

/** Inspect the up event before the lyric row can seek. A drag still passes through to the list. */
internal fun Modifier.revealLyricsControlsBelow(
    controlsHeight: () -> Int,
    onReveal: () -> Unit,
): Modifier = pointerInput(controlsHeight, onReveal) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val band = controlsHeight().takeIf { it > 0 } ?: 192.dp.roundToPx()
        if (down.position.y < (size.height - band).coerceAtLeast(0)) return@awaitEachGesture
        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            waitForUpOrCancellation(PointerEventPass.Initial)
        } ?: return@awaitEachGesture
        if ((up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
            up.consume()
            onReveal()
        }
    }
}

private val LyricsControlsFadeHeight = 36.dp

@Composable
internal fun Modifier.lyricsControlsFrost(page: LayerBackdrop): Modifier =
    this.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val mask = Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black),
                endY = LyricsControlsFadeHeight.toPx().coerceAtMost(size.height),
            )
            onDrawWithContent {
                drawContent()
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        }
        .immersivePageFrost(page, tint = Color.Black.copy(alpha = 0.42f), blur = 32f)

/** The cover opening into the Canvas, and the clip's fade in. */
private const val CANVAS_OPEN_MS = 720
/** The cover read for the mesh stand-in while the clip's own frame is on its way. */
/** How much closer the clip starts as it opens. */
private const val CANVAS_OPEN_ZOOM = 0.08f
/** How much the sleeve grows as it opens into the clip. */
private const val CANVAS_COVER_GROW = 0.12f
/** Over a Canvas: slim scrim under top bar and lowered bottom controls, leaving the middle clear. */
private val CanvasShade = Brush.verticalGradient(
    0.00f to Color.Black.copy(alpha = 0.28f),
    0.15f to Color.Black.copy(alpha = 0.02f),
    0.58f to Color.Transparent,
    0.76f to Color.Black.copy(alpha = 0.14f),
    1.00f to Color.Black.copy(alpha = 0.32f),
)

/**
 * The Canvas of the song shown, as the Classic player finds it (same view model, cache and
 * settings: Canvases off, data saver, Wi-Fi only, energy saving); null when there is none.
 */
@Composable
private fun rememberImmersiveCanvas(state: ImmersivePlayerState): String? {
    val context = LocalContext.current
    val vm: com.music.spotui.ui.viewmodel.PlayerViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val energy by com.danyfy.power.EnergySettings.state.collectAsStateWithLifecycle()
    val allowed = com.music.spotui.ui.components.isCanvasAllowed(context, energy.policy)
    val extRevision by com.music.spotui.extensions.Extensions.canvasRevision
    val hasExtCanvas = com.music.spotui.extensions.Extensions.hasCanvas()
    val actualTitle = state.actualTitle.ifBlank { state.title }
    val actualArtist = state.actualArtist.ifBlank { state.artist }
    val actualDuration = state.actualDurationMs.takeIf { it > 0L } ?: state.durationMs
    val trackId = com.music.spotui.ui.components.canvasLookupTrackId(
        rawTrackId = state.trackId,
        hasExtension = hasExtCanvas,
        title = actualTitle,
        artist = actualArtist,
    )
    LaunchedEffect(trackId, allowed, state.buffering, extRevision, actualTitle, actualArtist) {
        vm.loadCanvas(
            trackId = if (allowed) trackId else "",
            allowFetch = !state.buffering,
            title = actualTitle,
            artist = actualArtist,
            album = state.album,
            durationMs = actualDuration,
            cover = state.coverUrl,
            revision = extRevision,
        )
    }
    val canvas = vm.canvasState.value
    // Known already (looked up when the song started): this very frame, not one later.
    val known = remember(trackId, extRevision) { com.music.spotui.di.Graph.api.knownCanvas(trackId)?.getOrNull() }
    return (if (canvas.trackId == trackId) canvas.url else known).takeIf { allowed && trackId.isNotBlank() && !state.adPlaying }
}

/** Shared by Portrait and Landscape Immersive player layouts: renders the synced video and a theme-blended fullscreen button without black 1:1 letterbox bars. */
@Composable
private fun ImmersiveVideoFrame(
    shadowElevation: androidx.compose.ui.graphics.GraphicsLayerScope.() -> Float = { 0f },
    onTap: (() -> Unit)? = null,
) {
    val tint = LocalPlayerTint.current
    val backdrop = Color.Black.copy(alpha = 0.28f)
    val ratio = com.music.spotui.video.MusicVideoController.aspect.floatValue.coerceIn(0.4f, 3f)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val fitHeight = maxHeight > 0.dp && maxWidth > 0.dp && (maxWidth / maxHeight) > ratio
        Box(
            modifier = Modifier
                .testTag("immersiveVideoCard")
                .graphicsLayer {
                    this.shadowElevation = shadowElevation()
                    shape = ArtCorner
                    clip = true
                }
                .background(Color.Black),
        ) {
            com.music.spotui.ui.components.VideoSurface(
                fitHeight = fitHeight,
                onTap = onTap ?: { com.music.spotui.video.MusicVideoController.fullscreen.value = true },
            )
            com.music.spotui.ui.components.VideoFullscreenButton(
                modifier = Modifier.align(Alignment.BottomEnd),
                containerColor = tint.copy(alpha = 0.16f).compositeOver(backdrop),
                contentColor = tint.copy(alpha = 0.92f),
                borderColor = tint.copy(alpha = 0.24f),
            )
        }
    }
}

@Composable
private fun ImmersiveVideoSwitchSlot(
    visible: Boolean,
    videoOn: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220)) + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut(tween(160)) + shrinkVertically(shrinkTowards = Alignment.Top),
        modifier = modifier,
    ) {
        ImmersiveVideoPill(on = videoOn, modifier = Modifier.padding(bottom = 10.dp))
    }
}

/**
 * The credits row of the player: title (with its explicit badge) and artist,
 * then the like glyph and, when [onMore] is given, the more glyph. [collapse] is the cover's
 * travel to the header (0 whole, 1 collapsed); the credits shrink with it.
 */
@Composable
private fun RowScope.PlayerCredits(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    tint: Color,
    scrolls: Boolean,
    collapse: () -> Float,
    onMore: (() -> Unit)?,
) {
    val lineH = if (state.adPlaying) 24.sp else 22.sp
    Column(
        Modifier
            .weight(1f)
            // Measured at its own height and centred on the header's: held to HEADER_HEIGHT, the
            // title/artist block can clip at the bottom with a larger font.
            .wrapContentHeight(unbounded = true)
            // Scaling the already measured type is a draw-only operation.
            .graphicsLayer {
                val scale = 1f - 0.2f * collapse()
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, 0.5f)
                // A crossfade: the outgoing song's words fade out, the new one's in, once.
                alpha = state.blend?.wordsAlpha() ?: 1f
            },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (state.adPlaying) stringResource(R.string.immersive_player_ad) else state.title,
                style = Immersive.Title.copy(fontSize = 20.sp, lineHeight = lineH),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    // The marquee inside the tap target: scrolling leaves the target as it was.
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { actions.openAlbum() }
                    .titleMarquee(enabled = scrolls, iterations = Int.MAX_VALUE),
            )
            if (state.explicit && !state.adPlaying) {
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.size(16.dp).clip(RoundedCornerShape(3.dp)).background(tint.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.explicit_badge),
                        style = Immersive.Caption.copy(fontSize = 10.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold),
                        color = Color.Black,
                    )
                }
            }
        }
        if (!state.adPlaying) {
            // One tap per artist when the song's artists are known; the whole line otherwise.
            val credit = com.music.spotui.ui.components.rememberArtistCredit(state.trackId, state.artist, tint.copy(alpha = 0.55f)) { a -> actions.openArtistRef(a) }
            // The names are tap targets only while the line holds still: a scrolling line draws them
            // away from where their taps land, and is one target for the choice of its artists.
            val lineScrolls = com.music.spotui.ui.components.rememberArtistLineScrolls(state.artist)
            Text(
                text = credit?.takeIf { !lineScrolls.value } ?: androidx.compose.ui.text.AnnotatedString(state.artist),
                style = Immersive.Title.copy(fontSize = 20.sp, lineHeight = lineH, fontWeight = FontWeight.W500),
                color = tint.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (it.hasVisualOverflow) lineScrolls.value = true },
                modifier = Modifier
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { actions.openArtist() }
                    .titleMarquee(enabled = scrolls && lineScrolls.value, iterations = Int.MAX_VALUE),
            )
        }
    }
    Spacer(Modifier.width(10.dp))
    // Beside the credits rather than in the toggle row: liking is about this song.
    CircleGlyph(
        icon = if (state.liked) Icons.Rounded.Star else Icons.Rounded.StarBorder,
        contentDescription = stringResource(if (state.liked) R.string.immersive_player_unlike else R.string.immersive_player_like),
        onClick = actions.toggleLike,
        active = state.liked,
    )
    if (onMore != null) {
        Spacer(Modifier.width(8.dp))
        CircleGlyph(
            icon = Icons.Rounded.MoreHoriz,
            contentDescription = stringResource(R.string.immersive_player_more),
            onClick = onMore,
        )
    }
}

/** Scrubber, transport, volume, the bottom row and the extensions' buttons: the controls under the cover. */
@Composable
private fun PlayerControlsBlock(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    volume: PlayerVolume,
    lyricsOpen: Boolean,
    queueOpen: Boolean,
    showVolume: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onOpenDevices: () -> Unit,
    onSource: () -> Unit = {},
    onSourceLong: () -> Unit = {},
    compact: Boolean = false,
    bottomPad: Dp? = null,
) {
    PlayerScrubber(state = state, onSeek = actions.seekTo, onSource = onSource, onSourceLong = onSourceLong)
    Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
    TransportRow(
        isPlaying = state.playing,
        isLoading = state.buffering,
        onPrevious = actions.previous,
        onPlayPause = actions.playPause,
        onNext = actions.next,
        compact = compact,
    )
    Spacer(Modifier.height(if (showVolume) (if (compact) 4.dp else 12.dp) else (if (compact) 2.dp else 4.dp)))
    if (showVolume) {
        VolumeRow(volume)
        // The volume slider already has room below its drawn track.
        Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
    }
    PlayerActionRow(
        lyricsOpen = lyricsOpen,
        queueOpen = queueOpen,
        shuffleEnabled = state.shuffle || state.smart,
        smartEnabled = state.smart,
        repeatMode = state.repeatMode,
        deviceActive = state.deviceName != null,
        onToggleLyrics = onToggleLyrics,
        onToggleQueue = onToggleQueue,
        onToggleShuffle = actions.toggleShuffle,
        onCycleRepeat = actions.cycleRepeat,
        onOpenDevices = onOpenDevices,
    )
    PlayerExtensionActions(state)
    Spacer(Modifier.height(bottomPad ?: if (compact) 6.dp else 18.dp))
}

@Composable
private fun PlayerExtensionActions(state: ImmersivePlayerState) {
    val extTrack = remember(state.title, state.artist) { com.music.spotui.extensions.Extensions.currentTrack() }
    com.music.spotui.extensions.MirrorIndicator()
    com.music.spotui.extensions.ExtensionPlayerButtons(extTrack)
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun LandscapeArtworkPane(
    state: ImmersivePlayerState,
    pauseScale: State<Float>,
    canvasReveal: State<Float>,
    showVideo: Boolean,
    onTap: (() -> Unit)?,
    dock: PlayerDockController?,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        var slotBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        Box(
            Modifier
                .then(if (showVideo) Modifier.fillMaxSize() else Modifier.size(minOf(maxWidth, maxHeight)))
                .onGloballyPositioned { slotBounds = measureSlotInSheet(dock, it) }
                .testTag("landscapeArtwork")
                .dragToClose(ignoreTopEdge = LANDSCAPE_TOP_BAR_GUARD)
                .then(
                    if (onTap != null) Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        onClick = onTap,
                    ) else Modifier,
                ),
        ) {
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val dockTx = dockTransformForSlot(dock, slotBounds)
                    val scale = pauseScale.value * dockTx.scale
                    scaleX = scale
                    scaleY = scale
                    translationX = dockTx.translationX
                    translationY = dockTx.translationY
                    alpha = 1f - canvasReveal.value
                    shadowElevation = if (showVideo) 0f else 10.dp.toPx() * (dock?.chromeAlpha ?: 1f)
                    shape = ArtCorner
                    clip = !showVideo
                }.then(if (showVideo) Modifier else Modifier.background(Color.Black.copy(alpha = 0.18f))),
            ) {
                if (showVideo) {
                    ImmersiveVideoFrame(
                        shadowElevation = { 10.dp.toPx() * (dock?.chromeAlpha ?: 1f) },
                        onTap = onTap,
                    )
                } else {
                    GlideImage(
                        model = state.coverUrl.takeIf { it.isNotBlank() },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                        modifier = Modifier.fillMaxSize(),
                        requestBuilderTransform = PlayerCoverDecode,
                    )
                    SongBlendCover(state.blend, Modifier.fillMaxSize(), requestBuilderTransform = PlayerCoverDecode)
                }
            }
        }
    }
}

/** The clip fills the left side and fades into the same artwork palette behind the right pane. */
@Composable
private fun LandscapeCanvas(
    url: String,
    reveal: State<Float>,
    playing: Boolean,
    sampleArtworkColors: Boolean,
    onFirstFrame: () -> Unit,
    dock: PlayerDockController?,
) {
    val fromLeft = LocalLayoutDirection.current == LayoutDirection.Ltr
    com.music.spotui.ui.screens.CanvasVideo(
        url = url,
        playing = playing,
        onFirstFrame = onFirstFrame,
        sampleArtworkColors = sampleArtworkColors,
        largeSurface = true,
        modifier = Modifier
            .fillMaxWidth(0.48f)
            .fillMaxHeight()
            .testTag("landscapeCanvas")
            .graphicsLayer {
                alpha = reveal.value * (dock?.chromeAlpha ?: 1f)
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithCache {
                val feather = Brush.horizontalGradient(
                    0f to Color.White,
                    0.73f to Color.White,
                    0.9f to Color.White.copy(alpha = 0.46f),
                    1f to Color.Transparent,
                    startX = if (fromLeft) 0f else size.width,
                    endX = if (fromLeft) size.width else 0f,
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(feather, blendMode = BlendMode.DstIn)
                }
            },
    )
}

/** The artwork and credits stay in place while lyrics and queue take over the right pane. */
@Composable
private fun LandscapePlayer(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    tint: Color,
    panel: Int,
    pauseScale: State<Float>,
    volume: PlayerVolume,
    videoReady: Boolean,
    videoOn: Boolean,
    showVideo: Boolean,
    canvasUrl: String?,
    canvasPlaying: Boolean,
    sampleCanvasColors: Boolean,
    onCanvasFirstFrame: () -> Unit,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onOpenDevices: () -> Unit,
    onMore: (() -> Unit)?,
    onSource: () -> Unit,
    onSourceLong: () -> Unit,
    dock: PlayerDockController?,
) {
    val panelOpen = panel != Panel.NONE
    val lyricsOpen = panel == Panel.LYRICS
    var canvasDrawn by remember(canvasUrl) { mutableStateOf(false) }
    val canvasReveal = animateFloatAsState(
        targetValue = if (canvasDrawn) 1f else 0f,
        animationSpec = tween(CANVAS_OPEN_MS, easing = FastOutSlowInEasing),
        label = "landscapeCanvasReveal",
    )
    var temporaryControls by rememberSaveable { mutableStateOf(false) }
    var lastInteraction by remember { mutableIntStateOf(0) }
    var controlsPressed by remember { mutableStateOf(false) }
    val showingOverlay = panelOpen && temporaryControls
    var prevVideoOn by remember { mutableStateOf(videoOn) }

    LaunchedEffect(panel) {
        temporaryControls = false
        controlsPressed = false
    }
    LaunchedEffect(videoOn) {
        if (videoOn != prevVideoOn) {
            prevVideoOn = videoOn
            if (lyricsOpen) temporaryControls = false
        }
    }
    LaunchedEffect(panel, temporaryControls, lastInteraction, controlsPressed) {
        if (showingOverlay && !controlsPressed) {
            delay(LANDSCAPE_CONTROLS_TIMEOUT_MS)
            temporaryControls = false
        }
    }
    val toggleControls: () -> Unit = {
        temporaryControls = !temporaryControls
        if (temporaryControls) lastInteraction++
    }
    val panelAlpha = animateFloatAsState(
        if (showingOverlay) 0.12f else 1f,
        tween(220),
        label = "landscapePanelAlpha",
    )

    Box(Modifier.fillMaxSize()) {
        if (canvasUrl != null) {
            LandscapeCanvas(
                canvasUrl, canvasReveal, canvasPlaying, sampleCanvasColors,
                onFirstFrame = {
                    canvasDrawn = true
                    onCanvasFirstFrame()
                },
                dock = dock,
            )
        }
        if (panelOpen) {
            // Bare space and the artwork reveal transport without changing the panel or seeking.
            Box(Modifier.matchParentSize().pointerInput(panel) { detectTapGestures { toggleControls() } })
        }
        // System bars overlay the landscape player without resizing or shifting its layout.
        BoxWithConstraints(
            Modifier.fillMaxSize().displayCutoutPadding(),
            contentAlignment = Alignment.Center,
        ) {
            val gutter = (maxWidth * 0.075f).coerceIn(16.dp, 112.dp)
            val gap = (maxWidth * 0.04f).coerceIn(16.dp, 60.dp)
            val artworkInset = (gutter - maxWidth * 0.035f).coerceAtLeast(12.dp)
            val paneWidth = ((maxWidth - gutter * 2 - gap) / 2).coerceAtLeast(0.dp)
            val paneHeight = minOf(maxHeight * 0.86f, paneWidth + 24.dp, 680.dp)
            Row(
                Modifier.fillMaxWidth().height(paneHeight).padding(start = artworkInset, end = gutter),
                horizontalArrangement = Arrangement.spacedBy(gap + gutter - artworkInset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    LandscapeArtworkPane(
                        state, pauseScale, canvasReveal, showVideo,
                        onTap = toggleControls.takeIf { panelOpen },
                        dock = dock,
                    )
                }
                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .graphicsLayer { alpha = dock?.chromeAlpha ?: 1f },
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("landscapeCredits"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerCredits(state, actions, tint, scrolls = true, collapse = { 0f }, onMore = onMore)
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                        val density = LocalDensity.current
                        val actionBarHeight = 44.dp
                        val controlsAvailHeight = if (lyricsOpen) (maxHeight - actionBarHeight).coerceAtLeast(0.dp) else maxHeight
                        val compact = controlsAvailHeight < 220.dp
                        val showVolume = com.music.spotui.data.preferences.PlayerVolumePref.on && controlsAvailHeight >= 154.dp
                        val showVideoSwitch = (videoReady || videoOn) && controlsAvailHeight >= 196.dp
                        val revealBandPx = with(density) { actionBarHeight.roundToPx() }
                        Crossfade(
                            targetState = panel,
                            animationSpec = tween(250),
                            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = panelAlpha.value },
                            label = "landscapeRightPanel",
                        ) { shown ->
                            val panelContent = Modifier.fillMaxSize().testTag("landscapePanelContent").pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    waitForUpOrCancellation()?.consume()
                                }
                            }
                            when (shown) {
                                Panel.LYRICS -> ImmersiveLyricsPanel(
                                    panelContent,
                                    PaddingValues(bottom = 6.dp),
                                    landscapeSplit = true,
                                    controlsTap = if (lyricsOpen && !showingOverlay) {
                                        Modifier.revealLyricsControlsBelow({ revealBandPx }, toggleControls)
                                    } else Modifier,
                                )
                                Panel.QUEUE -> ImmersiveQueuePanel(
                                    panelContent,
                                    PaddingValues(vertical = 6.dp),
                                )
                                else -> Box(Modifier.fillMaxSize())
                            }
                        }
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !panelOpen || showingOverlay,
                            enter = fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 12 },
                            exit = fadeOut(tween(200)),
                            modifier = Modifier.fillMaxSize().then(
                                if (panelOpen) Modifier.testTag("landscapeSplitControls").pointerInput(panel) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            val pressed = event.changes.any { it.pressed }
                                            if (controlsPressed && !pressed) lastInteraction++
                                            controlsPressed = pressed
                                        }
                                    }
                                } else Modifier,
                            ),
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                Column(
                                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.SpaceEvenly,
                                ) {
                                    ImmersiveVideoSwitchSlot(visible = showVideoSwitch, videoOn = videoOn)
                                    PlayerScrubber(state = state, onSeek = actions.seekTo, onSource = onSource, onSourceLong = onSourceLong)
                                    TransportRow(
                                        isPlaying = state.playing,
                                        isLoading = state.buffering,
                                        onPrevious = actions.previous,
                                        onPlayPause = actions.playPause,
                                        onNext = actions.next,
                                        compact = compact,
                                        landscape = true,
                                    )
                                    if (showVolume) VolumeRow(volume)
                                }
                                if (lyricsOpen) {
                                    PlayerActionRow(
                                        lyricsOpen = true,
                                        queueOpen = false,
                                        shuffleEnabled = state.shuffle || state.smart,
                                        smartEnabled = state.smart,
                                        repeatMode = state.repeatMode,
                                        deviceActive = state.deviceName != null,
                                        onToggleLyrics = onToggleLyrics,
                                        onToggleQueue = onToggleQueue,
                                        onToggleShuffle = actions.toggleShuffle,
                                        onCycleRepeat = actions.cycleRepeat,
                                        onOpenDevices = onOpenDevices,
                                        landscape = true,
                                    )
                                    PlayerExtensionActions(state)
                                }
                            }
                        }
                    }
                    if (!lyricsOpen) {
                        PlayerActionRow(
                            lyricsOpen = false,
                            queueOpen = panel == Panel.QUEUE,
                            shuffleEnabled = state.shuffle || state.smart,
                            smartEnabled = state.smart,
                            repeatMode = state.repeatMode,
                            deviceActive = state.deviceName != null,
                            onToggleLyrics = onToggleLyrics,
                            onToggleQueue = onToggleQueue,
                            onToggleShuffle = actions.toggleShuffle,
                            onCycleRepeat = actions.cycleRepeat,
                            onOpenDevices = onOpenDevices,
                            landscape = true,
                        )
                        PlayerExtensionActions(state)
                    }
                }
            }
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = LANDSCAPE_HANDLE_TOP_CLEARANCE)
                    .graphicsLayer { alpha = dock?.chromeAlpha ?: 1f },
            ) {
                LandscapeDismissHandle(tint, handleWidth = 54.dp) { actions.close() }
            }
        }
    }
}

/** How long the temporary landscape transport stays visible over a panel. */
private const val LANDSCAPE_CONTROLS_TIMEOUT_MS = 2800L

/** How long the lyrics keep the controls before they step down out of the words (tap the panel to bring them back). */
private const val LYRICS_CONTROLS_TIMEOUT_MS = 2600L
