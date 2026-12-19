/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/MeshGradient.kt at edc1e6f.
 * Modified for DanyFy, 2026-10.
 *
 * Changes: the artwork is loaded with Glide and quantised with androidx Palette, as the rest
 * of DanyFy does (di/Palette); "reduce animation" is the system's animator scale; the motion
 * artwork frame, the watch export and BitChord's own welcome palettes are left out.
 */
package com.music.spotui.ui.look

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.bumptech.glide.request.target.CustomTarget
import com.danyfy.power.PerformanceMode
import com.music.spotui.ui.components.spotifyImageUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Neutral graphite, never the stock purple: a cover that cannot be read, or that has no colour
 * of its own, should leave a dark neutral mesh rather than an unrelated hue.
 */
private val FallbackColors = listOf(
    Color(0xFF17171A),
    Color(0xFF232326),
    Color(0xFF101013),
    Color(0xFF2E2E33),
)

/** Where the four blobs sit, and how fast each orbits (irrational multiples, so they never line up). */
private val MeshAnchors = listOf(
    Offset(0.20f, 0.25f),
    Offset(0.80f, 0.20f),
    Offset(0.75f, 0.80f),
    Offset(0.25f, 0.75f),
)
private val MeshSpeeds = listOf(1f, -0.7f, 0.85f, -1.15f)

/** The scrim that keeps white text legible over bright art without washing out bottom hues. */
private fun meshScrim() = Brush.verticalGradient(
    colors = listOf(Color.Black.copy(alpha = 0.08f), Color.Black.copy(alpha = 0.34f)),
)

private val MeshScrim = meshScrim()

/** The four mesh colours, wrapped so the backdrop can skip recomposition. */
@Immutable
data class MeshPalette(val colors: List<Color>)

/**
 * The Immersive player's backdrop: four luminous colour blobs sampled from the album art,
 * drawn as pre-softened sprites on a dark base with a gentle scrim. Colour changes on a track
 * skip crossfade over ~1.4 s instead of snapping.
 *
 * The softness lives in the sprite, not in a full-screen blur, so a drifting frame costs four
 * textured quads. That is what makes continuous morphing affordable: the old blurred layer
 * re-rendered at display refresh rate, which is why the player had to keep the blobs static.
 * The orbit phase and the animated colours are both read in the draw lambda, so a moving frame
 * invalidates drawing only and never re-runs composition.
 */
