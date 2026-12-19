package com.music.spotui.ui.look

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.PixelCopy
import android.view.Surface
import android.view.TextureView
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import com.music.spotui.di.COVER_DECODE_PX
import com.music.spotui.ui.components.spotifyImageUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val FRAME_EDGE = 96
private const val RETRY_MS = 30_000L

/** Small cached results from the actual sleeve or from the visible full-screen Canvas. */
internal object CanvasArtworkColors {
    private class Sample(val palette: MeshPalette?, val retryAt: Long = Long.MAX_VALUE)

    private val images = LruCache<String, Sample>(64)
    private val videos = LruCache<String, Sample>(16)
    private val imageRequests = HashMap<String, Deferred<MeshPalette?>>()
    private val videoRequests = HashSet<String>()
    private val videoRevision = mutableIntStateOf(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val analysisDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val neutral = MeshPalette(List(4) { Color(if (it % 2 == 0) 0xFF171717 else 0xFF222222) })

    @Composable
    fun rememberImage(url: String?, visible: Boolean, sleeve: Boolean = false): MeshPalette? {
        val context = LocalContext.current.applicationContext
        val key = remember(url) { url?.takeIf { it.isNotBlank() }?.let { spotifyImageUrl(it) ?: it } }
        val result = remember(key) { mutableStateOf(key?.let { images.get(it) }) }
        LaunchedEffect(key, visible) {
            if (!visible || key == null) return@LaunchedEffect
            result.value = Sample(loadImage(context, key))
        }
        val sample = result.value
        return if (sleeve && (key == null || sample != null)) sample?.palette ?: neutral else sample?.palette
    }

    /** Requests for the same resolved model share both the decode and the analysis. */
    @MainThread
    suspend fun loadImage(context: Context, key: String): MeshPalette? {
        images.get(key)?.takeIf { it.retryAt > SystemClock.elapsedRealtime() }?.let {
            return it.palette
        }
        val job = imageRequests[key] ?: scope.async(start = CoroutineStart.LAZY) {
            try {
                val glide = Glide.with(context.applicationContext)
                // Same software thumbnail as the cover tint loader. asBitmap also supplies
                // a single frame for Glide-supported animated images.
                val target = glide.asBitmap().load(key).disallowHardwareConfig()
                    .submit(COVER_DECODE_PX, COVER_DECODE_PX)
                val palette = try {
                    val bitmap = runInterruptible(Dispatchers.IO) { target.get() }
                    withContext(analysisDispatcher) { paletteFrom(bitmap) }
                } finally {
                    glide.clear(target)
                }
                images.put(key, Sample(palette))
                palette
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                images.put(key, Sample(null, SystemClock.elapsedRealtime() + RETRY_MS))
                null
            } finally {
                imageRequests.remove(key)
            }
        }.also { imageRequests[key] = it }
        return job.await()
    }

    @Composable
    fun rememberVideo(url: String?): MeshPalette? =
        remember(url, videoRevision.intValue) { url?.let { videos.get(it)?.palette } }

    fun needsVideoFrame(url: String): Boolean =
        url !in videoRequests && (videos.get(url)?.retryAt ?: 0L) <= SystemClock.elapsedRealtime()

    /** A single asynchronous copy of the existing video's surface, with no extra video decoder. */
    fun sampleVideo(url: String, texture: TextureView) {
        val source = texture.surfaceTexture ?: return
        if (!needsVideoFrame(url) || !videoRequests.add(url)) return
        val ratio = FRAME_EDGE.toFloat() / maxOf(texture.width, texture.height)
        val frame = Bitmap.createBitmap(
            (texture.width * ratio).roundToInt().coerceAtLeast(1),
            (texture.height * ratio).roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val surface = Surface(source)
        fun failed() {
            frame.recycle()
            videoRequests.remove(url)
            videos.put(url, Sample(null, SystemClock.elapsedRealtime() + RETRY_MS))
        }
        try {
            PixelCopy.request(surface, frame, { status ->
                surface.release()
                if (status == PixelCopy.SUCCESS) {
                    scope.launch {
                        val palette = try {
                            withContext(analysisDispatcher) { paletteFrom(frame, requireVisibleColor = true) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        } finally {
                            frame.recycle()
                            videoRequests.remove(url)
                        }
                        videos.put(url, Sample(palette))
                        videoRevision.intValue++
                    }
                } else {
                    failed()
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            surface.release()
            failed()
        }
    }

    fun clear() {
        images.evictAll()
        videos.evictAll()
        videoRevision.intValue++
    }
}

private fun paletteFrom(bitmap: Bitmap, requireVisibleColor: Boolean = false): MeshPalette? {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    return quantizeCanvasArtwork(pixels, width, height, requireVisibleColor)
}

private const val HUE_BINS = 24
private const val DARK_NEUTRAL = HUE_BINS
private const val LIGHT_NEUTRAL = HUE_BINS + 1
private const val PALETTE_BINS = HUE_BINS + 2

/** Population-based hue clusters, with separate neutral tones and four spatial regions. */
internal fun quantizeCanvasArtwork(
    pixels: IntArray,
    width: Int,
    height: Int,
    requireVisibleColor: Boolean = false,
): MeshPalette? {
    val global = IntArray(PALETTE_BINS)
    val counts = IntArray(4 * PALETTE_BINS)
    val red = IntArray(counts.size)
    val green = IntArray(counts.size)
    val blue = IntArray(counts.size)
    val hsl = FloatArray(3)
    var visible = 0
    var populated = 0
    // At most about 64 samples per side, whatever size Glide keeps in memory.
    val step = ((maxOf(width, height) + 63) / 64).coerceAtLeast(1)
    for (y in step / 2 until height step step) {
        for (x in step / 2 until width step step) {
            val pixel = pixels[y * width + x]
            if (pixel ushr 24 < 128) continue
            val r = pixel shr 16 and 255
            val g = pixel shr 8 and 255
            val b = pixel and 255
            val high = maxOf(r, g, b)
            val low = minOf(r, g, b)
            val neutral = if (high + low <= 108) DARK_NEUTRAL else LIGHT_NEUTRAL
            val hue = if (high - low >= 14) {
                ColorUtils.RGBToHSL(r, g, b, hsl)
                if (hsl[1] >= 0.13f) (hsl[0] / 15f).roundToInt() % HUE_BINS
                else neutral
            } else neutral
            val quadrant = if (y < height / 2) {
                if (x < width / 2) 0 else 1
            } else {
                if (x < width / 2) 3 else 2
            }
            val index = quadrant * PALETTE_BINS + hue
            global[hue]++
            counts[index]++
            red[index] += r
            green[index] += g
            blue[index] += b
            populated++
            if (high > 22) visible++
        }
    }
    if (populated == 0 || (requireVisibleColor && visible < populated * 0.04f)) return null

    fun previous(bin: Int) = (bin + HUE_BINS - 1) % HUE_BINS
    fun next(bin: Int) = (bin + 1) % HUE_BINS
    val chromatic = populated - global[DARK_NEUTRAL] - global[LIGHT_NEUTRAL]
    val minimumCoverage = maxOf(populated * 0.04f, chromatic * 0.13f)
    val accepted = BooleanArray(HUE_BINS) { bin ->
        global[bin] > 0 && global[previous(bin)] + global[bin] + global[next(bin)] >= minimumCoverage
    }

    val slots = IntArray(4) { slot ->
        val offset = slot * PALETTE_BINS
        var best = -1
        var bestScore = 0f
        for (bin in 0 until PALETTE_BINS) {
            if (bin < HUE_BINS && !accepted[bin]) continue
            val local = counts[offset + bin]
            val score = if (bin < HUE_BINS) local + global[bin] * 0.12f else local * 0.30f
            if (score > bestScore) {
                best = bin
                bestScore = score
            }
        }
        best
    }
    if (slots.none { it in 0 until HUE_BINS }) {
        // Very dark artwork can be mostly black while still carrying one meaningful accent.
        val dominant = (0 until HUE_BINS).filter { accepted[it] }.maxByOrNull { global[it] }
        if (dominant != null) {
            val slot = slots.indices.maxBy { counts[it * PALETTE_BINS + dominant] }
            slots[slot] = dominant
        }
    }

    return MeshPalette(List(4) { slot ->
        val best = slots[slot]
        if (best < 0) return@List Color(0xFF181818)
        var weight = 0
        var r = 0
        var g = 0
        var b = 0
        for (region in 0 until 4) {
            val index = region * PALETTE_BINS + best
            val multiplier = if (region == slot) 6 else 1
            weight += counts[index] * multiplier
            r += red[index] * multiplier
            g += green[index] * multiplier
            b += blue[index] * multiplier
        }
        ColorUtils.RGBToHSL(r / weight, g / weight, b / weight, hsl)
        hsl[1] = if (best >= HUE_BINS) 0f else (hsl[1] * 0.86f).coerceAtMost(0.80f)
        // Keep dark pigment visible but below the cover itself. A slight variation between
        // slots gives even single-hue artwork some shape as the original blobs orbit.
        hsl[2] = (hsl[2] * (if (slot % 2 == 0) 0.70f else 0.82f)).coerceIn(0.035f, 0.31f)
        Color(ColorUtils.HSLToColor(hsl))
    })
}
