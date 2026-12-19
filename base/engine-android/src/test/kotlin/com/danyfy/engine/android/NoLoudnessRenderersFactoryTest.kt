package com.danyfy.engine.android

import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.danyfy.engine.Http
import com.danyfy.engine.HttpRequest
import com.danyfy.engine.HttpResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoLoudnessRenderersFactoryTest {

    @Test
    fun aacDecoderRetriesWithTheOriginalConfigurationWhenTheHigherRateIsRejected() {
        val key = MediaFormat.KEY_OPERATING_RATE
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setSampleRate(44_100).setChannelCount(2).build()
        val codec = MediaCodecInfo.newInstance(
            "test.aac", MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_AAC, null, true, false, false, false, false,
        )
        val configuration = MediaCodecAdapter.Configuration.createForAudioDecoding(
            codec, MediaFormat(), format, null, null,
        )
        val adapter = Proxy.newProxyInstance(
            MediaCodecAdapter::class.java.classLoader, arrayOf(MediaCodecAdapter::class.java),
        ) { _, method, _ -> error("Unexpected adapter call: ${method.name}") } as MediaCodecAdapter
        val attempts = mutableListOf<MediaCodecAdapter.Configuration>()
        val factory = AacCodecFactory { request ->
            attempts += request
            if (attempts.size == 1) throw IllegalArgumentException("Operating rate unsupported")
            adapter
        }

        assertSame(adapter, factory.createAdapter(configuration))
        assertEquals(listOf(176_400f, 0f), attempts.map { it.mediaFormat.getFloat(key, 0f) })
        assertEquals(0, attempts.first().mediaFormat.getInteger(MediaFormat.KEY_PRIORITY, -1))
        assertSame(configuration, attempts.last())
        assertSame(format, attempts.first().format)
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val f = runCatching { cls.getDeclaredField(name) }.getOrNull()
            if (f != null) {
                f.isAccessible = true
                return f.get(target)
            }
            cls = cls.superclass
        }
        error("Field '$name' not found on ${target.javaClass.name}")
    }

    private fun buildAudio(factory: DefaultRenderersFactory): ArrayList<Renderer> {
        val ctx = RuntimeEnvironment.getApplication()
        val sink = DefaultAudioSink.Builder(ctx).build()
        val out = ArrayList<Renderer>()
        val m = factory.javaClass.getMethod(
            "createRenderers",
            Handler::class.java,
            androidx.media3.exoplayer.video.VideoRendererEventListener::class.java,
            AudioRendererEventListener::class.java,
            androidx.media3.exoplayer.text.TextOutput::class.java,
            androidx.media3.exoplayer.metadata.MetadataOutput::class.java,
        )
        // Directly invoke protected buildAudioRenderers to inspect built audio renderers and AudioSink binding.
        val buildMethod = DefaultRenderersFactory::class.java.getDeclaredMethod(
            "buildAudioRenderers",
            android.content.Context::class.java,
            Int::class.javaPrimitiveType,
            MediaCodecSelector::class.java,
            Boolean::class.javaPrimitiveType,
            AudioSink::class.java,
            Handler::class.java,
            AudioRendererEventListener::class.java,
            ArrayList::class.java,
        ).apply { isAccessible = true }
        val mode = readField(factory, "extensionRendererMode") as Int
        val fallback = readField(factory, "enableDecoderFallback") as Boolean
        buildMethod.invoke(
            factory,
            ctx,
            mode,
            MediaCodecSelector.DEFAULT,
            fallback,
            sink,
            Handler(Looper.getMainLooper()),
            object : AudioRendererEventListener {},
            out,
        )
        assertNotNull(m)
        return out
    }

    @Test
    fun disablesSdk35LoudnessCodecControllerAcrossModesAndMedia3DrmPlayer() {
        val ctx = RuntimeEnvironment.getApplication()

        // Baseline: stock DefaultRenderersFactory on SDK 35 creates a LoudnessCodecController.
        val stockAudio = buildAudio(DefaultRenderersFactory(ctx)).filterIsInstance<MediaCodecAudioRenderer>().single()
        assertNotNull(readField(stockAudio, "loudnessCodecController"))

        // Safe factory omits LoudnessCodecController with extensions OFF and ON.
        val safeOff = buildAudio(NoLoudnessRenderersFactory(ctx))
        val rendererOff = safeOff.filterIsInstance<MediaCodecAudioRenderer>().single()
        assertNull(readField(rendererOff, "loudnessCodecController"))

        val factoryOn = NoLoudnessRenderersFactory(ctx).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        }
        val safeOn = buildAudio(factoryOn)
        assertEquals(1, safeOn.filterIsInstance<MediaCodecAudioRenderer>().size)
        val rendererOn = safeOn.filterIsInstance<MediaCodecAudioRenderer>().single()
        assertNull(readField(rendererOn, "loudnessCodecController"))

        // Verify Media3DrmPlayer's internal Renderers + MirrorAudioRenderer inherits the null controller.
        val http = object : Http {
            override suspend fun request(request: HttpRequest) = HttpResponse(404, emptyMap(), ByteArray(0))
        }
        val drmPlayer = Media3DrmPlayer(
            context = ctx,
            http = http,
            privacyMode = false,
            looper = Looper.getMainLooper(),
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val mirror = readField(drmPlayer, "audioRenderer") as MirrorAudioRenderer
            val audible = readField(mirror, "audible") as MediaCodecAudioRenderer
            assertNull(readField(audible, "loudnessCodecController"))
            assertTrue(readField(audible, "audioSink") != null)
        } finally {
            drmPlayer.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