@Composable
fun MeshGradientBackground(
    palette: MeshPalette,
    modifier: Modifier = Modifier,
    trackKey: Any? = null,
    driftMillis: Int = 8_000,
    /**
     * Keep the blobs orbiting instead of letting them settle after a track change. The player
     * passes this for a slow ambient morph; it is disabled on the LOW performance tier.
     */
    continuous: Boolean = false,
    /**
     * Off for a surface that should read as a still image: colours snap straight to target
     * instead of crossfading, and the blobs never drift.
     */
    animated: Boolean = true,
    /**
     * Whether the blobs orbit on open and on a [trackKey] change at all. A still surface can
     * keep the colours while skipping the motion.
     */
    drift: Boolean = true,
    /**
     * How long a palette change takes to crossfade. A track skip wants it brisk; a surface that
     * changes colour on a timer wants it long enough that one fade runs into the next.
     */
    colorFadeMillis: Int = 1400,
) {
    val reduceAnimation = rememberReduceMotion()
    val lowTier = PerformanceMode.low

    val tuned = remember(palette) {
        (palette.colors.ifEmpty { FallbackColors } + FallbackColors)
            .take(4)
            .map { it.tuned() }
    }

    // Each colour slot crossfades independently when the track (palette) changes,
    // unless animations are off, in which case colours snap straight to target.
    val colorSpec: AnimationSpec<Color> = if (reduceAnimation || !animated) snap() else tween(colorFadeMillis)
    val colorStates = tuned.mapIndexed { index, color ->
        animateColorAsState(color, colorSpec, label = "meshColor$index")
    }
    val topBaseState = animateColorAsState(
        androidx.compose.ui.graphics.lerp(tuned[0], tuned[1], 0.5f).dimmed(),
        colorSpec,
        label = "meshTopBase",
    )
    val bottomBaseState = animateColorAsState(
        androidx.compose.ui.graphics.lerp(tuned[2], tuned[3], 0.5f).dimmed(),
        colorSpec,
        label = "meshBottomBase",
    )

    // Read in the draw lambda, not here: an Animatable read during draw invalidates only the
    // drawing, leaving composition out of the loop.
    val phase = remember { Animatable(0f) }
    // The continuous orbit's phase. Unlike [phase] it is advanced by hand, in steps of
    // [MESH_DRIFT_STEP_MS]: the orbit travels under a pixel per step, so it still reads as
    // continuous, while the full-screen mesh is drawn ~14 times a second instead of on every
    // display frame (which is what kept the player at 60-65 fps on a 90 Hz screen).
    val driftPhase = remember { mutableFloatStateOf(0f) }
    val keepDrifting = continuous && !lowTier
    LaunchedEffect(trackKey, reduceAnimation, keepDrifting, animated, drift) {
        when {
            !animated || reduceAnimation || !drift -> {
                phase.snapTo(0f)
                driftPhase.floatValue = 0f
            }
            // A full turn at a time, restarted rather than looped with an infinite spec: the
            // blobs' speeds are irrational multiples of each other, so the pattern never repeats,
            // and a linear phase keeps the orbit even instead of easing to a halt each lap.
            keepDrifting -> {
                // A fixed-step ticker on the main dispatcher, not a per-frame loop: a frame-clock
                // await every frame kept the Compose frame clock permanently busy (and the full
                // screen redrawing at display rate). A plain delay leaves the clock idle between
                // ticks, so the HUD returns to the display's refresh rate.
                val step = (MESH_DRIFT_STEP_MS.toDouble() * TWO_PI / (driftMillis * 4.0 * 1000.0)).toFloat()
                while (isActive) {
                    delay(MESH_DRIFT_STEP_MS)
                    driftPhase.floatValue += step
                }
            }
            else -> phase.animateTo(
                targetValue = phase.value + DRIFT_RADIANS,
                animationSpec = tween(driftMillis, easing = FastOutSlowInEasing),
            )
        }
    }

    // Tint filters and the base brush are rebuilt only when their colours actually change, so a
    // drifting frame allocates nothing: drawing the mesh is one cached gradient and four sprites.
    val filters = remember { arrayOfNulls<ColorFilter>(4) }
    val filterArgbs = remember { IntArray(4) { Int.MIN_VALUE } }
    val baseBrush = remember { arrayOfNulls<Brush>(1) }
    val baseArgbs = remember { IntArray(2) { Int.MIN_VALUE } }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .graphicsLayer {
                scaleX = 1.3f
                scaleY = 1.3f
            },
    ) {
        val topBase = topBaseState.value
        val bottomBase = bottomBaseState.value
        val topArgb = topBase.toArgb()
        val bottomArgb = bottomBase.toArgb()
        if (baseArgbs[0] != topArgb || baseArgbs[1] != bottomArgb) {
            baseArgbs[0] = topArgb
            baseArgbs[1] = bottomArgb
            baseBrush[0] = Brush.verticalGradient(
                0.00f to topBase,
                0.48f to androidx.compose.ui.graphics.lerp(topBase, bottomBase, 0.7f),
                1.00f to bottomBase,
            )
        }
        drawRect(baseBrush[0] ?: MeshScrim)

        val phaseValue = if (keepDrifting) driftPhase.floatValue else phase.value
        for (index in 0 until 4) {
            val color = colorStates[index].value
            val anchor = MeshAnchors[index]
            val center = Offset(
                x = (anchor.x + 0.14f * cos(phaseValue * MeshSpeeds[index] + index * 1.7f)) * size.width,
                y = (anchor.y + 0.14f * sin(phaseValue * MeshSpeeds[index] * 0.9f + index * 2.3f)) * size.height,
            )
            val isBottomZone = index >= 2
            val radius = size.maxDimension * if (isBottomZone) 0.62f else 0.48f
            val peakAlpha = if (isBottomZone) 0.90f else 0.80f
            val argb = color.toArgb()
            if (filterArgbs[index] != argb) {
                filterArgbs[index] = argb
                filters[index] = ColorFilter.tint(color)
            }
            val diameter = (radius * 2f).roundToInt()
            drawImage(
                image = MESH_BLOB_SPRITE,
                srcOffset = IntOffset.Zero,
                srcSize = MESH_SPRITE_SIZE,
                dstOffset = IntOffset((center.x - radius).roundToInt(), (center.y - radius).roundToInt()),
                dstSize = IntSize(diameter, diameter),
                alpha = peakAlpha,
                colorFilter = filters[index],
            )
        }

        // Gentle scrim so white text stays legible over bright art.
        drawRect(brush = MeshScrim)
    }
}

