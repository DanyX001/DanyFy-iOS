/*
 * Adapted from Apple Music TV (https://github.com/JObersi10/apple-music-tv), GPL-3.0,
 * android/app/src/main/java/com/applemusicktv/ui/components/TopNavBar.kt, AlbumCard.kt,
 * SpotlightCards.kt (GradientCard) and Skeleton.kt at 7e5c594.
 * Modified for DanyFy, 2026-12.
 *
 * Changes: Immersive frosted-glass TV navigation bar matching Spotify TV's horizontal layout
 * (left live Now Playing pill with animated equalizer, center Home / Search / Your Library,
 * right Extensions pill, Settings gear and Profile avatar), 4x2 quick-access tiles, tilted-art
 * colorful Browse cards, and filter chips — built cleanly on Compose foundation for weak TVs.
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Mood
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Nightlife
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.danyfy.engine.R
import com.music.spotui.ui.components.ProfileAvatar
import kotlinx.coroutines.delay

internal val TvDeepBg = Color(0xFF0A0B0F)
internal val TvBg = Color(0xFF0A0B0F)
internal val TvAccent = Color(0xFFFF2D78)
internal val TvTitle = Color(0xFFF5F5F8)
internal val TvSubtle = Color(0xFFA0A2AC)

private val TvShape0 = RoundedCornerShape(0.dp)
private val TvShape6 = RoundedCornerShape(6.dp)
private val TvShape8 = RoundedCornerShape(8.dp)
private val TvShape10 = RoundedCornerShape(10.dp)
private val TvShape12 = RoundedCornerShape(12.dp)
private val TvShape14 = RoundedCornerShape(14.dp)
private val TvShape50 = RoundedCornerShape(50)
private val TvCoverPlaceholderFill = SolidColor(Color(0xFF1C1D24))

/** Primary TV destinations. */
internal enum class TvTab {
    Home,
    Search,
    Library,
    Extensions,
    Settings,
    Profiles,
    SignIn,
    NowPlaying,
}

/** Snapshot displayed in the top-left Now Playing pill on TV screens. */
internal data class TvNowPlayingSummary(
    val title: String = "",
    val artist: String = "",
    val coverUrl: String = "",
    val playing: Boolean = false,
)

/**
 * How a focused card looks: silky-smooth 60 fps scale lift and crisp 2.5 dp white border,
 * with all animated state reads strictly deferred to GraphicsLayer & Draw phases so D-pad
 * navigation causes ZERO recompositions on low-spec Android TVs.
 */
@Composable
internal fun Modifier.tvFocusLook(
    focused: Boolean,
    shape: RoundedCornerShape,
    corner: Dp,
    focusedScale: Float = 1.05f,
): Modifier {
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "cardFocus")
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || com.danyfy.power.PerformanceMode.low
    return this
        .graphicsLayer {
            val v = f.value
            val s = 1f + (focusedScale - 1f) * v
            scaleX = s
            scaleY = s
        }
        .then(
            if (fastTv) Modifier
            else Modifier.drawBehind {
                val v = f.value
                if (v <= 0.01f) return@drawBehind
                val glow = 14.dp.toPx()
                for (i in 1..2) {
                    val g = glow * i / 2f
                    drawRoundRect(
                        Color.White.copy(alpha = 0.06f * v * (3 - i) / 2f),
                        topLeft = Offset(-g, -g),
                        size = Size(size.width + 2 * g, size.height + 2 * g),
                        cornerRadius = CornerRadius(corner.toPx() + g),
                    )
                }
            },
        )
        .drawWithContent {
            drawContent()
            val v = f.value
            if (v > 0.01f) {
                val sw = TvFocusBorder.toPx()
                val half = sw / 2f
                val r = (corner.toPx() - half).coerceAtLeast(0f)
                drawRoundRect(
                    color = Color.White.copy(alpha = v),
                    topLeft = Offset(half, half),
                    size = Size((size.width - sw).coerceAtLeast(0f), (size.height - sw).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = sw),
                )
            }
        }
}

