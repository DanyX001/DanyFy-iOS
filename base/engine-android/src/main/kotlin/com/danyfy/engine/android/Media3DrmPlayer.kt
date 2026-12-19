// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.danyfy.engine.android

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaCodec
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSession
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DummyExoMediaDrm
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.drm.UnsupportedDrmException
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import com.danyfy.engine.DrmPlayer
import com.danyfy.engine.EngineException
import com.danyfy.engine.Http
import com.danyfy.engine.HttpRequest
import com.danyfy.engine.LicenceChannel
import com.danyfy.engine.PlayableMedia
import com.danyfy.engine.PlaybackMetrics
import com.danyfy.engine.PlayerEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private val MUSIC: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

/**
 * The engine's [DrmPlayer] on Media3 ExoPlayer: one Widevine-protected AAC file at a time, read from
 * the CDN through [SegmentDataSource] (the Web Player's range pattern) and FragmentedMp4Extractor
 * (the init chunk's `sidx` makes it seekable), decrypted by the phone's CDM.
 *
 * DRM: one [DefaultDrmSessionManager] in multi-session mode for the player's life. Its
 * [MediaDrmCallback] hands the CDM challenge to the engine's [LicenceChannel] and returns the raw
 * licence (blocking on Media3's DRM request thread, as the seam allows). Init data comes from the
 * file's moov `pssh`, which the extractor attaches to the format. Privacy mode as in the browser
 * (EME setServerCertificate): the application certificate is set on the CDM before its first
 * session, fetched once through the channel (the core caches it too).
 *
 * Preload: the next item's init chunk and first segment are fetched into memory, and a DRM session
 * is acquired with the moov's own `pssh` box (not the seektable's: the moov one carries an extra
 * field 1, algorithm AES-CTR, so the bytes differ and Media3 would not match them). When the item
 * is loaded, the manager finds that session by equal init data and reuses it: no licence round
 * trip, no CDN round trip for the first 10 s.
 *
 * Every call is posted, in order, to the player's own looper (a background thread unless one is
 * given), so the engine may call from any coroutine. Events go to the listener from that thread.
 */
