package com.danyfy.engine.android

import android.media.MediaCodec
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.source.MediaSource
import com.danyfy.engine.EngineException
import com.danyfy.engine.Http
import com.danyfy.engine.HttpRequest
import com.danyfy.engine.HttpResponse
import com.danyfy.engine.LicenceChannel
import com.danyfy.engine.PlayableMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Media3DrmPlayerRegressionTest {
    private val noopHttp = object : Http {
        override suspend fun request(request: HttpRequest): HttpResponse = HttpResponse(404, emptyMap(), ByteArray(0))
    }

    private lateinit var player: Media3DrmPlayer

    @Before
    fun setUp() {
        Media3DrmPlayer.sharedLicenceTraffic.reset()
        player = Media3DrmPlayer(
            context = RuntimeEnvironment.getApplication(),
            http = noopHttp,
            privacyMode = false,
            looper = Looper.getMainLooper(),
        )
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        player.release()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun media(fileId: String, segments: List<PlayableMedia.Segment> = emptyList()) = PlayableMedia(
        trackUri = "spotify:track:$fileId",
        fileId = fileId,
        format = 10,
        codec = "mp4a.40.2",
        bitrate = 128_000,
        cdnUrls = listOf("https://cdn.example/$fileId"),
        cdnHeaders = emptyMap(),
        initRange = 0L..99L,
        firstSegmentOffset = 100L,
        timescale = 44_100,
        segments = segments,
        widevinePssh = null,
        durationMs = 1_000L,
        gainDb = null,
        expiresAtMs = Long.MAX_VALUE,
    )

    private fun fieldValue(target: Any, name: String): Any? {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(target)
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.set(target, value)
    }

    @Test
    fun streamingRebuildsAWiderReserveAfterBufferDepletion() {
        val exo = checkNotNull(fieldValue(player, "exo"))
        val internal = checkNotNull(fieldValue(exo, "internalPlayer"))
        val loadControl = fieldValue(internal, "loadControl") as LoadControl
        val playerId = PlayerId.UNSET

        fun canPlay(bufferedMs: Long, rebuffering: Boolean): Boolean = loadControl.shouldStartPlayback(
            LoadControl.Parameters(
                playerId, Timeline.EMPTY, MediaSource.MediaPeriodId("audio"),
                0L, bufferedMs * 1_000, 1f, true, rebuffering, C.TIME_UNSET, C.TIME_UNSET,
            ),
        )

        assertFalse(canPlay(749, rebuffering = false))
        assertTrue(canPlay(750, rebuffering = false))
        assertFalse(canPlay(2_999, rebuffering = true))
        assertTrue(canPlay(3_000, rebuffering = true))
    }

    @Test
    fun pcmStartThresholdStartsQuicklyWhileDeepBufferFillsBehindIt() {
        assertEquals(12_000, PcmAudioOutput.startThresholdFrames(48_000, 96_000))
        assertEquals(11_025, PcmAudioOutput.startThresholdFrames(44_100, 88_200))
        assertEquals(8_000, PcmAudioOutput.startThresholdFrames(48_000, 8_000))
        assertEquals(1, PcmAudioOutput.startThresholdFrames(48_000, 0))
    }

    @Test
    fun pcmQueueFitsTwoCrossfadeTracksInAudioFlingerHeapAndUsesDeepBufferOnlyForPcm() {
        val sampleRate = 48_000
        val frameSize = 4
        val prevCrossfade = PcmAudioOutput.crossfadeActive
        try {
            PcmAudioOutput.crossfadeActive = true
            val crossfadeBytes = PcmAudioOutput.bufferSizeProvider.getBufferSizeInBytes(
                16_384, C.ENCODING_PCM_16BIT, DefaultAudioSink.OUTPUT_MODE_PCM,
                frameSize, sampleRate, androidx.media3.common.Format.NO_VALUE, 1.0,
            )
            assertTrue("crossfade AudioTrack should be at least 2.4s on SDK 35", crossfadeBytes >= (2.4 * sampleRate * frameSize).toInt())
            assertTrue("two crossfade AudioTracks must fit inside AudioFlinger's 1 MB shared heap", crossfadeBytes * 2 < 1_048_576)

            PcmAudioOutput.crossfadeActive = false
            val singleBytes = PcmAudioOutput.bufferSizeProvider.getBufferSizeInBytes(
                16_384, C.ENCODING_PCM_16BIT, DefaultAudioSink.OUTPUT_MODE_PCM,
                frameSize, sampleRate, androidx.media3.common.Format.NO_VALUE, 1.0,
            )
            assertTrue("single-track AudioTrack should expand to 3.6s on SDK 35", singleBytes >= (3.6 * sampleRate * frameSize).toInt())
            assertTrue("single-track AudioTrack must fit inside AudioFlinger's 1 MB shared heap", singleBytes < 1_048_576)
            assertEquals(sampleRate / 4, PcmAudioOutput.startThresholdFrames(sampleRate, singleBytes / frameSize))
            val bytes = crossfadeBytes

            assertTrue(
                PcmAudioOutput.shouldUseDeepBuffer(
                    androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig(
                        C.ENCODING_PCM_16BIT, sampleRate, android.media.AudioFormat.CHANNEL_OUT_STEREO,
                        /* tunneling = */ false, /* offload = */ false, bytes,
                    ),
                ),
            )
            assertFalse(
                PcmAudioOutput.shouldUseDeepBuffer(
                    androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig(
                        C.ENCODING_PCM_16BIT, sampleRate, android.media.AudioFormat.CHANNEL_OUT_STEREO,
                        /* tunneling = */ false, /* offload = */ true, bytes,
                    ),
                ),
            )
            assertFalse(
                PcmAudioOutput.shouldUseDeepBuffer(
                    androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig(
                        C.ENCODING_PCM_16BIT, sampleRate, android.media.AudioFormat.CHANNEL_OUT_STEREO,
                        /* tunneling = */ true, /* offload = */ false, bytes,
                    ),
                ),
            )
            assertFalse(
                PcmAudioOutput.shouldUseDeepBuffer(
                    androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig(
                        C.ENCODING_AAC_LC, sampleRate, android.media.AudioFormat.CHANNEL_OUT_STEREO,
                        /* tunneling = */ false, /* offload = */ false, bytes,
                    ),
                ),
            )
        } finally {
            PcmAudioOutput.crossfadeActive = prevCrossfade
        }
    }

    @Test
    fun widevineDefaultsToSoftwareL3AndOnlyFallsBackOnCdmOrLicenceRejections() {
        assertEquals(true, fieldValue(player, "useL3"))

        val provisioningErr = PlaybackException(
            "Provisioning failed",
            IllegalStateException("CDM provisioning error"),
            PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
        )
        assertTrue(isDrmSecurityLevelFailure(provisioningErr))

        val licenceRefused = PlaybackException(
            "Licence refused",
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0L, EngineException.HttpStatus("https://sp/lic", 403, "denied")),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        assertTrue(isDrmSecurityLevelFailure(licenceRefused))

        // Transient rate-limit, auth, cancellation, network timeout, or expired key must NOT downgrade to L1.
        val rateLimited = PlaybackException(
            "Rate limited",
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0L, EngineException.RateLimited("https://sp/lic", 1_000L)),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        assertFalse(isDrmSecurityLevelFailure(rateLimited))

        val unauthorized = PlaybackException(
            "Auth expired",
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0L, EngineException.Unauthorized("https://sp/lic")),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        assertFalse(isDrmSecurityLevelFailure(unauthorized))

        val timedOut = PlaybackException(
            "Timeout",
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0L, java.net.SocketTimeoutException("read timed out")),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        assertFalse(isDrmSecurityLevelFailure(timedOut))

        val cancelled = PlaybackException(
            "Cancelled",
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0L, CancelledAudioException("cancelled", null, "f1")),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        assertFalse(isDrmSecurityLevelFailure(cancelled))

        val missingKey = PlaybackException(
            "Missing key",
            MediaCodec.CryptoException(MediaCodec.CryptoException.ERROR_NO_KEY, "no key"),
            PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
        )
        assertFalse(isDrmSecurityLevelFailure(missingKey))

        // Invoking retryWithoutL3 on an active track switches useL3 -> false once and never repeats.
        val activeItem = CdnItem(media("l3Fallback"), noopHttp) {}
        setField(player, "current", activeItem)
        val retryMethod = Media3DrmPlayer::class.java.getDeclaredMethod("retryWithoutL3", PlaybackException::class.java)
            .apply { isAccessible = true }
        assertEquals(true, retryMethod.invoke(player, provisioningErr))
        assertEquals(false, fieldValue(player, "useL3"))
        assertEquals(false, retryMethod.invoke(player, provisioningErr))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun outputClockWaitsForSoundAndIgnoresReportsFromThePreviousPosition() {
        val clock = AudioOutputClock()
        clock.activate(clock.expect("song", 1_000))
        repeat(5) { clock.record(1_016) }
        assertFalse(clock.started())
        assertEquals(1_000L, clock.positionMs("song"))

        clock.record(1_026)
        assertTrue(clock.started())
        repeat(80) { clock.record(1_026) }
        assertEquals(1_026L, clock.positionMs("song"))

        val seek = clock.expect("song", 900)
        clock.record(1_040)
        assertEquals(900L, clock.positionMs("song"))
        assertFalse(clock.started())
        clock.activate(seek)
        clock.record(900)
        clock.record(910)
        assertEquals(910L, clock.positionMs("song"))
        assertTrue(clock.started())
    }

    @Test
    fun preparingAnUnconfirmedSelectionKeepsTheCurrentLoadAlive() {
        val reading = CountDownLatch(1)
        val releaseBytes = CompletableDeferred<Unit>()
        val payload = byteArrayOf(1, 2, 3)
        val active = CdnItem(media("current"), object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                reading.countDown()
                releaseBytes.await()
                return HttpResponse(206, emptyMap(), payload)
            }
        }) {}
        setField(player, "current", active)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val read = executor.submit<ByteArray> { runBlocking { active.fetchChunk(0L) } }
            assertTrue(reading.await(3, TimeUnit.SECONDS))
            player.prepareSwitch(keepPreloadedFileId = null)
            assertFalse(active.isCancelled)
            releaseBytes.complete(Unit)
            assertArrayEquals(payload, read.get(3, TimeUnit.SECONDS))
        } finally {
            active.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun drmKeepaliveDisabledSoRapidSkipsReleaseCdmSessionsImmediately() {
        val drm = fieldValue(player, "drm") as DefaultDrmSessionManager
        val keepaliveMs = DefaultDrmSessionManager::class.java.getDeclaredField("sessionKeepaliveMs").run {
            isAccessible = true
            getLong(drm)
        }
        assertEquals(C.TIME_UNSET, keepaliveMs)
    }

    @Test
    fun loadDoesNotCancelSameFileIdInFlightLicenceButCancelsDifferentTrack() {
        val drm = fieldValue(player, "drm") as DefaultDrmSessionManager
        val callback = DefaultDrmSessionManager::class.java.getDeclaredField("callback").run {
            isAccessible = true
            get(drm) as MediaDrmCallback
        }

        val firstStarted = CountDownLatch(1)
        val releaseFirst = CompletableDeferred<ByteArray>()
        val firstChannel = object : LicenceChannel {
            override suspend fun licence(challenge: ByteArray): ByteArray {
                firstStarted.countDown()
                return releaseFirst.await()
            }
            override suspend fun serviceCertificate(): ByteArray = ByteArray(0)
        }

        setField(player, "licence", firstChannel)
        setField(player, "pendingLicenceFileId", "fileB")

        val pool = Executors.newSingleThreadExecutor()
        try {
            val resultRef = AtomicReference<ByteArray?>()
            val errorRef = AtomicReference<Throwable?>()
            val doneFirst = CountDownLatch(1)
            pool.submit {
                try {
                    resultRef.set(callback.executeKeyRequest(C.WIDEVINE_UUID, ExoMediaDrm.KeyRequest(byteArrayOf(1, 2, 3), "")))
                } catch (t: Throwable) {
                    errorRef.set(t)
                } finally {
                    doneFirst.countDown()
                }
            }

            assertTrue("licence request did not start", firstStarted.await(3, TimeUnit.SECONDS))
            // Promoting preloaded fileB to load must NOT cancel fileB's own in-flight licence job.
            player.load(media("fileB"), 0L, true, firstChannel)
            val expected = byteArrayOf(9, 8, 7)
            releaseFirst.complete(expected)
            assertTrue("licence request did not finish", doneFirst.await(3, TimeUnit.SECONDS))
            assertEquals(null, errorRef.get())
            assertArrayEquals(expected, resultRef.get())

            // Starting a second request for fileB then loading fileC MUST cancel fileB's request promptly.
            val secondStarted = CountDownLatch(1)
            val hungSecond = CompletableDeferred<ByteArray>()
            val secondChannel = object : LicenceChannel {
                override suspend fun licence(challenge: ByteArray): ByteArray {
                    secondStarted.countDown()
                    return hungSecond.await()
                }
                override suspend fun serviceCertificate(): ByteArray = ByteArray(0)
            }
            setField(player, "licence", secondChannel)
            setField(player, "pendingLicenceFileId", "fileB")

            val secondErr = AtomicReference<Throwable?>()
            val doneSecond = CountDownLatch(1)
            pool.submit {
                try {
                    callback.executeKeyRequest(C.WIDEVINE_UUID, ExoMediaDrm.KeyRequest(byteArrayOf(4, 5, 6), ""))
                } catch (t: Throwable) {
                    secondErr.set(t)
                } finally {
                    doneSecond.countDown()
                }
            }
            assertTrue("second licence request did not start", secondStarted.await(3, TimeUnit.SECONDS))
            player.load(media("fileC"), 0L, true, secondChannel)
            assertTrue("superseded licence request was not cancelled", doneSecond.await(3, TimeUnit.SECONDS))
            val cancelCause = generateSequence<Throwable>(secondErr.get()) { it.cause }
                .filterIsInstance<CancelledAudioException>()
                .firstOrNull()
            assertEquals("fileB", cancelCause?.fileId)
        } finally {
            shadowOf(Looper.getMainLooper()).idle()
            pool.shutdownNow()
        }
    }

    @Test
    fun missingKeyRecoveryRecognizesTheCodecErrorThroughMedia3() {
        val missing = MediaCodec.CryptoException(MediaCodec.CryptoException.ERROR_NO_KEY, "requested key has not been loaded")
        val failure = PlaybackException(
            "DRM system error",
            IllegalStateException("decoder failed", missing),
            PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
        )
        assertTrue(isMissingDrmKey(failure))
        assertFalse(isMissingDrmKey(PlaybackException(
            "DRM licence acquisition failed",
            null,
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )))
    }

    @Test
    fun causeChainPreservesNestedRateLimitAndOnlySuppressesStaleTrackCancellations() {
        val cbError = MediaDrmCallbackException(
            DataSpec(Uri.EMPTY),
            Uri.EMPTY,
            emptyMap(),
            0L,
            EngineException.RateLimited("https://spclient/widevine-license", 2_000L),
        )
        val wrapped = PlaybackException(
            "Media3 DRM failure",
            IllegalStateException("drm session error", cbError),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        val why = formatPlaybackErrorCause(wrapped)
        assertTrue("expected RateLimited in '$why'", "RateLimited" in why)
        assertTrue("expected 429 in '$why'", "429" in why)

        val liveItemB = CdnItem(media("fileB"), noopHttp) {}
        val errFromA = PlaybackException(
            "stale cancel",
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0L, CancelledAudioException("licence cancelled", null, "fileA")),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        assertTrue(isSupersededPlaybackError(loadsPending = 0, current = liveItemB, error = errFromA))

        val errFromLiveB = PlaybackException(
            "live cancel",
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0L, CancelledAudioException("licence cancelled", null, "fileB")),
            PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        )
        assertFalse(isSupersededPlaybackError(loadsPending = 0, current = liveItemB, error = errFromLiveB))

        liveItemB.cancel()
        assertTrue(isSupersededPlaybackError(loadsPending = 0, current = liveItemB, error = errFromLiveB))
    }

    @Test
    fun rapidLoadCancelsBlockedCertificateFetchAndDeliversEventsWithoutPendingSuppression() {
        val privacyPlayer = Media3DrmPlayer(
            context = RuntimeEnvironment.getApplication(),
            http = noopHttp,
            privacyMode = true,
            looper = Looper.getMainLooper(),
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val pausedLatch = CountDownLatch(1)
            privacyPlayer.setListener { ev ->
                if (ev is com.danyfy.engine.PlayerEvent.Paused) pausedLatch.countDown()
            }

            val certStarted = CountDownLatch(1)
            val hungCert = CompletableDeferred<ByteArray>()
            val hangingChannel = object : LicenceChannel {
                override suspend fun licence(challenge: ByteArray): ByteArray = ByteArray(0)
                override suspend fun serviceCertificate(): ByteArray {
                    certStarted.countDown()
                    return hungCert.await()
                }
            }
            val quickCertStarted = CountDownLatch(1)
            val quickChannel = object : LicenceChannel {
                override suspend fun licence(challenge: ByteArray): ByteArray = ByteArray(0)
                override suspend fun serviceCertificate(): ByteArray {
                    quickCertStarted.countDown()
                    return ByteArray(0)
                }
            }

            privacyPlayer.load(media("fileA"), 0L, true, hangingChannel)
            assertTrue("certificate fetch did not start", certStarted.await(2, TimeUnit.SECONDS))

            val t0 = System.currentTimeMillis()
            // Rapidly skipping to fileB must abort fileA's 3s cert wait immediately and unsuppress events before prepare().
            privacyPlayer.load(media("fileB"), 0L, true, quickChannel)
            assertTrue("second load stalled behind superseded cert wait", quickCertStarted.await(1500, TimeUnit.MILLISECONDS))

            val deadline = System.currentTimeMillis() + 1_500L
            while (System.currentTimeMillis() < deadline &&
                (fieldValue(privacyPlayer, "current") == null ||
                    (fieldValue(privacyPlayer, "loadsPending") as java.util.concurrent.atomic.AtomicInteger).get() != 0)
            ) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            val elapsedMs = System.currentTimeMillis() - t0
            assertTrue("rapid load stalled behind superseded cert wait (${elapsedMs}ms)", elapsedMs < 2_000L)
            assertEquals(0, (fieldValue(privacyPlayer, "loadsPending") as java.util.concurrent.atomic.AtomicInteger).get())

            // Even while exo hasn't reached READY yet, Paused/events must deliver immediately once loadsPending == 0.
            privacyPlayer.pause()
            val pauseDeadline = System.currentTimeMillis() + 1_000L
            while (System.currentTimeMillis() < pauseDeadline && pausedLatch.count > 0) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(0L, pausedLatch.count)
        } finally {
            privacyPlayer.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun dedicatedAudioPlaybackLooperAndAsyncCodecConfiguredWhenLooperOmitted() {
        val devicePlayer = Media3DrmPlayer(
            context = RuntimeEnvironment.getApplication(),
            http = noopHttp,
            privacyMode = false,
            looper = null,
        )
        try {
            val deadline = System.currentTimeMillis() + 3_000L
            var exo: androidx.media3.exoplayer.ExoPlayer? = null
            while (System.currentTimeMillis() < deadline && exo == null) {
                exo = runCatching {
                    fieldValue(devicePlayer, "exo") as? androidx.media3.exoplayer.ExoPlayer
                }.getOrNull()
                if (exo == null) Thread.sleep(10)
            }
            val playerInstance = requireNotNull(exo) { "Media3DrmPlayer did not initialize ExoPlayer" }
            val appHandler = fieldValue(devicePlayer, "handler") as android.os.Handler
            val controlThread = fieldValue(devicePlayer, "thread") as android.os.HandlerThread
            val playbackThread = fieldValue(devicePlayer, "playbackThread") as android.os.HandlerThread

            assertEquals("engine-playback", playbackThread.name)
            assertEquals(playbackThread.looper, playerInstance.playbackLooper)
            assertTrue("playbackLooper must differ from client app looper", playerInstance.playbackLooper !== appHandler.looper)
            assertEquals(android.os.Process.THREAD_PRIORITY_AUDIO, controlThread.threadId.let { android.os.Process.getThreadPriority(it) })
            assertEquals(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO, playbackThread.threadId.let { android.os.Process.getThreadPriority(it) })
            val internal = checkNotNull(fieldValue(playerInstance, "internalPlayer"))
            assertEquals(true, fieldValue(internal, "dynamicSchedulingEnabled"))

            val renderersCls = Media3DrmPlayer::class.java.declaredClasses.first { it.simpleName == "Renderers" }
            val ctor = renderersCls.getDeclaredConstructor(Media3DrmPlayer::class.java).apply { isAccessible = true }
            val renderers = ctor.newInstance(devicePlayer)
            val codecFactoryMethod = renderersCls.getDeclaredMethod("getCodecAdapterFactory").apply { isAccessible = true }
            val codecFactory = codecFactoryMethod.invoke(renderers) as androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
            val asyncModeField = codecFactory.javaClass.getDeclaredField("asynchronousMode").apply { isAccessible = true }
            assertEquals(1, asyncModeField.getInt(codecFactory))
        } finally {
            devicePlayer.release()
        }
    }

    @Test
    fun prepareSwitchKeepsCurrentItemAliveAndRestoreFadeOutRestoresVolume() {
        val dummyLicence = object : LicenceChannel {
            override suspend fun licence(challenge: ByteArray): ByteArray = ByteArray(0)
            override suspend fun serviceCertificate(): ByteArray = ByteArray(0)
        }
        player.load(media("fileA"), 0L, true, dummyLicence)
        val deadline = System.currentTimeMillis() + 1_500L
        while (System.currentTimeMillis() < deadline && fieldValue(player, "current") == null) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val activeItem = requireNotNull(fieldValue(player, "current") as? CdnItem) { "current item not loaded" }

        player.prepareSwitch(keepPreloadedFileId = "otherPreload", fadeOutMs = 120L)
        val fadeDeadline = System.currentTimeMillis() + 1_500L
        while (System.currentTimeMillis() < fadeDeadline && !(fieldValue(player, "singleFadeActive") as Boolean)) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertFalse("prepareSwitch must not cancel active playing CdnItem", activeItem.isCancelled)
        assertEquals(0.02f, fieldValue(player, "singleFadeTo") as Float, 0.001f)

        player.restoreFadeOut()
        val restoreDeadline = System.currentTimeMillis() + 1_500L
        while (System.currentTimeMillis() < restoreDeadline && (fieldValue(player, "singleFadeActive") as Boolean)) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertFalse("restoreFadeOut must clear fade-out attenuation", fieldValue(player, "singleFadeActive") as Boolean)
        assertEquals(1f, fieldValue(player, "singleFadeGain") as Float, 0.001f)
    }

    @Test
    fun repeatedWarmMediaAndImmediateLoadDoNotCancelOrRefetchWarmedChunks() {
        val requests = java.util.concurrent.atomic.AtomicInteger(0)
        val firstInitFetched = CountDownLatch(1)
        val countingHttp = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                requests.incrementAndGet()
                firstInitFetched.countDown()
                return HttpResponse(206, emptyMap(), ByteArray(100) { 0x42 })
            }
        }
        val warmPlayer = Media3DrmPlayer(
            context = RuntimeEnvironment.getApplication(),
            http = countingHttp,
            privacyMode = false,
            looper = Looper.getMainLooper(),
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val dummyLicence = object : LicenceChannel {
                override suspend fun licence(challenge: ByteArray): ByteArray = ByteArray(0)
                override suspend fun serviceCertificate(): ByteArray = ByteArray(0)
            }
            val itemMedia = media("warmOnce", segments = listOf(PlayableMedia.Segment(100L..199L, 0L, 441_000L)))
            warmPlayer.warmMedia(itemMedia, dummyLicence)
            assertTrue("initial warm fetch did not start", firstInitFetched.await(2, TimeUnit.SECONDS))
            // Second warmMedia for the same track (commitLoaded right after replaceState) must reuse it.
            warmPlayer.warmMedia(itemMedia, dummyLicence)
            @Suppress("UNCHECKED_CAST")
            val itemsMap = fieldValue(warmPlayer, "items") as Map<String, CdnItem>
            val warmedItem = requireNotNull(itemsMap["danyfy-cdn://audio/warmOnce"])
            assertFalse("repeated warmMedia must not cancel the active CdnItem", warmedItem.isCancelled)

            warmPlayer.load(itemMedia, 0L, true, dummyLicence)
            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline && fieldValue(warmPlayer, "current") == null) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(warmedItem, fieldValue(warmPlayer, "current"))
            assertFalse("promoting warmed CdnItem to load must not cancel it", warmedItem.isCancelled)
        } finally {
            warmPlayer.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun drmLoadErrorHandlingPolicyNeverRetriesCancelledOrPreload429AndBacksOffActive429() {
        val policy = DrmLoadErrorHandlingPolicy()
        fun info(ex: java.io.IOException, errorCount: Int): androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo {
            val loadEvent = androidx.media3.exoplayer.source.LoadEventInfo(
                1L,
                androidx.media3.datasource.DataSpec(android.net.Uri.EMPTY),
                0L,
            )
            val mediaLoad = androidx.media3.exoplayer.source.MediaLoadData(C.DATA_TYPE_DRM)
            return androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo(loadEvent, mediaLoad, ex, errorCount)
        }

        val cancelled = CancelledAudioException("cancelled", fileId = "f1")
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(cancelled, 1)))

        val rateLimit = EngineException.RateLimited("https://spclient/widevine-license/v1/audio/license", 1_000L)
        val preload429 = PreloadLicenceRateLimitedException("preload-file", rateLimit)
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(preload429, 1)))

        val unauthorized = java.io.IOException("auth", EngineException.Unauthorized("https://spclient/license"))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(unauthorized, 1)))

        val forbidden = java.io.IOException("403", EngineException.HttpStatus("https://spclient/license", 403, "refused"))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(forbidden, 1)))

        val active429 = java.io.IOException("429", rateLimit)
        assertEquals(5_000L, policy.getRetryDelayMsFor(info(active429, 1)))
        assertEquals(7_000L, policy.getRetryDelayMsFor(info(active429, 2)))
        assertEquals(9_000L, policy.getRetryDelayMsFor(info(active429, 3)))
        assertEquals(11_000L, policy.getRetryDelayMsFor(info(active429, 4)))
        assertEquals(13_000L, policy.getRetryDelayMsFor(info(active429, 5)))
        assertEquals(15_000L, policy.getRetryDelayMsFor(info(active429, 6)))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(active429, 7)))

        val longRetryAfter = java.io.IOException(
            "429",
            EngineException.RateLimited("https://spclient/license", 12_000L),
        )
        assertEquals(12_000L, policy.getRetryDelayMsFor(info(longRetryAfter, 1)))

        val hugeRetryAfter = java.io.IOException(
            "429",
            EngineException.RateLimited("https://spclient/license", 60_000L),
        )
        assertEquals(30_000L, policy.getRetryDelayMsFor(info(hugeRetryAfter, 1)))
    }

    @Test
    fun backgroundPreloadLicenceNeverCancelsActiveTrackLicenceAndSkipsDuringRateLimit() {
        val activeStarted = CountDownLatch(1)
        val releaseActive = CountDownLatch(1)
        val activeCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val preloadCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val channel = object : LicenceChannel {
            override suspend fun licence(challenge: ByteArray): ByteArray {
                return when (challenge.firstOrNull()?.toInt()) {
                    1 -> {
                        activeCalls.incrementAndGet()
                        activeStarted.countDown()
                        assertTrue(releaseActive.await(3, TimeUnit.SECONDS))
                        byteArrayOf(0x7F)
                    }
                    2 -> {
                        preloadCalls.incrementAndGet()
                        throw EngineException.RateLimited("https://spclient/widevine-license/v1/audio/license", 1_000L)
                    }
                    else -> {
                        preloadCalls.incrementAndGet()
                        byteArrayOf(0x11)
                    }
                }
            }

            override suspend fun serviceCertificate(): ByteArray = ByteArray(0)
        }

        // Wire player state: active track = "active-file", current preload target = "preload-file".
        val activeField = Media3DrmPlayer::class.java.getDeclaredField("loadingFileId").apply { isAccessible = true }
        val preloadField = Media3DrmPlayer::class.java.getDeclaredField("preloadFileId").apply { isAccessible = true }
        val bgPreloadsField = Media3DrmPlayer::class.java.getDeclaredField("backgroundPreloadFileIds").apply { isAccessible = true }
        val licenceField = Media3DrmPlayer::class.java.getDeclaredField("licence").apply { isAccessible = true }
        val ownersField = Media3DrmPlayer::class.java.getDeclaredField("keyRequestOwners").apply { isAccessible = true }
        activeField.set(player, "active-file")
        preloadField.set(player, "preload-file")
        @Suppress("UNCHECKED_CAST")
        (bgPreloadsField.get(player) as MutableSet<String>).add("preload-file")
        licenceField.set(player, channel)

        val callbackClass = Media3DrmPlayer::class.java.declaredClasses.first { it.simpleName == "LicenceCallback" }
        val callbackCtor = callbackClass.getDeclaredConstructor(Media3DrmPlayer::class.java).apply { isAccessible = true }
        val callback = callbackCtor.newInstance(player) as androidx.media3.exoplayer.drm.MediaDrmCallback

        val activeReq = androidx.media3.exoplayer.drm.ExoMediaDrm.KeyRequest(byteArrayOf(1), "")
        val preloadReq1 = androidx.media3.exoplayer.drm.ExoMediaDrm.KeyRequest(byteArrayOf(2), "")
        val preloadReq2 = androidx.media3.exoplayer.drm.ExoMediaDrm.KeyRequest(byteArrayOf(3), "")
        @Suppress("UNCHECKED_CAST")
        val owners = ownersField.get(player) as MutableMap<androidx.media3.exoplayer.drm.ExoMediaDrm.KeyRequest, String>
        synchronized(owners) {
            owners[activeReq] = "active-file"
            owners[preloadReq1] = "preload-file"
            owners[preloadReq2] = "preload-file"
        }

        val activeResult = java.util.concurrent.atomic.AtomicReference<Result<ByteArray>?>(null)
        val activeThread = Thread {
            activeResult.set(runCatching { callback.executeKeyRequest(C.WIDEVINE_UUID, activeReq) })
        }.apply { start() }
        assertTrue("active licence request did not start", activeStarted.await(2, TimeUnit.SECONDS))

        // Concurrent preload hits 429: must wrap as PreloadLicenceRateLimitedException and NEVER cancel activeThread!
        val preloadErr1 = runCatching { callback.executeKeyRequest(C.WIDEVINE_UUID, preloadReq1) }.exceptionOrNull()
        assertNotNull(preloadErr1)
        assertTrue(
            "expected PreloadLicenceRateLimitedException cause, got ${preloadErr1?.cause}",
            preloadErr1?.cause is PreloadLicenceRateLimitedException,
        )

        // Second background preload during the 429 cooldown must be skipped without hitting the network.
        val preloadCallsAfterFirst = preloadCalls.get()
        val preloadErr2 = runCatching { callback.executeKeyRequest(C.WIDEVINE_UUID, preloadReq2) }.exceptionOrNull()
        assertNotNull(preloadErr2)
        assertTrue(
            "expected CancelledAudioException for skipped preload during cooldown, got ${preloadErr2?.cause}",
            preloadErr2?.cause is CancelledAudioException,
        )
        assertEquals(preloadCallsAfterFirst, preloadCalls.get())

        // Release the active track's licence: it must still succeed untouched and clear the rate-limit cooldown.
        releaseActive.countDown()
        activeThread.join(3_000)
        val activeRes = activeResult.get()
        assertNotNull(activeRes)
        assertTrue("active track licence must survive concurrent preload: $activeRes", activeRes!!.isSuccess)
        assertEquals(1, activeCalls.get())
    }

    @Test
    fun warmMediaPrefetchesCdnWithoutIssuingDuplicateWidevineLicence() {
        val cdnFetched = CountDownLatch(1)
        val licenceCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val http = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                cdnFetched.countDown()
                return HttpResponse(206, emptyMap(), ByteArray(1024))
            }
        }
        val channel = object : LicenceChannel {
            override suspend fun licence(challenge: ByteArray): ByteArray {
                licenceCalls.incrementAndGet()
                return byteArrayOf(1)
            }
            override suspend fun serviceCertificate(): ByteArray = ByteArray(0)
        }
        val warmPlayer = Media3DrmPlayer(
            context = RuntimeEnvironment.getApplication(),
            http = http,
            privacyMode = false,
            looper = Looper.getMainLooper(),
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            warmPlayer.warmMedia(
                PlayableMedia(
                    trackUri = "spotify:track:warm-file",
                    fileId = "warm-file",
                    format = 10,
                    codec = "mp4a.40.2",
                    bitrate = 128_000,
                    cdnUrls = listOf("https://cdn.example/warm-file"),
                    cdnHeaders = emptyMap(),
                    initRange = 0L..99L,
                    firstSegmentOffset = 100L,
                    timescale = 44_100,
                    segments = listOf(PlayableMedia.Segment(byteRange = 100L..611L, startTime = 0L, duration = 44_100L)),
                    widevinePssh = byteArrayOf(0, 0, 0, 16, 112, 115, 115, 104),
                    durationMs = 1_000L,
                    gainDb = null,
                    expiresAtMs = Long.MAX_VALUE,
                ),
                channel,
            )
            assertTrue("warmMedia should prefetch CDN bytes", cdnFetched.await(2, TimeUnit.SECONDS))
            Thread.sleep(150)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("warmMedia must not issue a Widevine licence POST before exo.prepare()", 0, licenceCalls.get())
        } finally {
            warmPlayer.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun mp4Box(type: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        val out = ByteArray(size)
        out[0] = ((size ushr 24) and 0xff).toByte()
        out[1] = ((size ushr 16) and 0xff).toByte()
        out[2] = ((size ushr 8) and 0xff).toByte()
        out[3] = (size and 0xff).toByte()
        System.arraycopy(type.toByteArray(Charsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun concatBytes(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var at = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, at, p.size)
            at += p.size
        }
        return out
    }

    private fun buildInitMoov(includeClearMp4a: Boolean): ByteArray {
        val frma = mp4Box("frma", "mp4a".toByteArray(Charsets.ISO_8859_1))
        val sinf = mp4Box("sinf", frma)
        val enca = mp4Box("enca", concatBytes(ByteArray(28), sinf))
        val entries = if (includeClearMp4a) {
            concatBytes(enca, mp4Box("mp4a", ByteArray(28)))
        } else {
            enca
        }
        val entryCount = if (includeClearMp4a) 2 else 1
        val stsdHeader = byteArrayOf(0, 0, 0, 0, 0, 0, 0, entryCount.toByte())
        val stsd = mp4Box("stsd", concatBytes(stsdHeader, entries))
        val stbl = mp4Box("stbl", stsd)
        val minf = mp4Box("minf", stbl)
        val mdia = mp4Box("mdia", minf)
        val trak = mp4Box("trak", mdia)
        val moov = mp4Box("moov", trak)
        val ftyp = mp4Box("ftyp", ByteArray(16))
        return concatBytes(ftyp, moov)
    }

    @Test
    fun hasClearMp4aSampleEntryDetectsDirectMp4aAndIgnoresNestedFrmaInsideEnca() {
        val encryptedOnly = buildInitMoov(includeClearMp4a = false)
        assertFalse("nested frma('mp4a') inside enca must not count as a clear mp4a entry", hasClearMp4aSampleEntry(encryptedOnly))

        val withClearLeadIn = buildInitMoov(includeClearMp4a = true)
        assertTrue("direct mp4a sample entry in stsd must be detected as clear lead-in", hasClearMp4aSampleEntry(withClearLeadIn))

        assertFalse(hasClearMp4aSampleEntry(ByteArray(0)))
        assertFalse(hasClearMp4aSampleEntry(byteArrayOf(0, 0, 0, 2, 1, 2)))
    }

    @Test
    fun clearIntroDeferralSkipsNetworkOnQuickSkipAndWakesImmediatelyOnSeek() {
        val clearInit = buildInitMoov(includeClearMp4a = true)
        val licenceCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val channel = object : LicenceChannel {
            override suspend fun licence(challenge: ByteArray): ByteArray {
                licenceCalls.incrementAndGet()
                return byteArrayOf(0x42, 0x43)
            }
            override suspend fun serviceCertificate(): ByteArray = ByteArray(0)
        }
        val clearHttp = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse = HttpResponse(206, emptyMap(), clearInit)
        }
        val testPlayer = Media3DrmPlayer(
            context = RuntimeEnvironment.getApplication(),
            http = clearHttp,
            privacyMode = false,
            looper = Looper.getMainLooper(),
        )
        val pool = Executors.newSingleThreadExecutor()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val tenSecSeg = listOf(PlayableMedia.Segment(byteRange = clearInit.size.toLong()..(clearInit.size + 1000L), startTime = 0L, duration = 441_000L))
            val trackA = PlayableMedia(
                trackUri = "spotify:track:clear-skip",
                fileId = "clear-skip",
                format = 10,
                codec = "mp4a.40.2",
                bitrate = 128_000,
                cdnUrls = listOf("https://cdn.example/clear-skip"),
                cdnHeaders = emptyMap(),
                initRange = 0L until clearInit.size.toLong(),
                firstSegmentOffset = clearInit.size.toLong(),
                timescale = 44_100,
                segments = tenSecSeg,
                widevinePssh = null,
                durationMs = 180_000L,
                gainDb = null,
                expiresAtMs = Long.MAX_VALUE,
            )
            val itemA = CdnItem(trackA, clearHttp) {}
            runBlocking { itemA.fetchChunk(0L) }
            assertTrue("CdnItem must record hasClearLeadIn from init chunk", itemA.hasClearLeadIn)

            itemA.loadedAtMs = System.currentTimeMillis()
            setField(testPlayer, "current", itemA)
            setField(testPlayer, "loadingFileId", trackA.fileId)
            setField(testPlayer, "pendingLicenceFileId", trackA.fileId)
            setField(testPlayer, "currentTrackStartPosMs", 0L)
            setField(testPlayer, "currentTrackSoughtEncrypted", false)
            setField(testPlayer, "licence", channel)
            @Suppress("UNCHECKED_CAST")
            val wakeMap = fieldValue(testPlayer, "licenceWakeSignals") as MutableMap<String, CompletableDeferred<Unit>>
            wakeMap[trackA.fileId] = CompletableDeferred()

            val drm = fieldValue(testPlayer, "drm") as DefaultDrmSessionManager
            val callback = DefaultDrmSessionManager::class.java.getDeclaredField("callback").run {
                isAccessible = true
                get(drm) as MediaDrmCallback
            }

            // 1) Quick skip after 150 ms must cancel the deferred licence BEFORE any HTTP call fires.
            val skipDone = CountDownLatch(1)
            val skipErr = AtomicReference<Throwable?>()
            pool.submit {
                try {
                    callback.executeKeyRequest(C.WIDEVINE_UUID, ExoMediaDrm.KeyRequest(byteArrayOf(1), ""))
                } catch (t: Throwable) {
                    skipErr.set(t)
                } finally {
                    skipDone.countDown()
                }
            }
            Thread.sleep(150)
            assertEquals("deferred licence must not hit network during first 150 ms", 0, licenceCalls.get())
            testPlayer.load(media("other-track"), 0L, true, channel)
            assertTrue("quick skip must cancel deferred licence promptly", skipDone.await(2, TimeUnit.SECONDS))
            assertEquals("quick-skipped track must consume zero Widevine licence requests", 0, licenceCalls.get())
            val cancelCause = generateSequence<Throwable>(skipErr.get()) { it.cause }
                .filterIsInstance<CancelledAudioException>()
                .firstOrNull()
            assertEquals(trackA.fileId, cancelCause?.fileId)

            // 2) Seeking into encrypted audio (>= 4 s) must wake the deferred licence immediately.
            val trackB = PlayableMedia(
                trackUri = "spotify:track:clear-seek",
                fileId = "clear-seek",
                format = 10,
                codec = "mp4a.40.2",
                bitrate = 128_000,
                cdnUrls = listOf("https://cdn.example/clear-seek"),
                cdnHeaders = emptyMap(),
                initRange = 0L until clearInit.size.toLong(),
                firstSegmentOffset = clearInit.size.toLong(),
                timescale = 44_100,
                segments = tenSecSeg,
                widevinePssh = null,
                durationMs = 180_000L,
                gainDb = null,
                expiresAtMs = Long.MAX_VALUE,
            )
            val itemB = CdnItem(trackB, clearHttp) {}
            runBlocking { itemB.fetchChunk(0L) }
            itemB.loadedAtMs = System.currentTimeMillis()
            setField(testPlayer, "current", itemB)
            setField(testPlayer, "loadingFileId", trackB.fileId)
            setField(testPlayer, "pendingLicenceFileId", trackB.fileId)
            setField(testPlayer, "currentTrackStartPosMs", 0L)
            setField(testPlayer, "currentTrackSoughtEncrypted", false)
            wakeMap[trackB.fileId] = CompletableDeferred()

            val seekDone = CountDownLatch(1)
            val seekResult = AtomicReference<ByteArray?>()
            val tStart = System.currentTimeMillis()
            pool.submit {
                try {
                    seekResult.set(callback.executeKeyRequest(C.WIDEVINE_UUID, ExoMediaDrm.KeyRequest(byteArrayOf(2), "")))
                } finally {
                    seekDone.countDown()
                }
            }
            Thread.sleep(120)
            assertEquals("deferred licence must still be waiting before seek", 0, licenceCalls.get())
            testPlayer.seekTo(45_000L)
            assertTrue("seek into encrypted range must wake deferred licence immediately", seekDone.await(1500, TimeUnit.MILLISECONDS))
            val elapsed = System.currentTimeMillis() - tStart
            assertTrue("expected wake well before 4.5s deferral window, got ${elapsed}ms", elapsed < 2_000L)
            assertEquals(1, licenceCalls.get())
            assertArrayEquals(byteArrayOf(0x42, 0x43), seekResult.get())
        } finally {
            testPlayer.release()
            shadowOf(Looper.getMainLooper()).idle()
            pool.shutdownNow()
        }
    }

    @Test
    fun licenceTrafficControllerPacesActiveAfter429SuppressesPreloadsInBurstsAndResetsOnSuccess() {
        var now = 100_000L
        val controller = LicenceTrafficController { now }

        // Normal start at 0:00 on 10 s clear intro defers 4.5 s.
        val normal = controller.activeDelayPlan(
            trackLoadedAtMs = now,
            startPosMs = 0L,
            soughtToEncrypted = false,
            hasClearLeadIn = true,
            firstSegmentMs = 10_000L,
        )
        assertEquals(4_500L, normal.deferDelayMs)
        assertEquals(0L, normal.paceDelayMs)
        assertFalse(controller.isPreloadSuppressed())

        // Start mid-song or after seeking into encrypted audio: zero deferral.
        assertEquals(
            0L,
            controller.activeDelayPlan(now, 45_000L, false, true, 10_000L).deferDelayMs,
        )
        assertEquals(
            0L,
            controller.activeDelayPlan(now, 0L, true, true, 10_000L).deferDelayMs,
        )
        assertEquals(
            0L,
            controller.activeDelayPlan(now, 0L, false, false, 10_000L).deferDelayMs,
        )

        // Burst of 4 licences in < 60 s suppresses background preloads and widens clear-intro deferral to 6 s.
        repeat(4) {
            now += 5_000L
            controller.noteSuccess()
        }
        assertTrue(controller.isPreloadSuppressed())
        assertEquals(
            6_000L,
            controller.activeDelayPlan(now, 0L, false, true, 10_000L).deferDelayMs,
        )

        // HTTP 429 activates rate-limit pacing (5 s first, 6 s on streak >= 2) and preload suppression.
        controller.noteRateLimited(1_000L)
        assertTrue(controller.isRateLimited())
        assertTrue(controller.isPreloadSuppressed())
        assertEquals(5_000L, controller.remainingActivePaceMs())
        now += 2_000L
        assertEquals(3_000L, controller.remainingActivePaceMs())
        controller.noteRateLimited(1_000L)
        assertEquals(6_000L, controller.remainingActivePaceMs())

        // Success clears active 429 cooldown immediately.
        controller.noteSuccess()
        assertFalse(controller.isRateLimited())
        assertEquals(0L, controller.remainingActivePaceMs())
    }

    @Test
    fun computeMaxCachedDrmSessionsRespectsSecurityLevelHeadroomAndConcurrentFlag() {
        assertEquals(6, computeMaxCachedDrmSessions("L3", reportedMaxSessions = 32, concurrentDrmBlocked = false))
        assertEquals(4, computeMaxCachedDrmSessions("L3", reportedMaxSessions = 8, concurrentDrmBlocked = false))
        assertEquals(2, computeMaxCachedDrmSessions("L1", reportedMaxSessions = 16, concurrentDrmBlocked = false))
        assertEquals(0, computeMaxCachedDrmSessions("L1", reportedMaxSessions = 4, concurrentDrmBlocked = false))
        assertEquals(0, computeMaxCachedDrmSessions("L3", reportedMaxSessions = 32, concurrentDrmBlocked = true))
    }

    @Test
    fun isActivelyStartingTrackDetectsPendingLoadAndInFlightCdnFetchBeforeBytesComplete() {
        val blocked = CompletableDeferred<Unit>()
        val slowHttp = object : Http {
            override suspend fun request(request: HttpRequest): HttpResponse {
                blocked.await()
                return HttpResponse(206, emptyMap(), byteArrayOf(1, 2, 3))
            }
        }
        val ctx = RuntimeEnvironment.getApplication()
        val testPlayer = Media3DrmPlayer(ctx, slowHttp, log = {}, forceL3 = true)
        try {
            val itemMedia = PlayableMedia(
                trackUri = "spotify:track:starboy",
                fileId = "file-starboy",
                format = 10,
                codec = "mp4a.40.2",
                bitrate = 128_000,
                cdnUrls = listOf("https://audio-ak.spotifycdn.com/audio/starboy"),
                cdnHeaders = emptyMap(),
                initRange = 0L..99L,
                firstSegmentOffset = 100L,
                timescale = 44_100,
                segments = listOf(PlayableMedia.Segment(100L..199L, 0L, 44_100L)),
                widevinePssh = null,
                durationMs = 180_000L,
                gainDb = null,
                expiresAtMs = Long.MAX_VALUE,
            )
            val cdnItem = CdnItem(itemMedia, slowHttp) {}.apply { warmInitialChunks() }
            setField(testPlayer, "current", cdnItem)
            assertTrue(
                "in-flight CDN range with 0 completed bytes must still count as actively starting",
                testPlayer.isActivelyStartingTrack("spotify:track:starboy"),
            )
            assertFalse(
                "unrelated track URI must not count as actively starting",
                testPlayer.isActivelyStartingTrack("spotify:track:other"),
            )
            cdnItem.cancel()
            assertFalse(
                "cancelled CDN item must not count as actively starting",
                testPlayer.isActivelyStartingTrack("spotify:track:starboy"),
            )

            // Before loadNow assigns current, loadsPending > 0 with matching loadingTrackUri still counts.
            setField(testPlayer, "current", null)
            val pending = fieldValue(testPlayer, "loadsPending") as java.util.concurrent.atomic.AtomicInteger
            pending.set(1)
            setField(testPlayer, "loadingFileId", itemMedia.fileId)
            setField(testPlayer, "loadingTrackUri", itemMedia.trackUri)
            assertTrue(testPlayer.isActivelyStartingTrack("spotify:track:starboy"))
        } finally {
            blocked.complete(Unit)
            testPlayer.release()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