/** A focusable card with Immersive glow and white focus ring. */
@Composable
internal fun Modifier.tvCard(
    shape: RoundedCornerShape,
    corner: Dp,
    focusedScale: Float = 1.05f,
    onFocus: (Boolean) -> Unit = {},
    onClick: () -> Unit,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    return this
        .tvFocusLook(focused, shape, corner, focusedScale)
        .clip(shape)
        .onFocusChanged { focused = it.isFocused || it.hasFocus; onFocus(focused) }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
}

/** A focusable round or pill control with draw-deferred smooth 60 fps scale & fill (zero recompositions). */
@Composable
internal fun Modifier.tvPill(
    shape: RoundedCornerShape = TvShape50,
    base: Color = Color.Transparent,
    focusedFill: Color = Color(0x33FFFFFF),
    focusedScale: Float = 1.08f,
    onClick: () -> Unit,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "pillScale")
    return this
        .graphicsLayer {
            val s = 1f + (focusedScale - 1f) * f.value
            scaleX = s
            scaleY = s
        }
        .clip(shape)
        .drawBehind {
            val col = lerp(base, focusedFill, f.value)
            if (col.alpha > 0f) drawRect(col)
        }
        .onFocusChanged { focused = it.isFocused }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
}

/**
 * Spotify TV-inspired horizontal Immersive Top Bar:
 * - Left: Frosted-glass live Now Playing mini-pill (cover + track + artist + equalizer bars) -> opens Now Playing
 * - Center: Home, Search, Your Library (icon + label with frosted glass active/focus pills)
 * - Right: Extensions glass/accent pill, Settings gear button, Profile Avatar circle (+ Phone exit pill in preview)
 */
@Composable
internal fun TvTopBar(
    selected: TvTab,
    nowPlaying: TvNowPlayingSummary,
    profileName: String?,
    profileImage: String?,
    onSelect: (TvTab) -> Unit,
    modifier: Modifier = Modifier,
    onExitPreview: (() -> Unit)? = null,
) {
    var barFocused by remember { mutableStateOf(false) }
    val alpha by animateFloatAsState(
        if (selected == TvTab.NowPlaying && !barFocused && onExitPreview == null) 0f else 1f,
        tween(450),
        label = "barAlpha",
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(TvBarHeight)
            .onFocusChanged { barFocused = it.hasFocus }
            .graphicsLayer { this.alpha = alpha }
            .background(
                Brush.verticalGradient(
                    0f to Color(0x9908090D),
                    0.75f to Color(0x4408090D),
                    1f to Color.Transparent,
                ),
            ),
    ) {
        val compact = maxWidth < 880.dp
        val edgePad = if (compact) 18.dp else TvSpace.start

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = edgePad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Left: Live Now Playing mini-pill (clicking opens fullscreen Immersive Now Playing).
            TvNowPlayingMiniPill(
                summary = nowPlaying,
                selected = selected == TvTab.NowPlaying,
                compact = compact,
                onClick = { onSelect(TvTab.NowPlaying) },
            )

            // Center: Home | Search | Your Library
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp),
            ) {
                TvTopNavItem(
                    icon = if (selected == TvTab.Home) Icons.Filled.Home else Icons.Outlined.Home,
                    label = stringResource(R.string.tv_nav_home),
                    selected = selected == TvTab.Home,
                    compact = compact,
                    onClick = { onSelect(TvTab.Home) },
                )
                TvTopNavItem(
                    icon = Icons.Rounded.Search,
                    label = stringResource(R.string.tv_nav_search),
                    selected = selected == TvTab.Search,
                    compact = compact,
                    onClick = { onSelect(TvTab.Search) },
                )
                TvTopNavItem(
                    icon = Icons.Rounded.LibraryMusic,
                    label = stringResource(R.string.tv_nav_library),
                    selected = selected == TvTab.Library,
                    compact = compact,
                    onClick = { onSelect(TvTab.Library) },
                )
            }

            // Right: Settings gear + Profile avatar (+ Preview Exit). Extensions live inside Settings only.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
            ) {
                TvTopCircleIcon(
                    icon = if (selected == TvTab.Settings || selected == TvTab.Extensions) Icons.Filled.Settings else Icons.Outlined.Settings,
                    contentDescription = stringResource(R.string.tv_nav_settings),
                    selected = selected == TvTab.Settings || selected == TvTab.Extensions,
                    size = if (compact) 36.dp else 40.dp,
                    onClick = { onSelect(TvTab.Settings) },
                )
                TvTopProfileButton(
                    name = profileName,
                    imageUrl = profileImage,
                    selected = selected == TvTab.Profiles,
                    size = if (compact) 36.dp else 40.dp,
                    onClick = { onSelect(TvTab.Profiles) },
                )
                if (onExitPreview != null) {
                    TvPreviewExitPill(compact = compact, onClick = onExitPreview)
                }
            }
        }
    }
}