/** The Now Playing Canvas uses the same four soft sprites, with one clock for colour and motion. */
@Composable
internal fun NowPlayingMeshBackground(palette: MeshPalette?, visible: Boolean, drift: Boolean) {
    val reduceMotion = rememberReduceMotion()
    val lowTier = PerformanceMode.low
    val motion = remember { ArtworkMeshMotion(palette ?: MeshPalette(FallbackColors)) }
    val frame = remember { mutableIntStateOf(0) }
    val renderer = remember { NowPlayingMeshRenderer() }
    val scrim = remember { meshScrim() }
    LaunchedEffect(palette, visible, drift, reduceMotion, lowTier) {
        if (!visible) return@LaunchedEffect
        if (palette != null) motion.retarget(palette, animated = !reduceMotion)
        frame.intValue++
        val orbit = drift && !lowTier && !reduceMotion
        var lastDraw = SystemClock.uptimeMillis()
        var nextFrame = 0L
        while (isActive && (motion.isMorphing || orbit)) {
            if (motion.isMorphing && !lowTier) {
                val vsync = withFrameNanos { it }
                if (vsync < nextFrame - 1_000_000L) continue
                val frameInterval = 16_666_667L
                nextFrame = if (nextFrame == 0L || vsync - nextFrame >= frameInterval) {
                    vsync + frameInterval
                } else nextFrame + frameInterval
            } else {
                // A slow orbit is subpixel between ticks. Leave the frame clock idle between them.
                delay(if (motion.isMorphing) 33L else MESH_DRIFT_STEP_MS)
            }
            val now = SystemClock.uptimeMillis()
            motion.advance(now - lastDraw, orbit)
            lastDraw = now
            frame.intValue++
        }
    }
    val maxLayerEdge = if (lowTier) 320 else 480
    Canvas(Modifier.fillMaxSize().clipToBounds().layout { measurable, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        // The sprites and gradient have no sharp detail. Composite them in a small layer, then
        // scale that one texture to the viewport instead of filling the screen with every blob.
        val scale = minOf(1f, maxLayerEdge.toFloat() / maxOf(width, height).coerceAtLeast(1))
        val layerWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val layerHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val layer = measurable.measure(Constraints.fixed(layerWidth, layerHeight))
        layout(width, height) {
            layer.placeWithLayer((width - layerWidth) / 2, (height - layerHeight) / 2) {
                scaleX = width.toFloat() / layerWidth * 1.3f
                scaleY = height.toFloat() / layerHeight * 1.3f
                compositingStrategy = CompositingStrategy.Offscreen
            }
        }
    }) {
        frame.intValue // Observe the clock only while drawing.
        drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, size.height, motion) }
        drawRect(brush = scrim)
    }
}

internal class ArtworkMeshMotion(initial: MeshPalette) {
    private val target = IntArray(4) { initial.colors.getOrElse(it) { FallbackColors[it] }.toArgb() }
    private val start = target.copyOf()
    val colors = target.copyOf()
    var phase = 0f
        private set
    private var elapsed = FADE_DURATION_MS
    val isMorphing: Boolean get() = elapsed < FADE_DURATION_MS

    fun retarget(palette: MeshPalette, animated: Boolean) {
        var changed = false
        for (i in target.indices) {
            val color = palette.colors.getOrElse(i) { FallbackColors[i] }.toArgb()
            changed = changed || target[i] != color
            target[i] = color
        }
        if (!animated) {
            target.copyInto(colors)
            elapsed = FADE_DURATION_MS
        } else if (changed) {
            colors.copyInto(start)
            elapsed = 0
        }
    }

    fun advance(deltaMillis: Long, orbit: Boolean) {
        if (orbit) phase += deltaMillis * (TWO_PI / 96_000f)
        if (!isMorphing) return
        elapsed = (elapsed + deltaMillis).coerceAtMost(FADE_DURATION_MS)
        val fraction = FastOutSlowInEasing.transform(elapsed.toFloat() / FADE_DURATION_MS)
        for (i in colors.indices) colors[i] = blendRgb(start[i], target[i], fraction)
    }

