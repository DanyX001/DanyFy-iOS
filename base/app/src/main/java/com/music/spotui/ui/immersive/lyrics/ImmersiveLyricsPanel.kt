/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt at edc1e6f.
 * Modified for DanyFy, 2026-10.
 *
 * Changes: LyricsPanel's list, PanelVoice, the gap dots, the loading skeleton and the
 * scroll lead / stagger, fed by DanyFy's LyricsViewModel. DanyFy's lyrics are mostly
 * line-synced, so a line lights whole (BitChord's line-level path) and the word sweep runs
 * only where a line has words. Particles and the player-controls hand-off are left out for now.
 * A line's backing vocals, romanization and translation (the Classic look's, from the same
 * LyricsViewModel) are smaller, dimmer lines under it; the second singer of a duet sits at the end of the row.
 */
package com.music.spotui.ui.immersive.lyrics

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.rounded.Abc
import androidx.compose.material.icons.rounded.Translate
import com.music.spotui.ui.components.secondaryClick
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danyfy.engine.R
import com.music.spotui.data.entity.LyricLine
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.data.preferences.LyricsRomanizationPref
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.NativeAudio
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.LYRIC_TEXT_INSET
import com.music.spotui.ui.look.INACTIVE_SCALE
import com.music.spotui.ui.look.LYRIC_EASING
import com.music.spotui.ui.look.LYRIC_SETTLE_MS
import com.music.spotui.ui.look.SweptLine
import com.music.spotui.ui.look.SweptLyricLine
import com.music.spotui.ui.look.UNSUNG_ALPHA
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.look.lastPress
import com.music.spotui.ui.look.tapTime
import com.music.spotui.ui.look.toSwept
import com.music.spotui.ui.viewmodel.LyricsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import com.music.spotui.ui.immersive.components.ImmersiveButton
import com.music.spotui.ui.immersive.components.ImmersivePressIndication
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersivePressScale
import com.music.spotui.ui.immersive.glass
import com.music.spotui.ui.components.ShareCard
import com.music.spotui.ui.components.shareLyricLines
import kotlinx.coroutines.launch

private const val PORTRAIT_ACTIVE_LINE_ANCHOR = 0.23f

/**
 * The lyrics of the playing track, inside the player: big tight type, the playing line crisp
 * and everything else falling out of focus the further it is from it. Blur needs API 31+, so
 * alpha carries the same hierarchy on older devices.
 *
 * Scrolling by hand clears the blur and suspends the auto-follow, so you can read ahead; a
 * moment after you stop it snaps back to the song. Tapping a line seeks to it; holding one that Genius explains opens the note,
 * holding any other (or "Share lyrics" in the song options) picks lines to share as text: taps then
 * select instead of seeking, and the follow waits.
 *
 * The list brings its own side gutter and top margin; [contentPadding] is the extra room the
 * list keeps clear of whatever the player draws over it. [controlsTap] is attached to the
 * lyrics list while playback controls can be revealed.
 */
