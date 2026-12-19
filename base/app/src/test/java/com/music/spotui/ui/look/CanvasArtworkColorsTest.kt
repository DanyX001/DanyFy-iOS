package com.music.spotui.ui.look

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
import com.bumptech.glide.Glide
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasArtworkColorsTest {
    @Test
    fun `dark red and burnt orange art keeps its warm identity with a small teal detail`() {
        val pixels = IntArray(64 * 64) { index ->
            val x = index % 64
            val y = index / 64
            when {
                x < 5 && y < 5 -> 0xFF00D4B0
                x in 12..46 && y in 7..33 -> 0xFFAB5126
                x in 20..59 && y in 34..52 -> 0xFF5C1A16
                else -> 0xFF16100F
            }.toInt()
        }
        val colors = quantizeCanvasArtwork(pixels, 64, 64)!!.colors
        val colored = colors.map(::hsl).filter { it[1] > 0.15f }
        assertTrue(colored.any { it[0] in 12f..49f })
        assertTrue(colored.any { it[0] < 12f || it[0] > 345f })
        assertTrue(colored.all { it[0] in 0f..49f || it[0] > 345f })
        assertTrue(colors.any { hsl(it)[2] < 0.16f })
    }

    @Test
    fun `blue purple pink green and yellow stay in their original color families`() {
        val examples = mapOf(
            0xFF123EAA to 210f..235f,
            0xFF703090 to 275f..295f,
            0xFFDA4E98 to 320f..335f,
            0xFF227C40 to 130f..150f,
            0xFFE1BD37 to 42f..58f,
        )
        for ((argb, hueRange) in examples) {
            val pixels = IntArray(64 * 64) { if (it % 64 < 24) 0xFF101010.toInt() else argb.toInt() }
            val colors = quantizeCanvasArtwork(pixels, 64, 64)!!.colors.map(::hsl)
            assertTrue(colors.any { it[1] > 0.15f && it[0] in hueRange })
            assertTrue(colors.all { it[1] <= 0.15f || it[0] in hueRange })
            assertTrue(colors.all { it[2] <= 0.32f })
        }
    }

    @Test
    fun `monochrome stays neutral and major secondary colors survive`() {
        val gray = IntArray(64 * 64) { if (it % 64 < 32) 0xFF131313.toInt() else 0xFFF3F3F3.toInt() }
        assertTrue(quantizeCanvasArtwork(gray, 64, 64)!!.colors.all { hsl(it)[1] == 0f })
        val mixed = IntArray(64 * 64) { if (it % 64 < 32) 0xFFBA5428.toInt() else 0xFF2736AB.toInt() }
        val colors = quantizeCanvasArtwork(mixed, 64, 64)!!.colors.map(::hsl)
        assertTrue(colors.any { it[0] in 10f..35f })
        assertTrue(colors.any { it[0] in 220f..245f })
        assertNull(quantizeCanvasArtwork(IntArray(64 * 64), 64, 64))
        assertNull(quantizeCanvasArtwork(IntArray(64 * 64) { 0xFF070707.toInt() }, 64, 64, requireVisibleColor = true))
    }

    @Test
    fun `jpeg png and webp decode to the same warm family`() {
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        source.eraseColor(0xFFAC4120.toInt())
        try {
            for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP_LOSSLESS)) {
                val encoded = ByteArrayOutputStream().apply { assertTrue(source.compress(format, 90, this)) }.toByteArray()
                val bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
                try {
                    assertTrue(paletteOf(bitmap).colors.all { hsl(it)[0] in 7f..26f })
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun `animated gif supplies a stable representative frame through the bitmap loader`() {
        // Two frames, first burnt orange and then blue.
        val gif = Base64.getDecoder().decode(
            "R0lGODlhEAAQAPAAAK0/IgAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAPAAAACwAAAAAEAAQAAACDoSPqcvt" +
                "D6OctNqLsz4FACH5BAA8AAAALAAAAAAQABAAgCVIqwAAAAIOhI+py+0Po5y02ouzPgUAOw==",
        )
        val glide = Glide.with(RuntimeEnvironment.getApplication().applicationContext)
        val request = glide.asBitmap().load(gif).disallowHardwareConfig().submit(128, 128)
        try {
            val palette = CompletableFuture.supplyAsync { paletteOf(request.get(5, TimeUnit.SECONDS)) }
                .get(6, TimeUnit.SECONDS)
            assertTrue(palette.colors.all { hsl(it)[0] in 7f..26f })
        } finally {
            glide.clear(request)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `concurrent requests and later tracks reuse the palette for the same artwork`() = runTest {
        val application = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("canvas-cover", ".png", application.cacheDir)
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFFAC4120.toInt())
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val url = file.toURI().toString()
            val first = async { CanvasArtworkColors.loadImage(application, url) }
            val joined = async { CanvasArtworkColors.loadImage(application, url) }
            val palette = first.await()!!
            assertSame(palette, joined.await())
            file.delete()
            assertSame(palette, CanvasArtworkColors.loadImage(application, url))
        } finally {
            file.delete()
            CanvasArtworkColors.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `rapid track changes start from displayed colors and preserve orbit phase`() {
        fun palette(color: Color) = MeshPalette(List(4) { color })
        val motion = ArtworkMeshMotion(palette(Color.Red))
        motion.retarget(palette(Color.Blue), animated = true)
        motion.advance(350, orbit = true)
        val displayed = motion.colors.copyOf()
        val phase = motion.phase
        motion.retarget(palette(Color.Green), animated = true)
        assertArrayEquals(displayed, motion.colors)
        assertEquals(phase, motion.phase, 0f)
        motion.advance(700, orbit = true)
        assertTrue(motion.phase > phase)
        motion.retarget(palette(Color.Green), animated = true)
        motion.advance(700, orbit = false)
        assertFalse(motion.isMorphing)
        assertTrue(motion.colors.all { it == 0xFF00FF00.toInt() })
        motion.retarget(palette(Color.Blue), animated = false)
        assertFalse(motion.isMorphing)
        assertTrue(motion.colors.all { it == 0xFF0000FF.toInt() })
    }

    @Test
    fun `canvas draws a continuous base and tints the existing soft sprites`() {
        val renderer = NowPlayingMeshRenderer()
        val bitmap = Bitmap.createBitmap(144, 240, Bitmap.Config.ARGB_8888)
        try {
            val palette = MeshPalette(List(4) { Color(0xFF65251B) })
            renderer.draw(Canvas(bitmap), 144f, 240f, ArtworkMeshMotion(palette))
            val corner = bitmap.getPixel(0, 0)
            val sprite = bitmap.getPixel(50, 60)
            assertEquals(255, corner ushr 24)
            assertTrue((corner shr 16 and 255) > (corner and 255))
            assertTrue((sprite shr 16 and 255) > (corner shr 16 and 255))
        } finally {
            bitmap.recycle()
        }
    }

    private fun hsl(color: Color): FloatArray = FloatArray(3).also {
        ColorUtils.RGBToHSL((color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt(), it)
    }

    private fun paletteOf(bitmap: Bitmap): MeshPalette {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return quantizeCanvasArtwork(pixels, bitmap.width, bitmap.height)!!
    }
}
