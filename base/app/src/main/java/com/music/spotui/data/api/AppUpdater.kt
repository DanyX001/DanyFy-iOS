package com.music.spotui.data.api

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.danyfy.engine.BuildConfig
import com.danyfy.engine.R
import com.danyfy.host.android.PlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** One rate limit for the whole APK, including parallel ranges resumed from disk. */
internal class UpdateReadPacer(
    private val playbackActive: () -> Boolean,
    private val audioBuffering: () -> Boolean,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val lock = Mutex()
    private var nextReadMs = 0L

    suspend fun bytesToRead(maxBytes: Int): Int {
        if (!playbackActive()) return maxBytes
        return lock.withLock {
            while (playbackActive()) {
                val now = nowMs()
                val wait = nextReadMs - now
                if (wait > 0L) {
                    delay(minOf(wait, 64L))
                    continue
                }
                // Okio's stream reads at most one segment at a time. Keep each reservation
                // small so the APK yields to playback regularly even on a fast connection.
                val bytes = minOf(maxBytes, 8 * 1024)
                val bytesPerSecond = if (audioBuffering()) 32 * 1024 else 256 * 1024
                nextReadMs = now + (bytes * 1000L + bytesPerSecond - 1L) / bytesPerSecond
                return@withLock bytes
            }
            maxBytes
        }
    }
}

/**
 * Downloads a release's APK and installs it over this app with Android's package
 * installer: the system asks the user to confirm, nothing opens in a browser.
 * The APK is signed with the same key as the installed app, or Android refuses it.
 *
 * When confirmation arrives while the user is in another app, [state] holds
 * [State.ReadyToInstall] (plus a notification) and automatically presents the
 * confirmation sheet once the user returns to DanyFy/DanyFy. On completion,
 * [UpdateRestartReceiver] / [StatusReceiver] relaunches the updated app instead of
 * leaving it closed.
 */
object AppUpdater {
    sealed interface State {
        data object Idle : State
        /** [progress] 0..1, or -1 while the size is unknown. */
        data class Downloading(
            val progress: Float,
            val downloadedBytes: Long = 0L,
            val totalBytes: Long = -1L,
        ) : State
        /** Download paused by the user; partial bytes remain on disk for instant resume. */
        data class Paused(
            val progress: Float,
            val downloadedBytes: Long = 0L,
            val totalBytes: Long = -1L,
        ) : State
        /** Handed to the system installer, waiting for its confirmation prompt. */
        data object Installing : State
        /**
         * Installer session is committed and waiting for the user's confirmation.
         * Held so returning from another app can immediately show [confirmIntent].
         */
        data class ReadyToInstall(
            val version: String,
            val confirmIntent: Intent,
            val autoLaunched: Boolean = false,
        ) : State
        /** Android needs "Install unknown apps" allowed for DanyFy first. */
        data object NeedsPermission : State
        /**
         * [onlyByHand]: Android refused the APK over the installed app (signed with another key,
         * or another package): retrying cannot help, the release page is the way.
         */
        data class Failed(val message: String, val onlyByHand: Boolean = false) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    @Volatile
    var currentRelease: UpdateChecker.Release? = null
        private set

    private const val TAG = "AppUpdater"
    private const val ACTION = "com.danyfy.UPDATE_STATUS"
    private const val PREFS_UPDATER = "app_updater"
    private const val KEY_PENDING_VERSION = "pending_update_version"
    private const val KEY_PENDING_AT_MS = "pending_update_at_ms"
    private const val PENDING_RELAUNCH_WINDOW_MS = 15L * 60L * 1000L
    private const val RELAUNCH_FALLBACK_DELAY_MS = 1200L

    private const val CHANNEL_ID = "app_updates"
    private const val CHANNEL_ID_PROGRESS = "app_updates_progress"
    internal const val NOTIFY_ID_PROGRESS = 1001
    internal const val NOTIFY_ID_READY = 1002
    internal const val NOTIFY_ID_RESTARTED = 1003
    private const val REQ_PROGRESS_OPEN = 1001
    private const val REQ_RELAUNCH = 1003

    /** No release of this app comes near it; a bigger answer is not an APK of ours. */
    private const val MAX_APK_BYTES = 200L * 1024 * 1024
    internal const val MULTI_PART_CONCURRENCY = 4
    internal const val PLAYBACK_MULTI_PART_CONCURRENCY = 1
    private const val MULTI_PART_MIN_BYTES = 1L * 1024L * 1024L
    private const val SLICE_RETRY_COUNT = 2
    private const val META_SAVE_INTERVAL_MS = 500L

    private val updaterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateLock = Any()
    private val metaLock = Any()
    private var activeJob: Job? = null
    private var retiringJob: Job? = null
    private val activeCalls = mutableSetOf<Call>()
    private val pauseRequested = AtomicBoolean(false)
    private val pauseSeq = AtomicLong(0L)
    private val resetSeq = AtomicLong(0L)

    @Volatile
    internal var httpClientOverride: OkHttpClient? = null

    @Volatile
    internal var multiPartMinBytesOverride: Long? = null

    @Volatile
    internal var playbackActiveOverride: (() -> Boolean)? = null

    private fun isAudioPlaybackActive(): Boolean = playbackActiveOverride?.invoke() ?: run {
        if (PlaybackService.localAudioActive) return@run true
        if (!com.music.spotui.di.Graph.isInitialized) return@run false
        runCatching {
            com.music.spotui.di.SongPlayer.isPlayingSafe() ||
                com.music.spotui.di.SongPlayer.isBuffering ||
                com.music.spotui.di.NativeAudio.now.value?.let { it.playing || it.buffering } == true
        }.getOrDefault(false)
    }