@Composable
fun ImmersiveLyricsPanel(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    /** When true (landscape split beside the left cover and top credits), align flush under credits with compact top spacing. */
    landscapeSplit: Boolean = false,
    controlsTap: Modifier = Modifier,
    controlsInset: Dp = 0.dp,
    portraitPlayer: Boolean = false,
    /** Ultra-lightweight TV mode: drops per-line blur, offscreen fading-edge mask, stagger physics & 60 fps ticks. */
    tvLite: Boolean = false,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val fastTv = tvLite || com.music.spotui.ui.tv.TvCaps.isTvHardware || com.music.spotui.ui.tv.Tv.isRealTv(context)
    val vm: LyricsViewModel = viewModel()
    val song = Graph.currentSongState
    // During a crossfade, the words of the song going out continue until halfway, at its own
    // position, as the title and the cover (SongBlend). Switched at the start, the new song's words
    // ran over the old song still heard for the whole mix (reported, worst with long mixes).
    val blend = com.music.spotui.ui.components.rememberSongBlend()
    val hold = blend?.outgoingWords == true
    val title = song.title.value
    val artist = song.singer.value
    val playing = song.playingState.value
    // currentTrackId is plain data, not Compose state: a skip whose title and artist are the same
    // (or that reports its id after them) would never re-run this. The playing item's uri is state.
    val playingUri = SongPlayer.nowPlaying.value.uri
    // Loaded as the Classic look does: read again when the lyrics extensions changed (they finish
    // starting after the app: the song not found by then stayed so until the panel was reopened).
    val state = com.music.spotui.ui.screens.rememberLyricsState(vm, title, artist, hold)
    com.music.spotui.ui.screens.KeepScreenOnForLyrics(playing && state is LyricsViewModel.State.Loaded)
    val liveKey = "$playingUri|${SongPlayer.currentTrackId}|$title|$artist"
    // A plain holder (not state): the key of the words shown before the mix began.
    val heldKey = androidx.compose.runtime.remember { arrayOf(liveKey) }
    if (!hold) heldKey[0] = liveKey
    val trackKey = if (hold) heldKey[0] else liveKey
    val selecting by vm.selecting.collectAsState()
    val picked by vm.picked.collectAsState()
    // Back and closing the panel end the picking before anything else.
    androidx.activity.compose.BackHandler(enabled = selecting) { vm.stopSelecting() }
    DisposableEffect(vm) { onDispose { vm.stopSelecting() } }

    val horizontalGutter = if (landscapeSplit) 0.dp else Immersive.Gutter
    when (val current = state) {
        is LyricsViewModel.State.Loading -> LyricsSkeleton(
            modifier.padding(contentPadding).padding(horizontal = horizontalGutter),
        )
        is LyricsViewModel.State.NotFound -> Box(
            modifier.padding(contentPadding).padding(horizontal = horizontalGutter),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.immersive_lyrics_none),
                style = Immersive.Headline,
                color = Immersive.TextSecondary,
            )
        }
        is LyricsViewModel.State.Loaded -> {
            // A new track starts the list over: its scroll position and handover state belong to
            // the lines they were made for.
            key(trackKey) {
                val synced = remember(current.lyrics) { current.lyrics.hasSyncedTiming() }
                val wordSynced = remember(current.lyrics) { current.lyrics.lines.any { !it.words.isNullOrEmpty() } }
                val clock = rememberLyricsPlayhead(
                    synced = synced,
                    playing = playing || (hold && LocalPlayer.isFadeOutPlaying()),
                    // Never artificially throttle Hz on TV: smooth 60 fps word-sync with GPU blur/fadingEdges
                    // removed is what actually makes lyrics glide cleanly on low-spec TVs.
                    fps = if (wordSynced) LYRICS_WORD_FPS else LYRICS_LINE_FPS,
                    position = if (hold && blend != null) blend::positionMs else SongPlayer::getCurrentPosition,
                    moving = if (hold) LocalPlayer::isFadeOutPlaying else SongPlayer::positionMoving,
                ).clock
                Box(modifier) {
                    if (fastTv) {
                        LyricsList(
                            current.lyrics, trackKey, clock,
                            Modifier.fillMaxSize().then(if (selecting) Modifier else controlsTap),
                            contentPadding, vm,
                            translations = current.translations.takeIf { current.showTranslation },
                            romanizing = LyricsRomanizationPref.on && current.lyrics.hasRomanization,
                            landscapeSplit = landscapeSplit,
                            portraitPlayer = portraitPlayer,
                            fastTv = true,
                        )
                    } else {
                        // Other lyrics for the same song (the line-timed ones shown first, then the
                        // word-timed ones): each has its own list, opened on the line being sung, and the
                        // new one fades in over the old. Reported: the lines jumped when the words came,
                        // the new list starting at its top for a frame before it found its line.
                        androidx.compose.animation.Crossfade(
                            targetState = current.lyrics, animationSpec = tween(LYRICS_SWAP_MS), label = "lyricsSwap",
                            modifier = Modifier.fillMaxSize(),
                        ) { shown ->
                            val live = shown === current.lyrics
                            // The translation the song options sheet turned on, line for line with the source's.
                            LyricsList(
                                shown, trackKey, clock,
                                Modifier.fillMaxSize().then(if (selecting) Modifier else controlsTap),
                                contentPadding, vm,
                                translations = current.translations.takeIf { live && current.showTranslation },
                                romanizing = LyricsRomanizationPref.on && shown.hasRomanization,
                                landscapeSplit = landscapeSplit,
                                portraitPlayer = portraitPlayer,
                                fastTv = false,
                            )
                        }
                    }
                    // The romanization, when the lyrics have one, then the Classic screen's translation,
                    // with its language setting and its service: the lyrics are only sent when it is
                    // tapped. Not offered for a song already in that language.
                    val target = com.music.spotui.ui.components.readerLanguage()
                    LaunchedEffect(current.lyrics, target) {
                        vm.ensureTranslationAvailability(target)
                    }
                    val canRomanize = current.lyrics.hasRomanization
                    val canTranslate = LyricsViewModel.shouldOfferTranslation(current, target)
                    if (!selecting && (canRomanize || canTranslate)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(
                                    bottom = controlsInset + if (landscapeSplit) 4.dp else 6.dp,
                                    end = if (landscapeSplit) 2.dp else 10.dp,
                                ),
                        ) {
                            if (canRomanize) LyricsToggle(
                                icon = Icons.Rounded.Abc,
                                description = stringResource(R.string.lyrics_romanize),
                                on = LyricsRomanizationPref.on,
                                onClick = { LyricsRomanizationPref.set(context, !LyricsRomanizationPref.on) },
                            )
                            if (canTranslate) LyricsToggle(
                                icon = Icons.Rounded.Translate,
                                description = stringResource(R.string.lyrics_fullscreen_chip_label_translate),
                                on = current.showTranslation,
                                loading = current.translating && current.translationRequested,
                                onClick = { vm.toggleTranslation(target) },
                            )
                        }
                    }
                    if (selecting) ShareBar(
                        canShare = picked != null,
                        onCancel = { vm.stopSelecting() },
                        onShareImage = {
                            val selectedLines = picked?.mapNotNull { current.lyrics.lines.getOrNull(it)?.text?.trim() }
                                ?.filter { it.isNotEmpty() && it != "♪" }
                                .orEmpty()
                            if (selectedLines.isNotEmpty()) {
                                val appContext = context.applicationContext
                                val cover = song.coverUri.value
                                val chooser = context.getString(R.string.action_share_label)
                                vm.stopSelecting()
                                com.danyfy.host.android.DanyFyRuntime.scope.launch {
                                    ShareCard.shareLyricsCard(appContext, title, artist, cover, selectedLines, chooser)
                                }
                            }
                        },
                        onShare = { picked?.let { shareLyricLines(context, current.lyrics, it, title, artist); vm.stopSelecting() } },
                        modifier = Modifier.align(Alignment.BottomCenter)
                            .padding(contentPadding)
                            .padding(horizontal = horizontalGutter)
                            .padding(bottom = controlsInset),
                    )
                }
            }
        }
    }
}