@OptIn(UnstableApi::class)
class Media3DrmPlayer(
    context: Context,
    private val http: Http,
    /** Where the player's steps go (the debug harness passes the Logbook). */
    private val log: (String) -> Unit = {},
    /** Sets the application certificate on the CDM, as the browser's EME did. */
    private val privacyMode: Boolean = true,
    /** Forces Widevine L3 without automatic L1 fallback (diagnostic override). */
    private val forceL3: Boolean = false,
    /**
     * Requests Widevine L3 (`SW_SECURE_CRYPTO`) first for audio so decryption runs in userspace
     * NEON/AES-CTR rather than blocking per AAC frame on Qualcomm/vendor TrustZone TEE IPC.
     * Falls back once to L1 automatically if L3 provisioning or licence acquisition fails.
     */
    private val preferL3: Boolean = true,
    looper: Looper? = null,
    private val audioProcessors: () -> Array<androidx.media3.common.audio.AudioProcessor> = { emptyArray() },
    private val wrapAudioSink: (AudioSink, Array<androidx.media3.common.audio.AudioProcessor>) -> AudioSink = { sink, _ -> sink },
) : DrmPlayer {
    /**
     * The player paused itself (audio focus lost for good, headphones unplugged): the caller should
     * send a pause command so Spotify's state follows. Called on the player's thread.
     */
    var onPlayerPause: ((reason: String) -> Unit)? = null
    /** The caller wants sound (a load that plays, a resume): only then is a pause of the player's own told, and once. */
    @Volatile private var wantsPlay = false

    private val app = context.applicationContext
    private fun urgentAudioThread(name: String): HandlerThread = object : HandlerThread(name, android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) {
        override fun onLooperPrepared() {
            DanyFyRustBridge.boostAudioThread()
        }
    }
    private val thread = if (looper == null) HandlerThread("engine-player", android.os.Process.THREAD_PRIORITY_AUDIO).apply { start() } else null
    private val playbackThread = if (looper == null) urgentAudioThread("engine-playback").apply { start() } else null
    private val handler = Handler(looper ?: thread!!.looper)
    private val appDispatcher = handler.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recentUnderruns = MutableStateFlow(false)
    val outputUnderruns = recentUnderruns.asStateFlow()
    private val clearUnderruns = Runnable { recentUnderruns.value = false }
    /** Calls in the order the engine made them; a load may first wait for the certificate. */
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    @Volatile private var listener: (PlayerEvent) -> Unit = {}
    @Volatile private var licence: LicenceChannel? = null
    @Volatile private var certificate: ByteArray? = null
    private val items = ConcurrentHashMap<String, CdnItem>()
    private val cdnHostPreference = CdnHostPreference()

    // Player-thread state.
    private lateinit var exo: ExoPlayer
    @Volatile private var outputClock = AudioOutputClock()
    private var outgoingExo: ExoPlayer? = null
    private var outgoingItem: CdnItem? = null
    private val exoListener: Player.Listener = Events()
    private val outgoingListener: Player.Listener = OutgoingEvents()
    private lateinit var drm: DefaultDrmSessionManager
    private lateinit var sources: ProgressiveMediaSource.Factory
    private var drmHeld = false
    private val preloads = HashMap<String, DrmSession>()
    private val recentDrmSessions = LinkedHashMap<String, DrmSession>(8, 0.75f, true)
    private var handedOverSession: DrmSession? = null
    @Volatile private var released = false
    @Volatile private var concurrentDrmBlocked = false
    @Volatile private var maxCachedDrmSessions = 0
    @Volatile private var current: CdnItem? = null
    private var currentUri = ""
    private var loadedSent = false
    private var endedSent = false
    private var retriedMissingKey = false
    @Volatile private var useL3 = forceL3 || preferL3
    private var retriedWithoutL3 = false
    @Volatile private var activeSecurityLevel: String = if (forceL3 || preferL3) "L3?" else "L1?"
    private var status: Status? = null
    private var seekPending = false
    private var loadAtMs = 0L
    private var volume = 1f
    private var muted = false
    private var crossfadeActive = false
    private var crossfadeStartMs = 0L
    private var crossfadeDurationMs = 0L
    private var crossfadeBasePosMs = 0L
    private var crossfadeFailsafeAtMs = 0L
    private var crossfadeProgress = 0f
    private var crossfadeRetrySpec: CrossfadeRetrySpec? = null
    private var singleFadeActive = false
    private var singleFadeStartMs = 0L
    private var singleFadeDurationMs = 0L
    private var singleFadeFrom = 1f
    private var singleFadeTo = 1f
    private var singleFadeGain = 1f
    private var pausedByTransientFocusLoss = false
    @Volatile private var hasAudioFocus = false
    @Volatile private var delayedFocusPending = false
    private var focusDuckScale = 1f
    private val audioManager by lazy { app.getSystemService(AudioManager::class.java) }
    private val platformFocusAttributes = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change -> handleAudioFocusChange(change) }
    private var focusRequest: AudioFocusRequest? = null

    /** The audio renderer, decoding or silent (see [MirrorAudioRenderer]); set when the player is built. */
    private var audioRenderer: MirrorAudioRenderer? = null

    override val supportsConcurrentPlayback: Boolean get() = !concurrentDrmBlocked

    private data class CrossfadeRetrySpec(
        val media: PlayableMedia,
        val positionMs: Long,
        val playWhenReady: Boolean,
    )

    // Metrics, read from the engine's thread.
    @Volatile private var initialBufferingMs = 0L
    @Volatile private var stallStartMs = 0L
    @Volatile private var stalls = 0
    @Volatile private var stalledMs = 0L
    @Volatile private var maxStalledMs = 0L
    @Volatile private var seekStartMs = 0L
    @Volatile private var seekRebufferingMs = 0L

    private enum class Status { PLAYING, PAUSED, BUFFERING }

    init {
        handler.post { build() }
        scope.launch { for (c in commands) runCatching { c() }.onFailure { log("player: ${it.message}") } }
    }

    private fun build() {
        buildDrmAndSources()
        exo = buildExo().also { it.addListener(exoListener) }
    }

    private fun buildDrmAndSources() {
        val requestL3 = useL3
        val provider = ExoMediaDrm.Provider { uuid ->
            try {
                val base = FrameworkMediaDrm.newInstance(uuid).also { d ->
                    var l3Refused: String? = null
                    if (requestL3) {
                        runCatching { d.setPropertyString("securityLevel", "L3") }
                            .onFailure { l3Refused = it.message ?: it::class.simpleName }
                    }
                    val actualLevel = runCatching { d.getPropertyString("securityLevel") }.getOrNull() ?: "unknown"
                    activeSecurityLevel = actualLevel
                    val reportedMaxSessions = runCatching { d.getPropertyString("maxNumberOfSessions").toIntOrNull() }.getOrNull()
                    maxCachedDrmSessions = computeMaxCachedDrmSessions(actualLevel, reportedMaxSessions, concurrentDrmBlocked)
                    when {
                        requestL3 && l3Refused != null ->
                            log("widevine: securityLevel=$actualLevel (L3 refused: $l3Refused, sessionCache=$maxCachedDrmSessions)")
                        requestL3 ->
                            log("widevine: securityLevel=$actualLevel (audio software L3${if (forceL3) " forced" else ""}, sessionCache=$maxCachedDrmSessions)")
                        else ->
                            log("widevine: securityLevel=$actualLevel (hardware fallback, sessionCache=$maxCachedDrmSessions)")
                    }
                    if (privacyMode) certificate?.let { c ->
                        runCatching { d.setPropertyByteArray("serviceCertificate", c) }
                            .onSuccess { log("widevine: privacy mode on (${c.size} B certificate)") }
                            .onFailure { log("widevine: certificate refused by the CDM: ${it.message}") }
                    }
                }
                TrackingExoMediaDrm(base)
            } catch (e: UnsupportedDrmException) {
                log("widevine: unsupported (${e.reason})")
                DummyExoMediaDrm()
            }
        }
        drm = DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, provider)
            .setMultiSession(true)
            .setLoadErrorHandlingPolicy(DrmLoadErrorHandlingPolicy())
            .setSessionKeepaliveMs(C.TIME_UNSET)
            .build(LicenceCallback())
        sources = ProgressiveMediaSource.Factory(
            SegmentDataSource.Factory { items[it.toString()] },
            ExtractorsFactory { arrayOf(FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED, 0)) },
        )
            .setDrmSessionManagerProvider(DrmSessionManagerProvider { drm })
            // 32 KB between load-control checks so ExoPlayer transitions to STATE_READY as soon as the first segment arrives.
            .setContinueLoadingCheckIntervalBytes(32 * 1024)
    }

    private fun buildExo(): ExoPlayer {
        val renderers = Renderers()
        outputClock = renderers.clock
        return ExoPlayer.Builder(app, renderers)
            .setLooper(handler.looper)
            .apply { playbackThread?.let { setPlaybackLooper(it.looper) } }
            .setPriority(C.PRIORITY_PLAYBACK)
            .experimentalSetDynamicSchedulingEnabled(true)
            // Media3DrmPlayer owns one player-lifetime AudioFocusRequest so crossfade overlap
            // never releases and re-requests focus across two competing ExoPlayer instances.
            .setAudioAttributes(MUSIC, false)
            .setHandleAudioBecomingNoisy(!muted)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Load ahead during steady playback and rebuild a larger reserve after a stall
            // so a short recovery in throughput does not immediately drain the buffer again.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(30_000, 60_000, 750, 3_000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .build()
            .also { it.addAnalyticsListener(AudioDiagnostics(renderers.clock) { renderers.bufferedSink }) }
    }

    private inner class AudioDiagnostics(
        private val clock: AudioOutputClock,
        private val bufferedSink: () -> BufferedPcmAudioSink?,
    ) : AnalyticsListener {
        private var nextUnderrunLogMs = 0L

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) {
            if (muted || !wantsPlay) return
            PcmAudioOutput.noteUnderrun()
            if (eventTime.realtimeMs < nextUnderrunLogMs) return
            nextUnderrunLogMs = eventTime.realtimeMs + 2_000L
            recentUnderruns.value = true
            handler.removeCallbacks(clearUnderruns)
            handler.postDelayed(clearUnderruns, 10_000L)
            val ahead = clock.decodedAheadMs
            val reserve = if (ahead == C.TIME_UNSET) "unknown" else "~$ahead ms"
            val ringMs = bufferedSink()?.bufferedDurationMs ?: -1L
            log("audio output underrun at ${eventTime.currentPlaybackPositionMs} ms, last sampled decoded lead $reserve, ring=${ringMs}ms, PCM capacity $bufferSizeMs ms, track=${PcmAudioOutput.lastTrackInfo}, drm=$activeSecurityLevel, last write attempt $elapsedSinceLastFeedMs ms ago, media queued ${eventTime.totalBufferedDurationMs} ms")
        }
    }

    /** Media3's renderers, the audio one wrapped so a muted mirror is played without being decoded. */
    private inner class Renderers : NoLoudnessRenderersFactory(app, bufferMusicAhead = true) {
        val clock = AudioOutputClock()
        @Volatile var bufferedSink: BufferedPcmAudioSink? = null

        private val asyncCodecFactory: MediaCodecAdapter.Factory by lazy {
            DefaultMediaCodecAdapterFactory(
                app,
                { urgentAudioThread("engine-codec-cb") },
                { urgentAudioThread("engine-codec-q") },
            ).forceEnableAsynchronous()
        }

        override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory = asyncCodecFactory

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
            val processors = audioProcessors()
            val sink = androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(processors)
                .setAudioTrackBufferSizeProvider(PcmAudioOutput.bufferSizeProvider)
                .setAudioTrackProvider(PcmAudioOutput.trackProvider)
                .setEnableOnAudioPositionAdvancingFix(true)
                .build()
            val wrapped = wrapAudioSink(sink, processors)
            val buffered = BufferedPcmAudioSink(wrapped, name = "engine-audio-out").also { bufferedSink = it }
            return ClockedAudioSink(buffered, clock)
        }

        override fun buildAudioRenderers(
            context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
            audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
        ) {
            val built = ArrayList<Renderer>()
            super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, built)
            built.mapTo(out) { r -> if (r is MediaCodecAudioRenderer) MirrorAudioRenderer(r).also { audioRenderer = it } else r }
        }
    }

    private fun ensureAudioFocusLocked(): Boolean {
        if (muted) return true
        if (hasAudioFocus) {
            delayedFocusPending = false
            pausedByTransientFocusLoss = false
            focusDuckScale = 1f
            return true
        }
        val am = audioManager ?: return true
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(platformFocusAttributes)
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener, handler)
            .build()
            .also { focusRequest = it }
        val res = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        return when (res) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                hasAudioFocus = true
                delayedFocusPending = false
                pausedByTransientFocusLoss = false
                focusDuckScale = 1f
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                hasAudioFocus = false
                delayedFocusPending = true
                false
            }
            else -> {
                hasAudioFocus = false
                delayedFocusPending = false
                false
            }
        }
    }

    private fun abandonAudioFocusLocked() {
        focusDuckScale = 1f
        pausedByTransientFocusLoss = false
        delayedFocusPending = false
        if (!hasAudioFocus) return
        hasAudioFocus = false
        focusRequest?.let { req -> runCatching { audioManager?.abandonAudioFocusRequest(req) } }
    }

    private fun handleAudioFocusChange(change: Int) {
        if (released) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                delayedFocusPending = false
                focusDuckScale = 1f
                applyCrossfadeGainLocked()
                if (pausedByTransientFocusLoss && wantsPlay && !muted && current != null) {
                    pausedByTransientFocusLoss = false
                    playOutput()
                    if (crossfadeActive) outgoingExo?.play()
                    evaluate()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                delayedFocusPending = false
                pausedByTransientFocusLoss = false
                focusDuckScale = 1f
                if (current != null && wantsPlay && !muted) {
                    wantsPlay = false
                    exo.pause()
                    outgoingExo?.pause()
                    status = Status.PAUSED
                    emit(PlayerEvent.Paused(position()))
                    onPlayerPause?.invoke("audio focus lost")
                    evaluate()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                focusDuckScale = 1f
                if (current != null && wantsPlay && !muted) {
                    pausedByTransientFocusLoss = true
                    exo.pause()
                    outgoingExo?.pause()
                    evaluate()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                focusDuckScale = 0.2f
                applyCrossfadeGainLocked()
            }
        }
    }

    /** Holds the DRM manager for the player's life (keep-alive disabled so CDM sessions close when released). */
    private suspend fun holdDrm() {
        if (drmHeld) return
        drmHeld = true
        withContext(Handler(exo.playbackLooper).asCoroutineDispatcher()) {
            drm.setPlayer(exo.playbackLooper, PlayerId.UNSET)
            drm.prepare()
        }
    }

    private suspend fun ensureCertificate(channel: LicenceChannel) {
        if (!privacyMode || certificate != null) return
        runCatching { certificate = channel.serviceCertificate() }
            .onFailure { log("widevine: application certificate unavailable, privacy mode off: ${it.message}") }
    }

    private fun enqueue(block: suspend () -> Unit) { commands.trySend(block) }
    private fun onPlayer(block: () -> Unit) = enqueue { withContext(appDispatcher) { block() } }
    /**
     * Loads asked for and not yet given to the player (a load waits for the certificate and the
     * player's thread): meanwhile the song going out still plays and reports, and its positions
     * were taken for the new song's (log seen: a song finalized at 3:22 a second after it was
     * loaded, the old song's place). Only an error goes out then.
     */
    private class LicenceJob(val fileId: String?, val deferred: Deferred<ByteArray>)

    private class PsshKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is PsshKey && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    private val loadsPending = AtomicInteger(0)
    private val loadGen = AtomicInteger(0)
    private val preloadGen = AtomicInteger(0)
    @Volatile private var preloadFileId: String? = null
    @Volatile private var loadingFileId: String? = null
    @Volatile private var loadingTrackUri: String? = null
    @Volatile private var warmingFileId: String? = null
    @Volatile private var acquiringSessionFileId: String? = null
    @Volatile private var cacheRetainFileId: String? = null
    @Volatile private var currentTrackStartPosMs: Long = 0L
    @Volatile private var currentTrackSoughtEncrypted: Boolean = false
    private val inFlightLicenceJobs = CopyOnWriteArrayList<LicenceJob>()
    private val keyRequestOwners = WeakHashMap<ExoMediaDrm.KeyRequest, String>()
    private val keyRequestSchemeDatas = WeakHashMap<ExoMediaDrm.KeyRequest, List<DrmInitData.SchemeData>>()
    private val keyRequestCacheRetain = WeakHashMap<ExoMediaDrm.KeyRequest, Boolean>()
    private val licensedSchemeDatas = ConcurrentHashMap<String, List<DrmInitData.SchemeData>>()
    private val licenceWakeSignals = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val psshOwners = ConcurrentHashMap<PsshKey, String>()
    private val backgroundPreloadFileIds = ConcurrentHashMap.newKeySet<String>()
    internal var licenceTraffic: LicenceTrafficController = sharedLicenceTraffic
    private val activeCertJob = AtomicReference<Job?>(null)
    @Volatile private var pendingLicenceFileId: String? = null

    /** True while Spotify's Widevine licence server is actively throttling requests. */
    fun isLicenceRateLimited(): Boolean = licenceTraffic.isRateLimited()

    /** True when [trackUri] is actively loading, fetching CDN ranges, acquiring DRM, or buffering. */
    fun isActivelyStartingTrack(trackUri: String?): Boolean {
        val item = current
        if (item == null) {
            return loadsPending.get() > 0 && loadingFileId != null && (trackUri == null || loadingTrackUri == trackUri)
        }
        if (trackUri != null && item.media.trackUri != trackUri) return false
        if (item.isCancelled) return false
        return item.totalBytes.get() > 0L ||
            item.hasActiveFetch() ||
            inFlightLicenceJobs.any { it.fileId == item.media.fileId } ||
            (loadsPending.get() > 0 && loadingFileId == item.media.fileId) ||
            ((pendingLicenceFileId == item.media.fileId || exo.playbackState == Player.STATE_BUFFERING) && wantsPlay)
    }

    private fun wakeLicenceDeferral(fileId: String?) {
        if (fileId == null) return
        licenceWakeSignals[fileId]?.complete(Unit)
    }

    private fun clearRecentDrmSessionsLocked() {
        if (recentDrmSessions.isEmpty()) return
        recentDrmSessions.values.forEach(::releaseOnPlayback)
        recentDrmSessions.clear()
    }

    /**
     * Retains the outgoing track's already-licensed [DrmSession] in a bounded LRU cache before
     * ExoPlayer tears down its media source so revisiting recent tracks (Previous / replay) needs
     * zero Widevine licence network calls. Never triggers a new licence request on a cache miss.
     */
    private suspend fun retainRecentDrmSession(fileId: String) {
        if (released || concurrentDrmBlocked || maxCachedDrmSessions <= 0) return
        recentDrmSessions[fileId]?.let { existing ->
            if (existing.state == DrmSession.STATE_OPENED_WITH_KEYS) return
            recentDrmSessions.remove(fileId)
            releaseOnPlayback(existing)
        }
        val schemeDatas = licensedSchemeDatas[fileId]?.takeIf { it.isNotEmpty() } ?: return
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setDrmInitData(DrmInitData(schemeDatas))
            .build()
        val kept = withContext(Handler(exo.playbackLooper).asCoroutineDispatcher()) {
            if (released || concurrentDrmBlocked) null
            else {
                cacheRetainFileId = fileId
                try {
                    val session = drm.acquireSession(null, format)
                    if (session != null && session.state == DrmSession.STATE_OPENED_WITH_KEYS) {
                        session
                    } else {
                        session?.release(null)
                        null
                    }
                } finally {
                    cacheRetainFileId = null
                }
            }
        } ?: return
        if (released || concurrentDrmBlocked) {
            releaseOnPlayback(kept)
            return
        }
        recentDrmSessions.put(fileId, kept)?.let { prev ->
            if (prev !== kept) releaseOnPlayback(prev)
        }
        val it = recentDrmSessions.entries.iterator()
        while (recentDrmSessions.size > maxCachedDrmSessions && it.hasNext()) {
            val eldest = it.next()
            if (eldest.key == fileId || eldest.key == loadingFileId) continue
            it.remove()
            releaseOnPlayback(eldest.value)
        }
    }

    private fun registerPsshOwner(fileId: String, pssh: ByteArray?) {
        if (pssh == null || pssh.isEmpty()) return
        if (psshOwners.size > 64) psshOwners.clear()
        psshOwners[PsshKey(pssh)] = fileId
    }

    private fun isActiveTrackFileId(fileId: String?): Boolean {
        if (fileId == null) return false
        return fileId == current?.media?.fileId ||
            fileId == loadingFileId ||
            fileId == warmingFileId ||
            fileId == outgoingItem?.media?.fileId
    }

    private fun isBackgroundPreloadFileId(fileId: String?): Boolean =
        fileId != null && fileId in backgroundPreloadFileIds && !isActiveTrackFileId(fileId)

    /**
     * Records the exact track `fileId` that owns each Widevine [ExoMediaDrm.KeyRequest] at the moment
     * Media3 builds the challenge on the playback looper, so retries never misattribute an active
     * track's licence error to a concurrent preload (or vice versa).
     */
    private inner class TrackingExoMediaDrm(private val delegate: ExoMediaDrm) : ExoMediaDrm by delegate {
        override fun getKeyRequest(
            scope: ByteArray,
            schemeDatas: MutableList<DrmInitData.SchemeData>?,
            keyType: Int,
            optionalParameters: HashMap<String, String>?,
        ): ExoMediaDrm.KeyRequest {
            val req = delegate.getKeyRequest(scope, schemeDatas, keyType, optionalParameters)
            val fromPssh = schemeDatas?.firstNotNullOfOrNull { data ->
                data.data?.let { psshOwners[PsshKey(it)] }
            }
            val retaining = cacheRetainFileId
            val owner = retaining ?: acquiringSessionFileId ?: fromPssh ?: current?.media?.fileId ?: loadingFileId ?: warmingFileId
            synchronized(keyRequestOwners) {
                if (owner != null) keyRequestOwners[req] = owner
                if (!schemeDatas.isNullOrEmpty()) keyRequestSchemeDatas[req] = schemeDatas.toList()
                if (retaining != null) keyRequestCacheRetain[req] = true
            }
            return req
        }
    }
    private fun emit(e: PlayerEvent) { if (!released && loadsPending.get() == 0) listener(e) }
    /** Position for the current on-device track, held until samples reach the audio output. */
    fun audiblePositionMs(trackUri: String): Long? = outputClock.positionMs(trackUri)
        ?.takeIf { current?.media?.trackUri == trackUri && !muted }

    private fun position(): Long = current?.media?.trackUri?.let(::audiblePositionMs)
        ?: exo.currentPosition.coerceAtLeast(0)

    private fun beginOutput(trackUri: String, positionMs: Long, change: () -> Unit) {
        val clock = outputClock
        val expected = clock.expect(trackUri, positionMs.coerceAtLeast(0))
        change()
        Handler(exo.playbackLooper).post { clock.activate(expected) }
    }

    private fun seekOutput(positionMs: Long) {
        val uri = current?.media?.trackUri
        if (uri == null) exo.seekTo(positionMs)
        else beginOutput(uri, positionMs) { exo.seekTo(positionMs) }
    }

    private fun playOutput() {
        val uri = current?.media?.trackUri
        if (uri != null && !muted && !exo.playWhenReady) beginOutput(uri, position()) { exo.play() }
        else exo.play()
    }

    private fun abortPendingIo(keepFileId: String? = null, keepSecondFileId: String? = null) {
        fun shouldKeep(fileId: String?): Boolean = fileId != null && (fileId == keepFileId || fileId == keepSecondFileId)
        for (job in inFlightLicenceJobs) {
            if (!shouldKeep(job.fileId)) {
                if (inFlightLicenceJobs.remove(job)) job.deferred.cancel()
            }
        }
        if (!shouldKeep(pendingLicenceFileId)) {
            pendingLicenceFileId = keepFileId
        }
        current?.takeUnless { shouldKeep(it.media.fileId) }?.cancel()
    }

    override fun setListener(listener: (PlayerEvent) -> Unit) { this.listener = listener }

    override fun load(media: PlayableMedia, positionMs: Long, playWhenReady: Boolean, licence: LicenceChannel) =
        loadInternal(media, positionMs, playWhenReady, licence, crossfadeMs = 0L)

    override fun loadCrossfade(
        media: PlayableMedia,
        positionMs: Long,
        playWhenReady: Boolean,
        licence: LicenceChannel,
        crossfadeMs: Long,
    ) = loadInternal(media, positionMs, playWhenReady, licence, crossfadeMs = crossfadeMs)

    private fun loadInternal(
        media: PlayableMedia,
        positionMs: Long,
        playWhenReady: Boolean,
        licence: LicenceChannel,
        crossfadeMs: Long,
    ) {
        if (released) return
        loadingFileId = media.fileId
        loadingTrackUri = media.trackUri
        backgroundPreloadFileIds.remove(media.fileId)
        warmingFileId = null
        val gen = loadGen.incrementAndGet()
        if (preloadFileId != media.fileId) {
            preloadGen.incrementAndGet()
        }
        loadsPending.incrementAndGet()
        val pendingDec = AtomicBoolean(true)
        activeCertJob.getAndSet(null)?.cancel()
        val keepSecond = if (crossfadeMs > 0L) current?.media?.fileId else null
        abortPendingIo(media.fileId, keepSecond)
        enqueue {
            try {
                loadNow(media, positionMs, playWhenReady, licence, gen, pendingDec, crossfadeMs)
            } finally {
                if (pendingDec.compareAndSet(true, false)) loadsPending.decrementAndGet()
            }
        }
    }

    private suspend fun loadNow(
        media: PlayableMedia,
        positionMs: Long,
        playWhenReady: Boolean,
        licence: LicenceChannel,
        gen: Int,
        pendingDec: AtomicBoolean,
        crossfadeMs: Long,
    ) {
        if (released || gen != loadGen.get()) return
        this.licence = licence
        val targetUri = uriOf(media)
        val earlyExisting = items[targetUri]?.takeIf {
            !it.isCancelled && it.media.expiresAtMs > System.currentTimeMillis() + 60_000L
        } ?: run {
            items[targetUri]?.cancel()
            null
        }
        val earlyItem = earlyExisting ?: CdnItem(media, http, cdnHostPreference, log).also { items[targetUri] = it }
        registerPsshOwner(media.fileId, media.widevinePssh)
        earlyItem.warmInitialChunks()
        if (privacyMode && certificate == null) {
            val job = scope.async { ensureCertificate(licence) }
            activeCertJob.getAndSet(job)?.cancel()
            try {
                if (!released && gen == loadGen.get()) {
                    runCatching { withTimeoutOrNull(CERT_WAIT_MS) { job.await() } }
                }
            } finally {
                activeCertJob.compareAndSet(job, null)
                job.cancel()
            }
        }
        if (released || gen != loadGen.get()) return
        withContext(appDispatcher) { holdDrm() }
        withContext(appDispatcher) {
            if (released || gen != loadGen.get()) return@withContext
            val outgoing = current
            val targetUri = uriOf(media)
            val existing = items[targetUri]?.takeIf {
                !it.isCancelled && it.media.expiresAtMs > System.currentTimeMillis() + 60_000L
            } ?: run {
                items[targetUri]?.cancel()
                null
            }
            val item = existing ?: CdnItem(media, http, cdnHostPreference, log).also { items[targetUri] = it }

            val canTryOverlap = crossfadeMs >= 500L &&
                !muted &&
                playWhenReady &&
                outgoing != null &&
                outgoing !== item &&
                !concurrentDrmBlocked &&
                (exo.isPlaying || (wantsPlay && exo.playWhenReady && (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING))) &&
                exo.playbackState != Player.STATE_ENDED &&
                exo.playbackState != Player.STATE_IDLE
            val outDur = if (canTryOverlap) {
                exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: outgoing.media.durationMs
            } else 0L
            val effectiveFadeMs = if (canTryOverlap && outDur > 0L) {
                minOf(crossfadeMs, (outDur - position()).coerceAtLeast(0L))
            } else 0L

            if (outgoing != null && outgoing.media.fileId != media.fileId && exo.playbackState != Player.STATE_IDLE) {
                retainRecentDrmSession(outgoing.media.fileId)
            }
            if (released || gen != loadGen.get()) return@withContext

            val cachedRecent = recentDrmSessions[media.fileId]
            val validCachedRecent = cachedRecent?.takeIf { it.state == DrmSession.STATE_OPENED_WITH_KEYS }
            if (cachedRecent != null && validCachedRecent == null) {
                recentDrmSessions.remove(media.fileId)
                releaseOnPlayback(cachedRecent)
            }

            current = null
            currentUri = ""
            handedOverSession?.let(::releaseOnPlayback)
            handedOverSession = null

            if (effectiveFadeMs >= 500L) {
                cancelCrossfadeLocked(restoreVolume = false)
                val prevExo = exo
                prevExo.removeListener(exoListener)
                prevExo.setHandleAudioBecomingNoisy(false)
                prevExo.addListener(outgoingListener)
                outgoingExo = prevExo
                outgoingItem = outgoing
                crossfadeActive = true
                crossfadeStartMs = 0L
                crossfadeDurationMs = effectiveFadeMs
                crossfadeBasePosMs = positionMs
                crossfadeFailsafeAtMs = System.currentTimeMillis() + effectiveFadeMs + 10_000L
                crossfadeProgress = 0f
                crossfadeRetrySpec = CrossfadeRetrySpec(media, positionMs, playWhenReady)
                exo = buildExo().also { it.addListener(exoListener) }
                // Abort any stale preloads other than media and the active outgoing item.
                abortPendingIo(media.fileId, outgoing?.media?.fileId)
            } else {
                cancelCrossfadeLocked(restoreVolume = false)
                abortPendingIo(media.fileId)
            }

            val protectedOutgoing = outgoingItem
            val protectedOutgoingUri = protectedOutgoing?.uri?.toString()
            // Evict unused CDN items (cancelling any background fetches) and release any unused preloaded Widevine DRM sessions before prepare().
            items.entries.removeAll { (key, stale) ->
                if (key == targetUri || (protectedOutgoingUri != null && key == protectedOutgoingUri && stale === protectedOutgoing)) false
                else {
                    stale.cancel()
                    true
                }
            }
            if (outgoing != null && outgoing !== item && outgoing !== protectedOutgoing) outgoing.cancel()
            preloads.entries.removeAll { (fileId, session) ->
                if (fileId == media.fileId) false
                else {
                    releaseOnPlayback(session)
                    true
                }
            }
            // Set current before invalidating preloads so an in-flight warmMedia/preload for this
            // same track never cancels or evicts the CdnItem whose chunks were just downloaded.
            current = item
            currentUri = item.uri.toString()
            registerPsshOwner(media.fileId, media.widevinePssh)
            registerPsshOwner(media.fileId, item.peekInit()?.let(::widevinePssh))
            val preloadedSession = preloads.remove(media.fileId)
            preloadGen.incrementAndGet()
            val validPreload = preloadedSession?.takeIf { it.state != DrmSession.STATE_ERROR && it.state != DrmSession.STATE_RELEASED }
            if (preloadedSession != null && validPreload == null) {
                log("preload ${media.trackUri}: discarding failed preload session (state=${preloadedSession.state})")
                releaseOnPlayback(preloadedSession)
            }
            val preloaded = validPreload != null
            // Keep preloaded session alive until exo reaches READY (or is replaced) since keep-alive is disabled.
            handedOverSession = validPreload
            pendingLicenceFileId = media.fileId
            currentTrackStartPosMs = positionMs
            currentTrackSoughtEncrypted = positionMs >= LicenceTrafficController.CLEAR_DEFER_MAX_START_POS_MS
            if (licenceWakeSignals.size > 16) licenceWakeSignals.clear()
            licenceWakeSignals[media.fileId] = CompletableDeferred()

            if (crossfadeActive) {
                exo.volume = 0f
                log("crossfade ${effectiveFadeMs}ms -> ${media.trackUri} @$positionMs")
                handler.removeCallbacks(crossfadeTick)
                handler.postDelayed(crossfadeTick, CROSSFADE_TICK_MS)
            } else if (crossfadeMs >= 200L && !muted && playWhenReady) {
                singleFadeActive = true
                singleFadeDurationMs = minOf(crossfadeMs, 1_200L)
                singleFadeStartMs = 0L
                singleFadeFrom = 0.02f
                singleFadeTo = 1f
                singleFadeGain = 0.02f
                exo.volume = volume * 0.02f
                handler.removeCallbacks(crossfadeTick)
                handler.postDelayed(crossfadeTick, CROSSFADE_TICK_MS)
            } else {
                exo.volume = if (muted) 0f else volume * focusDuckScale
            }

            val startPlaying = if (playWhenReady && !muted) {
                ensureAudioFocusLocked()
            } else {
                playWhenReady
            }
            val waitDelayedFocus = playWhenReady && !muted && !startPlaying && delayedFocusPending
            wantsPlay = startPlaying || waitDelayedFocus
            pausedByTransientFocusLoss = waitDelayedFocus
            exo.playWhenReady = startPlaying
            if (playWhenReady && !startPlaying && !waitDelayedFocus) {
                onPlayerPause?.invoke("audio focus lost")
            }
            loadedSent = false; endedSent = false; status = null; seekPending = false
            retriedMissingKey = false
            initialBufferingMs = 0; stallStartMs = 0; stalls = 0; stalledMs = 0; maxStalledMs = 0; seekStartMs = 0; seekRebufferingMs = 0
            val source = sources.createMediaSource(MediaItem.Builder().setUri(item.uri).setMediaId(media.fileId).build())
            beginOutput(media.trackUri, positionMs) { exo.setMediaSource(source, positionMs) }
            loadAtMs = System.currentTimeMillis()
            item.loadedAtMs = loadAtMs
            // Clear pending-load suppression on the player thread before prepare() so immediate READY/Playing/Error events are delivered.
            if (pendingDec.compareAndSet(true, false)) loadsPending.decrementAndGet()
            exo.prepare()
            val reuseTag = when {
                validCachedRecent != null -> " (cached DRM session reused)"
                preloaded -> " (preloaded: session and first segment ready)"
                else -> ""
            }
            log("load ${media.trackUri} @$positionMs play=$playWhenReady$reuseTag")
        }
    }

    override fun warmMedia(media: PlayableMedia, licence: LicenceChannel) {
        if (released) return
        warmingFileId = media.fileId
        backgroundPreloadFileIds.remove(media.fileId)
        registerPsshOwner(media.fileId, media.widevinePssh)
        val uri = uriOf(media)
        if (items[uri]?.isCancelled == false && (preloadFileId == media.fileId || preloads.containsKey(media.fileId))) return
        // Warm CDN segments and the Widevine certificate only: load() runs moments later and
        // acquires the single DRM session via exo.prepare(), avoiding a duplicate /widevine-license
        // POST on every play or skip (which triggered Spotify 429 rate limits).
        preloadInternal(media, licence, isBackgroundPreload = false, acquireDrmSession = false)
    }

    override fun preload(media: PlayableMedia, licence: LicenceChannel) {
        if (backgroundPreloadFileIds.size > 32) backgroundPreloadFileIds.clear()
        backgroundPreloadFileIds.add(media.fileId)
        preloadInternal(media, licence, isBackgroundPreload = true, acquireDrmSession = true)
    }

    private fun preloadInternal(
        media: PlayableMedia,
        licence: LicenceChannel,
        isBackgroundPreload: Boolean,
        acquireDrmSession: Boolean,
    ) {
        if (released) return
        preloadFileId = media.fileId
        registerPsshOwner(media.fileId, media.widevinePssh)
        val pGen = preloadGen.incrementAndGet()
        this.licence = licence
        scope.launch {
            if (released || pGen != preloadGen.get()) return@launch
            val uri = uriOf(media)
            val existing = items[uri]
            val item = if (existing != null && !existing.isCancelled) existing else CdnItem(media, http, cdnHostPreference, log).also { items[uri] = it }
            fun dropIfUnused() {
                if (current !== item && loadingFileId != media.fileId && warmingFileId != media.fileId && preloadFileId != media.fileId && !preloads.containsKey(media.fileId)) {
                    items.remove(uri, item)
                    item.cancel()
                }
            }
            val job = scope.async {
                runCatching { item.prefetch() }.onFailure { if (it !is CancellationException) log("preload ${media.trackUri}: CDN failed: ${it.message}") }
                Unit
            }
            item.prefetchJob = job
            if (media.widevinePssh == null) {
                runCatching { job.await() }
            }
            if (released || pGen != preloadGen.get()) {
                dropIfUnused()
                return@launch
            }
            if (isBackgroundPreload && licenceTraffic.isPreloadSuppressed()) {
                log("preload ${media.trackUri}: first segment in memory, licence deferred (traffic guard)")
                return@launch
            }
            withTimeoutOrNull(CERT_WAIT_MS) { ensureCertificate(licence) }
            if (released || pGen != preloadGen.get()) {
                dropIfUnused()
                return@launch
            }
            withContext(appDispatcher) { if (!released) holdDrm() }
            if (!acquireDrmSession) {
                return@launch
            }
            if (released || pGen != preloadGen.get()) {
                dropIfUnused()
                return@launch
            }
            if (item.peekInit() == null) {
                runCatching { withTimeoutOrNull(1_500L) { item.awaitInit() } }
            }
            val initPssh = item.peekInit()?.let(::widevinePssh)
            registerPsshOwner(media.fileId, initPssh)
            val pssh = initPssh ?: media.widevinePssh
            if (pssh == null) return@launch log("preload ${media.trackUri}: no pssh, licence at load")
            val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setDrmInitData(DrmInitData(DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, pssh))).build()
            withContext(appDispatcher) {
                if (released || pGen != preloadGen.get() || preloads.containsKey(media.fileId)) {
                    dropIfUnused()
                    return@withContext
                }
                if (recentDrmSessions[media.fileId]?.state == DrmSession.STATE_OPENED_WITH_KEYS) {
                    log("preload ${media.trackUri}: first segment in memory, cached DRM session ready")
                    return@withContext
                }
                if (isBackgroundPreload && licenceTraffic.isPreloadSuppressed()) {
                    log("preload ${media.trackUri}: first segment in memory, licence deferred (traffic guard)")
                    return@withContext
                }
                val session = withContext(Handler(exo.playbackLooper).asCoroutineDispatcher()) {
                    if (released || (pGen != preloadGen.get() && loadingFileId != media.fileId && warmingFileId != media.fileId)) null
                    else {
                        acquiringSessionFileId = media.fileId
                        try {
                            drm.acquireSession(null, format)
                        } finally {
                            acquiringSessionFileId = null
                        }
                    }
                }
                if (session != null) {
                    if (released || (pGen != preloadGen.get() && loadingFileId != media.fileId && warmingFileId != media.fileId)) {
                        releaseOnPlayback(session)
                        dropIfUnused()
                    } else {
                        preloads[media.fileId] = session
                        log("preload ${media.trackUri}: first segment in memory, licence requested")
                    }
                } else {
                    dropIfUnused()
                }
            }
        }
    }

    private fun releaseOnPlayback(s: DrmSession) { Handler(exo.playbackLooper).post { s.release(null) } }

    override fun prepareSwitch(keepPreloadedFileId: String?, fadeOutMs: Long) {
        if (released) return
        if (keepPreloadedFileId == null || warmingFileId != keepPreloadedFileId) {
            warmingFileId = null
        }
        if (keepPreloadedFileId == null || preloadFileId != keepPreloadedFileId) {
            preloadGen.incrementAndGet()
        }
        // The loader may already be waiting on a segment that lookahead started. Keep both
        // the item and its in-flight requests until a replacement actually loads.
        abortPendingIo(keepFileId = keepPreloadedFileId, keepSecondFileId = current?.media?.fileId)
        items.entries.removeAll { (key, item) ->
            val fid = item.media.fileId
            if ((keepPreloadedFileId != null && fid == keepPreloadedFileId) || key == currentUri) {
                false
            } else {
                item.cancel()
                true
            }
        }
        if (fadeOutMs >= 50L) {
            fadeOutCurrent(fadeOutMs)
        }
    }

    override fun pause() = onPlayer {
        wantsPlay = false
        abandonAudioFocusLocked()
        outgoingExo?.pause()
        // Already paused (or idle/ended/focus-suppressed where evaluate() returns early): confirm it.
        if (!exo.playWhenReady || exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED ||
            exo.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            exo.pause()
            status = Status.PAUSED
            emit(PlayerEvent.Paused(position()))
        } else {
            exo.pause()
        }
    }

    override fun resume() = onPlayer {
        if (!muted && !ensureAudioFocusLocked()) {
            if (delayedFocusPending) {
                wantsPlay = true
                pausedByTransientFocusLoss = true
                exo.pause()
                evaluate()
            } else {
                wantsPlay = false
                pausedByTransientFocusLoss = false
                exo.pause()
                status = Status.PAUSED
                emit(PlayerEvent.Paused(position()))
                onPlayerPause?.invoke("audio focus lost")
            }
            return@onPlayer
        }
        wantsPlay = true
        if (current != null && exo.playbackState == Player.STATE_IDLE) {
            exo.prepare()
        } else if (current != null && exo.playbackState == Player.STATE_ENDED) {
            endedSent = false
            seekOutput(0)
            exo.prepare()
        }
        // Resetting playWhenReady before play() prompts Media3 to re-request audio focus after suppression.
        if (!muted && exo.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            exo.playWhenReady = false
        }
        if (crossfadeActive && outgoingExo != null) {
            outgoingExo?.play()
            handler.removeCallbacks(crossfadeTick)
            handler.post(crossfadeTick)
        } else if (singleFadeActive || singleFadeGain < 0.99f) {
            if (singleFadeTo < 0.99f) {
                singleFadeActive = false
                singleFadeGain = 1f
                applyCrossfadeGainLocked()
            } else {
                handler.removeCallbacks(crossfadeTick)
                handler.post(crossfadeTick)
            }
        }
        if (exo.isPlaying) {
            if (status == Status.PLAYING) emit(PlayerEvent.Playing(position())) else evaluate()
        } else {
            playOutput()
            evaluate()
        }
    }

    override fun seekTo(positionMs: Long) {
        if (positionMs >= LicenceTrafficController.CLEAR_DEFER_MAX_START_POS_MS) {
            currentTrackSoughtEncrypted = true
            wakeLicenceDeferral(current?.media?.fileId ?: loadingFileId)
        }
        onPlayer {
            if (crossfadeActive || singleFadeActive) cancelCrossfadeLocked(restoreVolume = true)
            seekPending = true
            seekStartMs = System.currentTimeMillis()
            endedSent = false
            seekOutput(positionMs)
            evaluate()
        }
    }

    override fun stop() {
        loadingFileId = null
        loadingTrackUri = null
        warmingFileId = null
        backgroundPreloadFileIds.clear()
        loadGen.incrementAndGet()
        preloadGen.incrementAndGet()
        activeCertJob.getAndSet(null)?.cancel()
        abortPendingIo()
        onPlayer {
            cancelCrossfadeLocked(restoreVolume = false)
            current = null
            currentUri = ""
            loadedSent = false
            endedSent = false
            status = null
            seekPending = false
            wantsPlay = false
            abandonAudioFocusLocked()
            handler.removeCallbacks(ticker)
            exo.stop()
            exo.clearMediaItems()
            handedOverSession?.let(::releaseOnPlayback)
            handedOverSession = null
            preloads.values.forEach(::releaseOnPlayback)
            preloads.clear()
            clearRecentDrmSessionsLocked()
            items.values.forEach { it.cancel() }
            items.clear()
        }
    }

    override fun setVolume(volume: Int) = onPlayer {
        this.volume = volume.coerceIn(0, 65535) / 65535f
        applyCrossfadeGainLocked()
    }

    override fun fadeOutCurrent(durationMs: Long) = onPlayer {
        if (released || current == null || muted || durationMs < 50L) return@onPlayer
        if (crossfadeActive) {
            cancelCrossfadeLocked(restoreVolume = false)
        }
        singleFadeActive = true
        singleFadeDurationMs = durationMs
        singleFadeStartMs = System.currentTimeMillis()
        singleFadeFrom = singleFadeGain.coerceIn(0.02f, 1f)
        singleFadeTo = 0.02f
        handler.removeCallbacks(crossfadeTick)
        handler.post(crossfadeTick)
    }

    override fun cancelCrossfade() = onPlayer {
        if (released) return@onPlayer
        cancelCrossfadeLocked(restoreVolume = true)
    }

    override fun restoreFadeOut() = onPlayer {
        if (released || crossfadeActive) return@onPlayer
        if (singleFadeActive || singleFadeGain < 0.99f) {
            if (exo.isPlaying) {
                singleFadeActive = true
                singleFadeDurationMs = 80L
                singleFadeStartMs = System.currentTimeMillis()
                singleFadeFrom = singleFadeGain.coerceIn(0.02f, 1f)
                singleFadeTo = 1f
                handler.removeCallbacks(crossfadeTick)
                handler.post(crossfadeTick)
            } else {
                singleFadeActive = false
                singleFadeGain = 1f
                applyCrossfadeGainLocked()
            }
        }
    }

    /**
     * Muted (a listen mirror: another player is heard): silent, without the audio focus, and an
     * unplugged headset does not pause it (the heard player decides). It still fetches the song,
     * asks its licence and plays it through at its pace, but decrypts and decodes nothing (see
     * [MirrorAudioRenderer]): that was about a sixth of a core for every song the app played itself.
     */
    override fun setMuted(muted: Boolean) = onPlayer {
        if (this.muted == muted) return@onPlayer
        this.muted = muted
        if (muted) {
            cancelCrossfadeLocked(restoreVolume = false)
            abandonAudioFocusLocked()
        } else if (wantsPlay) {
            ensureAudioFocusLocked()
        }
        exo.setHandleAudioBecomingNoisy(!muted)
        applyCrossfadeGainLocked()
        audioRenderer?.let { renderer ->
            val message = exo.createMessage(renderer).setType(MirrorAudioRenderer.MSG_SET_SILENT).setPayload(muted)
            val trackUri = current?.media?.trackUri
            if (!muted && trackUri != null) {
                beginOutput(trackUri, exo.currentPosition) { message.send() }
                evaluate()
            } else message.send()
        }
        log("player: ${if (muted) "silent (mirror, not decoded)" else "decoded and heard"}")
    }

    override fun metrics(): PlaybackMetrics {
        val item = current ?: return PlaybackMetrics()
        val ongoing = stallStartMs.takeIf { it > 0 }?.let { System.currentTimeMillis() - it } ?: 0
        return PlaybackMetrics(
            totalBytes = item.totalBytes.get(),
            firstBytesLatencyMs = item.firstBytesLatencyMs,
            initialBufferingMs = initialBufferingMs,
            stalls = stalls,
            stalledMs = stalledMs + ongoing,
            maxStalledMs = maxOf(maxStalledMs, ongoing),
            seekRebufferingMs = seekRebufferingMs,
            bandwidthAvgBps = item.bandwidthBps(),
            segmentsFetched = item.segmentsFetched.get(),
        )
    }

    /** Frees the player and its thread; the object is unusable afterwards. */
    fun release() {
        released = true
        loadingFileId = null
        warmingFileId = null
        backgroundPreloadFileIds.clear()
        loadGen.incrementAndGet()
        preloadGen.incrementAndGet()
        activeCertJob.getAndSet(null)?.cancel()
        abortPendingIo()
        enqueue {
            withContext(appDispatcher) {
                handler.removeCallbacks(outputStartPoll)
                handler.removeCallbacks(clearUnderruns)
                recentUnderruns.value = false
                cancelCrossfadeLocked(restoreVolume = false)
                abandonAudioFocusLocked()
                handedOverSession?.let(::releaseOnPlayback)
                handedOverSession = null
                preloads.values.forEach(::releaseOnPlayback)
                preloads.clear()
                clearRecentDrmSessionsLocked()
                items.values.forEach { it.cancel() }
                items.clear()
                if (drmHeld) Handler(exo.playbackLooper).post { drm.release() }
                exo.release()
            }
            playbackThread?.quitSafely()
            thread?.quitSafely()
            commands.close()
            scope.cancel()
        }
    }

    private fun uriOf(media: PlayableMedia) = "danyfy-cdn://audio/${media.fileId}"

    // ------------------------------------------------------------------ events

    private val outputStartPoll = Runnable { evaluate() }

    private val ticker = object : Runnable {
        override fun run() {
            if (current != null && exo.isPlaying && status == Status.PLAYING) {
                emit(PlayerEvent.Position(position()))
                // A track that starts on time, at most 250 ms between reports (the core asks for <= 500).
                handler.postDelayed(this, 250)
            }
        }
    }

    private fun seeked() {
        if (!seekPending) return
        seekPending = false
        if (seekStartMs > 0) seekRebufferingMs += System.currentTimeMillis() - seekStartMs
        seekStartMs = 0
        emit(PlayerEvent.Seeked(exo.currentPosition.coerceAtLeast(0)))
    }

    /** Reopen the media once so Media3 can acquire a new licence for the same track. */
    private fun retryMissingDrmKey(error: PlaybackException): Boolean {
        val item = current ?: return false
        val resourceBusyWithCache = recentDrmSessions.isNotEmpty() && isDrmResourceBusy(error)
        if (retriedMissingKey || muted || (!isMissingDrmKey(error) && !resourceBusyWithCache)) return false
        retriedMissingKey = true
        val resumeAt = position()
        val media = item.media
        if (resourceBusyWithCache) {
            log("Widevine CDM sessions busy with cache active, clearing DRM session cache and reloading once")
            concurrentDrmBlocked = true
            maxCachedDrmSessions = 0
        } else {
            log("Widevine key missing at $resumeAt ms, reloading the current track once")
        }
        if (outgoingExo != null) concurrentDrmBlocked = true
        cancelCrossfadeLocked(restoreVolume = true)
        // Release the failed session and any lookahead/cached sessions before preparing the new source.
        preloadGen.incrementAndGet()
        abortPendingIo(keepFileId = media.fileId)
        pendingLicenceFileId = media.fileId
        handedOverSession?.let(::releaseOnPlayback)
        handedOverSession = null
        preloads.values.forEach(::releaseOnPlayback)
        preloads.clear()
        clearRecentDrmSessionsLocked()
        handler.removeCallbacks(ticker)
        status = null
        exo.stop()
        val source = sources.createMediaSource(
            MediaItem.Builder().setUri(item.uri).setMediaId(media.fileId).build(),
        )
        beginOutput(media.trackUri, resumeAt) { exo.setMediaSource(source, resumeAt) }
        exo.prepare()
        return true
    }

    /** If software Widevine L3 failed CDM/provisioning/licence setup, fall back once to L1. */
    private fun retryWithoutL3(error: PlaybackException): Boolean {
        val item = current ?: return false
        if (!useL3 || forceL3 || retriedWithoutL3 || muted || !isDrmSecurityLevelFailure(error)) return false
        retriedWithoutL3 = true
        useL3 = false
        val resumeAt = position()
        val media = item.media
        log("widevine L3 failed (${error.errorCodeName}: ${formatPlaybackErrorCause(error)}), falling back to L1")
        cancelCrossfadeLocked(restoreVolume = true)
        preloadGen.incrementAndGet()
        abortPendingIo(keepFileId = media.fileId)
        pendingLicenceFileId = media.fileId
        handedOverSession?.let(::releaseOnPlayback)
        handedOverSession = null
        preloads.values.forEach(::releaseOnPlayback)
        preloads.clear()
        clearRecentDrmSessionsLocked()
        handler.removeCallbacks(ticker)
        status = null
        exo.stop()
        val oldDrm = drm
        val wasHeld = drmHeld
        drmHeld = false
        buildDrmAndSources()
        val newDrm = drm
        drmHeld = true
        val playbackLooper = exo.playbackLooper
        Handler(playbackLooper).post {
            if (wasHeld) runCatching { oldDrm.release() }
            newDrm.setPlayer(playbackLooper, PlayerId.UNSET)
            newDrm.prepare()
        }
        val source = sources.createMediaSource(
            MediaItem.Builder().setUri(item.uri).setMediaId(media.fileId).build(),
        )
        beginOutput(media.trackUri, resumeAt) { exo.setMediaSource(source, resumeAt) }
        exo.prepare()
        return true
    }

    /** One status from Media3's three flags: what Spotify is told depends on audio really playing. */
    private fun evaluate() {
        handler.removeCallbacks(outputStartPoll)
        if (current == null || exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED) return
        val waitingForOutput = exo.isPlaying && !muted && !outputClock.started()
        if (waitingForOutput) handler.postDelayed(outputStartPoll, 25)
        val s = when {
            exo.isPlaying && !waitingForOutput -> Status.PLAYING
            !exo.playWhenReady || exo.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE -> Status.PAUSED
            else -> Status.BUFFERING
        }
        if (s == status) return
        status = s
        handler.removeCallbacks(ticker)
        val pos = position()
        when (s) {
            Status.PLAYING -> {
                if (loadAtMs > 0) {
                    log("first audio ${System.currentTimeMillis() - loadAtMs} ms after load, at $pos ms")
                    loadAtMs = 0
                }
                if (crossfadeActive || singleFadeActive) {
                    crossfadeTick.run()
                }
                emit(PlayerEvent.Playing(pos))
                handler.postDelayed(ticker, 250)
            }
            Status.PAUSED -> emit(PlayerEvent.Paused(pos))
            Status.BUFFERING -> emit(PlayerEvent.Buffering(pos))
        }
    }

    private inner class Events : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (current == null) return
            val now = System.currentTimeMillis()
            when (state) {
                Player.STATE_READY -> {
                    handedOverSession?.let(::releaseOnPlayback)
                    handedOverSession = null
                    if (!loadedSent) {
                        loadedSent = true
                        current?.loadedAtMs?.let { initialBufferingMs = now - it }
                        emit(PlayerEvent.Loaded(exo.duration.takeIf { it != C.TIME_UNSET } ?: current!!.media.durationMs))
                    }
                    if (stallStartMs > 0) {
                        val d = now - stallStartMs
                        stalledMs += d
                        maxStalledMs = maxOf(maxStalledMs, d)
                        stallStartMs = 0
                        log("audio stream recovered after $d ms of buffering")
                    }
                    seeked()
                }
                Player.STATE_BUFFERING -> if (loadedSent && !seekPending && exo.playWhenReady) {
                    stalls++
                    stallStartMs = now
                    log("audio stream buffering at ${position()} ms, ${exo.totalBufferedDuration} ms queued")
                }
                Player.STATE_ENDED -> if (!endedSent) {
                    endedSent = true
                    handler.removeCallbacks(ticker)
                    status = null
                    val end = exo.duration.takeIf { it != C.TIME_UNSET } ?: position()
                    log("ended at $end ms")
                    emit(PlayerEvent.Ended(end))
                }
            }
            evaluate()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = evaluate()

        override fun onPlaybackSuppressionReasonChanged(reason: Int) = evaluate()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && current != null && wantsPlay) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) wantsPlay = false
                when (reason) {
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> onPlayerPause?.invoke("audio focus lost")
                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> onPlayerPause?.invoke("audio becoming noisy")
                }
            }
            evaluate()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // A seek inside buffered data may not leave READY: report it once the position moved.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && exo.playbackState == Player.STATE_READY) handler.post {
                if (exo.playbackState == Player.STATE_READY) seeked()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (released || isSupersededPlaybackError(loadsPending.get(), current, error)) {
                log("error ignored (superseded): ${error.errorCodeName}")
                return
            }
            val retrySpec = crossfadeRetrySpec
            if (outgoingExo != null && !loadedSent && retrySpec != null) {
                log("concurrent crossfade failed (${error.errorCodeName}), retrying single-deck playback")
                concurrentDrmBlocked = true
                maxCachedDrmSessions = 0
                clearRecentDrmSessionsLocked()
                cancelCrossfadeLocked(restoreVolume = false)
                crossfadeRetrySpec = null
                handedOverSession?.let(::releaseOnPlayback)
                handedOverSession = null
                exo.removeListener(exoListener)
                exo.stop()
                exo.release()
                exo = buildExo().also { it.addListener(exoListener) }
                exo.volume = if (muted) 0f else volume
                exo.playWhenReady = wantsPlay
                pendingLicenceFileId = retrySpec.media.fileId
                val source = sources.createMediaSource(
                    MediaItem.Builder().setUri(uriOf(retrySpec.media)).setMediaId(retrySpec.media.fileId).build(),
                )
                beginOutput(retrySpec.media.trackUri, retrySpec.positionMs) { exo.setMediaSource(source, retrySpec.positionMs) }
                exo.prepare()
                return
            }
            if (retryMissingDrmKey(error)) return
            if (retryWithoutL3(error)) return
            cancelCrossfadeLocked(restoreVolume = false)
            handedOverSession?.let(::releaseOnPlayback)
            handedOverSession = null
            val why = formatPlaybackErrorCause(error)
            log("error ${error.errorCodeName}: $why")
            handler.removeCallbacks(ticker)
            status = null
            emit(PlayerEvent.Error("${error.errorCodeName}: $why", position()))
        }
    }

    private inner class OutgoingEvents : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED || state == Player.STATE_IDLE) {
                handleOutgoingFinishedLocked()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            log("outgoing crossfade stopped early (${error.errorCodeName})")
            if ("DRM" in error.errorCodeName || "DECODER" in error.errorCodeName) {
                concurrentDrmBlocked = true
                maxCachedDrmSessions = 0
                clearRecentDrmSessionsLocked()
            }
            handleOutgoingFinishedLocked()
        }
    }

    private val crossfadeTick = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            if (released) return
            if (crossfadeActive) {
                if (exo.isPlaying && outputClock.started()) {
                    crossfadeRetrySpec = null
                    if (crossfadeStartMs == 0L) {
                        val outDur = outgoingExo?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }
                            ?: outgoingItem?.media?.durationMs ?: 0L
                        val outPos = outgoingExo?.currentPosition?.coerceAtLeast(0L) ?: 0L
                        val outLeft = if (outDur > 0L) (outDur - outPos).coerceAtLeast(1L) else crossfadeDurationMs
                        crossfadeDurationMs = minOf(crossfadeDurationMs, outLeft).coerceAtLeast(200L)
                        crossfadeStartMs = System.currentTimeMillis()
                        crossfadeFailsafeAtMs = crossfadeStartMs + crossfadeDurationMs + 2_000L
                    }
                    val elapsed = (position() - crossfadeBasePosMs).coerceAtLeast(0L)
                    val raw = if (crossfadeDurationMs <= 0L) 1f else (elapsed.toFloat() / crossfadeDurationMs).coerceIn(0f, 1f)
                    crossfadeProgress = maxOf(crossfadeProgress, raw)
                    applyCrossfadeGainLocked()
                    if (crossfadeProgress >= 1f || outgoingExo == null || outgoingExo?.playbackState == Player.STATE_ENDED ||
                        System.currentTimeMillis() >= crossfadeFailsafeAtMs
                    ) {
                        cancelCrossfadeLocked(restoreVolume = true)
                    } else {
                        handler.postDelayed(this, CROSSFADE_TICK_MS)
                    }
                } else {
                    exo.volume = 0f
                    if ((!wantsPlay || !exo.playWhenReady) && outgoingExo?.playWhenReady == true) {
                        outgoingExo?.pause()
                    }
                    if (outgoingExo == null || System.currentTimeMillis() >= crossfadeFailsafeAtMs) {
                        handleOutgoingFinishedLocked()
                    } else {
                        handler.postDelayed(this, CROSSFADE_TICK_MS)
                    }
                }
            } else if (singleFadeActive) {
                if (exo.isPlaying) {
                    if (singleFadeStartMs == 0L) singleFadeStartMs = System.currentTimeMillis()
                    val raw = if (singleFadeDurationMs <= 0L) 1f else ((System.currentTimeMillis() - singleFadeStartMs).toFloat() / singleFadeDurationMs).coerceIn(0f, 1f)
                    singleFadeGain = singleFadeFrom + (singleFadeTo - singleFadeFrom) * raw
                    applyCrossfadeGainLocked()
                    if (raw >= 1f) {
                        singleFadeActive = false
                        if (singleFadeTo >= 0.99f) {
                            singleFadeGain = 1f
                            applyCrossfadeGainLocked()
                        }
                    } else {
                        handler.postDelayed(this, CROSSFADE_TICK_MS)
                    }
                } else if (wantsPlay && exo.playWhenReady) {
                    handler.postDelayed(this, CROSSFADE_TICK_MS)
                }
            }
        }
    }

    private fun applyCrossfadeGainLocked() {
        val g = if (muted) 0f else volume * focusDuckScale
        if (crossfadeActive) {
            val angle = crossfadeProgress.coerceIn(0f, 1f) * (Math.PI / 2.0)
            exo.volume = g * kotlin.math.sin(angle).toFloat()
            outgoingExo?.volume = g * kotlin.math.cos(angle).toFloat()
        } else if (singleFadeActive) {
            exo.volume = g * singleFadeGain.coerceIn(0f, 1f)
        } else {
            exo.volume = g
        }
    }

    private fun handleOutgoingFinishedLocked() {
        val currentFraction = kotlin.math.sin(crossfadeProgress.coerceIn(0f, 1f) * (Math.PI / 2.0)).toFloat().coerceIn(0f, 1f)
        val wasCrossfading = crossfadeActive
        cancelCrossfadeLocked(restoreVolume = false)
        if (wasCrossfading && currentFraction < 0.98f && current != null && !muted) {
            singleFadeActive = true
            singleFadeFrom = maxOf(currentFraction, 0.05f)
            singleFadeTo = 1f
            singleFadeGain = singleFadeFrom
            singleFadeDurationMs = 400L
            singleFadeStartMs = if (exo.isPlaying) System.currentTimeMillis() else 0L
            applyCrossfadeGainLocked()
            handler.removeCallbacks(crossfadeTick)
            handler.postDelayed(crossfadeTick, CROSSFADE_TICK_MS)
        } else {
            applyCrossfadeGainLocked()
        }
    }

    private fun cancelCrossfadeLocked(restoreVolume: Boolean) {
        handler.removeCallbacks(crossfadeTick)
        crossfadeActive = false
        crossfadeStartMs = 0L
        crossfadeDurationMs = 0L
        crossfadeBasePosMs = 0L
        crossfadeProgress = 0f
        crossfadeRetrySpec = null
        singleFadeActive = false
        singleFadeGain = 1f
        outgoingExo?.let { old ->
            runCatching {
                old.removeListener(outgoingListener)
                old.stop()
                old.clearMediaItems()
                old.release()
            }
        }
        outgoingExo = null
        outgoingItem?.let { stale ->
            if (stale !== current) {
                items.remove(stale.uri.toString(), stale)
                stale.cancel()
            }
        }
        outgoingItem = null
        if (restoreVolume) applyCrossfadeGainLocked()
    }

    // ------------------------------------------------------------------ licences

    /** Media3's DRM requests, run on its DRM request thread: blocking there is what it expects. */
    private inner class LicenceCallback : MediaDrmCallback {
        override fun executeKeyRequest(uuid: java.util.UUID, request: ExoMediaDrm.KeyRequest): ByteArray {
            val channel = licence ?: throw failure("no licence channel", null)
            val ownerFileId: String?
            val schemeDatas: List<DrmInitData.SchemeData>?
            val isCacheRetain: Boolean
            synchronized(keyRequestOwners) {
                ownerFileId = keyRequestOwners[request]
                schemeDatas = keyRequestSchemeDatas[request]
                isCacheRetain = keyRequestCacheRetain.remove(request) == true
            }
            val resolvedOwner = ownerFileId
                ?: current?.media?.fileId
                ?: loadingFileId
                ?: warmingFileId
                ?: pendingLicenceFileId
            if (isCacheRetain) {
                throw failure("cache retain skipped", CancelledAudioException("cache retain skipped", fileId = resolvedOwner))
            }
            val backgroundPreload = isBackgroundPreloadFileId(resolvedOwner)
            if (backgroundPreload && (licenceTraffic.isPreloadSuppressed() || resolvedOwner != preloadFileId)) {
                log("licence skipped for background preload ($resolvedOwner)")
                throw failure("preload licence skipped", CancelledAudioException("preload licence skipped", fileId = resolvedOwner))
            }
            val item = current?.takeIf { it.media.fileId == resolvedOwner }
                ?: items.values.firstOrNull { it.media.fileId == resolvedOwner }
            val hasClearLeadIn = item?.hasClearLeadIn == true
            val firstSeg = item?.media?.segments?.firstOrNull()
            val timescale = item?.media?.timescale ?: 0
            val firstSegMs = if (firstSeg != null && timescale > 0) (firstSeg.duration * 1_000L) / timescale else 0L
            val trackLoadedAtMs = item?.loadedAtMs?.takeIf { it > 0L } ?: loadAtMs
            val wakeSignal = resolvedOwner?.let { licenceWakeSignals.computeIfAbsent(it) { CompletableDeferred() } }

            val t0 = System.currentTimeMillis()
            var networkStarted = false
            val deferred = scope.async {
                if (!backgroundPreload) {
                    val plan = licenceTraffic.activeDelayPlan(
                        trackLoadedAtMs = trackLoadedAtMs,
                        startPosMs = currentTrackStartPosMs,
                        soughtToEncrypted = currentTrackSoughtEncrypted,
                        hasClearLeadIn = hasClearLeadIn,
                        firstSegmentMs = firstSegMs,
                    )
                    if (plan.deferDelayMs > 0L && wakeSignal != null) {
                        log("licence: deferring ${plan.deferDelayMs} ms during clear intro ($resolvedOwner)")
                        withTimeoutOrNull(plan.deferDelayMs) { wakeSignal.await() }
                    }
                    val remainingPaceMs = licenceTraffic.remainingActivePaceMs()
                    if (remainingPaceMs > 0L) {
                        log("licence: pacing ${remainingPaceMs} ms after recent 429 ($resolvedOwner)")
                        delay(remainingPaceMs)
                    }
                }
                networkStarted = true
                licenceTraffic.noteAttempt()
                channel.licence(request.data)
            }
            val job = LicenceJob(resolvedOwner, deferred)
            inFlightLicenceJobs.add(job)
            return try {
                runBlocking { deferred.await() }.also {
                    licenceTraffic.noteSuccess()
                    if (resolvedOwner != null && !schemeDatas.isNullOrEmpty()) {
                        if (licensedSchemeDatas.size > 64) licensedSchemeDatas.clear()
                        licensedSchemeDatas[resolvedOwner] = schemeDatas
                    }
                    log("licence: challenge ${request.data.size} B -> licence ${it.size} B in ${System.currentTimeMillis() - t0} ms")
                }
            } catch (e: CancellationException) {
                val label = if (networkStarted) "licence cancelled" else "licence deferred and skipped (quick skip)"
                log("$label after ${System.currentTimeMillis() - t0} ms")
                throw failure("licence cancelled", CancelledAudioException("licence cancelled", e, resolvedOwner))
            } catch (e: EngineException.RateLimited) {
                licenceTraffic.noteRateLimited(e.retryAfterMs)
                log("licence refused after ${System.currentTimeMillis() - t0} ms: ${e.message}")
                if (isBackgroundPreloadFileId(resolvedOwner)) {
                    throw failure("preload licence rate-limited", PreloadLicenceRateLimitedException(resolvedOwner, e))
                }
                throw failure("licence", e)
            } catch (e: Exception) {
                log("licence refused after ${System.currentTimeMillis() - t0} ms: ${e.message}")
                throw failure("licence", e)
            } finally {
                inFlightLicenceJobs.remove(job)
            }
        }

        /** Device provisioning goes to Google's server named by the CDM, as Media3's HttpMediaDrmCallback does it. */
        override fun executeProvisionRequest(uuid: java.util.UUID, request: ExoMediaDrm.ProvisionRequest): ByteArray {
            val url = request.defaultUrl + "&signedRequest=" + String(request.data, Charsets.UTF_8)
            log("widevine: provisioning the device")
            return try {
                val r = runBlocking { http.request(HttpRequest("POST", url, emptyMap())) }
                if (r.status !in 200..299) throw java.io.IOException("HTTP ${r.status}")
                r.body
            } catch (e: Exception) {
                log("widevine: provisioning failed: ${e.message}")
                throw failure("provisioning", e)
            }
        }

        private fun failure(what: String, cause: Throwable?) =
            MediaDrmCallbackException(DataSpec(Uri.EMPTY), Uri.EMPTY, emptyMap(), 0, cause ?: java.io.IOException(what))
    }

    internal companion object {
        const val CERT_WAIT_MS = 3_000L
        const val CROSSFADE_TICK_MS = 40L
        val sharedLicenceTraffic = LicenceTrafficController()
    }
}

