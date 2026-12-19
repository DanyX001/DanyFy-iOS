package com.music.spotui.di

import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.danyfy.engine.android.BufferedPcmAudioSink
import com.danyfy.engine.android.PcmAudioOutput
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.cast.CastPlayback

/**
 * The local player: the extensions' streams, the device's own audio files and the downloads,
 * through Media3. While it plays, the account's player is paused or runs unheard as
 * the listen sync's mirror, and SongPlayer routes the controls here (player, mini player,
 * notification); the account's player picked as the audio source hands back to it.
 */
object LocalPlayer {
    /** Local playback is the current source. */
    val active = mutableStateOf(false)
    /** The play order, kept in step with the player's items (shuffle reorders it, see [setShuffle]). */
    private val tracks = mutableListOf<LocalTrack>()
    /** The order before shuffle, to go back to. */
    private var unshuffled: List<LocalTrack>? = null
    /**
     * The songs the user queued ("Play next", "Add to queue"), kept right after the current one
     * as Spotify's queue is (see [LocalQueueOrder]); a song leaves it when it starts.
     */
    private val queued: MutableSet<LocalTrack> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    private val isQueued: (LocalTrack) -> Boolean = { it in queued }
    /** The queued song playing now (the player then says it plays from the queue). */
    private var playingQueued: LocalTrack? = null
    /** Where the queue comes from (Local Files, Downloaded…). */
    private var listName: String = ""
    /** The songs of the song radio added after the list (see continueIfLast), and its name. */
    private val radioSongs: MutableSet<LocalTrack> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    private var radioName: String = ""
    /** Where the song playing comes from, shown in the player: the list, or the song radio that goes on after it. */
    val contextName: String get() = if (current()?.let { it in radioSongs } == true) radioName else listName
    /** The Spotify list the queue was taken from ("" for Local Files and the Downloaded list, and in its song radio). */
    val contextUri: String get() = if (current()?.let { it in radioSongs } == true) "" else listUri
    private var listUri: String = ""
    private var exo: ExoPlayer? = null
    @Volatile private var lastIsPlaying: Boolean = false
    private val errors = StreamErrors()

    private val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

