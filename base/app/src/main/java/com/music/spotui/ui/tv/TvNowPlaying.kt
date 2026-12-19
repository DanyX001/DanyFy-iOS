/*
 * Adapted from Apple Music TV (https://github.com/JObersi10/apple-music-tv), GPL-3.0,
 * android/app/src/main/java/com/applemusicktv/ui/screens/NowPlayingScreen.kt at 7e5c594
 * (NowPlayingScreen, PlayerProgressBar, rememberSmoothProgressMs).
 * Modified for DanyFy, 2026-11.
 *
 * Changes: DanyFy's player state and actions (rememberImmersivePlayer), its mesh backdrop from
 * the cover instead of the beat-driven orbs, its lyrics panel; shuffle, repeat and like on the
 * transport row instead of an options menu; DanyFy's queue panel and Connect devices beside the
 * lyrics; the artist opens its page; no motion cover, sleep timer, live radio, screensaver or
 * full-screen lyrics.
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import android.content.Context
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.navigation.compose.rememberNavController
import com.danyfy.engine.R
import com.music.spotui.ui.components.ArtistChooser
import com.music.spotui.ui.immersive.lyrics.ImmersiveLyricsPanel
import com.music.spotui.ui.immersive.lyrics.ImmersiveQueuePanel
import com.music.spotui.ui.immersive.player.ImmersivePlayerActions
import com.music.spotui.ui.immersive.player.ImmersivePlayerState
import com.music.spotui.ui.immersive.player.ImmersiveRepeat
import com.music.spotui.ui.immersive.player.rememberImmersivePlayer
import com.music.spotui.ui.look.MeshGradientBackground
import com.music.spotui.ui.look.rememberArtworkColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** The controls hide after this long without the remote; the cover, title and lyrics stay. */
private const val CHROME_HIDE_MS = 8_000L

/**
 * The full-screen player: the cover's colours as a slow mesh behind everything; on the left the
 * cover, title, artist, the transport and a seek bar the D-pad scrubs by 10 s; on the right the
 * synced lyrics. Idle, the controls fade and only the cover, its words and the lyrics remain.
 */
@Composable
internal fun TvNowPlaying(onArtist: (id: String, name: String) -> Unit) {
    // The TV opens its own artist page: the controller only satisfies the bridge.
    val bridge = rememberImmersivePlayer(rememberNavController())
    val state = bridge.state
    var devices by remember { mutableStateOf(false) }
    if (devices) TvDevicesDialog { devices = false }
    val scope = rememberCoroutineScope()
    val canvasUrl = rememberTvExtensionCanvas(state)
    TvPlayerScreen(
        state, bridge.actions, rememberArtworkColors(state.coverUrl.ifBlank { null }),
        onArtist = {
            scope.launch {
                val a = ArtistChooser.artistsOf(state.trackId, state.artist).firstOrNull { it.uri.isNotBlank() } ?: return@launch
                onArtist(a.uri.substringAfterLast(':'), a.name)
            }
        },
        onDevices = { devices = true },
        canvasUrl = canvasUrl,
    ) { queue, modifier ->
        if (queue) ImmersiveQueuePanel(modifier, PaddingValues(vertical = 8.dp))
        else ImmersiveLyricsPanel(modifier, PaddingValues(vertical = 8.dp), tvLite = true)
    }
}

/**
 * Resolves Canvas artwork on Android TV only when the user explicitly installed and enabled a
 * `canvas.provide` extension (such as Motion Canvas), keeping stock weak TVs free of video decode.
 */
@Composable
private fun rememberTvExtensionCanvas(state: ImmersivePlayerState): String? {
    val vm: com.music.spotui.ui.viewmodel.PlayerViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val extRevision by com.music.spotui.extensions.Extensions.canvasRevision
    val hasExtCanvas = com.music.spotui.extensions.Extensions.hasCanvas()
    val allowed = hasExtCanvas && !com.music.spotui.data.DataSaver.active && !state.adPlaying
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
    val known = remember(trackId, extRevision) { com.music.spotui.di.Graph.api.knownCanvas(trackId)?.getOrNull() }
    return (if (canvas.trackId == trackId) canvas.url else known).takeIf { allowed && trackId.isNotBlank() }
}

/** Persisted toggle controlling whether synced lyrics are shown beside Now Playing on TV. */
internal object TvLyricsPref {
    private const val PREF_FILE = "settings_prefs"
    private const val KEY = "tv_lyrics_enabled"
    var enabled by mutableStateOf(true)
        private set
    @Volatile private var loaded = false