internal data class LicenceDelayPlan(
    val deferDelayMs: Long,
    val paceDelayMs: Long,
)

/**
 * Coordinates Widevine licence traffic across track switches and device recycles:
 * - Defers active licence fetches during Spotify's ~10 s unencrypted clear intro so rapid skipping
 *   never burns licence quota (waking immediately on seek into encrypted audio).
 * - Suppresses speculative background preload licences while recovering from HTTP 429 or during
 *   high skip-rate bursts.
 * - Paces active-track licence probes cleanly after a 429 so skipping tracks during a throttle
 *   does not hammer Spotify's rate limiter every 1-2 s.
 */
internal class LicenceTrafficController(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val recentSuccessesMs = ArrayDeque<Long>()
    private val recentAttemptsMs = ArrayDeque<Long>()
    private var consecutive429s = 0
    private var preloadCooldownUntilMs = 0L
    private var activePaceUntilMs = 0L

    fun reset() = synchronized(lock) {
        recentSuccessesMs.clear()
        recentAttemptsMs.clear()
        consecutive429s = 0
        preloadCooldownUntilMs = 0L
        activePaceUntilMs = 0L
    }

    private fun pruneLocked(nowMs: Long) {
        val cutoff = nowMs - BURST_WINDOW_MS
        while (recentSuccessesMs.isNotEmpty() && recentSuccessesMs.first() < cutoff) recentSuccessesMs.removeFirst()
        while (recentAttemptsMs.isNotEmpty() && recentAttemptsMs.first() < cutoff) recentAttemptsMs.removeFirst()
    }

    fun isRateLimited(nowMs: Long = clock()): Boolean = synchronized(lock) {
        nowMs < preloadCooldownUntilMs
    }

    fun isPreloadSuppressed(nowMs: Long = clock()): Boolean = synchronized(lock) {
        pruneLocked(nowMs)
        nowMs < preloadCooldownUntilMs || recentSuccessesMs.size >= PRELOAD_SUPPRESS_BURST_COUNT
    }

    fun remainingActivePaceMs(nowMs: Long = clock()): Long = synchronized(lock) {
        (activePaceUntilMs - nowMs).coerceAtLeast(0L)
    }

    fun activeDelayPlan(
        trackLoadedAtMs: Long,
        startPosMs: Long,
        soughtToEncrypted: Boolean,
        hasClearLeadIn: Boolean,
        firstSegmentMs: Long,
        nowMs: Long = clock(),
    ): LicenceDelayPlan = synchronized(lock) {
        pruneLocked(nowMs)
        val paceDelay = (activePaceUntilMs - nowMs).coerceAtLeast(0L)
        val deferDelay = if (hasClearLeadIn &&
            firstSegmentMs >= MIN_CLEAR_SEGMENT_MS &&
            startPosMs < CLEAR_DEFER_MAX_START_POS_MS &&
            !soughtToEncrypted &&
            trackLoadedAtMs > 0L
        ) {
            val hot = recentSuccessesMs.size >= BURST_DEFERRAL_THRESHOLD || consecutive429s > 0
            val targetWindow = if (hot) {
                minOf(BURST_CLEAR_INTRO_DEFER_MS, firstSegmentMs - 3_500L)
            } else {
                minOf(NORMAL_CLEAR_INTRO_DEFER_MS, firstSegmentMs - 4_500L)
            }.coerceAtLeast(0L)
            (trackLoadedAtMs + targetWindow - nowMs).coerceAtLeast(0L)
        } else {
            0L
        }
        LicenceDelayPlan(deferDelayMs = deferDelay, paceDelayMs = paceDelay)
    }

    fun noteAttempt(nowMs: Long = clock()) = synchronized(lock) {
        pruneLocked(nowMs)
        recentAttemptsMs.addLast(nowMs)
    }

    fun noteSuccess(nowMs: Long = clock()) = synchronized(lock) {
        pruneLocked(nowMs)
        recentSuccessesMs.addLast(nowMs)
        consecutive429s = 0
        preloadCooldownUntilMs = 0L
        activePaceUntilMs = 0L
    }

    fun noteRateLimited(retryAfterMs: Long, nowMs: Long = clock()) = synchronized(lock) {
        pruneLocked(nowMs)
        val streak = ++consecutive429s
        val preloadFloor = (PRELOAD_429_COOLDOWN_MS * streak.coerceAtMost(2)).coerceAtMost(PRELOAD_429_MAX_COOLDOWN_MS)
        val preloadUntil = nowMs + maxOf(retryAfterMs, preloadFloor).coerceAtMost(PRELOAD_429_MAX_COOLDOWN_MS)
        if (preloadUntil > preloadCooldownUntilMs) preloadCooldownUntilMs = preloadUntil

        val activeFloor = if (streak >= 2) ACTIVE_429_BURST_GAP_MS else ACTIVE_429_MIN_GAP_MS
        val activeUntil = nowMs + maxOf(retryAfterMs, activeFloor).coerceAtMost(ACTIVE_429_MAX_GAP_MS)
        if (activeUntil > activePaceUntilMs) activePaceUntilMs = activeUntil
    }

    companion object {
        const val BURST_WINDOW_MS = 60_000L
        const val MIN_CLEAR_SEGMENT_MS = 8_000L
        const val CLEAR_DEFER_MAX_START_POS_MS = 4_000L
        const val NORMAL_CLEAR_INTRO_DEFER_MS = 4_500L
        const val BURST_CLEAR_INTRO_DEFER_MS = 6_000L
        const val BURST_DEFERRAL_THRESHOLD = 4
        const val PRELOAD_SUPPRESS_BURST_COUNT = 3
        const val PRELOAD_429_COOLDOWN_MS = 30_000L
        const val PRELOAD_429_MAX_COOLDOWN_MS = 60_000L
        const val ACTIVE_429_MIN_GAP_MS = 5_000L
        const val ACTIVE_429_BURST_GAP_MS = 6_000L
        const val ACTIVE_429_MAX_GAP_MS = 15_000L
    }
}