    internal fun targetSliceConcurrency(): Int =
        if (isAudioPlaybackActive()) PLAYBACK_MULTI_PART_CONCURRENCY else MULTI_PART_CONCURRENCY

    private class PauseException : CancellationException("paused")
    private class RestartFullDownloadException : IOException("restart full download")
    private class NonRetryableHttpException(val causeException: Throwable) : Exception(causeException)

    private data class RangeSlice(
        val start: Long,
        val end: Long,
        @Volatile var cursor: Long,
    ) {
        fun completed(): Boolean = cursor > end
        fun downloaded(): Long = (cursor - start).coerceIn(0L, (end - start + 1L).coerceAtLeast(0L))
    }

    private data class PartMeta(
        val url: String,
        val total: Long,
        val entityTag: String?,
        val slices: List<RangeSlice>,
    ) {
        fun totalDownloaded(): Long = slices.sumOf { it.downloaded() }
    }

    @Volatile
    private var attachedApp = false

    @Volatile
    private var hostRef: WeakReference<Activity>? = null

    @Volatile
    private var hostResumed = false

    @Volatile
    private var committedSessionId: Int = PackageInstaller.SessionInfo.INVALID_ID

    @Volatile
    private var pendingSessionId: Int = PackageInstaller.SessionInfo.INVALID_ID