/** A round toggle over the lyrics, lit white while what it shows is on; a spinner while that is fetched. */
@Composable
private fun LyricsToggle(
    icon: ImageVector,
    description: String,
    on: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .immersivePressScale(pressedScale = 0.9f, enabled = !loading)
            .size(36.dp)
            .clip(CircleShape)
            .background(if (on) Color.White else Color.White.copy(alpha = 0.14f))
            .clickable(
                interactionSource = null,
                indication = ImmersivePressIndication,
                enabled = !loading,
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = onClick,
            ),
    ) {
        if (loading) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        } else {
            Icon(
                icon,
                contentDescription = description,
                tint = if (on) Color.Black else Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// ─── Rows ────────────────────────────────────────────────────────────────────────────────

/**
 * One row of the panel: a line of the song, or the break counted out between two of them.
 * [swept] carries the word timings where the source has them.
 */
private class PanelLine(
    val timeMs: Long,
    val text: String,
    val isGap: Boolean,
    /** Where a break ends; unused for a sung line. */
    val untilMs: Long,
    val swept: SweptLine,
    /** The line's place in the source's lines (the translation's), or -1 for a break of the panel's own. */
    val sourceIndex: Int = -1,
    /** Who sings it (1, 2...; 0 together), null when the source does not say. */
    val voice: Int? = null,
    /** The backing vocals sung over the line, and their word timings where the source has them. */
    val background: String? = null,
    val backgroundSwept: SweptLine? = null,
    val romanization: String? = null,
) {
    val isWordSynced: Boolean get() = !isGap && swept.isWordSynced

    /** When the line stops being sung, as far as the source says. */
    val endMs: Long get() = if (isGap) untilMs else swept.endMs
}

private fun isGapText(text: String): Boolean = text.isBlank() || text.trim() == "♪"

/** Breaks shorter than this before the first line are not worth counting out. */
private const val INTRO_GAP_MIN_MS = 3_000L

/** How long a break at the very end is counted over. */
private const val TRAILING_GAP_MS = 5_000L

private fun panelLines(lyrics: Lyrics, synced: Boolean): List<PanelLine> {
    val source = lyrics.lines
    val out = ArrayList<PanelLine>(source.size + 1)
    if (synced) {
        // An intro: the panel counts it out rather than sitting on nothing.
        val firstSung = source.firstOrNull { !isGapText(it.text) }
        if (firstSung != null && firstSung.timeMs >= INTRO_GAP_MIN_MS && source.first().timeMs > 0L) {
            out += PanelLine(0L, "", true, firstSung.timeMs, SweptLine(0L, ""))
        }
    }
    source.forEachIndexed { index, line ->
        val next = source.getOrNull(index + 1)?.timeMs
        if (synced && isGapText(line.text)) {
            out += PanelLine(line.timeMs, "", true, next ?: (line.timeMs + TRAILING_GAP_MS), SweptLine(line.timeMs, ""), index)
        } else {
            val background = line.background?.trim()?.takeIf { it.isNotEmpty() }
            val romanization = line.romanization?.trim()?.takeIf { it.isNotEmpty() && !it.equals(line.text.trim(), ignoreCase = true) }
            out += PanelLine(
                line.timeMs, line.text, false, 0L, line.toSwept(next), index,
                voice = line.voice, background = background,
                backgroundSwept = if (synced && background != null) backgroundSwept(line, next) else null,
                romanization = romanization,
            )
        }
    }
    return out
}

/** The backing vocals of [line] as the sweep draws them, brackets off the words; null when they are not timed. */
private fun backgroundSwept(line: LyricLine, nextLineMs: Long?): SweptLine? {
    val words = line.backgroundWords.orEmpty()
        .map { it.copy(text = it.text.replace("(", "").replace(")", "")) }
        .filter { it.text.isNotBlank() }
    if (words.isEmpty()) return null
    val text = words.joinToString("") { it.text }.trim()
    return LyricLine(words.first().startMs, text, words).toSwept(nextLineMs).takeIf { it.isWordSynced }
}

/**
 * Which end of the row a line sits at in a duet: true the end (the second singer), false the
 * start (the first), null for lines sung together, and for every line when the song is no duet,
 * which then go by their text's direction.
 */
private fun endLane(row: PanelLine, duet: Boolean): Boolean? =
    if (duet && (row.voice == 1 || row.voice == 2)) row.voice == 2 else null

// ─── Constants (BitChord's, at its sizes) ───────────────────────────────────────────────

/** How tall a break stands while it is playing; nothing when it is not. */
private val GAP_ROW_HEIGHT = 40.dp
private val GAP_ROW_SPACING = 16.dp

/** How long other lyrics for the same song take to fade in over the ones shown. */
private const val LYRICS_SWAP_MS = 350

/** During auto-follow the sung line and its immediate neighbors carry the focus. */
private val FOCUS_ALPHA = floatArrayOf(1f, 0.68f, 0.28f, 0.08f, 0f)
private const val BROWSING_ALPHA = 0.8f

/** A line under a finger dips, the way a button does. */
private const val PRESSED_SCALE = 0.96f

/** The break between verses, counted out rather than marked. */
private const val GAP_DOTS = 3
private val GAP_DOT_SIZE = 13.dp
private val GAP_DOT_GAP = 5.dp
private const val GAP_DOT_REST = 0.25f
private const val GAP_REST_SCALE = 0.76f
private const val GAP_RUNNING = -1f

/** How long the panel takes to settle on a new line, and how far ahead it starts. */
private const val SCROLL_LEAD_MIN_MS = 380L
private const val SCROLL_LEAD_MAX_MS = 600L
private val LYRICS_SCROLL_EASING = CubicBezierEasing(0.36f, 0f, 0.24f, 1f)

/**
 * How the rows fan out as the panel moves between lines: each row after the one being
 * scrolled to sets off slightly later than the row before it, up to a few rows back.
 */
private const val STAGGER_STEPS = 3
private const val STAGGER_FRACTION = 0.085f

/** One handover: how far the panel is going, and how long it is taking. */
private class ScrollRun(val delta: Float, val durationMs: Int) {
    /** The last row to arrive does so this long after the panel sets off. */
    val spanMs: Float get() = durationMs * (1f + STAGGER_FRACTION * STAGGER_STEPS)
}

/** The run-up to this row, bounded by the silence and the previous row's start. */
private fun scrollLead(rows: List<PanelLine>, target: Int): Long {
    val previous = rows.getOrNull(target - 1) ?: return SCROLL_LEAD_MIN_MS
    val next = rows[target]
    return (next.timeMs - previous.endMs).coerceIn(SCROLL_LEAD_MIN_MS, SCROLL_LEAD_MAX_MS)
        .coerceAtMost(((next.timeMs - previous.timeMs) / 2).coerceAtLeast(0L))
}

/** The row being sung at [positionMs], or -1 before the first one. */
private fun activeRow(rows: List<PanelLine>, positionMs: Long): Int =
    rows.indexOfLast { it.timeMs <= positionMs }

private fun Lyrics.hasSyncedTiming(): Boolean = synced && lines.any { it.timeMs > 0L }

// ─── The list ────────────────────────────────────────────────────────────────────────────

@Composable
internal fun LyricsList(
    lyrics: Lyrics,
    trackKey: String,
    clock: MutableLongState,
    modifier: Modifier,
    contentPadding: PaddingValues,
    vm: LyricsViewModel,
    /** The lines translated, in the source's order; null while no translation is shown. */
    translations: List<String>? = null,
    /** Shows the lines' romanization under them. */
    romanizing: Boolean = false,
    landscapeSplit: Boolean = false,
    portraitPlayer: Boolean = false,
    fastTv: Boolean = false,
    onSeek: (Long) -> Unit = SongPlayer::jumpToLyric,
) {
    // Lines picked to share (see ImmersiveLyricsPanel): taps select, the follow waits.
    val selecting by vm.selecting.collectAsState()
    val picked by vm.picked.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val isSynced = remember(lyrics) { lyrics.hasSyncedTiming() }
    val rows = remember(lyrics, isSynced) { panelLines(lyrics, isSynced) }
    val duet = remember(lyrics) { lyrics.hasDuet }
    val playing = Graph.currentSongState.playingState.value

    // Genius's notes on the lines: skipped in fastTv mode (not interactive on TV remotes).
    val trackId = SongPlayer.nowPlaying.value.uri.substringAfterLast(':')
    val genTitle = Graph.currentSongState.title.value
    val genArtist = Graph.currentSongState.singer.value
    val genLang = com.music.spotui.ui.components.readerLanguage()
    val meaning = if (fastTv) null else com.music.spotui.data.api.GeniusMeaning.currentFor(trackId)
    LaunchedEffect(trackId, genTitle, genArtist, fastTv) {
        if (!fastTv && meaning == null) com.music.spotui.data.api.GeniusMeaning.prefetch(trackId, genTitle, genArtist, genLang)
    }
    val notes = remember(rows, meaning) {
        meaning?.let { com.music.spotui.ui.components.notesByLine(it, rows.map { r -> r.text }) }.orEmpty()
    }
    var noteOpen by remember(trackKey) { mutableStateOf<Int?>(null) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    noteOpen?.let { n ->
        com.music.spotui.ui.immersive.sheets.ImmersiveMeaningSheet(
            trackId, genTitle, genArtist, n, coverUrl = Graph.currentSongState.coverUri.value,
        ) { noteOpen = null }
    }
    val noteMeasurer = rememberTextMeasurer(cacheSize = 16)

    val activeRow by remember(rows, isSynced, clock) {
        derivedStateOf { if (!isSynced) -1 else activeRow(rows, clock.longValue) }
    }
    val focusLine by remember(rows, isSynced, clock) {
        derivedStateOf {
            val next = activeRow + 1
            if (isSynced && next in rows.indices && clock.longValue >= rows[next].timeMs - scrollLead(rows, next)) next
            else activeRow
        }
    }

    // Opened on the line being sung: a list placed there a frame after it was first drawn showed
    // its top in between.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = focusLine.coerceIn(0, (rows.size - 1).coerceAtLeast(0)))
    val keepScroll = remember(listState) { keepScrollInList(listState) }
    var browsing by remember { mutableStateOf(false) }

    val reduceMotion = rememberReduceMotion() || fastTv
    val underruns by NativeAudio.outputUnderruns.collectAsStateWithLifecycle()
    val blurOk = !fastTv && isSynced && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !reduceMotion &&
        !com.danyfy.power.PerformanceMode.low && !underruns
    val density = LocalDensity.current.density
    val blurEffects = remember(blurOk, density) {
        if (blurOk) List(INACTIVE_BLUR_STEPS + 1) { step ->
            val radius = INACTIVE_LINE_BLUR_DP * density * step / INACTIVE_BLUR_STEPS
            if (step == 0) null else BlurEffect(radius, radius, TileMode.Decal)
        } else null
    }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            // Suspends the panel's own following, and nothing more.
            if (interaction is DragInteraction.Start) browsing = true
        }
    }

    val currentLine by rememberUpdatedState(focusLine)
    val activeOnScreen by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.index == currentLine } }
    }
    // Paused, there is no song to follow back to, so a hand scroll should sit wherever it was
    // left rather than snapping back on these timers.
    LaunchedEffect(browsing, activeOnScreen, listState.isScrollInProgress, playing) {
        if (playing && browsing && activeOnScreen && !listState.isScrollInProgress) {
            delay(600)
            browsing = false
        }
    }
    LaunchedEffect(browsing, listState.isScrollInProgress, playing) {
        if (playing && browsing && !listState.isScrollInProgress) {
            delay(5_000)
            browsing = false
        }
    }

    // The panel's own journey, published so each row can work out how far behind it should be
    // running. Held as a plain value plus a frame clock rather than an animation per row:
    // sixty rows each with their own Animatable is sixty animations to start and stop on every
    // handover.
    var run by remember { mutableStateOf(ScrollRun(0f, LYRIC_SETTLE_MS)) }
    val since = remember { mutableFloatStateOf(0f) }
    var placed by remember { mutableStateOf(isSynced && focusLine >= 0) }
    // A newer line replaces an unfinished automatic scroll. Only a user's browsing gesture
    // should suspend following, not our own animation.
    LaunchedEffect(focusLine, browsing, selecting, reduceMotion) {
        if (isSynced && !browsing && !selecting && focusLine >= 0 && focusLine in rows.indices) {
            snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 }
            since.floatValue = run.spanMs
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
            when {
                !placed -> {
                    listState.scrollToItem(focusLine, scrollOffset = 0)
                    placed = true
                }
                fastTv -> {
                    // Single smooth LazyColumn scroll on TV: avoids per-frame stagger math across every visible line.
                    listState.animateScrollToItem(focusLine, scrollOffset = 0)
                }
                reduceMotion -> {
                    listState.scrollToItem(focusLine, scrollOffset = 0)
                }
                visible?.offset == 0 -> Unit
                // Already on screen, which is the ordinary case of handing over to the next
                // line. Re-read its distance as backing vocals open or close, so the sung
                // line settles at the same anchor even when the rows change height.
                visible != null -> {
                    val duration = (scrollLead(rows, focusLine) + 120L).coerceIn(480L, 740L).toInt()
                    val travel = ScrollRun(visible.offset.toFloat(), duration)
                    since.floatValue = 0f
                    run = travel
                    listState.scroll {
                        var previous = 0f
                        animate(0f, travel.spanMs, animationSpec = tween(travel.spanMs.toInt(), easing = LinearEasing)) { elapsed, _ ->
                            if (previous < 1f) {
                                val progress = LYRICS_SCROLL_EASING.transform((elapsed / duration).coerceIn(0f, 1f))
                                val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusLine }
                                if (target != null) scrollBy(target.offset * ((progress - previous) / (1f - previous)))
                                previous = progress
                            }
                            since.floatValue = elapsed
                        }
                    }
                }
                // Somewhere off screen — after a seek, or a long instrumental scrolled past.
                else -> listState.animateScrollToItem(focusLine, scrollOffset = 0)
            }
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    val horizontalGutter = if (landscapeSplit) 0.dp else Immersive.Gutter
    val type = when {
        !isSynced -> Immersive.Lyric.copy(fontSize = 28.sp, lineHeight = 35.sp)
        landscapeSplit -> Immersive.Lyric
        else -> Immersive.Lyric.copy(fontSize = 38.sp, lineHeight = 45.sp)
    }
    val topFade = if (isSynced && !landscapeSplit) 48.dp else 28.dp
    BoxWithConstraints(modifier) {
        val insetTop = contentPadding.calculateTopPadding()
        val insetBottom = contentPadding.calculateBottomPadding()
        val usableHeight = (maxHeight - insetTop - insetBottom).coerceAtLeast(0.dp)
        val baseAnchor = usableHeight * when {
            landscapeSplit -> 0.32f
            portraitPlayer -> PORTRAIT_ACTIVE_LINE_ANCHOR
            else -> 0.40f
        }
        val anchor = if (isSynced && portraitPlayer && !landscapeSplit) {
            val lineHeight = with(LocalDensity.current) { type.lineHeight.toDp() }
            // Keep the lyric below the top fade in shorter windows and at larger text sizes.
            (baseAnchor - lineHeight).coerceAtLeast(minOf(baseAnchor, topFade))
        } else baseAnchor
        val topExtra = if (isSynced) anchor else if (landscapeSplit) 4.dp else 40.dp - LYRIC_TEXT_INSET
        val bottomExtra = if (isSynced) usableHeight - anchor else 40.dp
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                .nestedScroll(keepScroll)
                .then(
                    if (fastTv) Modifier
                    else Modifier.fadingEdges(
                        top = topFade,
                        bottom = if (isSynced && !landscapeSplit) 80.dp else 28.dp,
                    ),
                ),
            // The row includes its own inset. Keep the text aligned with the panel gutter.
            contentPadding = PaddingValues(
                start = (horizontalGutter + contentPadding.calculateStartPadding(layoutDirection) - LYRIC_TEXT_INSET)
                    .coerceAtLeast(0.dp),
                top = insetTop + topExtra,
                end = (horizontalGutter + contentPadding.calculateEndPadding(layoutDirection) - LYRIC_TEXT_INSET)
                    .coerceAtLeast(0.dp),
                bottom = insetBottom + bottomExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(if (isSynced) (if (landscapeSplit) 8.dp else 16.dp) else 0.dp),
        ) {
            itemsIndexed(
                rows,
                key = { index, row -> "${row.timeMs}:$index:${row.isGap}" },
                contentType = { _, row -> if (row.isGap) "gap" else "line" },
            ) { index, row ->
                PanelRow(
                    index = index,
                    row = row,
                    synced = isSynced,
                    activeRow = activeRow,
                    focusLine = focusLine,
                    run = run,
                    since = since,
                    style = type,
                    // Reading to pick lines flattens the stack the way reading by hand does.
                    browsing = browsing || selecting,
                    blurEffects = blurEffects,
                    reduceMotion = reduceMotion,
                    clock = clock,
                    noteMeasurer = noteMeasurer,
                    translation = translations?.getOrNull(row.sourceIndex)?.trim()?.takeIf { it.isNotEmpty() && !it.equals(row.text.trim(), ignoreCase = true) },
                    romanizing = romanizing,
                    duet = duet,
                    onNote = notes[index]?.let { n -> { noteOpen = n } },
                    // A line Genius explains opens its note; any other starts picking lines to share.
                    onHold = if (selecting) null else notes[index]?.let { n ->
                        {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            noteOpen = n
                        }
                    } ?: row.sourceIndex.takeIf { it >= 0 && !row.isGap }?.let { line ->
                        {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            vm.startSelecting(line)
                        }
                    },
                    selected = picked?.let { row.sourceIndex in it } == true,
                    onPick = if (selecting && !row.isGap && row.sourceIndex >= 0) ({
                        if (!vm.pick(row.sourceIndex)) android.widget.Toast.makeText(context, context.getString(R.string.lyrics_select_max, LyricsViewModel.MAX_SHARED_LINES), android.widget.Toast.LENGTH_SHORT).show()
                    }) else null,
                    onSeek = { timeMs ->
                        if (!selecting) onSeek(timeMs)
                    },
                    fastTv = fastTv,
                )
            }
        }
    }
}

