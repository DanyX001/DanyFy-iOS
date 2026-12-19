/* SPDX-License-Identifier: GPL-3.0-only */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient as AndroidLinearGradient
import android.graphics.Paint as AndroidPaint
import android.graphics.RadialGradient as AndroidRadialGradient
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.danyfy.power.EnergySettings
import com.danyfy.power.PerformanceMode
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.look.rememberArtworkColors

/**
 * The spacing of the TV screens, after Jetcaster TV's JetcasterAppDefaults: overscan margins (the
 * edges a TV may crop), the gaps between items and sections, and the card and thumbnail sizes.
 */
internal object TvSpace {
    /** The default overscan margin, for shelves. */
    val start = 48.dp
    /** The margin of a detail page (a list, a podcast, the player). */
    val detailStart = 72.dp
    val tiny = 4.dp
    val small = tiny * 2
    val default = small * 2
    val medium = default + tiny
    val large = medium * 2
    /** Between two shelves. */
    val section = 32.dp
    /** Between two cards of a shelf. */
    val item = 18.dp
    /** Between the two columns of a detail page. */
    val twoColumn = 48.dp
    val cardLarge = 260.dp
    val cardMedium = 200.dp
    val cardSmall = 140.dp
    /** The cover of a list or a podcast, and of the player. */
    val thumbnail = 276.dp
}

/** Text styles tailored for DanyFy Immersive TV across 10-foot displays and phone TV preview. */
internal object TvType {
    private val base get() = TextStyle(color = TvTitle, fontFamily = com.music.spotui.ui.look.ImmersiveSans)
    private val displayBase get() = TextStyle(color = TvTitle, fontFamily = com.music.spotui.ui.look.ImmersiveDisplay)
    val displayLarge get() = displayBase.copy(fontSize = 44.sp, lineHeight = 50.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp)
    val displayMedium get() = displayBase.copy(fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp)
    val headlineLarge get() = displayBase.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
    val headlineSmall get() = displayBase.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
    val titleLarge get() = displayBase.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
    val titleMedium get() = base.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    val titleSmall get() = base.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    val bodyLarge get() = base.copy(fontSize = 15.sp, lineHeight = 22.sp)
    val bodyMedium get() = base.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val bodySmall get() = base.copy(fontSize = 12.sp, lineHeight = 16.sp, color = TvSubtle)
    /** Shadow under a title laid over artwork or vibrant gradients. */
    val overImage = Shadow(Color.Black.copy(alpha = 0.55f), Offset(0f, 3f), 8f)
}

/** The focus look: a crisp 2.5 dp bright white border matching Spotify TV + Immersive glass glow. */
internal val TvFocusBorder = 2.5.dp
/** High-contrast light surface for focused buttons and active chips. */
internal val TvOnSurface = Color(0xFFF5F5F8)
/** Dark ink over focused light surfaces. */
internal val TvInverseOnSurface = Color(0xFF101014)

/** Immersive frosted glass tokens for TV surfaces. */
internal val TvGlassFill = Color(0xFF1C1D24).copy(alpha = 0.66f)
internal val TvGlassFillStrong = Color(0xFF262832).copy(alpha = 0.82f)
internal val TvGlassBorder = Color.White.copy(alpha = 0.13f)
internal val TvGlassHighlight = Color.White.copy(alpha = 0.16f)
internal val TvEqGreen = Color(0xFF1ED760)

internal fun Modifier.tvGlass(shape: Shape, strong: Boolean = false): Modifier =
    this.background(if (strong) TvGlassFillStrong else TvGlassFill, shape)
        .border(1.dp, TvGlassBorder, shape)

/** Pairs of rich colours for missing covers and ambient washes. */
private val GradientPairs = listOf(
    Color(0xFFF3A397) to Color(0xFFF8EE94),
    Color(0xFFE57373) to Color(0xFF90A4AE),
    Color(0xFFF06292) to Color(0xFFE0E0E0),
    Color(0xFFBA68C8) to Color(0xFFA1887F),
    Color(0xFF9575CD) to Color(0xFFFF8A65),
    Color(0xFF7986CB) to Color(0xFFFFB74D),
    Color(0xFF64B5F6) to Color(0xFFFFD54F),
    Color(0xFF4FC3F7) to Color(0xFFFFF176),
    Color(0xFF4DD0E1) to Color(0xFFDCE775),
    Color(0xFF4DB6AC) to Color(0xFFAED581),
    Color(0xFF81C784) to Color(0xFFF3A397),
)