@Composable
private fun TvNowPlayingMiniPill(
    summary: TvNowPlayingSummary,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "npPillFocus")
    val baseBg = if (selected) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.08f)
    val focusBg = Color.White.copy(alpha = 0.22f)
    val hasTrack = summary.title.isNotBlank()
    Row(
        modifier = Modifier
            .widthIn(min = if (compact) 168.dp else 210.dp, max = if (compact) 210.dp else 264.dp)
            .height(if (compact) 42.dp else 46.dp)
            .graphicsLayer { val s = 1f + 0.04f * f.value; scaleX = s; scaleY = s }
            .clip(TvShape10)
            .drawBehind { drawRect(lerp(baseBg, focusBg, f.value)) }
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else if (selected) Color.White.copy(alpha = 0.4f) else TvGlassBorder,
                shape = TvShape10,
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TvCover(
            url = summary.coverUrl,
            modifier = Modifier.size(if (compact) 32.dp else 36.dp),
            shape = TvShape6,
            seed = summary.title.ifBlank { "DanyFy" },
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = if (hasTrack) summary.title else stringResource(R.string.tv_now_playing_idle),
                color = Color.White,
                fontSize = if (compact) 12.sp else 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (hasTrack) summary.artist else stringResource(R.string.tv_now_playing_hint),
                color = Color.White.copy(alpha = 0.68f),
                fontSize = if (compact) 10.sp else 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasTrack) {
            if (summary.playing) {
                TvEqualizerBars(modifier = Modifier.padding(end = 6.dp))
            } else {
                Icon(
                    Icons.Rounded.Pause,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.padding(end = 4.dp).size(15.dp),
                )
            }
        }
    }
}

/** Three crisp emerald equalizer bars; draw-only Canvas (or static on weak TVs) so TvTopBar never re-layouts at 60 fps. */
@Composable
private fun TvEqualizerBars(modifier: Modifier = Modifier) {
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || com.danyfy.power.PerformanceMode.low
    if (fastTv) {
        androidx.compose.foundation.Canvas(modifier.size(width = 12.dp, height = 14.dp).graphicsLayer()) {
            val bw = 2.5.dp.toPx()
            val gap = 2.dp.toPx()
            val radius = CornerRadius(1.5.dp.toPx())
            val levels = floatArrayOf(0.55f, 0.95f, 0.72f)
            levels.forEachIndexed { idx, lvl ->
                val h = size.height * lvl
                drawRoundRect(TvEqGreen, topLeft = Offset(idx * (bw + gap), size.height - h), size = Size(bw, h), cornerRadius = radius)
            }
        }
        return
    }
    val t = rememberInfiniteTransition(label = "tvEq")
    val b1 = t.animateFloat(0.28f, 0.95f, infiniteRepeatable(tween(460, easing = LinearEasing), RepeatMode.Reverse), label = "b1")
    val b2 = t.animateFloat(0.95f, 0.35f, infiniteRepeatable(tween(380, easing = LinearEasing), RepeatMode.Reverse), label = "b2")
    val b3 = t.animateFloat(0.40f, 0.88f, infiniteRepeatable(tween(520, easing = LinearEasing), RepeatMode.Reverse), label = "b3")
    androidx.compose.foundation.Canvas(modifier.size(width = 12.dp, height = 14.dp).graphicsLayer()) {
        val bw = 2.5.dp.toPx()
        val gap = 2.dp.toPx()
        val radius = CornerRadius(1.5.dp.toPx())
        val levels = floatArrayOf(b1.value, b2.value, b3.value)
        levels.forEachIndexed { idx, lvl ->
            val h = size.height * lvl
            drawRoundRect(TvEqGreen, topLeft = Offset(idx * (bw + gap), size.height - h), size = Size(bw, h), cornerRadius = radius)
        }
    }
}