private const val BLUR_SWITCH_MS = 200
private const val INACTIVE_LINE_BLUR_DP = 3f
private const val INACTIVE_BLUR_STEPS = 7

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PanelRow(
    index: Int,
    row: PanelLine,
    synced: Boolean,
    activeRow: Int,
    focusLine: Int,
    run: ScrollRun,
    since: FloatState,
    style: TextStyle,
    browsing: Boolean,
    blurEffects: List<RenderEffect?>?,
    reduceMotion: Boolean,
    clock: MutableLongState,
    noteMeasurer: TextMeasurer,
    /** The line in the reader's language, shown small under it; null when there is none. */
    translation: String?,
    /** The romanization under the line is shown (the row has one to show: see [PanelLine.romanization]). */
    romanizing: Boolean,
    /** The song has two singers: see [endLane]. */
    duet: Boolean,
    /** Opens the Genius note on this line; null when Genius has none. */
    onNote: (() -> Unit)?,
    onHold: (() -> Unit)?,
    /** Picked to be shared: the row sits on a soft pill. */
    selected: Boolean,
    /** Set while lines are being picked: a tap selects this row instead of seeking. */
    onPick: (() -> Unit)?,
    onSeek: (Long) -> Unit,
    fastTv: Boolean = false,
) {
    if (!synced && row.isGap) {
        Spacer(Modifier.height(14.dp))
        return
    }

    // Off the line being sung, not off the line the panel is heading for. Brightness is what
    // says "these are the words right now", so it cannot run ahead of them.
    val offset = index - activeRow.coerceAtLeast(0)
    val isActive = synced && index == activeRow
    val step = abs(offset).coerceAtMost(FOCUS_ALPHA.lastIndex)
    val reachable = !synced || browsing || step < FOCUS_ALPHA.lastIndex
    // Single cached BlurEffect for inactive rows (never animate through 7 different blur radii per frame,
    // which destroys & re-blurs GPU offscreen layers across 10 visible rows on every line handover!).
    val inactiveBlur = blurEffects?.lastOrNull()
    val blurLayer = if (inactiveBlur != null) Modifier.graphicsLayer {
        renderEffect = if (!browsing && reachable && !isActive) inactiveBlur else null
    } else Modifier
    val lineAlpha = animateFloatAsState(
        targetValue = when {
            !synced -> 0.95f
            isActive || selected -> 1f
            // Reading by hand is not following along: the stack flattens to one brightness.
            browsing -> BROWSING_ALPHA
            else -> FOCUS_ALPHA[step]
        },
        animationSpec = tween(LYRIC_SETTLE_MS, easing = LYRIC_EASING),
        label = "lyricAlpha",
    )

    if (row.isGap) {
        GapRow(row, clock, isActive, blurLayer, lineAlpha, onSeek)
        return
    }

    val lane = endLane(row, duet)
    val lineStyle = remember(style, row.text, lane) { voiceStyle(style, row.text, lane) }
    // The stack sits fractionally back and the playing line comes forward to meet you. Rows
    // behind the one being scrolled to are the ones that fan out; the ones it is moving away
    // from arrive together.
    val sung = offset < 0
    val behind = if (run.delta >= 0f) index - focusLine else focusLine - index
    val staggerDelay = if (browsing || reduceMotion) 0f
        else behind.coerceIn(0, STAGGER_STEPS) * STAGGER_FRACTION * run.durationMs
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // Where the finger went down and how wide the row was: a tap plays from the word it hit.
    var pressAt by remember { mutableStateOf(Offset.Zero) }
    var pressWidth by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val scale = animateFloatAsState(
        targetValue = when {
            pressed -> PRESSED_SCALE
            isActive || !synced || row.isWordSynced -> 1f
            else -> INACTIVE_SCALE
        },
        animationSpec = tween(
            durationMillis = if (pressed) 120 else LYRIC_SETTLE_MS,
            easing = LYRIC_EASING,
        ),
        label = "lyricScale",
    )
    val pickedFill = if (selected) {
        animateColorAsState(Color.White.copy(alpha = 0.16f), tween(180), label = "lyricPicked").value
    } else Color.Transparent
    val shape = Modifier
        .fillMaxWidth()
        // Two layers, not one: the blur sits on its own, below the animated scale/alpha/slide.
        // Held together, every step of a handover (all the rows around the line change bright-
        // ness for 400 ms) dirtied the blurred layer as well, and the panel re-ran a GPU blur
        // pass per row, per frame — the 30 fps felt while the list is moving. Split, the blurred
        // layer stays clean and cached while the layer above it fades and slides.
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
            // Anchored to the left edge (the right one for the second singer), so the words don't
            // slide sideways under the highlight.
            transformOrigin = TransformOrigin(if (lane == true) 1f else 0f, 0.5f)
            alpha = lineAlpha.value
            // Held back against the list's own movement: the list has already taken this row
            // part of the way, so giving back what it has not earned yet is what leaves it
            // trailing. Rows with nothing to catch up on never read the clock at all.
            translationY = if (staggerDelay <= 0f) {
                0f
            } else {
                val elapsed = since.floatValue
                run.delta * (
                    LYRICS_SCROLL_EASING.transform((elapsed / run.durationMs).coerceIn(0f, 1f)) -
                        LYRICS_SCROLL_EASING.transform(((elapsed - staggerDelay) / run.durationMs).coerceIn(0f, 1f))
                    )
            }
        }
        .then(blurLayer)
        .clip(RoundedCornerShape(10.dp))
        .background(pickedFill)
        .then(if (onNote != null) Modifier.drawWithCache {
            // Genius explains this line: each row of its words sits on a faint pill, as Genius
            // marks the lines it explains. Drawn behind the words, inside the row, so the sweep
            // and the glow are untouched and the pill dims and blurs with its line.
            val text = measureNoteLine(noteMeasurer, row.text, lineStyle, size.width.toInt(), LYRIC_TEXT_INSET.roundToPx())
            val room = LYRIC_TEXT_INSET.toPx()
            val padH = NOTE_PILL_PAD_H.toPx()
            val inset = NOTE_PILL_INSET.toPx()
            val radius = CornerRadius(NOTE_PILL_RADIUS.toPx())
            val pills = (0 until text.lineCount).mapNotNull { i ->
                val left = text.getLineLeft(i)
                val right = text.getLineRight(i)
                if (right - left < 1f) null
                else Rect(room + left - padH, room + text.getLineTop(i) + inset, room + right + padH, room + text.getLineBottom(i) - inset)
            }
            onDrawBehind {
                pills.forEach { r -> drawRoundRect(NOTE_PILL_COLOR, r.topLeft, r.size, radius) }
            }
        } else Modifier)
        .secondaryClick(onHold.takeIf { reachable })
        .lastPress { at, size -> pressAt = at; pressWidth = size.width }
        .combinedClickable(
            enabled = reachable && (synced || onHold != null || onPick != null), interactionSource = interaction, indication = null,
            onLongClick = onHold,
            onClick = {
                if (onPick != null) onPick()
                else if (synced) {
                    val room = with(density) { LYRIC_TEXT_INSET.roundToPx() }
                    val laid = measureNoteLine(noteMeasurer, row.text, lineStyle, pressWidth, room)
                    onSeek(tapTime(row.swept, laid, pressAt - Offset(room.toFloat(), room.toFloat())))
                }
            },
        )

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(shape) {
            if (onNote == null) {
                PanelVoice(
                    row = row,
                    clock = clock,
                    style = lineStyle,
                    isActive = isActive,
                    sung = sung,
                    synced = synced,
                    room = LYRIC_TEXT_INSET,
                    lane = lane,
                    fastTv = fastTv,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                NoteLayout(
                    text = row.text,
                    style = lineStyle,
                    measurer = noteMeasurer,
                    onNote = onNote.takeIf { reachable },
                ) {
                    PanelVoice(
                        row = row,
                        clock = clock,
                        style = lineStyle,
                        isActive = isActive,
                        sung = sung,
                        synced = synced,
                        room = LYRIC_TEXT_INSET,
                        lane = lane,
                        fastTv = fastTv,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            // Under the words, smaller and dimmer, and they take the row's blur and brightness with
            // them: the backing vocals, then the romanization, then the translation. The romanization
            // in italics and the translation a little apart: one says how the line sounds, the other
            // what it means.
            val romanized = row.romanization.takeIf { romanizing }
            if (row.background != null) {
                val leaving = index != focusLine
                val showBacking by remember(row, synced, isActive, leaving, browsing, clock) {
                    derivedStateOf(structuralEqualityPolicy()) {
                        if (!synced) true
                        else if (!isActive || browsing) false
                        else {
                            val timing = row.backgroundSwept
                            val now = clock.longValue
                            when {
                                timing != null -> now >= timing.words.first().startMs && now < timing.endMs
                                row.isWordSynced -> now < row.endMs
                                else -> !leaving
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    visible = showBacking,
                    enter = fadeIn(tween(320, easing = LYRICS_SCROLL_EASING)) +
                        expandVertically(tween(360, easing = LYRICS_SCROLL_EASING), expandFrom = Alignment.Top) +
                        slideInVertically(tween(360, easing = LYRICS_SCROLL_EASING)) { -it / 3 },
                    exit = fadeOut(tween(260, easing = LYRICS_SCROLL_EASING)) +
                        shrinkVertically(tween(320, easing = LYRICS_SCROLL_EASING), shrinkTowards = Alignment.Top) +
                        slideOutVertically(tween(320, easing = LYRICS_SCROLL_EASING)) { -it / 3 },
                ) {
                    PanelBackground(
                        row = row, clock = clock, style = secondaryStyle(BACKGROUND_STYLE, lane),
                        isActive = isActive, sung = sung, synced = synced, lane = lane, fastTv = fastTv,
                        modifier = Modifier.fillMaxWidth().padding(
                            start = LYRIC_TEXT_INSET,
                            end = LYRIC_TEXT_INSET,
                            bottom = if (romanized != null || translation != null) 4.dp else LYRIC_TEXT_INSET,
                        ),
                    )
                }
            }
            if (romanized != null) {
                Text(
                    text = romanized,
                    style = secondaryStyle(ROMANIZATION_STYLE, lane),
                    color = Immersive.TextSecondary,
                    modifier = Modifier.fillMaxWidth().padding(start = LYRIC_TEXT_INSET, end = LYRIC_TEXT_INSET, bottom = if (translation != null) 10.dp else LYRIC_TEXT_INSET),
                )
            }
            if (translation != null) {
                Text(
                    text = translation,
                    style = secondaryStyle(TRANSLATION_STYLE, lane),
                    color = Immersive.TextSecondary,
                    modifier = Modifier.fillMaxWidth().padding(start = LYRIC_TEXT_INSET, end = LYRIC_TEXT_INSET, bottom = LYRIC_TEXT_INSET),
                )
            }
        }
    }
}

/** Over the foot of the panel while lines are picked: hint + Cancel, then Share as image or text. */
@Composable
private fun ShareBar(
    canShare: Boolean,
    onCancel: () -> Unit,
    onShareImage: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().glass(RoundedCornerShape(26.dp)).padding(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Text(
                text = stringResource(R.string.lyrics_select_hint),
                style = Immersive.Caption,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.cancel),
                style = Immersive.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .immersiveClickable(onClick = onCancel)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ImmersiveButton(
                stringResource(R.string.share_as_image), onShareImage, Modifier.weight(1f),
                icon = Icons.Rounded.Image, enabled = canShare,
            )
            ImmersiveButton(
                stringResource(R.string.lyrics_fullscreen_chip_label_share), onShare, Modifier.weight(1f),
                icon = Icons.Rounded.Share, filled = true, enabled = canShare,
            )
        }
    }
}

/** A translated line: well below the lyric's 30 sp, so the sung words stay the focus. */
private val TRANSLATION_STYLE = Immersive.Lyric.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)

/** A romanized line: a translation's size, in italics as a transliteration is set, so the two never read alike. */
private val ROMANIZATION_STYLE = TRANSLATION_STYLE.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)

/** The backing vocals: a little smaller than a translation, and drawn dimmer still (see [PanelBackground]). */
private val BACKGROUND_STYLE = Immersive.Lyric.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
private const val BACKGROUND_ALPHA = 0.7f

/** [base] set at the end of the row for the second singer of a duet, at its start otherwise. */
private fun secondaryStyle(base: TextStyle, lane: Boolean?): TextStyle =
    if (lane == true) base.copy(textAlign = TextAlign.Right) else base

// ─── Genius notes on the lines ───────────────────────────────────────────────────────────

private val NOTE_PILL_COLOR = Color.White.copy(alpha = 0.09f)
private val NOTE_PILL_PAD_H = 7.dp
private val NOTE_PILL_INSET = 3.dp
private val NOTE_PILL_RADIUS = 12.dp
/** The quote mark after an explained line, and the gap before it. */
private val NOTE_MARK_SIZE = 22.dp
private val NOTE_MARK_GAP = 6.dp
/** What the finger has to hit to open the note: larger than the mark it shows. */
private val NOTE_MARK_TOUCH = 40.dp

/**
 * The line's words laid out as the row lays them out: the row's width less the glow room on
 * each side, left to right. The measurer keeps the result, so the pills and the mark share it.
 */
private fun measureNoteLine(measurer: TextMeasurer, text: String, style: TextStyle, rowWidth: Int, room: Int): TextLayoutResult =
    measurer.measure(
        text = text,
        style = style,
        constraints = Constraints(maxWidth = (rowWidth - room * 2).coerceAtLeast(0)),
        layoutDirection = LayoutDirection.Ltr,
    )

/**
 * A lyric row, and when Genius explains it ([onNote] set) the small quote mark that opens the
 * note: just after the last word, centred on that row of text (before it for right-to-left
 * lines). When the last row of words runs too close to the edge for it, the mark goes on a row of
 * its own under the words rather than over them, so nothing the singing lights is ever covered.
 */
@Composable
private fun NoteLayout(
    text: String,
    style: TextStyle,
    measurer: TextMeasurer,
    onNote: (() -> Unit)?,
    modifier: Modifier = Modifier,
    voice: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            voice()
            if (onNote != null) NoteMark(onNote)
        },
    ) { measurables, constraints ->
        val line = measurables[0].measure(constraints)
        val markMeasurable = measurables.getOrNull(1)
        if (markMeasurable == null) {
            return@Layout layout(line.width, line.height) { line.place(0, 0) }
        }
        val mark = markMeasurable.measure(Constraints())
        val room = LYRIC_TEXT_INSET.roundToPx()
        val laid = measureNoteLine(measurer, text, style, line.width, room)
        val last = (laid.lineCount - 1).coerceAtLeast(0)
        val radius = NOTE_MARK_SIZE.toPx() / 2f
        val lead = NOTE_PILL_PAD_H.toPx() + NOTE_MARK_GAP.toPx() + radius
        val rtl = isRtl(text)
        val inlineX = if (rtl) room + laid.getLineLeft(last) - lead else room + laid.getLineRight(last) + lead
        val fits = if (rtl) inlineX - radius >= 0f else inlineX + radius <= line.width
        val centerX: Float
        val centerY: Float
        val height: Int
        if (fits) {
            centerX = inlineX
            centerY = room + (laid.getLineTop(last) + laid.getLineBottom(last)) / 2f
            height = line.height
        } else {
            centerX = if (rtl) line.width - room - radius else room + radius
            centerY = room + laid.size.height + NOTE_MARK_GAP.toPx() + radius
            height = maxOf(line.height, (centerY + radius + room / 2f).toInt())
        }
        layout(line.width, height) {
            line.place(0, 0)
            mark.place((centerX - mark.width / 2f).toInt(), (centerY - mark.height / 2f).toInt())
        }
    }
}