internal fun computeMaxCachedDrmSessions(
    securityLevel: String,
    reportedMaxSessions: Int?,
    concurrentDrmBlocked: Boolean,
): Int {
    if (concurrentDrmBlocked) return 0
    val cap = if (securityLevel.equals("L3", ignoreCase = true)) 6 else 2
    val headroom = reportedMaxSessions?.let { (it - 4).coerceAtLeast(0) } ?: cap
    return minOf(cap, headroom)
}

internal fun isDrmResourceBusy(error: PlaybackException): Boolean =
    generateSequence<Throwable>(error) { it.cause }.any { it is android.media.ResourceBusyException }

/** Marker for a background preload licence that hit HTTP 429 so Media3 stops immediately with zero retries. */
internal class PreloadLicenceRateLimitedException(
    val fileId: String?,
    cause: EngineException.RateLimited,
) : java.io.IOException("preload licence rate-limited ($fileId)", cause)

/**
 * DRM retry policy for [DefaultDrmSessionManager]:
 * - Never retries cancelled/superseded requests, preload 429s, or permanent 401/403 refusals.
 * - Rides out Spotify's active-track HTTP 429 throttle window calmly (5 s -> 7 s -> 9 s -> 11 s ->
 *   13 s -> 15 s = 60 s total, max 6 retries) so playback recovers automatically once the bucket
 *   refills instead of fatally pausing at 18 s.
 */