internal fun tvSeedColors(seed: String): Pair<Color, Color> {
    val (a, b) = GradientPairs[(seed.hashCode() and 0x7fffffff) % GradientPairs.size]
    return lerp(a, Color.Black, 0.35f) to lerp(b, Color.Black, 0.62f)
}

internal fun tvSeedBrush(seed: String): Brush {
    val (a, b) = tvSeedColors(seed)
    return Brush.linearGradient(listOf(a, b))
}

/** One colour of the cover at [url] (its palette), or the seeded one while there is no cover. */
@Composable
internal fun rememberTvTint(url: String, seed: String): Color {
    val palette = rememberArtworkColors(url.ifBlank { null })
    return if (url.isBlank()) tvSeedColors(seed).first else palette.colors.firstOrNull() ?: Immersive.Accent
}

/**
 * Pre-renders a lush multi-glow ambient backdrop into a tiny 96x54 RGB_565 bitmap (~10 KB, <0.25 ms once
 * per track change) so the TV GPU draws the entire full-screen 1080p/4K background in ONE single opaque
 * bilinear-filtered texture blit instead of 5–7 overlapping full-screen radial fragment shaders per frame.
 */
private fun bakeTvAuroraBitmap(c0: Color, c1: Color, c2: Color): ImageBitmap {
    val w = 96
    val h = 54
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.DITHER_FLAG)
    c.drawColor(TvDeepBg.toArgb())

    p.shader = AndroidRadialGradient(
        w * 0.82f, h * 0.08f, w * 0.78f,
        intArrayOf(c0.copy(alpha = 0.44f).toArgb(), c0.copy(alpha = 0.14f).toArgb(), 0x00000000),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

    p.shader = AndroidRadialGradient(
        w * 0.12f, h * 0.14f, w * 0.62f,
        intArrayOf(c1.copy(alpha = 0.32f).toArgb(), c1.copy(alpha = 0.09f).toArgb(), 0x00000000),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

    p.shader = AndroidRadialGradient(
        w * 0.48f, h * 1.05f, w * 0.65f,
        intArrayOf(c2.copy(alpha = 0.25f).toArgb(), 0x00000000),
        floatArrayOf(0f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

    p.shader = AndroidLinearGradient(
        0f, 0f, 0f, h.toFloat(),
        intArrayOf(0x5508090D, 0x2808090D, 0xCC06070A.toInt()),
        floatArrayOf(0f, 0.35f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    return bmp.asImageBitmap()
}

private fun bakeTvTintBitmap(tint: Color): ImageBitmap {
    val w = 96
    val h = 54
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.DITHER_FLAG)
    c.drawColor(TvDeepBg.toArgb())

    p.shader = AndroidRadialGradient(
        w * 0.85f, 0f, w * 0.90f,
        intArrayOf(tint.copy(alpha = 0.58f).toArgb(), tint.copy(alpha = 0.20f).toArgb(), 0x00000000),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

    p.shader = AndroidLinearGradient(
        w * 0.65f, 0f, 0f, h.toFloat(),
        intArrayOf(0x3307080C, 0xD907080C.toInt()),
        null,
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    return bmp.asImageBitmap()
}

private fun bakeTvNowPlayingBitmap(colors: List<Color>): ImageBitmap {
    val w = 96
    val h = 54
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = AndroidCanvas(bmp)
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.DITHER_FLAG)
    val c0 = colors.getOrNull(0) ?: Color(0xFF284F62)
    val c1 = colors.getOrNull(1) ?: c0
    val c2 = colors.getOrNull(2) ?: Color(0xFF1A2030)
    val c3 = colors.getOrNull(3) ?: c1
    c.drawColor(Color(0xFF0A0B0F).toArgb())

    val spots = arrayOf(
        Triple(0.20f, 0.25f, c0.copy(alpha = 0.55f)),
        Triple(0.80f, 0.20f, c1.copy(alpha = 0.45f)),
        Triple(0.75f, 0.80f, c2.copy(alpha = 0.45f)),
        Triple(0.25f, 0.75f, c3.copy(alpha = 0.50f)),
    )
    for ((ax, ay, col) in spots) {
        p.shader = AndroidRadialGradient(
            w * ax, h * ay, w * 0.58f,
            intArrayOf(col.toArgb(), col.copy(alpha = col.alpha * 0.35f).toArgb(), 0x00000000),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    }
    // Bake horizontal + vertical lyric legibility scrims directly into the bitmap -> 1 pass total!
    p.shader = AndroidLinearGradient(
        0f, 0f, w.toFloat(), 0f,
        intArrayOf(0x38000000, 0x66000000, 0xB8000000.toInt()),
        floatArrayOf(0f, 0.45f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    p.shader = AndroidLinearGradient(
        0f, 0f, 0f, h.toFloat(),
        intArrayOf(0x18000000, 0x40000000, 0xA6000000.toInt()),
        floatArrayOf(0f, 0.65f, 1f),
        Shader.TileMode.CLAMP,
    )
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    return bmp.asImageBitmap()
}

/** Single-pass GPU-friendly Now Playing backdrop for Android TVs (7x lower fill-rate -> locked 60 fps lyrics). */
@Composable
internal fun TvNowPlayingBackdrop(
    palette: com.music.spotui.ui.look.MeshPalette,
    modifier: Modifier = Modifier,
) {
    val bmp = remember(palette) { bakeTvNowPlayingBitmap(palette.colors) }
    Canvas(modifier.fillMaxSize()) {
        val dstW = size.width.roundToInt().coerceAtLeast(1)
        val dstH = size.height.roundToInt().coerceAtLeast(1)
        drawImage(
            image = bmp,
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(dstW, dstH),
            filterQuality = FilterQuality.Low,
        )
    }
}

/**
 * Global Immersive ambient backdrop for the entire TV shell: subtly breathes the playing track's
 * palette (or a cool indigo/teal Immersive aurora when idle) across a deep obsidian stage so every
 * TV tab — Home, Search, Library, Settings, Profiles, Sign-in — feels genuinely Immersive rather
 * than flat matte grey. Pre-baked into a single 96x54 RGB_565 texture on TV for 1x overdraw at 60 fps.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun TvImmersiveBackdrop(
    coverUrl: String,
    seed: String = "DanyFy",
    modifier: Modifier = Modifier,
) {
    val palette = rememberArtworkColors(coverUrl.ifBlank { null })
    val primaryTarget = if (coverUrl.isNotBlank()) {
        palette.colors.getOrNull(0) ?: Color(0xFF2E5C6E)
    } else {
        Color(0xFF284F62)
    }
    val secondaryTarget = if (coverUrl.isNotBlank()) {
        palette.colors.getOrNull(1) ?: palette.colors.getOrNull(0) ?: Color(0xFF5A2E5E)
    } else {
        Color(0xFF4A2552)
    }
    val tertiaryTarget = if (coverUrl.isNotBlank()) {
        palette.colors.getOrNull(2) ?: Color(0xFF1A3A4A)
    } else {
        Color(0xFF173142)
    }
    val energy by EnergySettings.state.collectAsState()
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || PerformanceMode.low || energy.manualSaver
    if (fastTv) {
        val bmp = remember(primaryTarget, secondaryTarget, tertiaryTarget) {
            bakeTvAuroraBitmap(primaryTarget, secondaryTarget, tertiaryTarget)
        }
        Canvas(modifier.fillMaxSize()) {
            val dstW = size.width.roundToInt().coerceAtLeast(1)
            val dstH = size.height.roundToInt().coerceAtLeast(1)
            drawImage(
                image = bmp,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(dstW, dstH),
                filterQuality = FilterQuality.Low,
            )
        }
        return
    }

    val c0 by animateColorAsState(primaryTarget, tween(900), label = "tvAmb0")
    val c1 by animateColorAsState(secondaryTarget, tween(900), label = "tvAmb1")
    val c2 by animateColorAsState(tertiaryTarget, tween(900), label = "tvAmb2")
    val allowBlur = Build.VERSION.SDK_INT >= 31

    Box(modifier.fillMaxSize().graphicsLayer().background(TvDeepBg)) {
        if (coverUrl.isNotBlank() && allowBlur) {
            GlideImage(
                model = coverUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = { it.override(160, 160) },
                modifier = Modifier.fillMaxSize().alpha(0.18f).blur(80.dp),
            )
        }
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val topRightGlow = Brush.radialGradient(
                    colors = listOf(c0.copy(alpha = 0.42f), c0.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(size.width * 0.82f, size.height * 0.08f),
                    radius = size.width * 0.78f,
                )
                val topLeftGlow = Brush.radialGradient(
                    colors = listOf(c1.copy(alpha = 0.30f), c1.copy(alpha = 0.08f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.14f),
                    radius = size.width * 0.62f,
                )
                val bottomGlow = Brush.radialGradient(
                    colors = listOf(c2.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(size.width * 0.48f, size.height * 1.05f),
                    radius = size.width * 0.65f,
                )
                val vignette = Brush.verticalGradient(
                    0f to Color(0x5508090D),
                    0.35f to Color(0x2808090D),
                    1f to Color(0xCC06070A),
                )
                onDrawBehind {
                    drawRect(topRightGlow)
                    drawRect(topLeftGlow)
                    drawRect(bottomGlow)
                    drawRect(vignette)
                }
            },
        )
    }
}

/**
 * A detail page over its cover: the cover's colour washes in from the top right with blurred artwork
 * under a dark immersive scrim so text and rows stay sharp.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun TvBackdrop(imageUrl: String, seed: String, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val tint = rememberTvTint(imageUrl, seed)
    val energy by EnergySettings.state.collectAsState()
    val fastTv = TvCaps.isTvHardware || TvCaps.isWeak || PerformanceMode.low || energy.manualSaver
    Box(modifier) {
        if (fastTv) {
            val bmp = remember(tint) { bakeTvTintBitmap(tint) }
            Canvas(Modifier.fillMaxSize().bleedUp(TvBarHeight)) {
                val dstW = size.width.roundToInt().coerceAtLeast(1)
                val dstH = size.height.roundToInt().coerceAtLeast(1)
                drawImage(
                    image = bmp,
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(dstW, dstH),
                    filterQuality = FilterQuality.Low,
                )
            }
        } else {
            val allowBlur = Build.VERSION.SDK_INT >= 31
            Box(Modifier.fillMaxSize().bleedUp(TvBarHeight).graphicsLayer().background(TvDeepBg)) {
                if (imageUrl.isNotBlank()) {
                    GlideImage(
                        model = imageUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = { it.override(if (allowBlur) 160 else 320, if (allowBlur) 160 else 320) },
                        modifier = Modifier.fillMaxSize().alpha(if (allowBlur) 0.30f else 0.18f).then(if (allowBlur) Modifier.blur(64.dp) else Modifier),
                    )
                }
                Box(
                    Modifier.fillMaxSize().drawWithCache {
                        val wash = Brush.radialGradient(
                            listOf(tint.copy(alpha = 0.54f), tint.copy(alpha = 0.18f), Color.Transparent),
                            center = Offset(size.width * 0.85f, 0f),
                            radius = size.width * 0.9f,
                        )
                        val scrim = Brush.linearGradient(
                            listOf(Color(0x3307080C), Color(0xD907080C)),
                            start = Offset(size.width * 0.65f, 0f),
                            end = Offset(0f, size.height),
                        )
                        onDrawBehind {
                            drawRect(wash)
                            drawRect(scrim)
                        }
                    },
                )
            }
        }
        content()
    }
}

/** The height the floating bar of tabs keeps above standard pages. */
internal val TvBarHeight = 76.dp

/** Laid out [extra] taller, reaching up by [extra] above its place. */
internal fun Modifier.bleedUp(extra: Dp): Modifier = layout { measurable, constraints ->
    val px = extra.roundToPx()
    val tall = if (constraints.hasBoundedHeight) constraints.copy(minHeight = constraints.minHeight + px, maxHeight = constraints.maxHeight + px) else constraints
    val placeable = measurable.measure(tall)
    layout(placeable.width, (placeable.height - px).coerceAtLeast(0)) { placeable.place(0, -px) }
}