/** The quote mark itself: a small frosted disc, with a finger-sized target around it. */
@Composable
private fun NoteMark(onOpen: () -> Unit) {
    val label = stringResource(R.string.immersive_genius_note_open)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(NOTE_MARK_TOUCH)
            .clip(CircleShape)
            .immersiveClickable(onClick = onOpen, pressedScale = 0.85f)
            .semantics { contentDescription = label },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(NOTE_MARK_SIZE)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.16f)),
        ) {
            Icon(
                Icons.Rounded.FormatQuote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

private fun isRtl(text: String): Boolean {
    var rtl = 0
    var ltr = 0
    for (ch in text) {
        if (ch.code in 0xFB1D..0xFB4F) return true
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtl++
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltr++
        }
    }
    return rtl > ltr
}

/**
 * The style with an absolute alignment taken from the line's own text direction, or from its
 * duet [endLane] (true the right edge, false the left) when the song has two singers.
 */
private fun voiceStyle(base: TextStyle, text: String, endLane: Boolean? = null): TextStyle {
    val rtl = isRtl(text)
    return base.copy(
        textAlign = if (endLane ?: rtl) TextAlign.Right else TextAlign.Left,
        textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr,
    )
}

/**
 * One voice of a row: the whole line lit at once, or swept word by word where the source has
 * word timings.
 */
@Composable
private fun PanelVoice(
    row: PanelLine,
    clock: MutableLongState,
    style: TextStyle,
    isActive: Boolean,
    /** Whether the panel has already left this line behind. */
    sung: Boolean,
    /** Whether the source stamps its lines at all. */
    synced: Boolean,
    room: Dp,
    /** The duet side: see [endLane]. */
    lane: Boolean?,
    fastTv: Boolean = false,
    modifier: Modifier = Modifier,
) {
    // Zero per-row composition-phase color/alpha animations on line handovers: the row's outer
    // graphicsLayer already drives smooth 60/120 fps fade & scale on the RenderThread.
    // On phone, keep both the glowing feathered karaoke sweep (feather = isActive) and the word wave
    // ripple (ripple = true). On TV, fastTv disables both for pure 2-call hardware clipRect sweeping.
    val col = if (isActive || !synced) Color.White else Immersive.TextSecondary.copy(alpha = 0.85f)
    if (row.isWordSynced && synced) {
        SweptLyricLine(
            line = row.swept,
            clock = clock,
            style = style,
            dimAlpha = if (sung) 1f else UNSUNG_ALPHA,
            modifier = modifier,
            textInset = room,
            feather = !fastTv && isActive,
            ripple = !fastTv,
            color = col,
            alignEnd = lane == true,
            laneLocked = lane != null,
        )
    } else {
        val alpha = if (!synced || sung || isActive) 1f else UNSUNG_ALPHA
        Text(
            text = row.text,
            style = style,
            color = col.copy(alpha = alpha),
            modifier = modifier.padding(room),
        )
    }
}

/**
 * The backing vocals under a line: swept word by word where the source times them, else lit
 * whole with their line. Smaller than the words and drawn at [BACKGROUND_ALPHA] of them.
 */
@Composable
private fun PanelBackground(
    row: PanelLine,
    clock: MutableLongState,
    style: TextStyle,
    isActive: Boolean,
    sung: Boolean,
    synced: Boolean,
    lane: Boolean?,
    fastTv: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val color = if (isActive || !synced) Color.White else Immersive.TextSecondary.copy(alpha = 0.85f)
    val dimmer = modifier.graphicsLayer { alpha = BACKGROUND_ALPHA }
    val swept = row.backgroundSwept
    if (swept != null && synced) {
        SweptLyricLine(
            line = swept, clock = clock, style = style, dimAlpha = if (sung) 1f else UNSUNG_ALPHA, modifier = dimmer,
            feather = !fastTv && isActive, ripple = !fastTv, color = color, alignEnd = lane == true, laneLocked = lane != null,
        )
    } else {
        val lit = if (!synced || sung || isActive) 1f else UNSUNG_ALPHA
        Text(text = row.background.orEmpty(), style = style, color = color.copy(alpha = lit), modifier = dimmer)
    }
}

/**
 * A break counts itself out rather than being marked: three dots lighting in turn across the
 * interlude, so a long one reads as time running down. The row itself opens and closes with
 * the break, so the list carries no dead space through the verses either side of it.
 */
@Composable
private fun GapRow(
    row: PanelLine,
    clock: MutableLongState,
    isActive: Boolean,
    blurLayer: Modifier,
    lineAlpha: State<Float>,
    onSeek: (Long) -> Unit,
) {
    val until = row.untilMs
    // How far through the break the song is, held at 0 before it and 1 after: the dots read
    // the clock only while it is running, so a break that is not playing never redraws.
    val gapFill = remember(row, until, clock) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = clock.longValue
            when {
                now <= row.timeMs -> 0f
                now >= until -> 1f
                else -> GAP_RUNNING
            }
        }
    }
    val swell by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = tween(durationMillis = if (isActive) 400 else 350, easing = LYRIC_EASING),
        label = "gapSwell",
    )
    val instrumental = stringResource(R.string.immersive_lyrics_instrumental)
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .height((GAP_ROW_HEIGHT + GAP_ROW_SPACING) * swell)
            .clipToBounds(),
    ) {
        Box(
            modifier = blurLayer
                // Its own layer, outside the clip and the grow below: the dots blur at the full
                // radius and the blur bleeds past the rounded rect, as a sung line's does.
                .clip(RoundedCornerShape(10.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    onSeek(row.timeMs)
                }
                // Matches the inset every sung line carries, so the rhythm of the list doesn't
                // break at a break.
                .padding(LYRIC_TEXT_INSET)
                .size(width = GAP_DOT_SIZE * 3 + GAP_DOT_GAP * 2, height = GAP_DOT_SIZE)
                .graphicsLayer {
                    val grow = GAP_REST_SCALE + (1f - GAP_REST_SCALE) * swell
                    scaleX = grow
                    scaleY = grow
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    alpha = lineAlpha.value * swell
                }
                .drawBehind {
                    val span = (until - row.timeMs).coerceAtLeast(1L)
                    val through = gapFill.value.takeUnless { it == GAP_RUNNING }
                        ?: ((clock.longValue - row.timeMs).toFloat() / span).coerceIn(0f, 1f)
                    val radius = GAP_DOT_SIZE.toPx() / 2f
                    val stride = (GAP_DOT_SIZE + GAP_DOT_GAP).toPx()
                    repeat(GAP_DOTS) { dot ->
                        // Each dot owns its share of the break and fills across it.
                        val lit = (through * GAP_DOTS - dot).coerceIn(0f, 1f)
                        drawCircle(
                            color = Color.White.copy(alpha = GAP_DOT_REST + (1f - GAP_DOT_REST) * lit),
                            radius = radius,
                            center = Offset(radius + dot * stride, size.height / 2f),
                        )
                    }
                }
                .semantics { contentDescription = instrumental },
        )
    }
}