    fun ensure(context: Context): Boolean {
        if (!loaded) {
            loaded = true
            enabled = runCatching {
                context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                    .getBoolean(KEY, true)
            }.getOrDefault(true)
        }
        return enabled
    }

    fun set(context: Context, value: Boolean) {
        loaded = true
        enabled = value
        runCatching {
            context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY, value).apply()
        }
    }
}

private enum class TvSidePanel { NONE, LYRICS, QUEUE }

/** The player drawn from plain state; [panel] draws the lyrics, or the queue when its flag is set. */
@Composable
internal fun TvPlayerScreen(
    state: ImmersivePlayerState,
    actions: ImmersivePlayerActions,
    palette: com.music.spotui.ui.look.MeshPalette,
    onArtist: () -> Unit,
    onDevices: () -> Unit,
    canvasUrl: String? = null,
    initialChromeVisible: Boolean = true,
    initialLyricsVisible: Boolean? = null,
    onToggleLyrics: ((Boolean) -> Unit)? = null,
    panel: @Composable (queue: Boolean, Modifier) -> Unit,
) {
    val ctx = LocalContext.current
    val persistedLyrics = remember(ctx) { TvLyricsPref.ensure(ctx) }
    var lyricsPref by remember(initialLyricsVisible, persistedLyrics) {
        mutableStateOf(initialLyricsVisible ?: persistedLyrics)
    }
    var sidePanel by remember(initialLyricsVisible, persistedLyrics) {
        mutableStateOf(if (initialLyricsVisible ?: persistedLyrics) TvSidePanel.LYRICS else TvSidePanel.NONE)
    }

    var chromeVisible by remember { mutableStateOf(initialChromeVisible) }
    var lastNavMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(chromeVisible, lastNavMs, state.playing) {
        if (!chromeVisible || !state.playing) return@LaunchedEffect
        while (isActive) {
            delay(500)
            if (System.currentTimeMillis() - lastNavMs > CHROME_HIDE_MS) { chromeVisible = false; break }
        }
    }
    // Into idle slowly, back at once: the controls are there the moment the remote is touched.
    val idle by animateFloatAsState(
        if (chromeVisible) 0f else 1f,
        if (chromeVisible) tween(240, easing = FastOutSlowInEasing) else tween(1600, easing = FastOutSlowInEasing),
        label = "idle",
    )
    val chromeAlpha = 1f - idle
    val showingSide = sidePanel != TvSidePanel.NONE
    val showingQueue = sidePanel == TvSidePanel.QUEUE
    val showingLyrics = sidePanel == TvSidePanel.LYRICS

    BoxWithConstraints(
        Modifier.fillMaxSize().background(TvBg)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    lastNavMs = System.currentTimeMillis()
                    if (!chromeVisible) chromeVisible = true
                }
            }
            .onPreviewKeyEvent { e ->
                if (e.type == KeyEventType.KeyDown) {
                    lastNavMs = System.currentTimeMillis()
                    // The first press only brings the controls back: focus does not also jump.
                    if (!chromeVisible) { chromeVisible = true; return@onPreviewKeyEvent true }
                }
                false
            },
    ) {
        val compact = maxHeight < 480.dp
        val activeCoverSize = if (compact) (maxHeight - 218.dp).coerceIn(136.dp, 212.dp) else if (showingSide) 304.dp else 336.dp
        val idleCoverSize = if (compact) (maxHeight - 130.dp).coerceIn(206.dp, 298.dp) else if (showingSide) 388.dp else 432.dp
        val currentCoverSize = lerp(activeCoverSize, idleCoverSize, idle)
        val coverScale = (currentCoverSize / idleCoverSize).coerceIn(0.4f, 1f)
        val leftWidth = if (compact) {
            (maxWidth * if (showingSide) 0.44f else 0.58f).coerceIn(272.dp, 460.dp)
        } else {
            if (showingSide) 420.dp else 520.dp
        }
        val hPad = if (compact) 28.dp else 60.dp
        val topPad = if (compact) 62.dp else 28.dp
        val bottomPad = if (compact) 12.dp else 24.dp
        val colGap = if (compact) 28.dp else 56.dp
        val titleSize = if (compact) 18.sp else 26.sp
        val artistSize = if (compact) 14.sp else 18.sp

        val tvFast = TvCaps.isTvHardware || TvCaps.isWeak || com.danyfy.power.PerformanceMode.low
        if (tvFast) {
            // Single-pass 96x54 ambient backdrop + scrim baked together (7x lower GPU fill-rate -> 60 fps lyrics).
            TvNowPlayingBackdrop(palette, Modifier.fillMaxSize())
        } else {
            MeshGradientBackground(
                palette,
                Modifier.fillMaxSize().graphicsLayer(),
                trackKey = state.title,
                animated = true,
                drift = true,
                continuous = false,
            )
            Box(
                Modifier.fillMaxSize().graphicsLayer().drawWithCache {
                    val hScrim = Brush.horizontalGradient(0f to Color(0x38000000), 0.45f to Color(0x66000000), 1f to Color(0xB8000000))
                    val vScrim = Brush.verticalGradient(0f to Color(0x18000000), 0.65f to Color(0x40000000), 1f to Color(0xA6000000))
                    onDrawBehind {
                        drawRect(hScrim)
                        drawRect(vScrim)
                    }
                },
            )
        }

        if (state.title.isBlank()) {
            Text(stringResource(R.string.immersive_shell_now_playing), color = Color(0xFF888888), fontSize = 20.sp, modifier = Modifier.align(Alignment.Center))
            return@BoxWithConstraints
        }

        if (!compact && chromeVisible) {
            TvClock(Modifier.align(Alignment.TopEnd).padding(end = 60.dp, top = 12.dp).graphicsLayer { alpha = chromeAlpha })
        }

        Row(
            Modifier.fillMaxSize().padding(start = hPad, end = hPad, top = topPad, bottom = bottomPad),
            horizontalArrangement = if (showingSide) Arrangement.spacedBy(colGap) else Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.width(leftWidth).fillMaxHeight(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val coverShape = RoundedCornerShape(if (compact) 16.dp else 20.dp)
                var canvasShown by remember(canvasUrl) {
                    mutableStateOf(canvasUrl != null && com.music.spotui.ui.components.CanvasPlayer.isReady(canvasUrl))
                }
                val canvasAlpha by animateFloatAsState(
                    if (canvasUrl != null && canvasShown) 1f else 0f,
                    tween(450),
                    label = "tvCanvasAlpha",
                )
                // Always measure the cover + animated Canvas TextureView at full idle size and scale
                // smoothly via graphicsLayer so expanding to hero size on idle has zero relayout jank
                // and stays razor-sharp at its largest size.
                Box(
                    Modifier
                        .layout { measurable, _ ->
                            val fullPx = idleCoverSize.roundToPx()
                            val placeable = measurable.measure(Constraints.fixed(fullPx, fullPx))
                            val targetPx = currentCoverSize.roundToPx()
                            layout(targetPx, targetPx) {
                                placeable.place((targetPx - fullPx) / 2, (targetPx - fullPx) / 2)
                            }
                        }
                        .graphicsLayer {
                            scaleX = coverScale
                            scaleY = coverScale
                        }
                        .then(if (tvFast) Modifier else Modifier.shadow(if (compact) 22.dp else 34.dp, coverShape))
                        .clip(coverShape),
                ) {
                    if (tvFast) {
                        TvCover(state.coverUrl, Modifier.fillMaxSize(), coverShape, seed = state.title)
                    } else {
                        Crossfade(state.coverUrl, animationSpec = tween(800), label = "cover") { url ->
                            TvCover(url, Modifier.fillMaxSize(), coverShape, seed = state.title)
                        }
                    }
                    if (!canvasUrl.isNullOrBlank()) {
                        com.music.spotui.ui.screens.CanvasVideo(
                            url = canvasUrl,
                            playing = state.playing,
                            onFirstFrame = { canvasShown = true },
                            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = canvasAlpha },
                            fullScreen = false,
                        )
                    }
                }
                Spacer(Modifier.height(if (compact) 8.dp else 14.dp))
                TvMarquee(state.title, titleSize, FontWeight.Bold, Color.White)
                // The artist opens its page (the first one of the credit on a TV, no chooser).
                Box(Modifier.fillMaxWidth().tvPill(RoundedCornerShape(8.dp), focusedFill = Color(0x1FFFFFFF), focusedScale = 1f, onClick = onArtist)) { TvMarquee(state.artist, artistSize, FontWeight.Medium, TvAccent) }
                // Where the sound goes when it is not this TV (Spotify Connect).
                state.deviceName?.let { Text(it, color = TvSubtle, fontSize = if (compact) 12.sp else 14.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp)) }
                // Controls smoothly fade and collapse when idle so the expanded cover & Canvas sit centered.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            val h = (placeable.height * chromeAlpha).roundToInt().coerceAtLeast(0)
                            layout(placeable.width, h) {
                                placeable.place(0, 0)
                            }
                        }
                        .graphicsLayer { alpha = chromeAlpha },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
                    TvTransport(state, actions, Modifier, compact = compact)
                    Spacer(Modifier.height(if (compact) 6.dp else 12.dp))
                    TvSeekBar(state, actions, Modifier, active = chromeVisible)
                }
            }
            if (showingSide) {
                // Lyrics are content, not chrome: they stay when the controls hide; the queue fades.
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(top = if (compact) 46.dp else 64.dp)
                        .graphicsLayer { alpha = if (showingQueue) chromeAlpha else 1f },
                ) {
                    panel(showingQueue, Modifier.fillMaxSize())
                }
            }
        }

        // Top-right action bar (Lyrics toggle, Queue toggle, Devices): always accessible via D-pad
        // even when Lyrics are toggled off so the centered player can switch lyrics back on anytime.
        val topBtnSize = if (compact) 36.dp else 44.dp
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(end = hPad, top = topPad + if (compact) 0.dp else 18.dp)
                .graphicsLayer { alpha = chromeAlpha },
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        ) {
            TvIconButton(
                Icons.Default.Lyrics,
                stringResource(R.string.immersive_player_lyrics),
                size = topBtnSize,
                tint = if (showingLyrics) TvAccent else Color.White.copy(alpha = 0.6f),
            ) {
                val enable = !showingLyrics
                lyricsPref = enable
                sidePanel = if (enable) TvSidePanel.LYRICS else TvSidePanel.NONE
                if (onToggleLyrics != null) onToggleLyrics(enable) else TvLyricsPref.set(ctx, enable)
            }
            TvIconButton(
                Icons.AutoMirrored.Filled.QueueMusic,
                stringResource(R.string.immersive_player_queue),
                size = topBtnSize,
                tint = if (showingQueue) TvAccent else Color.White.copy(alpha = 0.6f),
            ) {
                sidePanel = if (showingQueue) {
                    if (lyricsPref) TvSidePanel.LYRICS else TvSidePanel.NONE
                } else {
                    TvSidePanel.QUEUE
                }
            }
            TvIconButton(
                Icons.Default.Devices,
                stringResource(R.string.listen_on),
                size = topBtnSize,
                tint = if (state.deviceName != null) TvAccent else Color.White.copy(alpha = 0.6f),
                onClick = onDevices,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvMarquee(text: String, size: androidx.compose.ui.unit.TextUnit, weight: FontWeight, color: Color) {
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || com.danyfy.power.PerformanceMode.low
    Text(
        text,
        color = color,
        fontSize = size,
        fontWeight = weight,
        maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().then(if (fastTv) Modifier else Modifier.basicMarquee()),
        style = TextStyle(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
    )
}

/** Shuffle, previous, play/pause, next, repeat and like; play/pause has the focus at first. */
@Composable
private fun TvTransport(state: ImmersivePlayerState, actions: ImmersivePlayerActions, modifier: Modifier, compact: Boolean = false) {
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { delay(80); playFocus.requestFocus() } }
    val dim = Color.White.copy(alpha = 0.6f)
    val gap = if (compact) 8.dp else 14.dp
    val sideSize = if (compact) 34.dp else 42.dp
    val skipSize = if (compact) 40.dp else 48.dp
    val playSize = if (compact) 48.dp else 60.dp
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        TvIconButton(Icons.Default.Shuffle,
            stringResource(if (state.shuffle) R.string.immersive_player_shuffle_on else R.string.immersive_player_shuffle_off),
            size = sideSize, tint = if (state.shuffle) TvAccent else dim, onClick = actions.toggleShuffle)
        TvIconButton(Icons.Default.SkipPrevious, stringResource(R.string.immersive_player_previous), size = skipSize, onClick = actions.previous)
        TvIconButton(
            if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
            stringResource(if (state.playing) R.string.immersive_player_pause else R.string.immersive_player_play),
            size = playSize, tint = Color.Black, base = Color.White, modifier = Modifier.focusRequester(playFocus), onClick = actions.playPause,
        )
        TvIconButton(Icons.Default.SkipNext, stringResource(R.string.immersive_player_next), size = skipSize, onClick = actions.next)
        val repeatOn = state.repeatMode != ImmersiveRepeat.OFF
        TvIconButton(
            if (state.repeatMode == ImmersiveRepeat.ONE || state.repeatMode == ImmersiveRepeat.ONCE) Icons.Default.RepeatOne else Icons.Default.Repeat,
            stringResource(when (state.repeatMode) {
                ImmersiveRepeat.ALL -> R.string.immersive_player_repeat_all
                ImmersiveRepeat.ONE -> R.string.immersive_player_repeat_one
                ImmersiveRepeat.ONCE -> R.string.immersive_player_repeat_once
                else -> R.string.immersive_player_repeat_off
            }),
            size = sideSize, tint = if (repeatOn) TvAccent else dim, onClick = actions.cycleRepeat,
        )
        if (!state.isEpisode) TvIconButton(
            if (state.liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            stringResource(if (state.liked) R.string.immersive_player_unlike else R.string.immersive_player_like),
            size = sideSize, tint = if (state.liked) TvAccent else dim, onClick = actions.toggleLike,
        )
    }
}

/**
 * The seek bar and its times, as Jetcaster TV's Seekbar: a line and a knob, the knob ringed when
 * the bar has the focus. Focused, ← and → move the knob by 10 s and OK seeks there; the playhead is
 * read every frame here only, not by the whole screen.
 */
@Composable
private fun TvSeekBar(state: ImmersivePlayerState, actions: ImmersivePlayerActions, modifier: Modifier, active: Boolean = true) {
    // Kept as a MutableLongState read ONLY in drawBehind & derivedStateOf(seconds) -> locked 60 fps
    // needle glide with ZERO per-frame recompositions!
    val positionMsState = remember { mutableLongStateOf(state.positionMs()) }
    LaunchedEffect(state.positionMs, state.playing, active) {
        positionMsState.longValue = state.positionMs()
        if (!active || !state.playing) return@LaunchedEffect
        while (isActive) {
            withFrameMillis { positionMsState.longValue = state.positionMs() }
        }
    }
    val duration = state.durationMs.coerceAtLeast(1L)
    var focused by remember { mutableStateOf(false) }
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || com.danyfy.power.PerformanceMode.low
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(120), label = "seekFocus")
    // The cursor starts at the playhead each time the bar takes the focus.
    val scrubMsState = remember(state.title) { mutableLongStateOf(positionMsState.longValue) }
    val shownSec by remember(focused) {
        derivedStateOf { (if (focused) scrubMsState.longValue else positionMsState.longValue) / 1000L }
    }
    val shownLabel = remember(shownSec) { formatMs(shownSec * 1000L) }
    val totalLabel = remember(state.durationMs) { formatMs(state.durationMs) }
    val shadow = if (fastTv) null else Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f)
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().height(22.dp)
                .graphicsLayer()
                .onFocusChanged { if (it.isFocused && !focused) scrubMsState.longValue = positionMsState.longValue; focused = it.isFocused }
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        Key.DirectionLeft -> { scrubMsState.longValue = (scrubMsState.longValue - 10_000).coerceAtLeast(0); true }
                        Key.DirectionRight -> { scrubMsState.longValue = (scrubMsState.longValue + 10_000).coerceAtMost(duration); true }
                        else -> false
                    }
                }
                .focusable()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    val target = scrubMsState.longValue
                    actions.seekTo(target)
                    positionMsState.longValue = target
                }
                .drawBehind {
                    val fv = f.value
                    val progress = (positionMsState.longValue.toFloat() / duration).coerceIn(0f, 1f)
                    val scrub = (scrubMsState.longValue.toFloat() / duration).coerceIn(0f, 1f)
                    val y = size.height / 2
                    val stroke = (4f + 2f * fv).dp.toPx()
                    val knob = (5f + 2f * fv).dp.toPx()
                    drawLine(Color(0x44FFFFFF), Offset(0f, y), Offset(size.width, y), stroke, StrokeCap.Round)
                    drawLine(Color.White, Offset(0f, y), Offset(size.width * progress, y), stroke, StrokeCap.Round)
                    if (fv > 0.01f) drawLine(TvAccent.copy(alpha = 0.6f * fv), Offset(0f, y), Offset(size.width * scrub, y), stroke, StrokeCap.Round)
                    val at = Offset(size.width * (if (focused) scrub else progress), y)
                    if (fv > 0.01f) drawCircle(Color.White.copy(alpha = 0.6f * fv), knob * 1.6f, at)
                    drawCircle(Color.White, knob, at)
                },
        )
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), Arrangement.SpaceBetween) {
            Text(shownLabel, style = TextStyle(fontSize = 13.sp, color = if (focused) Color.White else Color(0xFFAAAAAA), shadow = shadow))
            Text(totalLabel, style = TextStyle(fontSize = 13.sp, color = Color(0xFFAAAAAA), shadow = shadow))
        }
    }
}

/** The time of day, top right, in the TV's own format. */
@Composable
private fun TvClock(modifier: Modifier) {
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val fmt = DateFormat.getTimeInstance(DateFormat.SHORT)
        while (isActive) { text = fmt.format(Date()); delay(1_000) }
    }
    Text(text, modifier, style = TextStyle(fontSize = 17.sp, color = Color(0xCCFFFFFF), shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f)))
}