    /**
     * An extension mirrors the song in the Web Player, unheard: that page asks Android for the audio
     * focus too, and took it from this player (it paused 3 s into every mirror, which ended the
     * mirror). While the mirror lasts this player keeps playing whoever asks; calls and other apps
     * pause it again when it ends.
     */
    @Volatile private var mirrorActive = false
    /** This player answers calls by itself through the audio focus. */
    val holdsFocus: Boolean get() = active.value && !mirrorActive
    fun setMirrorFocus(on: Boolean) {
        mirrorActive = on
        android.os.Handler(android.os.Looper.getMainLooper()).post { exo?.setAudioAttributes(audioAttributes, !on) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private val LOAD_CONTROL = androidx.media3.exoplayer.DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ 30_000,
            /* maxBufferMs = */ 60_000,
            /* bufferForPlaybackMs = */ 1_000,
            /* bufferForPlaybackAfterRebufferMs = */ 3_000,
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    private fun urgentAudioThread(name: String): android.os.HandlerThread =
        object : android.os.HandlerThread(name, android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) {
            override fun onLooperPrepared() {
                com.music.spotui.rust.DanyFyRustAudio.boostAudioThread()
            }
        }

    private val playbackThread = urgentAudioThread("local-playback").apply { start() }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun build(main: Boolean): ExoPlayer = ExoPlayer.Builder(Graph.app, AudioRenderers)
        // The fading-out copy of a crossfade owns neither the audio focus nor the noisy-audio pause:
        // the main player has them and the fade follows its play state.
        .setPlaybackLooper(playbackThread.looper)
        .setPriority(C.PRIORITY_PLAYBACK)
        .experimentalSetDynamicSchedulingEnabled(true)
        .setWakeMode(if (main) C.WAKE_MODE_NETWORK else C.WAKE_MODE_NONE)
        .setAudioAttributes(audioAttributes, main && !mirrorActive)
        .setHandleAudioBecomingNoisy(main)
        .setLoadControl(LOAD_CONTROL)
        // Downloaded songs are encrypted files: the player reads them through the decrypting source.
        // An extension's songs go through the media cache (see ExtStreamCache).
        .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
            com.music.spotui.data.offline.ExtStreamCache.Factory(Graph.app)).setLoadErrorHandlingPolicy(NoAudioNotRetried))
        .build()
        // The speed and the silence skipping of the settings (the fading-out copy too: both are heard).
        .also(::tune)
        .also { it.addAnalyticsListener(OutputDiagnostics) }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private object OutputDiagnostics : AnalyticsListener {
        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) {
            if (active.value) PcmAudioOutput.noteUnderrun()
            com.danyfy.host.android.Logbook.logEvery(
                "local-output-underrun", 2_000L,
                "local: audio output underrun at ${eventTime.currentPlaybackPositionMs} ms, PCM capacity $bufferSizeMs ms, track=${PcmAudioOutput.lastTrackInfo}, last write $elapsedSinceLastFeedMs ms ago, media queued ${eventTime.totalBufferedDurationMs} ms",
            )
        }
    }

    /**
     * The default renderers, with the equalizer and the spatial stage after it in the audio chain
     * (each player its own, see EqualizerProcessor and SpatialProcessor), ahead of the silence
     * skipping and the speed the sink adds after them. The spatial stage is last of the two: its
     * limiter is what keeps a widened peak under full scale.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private object AudioRenderers : com.danyfy.engine.android.NoLoudnessRenderersFactory(Graph.app, bufferMusicAhead = true) {
        init { setEnableAudioTrackPlaybackParams(true) }

        private val asyncCodecFactory: androidx.media3.exoplayer.mediacodec.MediaCodecAdapter.Factory by lazy {
            androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory(
                Graph.app,
                { urgentAudioThread("local-codec-cb") },
                { urgentAudioThread("local-codec-q") },
            ).forceEnableAsynchronous()
        }

        override fun getCodecAdapterFactory(): androidx.media3.exoplayer.mediacodec.MediaCodecAdapter.Factory = asyncCodecFactory

        override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink {
            val builder = androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioTrackBufferSizeProvider(PcmAudioOutput.bufferSizeProvider)
                .setAudioTrackProvider(PcmAudioOutput.trackProvider)
                .setEnableOnAudioPositionAdvancingFix(true)
            val eq = EqualizerProcessor()
            val sink = builder.setAudioProcessors(arrayOf(eq, SpatialProcessor())).build()
            return BufferedPcmAudioSink(BeatSyncSink(sink, eq.syncClock), name = "local-audio-out")
        }
    }
    private fun tune(p: ExoPlayer) {
        val pref = com.music.spotui.data.preferences.EqualizerPref
        if (p.playbackParameters.speed != pref.speed) p.playbackParameters = androidx.media3.common.PlaybackParameters(pref.speed)
        if (p.skipSilenceEnabled != pref.skipSilence) p.skipSilenceEnabled = pref.skipSilence
        offload(p)
    }

    /**
     * Audio offload (the phone's audio DSP decodes and plays big buffers while the CPU sleeps for
     * seconds) when nothing of ours has to touch the samples: Media3 leaves the audio processors out
     * in offload, so only with the equalizer off or flat, no spatial width, the crossfade off,
     * the speed at 1 and no silence skipping. Any of those turned on goes
     * back to decoding here (PCM). Formats the DSP cannot play stay PCM by themselves.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun offload(p: ExoPlayer) {
        val pref = com.music.spotui.data.preferences.EqualizerPref
        val on = LocalOffload.allowed(
            eqFlat = (Equalizer.current?.flat ?: true) && !BeatHapticsEngine.needsPcm,
            spatialWidth = Spatial.current,
            crossfadeSeconds = CrossfadePref.seconds,
            speed = pref.speed,
            skipSilence = pref.skipSilence,
        )
        val mode = if (on) androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
            else androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        if (p.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode == mode) return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(mode).setIsGaplessSupportRequired(true).build())
            .build()
        log("audio offload ${if (on) "allowed" else "off"}")
    }

    /** A setting that decides the offload changed (equalizer, spatial, crossfade): the players follow. */
    fun applyOffload() { android.os.Handler(android.os.Looper.getMainLooper()).post { exo?.let(::offload); outgoing?.let(::offload) } }

    /** The crossfade length changed: the offload follows, and the song playing looks for its fade again. */
    fun crossfadeChanged() {
        applyOffload()
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (CrossfadePref.seconds <= 0 && outgoing != null) endFade()
            else if (exo?.isPlaying == true) { handler.removeCallbacks(tick); handler.post(tick) }
        }
    }

    /** The speed or the silence skipping changed in the settings: the song playing (and a fade) takes it now. */
    fun applyPlayback() {
        exo?.let(::tune); outgoing?.let(::tune)
        log("speed ${rate()}×, skip silences ${if (com.music.spotui.data.preferences.EqualizerPref.skipSilence) "on" else "off"}")
    }

    /** The speed the local player plays at (the settings', 1 by default). */
    fun rate(): Float = com.music.spotui.data.preferences.EqualizerPref.speed

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun player(): ExoPlayer = exo ?: build(true).also { p ->
        p.addListener(listenerFor(p))
        exo = p
        // A new local session takes the repeat the player shows (it started off).
        setRepeatMode(SongPlayer.repeatMode.value)
    }

    private fun listenerFor(p: ExoPlayer): Player.Listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_IS_LOADING_CHANGED) && player.isLoading) {
                val cur = current()
                if (cur != null && (cur.uri.scheme?.startsWith("http") == true || cur.uri.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME)) {
                    com.danyfy.host.android.PlaybackService.noteNetworkLoad()
                }
            }
            if (events.size() == 1 && events.contains(Player.EVENT_IS_LOADING_CHANGED)) return
            publish()
        }
        // Each change of what the player does, one line each, so a song that never starts says why.
        override fun onPlaybackStateChanged(state: Int) {
            log("state ${stateName(state)} at ${p.currentPosition} ms, ${p.totalBufferedDuration} ms queued, item ${p.currentMediaItemIndex + 1}/${p.mediaItemCount}")
            // Casting: this player keeps the queue only, stopped; the song plays on the device.
            if (CastPlayback.active && state != Player.STATE_IDLE) { p.stop(); return }
            if (state == Player.STATE_READY) checkLength(p)
            // A station's server that closes the stream: a drop like any other, never "the end".
            val station = current()?.takeIf { it.isRadio }
            if (state == Player.STATE_ENDED && station != null) { reconnectRadio(p, station); return }
            if (state == Player.STATE_ENDED && !playAgain(p)) {
                onPlaybackEndedCleanup()
                atEnd(p)
            }
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            log("playWhenReady $playWhenReady (${PLAY_WHEN_READY_REASONS.getOrElse(reason - 1) { "reason $reason" }})")
            // A song on repeat paused at its end (see LocalRepeat): it starts again at 0:00.
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && playAgain(p)) return
            // A pause (or a lost focus) during a fade stops the fading-out song too.
            outgoing?.playWhenReady = playWhenReady
            if (playWhenReady && CastPlayback.active) { p.pause(); CastPlayback.play() }
        }
        // Moves the player makes by itself (not a seek, not a song's end): logged, so a song
        // jumping elsewhere shows where it went and why.
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
            log("moved by the player from ${old.positionMs} to ${new.positionMs} ms (reason $reason), item ${new.mediaItemIndex + 1}")
        }
        // The queue grew or shrank: a queue of one song repeated loops it as repeat one does.
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = applyRepeat(p)
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (p === exo) {
                lastIsPlaying = isPlaying
                BeatHapticsEngine.onPlaybackStateChanged(isPlaying)
            }
            log("isPlaying $isPlaying at ${p.currentPosition} ms")
            if (isPlaying) errors.played()
            if (isPlaying) tick.run()
            // A station that plays on for a while has its reconnect tries back (see reconnectRadio).
            handler.removeCallbacks(radioSteady)
            if (isPlaying && current()?.isRadio == true) handler.postDelayed(radioSteady, RADIO_STEADY_MS)
        }
        override fun onPlaybackSuppressionReasonChanged(reason: Int) =
            log("suppressed: ${if (reason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) "no" else "reason $reason"}")

        // The next song an extension streams is asked for as soon as this one starts: it then
        // starts at once instead of waiting for the extension when this one ends.
        // The last one starting asks what goes on after it (see continueIfLast).
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            // Anything but the transition the fade itself makes (a skip, a tap in the queue) ends the fade.
            if (!startingFade) endFade()
            transitionExtensionCache(p)
            // From a station to a song or back: a station's repeat is off (see applyRepeat).
            applyRepeat(p)
            // The song kept from fading out is left behind: the next one fades as usual.
            if (p.currentMediaItemIndex != noFadeFor) noFadeFor = -1
            // A song to play again that the player went past by itself: put back, never followed.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && wentPastRepeat(p, p.previousMediaItemIndex)) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) startsAtZero(p)
            if (skipHidden(p, reason)) return
            scheduleActiveTrackCache(p); prefetchNext(p); continueIfLast(p)
        }

        // A song whose audio an extension did not give or that would not play (audio-source
        // hook) is never skipped silently: asked again once if the stream itself failed,
        // then Spotify plays it, where it was, and goes on; a queue that keeps failing stops.
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            log("error ${error.errorCodeName}: ${generic(error.cause?.toString() ?: error.message.orEmpty())}")
            val station = current()?.takeIf { it.isRadio }
            if (station != null) { radioError(p, station, error); return }
            val item = p.currentMediaItem?.localConfiguration?.uri ?: return
            if (item.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME) com.music.spotui.extensions.Extensions.noteAttempt(item.lastPathSegment) { it.copy(error = "${error.errorCodeName}: ${error.cause ?: error.message.orEmpty()}") }
            // A file that is gone (a download deleted while the queue played): never left stopped on it.
            if (item.scheme != com.music.spotui.extensions.ExtensionAudio.SCHEME && DeletedDownloads.isMissingFile(error.errorCode, error.cause)) return fileGone(p, item)
            if (item.scheme != com.music.spotui.extensions.ExtensionAudio.SCHEME) return
            val t = current() ?: return
            val noAudio = com.music.spotui.extensions.AudioRoute.isNoAudio(error)
            // No extension had it (the data source already asked twice): Spotify, no new ask.
            val again = errors.alreadyRetried(item.toString())
            if (!noAudio && !again) {
                log("${t.title}: the stream failed, the extensions are asked again once")
                val at = p.currentPosition
                prefetch.launch {
                    runCatching { com.music.spotui.extensions.ExtensionAudio.resolve(item, again = true) }
                    handler.post { if (exo === p && p.currentMediaItem?.localConfiguration?.uri == item) { p.prepare(); p.seekTo(at); p.play() } }
                }
                return
            }
            if (SongPlayer.playUnavailableOnSpotify(t, p.currentPosition)) return
            when (errors.failed(item.toString(), p.hasNextMediaItem())) {
                StreamErrors.Step.SKIP -> {
                    log("skipped ${t.title}: no extension had it and Spotify cannot play it now")
                    android.widget.Toast.makeText(Graph.app, Graph.app.getString(com.danyfy.engine.R.string.song_unavailable_skipped, t.title), android.widget.Toast.LENGTH_SHORT).show()
                    p.seekToNextMediaItem()
                    p.prepare()
                    p.play()
                }
                else -> {
                    log("stopped on ${t.title}: it cannot be played, and the songs after it failed too or none follows")
                    android.widget.Toast.makeText(Graph.app, Graph.app.getString(com.danyfy.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * The player's load errors: a song no extension gave usable audio for fails at once (each
     * retry would ask the extensions again, five asks in two seconds were seen); others as usual.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private object NoAudioNotRetried : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (com.music.spotui.extensions.AudioRoute.isNoAudio(info.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }

    private val prefetch = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private var ahead: kotlinx.coroutines.Job? = null
    private var activeCacheJob: kotlinx.coroutines.Job? = null
    @Volatile private var activeCacheTrackId: String? = null
    @Volatile private var aheadTrackId: String? = null
    @Volatile private var fadingOutTrackId: String? = null

    private fun extTrackId(item: MediaItem?): String? =
        item?.localConfiguration?.uri
            ?.takeIf { it.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME }
            ?.lastPathSegment?.takeIf { it.isNotBlank() }

    private fun isExtensionTrackNeeded(trackId: String): Boolean =
        activeCacheTrackId == trackId || fadingOutTrackId == trackId || aheadTrackId == trackId

    private fun evictIfUnused(trackId: String?) {
        if (trackId.isNullOrBlank() || isExtensionTrackNeeded(trackId)) return
        com.music.spotui.data.offline.ExtStreamCache.evictTrack(Graph.app, trackId) { isExtensionTrackNeeded(it) }
    }

    private fun transitionExtensionCache(p: ExoPlayer) {
        val newId = extTrackId(p.currentMediaItem)
        val prevId = activeCacheTrackId
        if (prevId != null && prevId != newId) {
            activeCacheJob?.cancel()
            activeCacheJob = null
        }
        activeCacheTrackId = newId
        if (prevId != null && prevId != newId) evictIfUnused(prevId)
    }

    private fun scheduleActiveTrackCache(p: ExoPlayer) {
        val uri = p.currentMediaItem?.localConfiguration?.uri ?: return
        val newId = extTrackId(p.currentMediaItem)
        if (newId == null) {
            activeCacheJob?.cancel()
            activeCacheJob = null
            return
        }
        if (newId == activeCacheTrackId && activeCacheJob?.isActive == true) return
        activeCacheTrackId = newId
        if (aheadTrackId == newId) aheadTrackId = null
        activeCacheJob?.cancel()
        activeCacheJob = prefetch.launch {
            // Brief debounce so fast skips do not trigger whole-track downloads.
            kotlinx.coroutines.delay(ACTIVE_CACHE_DELAY_MS)
            var waited = 0
            while (isActive && com.music.spotui.extensions.ExtensionAudio.streamOf(newId) == null && waited < 40) {
                kotlinx.coroutines.delay(150)
                waited++
            }
            if (!isActive || com.music.spotui.data.DataSaver.active) return@launch
            if (com.music.spotui.data.offline.ExtStreamCache.isTrackCached(Graph.app, newId)) return@launch
            com.danyfy.host.android.PlaybackService.noteNetworkLoad()
            runCatching {
                com.music.spotui.data.offline.ExtStreamCache.cacheActive(Graph.app, uri) { isActive }
            }
        }
    }

    private fun onPlaybackEndedCleanup() {
        activeCacheJob?.cancel(); activeCacheJob = null
        ahead?.cancel(); ahead = null
        val prevActive = activeCacheTrackId; activeCacheTrackId = null
        val prevAhead = aheadTrackId; aheadTrackId = null
        evictIfUnused(prevActive)
        evictIfUnused(prevAhead)
        com.music.spotui.ui.components.CanvasPlayer.onTrackEnded(Graph.app)
    }

    /**
     * Resolves the next item's audio ahead (ExtensionAudio keeps the answer for its data source),
     * and reads its start: the first bytes of a url (StreamHead), the index and first segment of a
     * DASH answer, so a skip starts at once, then the song itself into the cache (ExtStreamCache).
     * Off a metered network only, apart from the answer and the DASH index; the next song
     * changing abandons it.
     */
    private fun prefetchNext(p: ExoPlayer) {
        ahead?.cancel()
        val prevAhead = aheadTrackId
        val i = p.nextMediaItemIndex
        if (i == C.INDEX_UNSET) {
            aheadTrackId = null
            evictIfUnused(prevAhead)
            return
        }
        val uri = p.getMediaItemAt(i).localConfiguration?.uri ?: run {
            aheadTrackId = null
            evictIfUnused(prevAhead)
            return
        }
        if (uri.scheme != com.music.spotui.extensions.ExtensionAudio.SCHEME) {
            aheadTrackId = null
            evictIfUnused(prevAhead)
            return
        }
        val nextId = uri.lastPathSegment?.takeIf { it.isNotBlank() }
        aheadTrackId = nextId
        if (prevAhead != null && prevAhead != nextId) evictIfUnused(prevAhead)
        ahead = prefetch.launch {
            // Not at once: a song skipped in its first seconds would have cost its source an ask
            // for nothing, and sources limit how often they are asked (the song is asked anyway
            // when it starts).
            kotlinx.coroutines.delay(AHEAD_DELAY_MS)
            // Over the network, which no player state shows: the service's Wi-Fi lock covers it.
            com.danyfy.host.android.PlaybackService.noteNetworkLoad()
            runCatching {
                val s = com.music.spotui.extensions.ExtensionAudio.resolve(uri, ahead = true) ?: return@launch
                val cheap = !com.music.spotui.data.DataSaver.metered
                if (s.manifest != null) {
                    val live = com.music.spotui.data.offline.DashLive.open(s.manifest!!, s.headers, com.music.spotui.data.offline.OfflineDownloader.DownloadUa)
                    if (cheap && isActive) live.warm()
                } else if (cheap && isActive) {
                    com.music.spotui.data.offline.StreamHead.fetch(uri.lastPathSegment.orEmpty(), s.url, s.headers,
                        System.currentTimeMillis() + s.keepMs(HEAD_KEEP_MS)) { isActive }
                }
                // The whole next song (or its start, a long one) into the cache: it plays on if
                // the network drops meanwhile, airplane mode included (reported: the song after
                // skipped a few seconds into a flight).
                if (cheap && isActive && !com.music.spotui.data.DataSaver.active)
                    com.music.spotui.data.offline.ExtStreamCache.cacheAhead(Graph.app, uri) { isActive }
            }
        }
    }

    private const val ACTIVE_CACHE_DELAY_MS = 1_500L
    private const val AHEAD_DELAY_MS = 10_000L

    /**
     * The audio-source extensions changed (see SongPlayer.audioSourcesChanged): the next song is
     * asked again ahead, and a song the queue stopped on for want of a source is tried again.
     */
    fun sourcesChanged() {
        val p = exo ?: return
        if (CastPlayback.active) return
        errors.played()
        val item = p.currentMediaItem?.localConfiguration?.uri
        if (p.playerError != null && item?.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME) {
            log("${current()?.title}: the audio sources changed, asked again")
            p.prepare(); p.play()
        }
        prefetchNext(p)
    }

    /**
     * The song playing opened again where it is: its audio is read anew from the answer kept for it
     * (another source was picked for it in the player, see SongPlayer.switchSource). The queue, the
     * shuffle, the repeat and play or pause stay. False: nothing an extension streams plays here.
     */
    fun reopen(): Boolean {
        val p = exo ?: return false
        if (CastPlayback.active || !active.value) return false
        if (p.currentMediaItem?.localConfiguration?.uri?.scheme != com.music.spotui.extensions.ExtensionAudio.SCHEME) return false
        if (outgoing != null) endFade()
        val at = p.currentPosition
        log("${current()?.title}: another source picked, opened again at $at ms")
        errors.played()
        p.stop()
        p.seekTo(p.currentMediaItemIndex, at)
        p.prepare()
        return true
    }

    /** The downloads deleted during this session, by file: the song each one is (see [downloadsDeleted]). */
    private val deletedDownloads = HashMap<String, com.music.spotui.data.entity.SongsModel>()

    /**
     * Downloads were deleted ([gone]: the song of each file, see OfflineStore.remove, removeAll): the
     * songs of the queue that played from those files play from their source, as the list's songs
     * never downloaded do (the extensions, else Spotify), or are left out offline (see
     * [DeletedDownloads]). The song playing keeps its open file and ends as usual. On the main thread.
     */
    fun downloadsDeleted(gone: Map<String, com.music.spotui.data.entity.SongsModel>) {
        val p = exo ?: return
        if (!active.value || tracks.isEmpty()) return
        deletedDownloads.putAll(gone)
        val cur = p.currentMediaItemIndex
        val plan = DeletedDownloads.plan(tracks.map { t -> gone[t.uri.toString()]?.spotifyTrackId }, cur,
            com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app))
        if (plan.all { it == DeletedDownloads.Fix.KEEP }) return
        var streamed = 0; var dropped = 0; var droppedBefore = 0
        for (i in plan.indices.reversed()) when (plan[i]) {
            DeletedDownloads.Fix.STREAM -> { swap(p, i, com.music.spotui.extensions.ExtensionAudio.localTrack(gone.getValue(tracks[i].uri.toString()))); streamed++ }
            DeletedDownloads.Fix.DROP -> {
                p.removeMediaItem(i)
                val t = tracks.removeAt(i)
                queued -= t; radioSongs -= t
                unshuffled = unshuffled?.filterNot { it === t }
                dropped++; if (i < cur) droppedBefore++
            }
            DeletedDownloads.Fix.KEEP -> Unit
        }
        if (noFadeFor >= 0) noFadeFor -= droppedBefore
        log("downloads deleted while playing: $streamed songs of the queue play from their source, $dropped left out (offline or no id); ${current()?.title} ends from its open file")
        prefetchNext(p); continueIfLast(p)
        publish()
    }

    /** Puts [t] at [index] of the queue in place of the song there (same place in the queue, the shuffle and the radio). */
    private fun swap(p: ExoPlayer, index: Int, t: LocalTrack) {
        val old = tracks[index]
        p.replaceMediaItem(index, item(t))
        tracks[index] = t
        if (queued.remove(old)) queued += t
        if (radioSongs.remove(old)) radioSongs += t
        if (playingQueued === old) playingQueued = t
        unshuffled = unshuffled?.map { if (it === old) t else it }
    }

    /**
     * The file of the song the player is on is gone ([uri]: a download deleted while the queue
     * played, or a file that left the phone): never left stopped there. A deleted download plays
     * from its source (see [downloadsDeleted]); any other file is skipped, the queue stopping only
     * when the songs after it fail too (see StreamErrors).
     */
    private fun fileGone(p: ExoPlayer, uri: android.net.Uri) {
        val i = p.currentMediaItemIndex
        val t = tracks.getOrNull(i) ?: return
        val song = deletedDownloads[uri.toString()]
            ?.takeIf { it.spotifyTrackId.isNotBlank() && com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app) }
        if (song != null) {
            log("${t.title}: its download was deleted, it plays from its source")
            // From where it was (a seek into a song whose file went reopens it).
            val at = p.currentPosition
            swap(p, i, com.music.spotui.extensions.ExtensionAudio.localTrack(song))
            p.seekTo(i, at); p.prepare(); p.play()
            return
        }
        // No retry: a file that is not there will not be on a second open.
        errors.alreadyRetried(uri.toString())
        when (errors.failed(uri.toString(), p.hasNextMediaItem())) {
            StreamErrors.Step.SKIP -> {
                log("skipped ${t.title}: its file is gone")
                android.widget.Toast.makeText(Graph.app, Graph.app.getString(com.danyfy.engine.R.string.song_unavailable_skipped, t.title), android.widget.Toast.LENGTH_SHORT).show()
                p.seekToNextMediaItem(); p.prepare(); p.play()
            }
            else -> {
                log("stopped on ${t.title}: its file is gone, and the songs after it failed too or none follows")
                android.widget.Toast.makeText(Graph.app, Graph.app.getString(com.danyfy.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The most a song's start read ahead is kept (less when its address expires sooner). */
    private const val HEAD_KEEP_MS = 10 * 60_000L

    /**
     * [startMs]: where the song at [index] starts (a resume). [continues]: the extensions play the
     * queue, it goes on after its last song as Spotify's does (see continueIfLast). [paused]: the song
     * is put there paused (another source picked for it while it was paused), the user's play starts it.
     */
    fun play(list: List<LocalTrack>, index: Int, shuffle: Boolean = false, context: String? = null, contextUri: String = "", startMs: Long = 0L, continues: Boolean = false, paused: Boolean = false) {
        if (list.isEmpty()) return
        // Another song picked: repeat once was for the song left.
        val shown = SongPlayer.nowPlaying.value.uri.substringAfterLast(':')
        val picked = list.getOrNull(index.coerceIn(0, list.lastIndex))?.let(::spotifyId).orEmpty()
        if (SongPlayer.repeatMode.value == LocalRepeat.ONCE && (picked.isBlank() || picked != shown)) {
            log("repeat once: cancelled (another song picked), back to off")
            SongPlayer.setRepeatMode(LocalRepeat.OFF)
        }
        SongPlayer.pauseEngineForLocal()
        forgetRadio(); this.continues = continues
        // A station is a queue of its own: no Spotify songs after it, and its reconnect tries start afresh.
        val isStation = list.singleOrNull()?.isRadio == true
        com.music.spotui.radio.RadioHttpRelay.setEnabled(isStation)
        radioRetries = 0; handler.removeCallbacks(radioSteady)
        // Spotify's queued songs (the account's: maybe queued on another device or install) play first.
        val (all, fromSpotify) = if (isStation) list to emptyList<LocalTrack>() else AccountSync.withRemoteQueue(list, index.coerceIn(0, list.lastIndex))
        tracks.clear(); tracks.addAll(all); unshuffled = null
        // An index kept from fading belonged to the list before: this one fades from its first song.
        noFadeFor = -1
        queued.clear(); playingQueued = null; radioSongs.clear()
        queued += fromSpotify
        // Shuffle on: the picked song, then every other song of the list shuffled, those above it
        // too, as Spotify's shuffle does. Shuffling only the songs after the pick left the rest of
        // the list out (B6: 5 to 10 songs of a 40-song playlist queued, the shuffle button picks
        // a random song first). The list's order is kept for shuffle off.
        val start = index.coerceIn(0, list.lastIndex)
        val whole = shuffle && !isStation && all.size > 1
        val order = if (whole) LocalQueueOrder.shuffledWhole(all, start, isQueued) { it.shuffled() } else all
        if (whole) { tracks.clear(); tracks.addAll(order); unshuffled = all.filterNot(isQueued) }
        listName = context ?: Graph.app.getString(com.danyfy.engine.R.string.local_files_title)
        listUri = contextUri
        active.value = true
        endFade()
        val p = player()
        p.shuffleModeEnabled = false
        // A new session takes the repeat the player shows (changed on a Spotify song meanwhile).
        replaying = null
        repeat = SongPlayer.repeatMode.value
        applyRepeat(p)
        // Paused before it loads: a player left playing by a song before never starts this one.
        if (paused) p.pause()
        // Timed (on the main thread, as Media3 wants): a long list's timeline is built here, the
        // hotspot of a 2.3.0 ANR (an audit asked for the measure before any change to it).
        val built = android.os.SystemClock.elapsedRealtime()
        p.setMediaItems(order.map(::item), if (whole) 0 else start, startMs.coerceAtLeast(0L))
        val took = android.os.SystemClock.elapsedRealtime() - built
        if (took >= 50) log("setMediaItems: ${order.size} songs in $took ms")
        p.prepare()
        if (shuffle && !whole) setShuffle(true)
        transitionExtensionCache(p)
        scheduleActiveTrackCache(p)
        if (!paused) p.play()
        continueIfLast(p)
    }

    /** Back to Spotify: stop and forget the local queue. */
    fun stop() {
        if (!active.value) return
        CastPlayback.stop(back = false)
        activeCacheJob?.cancel(); activeCacheJob = null
        ahead?.cancel(); ahead = null
        activeCacheTrackId = null; aheadTrackId = null
        endFade()
        active.value = false
        com.music.spotui.data.offline.ExtStreamCache.clearActiveCache(Graph.app)
        com.music.spotui.ui.components.CanvasPlayer.onTrackEnded(Graph.app)
        // A page left muted by an extension's mirror must not stay silent once Spotify plays again.
        SongPlayer.unmuteMirror()
        forgetRadio(); continues = false; deletedDownloads.clear()
        com.music.spotui.radio.RadioHttpRelay.setEnabled(false)
        handler.removeCallbacks(radioSteady)
        exo?.let { it.stop(); it.clearMediaItems() }
        tracks.clear(); unshuffled = null
        queued.clear(); playingQueued = null; radioSongs.clear()
        SongPlayer.restoreEngineQueue()
    }

    // ── Crossfade (real overlap: every song of this player is a local-player one) ──
    // Near the end of a song, a second player takes over its last seconds (fading out) while the
    // main player moves on to the next item at once (fading in). The main player thus sees an
    // ordinary track change: session, notification, queue and play counting are untouched.
    private var outgoing: ExoPlayer? = null
    private var fadeMs = 0L
    private var startingFade = false
    private var preparingFade = false
    /** The item index whose end must not fade (the user sought into its tail, or the fade failed). */
    private var noFadeFor = -1
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val tick: Runnable = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val p = exo ?: return
            if (outgoing != null) {
                val t = CrossfadeRamp.progress(p.currentPosition, fadeMs)
                p.volume = CrossfadeRamp.incomingGain(t)
                outgoing?.volume = CrossfadeRamp.outgoingGain(t)
                if (t >= 1f) endFade() else handler.postDelayed(this, 40)
                return
            }
            if (!p.isPlaying) return
            val length = p.duration.takeIf { it > 0 } ?: 0L
            if (!preparingFade && p.currentMediaItemIndex != noFadeFor && canFade(p) &&
                CrossfadeRamp.shouldStart(CrossfadePref.seconds, length, p.currentPosition)) beginFade(p)
            // No crossfade: nothing to look for until a setting, a play or a seek asks again.
            CrossfadeRamp.nextLookMs(CrossfadePref.seconds, length, p.currentPosition, p.playbackParameters.speed)
                ?.let { handler.postDelayed(this, it) }
        }
    }

    private fun canFade(p: ExoPlayer): Boolean =
        CrossfadePref.seconds > 0 && !LocalRepeat.loopsSong(repeat, p.mediaItemCount) && p.nextMediaItemIndex != C.INDEX_UNSET &&
            p.currentMediaItem != null && p.playWhenReady && !CastPlayback.active

    /** How long a crossfade's copy of the song may take to be ready, on Wi-Fi and on a metered network. */
    private const val FADE_READY_MS = 1_500L
    private const val FADE_READY_METERED_MS = 4_000L

    private fun beginFade(p: ExoPlayer) {
        val item = p.currentMediaItem ?: return
        val index = p.currentMediaItemIndex
        val remaining = (p.duration - p.currentPosition).coerceAtLeast(0)
        val fade = minOf(CrossfadeRamp.fadeMs(CrossfadePref.seconds, p.duration), remaining)
        if (fade < 500) return
        preparingFade = true
        val out = build(false)
        out.volume = 1f
        // The copy starts a little ahead of the main player: it is heard once it is ready.
        out.setMediaItem(item, p.currentPosition + 300)
        out.addListener(object : Player.Listener {
            private var aligned = false
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_READY || exo == null) return
                val main = exo ?: return
                // Ready later than its lead (an extension's stream opened at an offset can take a
                // second): started there, the copy would play again what was just heard. Moved
                // once to where the main player is, inside what it has loaded, then started.
                if (!aligned && main.currentMediaItemIndex == index && main.currentPosition + 50 > out.currentPosition) {
                    aligned = true
                    out.seekTo(main.currentPosition + 100)
                    return
                }
                out.removeListener(this)
                preparingFade = false
                if (!active.value || main.currentMediaItemIndex != index || !main.playWhenReady || !canFade(main)) return out.release()
                // What is left of the song now, not when the copy was asked for: a longer fade would
                // run past the copy's end, the next song not yet at full volume.
                val length = minOf(fade, (main.duration - main.currentPosition).coerceAtLeast(0))
                if (length < 500) { noFadeFor = index; return out.release() }
                outgoing = out; fadeMs = length
                fadingOutTrackId = extTrackId(item)
                out.play()
                startingFade = true
                main.volume = 0f
                main.seekToNextMediaItem()
                startingFade = false
                // After the switch, synchronously: the screens' state still shows the song fading out.
                SongPlayer.onLocalFade(true)
                log("crossfade $length ms")
                tick.run()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // Could not start the copy: this song ends as usual.
                preparingFade = false; noFadeFor = index; out.release()
            }
        })
        out.prepare()
        // Not ready in time: no fade for this song. The copy is a second connection to the song's
        // stream, seeked: on mobile data it can take longer than 1.5 s, and the fade was then never
        // heard there ("crossfade only works on Wi-Fi", B12). Longer on a metered network (the fade
        // starts later and is shorter, see its length above), and said in the log.
        val baseReady = if (com.music.spotui.data.DataSaver.metered) FADE_READY_METERED_MS else FADE_READY_MS
        val ready = CrossfadeRamp.readyWaitMs(baseReady, remaining)
        handler.postDelayed({
            if (preparingFade && outgoing == null) {
                log("crossfade: the song's second stream not ready in $ready ms, no fade")
                preparingFade = false; noFadeFor = index; out.release()
            }
        }, ready)
    }

    /** Ends a fade (done, or interrupted by a skip/seek/stop): the copy goes, the main player is at full volume. */
    private fun endFade() {
        handler.removeCallbacks(tick)
        val finishedFade = fadingOutTrackId
        fadingOutTrackId = null
        outgoing?.let { it.stop(); it.release() }
        if (outgoing != null) SongPlayer.onLocalFade(false)
        outgoing = null
        evictIfUnused(finishedFade)
        exo?.let { it.volume = 1f; if (it.isPlaying) handler.postDelayed(tick, 200) }
    }

    /**
     * How far the fade is, 0 (the song going out alone) to 1 (the next one alone); 1 with no fade.
     * Follows the incoming song's own position, as the volumes do: a stall holds it.
     */
    fun fadeProgress(): Float {
        val p = exo ?: return 1f
        return if (outgoing == null) 1f else CrossfadeRamp.progress(p.currentPosition, fadeMs)
    }
    /** Where the song fading out is (0 with no fade). */
    fun fadeOutPosition(): Long = outgoing?.currentPosition ?: 0L
    fun isFadeOutPlaying(): Boolean = outgoing?.isPlaying == true

    /** A player stopped by an error (idle) is prepared again first: a play alone does nothing there. */
    fun resume() {
        if (CastPlayback.active) return CastPlayback.play()
        val p = exo ?: return
        if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) { log("resume after an error: preparing again"); p.prepare() }
        outgoing?.play()
        p.play()
    }
    /** The sleep timer's fade: the player's volume (a crossfade owns it while it runs, the fade then goes on after it). */
    fun setGain(gain: Float) { if (outgoing == null) exo?.volume = gain }
    fun pause() {
        if (CastPlayback.active) CastPlayback.pause()
        else {
            exo?.pause()
            outgoing?.pause()
        }
    }
    fun next() {
        // In the first half of a crossfade the main player is on the next song already, while the
        // screens (and the ear) are still on the one going out: a skip there went two songs on.
        // It lands on the song coming in, at full volume.
        if (outgoing != null && fadeProgress() < 0.5f) {
            com.music.spotui.extensions.Extensions.skipAsked("forward")
            log("skip during the crossfade: the song coming in plays")
            return endFade()
        }
        endFade()
        cancelOnce("next")
        exo?.let {
            if (it.hasNextMediaItem()) { com.music.spotui.extensions.Extensions.skipAsked("forward"); it.seekToNextMediaItem() }
            // A queue of one song repeated (see LocalRepeat): Next plays it again, as the queue's wrap would.
            else if (repeat == LocalRepeat.ALL) { com.music.spotui.extensions.Extensions.skipAsked("forward"); it.seekTo(0, 0L) }
            else if (atEnd(it)) com.music.spotui.extensions.Extensions.skipAsked("forward")
        }
    }
    fun previous() {
        endFade()
        cancelOnce("previous")
        exo?.let {
            if (position() > 3000 || !it.hasPreviousMediaItem()) seekTo(0)
            else { com.music.spotui.extensions.Extensions.skipAsked("backward"); it.seekToPreviousMediaItem() }
        }
    }
    /** Back to the song before the current one, wherever this one is (a previous asked on another device). */
    fun previousItem() {
        endFade()
        cancelOnce("previous")
        exo?.let { if (it.hasPreviousMediaItem()) { com.music.spotui.extensions.Extensions.skipAsked("backward"); it.seekToPreviousMediaItem() } }
    }

    /** The Spotify ids of the songs before and after the current one ("" when none or no id). */
    fun neighbourIds(): Pair<String, String> {
        val i = exo?.currentMediaItemIndex ?: return "" to ""
        return spotifyId(tracks.getOrNull(i - 1)) to spotifyId(tracks.getOrNull(i + 1))
    }

    fun seekTo(ms: Long) {
        endFade()
        exo?.let { p ->
            // A seek into the tail of a song is the user's choice: that song then ends as usual.
            if (CrossfadeRamp.shouldStart(CrossfadePref.seconds, duration(), ms)) noFadeFor = p.currentMediaItemIndex
            if (CastPlayback.active) { CastPlayback.seek(ms); p.seekTo(ms); return }
            val known = knownLength()
            // To the song's end: it ended, and plays again as its repeat says (never the next song then).
            if (LocalRepeat.seekEnds(ms, known) && playAgain(p, seekAt = ms)) return
            // Within the length the player knows: Spotify's (or an extension's) is not the audio's.
            val to = LocalRepeat.seekTarget(ms, known)
            if (to != ms) log("seek to $ms ms kept within the audio's $known ms")
            p.seekTo(to)
            // The crossfade's next look was timed from the old place.
            if (p.isPlaying) { handler.removeCallbacks(tick); handler.post(tick) }
        }
    }
    /**
     * Shuffle reorders the songs after the current one (and off puts the list's order back),
     * so the queue shown is the order that really plays and can be edited like any list.
     */
    fun setShuffle(on: Boolean) {
        val p = exo ?: return
        if (on == (unshuffled != null) || tracks.isEmpty()) return
        val cur = p.currentMediaItemIndex.coerceIn(0, tracks.lastIndex)
        if (on) {
            unshuffled = tracks.filterNot(isQueued)
            arrange(LocalQueueOrder.shuffled(tracks.toList(), cur, isQueued) { it.shuffled() })
        } else {
            val before = unshuffled.orEmpty()
            unshuffled = null
            arrange(LocalQueueOrder.unshuffled(tracks.toList(), cur, before, isQueued))
        }
    }

    val shuffled get() = unshuffled != null

    /** The songs after the current one, in play order, with their index in the list. */
    fun upcoming(): List<Pair<Int, LocalTrack>> {
        val i = exo?.currentMediaItemIndex ?: return emptyList()
        return (i + 1 until tracks.size).map { it to tracks[it] }
    }

    /** How many of [upcoming] the user queued (they come first). */
    fun queuedCount(): Int = exo?.let { LocalQueueOrder.queuedAfter(tracks, it.currentMediaItemIndex, isQueued) } ?: 0

    /** The queued songs after the current one, in order (the listen sync queues those with a provider id). */
    fun queuedTracks(): List<LocalTrack> {
        val i = exo?.currentMediaItemIndex ?: return emptyList()
        val from = (i + 1).coerceAtMost(tracks.size)
        return tracks.subList(from, (from + queuedCount()).coerceAtMost(tracks.size)).toList()
    }

    /** The current song is one the user queued ("Playing from the queue"). */
    fun fromQueue(): Boolean = playingQueued?.let { it === current() } == true

    /** A tap on the song at [index] of the queue: it plays at once; the songs queued before it stay queued. */
    fun skipTo(index: Int) {
        val p = exo ?: return
        if (index !in tracks.indices) return
        endFade()
        if (index != p.currentMediaItemIndex) cancelOnce("another song picked in the queue")
        val (order, at) = LocalQueueOrder.skip(tracks.toList(), p.currentMediaItemIndex, index, isQueued)
        if (order != tracks) arrange(order)
        p.seekTo(at, 0L); p.play()
    }

    /**
     * Moves the song at [from] before or [after] the one at [target], into [target]'s part of the
     * queue (queued, or the list's songs), as a drag in the queue does.
     */
    fun moveBeside(from: Int, target: Int, after: Boolean) {
        val p = exo ?: return
        val (order, toQueue) = LocalQueueOrder.moveBeside(tracks.toList(), p.currentMediaItemIndex, from, target, after, isQueued) ?: return
        val t = tracks[from]
        if (toQueue) queued += t else queued -= t
        arrange(order)
    }

    /** Moves the song at [from] into the queued songs: first ([target] null), else beside [target]. */
    fun moveIntoQueue(from: Int, target: Int?, after: Boolean) {
        val p = exo ?: return
        if (target != null) return moveBeside(from, target, after)
        val order = LocalQueueOrder.moveToFront(tracks.toList(), p.currentMediaItemIndex, from) ?: return
        queued += tracks[from]
        arrange(order)
    }

    /**
     * "Play next" / "Add to queue": [t] joins the queued songs, first ([next]) or after those
     * queued before it, ahead of the list's own next songs (as in Spotify's queue).
     */
    fun enqueue(t: LocalTrack, next: Boolean) {
        val p = exo ?: return
        val at = LocalQueueOrder.insertIndex(tracks, p.currentMediaItemIndex, next, isQueued)
        queued += t
        p.addMediaItem(at, item(t))
        tracks.add(at, t)
        publish()
    }

    /**
     * [enqueue] for a whole list, in the list's order: one insertion and one report (a long list
     * added song by song re-published the queue for each). Copies, so a song twice in [list] is two
     * queue rows ([queued] holds items by identity).
     */
    fun enqueueAll(list: List<LocalTrack>, next: Boolean) {
        val p = exo ?: return
        if (list.isEmpty()) return
        val songs = list.map { it.copy() }
        val at = LocalQueueOrder.insertIndex(tracks, p.currentMediaItemIndex, next, isQueued)
        queued += songs
        p.addMediaItems(at, songs.map(::item))
        tracks.addAll(at, songs)
        publish()
    }

    /** "Clear queue": the songs the user queued go; the list's own stay. */
    fun clearQueued() {
        val p = exo ?: return
        for (i in tracks.indices.reversed()) if (i > p.currentMediaItemIndex && tracks[i] in queued) {
            p.removeMediaItem(i); queued -= tracks.removeAt(i)
        }
        publish()
    }

    fun remove(index: Int) {
        val p = exo ?: return
        if (index !in tracks.indices || index == p.currentMediaItemIndex) return
        p.removeMediaItem(index)
        val t = tracks.removeAt(index)
        queued -= t
        unshuffled = unshuffled?.filterNot { it === t }
        publish()
    }

    /** Puts the player's items in [target]'s order with moves only, so the current song keeps playing. */
    private fun arrange(target: List<LocalTrack>) {
        val p = exo ?: return
        // The player reports each single move: the queue shown would flicker through half-moved orders.
        arranging = true
        try {
            val cur = p.currentMediaItemIndex
            val playing = tracks.getOrNull(cur)
            val at = target.indexOfFirst { it === playing }
            val moved = target.indices.count { k -> tracks.getOrNull(k) !== target[k] }
            if (moved > FEW_MOVES && playing != null && at >= 0 && target.size == tracks.size && p.mediaItemCount == tracks.size) {
                // A whole list reordered (shuffle on or off): every move rebuilt the player's whole
                // timeline, thousands of them on the main thread for a long list, until the GC held
                // it past the ANR (2.3.0, retraced: setShuffle > arrange > moveMediaItem >
                // PlaylistTimeline). The songs around the one playing go and come back in their
                // new order instead: four changes, the song playing untouched.
                if (cur + 1 < p.mediaItemCount) p.removeMediaItems(cur + 1, p.mediaItemCount)
                if (cur > 0) p.removeMediaItems(0, cur)
                if (at > 0) p.addMediaItems(0, target.subList(0, at).map(::item))
                if (at + 1 < target.size) p.addMediaItems(at + 1, target.subList(at + 1, target.size).map(::item))
                tracks.clear(); tracks.addAll(target)
            } else {
                // A few songs moved (a reorder in the queue): moved one by one, the next song's
                // buffer kept.
                for (k in target.indices) {
                    val j = (k until tracks.size).firstOrNull { tracks[it] === target[k] } ?: continue
                    if (j != k) { p.moveMediaItem(j, k); tracks.add(k, tracks.removeAt(j)) }
                }
            }
        } finally { arranging = false }
        publish()
    }

    /** Up to this many songs out of place, a reorder moves them one by one (see [arrange]). */
    private const val FEW_MOVES = 16

    // ── After the last song ──
    /** The extensions play the queue: it goes on after its last song (files of the device never do). */
    private var continues = false
    /** The song whose song radio was asked, once per last song. */
    private var radioOf: String? = null
    private var radio: kotlinx.coroutines.Job? = null
    /** Its song radio gave nothing: Spotify goes on after it. */
    private var radioEmpty = false
    /** The song ended (or Next) while its song radio was asked: the radio plays as soon as it comes. */
    private var moveOnWhenReady = false

    private fun forgetRadio() { radio?.cancel(); radio = null; radioOf = null; radioEmpty = false; moveOnWhenReady = false }

    /**
     * The list [uri] the extensions play was still loading when it was picked: now that it is whole,
     * its songs not in the queue yet ([songs], in the list's order) join it after the list's own and
     * before any song radio. Reported: only the first songs of a playlist were in the queue, and
     * the music then left the playlist for other songs (the radio of the last song loaded).
     */
    fun listGrew(uri: String, songs: List<LocalTrack>) {
        val p = exo ?: return
        if (!active.value || !continues || uri.isBlank() || listUri != uri) return
        val have = tracks.mapTo(HashSet(), ::spotifyId)
        val more = songs.filter { t -> spotifyId(t).let { it.isNotBlank() && have.add(it) } }
        if (more.isEmpty()) return
        val at = tracks.indexOfFirst { it in radioSongs }.takeIf { it >= 0 } ?: tracks.size
        val added = if (shuffled) more.shuffled() else more
        p.addMediaItems(at, added.map(::item))
        tracks.addAll(at, added)
        unshuffled = unshuffled?.plus(more)
        // A radio asked for the song that was last and is no longer: asked again at the real last one.
        if (radioSongs.isEmpty()) forgetRadio()
        log("the list finished loading: ${more.size} more songs in the queue")
        publish()
    }

    /** The Spotify id of a song an extension streams or of a downloaded one, "" for a file of the device. */
    private fun spotifyId(t: LocalTrack?): String = t?.let(::spotifyIdOf).orEmpty()

    /**
     * The last song of a queue the extensions play started: its song radio (what Spotify's autoplay
     * goes on with) is asked now, in the background, and added after it, each song asked to the
     * extensions when it plays as any other, so the queue goes on as Spotify's would.
     */
    private fun continueIfLast(p: ExoPlayer) {
        if (p.mediaItemCount == 0 || p.currentMediaItemIndex != p.mediaItemCount - 1) return
        val id = spotifyId(current())
        if (':' in id || !SongPlayer.accountPlays) return
        if (id == radioOf || !com.music.spotui.extensions.AudioRoute.continues(continues, id,
                repeatAll = repeat == LocalRepeat.ALL, autoplay = com.music.spotui.data.preferences.AutoplayPref.on)) return
        forgetRadio(); radioOf = id
        radio = prefetch.launch {
            val songs = runCatching { Graph.api.getRecommendations(listOf(id)) }.getOrDefault(emptyList())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { radioCame(p, id, songs) }
        }
    }

    private fun radioCame(p: ExoPlayer, id: String, songs: List<com.music.spotui.data.entity.SongsModel>) {
        if (!active.value || radioOf != id) return
        // Repeat all tapped meanwhile: the queue plays again from its first song instead.
        if (repeat == LocalRepeat.ALL) { log("song radio not added: repeat all plays the queue again"); forgetRadio(); return }
        val more = com.music.spotui.extensions.AudioRoute.continuation(songs, tracks.map(::spotifyId))
        if (more.isEmpty()) {
            radioEmpty = true
            if (moveOnWhenReady) spotifyContinues()
            return
        }
        val added = more.map(com.music.spotui.extensions.ExtensionAudio::localTrack).let { if (shuffled) it.shuffled() else it }
        val from = tracks.size
        // Named after the song it goes on from, as Spotify's song radio is.
        radioName = Graph.app.getString(com.danyfy.engine.R.string.song_radio_name, tracks.lastOrNull { spotifyId(it) == id }?.title ?: current()?.title.orEmpty())
        radioSongs += added
        tracks.addAll(added)
        p.addMediaItems(added.map(::item))
        log("queue ended, continuing with ${added.size} songs (song radio)")
        if (moveOnWhenReady) { moveOnWhenReady = false; skipTo(from) } else prefetchNext(p)
        publish()
    }

    /**
     * No song after the current one (it ended, or Next): its song radio plays, now or when it
     * comes, or Spotify goes on when it had none. False: the queue just ends (see AudioRoute.continues).
     */
    private fun atEnd(p: ExoPlayer): Boolean {
        continueIfLast(p)
        if (radioOf == null || radioOf != spotifyId(current())) return false
        if (radioEmpty) spotifyContinues() else moveOnWhenReady = true
        return true
    }

    private fun spotifyContinues() {
        moveOnWhenReady = false
        val t = current() ?: return
        SongPlayer.continueOnSpotify(t, spotifyId(t))
    }

    private fun item(t: LocalTrack) = MediaItem.Builder().setUri(t.uri).setMediaId(t.id.toString()).setMimeType(t.mimeType)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
            .setArtworkUri(android.net.Uri.parse(com.danyfy.host.android.Covers.large(t.artUri.toString()))).setDurationMs(t.durationMs.takeIf { it > 0 }).build()).build()
    /** SongPlayer.repeatMode as this player has it (0 off, 1 the queue, 2 the song for good, 3 the song once; see LocalRepeat). */
    private var repeat = LocalRepeat.OFF

    fun setRepeatMode(mode: Int) {
        repeat = mode
        // Repeat once tapped again, or another mode: its replay to come is cancelled.
        if (mode != LocalRepeat.ONCE) replaying = null
        exo?.let { applyRepeat(it); if (active.value) continueIfLast(it) }
    }

    /** The song whose one replay (repeat once) plays; null: none yet. */
    private var replaying: LocalTrack? = null

    /** The current song plays again at its end (repeat once still to replay it, a one-song queue repeated). */
    fun repeatsCurrent(): Boolean = exo?.let { p ->
        active.value && !CastPlayback.active && LocalRepeat.atEnd(repeat, p.mediaItemCount, replayedNow()) == LocalRepeat.End.REPLAY
    } == true

    private fun replayedNow(): Boolean = replaying != null && replaying === current()

    /** Manual moves (next, previous, a pick) cancel repeat once: it was for the song left. */
    private fun cancelOnce(why: String) {
        if (repeat != LocalRepeat.ONCE) return
        log("repeat once: cancelled ($why), back to off")
        SongPlayer.setRepeatMode(LocalRepeat.OFF)
    }

    /** Repeat once played its song again: off now (the buttons show it), the queue goes on. */
    private fun onceDone() {
        log("repeat once: ${current()?.title} replayed, back to off")
        replaying = null
        SongPlayer.setRepeatMode(LocalRepeat.OFF)
    }

    /**
     * The player went on to the next song by itself ([left]: the item it left, the one before) while that one was
     * to play again: put back on it at 0:00 as its end would (the player's end must never decide
     * past a repeat). After repeat once's replay, going on is right: the mode goes off.
     */
    private fun wentPastRepeat(p: ExoPlayer, left: Int): Boolean {
        val t = tracks.getOrNull(left) ?: return false
        if (CastPlayback.active || !active.value || left == p.currentMediaItemIndex) return false
        when (LocalRepeat.atEnd(repeat, p.mediaItemCount, replaying === t)) {
            LocalRepeat.End.NEXT -> return false
            LocalRepeat.End.ONCE_DONE -> { log("repeat once: ${t.title} replayed, back to off"); replaying = null; SongPlayer.setRepeatMode(LocalRepeat.OFF); return false }
            LocalRepeat.End.REPLAY -> {}
        }
        log("the player went on to item ${p.currentMediaItemIndex + 1} by itself while ${t.title} is to play again: put back on it, not followed")
        replay(p, left, p.currentPosition)
        return true
    }

    /**
     * ExoPlayer repeats a queue of several songs itself; a song that follows itself (repeat one or once, a
     * queue of one song repeated) pauses at its end and is played again by [playAgain].
     */
    private fun applyRepeat(p: ExoPlayer) {
        // A station never loops: its stream ending is a drop, reconnected with its tries (see reconnectRadio).
        val mode = if (current()?.isRadio == true) LocalRepeat.OFF else repeat
        p.repeatMode = LocalRepeat.playerMode(mode, p.mediaItemCount)
        p.pauseAtEndOfMediaItems = LocalRepeat.loopsSong(mode, p.mediaItemCount)
    }

    /**
     * A song on repeat that reached its end plays again from 0:00, and the listen sync's copy
     * plays it anew (a new play, as Spotify's repeat counts one). False: the song does not loop.
     */
    private fun playAgain(p: ExoPlayer, seekAt: Long? = null): Boolean {
        if (CastPlayback.active || !active.value) return false
        val end = LocalRepeat.atEnd(repeat, p.mediaItemCount, replayedNow())
        if (end == LocalRepeat.End.NEXT) return false
        // Already played again: the pause at the end and the end of the last song come together.
        if (seekAt == null && p.playWhenReady && p.playbackState != Player.STATE_ENDED) return true
        if (end == LocalRepeat.End.ONCE_DONE) {
            onceDone()
            // A seek to the end: the song ends there now, as with repeat off.
            if (seekAt != null) return false
            if (p.hasNextMediaItem()) { endFade(); p.seekToNextMediaItem(); p.play(); return true }
            // The last song: its end goes on as the queue's end (see atEnd), once the player is there.
            if (p.playbackState == Player.STATE_ENDED) return false
            p.play()
            return true
        }
        if (seekAt != null) log("seek to the end of ${current()?.title} ($seekAt ms): it ended, and plays again")
        replay(p, p.currentMediaItemIndex, seekAt ?: p.currentPosition)
        return true
    }

    /** The song at [index] plays again from 0:00, and the listen sync's copy plays it anew (a new play, as Spotify's repeat counts one). */
    private fun replay(p: ExoPlayer, index: Int, endedAt: Long) {
        endFade()
        if (repeat == LocalRepeat.ONCE) replaying = tracks.getOrNull(index)
        p.seekTo(index, 0L)
        p.play()
        log("repeat: ${current()?.title} plays again from ${p.currentPosition} ms (it ended at $endedAt ms)")
        AccountSync.listen.onLocalRepeat()
    }

    /**
     * A song the player moved to by itself (the next one, or the queue starting again on repeat)
     * starts at 0:00: put back there if the player put it elsewhere. The queue starting again is logged.
     */
    private fun startsAtZero(p: ExoPlayer) {
        val at = p.currentPosition
        if (p.currentMediaItemIndex == 0 && p.mediaItemCount > 1 && repeat == LocalRepeat.ALL)
            log("repeat: the queue plays again from ${current()?.title} at $at ms")
        if (!LocalRepeat.startedLate(at)) return
        log("${current()?.title} started at $at ms, not at its start: moved to 0 ms")
        p.seekTo(0L)
    }
    /** The hidden songs ("Not interested") skipped in a row; a pick by hand starts no run. */
    private var hiddenRun = 0

    /**
     * A hidden song the queue comes to by itself (or right after another one skipped) is skipped;
     * a queue of only hidden songs is gone through once, then the last one plays. True: skipped.
     */
    private fun skipHidden(p: ExoPlayer, reason: Int): Boolean {
        val t = current()
        val hidden = t != null && com.music.spotui.data.preferences.HiddenSongs.isHidden(spotifyIdOf(t))
        val ours = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || (hiddenRun > 0 && reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        if (!hidden || !ours || hiddenRun >= tracks.size || !p.hasNextMediaItem()) { hiddenRun = 0; return false }
        hiddenRun++
        log("skipped ${t?.title}: hidden (not interested)")
        next()
        return true
    }

    /** The Spotify id of [t]: a downloaded song's, or the song an extension streams; "" for the phone's own files. */
    fun spotifyIdOf(t: LocalTrack): String =
        com.music.spotui.data.offline.OfflineStore.byLocalId(t.id)?.trackId
            ?: t.uri.takeIf { it.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME }?.lastPathSegment.orEmpty()

    /**
     * A live stream drops often (a weak connection, the server's own hiccup): reconnected instead
     * of left stopped, a few times with a growing pause between tries. The tries come back only
     * once a reconnect has played [RADIO_STEADY_MS] in a row ([radioSteady]): a stream that starts
     * and drops at once gives up after [RADIO_TRIES] instead of retrying every second for good.
     */
    private var radioRetries = 0
    private const val RADIO_TRIES = 5
    private const val RADIO_STEADY_MS = 30_000L
    private val radioSteady = Runnable { radioRetries = 0 }

    /** Only a network failure is worth a reconnect: a stream the player cannot read stays as it is the next time. */
    private fun radioError(p: ExoPlayer, t: LocalTrack, error: androidx.media3.common.PlaybackException) {
        val status = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        val network = when (error.errorCode) {
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT -> true
            // The station's server busy or restarting (5xx), not a stream that is gone (404).
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> status != null && status >= 500
            else -> false
        }
        if (network) return reconnectRadio(p, t)
        radioRetries = 0
        log("${t.title}: not reconnected, the stream itself failed (${error.errorCodeName})")
        android.widget.Toast.makeText(Graph.app, Graph.app.getString(com.danyfy.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
    }

    private fun reconnectRadio(p: ExoPlayer, t: LocalTrack) {
        if (radioRetries >= RADIO_TRIES) {
            radioRetries = 0
            log("${t.title}: gave up reconnecting after repeated failures")
            android.widget.Toast.makeText(Graph.app, Graph.app.getString(com.danyfy.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
            return
        }
        radioRetries++
        val delayMs = (1000L shl (radioRetries - 1)).coerceAtMost(16_000L)
        log("${t.title}: stream dropped, reconnecting in ${delayMs}ms (try $radioRetries/$RADIO_TRIES)")
        handler.postDelayed({
            // Paused meanwhile: it reconnects when the user plays it again, not by itself. Loaded
            // again where it is: songs queued after it stay in the player as in [tracks].
            if (exo === p && current() === t && p.playWhenReady) { p.seekTo(p.currentMediaItemIndex, 0L); p.prepare(); p.play() }
        }, delayMs)
    }

    fun isPlaying(): Boolean = (if (CastPlayback.active) CastPlayback.isPlaying() else exo?.isPlaying == true).also {
        if (!CastPlayback.active) lastIsPlaying = it
    }
    /** Thread-safe cached playback state safe to read from background/haptics threads. */
    fun isPlayingSafe(): Boolean = if (CastPlayback.active) CastPlayback.isPlaying() else lastIsPlaying
    /** Waiting for audio (a stream that does not keep up, a seek still loading). */
    fun isBuffering() = if (CastPlayback.active) CastPlayback.isBuffering() else exo?.playbackState == Player.STATE_BUFFERING
    /** For the diagnostic (`status`): whether it is to play, and its state (idle, buffering, ready, ended). */
    fun playWhenReady() = if (CastPlayback.active) CastPlayback.playWhenReady() else exo?.playWhenReady == true
    fun playbackState(): String = if (CastPlayback.active) CastPlayback.state() else exo?.let { stateName(it.playbackState) } ?: "none"
    fun position() = if (CastPlayback.active) CastPlayback.position() else exo?.currentPosition ?: 0L
    fun duration() = exo?.duration?.takeIf { it > 0 } ?: current()?.durationMs ?: 0L
    /** The format the decoder reports for the song playing (its input; Android may resample), or null. */
    fun audioFormat(): androidx.media3.common.Format? = if (CastPlayback.active) null else exo?.audioFormat
    /** The length the player knows of the audio itself (null: not known), never Spotify's. */
    fun knownLength(): Long? = if (CastPlayback.active) null else exo?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }
    /** How far ahead of the position the song is loaded, ms (null: nothing playing here); read by "Stats for nerds" only. */
    fun bufferedAheadMs(): Long? = if (CastPlayback.active) null else exo?.let { (it.bufferedPosition - it.currentPosition).coerceAtLeast(0L) }
    fun current(): LocalTrack? = exo?.currentMediaItemIndex?.let { tracks.getOrNull(it) }

    /**
     * For the diagnostic: what plays (an extension and how it streams, a download, a file), whether
     * its source can seek (a source that cannot plays a seek from the start), its state, and its
     * length against the song's (Spotify's, for a stream or a download).
     */
    fun describe(): String {
        val t = current() ?: return "nothing"
        val p = exo ?: return "no player"
        val id = t.uri.lastPathSegment.orEmpty()
        val what = when {
            t.uri.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME ->
                "extension ${com.music.spotui.extensions.ExtensionAudio.providerOf(id) ?: "?"} (${com.music.spotui.extensions.ExtensionAudio.deliveryOf(id) ?: "not answered"})"
            com.music.spotui.data.offline.OfflineStore.byLocalId(t.id) != null -> "download"
            else -> "file"
        }
        val seek = when {
            CastPlayback.active -> "casting"
            p.isCurrentMediaItemSeekable -> "seekable"
            else -> "NOT seekable"
        }
        return "$what, $seek, ${playbackState()}, ${p.duration.takeIf { it > 0 } ?: "unknown"} ms long (song ${t.durationMs} ms)"
    }

    /** The song whose length was compared with its audio's (see [checkLength]). */
    private var lengthChecked: LocalTrack? = null

    /**
     * Once per song, when its audio is ready: an audio longer or shorter than the song (another
     * cut, an intro) puts synced lyrics, timed on Spotify's, off by the difference. Logged only.
     */
    private fun checkLength(p: ExoPlayer) {
        val t = current() ?: return
        if (lengthChecked === t) return
        lengthChecked = t
        // The three lengths, once: the audio's as the player knows it (what seeks and ends go by),
        // the one the extension announced, and Spotify's.
        val audio = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val announced = t.uri.takeIf { it.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME }?.lastPathSegment
            ?.let(com.music.spotui.extensions.ExtensionAudio::announcedLengthOf)
        log("${t.title}: lengths player ${audio ?: "unknown"} ms, extension ${announced?.let { "$it ms" } ?: "none"}, Spotify ${t.durationMs} ms" +
            if (p.isCurrentMediaItemSeekable) "" else ", NOT seekable")
        audio ?: return
        if (t.durationMs > 0 && kotlin.math.abs(audio - t.durationMs) > LENGTH_GAP_MS)
            log("${t.title}: the audio lasts $audio ms, the song ${t.durationMs} ms (synced lyrics may be off by the difference)")
    }

    private const val LENGTH_GAP_MS = 2_000L

    private fun log(line: String) = com.danyfy.host.android.Logbook.log("local: $line")

    /** An error's text without the addresses it may carry. */
    private fun generic(text: String) = text.replace(Regex("\\b\\w+://\\S+"), "<address>").take(200)

    private fun stateName(state: Int) = when (state) {
        Player.STATE_IDLE -> "idle"; Player.STATE_BUFFERING -> "buffering"
        Player.STATE_READY -> "ready"; Player.STATE_ENDED -> "ended"; else -> "state $state"
    }

    /** Player.PLAY_WHEN_READY_CHANGE_REASON_*, from 1. */
    private val PLAY_WHEN_READY_REASONS = listOf("asked", "audio focus lost", "audio becoming noisy", "remote", "end of item", "suppressed too long")

    // ── Cast (see CastPlayback): this player keeps the queue, the device plays ──

    /** A Cast device takes the songs: this player stops where it was and the device goes on from there. */
    internal fun castStarted() {
        val p = exo ?: return
        endFade()
        val at = p.currentPosition
        val playing = p.playWhenReady
        p.pause(); p.stop()
        log("casting from ${at / 1000} s")
        CastPlayback.follow(current(), at, playing)
        publish()
    }

    /** Back from the Cast device: this player goes on at [atMs], playing if the device was. */
    internal fun castEnded(atMs: Long, playing: Boolean) {
        val p = exo ?: return
        if (!active.value || p.mediaItemCount == 0) return
        log("back from casting at ${atMs / 1000} s")
        p.seekTo(atMs.coerceAtLeast(0))
        p.prepare()
        p.playWhenReady = playing
        publish()
    }

    /** The Cast device finished the song: the next one, as this player's own end would. */
    internal fun castFinished() {
        val p = exo ?: return
        val end = LocalRepeat.atEnd(repeat, p.mediaItemCount, replayedNow())
        if (end == LocalRepeat.End.ONCE_DONE) onceDone()
        when {
            end == LocalRepeat.End.REPLAY -> { if (repeat == LocalRepeat.ONCE) replaying = current(); CastPlayback.replay() }
            p.hasNextMediaItem() -> {
                val before = current()
                p.seekToNextMediaItem()
                // A list of one song on repeat: the same song again.
                if (current() === before) CastPlayback.replay()
            }
            else -> atEnd(p)
        }
    }

    /** The Cast device's state changed (position, play/pause): the screens follow. */
    internal fun castChanged() = publish()

    private var arranging = false
    private var lastQueueCurrent: LocalTrack? = null
    private var lastQueueUpcoming: List<Pair<Int, LocalTrack>>? = null
    private var lastQueueCount: Int = -1

    private fun publish() {
        if (!active.value || arranging) return
        val t = current() ?: return
        // A queued song that started (or was skipped past) leaves the queue: it plays from there now.
        if (t in queued) playingQueued = t
        exo?.currentMediaItemIndex?.let { cur -> for (i in 0..minOf(cur, tracks.lastIndex)) queued -= tracks[i] }
        if (CastPlayback.active) CastPlayback.follow(t, exo?.currentPosition ?: 0L)
        SongPlayer.onLocalState(t, playWhenReady(), position(), duration())
        val up = upcoming()
        val qc = queuedCount()
        if (t !== lastQueueCurrent || qc != lastQueueCount || up != lastQueueUpcoming) {
            lastQueueCurrent = t
            lastQueueUpcoming = up
            lastQueueCount = qc
            SongPlayer.onLocalQueue(t, up, qc)
            AccountSync.localQueueChanged()
        }
    }
}