@Composable
private fun TvTopNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "navItemFocus")
    val baseBg = if (selected) Color.White.copy(alpha = 0.14f) else Color.Transparent
    val fg = when {
        focused -> TvInverseOnSurface
        selected -> Color.White
        else -> Color.White.copy(alpha = 0.72f)
    }
    Row(
        modifier = Modifier
            .graphicsLayer { val s = 1f + 0.05f * f.value; scaleX = s; scaleY = s }
            .clip(TvShape50)
            .drawBehind {
                val col = lerp(baseBg, TvOnSurface, f.value)
                if (col.alpha > 0f) drawRect(col)
            }
            .border(
                width = if (selected && !focused) 1.dp else 0.dp,
                color = if (selected && !focused) Color.White.copy(alpha = 0.16f) else Color.Transparent,
                shape = TvShape50,
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = if (compact) 11.dp else 16.dp, vertical = if (compact) 7.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(if (compact) 18.dp else 20.dp))
        Text(
            text = label,
            color = fg,
            fontSize = if (compact) 13.sp else 15.sp,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun TvTopCircleIcon(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    size: Dp,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "circleNav")
    val baseBg = if (selected) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.08f)
    val fg = if (focused) TvInverseOnSurface else Color.White
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer { val s = 1f + 0.09f * f.value; scaleX = s; scaleY = s }
            .clip(CircleShape)
            .drawBehind { drawRect(lerp(baseBg, Color.White, f.value)) }
            .border(1.dp, if (focused) Color.White else if (selected) Color.White.copy(alpha = 0.35f) else TvGlassBorder, CircleShape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = fg, modifier = Modifier.size(size * 0.54f))
    }
}

@Composable
private fun TvTopProfileButton(
    name: String?,
    imageUrl: String?,
    selected: Boolean,
    size: Dp,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "profileNav")
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer { val s = 1f + 0.10f * f.value; scaleX = s; scaleY = s }
            .clip(CircleShape)
            .border(
                width = if (focused || selected) 2.5.dp else 1.dp,
                color = if (focused || selected) Color.White else Color.White.copy(alpha = 0.25f),
                shape = CircleShape,
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        ProfileAvatar(url = imageUrl, name = name, size = size)
    }
}

@Composable
private fun TvPreviewExitPill(compact: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .tvPill(
                shape = shape,
                base = Color(0xCC221824),
                focusedFill = TvOnSurface,
                focusedScale = 1.06f,
                onClick = onClick,
            )
            .border(1.dp, if (focused) Color.White else TvAccent.copy(alpha = 0.6f), shape)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 7.dp else 8.dp),
    ) {
        Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = if (focused) TvInverseOnSurface else TvAccent, modifier = Modifier.size(15.dp))
        Text(
            stringResource(R.string.tv_exit_preview),
            color = if (focused) TvInverseOnSurface else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * Compact horizontal quick-access tile for Home's 4x2 grid (Photo 1): square cover art on the left
 * and bold title on the right inside a frosted Immersive glass card with crisp white focus ring.
 */
@Composable
internal fun TvQuickTile(
    title: String,
    coverUrl: String,
    modifier: Modifier = Modifier,
    isLiked: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "quickTile")
    val baseFill = Color(0xFF191B23)
    val focusFill = Color(0xFF343846)
    Row(
        modifier = modifier
            .height(60.dp)
            .graphicsLayer { val s = 1f + 0.03f * f.value; scaleX = s; scaleY = s }
            .clip(TvShape10)
            .drawBehind { drawRect(lerp(baseFill, focusFill, f.value)) }
            .drawWithContent {
                drawContent()
                val v = f.value
                val sw = (1f + 1.5f * v).dp.toPx()
                val half = sw / 2f
                val r = (10.dp.toPx() - half).coerceAtLeast(0f)
                drawRoundRect(
                    color = lerp(TvGlassBorder, Color.White, v),
                    topLeft = Offset(half, half),
                    size = Size((size.width - sw).coerceAtLeast(0f), (size.height - sw).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = sw),
                )
            }
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isLiked && coverUrl.isBlank()) {
            Box(
                Modifier
                    .size(60.dp)
                    .background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
            }
        } else {
            TvCover(coverUrl, Modifier.size(60.dp), TvShape0, seed = title)
        }
        Text(
            text = title,
            style = TvType.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
    }
}