    private companion object {
        const val FADE_DURATION_MS = 1400L
    }
}

private fun blendRgb(from: Int, to: Int, fraction: Float): Int {
    fun channel(shift: Int): Int {
        val a = from shr shift and 255
        val b = to shr shift and 255
        return (a + (b - a) * fraction).roundToInt() shl shift
    }
    return 0xFF000000.toInt() or channel(16) or channel(8) or channel(0)
}

private val meshBlobMask by lazy { MESH_BLOB_SPRITE_BITMAP.extractAlpha() }

/** Mutable drawing resources belong to this Canvas and are reused throughout the transition. */
internal class NowPlayingMeshRenderer {
    private val blob = meshBlobMask
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()
    private val baseVertices = FloatArray(12)
    private val baseColors = IntArray(6)

    fun draw(canvas: android.graphics.Canvas, width: Float, height: Float, motion: ArtworkMeshMotion) {
        val colors = motion.colors
        val top = blendRgb(0xFF050505.toInt(), blendRgb(colors[0], colors[1], 0.5f), 0.43f)
        val bottom = blendRgb(0xFF050505.toInt(), blendRgb(colors[2], colors[3], 0.5f), 0.43f)
        val middle = blendRgb(top, bottom, 0.7f)
        baseVertices[2] = width
        baseVertices[5] = height * 0.48f
        baseVertices[6] = width
        baseVertices[7] = baseVertices[5]
        baseVertices[9] = height
        baseVertices[10] = width
        baseVertices[11] = height
        baseColors[0] = top
        baseColors[1] = top
        baseColors[2] = middle
        baseColors[3] = middle
        baseColors[4] = bottom
        baseColors[5] = bottom
        paint.color = android.graphics.Color.WHITE
        canvas.drawVertices(
            android.graphics.Canvas.VertexMode.TRIANGLE_STRIP, baseVertices.size,
            baseVertices, 0, null, 0, baseColors, 0, null, 0, 0, paint,
        )

        val dimension = maxOf(width, height)
        for (i in colors.indices) {
            val color = colors[i]
            val anchor = MeshAnchors[i]
            val phase = motion.phase * MeshSpeeds[i]
            // A palette change also slides the anchors and grows or contracts the soft fields.
            val red = color shr 16 and 255
            val green = color shr 8 and 255
            val blue = color and 255
            val x = (anchor.x + 0.14f * cos(phase + i * 1.7f) + (red - blue) * 0.00055f) * width
            val y = (anchor.y + 0.14f * sin(phase * 0.9f + i * 2.3f) + (green - red) * 0.00045f) * height
            val spread = 0.91f + maxOf(red, green, blue) * 0.0012f
            val radius = dimension * (if (i >= 2) 0.62f else 0.48f) * spread
            destination.set(x - radius, y - radius, x + radius, y + radius)
            // An alpha-only sprite takes its colour from Paint. Updating the paint needs no
            // new color filter, bitmap, or shader, even on a frame where every colour changes.
            paint.color = color
            paint.alpha = if (i >= 2) 230 else 204
            canvas.drawBitmap(blob, null, destination, paint)
        }
    }
}

/**
 * How long each palette in a [cyclingMeshPalette] is held, which is also how
 * long the fade into it takes — pass it as `colorFadeMillis` so one crossfade
 * runs straight into the next and the colour is never at rest.
 */
const val MESH_CYCLE_MILLIS = 3_600

/**
 * Steps through [palettes] for as long as the caller is composed, one every
 * [stepMillis]. With animations off every step would be a snap, so there it
 * stays on the first palette instead.
 */
@Composable
fun cyclingMeshPalette(palettes: List<MeshPalette>, stepMillis: Int = MESH_CYCLE_MILLIS): MeshPalette {
    val reduceAnimation = rememberReduceMotion()
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(reduceAnimation, stepMillis) {
        if (reduceAnimation) return@LaunchedEffect
        while (isActive) {
            delay(stepMillis.toLong())
            step++
        }
    }
    return palettes[step % palettes.size]
}

private val meshPaletteCache = android.util.LruCache<String, MeshPalette>(64)