@OptIn(UnstableApi::class)
internal class DrmLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(DEFAULT_DRM_RETRIES) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val causes = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.toList()
        if (causes.any {
                it is CancelledAudioException ||
                    it is PreloadLicenceRateLimitedException ||
                    it is EngineException.Unauthorized ||
                    (it is EngineException.HttpStatus && it.status == 403)
            }
        ) {
            return C.TIME_UNSET
        }
        val rateLimited = causes.filterIsInstance<EngineException.RateLimited>().firstOrNull()
        if (rateLimited != null) {
            if (loadErrorInfo.errorCount > MAX_RATE_LIMIT_RETRIES) return C.TIME_UNSET
            val idx = (loadErrorInfo.errorCount - 1).coerceIn(0, RATE_LIMIT_BACKOFF_MS.lastIndex)
            val floor = RATE_LIMIT_BACKOFF_MS[idx]
            return maxOf(rateLimited.retryAfterMs, floor).coerceAtMost(RATE_LIMIT_MAX_RETRY_MS)
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    companion object {
        const val DEFAULT_DRM_RETRIES = 3
        const val MAX_RATE_LIMIT_RETRIES = 6
        val RATE_LIMIT_BACKOFF_MS = longArrayOf(5_000L, 7_000L, 9_000L, 11_000L, 13_000L, 15_000L)
        const val RATE_LIMIT_MAX_RETRY_MS = 30_000L
    }
}