    private val resumedSinceBoot = AtomicBoolean(false)
    private val relaunchDispatched = AtomicBoolean(false)

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    /** Registers process-wide foreground activity tracking for deferred install prompts and relaunch checks. */
    fun attach(app: Application) {
        if (attachedApp) return
        synchronized(this) {
            if (attachedApp) return
            attachedApp = true
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) {
                    onHostResumed(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    if (hostRef?.get() === activity) {
                        hostResumed = false
                    }
                }

                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) {
                    if (hostRef?.get() === activity) {
                        hostRef = null
                        hostResumed = false
                    }
                }
            })
        }
    }

    /** Called when an activity resumes or regains window focus so queued update confirmations can appear immediately. */
    fun onHostResumed(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        hostRef = WeakReference(activity)
        hostResumed = true
        resumedSinceBoot.set(true)
        cancelReadyAndRestartedNotifications(activity)
        if (_state.value !is State.Downloading && _state.value !is State.Paused) {
            runCatching { NotificationManagerCompat.from(activity).cancel(NOTIFY_ID_PROGRESS) }
        }
        if (relaunchDispatched.get() && _state.value == State.Idle) {
            clearPendingRelaunch(activity)
        }
        val ready = _state.value as? State.ReadyToInstall ?: return
        if (ready.autoLaunched) return
        if (!_state.compareAndSet(ready, ready.copy(autoLaunched = true))) return
        launchReadyConfirm(activity, ready, allowExpiredRetry = true)
    }

    /** Android lets this app install packages (the "Install unknown apps" switch). */
    fun canInstall(context: Context): Boolean = canInstallOverride ?: context.packageManager.canRequestPackageInstalls()

    @Volatile
    internal var canInstallOverride: Boolean? = null

    /** The system page with DanyFy's "Install unknown apps" switch (with safe Android TV fallbacks). */
    fun openInstallSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri),
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
            if (ok) return true
        }
        android.util.Log.w(TAG, "No system settings activity found for unknown app sources")
        return false
    }

    /** Starts downloading and installing [release] on [updaterScope] so backgrounding the UI does not cancel it. */
    fun startUpdate(context: Context, release: UpdateChecker.Release) {
        val app = context.applicationContext
        val toAwait: Job?
        synchronized(updateLock) {
            pauseRequested.set(false)
            if (activeJob?.isActive == true) return
            toAwait = retiringJob
            retiringJob = null
            currentRelease = release
            activeJob = updaterScope.launch {
                runCatching { toAwait?.cancelAndJoin() }
                update(app, release)
            }
        }
    }

    /** Pauses the active download while preserving partial bytes on disk for fast HTTP Range resumption. */
    @JvmOverloads
    fun pauseUpdate(context: Context? = null) {
        val current = _state.value
        val snap = when (current) {
            is State.Downloading -> State.Paused(current.progress, current.downloadedBytes, current.totalBytes)
            is State.Paused -> return
            else -> return
        }
        val callsToCancel: List<Call>
        val jobToCancel: Job?
        synchronized(updateLock) {
            pauseSeq.incrementAndGet()
            pauseRequested.set(true)
            callsToCancel = activeCalls.toList()
            activeCalls.clear()
            jobToCancel = activeJob
            activeJob = null
            if (jobToCancel != null) retiringJob = jobToCancel
        }
        callsToCancel.forEach { it.cancel() }
        jobToCancel?.cancel()
        _state.value = snap
        val app = (context?.applicationContext ?: hostRef?.get()?.applicationContext) ?: return
        val version = currentRelease?.version.orEmpty()
        postDownloadNotification(app, version, snap.progress, snap.downloadedBytes, snap.totalBytes, paused = true)
    }

    /** Resumes a paused update download cleanly from where it stopped. */
    fun resumeUpdate(context: Context, release: UpdateChecker.Release) {
        startUpdate(context, release)
    }

    /** Downloads [release]'s APK (reusing a valid cached copy if already present), then starts the install. */
    suspend fun update(context: Context, release: UpdateChecker.Release) {
        val app = context.applicationContext
        currentRelease = release
        if (!canInstall(app)) {
            _state.value = State.NeedsPermission
            return
        }
        val apk = apkFile(app, release.version)
        try {
            if (!isValidApk(apk)) {
                val part = partFile(apk)
                val meta = metaFile(apk)
                val parsedMeta = if (part.isFile) readPartMeta(meta, release.apkUrl) else null
                val existing = parsedMeta?.totalDownloaded()
                    ?: if (part.isFile) part.length().coerceAtLeast(0L) else 0L
                val prevTotal = parsedMeta?.total ?: when (val cur = _state.value) {
                    is State.Paused -> cur.totalBytes
                    is State.Downloading -> cur.totalBytes
                    else -> -1L
                }
                val initialFrac = if (prevTotal > 0L && existing > 0L) {
                    (existing.toFloat() / prevTotal.toFloat()).coerceIn(0f, 1f)
                } else {
                    -1f
                }
                _state.value = State.Downloading(initialFrac, existing, prevTotal)
                download(app, release, apk)
            }
            // Remove any download / stale ready notification the instant the download finishes.
            cancelDownloadAndReadyNotifications(app)
            install(app, release.version, apk)
        } catch (_: PauseException) {
            // Partial file and State.Paused are already preserved for resumption.
        } catch (ce: CancellationException) {
            if (pauseRequested.get()) {
                // Keep State.Paused intact when paused concurrently during coroutine shutdown.
            } else {
                cancelDownloadAndReadyNotifications(app)
                throw ce
            }
        } catch (t: Throwable) {
            cancelDownloadAndReadyNotifications(app)
            android.util.Log.w(TAG, "update failed", t)
            _state.value = State.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    /** Launches the pending confirmation prompt when the user taps Update in [State.ReadyToInstall]. */
    fun launchPendingInstall(context: Context) {
        val ready = _state.value as? State.ReadyToInstall ?: return
        val host = hostRef?.get()?.takeIf { hostResumed && !it.isFinishing && !it.isDestroyed } ?: context.applicationContext
        _state.compareAndSet(ready, ready.copy(autoLaunched = true))
        launchReadyConfirm(host, ready, allowExpiredRetry = true)
    }

    @JvmOverloads
    fun reset(context: Context? = null) {
        val app = context?.applicationContext ?: hostRef?.get()?.applicationContext
        val callsToCancel: List<Call>
        val jobToCancel: Job?
        val oldRetiring: Job?
        synchronized(updateLock) {
            resetSeq.incrementAndGet()
            pauseRequested.set(false)
            callsToCancel = activeCalls.toList()
            activeCalls.clear()
            jobToCancel = activeJob
            activeJob = null
            oldRetiring = retiringJob
            retiringJob = null
        }
        callsToCancel.forEach { it.cancel() }
        jobToCancel?.cancel()
        oldRetiring?.cancel()
        committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
        pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
        currentRelease = null
        app?.let {
            cancelDownloadAndReadyNotifications(it)
            clearCachedUpdates(it)
        }
        _state.value = State.Idle
    }

    private fun launchReadyConfirm(context: Context, ready: State.ReadyToInstall, allowExpiredRetry: Boolean) {
        val app = context.applicationContext
        NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
        if (allowExpiredRetry && isCommittedSessionExpired(app)) {
            val release = currentRelease
            if (release != null) {
                pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                startUpdate(app, release)
                return
            }
        }
        markPendingRelaunch(app, ready.version)
        val launched = startConfirmActivity(context, ready.confirmIntent)
        if (!launched) {
            val current = _state.value
            if (current is State.ReadyToInstall) {
                _state.compareAndSet(current, current.copy(autoLaunched = false))
            }
        }
    }

    private fun isCommittedSessionExpired(context: Context): Boolean {
        val sessionId = if (pendingSessionId > 0) pendingSessionId else committedSessionId
        if (sessionId <= 0 || sessionId != committedSessionId) return false
        return runCatching { context.packageManager.packageInstaller.getSessionInfo(sessionId) == null }.getOrDefault(false)
    }

    private fun startConfirmActivity(context: Context, confirmIntent: Intent): Boolean = runCatching {
        val intent = Intent(confirmIntent)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.onFailure {
        android.util.Log.w(TAG, "Failed to launch installer confirmation", it)
    }.getOrDefault(false)

    private fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    private fun apkFile(context: Context, version: String): File {
        val safeVersion = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir(context), "danyfy-$safeVersion.apk")
    }

    private fun partFile(apkFile: File): File = File(apkFile.parentFile ?: apkFile.canonicalFile.parentFile ?: File("."), "${apkFile.name}.part")

    private fun metaFile(apkFile: File): File = File(apkFile.parentFile ?: apkFile.canonicalFile.parentFile ?: File("."), "${apkFile.name}.part.meta")

    private fun registerCall(call: Call) {
        synchronized(updateLock) {
            if (pauseRequested.get()) {
                call.cancel()
                throw PauseException()
            }
            activeCalls += call
        }
    }

    private fun unregisterCall(call: Call) {
        synchronized(updateLock) {
            activeCalls -= call
        }
    }

    private fun cancelActiveCalls() {
        val toCancel = synchronized(updateLock) {
            activeCalls.toList().also { activeCalls.clear() }
        }
        toCancel.forEach { it.cancel() }
    }

    private fun planSlices(total: Long, count: Int): List<RangeSlice> {
        val parts = count.coerceAtLeast(1).toLong().coerceAtMost(total).toInt()
        val base = total / parts
        val rem = total % parts
        var offset = 0L
        return List(parts) { index ->
            val len = base + if (index < rem) 1L else 0L
            val start = offset
            val end = offset + len - 1L
            offset += len
            RangeSlice(start = start, end = end, cursor = start)
        }
    }

    private fun extractEntityTag(response: Response): String? =
        response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("W/", ignoreCase = true) }
            ?: response.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }

    private fun savePartMeta(metaFile: File, partMeta: PartMeta) {
        synchronized(metaLock) {
            val tmp = File(metaFile.parentFile, "${metaFile.name}.tmp")
            val text = buildString {
                append("url=").appendLine(partMeta.url)
                append("total=").appendLine(partMeta.total)
                append("tag=").appendLine(partMeta.entityTag.orEmpty())
                partMeta.slices.forEachIndexed { idx, s ->
                    append("slice.").append(idx).append('=')
                        .append(s.start).append(',').append(s.cursor).append(',').append(s.end)
                        .appendLine()
                }
            }
            runCatching {
                tmp.writeText(text, Charsets.UTF_8)
                if (!tmp.renameTo(metaFile)) {
                    metaFile.writeText(text, Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    private fun readPartMeta(metaFile: File, expectedUrl: String): PartMeta? {
        if (!metaFile.isFile) return null
        return synchronized(metaLock) {
            runCatching {
                val lines = metaFile.readLines(Charsets.UTF_8)
                var url: String? = null
                var total = -1L
                var entityTag: String? = null
                val slices = mutableListOf<RangeSlice>()
                for (line in lines) {
                    val eq = line.indexOf('=')
                    if (eq <= 0) continue
                    val key = line.substring(0, eq)
                    val value = line.substring(eq + 1)
                    when {
                        key == "url" -> url = value
                        key == "total" -> total = value.toLongOrNull() ?: -1L
                        key == "tag" -> entityTag = value.takeIf { it.isNotEmpty() }
                        key.startsWith("slice.") -> {
                            val parts = value.split(',')
                            if (parts.size != 3) return@runCatching null
                            val s = parts[0].toLongOrNull() ?: return@runCatching null
                            val c = parts[1].toLongOrNull() ?: return@runCatching null
                            val e = parts[2].toLongOrNull() ?: return@runCatching null
                            if (s < 0L || e < s || c < s || c > e + 1L) return@runCatching null
                            slices += RangeSlice(s, e, c)
                        }
                    }
                }
                if (url != expectedUrl || total !in 1L..MAX_APK_BYTES || slices.isEmpty()) return@runCatching null
                var expectedStart = 0L
                for (s in slices) {
                    if (s.start != expectedStart) return@runCatching null
                    expectedStart = s.end + 1L
                }
                if (expectedStart != total) return@runCatching null
                PartMeta(url = url, total = total, entityTag = entityTag, slices = slices)
            }.getOrNull()
        }
    }

    private suspend fun writeChannelFully(channel: FileChannel, buf: ByteArray, length: Int, filePos: Long) {
        val bb = ByteBuffer.wrap(buf, 0, length)
        var pos = filePos
        while (bb.hasRemaining()) {
            coroutineContext.ensureActive()
            val written = channel.write(bb, pos)
            if (written <= 0) throw IOException("short write to update file at $pos")
            pos += written
        }
    }

    private fun finishDownloadedApk(part: File, file: File, meta: File) {
        if (!isValidApk(part)) throw IOException("downloaded update is not a valid APK")
        if (file.exists()) file.delete()
        if (!part.renameTo(file)) {
            part.copyTo(file, overwrite = true)
            part.delete()
        }
        runCatching { meta.delete() }
    }

    private suspend fun runParallelDownload(
        app: Context,
        release: UpdateChecker.Release,
        client: OkHttpClient,
        part: File,
        metaFile: File,
        partMeta: PartMeta,
        preOpenedFirst: Pair<Response, Call>?,
        pacer: UpdateReadPacer,
    ) {
        val total = partMeta.total
        RandomAccessFile(part, "rw").use { raf ->
            if (raf.length() != total) raf.setLength(total)
            savePartMeta(metaFile, partMeta)

            val doneCounter = AtomicLong(partMeta.totalDownloaded())
            val progressLock = Any()
            var shownPct = (doneCounter.get() * 100L / total).toInt().coerceIn(0, 100)
            var lastEmitBytes = doneCounter.get()
            var lastEmitMs = System.currentTimeMillis()
            var lastNotifyMs = lastEmitMs
            var lastMetaSaveMs = lastEmitMs

            val initialDone = doneCounter.get()
            val initialFrac = (initialDone.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            _state.value = State.Downloading(initialFrac, initialDone, total)
            postDownloadNotification(app, release.version, initialFrac, initialDone, total, paused = false)

            fun reportProgress(delta: Int) {
                val done = doneCounter.addAndGet(delta.toLong())
                val nowMs = System.currentTimeMillis()
                synchronized(progressLock) {
                    val pct = (done * 100L / total).toInt().coerceIn(0, 100)
                    if (pct != shownPct || (done - lastEmitBytes) >= 64L * 1024L || (nowMs - lastEmitMs) >= 150L) {
                        shownPct = pct
                        lastEmitBytes = done
                        lastEmitMs = nowMs
                        val frac = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        _state.value = State.Downloading(frac, done, total)
                        if ((nowMs - lastNotifyMs) >= 400L || pct == 100) {
                            lastNotifyMs = nowMs
                            postDownloadNotification(app, release.version, frac, done, total, paused = false)
                        }
                    }
                    if ((nowMs - lastMetaSaveMs) >= META_SAVE_INTERVAL_MS) {
                        lastMetaSaveMs = nowMs
                        savePartMeta(metaFile, partMeta)
                    }
                }
            }

            val channel = raf.channel
            try {
                coroutineScope {
                    val jobs = partMeta.slices.mapIndexed { idx, slice ->
                        val initialPair = if (idx == 0) preOpenedFirst else null
                        async(Dispatchers.IO) {
                            downloadSlice(
                                client = client,
                                url = release.apkUrl,
                                expectedTotal = total,
                                expectedTag = partMeta.entityTag,
                                channel = channel,
                                slice = slice,
                                preOpened = initialPair,
                                pacer = pacer,
                                onBytesWritten = ::reportProgress,
                            )
                        }
                    }
                    try {
                        jobs.awaitAll()
                    } catch (t: Throwable) {
                        cancelActiveCalls()
                        throw t
                    }
                }
            } finally {
                if (!partMeta.slices.all { it.completed() }) {
                    savePartMeta(metaFile, partMeta)
                }
            }
            if (pauseRequested.get()) throw PauseException()
            val expectedDownloaded = partMeta.totalDownloaded()
            if (expectedDownloaded != total || !partMeta.slices.all { it.completed() }) {
                throw IOException("download incomplete ($expectedDownloaded / $total bytes)")
            }
        }
    }

    private suspend fun downloadSlice(
        client: OkHttpClient,
        url: String,
        expectedTotal: Long,
        expectedTag: String?,
        channel: FileChannel,
        slice: RangeSlice,
        preOpened: Pair<Response, Call>?,
        pacer: UpdateReadPacer,
        onBytesWritten: (Int) -> Unit,
    ) {
        if (slice.completed()) return
        var activePreOpened = preOpened
        val buf = ByteArray(64 * 1024)
        var transientAttempt = 0
        while (!slice.completed()) {
            if (pauseRequested.get()) throw PauseException()
            coroutineContext.ensureActive()
            val currentPreOpened = activePreOpened
            activePreOpened = null
            if (currentPreOpened != null) {
                val (resp, call) = currentPreOpened
                try {
                    streamSliceResponse(resp, channel, slice, isPartialExpected = false, expectedTotal, expectedTag, buf, pacer, onBytesWritten)
                    continue
                } catch (e: NonRetryableHttpException) {
                    throw e.causeException
                } catch (e: IOException) {
                    if (pauseRequested.get()) throw PauseException()
                    if (e is RestartFullDownloadException) throw e
                    transientAttempt++
                    if (transientAttempt > SLICE_RETRY_COUNT) throw e
                    delay(250L * transientAttempt)
                    continue
                } finally {
                    runCatching { resp.close() }
                    unregisterCall(call)
                }
            }

            val reqBuilder = Request.Builder()
                .url(url)
                .header("Range", "bytes=${slice.cursor}-${slice.end}")
            val call = client.newCall(reqBuilder.build())
            registerCall(call)
            try {
                call.execute().use { resp ->
                    streamSliceResponse(resp, channel, slice, isPartialExpected = true, expectedTotal, expectedTag, buf, pacer, onBytesWritten)
                }
                transientAttempt = 0
            } catch (e: NonRetryableHttpException) {
                throw e.causeException
            } catch (e: IOException) {
                if (pauseRequested.get()) throw PauseException()
                if (e is RestartFullDownloadException) throw e
                transientAttempt++
                if (transientAttempt > SLICE_RETRY_COUNT) throw e
                delay(250L * transientAttempt)
            } finally {
                unregisterCall(call)
            }
        }
    }

    private suspend fun streamSliceResponse(
        resp: Response,
        channel: FileChannel,
        slice: RangeSlice,
        isPartialExpected: Boolean,
        expectedTotal: Long,
        expectedTag: String?,
        buf: ByteArray,
        pacer: UpdateReadPacer,
        onBytesWritten: (Int) -> Unit,
    ) {
        if (isPartialExpected) {
            if (resp.code == 416 || resp.code == 200) {
                throw RestartFullDownloadException()
            }
            if (resp.code != 206) {
                throw NonRetryableHttpException(IOException("HTTP ${resp.code}"))
            }
            val crTotal = parseContentRangeTotal(resp.header("Content-Range"))
            if (crTotal > 0L && crTotal != expectedTotal) {
                throw RestartFullDownloadException()
            }
            val actualTag = extractEntityTag(resp)
            if (expectedTag != null && actualTag != null && expectedTag != actualTag) {
                throw RestartFullDownloadException()
            }
        } else if (!resp.isSuccessful) {
            throw NonRetryableHttpException(IOException("HTTP ${resp.code}"))
        }

        resp.body.byteStream().use { input ->
            while (!slice.completed()) {
                if (pauseRequested.get()) throw PauseException()
                coroutineContext.ensureActive()
                val remaining = slice.end - slice.cursor + 1L
                val maxRead = minOf(buf.size.toLong(), remaining).toInt()
                val n = input.read(buf, 0, pacer.bytesToRead(maxRead))
                if (n < 0) {
                    if (!slice.completed()) throw IOException("slice EOF at ${slice.cursor}/${slice.end}")
                    break
                }
                if (n > 0) {
                    val pos = slice.cursor
                    writeChannelFully(channel, buf, n, pos)
                    slice.cursor = pos + n
                    onBytesWritten(n)
                }
            }
        }
    }

    private fun isValidApk(file: File): Boolean {
        if (!file.isFile || file.length() <= 4L) return false
        return runCatching {
            file.inputStream().use { input ->
                val b0 = input.read()
                val b1 = input.read()
                b0 == 0x50 && b1 == 0x4B // ZIP 'PK' header
            }
        }.getOrDefault(false)
    }

    private fun clearCachedUpdates(context: Context) {
        runCatching { updatesDir(context).deleteRecursively() }
    }

    private fun parseContentRangeTotal(header: String?): Long {
        val slash = header?.lastIndexOf('/') ?: return -1L
        if (slash < 0) return -1L
        val totalPart = header.substring(slash + 1).trim()
        return if (totalPart == "*") -1L else totalPart.toLongOrNull() ?: -1L
    }

    private suspend fun download(app: Context, release: UpdateChecker.Release, file: File): Unit = withContext(Dispatchers.IO) {
        val dir = (file.parentFile ?: file.canonicalFile.parentFile ?: File(".")).apply { mkdirs() }
        val part = File(dir, "${file.name}.part")
        val meta = File(dir, "${file.name}.part.meta")
        dir.listFiles()?.forEach { child ->
            if (child.name != file.name && child.name != part.name && child.name != meta.name) child.delete()
        }
        if (part.exists() && part.length() > MAX_APK_BYTES) {
            part.delete()
            meta.delete()
        }
        var downloadComplete = false
        val startPauseSeq = pauseSeq.get()
        val startResetSeq = resetSeq.get()
        val client = httpClientOverride ?: http
        val pacer = UpdateReadPacer(::isAudioPlaybackActive, audioBuffering = {
            PlaybackService.localAudioBuffering || com.danyfy.engine.android.PcmAudioOutput.recovering
        })
        try {
            val savedMeta = if (part.isFile) readPartMeta(meta, release.apkUrl) else null
            if (savedMeta != null && part.length() <= savedMeta.total) {
                try {
                    runParallelDownload(app, release, client, part, meta, savedMeta, preOpenedFirst = null, pacer)
                    finishDownloadedApk(part, file, meta)
                    downloadComplete = true
                    return@withContext
                } catch (_: RestartFullDownloadException) {
                    runCatching { part.delete() }
                    runCatching { meta.delete() }
                }
            } else if (meta.exists() && savedMeta == null) {
                runCatching { meta.delete() }
                runCatching { part.delete() }
            }

            var allowParallel = true
            for (attempt in 0..1) {
                if (pauseRequested.get()) throw PauseException()
                val existing = if (attempt == 0 && part.isFile && !meta.exists()) part.length().coerceAtLeast(0L) else 0L
                val reqBuilder = Request.Builder().url(release.apkUrl)
                if (existing > 0L) {
                    reqBuilder.header("Range", "bytes=$existing-")
                }
                val call = client.newCall(reqBuilder.build())
                registerCall(call)
                try {
                    call.execute().use { r ->
                        if (r.code == 416 && existing > 0L && attempt == 0) {
                            runCatching { part.delete() }
                            runCatching { meta.delete() }
                            return@use
                        }
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        val append = r.code == 206 && existing > 0L
                        val bodyLen = r.body.contentLength()
                        val total = if (append) {
                            val rangeTotal = parseContentRangeTotal(r.header("Content-Range"))
                            when {
                                rangeTotal > 0L -> rangeTotal
                                bodyLen > 0L -> existing + bodyLen
                                else -> -1L
                            }
                        } else {
                            bodyLen
                        }
                        if (total > MAX_APK_BYTES) throw IOException("the download is too big ($total bytes)")
                        val minMultiBytes = multiPartMinBytesOverride ?: MULTI_PART_MIN_BYTES
                        val acceptRanges = r.header("Accept-Ranges").orEmpty().equals("bytes", ignoreCase = true)
                        val sliceConcurrency = targetSliceConcurrency()
                        if (allowParallel && !append && r.code == 200 && total >= minMultiBytes && acceptRanges && sliceConcurrency > 1) {
                            val freshMeta = PartMeta(
                                url = release.apkUrl,
                                total = total,
                                entityTag = extractEntityTag(r),
                                slices = planSlices(total, sliceConcurrency),
                            )
                            try {
                                runParallelDownload(app, release, client, part, meta, freshMeta, preOpenedFirst = r to call, pacer)
                                finishDownloadedApk(part, file, meta)
                                downloadComplete = true
                                return@withContext
                            } catch (_: RestartFullDownloadException) {
                                allowParallel = false
                                runCatching { part.delete() }
                                runCatching { meta.delete() }
                                return@use
                            }
                        }
                        var done = if (append) existing else 0L
                        var shownPct = if (total > 0L) (done * 100L / total).toInt().coerceIn(0, 100) else -1
                        var lastEmitBytes = done
                        var lastNotifyMs = System.currentTimeMillis()
                        val initialFrac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else -1f
                        _state.value = State.Downloading(initialFrac, done, total)
                        postDownloadNotification(app, release.version, initialFrac, done, total, paused = false)

                        r.body.byteStream().use { input ->
                            FileOutputStream(part, append).use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    if (pauseRequested.get()) {
                                        out.flush()
                                        throw PauseException()
                                    }
                                    coroutineContext.ensureActive()
                                    val n = input.read(buf, 0, pacer.bytesToRead(buf.size))
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (done > MAX_APK_BYTES) throw IOException("the download is too big (over $MAX_APK_BYTES bytes)")
                                    val nowMs = System.currentTimeMillis()
                                    val pct = if (total > 0L) (done * 100L / total).toInt().coerceIn(0, 100) else -1
                                    if (pct != shownPct || done - lastEmitBytes >= 32L * 1024L || (nowMs - lastNotifyMs) >= 400L) {
                                        shownPct = pct
                                        lastEmitBytes = done
                                        val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else -1f
                                        _state.value = State.Downloading(frac, done, total)
                                        if ((nowMs - lastNotifyMs) >= 400L || pct == 100) {
                                            lastNotifyMs = nowMs
                                            postDownloadNotification(app, release.version, frac, done, total, paused = false)
                                        }
                                    }
                                }
                                out.flush()
                            }
                        }
                        if (pauseRequested.get()) throw PauseException()
                        if (total > 0L && done != total) throw IOException("download cut at $done / $total bytes")
                        finishDownloadedApk(part, file, meta)
                        downloadComplete = true
                        return@withContext
                    }
                } catch (e: IOException) {
                    if (pauseRequested.get()) throw PauseException()
                    throw e
                } finally {
                    unregisterCall(call)
                }
            }
            if (!downloadComplete) throw IOException("download failed after range retry")
        } finally {
            val pausedNow = pauseRequested.get() || (pauseSeq.get() != startPauseSeq && resetSeq.get() == startResetSeq)
            if (!downloadComplete && !pausedNow) {
                if (part.exists()) runCatching { part.delete() }
                if (meta.exists()) runCatching { meta.delete() }
            }
        }
    }

    /** Streams the APK into an installer session; [StatusReceiver] gets the outcome. */
    private suspend fun install(context: Context, version: String, apk: File) = withContext(Dispatchers.IO) {
        _state.value = State.Installing
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // Request unattended replacement where OS + update ownership allow it (API 31+ / 34+);
            // OEM security scanners and first-time or untrusted sideloads still prompt by OS design.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                setRequestUpdateOwnership(true)
            }
        }
        val id = installer.createSession(params)
        committedSessionId = id
        var committed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("danyfy.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val callback = PendingIntent.getBroadcast(
                    context, id,
                    Intent(ACTION).setPackage(context.packageName).setClass(context, StatusReceiver::class.java),
                    // Mutable: the installer adds the status extras.
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                markPendingRelaunch(context, version)
                session.commit(callback.intentSender)
                committed = true
            }
        } finally {
            // A session that never reached the commit would stay open, holding a copy of the APK.
            if (!committed) {
                if (committedSessionId == id) committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                runCatching { installer.abandonSession(id) }
            }
        }
    }

    private fun updaterPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_UPDATER, Context.MODE_PRIVATE)

    internal fun markPendingRelaunch(context: Context, version: String, nowMs: Long = System.currentTimeMillis()) {
        updaterPrefs(context).edit()
            .putString(KEY_PENDING_VERSION, version)
            .putLong(KEY_PENDING_AT_MS, nowMs)
            .apply()
    }

    private fun clearPendingRelaunch(context: Context) {
        updaterPrefs(context).edit()
            .remove(KEY_PENDING_VERSION)
            .remove(KEY_PENDING_AT_MS)
            .apply()
    }

    internal fun shouldRelaunchOnPackageReplaced(
        prefs: SharedPreferences,
        fromInstallerStatus: Boolean,
        currentVersion: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (fromInstallerStatus) return true
        val pendingVersion = prefs.getString(KEY_PENDING_VERSION, null)?.trim().orEmpty()
        if (pendingVersion.isBlank()) return false
        val normPending = pendingVersion.removePrefix("v").removePrefix("V")
        val normCurrent = currentVersion.trim().removePrefix("v").removePrefix("V")
        val versionMatches = normCurrent.isNotBlank() && normPending == normCurrent
        val pendingAt = prefs.getLong(KEY_PENDING_AT_MS, 0L)
        val fresh = pendingAt > 0L && (nowMs - pendingAt) in 0L..PENDING_RELAUNCH_WINDOW_MS
        return versionMatches || fresh
    }

    private fun onPackageUpdated(
        context: Context,
        fromInstallerStatus: Boolean,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): Boolean {
        val app = context.applicationContext
        cancelDownloadAndReadyNotifications(app)
        committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
        pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
        currentRelease = null
        clearCachedUpdates(app)
        _state.value = State.Idle

        val prefs = updaterPrefs(app)
        val shouldRelaunch = shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus, currentVersion)
        if (!fromInstallerStatus) {
            clearPendingRelaunch(app)
        }
        if (!shouldRelaunch) return false
        if (!relaunchDispatched.compareAndSet(false, true)) return false
        return launchRelaunchIntent(app)
    }

    private fun launchRelaunchIntent(context: Context): Boolean {
        val pm = context.packageManager
        val raw = if (com.music.spotui.ui.tv.Tv.isRealTv(context)) {
            pm.getLeanbackLaunchIntentForPackage(context.packageName) ?: pm.getLaunchIntentForPackage(context.packageName)
        } else {
            pm.getLaunchIntentForPackage(context.packageName) ?: pm.getLeanbackLaunchIntentForPackage(context.packageName)
        }
        val launch = raw?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                val allowMode = if (Build.VERSION.SDK_INT >= 36) {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                } else {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                val creatorOptions = ActivityOptions.makeBasic().apply {
                    setPendingIntentCreatorBackgroundActivityStartMode(allowMode)
                }.toBundle()
                val senderOptions = ActivityOptions.makeBasic().apply {
                    setPendingIntentBackgroundActivityStartMode(allowMode)
                }.toBundle()
                val pi = PendingIntent.getActivity(
                    context,
                    REQ_RELAUNCH,
                    launch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    creatorOptions,
                )
                pi.send(context, 0, null, null, null, null, senderOptions)
            } else {
                context.startActivity(launch)
            }
            true
        }.onFailure {
            android.util.Log.w(TAG, "Relaunch via PendingIntent failed, falling back to startActivity", it)
        }.getOrElse {
            runCatching {
                context.startActivity(launch)
                true
            }.onFailure { err ->
                android.util.Log.w(TAG, "Direct relaunch startActivity failed", err)
            }.getOrDefault(false)
        }
    }

    private fun canPostNotifications(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return@runCatching false
        }
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }.getOrDefault(false)

    private fun ensureUpdateChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.update_notify_channel),
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }
        if (manager.getNotificationChannel(CHANNEL_ID_PROGRESS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_PROGRESS,
                    context.getString(R.string.update_notify_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) },
            )
        }
    }

    private fun cancelDownloadAndReadyNotifications(context: Context) {
        runCatching {
            val nm = NotificationManagerCompat.from(context)
            nm.cancel(NOTIFY_ID_PROGRESS)
            nm.cancel(NOTIFY_ID_READY)
        }
    }

    private fun cancelReadyAndRestartedNotifications(context: Context) {
        runCatching {
            val nm = NotificationManagerCompat.from(context)
            nm.cancel(NOTIFY_ID_READY)
            nm.cancel(NOTIFY_ID_RESTARTED)
        }
    }

    private fun postDownloadNotification(
        context: Context,
        version: String,
        progress: Float,
        downloadedBytes: Long,
        totalBytes: Long,
        paused: Boolean,
    ) {
        if (!canPostNotifications(context)) return
        val resumeIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return
        ensureUpdateChannel(context)
        val pi = PendingIntent.getActivity(
            context,
            REQ_PROGRESS_OPEN,
            resumeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pct = if (progress >= 0f) (progress * 100f).toInt().coerceIn(0, 100) else -1
        val title = if (paused) {
            context.getString(R.string.update_notify_paused_title, version.trim()).trim()
        } else {
            context.getString(R.string.update_notify_downloading_title, version.trim()).trim()
        }
        val body = if (paused) {
            if (pct >= 0) context.getString(R.string.update_notify_paused_pct, pct)
            else context.getString(R.string.update_notify_paused)
        } else if (pct >= 0) {
            context.getString(R.string.update_downloading_bg_pct, pct)
        } else {
            context.getString(R.string.update_downloading_bg_indeterminate)
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID_PROGRESS)
            .setSmallIcon(R.drawable.df_ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(!paused)
            .setAutoCancel(false)
            .setContentIntent(pi)
        if (totalBytes > 0L && pct >= 0) {
            builder.setProgress(100, pct, false)
        } else if (!paused) {
            builder.setProgress(0, 0, true)
        } else if (downloadedBytes > 0L) {
            builder.setProgress(0, 0, false)
        }
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_ID_PROGRESS, builder.build()) }
    }

    private fun postRestartedNotification(context: Context, version: String) {
        if (!canPostNotifications(context)) return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return
        ensureUpdateChannel(context)
        val pi = PendingIntent.getActivity(
            context,
            REQ_RELAUNCH,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val displayVersion = version.ifBlank { "" }.trim()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.df_ic_notification)
            .setContentTitle(context.getString(R.string.update_restarted_notify_title, displayVersion).trim())
            .setContentText(context.getString(R.string.update_restarted_notify_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFY_ID_RESTARTED, notification)
    }

    internal fun resetForTesting(context: Context? = null) {
        reset(context)
        hostRef = null
        hostResumed = false
        resumedSinceBoot.set(false)
        relaunchDispatched.set(false)
        httpClientOverride = null
        multiPartMinBytesOverride = null
        playbackActiveOverride = null
        canInstallOverride = null
        context?.let {
            clearPendingRelaunch(it)
            clearCachedUpdates(it)
            cancelDownloadAndReadyNotifications(it)
            runCatching { NotificationManagerCompat.from(it).cancel(NOTIFY_ID_RESTARTED) }
        }
    }

    /** The installer's answer: ask the user to confirm, notify if backgrounded, or handle outcomes. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val app = context.applicationContext
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    pendingSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, PackageInstaller.SessionInfo.INVALID_ID)
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirm == null) {
                        cancelDownloadAndReadyNotifications(app)
                        _state.value = State.Failed("missing installer confirmation intent")
                        return
                    }
                    val version = currentRelease?.version
                        ?: updaterPrefs(app).getString(KEY_PENDING_VERSION, null).orEmpty()
                    // Download is completely finished before install session fires; remove notifications.
                    cancelDownloadAndReadyNotifications(app)
                    val foregroundHost = hostRef?.get()?.takeIf {
                        hostResumed && !it.isFinishing && !it.isDestroyed
                    }
                    if (foregroundHost != null) {
                        markPendingRelaunch(app, version)
                        _state.value = State.ReadyToInstall(version, confirm, autoLaunched = true)
                        if (!startConfirmActivity(foregroundHost, confirm)) {
                            _state.value = State.ReadyToInstall(version, confirm, autoLaunched = false)
                        }
                    } else {
                        _state.value = State.ReadyToInstall(version, confirm, autoLaunched = false)
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    onPackageUpdated(app, fromInstallerStatus = true)
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    cancelDownloadAndReadyNotifications(app)
                    clearPendingRelaunch(app)
                    _state.value = State.Idle
                }
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    cancelDownloadAndReadyNotifications(app)
                    clearPendingRelaunch(app)
                    clearCachedUpdates(app)
                    _state.value = State.Failed(context.getString(R.string.sys_update_conflict), onlyByHand = true)
                }
                else -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    cancelDownloadAndReadyNotifications(app)
                    clearPendingRelaunch(app)
                    _state.value = State.Failed(
                        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "install status $status",
                    )
                }
            }
        }
    }

    /** Relaunches the app automatically when replaced via an in-app update. */
    class UpdateRestartReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            val app = context.applicationContext
            val pendingResult = runCatching { goAsync() }.getOrNull()
            val launched = onPackageUpdated(app, fromInstallerStatus = false)
            if (!launched) {
                pendingResult?.finish()
                return
            }
            if (pendingResult != null) {
                updaterScope.launch {
                    try {
                        delay(RELAUNCH_FALLBACK_DELAY_MS)
                        if (!resumedSinceBoot.get()) {
                            postRestartedNotification(app, BuildConfig.VERSION_NAME)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