fun clearMeshPaletteCache() {
    meshPaletteCache.evictAll()
    synchronized(pendingPalettes) { pendingPalettes.clear() }
    failedPalettes.evictAll()
    CanvasArtworkColors.clear()
    com.music.spotui.di.Palette.clearCaches()
    com.music.spotui.ui.immersive.sheets.clearSheetWashCache()
}

/**
 * One extraction per artwork, shared by every surface that asks at the same moment. A palette
 * request is keyed by the resolved cover URL; later callers join the pending request instead of
 * launching a second Glide decode and a second quantisation.
 */
private class PendingPalette {
    var loading = false
    var target: CustomTarget<Bitmap>? = null
    val waiters = ArrayList<(MeshPalette) -> Unit>(4)
}

private val pendingPalettes = HashMap<String, PendingPalette>()
private val failedPalettes = LruCache<String, Long>(32)
private const val FAILURE_RETRY_MS = 10 * 60 * 1000L

private val paletteScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

private fun deliverPalette(url: String, palette: MeshPalette, cache: Boolean) {
    val pending = synchronized(pendingPalettes) { pendingPalettes.remove(url) } ?: return
    if (cache) meshPaletteCache.put(url, palette)
    pending.waiters.forEach { it(palette) }
}

/**
 * Loads the artwork with Glide (software bitmap, thumbnail-sized) and pulls a 4-colour mesh palette
 * + sheet/card tints out of it in native Rust OKLab quantizer (~100 µs off the UI thread).
 *
 * The artwork URL is the identity: while it is unchanged nothing re-extracts, and a palette is
 * only computed when the cover actually changes. Animated artwork decodes to its first frame
 * (`asBitmap`), a stable representative frame; the Spotify Canvas clip is a separate layer and
 * never feeds per-frame extraction.
 */
@Composable
fun rememberArtworkColors(imageUrl: String?): MeshPalette {
    val context = LocalContext.current
    // One key for every caller: the player, sheet tint, headers and mini player all pass the raw
    // spotify:image: URI, but the resolved CDN URL is what identifies the artwork.
    val resolved = remember(imageUrl) {
        imageUrl?.takeIf { it.isNotBlank() }?.let { spotifyImageUrl(it) ?: it }
    }
    // Not reset while a new cover is loading: the previous palette stays for the crossfade, so a
    // song change goes straight from one palette to the next. A failure switches to neutral
    // instead of leaving the old song's colours on screen.
    var palette by remember {
        mutableStateOf(resolved?.let { meshPaletteCache.get(it) } ?: MeshPalette(FallbackColors))
    }

    DisposableEffect(resolved) {
        if (resolved == null) {
            palette = MeshPalette(FallbackColors)
            return@DisposableEffect onDispose {}
        }
        meshPaletteCache.get(resolved)?.let { cached ->
            palette = cached
            return@DisposableEffect onDispose {}
        }
        val failedAt = failedPalettes.get(resolved)
        if (failedAt != null && SystemClock.elapsedRealtime() - failedAt < FAILURE_RETRY_MS) {
            palette = MeshPalette(FallbackColors)
            return@DisposableEffect onDispose {}
        }

        val waiter: (MeshPalette) -> Unit = { result -> palette = result }
        var isFirst = false
        val pending = synchronized(pendingPalettes) {
            val p = pendingPalettes.getOrPut(resolved) { PendingPalette() }
            p.waiters += waiter
            if (!p.loading) {
                p.loading = true
                isFirst = true
            }
            p
        }

        fun start(attempt: Int) {
            val target = com.music.spotui.di.Palette.loadCoverBitmap(
                context,
                resolved,
                onLoaded = { bitmap ->
                    // Glide owns the decoded resource; take an owned copy (a small memcpy) and do
                    // the scaling and quantisation on Default.
                    val owned = try {
                        bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    } catch (_: Throwable) {
                        null
                    }
                    if (owned == null) {
                        failedPalettes.put(resolved, SystemClock.elapsedRealtime())
                        deliverPalette(resolved, MeshPalette(FallbackColors), cache = false)
                    } else {
                        paletteScope.launch {
                            val result = try {
                                val fast = com.music.spotui.di.Palette.extractAllFast(owned)
                                if (fast != null) {
                                    com.music.spotui.di.Palette.cacheTintPair(resolved, fast.first, fast.second)
                                    MeshPalette(fast.mesh)
                                } else {
                                    MeshPalette(artworkMeshColorsKotlinFallback(owned))
                                }
                            } finally {
                                if (!owned.isRecycled) owned.recycle()
                            }
                            withContext(Dispatchers.Main.immediate) {
                                deliverPalette(resolved, result, cache = true)
                            }
                        }
                    }
                },
                onFailed = {
                    if (attempt < 1) {
                        start(attempt + 1)
                    } else {
                        failedPalettes.put(resolved, SystemClock.elapsedRealtime())
                        deliverPalette(resolved, MeshPalette(FallbackColors), cache = false)
                    }
                },
            )
            synchronized(pending) { pending.target = target }
        }

        if (isFirst) start(0)

        onDispose {
            synchronized(pendingPalettes) { pending.waiters.remove(waiter) }
        }
    }
    return palette
}