internal fun isMissingDrmKey(error: PlaybackException): Boolean =
    generateSequence(error.cause) { it.cause }
        .any { it is MediaCodec.CryptoException && it.errorCode == MediaCodec.CryptoException.ERROR_NO_KEY }

internal fun isDrmSecurityLevelFailure(error: PlaybackException): Boolean {
    val isDrmCode = when (error.errorCode) {
        PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
        PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
        PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
        PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
        PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
        -> true
        else -> false
    }
    if (!isDrmCode || isMissingDrmKey(error)) return false
    val transientOrAuthCause = generateSequence<Throwable>(error) { it.cause }.any { cause ->
        cause is CancelledAudioException ||
            cause is EngineException.RateLimited ||
            cause is EngineException.Unauthorized ||
            cause is java.net.UnknownHostException ||
            cause is java.net.SocketTimeoutException ||
            cause is java.net.ConnectException ||
            cause is javax.net.ssl.SSLException
    }
    return !transientOrAuthCause
}

internal fun isSupersededPlaybackError(loadsPending: Int, current: CdnItem?, error: PlaybackException): Boolean {
    if (loadsPending > 0 || current == null || current.isCancelled) return true
    val activeFileId = current.media.fileId
    val cancelledCause = generateSequence<Throwable>(error) { it.cause }
        .filterIsInstance<CancelledAudioException>()
        .firstOrNull()
    return cancelledCause != null && (cancelledCause.fileId == null || cancelledCause.fileId != activeFileId)
}

internal fun formatPlaybackErrorCause(error: PlaybackException): String {
    val causes = generateSequence<Throwable>(error.cause) { it.cause }
        .mapNotNull { t ->
            val m = t.message?.takeIf { it.isNotBlank() }
            val simple = t::class.simpleName
            when {
                m != null && simple != null && simple !in m -> "$simple: $m"
                m != null -> m
                else -> simple
            }
        }
        .distinct()
        .toList()
    return causes.takeIf { it.isNotEmpty() }?.joinToString(" <- ") ?: error.message.orEmpty()
}