/**
 * Filter pill chip used on Library ("All", "Playlists", "Artists", "Albums")
 * matching Photo 3: solid white with dark text when selected, dark frosted glass otherwise.
 */
@Composable
internal fun TvFilterChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "chipFocus")
    val baseBg = if (selected) Color.White else Color.White.copy(alpha = 0.11f)
    val focusBg = if (selected) Color.White else Color.White.copy(alpha = 0.24f)
    val fg = if (selected) Color(0xFF0E0F13) else Color.White
    Box(
        modifier = modifier
            .graphicsLayer { val s = 1f + 0.05f * f.value; scaleX = s; scaleY = s }
            .clip(TvShape50)
            .drawBehind { drawRect(lerp(baseBg, focusBg, f.value)) }
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else if (selected) Color.White else TvGlassBorder,
                shape = TvShape50,
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 14.sp,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * Colorful tilted-artwork category card for Search's "Browse all" grid (Photo 2) with Immersive glass
 * highlights and crisp white focus ring.
 */
@Composable
internal fun TvBrowseCategoryCard(
    title: String,
    color: Color,
    imageUrl: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .aspectRatio(1.78f)
            .tvFocusLook(focused, TvShape12, 12.dp, focusedScale = 1.04f)
            .clip(TvShape12)
            .background(color)
            .border(1.dp, Color.White.copy(alpha = 0.14f), TvShape12)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
    ) {
        // Subtle Immersive top-left glossy glass gradient over the category hue.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        0f to Color.White.copy(alpha = 0.18f),
                        0.45f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.28f),
                    ),
                ),
        )
        // Tilted square artwork card peeking from the bottom-right corner (Photo 2 iconic look!).
        val artShape = RoundedCornerShape(8.dp)
        val fastTv = TvCaps.isTvHardware || TvCaps.isWeak
        if (imageUrl.isNotBlank()) {
            TvCover(
                url = imageUrl,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 14.dp, y = 12.dp)
                    .size(84.dp)
                    .rotate(24f)
                    .then(if (fastTv) Modifier else Modifier.shadow(10.dp, artShape)),
                shape = artShape,
                seed = title,
            )
        } else {
            val catIcon = when {
                title.contains("New", ignoreCase = true) -> Icons.Rounded.NewReleases
                title.contains("Pop", ignoreCase = true) -> Icons.Rounded.Headphones
                title.contains("Hip", ignoreCase = true) -> Icons.Rounded.GraphicEq
                title.contains("Rock", ignoreCase = true) -> Icons.Rounded.Bolt
                title.contains("Latin", ignoreCase = true) -> Icons.Rounded.Public
                title.contains("Chart", ignoreCase = true) -> Icons.Rounded.TrendingUp
                title.contains("Dance", ignoreCase = true) || title.contains("Electronic", ignoreCase = true) -> Icons.Rounded.Nightlife
                title.contains("Mood", ignoreCase = true) -> Icons.Rounded.Mood
                title.contains("Indie", ignoreCase = true) -> Icons.Rounded.Album
                title.contains("Workout", ignoreCase = true) -> Icons.Rounded.FitnessCenter
                else -> Icons.Default.MusicNote
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 12.dp, y = 10.dp)
                    .size(82.dp)
                    .rotate(22f)
                    .clip(artShape)
                    .background(Color.Black.copy(alpha = 0.24f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(catIcon, contentDescription = null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(34.dp))
            }
        }
        Text(
            text = title,
            style = TvType.titleLarge.copy(fontWeight = FontWeight.Bold, shadow = TvType.overImage),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth(0.68f)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

/**
 * Square or circular cover with title and subtitle underneath (Home shelves & Your Library grid).
 * Crisp white border appears around the artwork on D-pad focus (matching Photo 3).
 */
@Composable
internal fun TvAlbumCard(
    title: String,
    subtitle: String,
    coverUrl: String,
    size: Dp,
    round: Boolean = false,
    isLiked: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val corner = if (round) size / 2 else 10.dp
    val shape = if (round) CircleShape else TvShape10
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier.width(size)
            .onFocusChanged { focused = it.hasFocus }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        if (isLiked && coverUrl.isBlank()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .tvFocusLook(focused, shape, corner)
                    .clip(shape)
                    .background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8E8EE5), Color(0xFFC4EFD9)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.38f))
            }
        } else {
            TvCover(
                url = coverUrl,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .tvFocusLook(focused, shape, corner),
                shape = shape,
                seed = title,
            )
        }
        Column(
            Modifier.padding(start = 2.dp, end = 2.dp, top = 10.dp),
            horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            Text(
                title,
                style = TvType.titleSmall,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
                color = if (focused) Color.White else TvTitle.copy(alpha = 0.90f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = TvType.bodySmall,
                    color = if (focused) Color.White.copy(alpha = 0.80f) else TvSubtle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** Big square card with dark bottom scrim over the cover. */
@Composable
internal fun TvGradientCard(title: String, subtitle: String, coverUrl: String, width: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.width(width).aspectRatio(1f).tvCard(shape, 14.dp, focusedScale = 1.05f, onClick = onClick)) {
        TvCover(coverUrl, Modifier.fillMaxSize(), shape, seed = title)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Color(0xEB0E0F14))))
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
            Text(
                title,
                style = TvType.titleLarge.copy(shadow = TvType.overImage),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = TvType.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** A cover; without one, a deterministic dark-friendly gradient seeded by [seed]. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun TvCover(url: String, modifier: Modifier, shape: RoundedCornerShape = TvShape8, seed: String = "") {
    val placeholder = url.isBlank() && seed.isNotEmpty()
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak
    val decodePx = if (fastTv) 192 else 320
    val bgBrush = if (placeholder) remember(seed) { tvSeedBrush(seed) } else TvCoverPlaceholderFill
    Box(modifier.clip(shape).background(bgBrush), contentAlignment = Alignment.Center) {
        if (url.isNotBlank()) GlideImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            requestBuilderTransform = { req ->
                val sized = req.override(decodePx, decodePx).diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                if (fastTv) sized.dontAnimate() else sized
            },
            modifier = Modifier.fillMaxSize(),
        )
        else Icon(Icons.Default.MusicNote, null, tint = Color.White.copy(alpha = if (placeholder) 0.42f else 0.22f), modifier = Modifier.size(34.dp))
    }
}

/** A Material icon in a focusable round button (draw-deferred 60 fps scale & fill, zero recompositions). */
@Composable
internal fun TvIconButton(
    icon: ImageVector,
    label: String,
    size: Dp = 48.dp,
    tint: Color = Color.White,
    base: Color = Color(0x22FFFFFF),
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "iconFocus")
    val focusedFill = if (base == Color.White) Color.White else TvOnSurface
    val iconTint = when {
        !focused -> tint
        tint == TvAccent -> TvAccent
        else -> TvInverseOnSurface
    }
    Box(
        modifier.size(size)
            .graphicsLayer { val s = 1f + 0.1f * f.value; scaleX = s; scaleY = s }
            .drawBehind {
                val v = f.value
                if (v > 0.01f) drawCircle(Color.White.copy(alpha = 0.18f * v), radius = this.size.minDimension / 2 + 6.dp.toPx())
            }
            .clip(CircleShape)
            .drawBehind { drawRect(lerp(base, focusedFill, f.value)) }
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = iconTint, modifier = Modifier.size(size * 0.54f))
    }
}