/**
 * How far the blobs travel in one settle. A shade under half a turn: enough
 * that the backdrop visibly reacts to a track change, short of a full orbit
 * that would land the blobs back where they started.
 */
private const val DRIFT_RADIANS = (PI * 0.45f).toFloat()

/**
 * How often the continuous orbit's phase is advanced. The orbit moves a blob centre roughly
 * 10 px/s on a 1080 px screen (a full turn every [MeshGradientBackground]'s `driftMillis * 4`),
 * so one step moves it under a pixel: the drift still reads as continuous, but the mesh's
 * full-screen draw runs at ~14 Hz instead of once per display frame.
 */
private const val MESH_DRIFT_STEP_MS = 70L
private val TWO_PI = (2 * PI).toFloat()

/** Side of the pre-softened white blob sprite, in pixels. */
private const val MESH_SPRITE_PX = 256
private val MESH_SPRITE_SIZE = IntSize(MESH_SPRITE_PX, MESH_SPRITE_PX)

/**
 * One white soft disc, tinted per blob at draw. The softness used to come from blurring the whole
 * full-screen layer on every frame, which is what made the drift unaffordable; with the falloff
 * baked into a sprite, drawing the mesh is four textured quads and a vertical gradient.
 */
private val MESH_BLOB_SPRITE: ImageBitmap by lazy { MESH_BLOB_SPRITE_BITMAP.asImageBitmap() }

private val MESH_BLOB_SPRITE_BITMAP: Bitmap by lazy {
    val size = MESH_SPRITE_PX
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val half = size / 2f
    val shader = android.graphics.RadialGradient(
        half,
        half,
        half,
        intArrayOf(
            0xFFFFFFFF.toInt(),
            0xE6FFFFFF.toInt(),
            0x9EFFFFFF.toInt(),
            0x38FFFFFF.toInt(),
            0x00FFFFFF,
        ),
        floatArrayOf(0f, 0.35f, 0.62f, 0.85f, 1f),
        android.graphics.Shader.TileMode.CLAMP,
    )
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader }
    canvas.drawCircle(half, half, half, paint)
    bitmap
}

/**
 * Four mesh colours drawn from the artwork.
 *
 * The named swatches — vibrant, muted and friends — are a convenience over the
 * full set, and on dark or desaturated sleeves every vibrant slot comes back
 * null. Topping the rest up from [FallbackColors] is what left those covers
 * sitting under the stock purple. So the whole swatch list is read instead, and
 * any shortfall is derived from the art's own colours rather than borrowed.
 */
fun artworkMeshColors(bitmap: Bitmap): List<Color> =
    com.music.spotui.di.Palette.extractAllFast(bitmap)?.mesh ?: artworkMeshColorsKotlinFallback(bitmap)

private data class ArtSwatch(val color: Color, val population: Int)

/**
 * Kotlin fallback for a build with no native extractor. Mirrors the Rust rules: hue families are
 * identified from the art's prominent swatches, small vivid details are not allowed to lead a
 * quadrant on their own, and a shortfall is filled with lightness variations of the art's own
 * colours instead of invented hues.
 */