// ─── Loading skeleton ────────────────────────────────────────────────────────────────────

/**
 * The shape of the page the lyrics are going to fill: one entry per line of the song, and one
 * number per row that line wraps to. Text is blocks with ragged bottoms.
 */
private val SKELETON_BLOCKS = listOf(
    floatArrayOf(0.97f, 0.54f),
    floatArrayOf(0.92f, 0.99f, 0.41f),
    floatArrayOf(0.68f),
    floatArrayOf(0.95f, 0.73f),
    floatArrayOf(0.89f, 0.96f, 0.37f),
)
private val SKELETON_BAR = 26.dp
private val SKELETON_LEADING = 15.dp
private val SKELETON_BLOCK_GAP = 35.dp
private const val SKELETON_PERIOD_MS = 1_400

private val LYRICS_SKELETON_COLORS = listOf(
    Color.White.copy(alpha = 0.10f),
    Color.White.copy(alpha = 0.26f),
    Color.White.copy(alpha = 0.10f),
)

@Composable
private fun LyricsSkeleton(modifier: Modifier = Modifier) {
    // Under "reduce motion" the band stays off the bars: flat placeholders, nothing endless running.
    val sweep = if (rememberReduceMotion()) null else rememberInfiniteTransition(label = "lyricsSkeleton").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(SKELETON_PERIOD_MS, easing = LinearEasing)),
        label = "sweep",
    )
    BoxWithConstraints(modifier.padding(top = 40.dp)) {
        // Every bar sweeps against the width of the column rather than its own, so one band
        // crosses the whole page.
        val column = maxWidth
        Column(verticalArrangement = Arrangement.spacedBy(SKELETON_BLOCK_GAP)) {
            SKELETON_BLOCKS.forEach { rows ->
                Column(verticalArrangement = Arrangement.spacedBy(SKELETON_LEADING)) {
                    rows.forEach { fraction ->
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .height(SKELETON_BAR)
                                .clip(RoundedCornerShape(4.dp))
                                // Cache the clamped gradient once per width and shift via canvas
                                // translate per frame: zero Brush/shader allocations per frame.
                                .drawWithCache {
                                    val full = column.toPx()
                                    val band = full * 0.45f
                                    val travel = full + band * 2f
                                    val brush = Brush.horizontalGradient(
                                        colors = LYRICS_SKELETON_COLORS,
                                        startX = 0f,
                                        endX = band,
                                    )
                                    onDrawBehind {
                                        val startX = -band + (sweep?.value ?: 0f) * travel
                                        translate(left = startX) {
                                            drawRect(
                                                brush = brush,
                                                topLeft = androidx.compose.ui.geometry.Offset(-startX, 0f),
                                                size = size,
                                            )
                                        }
                                    }
                                },
                        )
                    }
                }
            }
        }
    }
}