/** A card of Home's featured carousel. */
internal data class TvHeroItem(val title: String, val subtitle: String, val kind: String, val imageUrl: String)

@Composable
internal fun TvHero(items: List<TvHeroItem>, modifier: Modifier = Modifier, onOpen: (Int) -> Unit) {
    if (items.isEmpty()) return
    var index by remember(items) { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused, index, items.size) {
        if (!focused && items.size > 1) { delay(8_000); index = (index + 1) % items.size }
    }
    val shape = RoundedCornerShape(14.dp)
    val border by animateFloatAsState(if (focused) 1f else 0f, tween(150), label = "heroBorder")
    Box(
        modifier.fillMaxWidth().height(280.dp)
            .border(TvFocusBorder, TvOnSurface.copy(alpha = border), shape)
            .clip(shape)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when {
                    e.key == Key.DirectionLeft && index > 0 -> { index--; true }
                    e.key == Key.DirectionRight && index < items.lastIndex -> { index++; true }
                    else -> false
                }
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpen(index) },
    ) {
        Crossfade(index.coerceIn(0, items.lastIndex), animationSpec = tween(900), label = "hero") { i -> TvHeroSlide(items[i]) }
        if (items.size > 1) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(24.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items.indices.forEach { i ->
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (i == index) TvOnSurface else TvOnSurface.copy(alpha = 0.35f)))
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun TvHeroSlide(item: TvHeroItem) {
    val tint = rememberTvTint(item.imageUrl, item.title)
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || com.danyfy.power.PerformanceMode.low
    Box(Modifier.fillMaxSize().graphicsLayer().background(lerp(tint, Color.Black, 0.45f))) {
        if (item.imageUrl.isNotBlank()) {
            val allowBlur = Build.VERSION.SDK_INT >= 31 && !fastTv
            GlideImage(
                model = item.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = { it.override(if (fastTv) 160 else 256, if (fastTv) 160 else 256) },
                modifier = Modifier.fillMaxSize().alpha(if (allowBlur) 0.58f else 0.30f).then(if (allowBlur) Modifier.blur(40.dp) else Modifier),
            )
        } else {
            val (a, b) = tvSeedColors(item.title)
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(b, a))))
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.85f), 0.55f to Color.Black.copy(alpha = 0.3f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.5f)))))
        val coverShape = RoundedCornerShape(10.dp)
        TvCover(
            item.imageUrl,
            Modifier.align(Alignment.CenterEnd).padding(end = 48.dp).size(224.dp).then(if (fastTv) Modifier else Modifier.shadow(24.dp, coverShape)),
            coverShape,
            seed = item.title,
        )
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(0.58f).padding(start = 36.dp, bottom = 28.dp, end = 16.dp)) {
            if (item.kind.isNotBlank()) {
                Text(item.kind.uppercase(), color = TvAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
            }
            Text(
                item.title,
                style = TvType.displayMedium.copy(shadow = TvType.overImage),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            if (item.subtitle.isNotBlank()) {
                Text(
                    item.subtitle,
                    style = TvType.titleMedium.copy(shadow = TvType.overImage),
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/** A placeholder while a page loads (static on real/weak TVs to eliminate shimmer GPU load). */
@Composable
internal fun TvShelfSkeleton(rows: Int = 3, hero: Boolean = false) {
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || com.danyfy.power.PerformanceMode.low
    val a = if (fastTv) 0.09f else {
        val t = rememberInfiniteTransition(label = "sk")
        t.animateFloat(0.05f, 0.14f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "a").value
    }
    val bar = Color.White.copy(alpha = a)
    Column(Modifier.fillMaxSize().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        if (hero) {
            Box(Modifier.padding(horizontal = TvSpace.start).fillMaxWidth().height(230.dp).clip(RoundedCornerShape(14.dp)).background(bar))
            // 4x2 quick tile skeleton row
            Column(Modifier.padding(horizontal = TvSpace.start), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(2) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        repeat(4) { Box(Modifier.weight(1f).height(58.dp).clip(RoundedCornerShape(10.dp)).background(bar)) }
                    }
                }
            }
        } else {
            SkeletonRow(bar, 168.dp, 5)
        }
        repeat(rows) { SkeletonRow(bar, 168.dp, 6) }
    }
}

@Composable
private fun SkeletonRow(bar: Color, cardSize: Dp, cards: Int) {
    Column {
        Box(Modifier.padding(start = TvSpace.start, bottom = 14.dp).width(180.dp).height(20.dp).clip(RoundedCornerShape(5.dp)).background(bar))
        Row(Modifier.padding(start = TvSpace.start), horizontalArrangement = Arrangement.spacedBy(TvSpace.item)) {
            repeat(cards) {
                Column {
                    Box(Modifier.size(cardSize).clip(RoundedCornerShape(10.dp)).background(bar))
                    Box(Modifier.padding(top = 10.dp).width(cardSize * 0.72f).height(12.dp).clip(RoundedCornerShape(4.dp)).background(bar))
                }
            }
        }
    }
}