private fun artworkMeshColorsKotlinFallback(bitmap: Bitmap): List<Color> {
    val w = bitmap.width
    val h = bitmap.height
    if (w < 2 || h < 2) return FallbackColors

    fun swatchesOf(left: Int, top: Int, right: Int, bottom: Int): List<ArtSwatch> =
        Palette.from(bitmap)
            .maximumColorCount(16)
            .setRegion(left, top, right, bottom)
            .generate()
            .swatches
            .map { ArtSwatch(Color(it.rgb), it.population) }
            .filter { it.population > 0 }
            .sortedByDescending { it.population }

    val all = swatchesOf(0, 0, w, h)
    if (all.isEmpty()) return FallbackColors

    val totalPx = w * h
    val identity = identityHues(all)
    fun coherent(c: Color): Boolean {
        val hsl = c.hsl()
        return hsl[1] < 0.14f || identity.isEmpty() || identity.any { hueGap(hsl[0], it) <= 24f }
    }

    fun pick(region: List<ArtSwatch>, areaPx: Int): Color {
        val floor = areaPx * 0.03f
        return region.firstOrNull { it.population >= floor && coherent(it.color) }?.color
            ?: region.firstOrNull { coherent(it.color) }?.color
            ?: all.firstOrNull { it.population >= totalPx * 0.015f && coherent(it.color) }?.color
            ?: all.firstOrNull { coherent(it.color) }?.color
            ?: all.first().color
    }

    val hw = w / 2
    val hh = h / 2
    val botStart = (h * 65 / 100).coerceIn(hh, h - 1)
    val quad = listOf(
        pick(swatchesOf(0, 0, hw, hh), hw * hh),
        pick(swatchesOf(hw, 0, w, hh), (w - hw) * hh),
        pick(swatchesOf(hw, botStart, w, h), (w - hw) * (h - botStart)),
        pick(swatchesOf(0, botStart, hw, h), hw * (h - botStart)),
    )
    val distinct = quad.distinctEnough()
    return if (distinct.size >= 4) distinct.take(4) else distinct.fillToFour()
}

/** Hue families that actually make up the artwork, weighted by population and saturation. */
private fun identityHues(swatches: List<ArtSwatch>): List<Float> {
    val weights = FloatArray(24)
    swatches.forEach { swatch ->
        val hsl = swatch.color.hsl()
        if (hsl[1] >= 0.14f && hsl[2] in 0.08f..0.90f) {
            weights[(hsl[0] / 15f).toInt() % 24] += swatch.population * (0.6f + hsl[1])
        }
    }
    val total = weights.sum()
    if (total <= 0f) return emptyList()
    val top = weights.indices.maxByOrNull { weights[it] } ?: return emptyList()
    val cut = total * 0.07f
    return weights.indices
        .filter { it == top || weights[it] >= cut }
        .map { it * 15f + 7.5f }
}

/** Drop near-duplicates, so the four blobs don't collapse into one wash. */
private fun List<Color>.distinctEnough(): List<Color> {
    val kept = mutableListOf<Color>()
    forEach { color -> if (kept.none { it.isCloseTo(color) }) kept += color }
    return kept
}

private fun Color.isCloseTo(other: Color): Boolean {
    val a = hsl()
    val b = other.hsl()
    return hueGap(a[0], b[0]) < 15f && abs(a[2] - b[2]) < 0.12f
}

private fun hueGap(a: Float, b: Float): Float = abs(a - b).let { min(it, 360f - it) }

/** Fill the empty slots from the art's own hue, varying only lightness. */
private fun List<Color>.fillToFour(): List<Color> {
    if (isEmpty()) return FallbackColors
    val out = toMutableList()
    var step = 1
    while (out.size < 4) {
        out += out[0].varyLightness(0.10f * step)
        step++
    }
    return out
}

private fun Color.varyLightness(delta: Float): Color {
    val hsl = hsl()
    hsl[2] = (hsl[2] + delta).coerceIn(0.16f, 0.48f)
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun Color.hsl(): FloatArray =
    FloatArray(3).also { ColorUtils.colorToHSL(toArgb(), it) }

/** Lift saturation a little and keep the mesh a dark version of the art, never oversaturated. */
private fun Color.tuned(): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    hsl[1] = (hsl[1] * 1.18f).coerceAtMost(1f)
    hsl[2] = hsl[2].coerceIn(0.16f, 0.36f)
    return Color(ColorUtils.HSLToColor(hsl))
}

private fun Color.dimmed(): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    hsl[2] = 0.10f
    return Color(ColorUtils.HSLToColor(hsl))
}
