/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.api

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import com.danyfy.engine.BuildConfig
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AppUpdaterTest {

    class FocusHostActivity : Activity() {
        var fakeWindowFocus: Boolean = true
        override fun hasWindowFocus(): Boolean = fakeWindowFocus
    }

    private lateinit var app: android.app.Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        AppUpdater.resetForTesting(app)
        shadowOf(app).clearNextStartedActivities()
    }

    @After
    fun tearDown() {
        AppUpdater.resetForTesting(app)
    }

    @Test
    fun `background STATUS_PENDING_USER_ACTION holds ReadyToInstall and launches once on resume`() {
        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val confirm = Intent("com.music.spotui.TEST_CONFIRM").setPackage(app.packageName)
        val statusIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, confirm)
        }

        AppUpdater.StatusReceiver().onReceive(app, statusIntent)

        assertNull("must not launch confirmation while backgrounded", shadowOf(app).nextStartedActivity)
        val ready = AppUpdater.state.value as? AppUpdater.State.ReadyToInstall
        assertNotNull(ready)
        assertEquals("1.0.256", ready!!.version)
        assertFalse(ready.autoLaunched)

        val host = Robolectric.buildActivity(FocusHostActivity::class.java).create().start().resume().get()
        AppUpdater.onHostResumed(host)

        val launched = shadowOf(host).nextStartedActivity
        assertNotNull("returning to app must automatically pop installer confirmation", launched)
        assertEquals("com.music.spotui.TEST_CONFIRM", launched!!.action)
        val updatedState = AppUpdater.state.value as AppUpdater.State.ReadyToInstall
        assertTrue(updatedState.autoLaunched)

        // Repeated resume / window-focus notification must not re-open the installer dialog.
        AppUpdater.onHostResumed(host)
        assertNull(shadowOf(host).nextStartedActivity)
    }

    @Test
    fun `foreground host with focus launches confirmation immediately on STATUS_PENDING_USER_ACTION`() {
        val host = Robolectric.buildActivity(FocusHostActivity::class.java).create().start().resume().get()
        host.fakeWindowFocus = true
        AppUpdater.onHostResumed(host)
        shadowOf(host).clearNextStartedActivities()

        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val confirm = Intent("com.music.spotui.TEST_CONFIRM_FG").setPackage(app.packageName)
        val statusIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, confirm)
        }

        AppUpdater.StatusReceiver().onReceive(app, statusIntent)

        val launched = shadowOf(host).nextStartedActivity
        assertNotNull(launched)
        assertEquals("com.music.spotui.TEST_CONFIRM_FG", launched!!.action)
        val ready = AppUpdater.state.value as AppUpdater.State.ReadyToInstall
        assertTrue(ready.autoLaunched)
    }

    @Test
    fun `manual tap on ReadyToInstall launches pending confirmation via launchPendingInstall`() {
        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val confirm = Intent("com.music.spotui.TEST_CONFIRM_TAP").setPackage(app.packageName)
        val statusIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, confirm)
        }

        AppUpdater.StatusReceiver().onReceive(app, statusIntent)
        assertNull(shadowOf(app).nextStartedActivity)

        AppUpdater.launchPendingInstall(app)
        val launched = shadowOf(app).nextStartedActivity
        assertNotNull(launched)
        assertEquals("com.music.spotui.TEST_CONFIRM_TAP", launched!!.action)
        assertTrue((launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((AppUpdater.state.value as AppUpdater.State.ReadyToInstall).autoLaunched)
    }

    @Test
    fun `STATUS_FAILURE_ABORTED resets state to Idle and clears pending relaunch`() {
        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val pendingIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, Intent("com.music.spotui.TEST_ABORT"))
        }
        AppUpdater.StatusReceiver().onReceive(app, pendingIntent)
        assertTrue(AppUpdater.state.value is AppUpdater.State.ReadyToInstall)

        val abortIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
        }
        AppUpdater.StatusReceiver().onReceive(app, abortIntent)

        assertEquals(AppUpdater.State.Idle, AppUpdater.state.value)
        val prefs = app.getSharedPreferences("app_updater", Context.MODE_PRIVATE)
        assertFalse(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.256"))
    }

    @Test
    fun `shouldRelaunchOnPackageReplaced gates relaunch to in-app updates`() {
        val prefs = app.getSharedPreferences("app_updater_policy_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        assertFalse(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.256", nowMs = 10_000L))
        assertTrue(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = true, currentVersion = "1.0.256", nowMs = 10_000L))

        prefs.edit()
            .putString("pending_update_version", "v1.0.256")
            .putLong("pending_update_at_ms", 1_000L)
            .commit()
        // Same version matches even across clock shifts.
        assertTrue(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.256", nowMs = 100_000_000L))
        // Different version relaunches only while within the fresh install window.
        assertTrue(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.257", nowMs = 60_000L))
        assertFalse(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.257", nowMs = 2_000_000L))
    }

    @Test
    fun `UpdateRestartReceiver relaunches only for pending in-app update and deduplicates with STATUS_SUCCESS`() {
        // Without pending update markers, MY_PACKAGE_REPLACED must not open the app unexpectedly.
        AppUpdater.UpdateRestartReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull(shadowOf(app).nextStartedActivity)

        // STATUS_SUCCESS relaunches once and deduplicates subsequent MY_PACKAGE_REPLACED.
        AppUpdater.markPendingRelaunch(app, BuildConfig.VERSION_NAME)
        val successIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
        }
        AppUpdater.StatusReceiver().onReceive(app, successIntent)
        val firstLaunch = shadowOf(app).nextStartedActivity
        assertNotNull("STATUS_SUCCESS should dispatch relaunch intent", firstLaunch)
        assertEquals("com.danyfy.MainActivity", firstLaunch!!.component?.className)

        AppUpdater.UpdateRestartReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull("duplicate UpdateRestartReceiver must not launch twice", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `UpdateRestartReceiver in fresh replaced process relaunches and consumes marker`() {
        AppUpdater.markPendingRelaunch(app, BuildConfig.VERSION_NAME)
        AppUpdater.UpdateRestartReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        val launched = shadowOf(app).nextStartedActivity
        assertNotNull("UpdateRestartReceiver should relaunch MainActivity after replacement", launched)
        assertEquals("com.danyfy.MainActivity", launched!!.component?.className)

        val prefs = app.getSharedPreferences("app_updater", Context.MODE_PRIVATE)
        assertFalse(
            "pending marker should be consumed after UpdateRestartReceiver",
            AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = BuildConfig.VERSION_NAME),
        )
    }

    @Test
    fun `foreground host launches confirmation even when Compose dialog holds window focus and clears notifications`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(true)

        val host = Robolectric.buildActivity(FocusHostActivity::class.java).create().start().resume().get()
        host.fakeWindowFocus = false // Dialog / overlay open over MainActivity
        AppUpdater.onHostResumed(host)
        shadowOf(host).clearNextStartedActivities()

        val dummy = android.app.Notification.Builder(app, "app_updates").setSmallIcon(android.R.drawable.stat_sys_download).build()
        nm.notify(AppUpdater.NOTIFY_ID_PROGRESS, dummy)
        nm.notify(AppUpdater.NOTIFY_ID_READY, dummy)

        val confirm = Intent("com.music.spotui.TEST_CONFIRM_DIALOG").setPackage(app.packageName)
        val statusIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, confirm)
        }
        AppUpdater.StatusReceiver().onReceive(app, statusIntent)

        val launched = shadowOf(host).nextStartedActivity
        assertNotNull("dialog focus must not prevent launching system installer", launched)
        assertEquals("com.music.spotui.TEST_CONFIRM_DIALOG", launched!!.action)
        assertNull("progress notification must be cancelled once download finishes", shadowOf(nm).getNotification(AppUpdater.NOTIFY_ID_PROGRESS))
        assertNull("ready notification must not remain in tray", shadowOf(nm).getNotification(AppUpdater.NOTIFY_ID_READY))
    }

    @Test
    fun `pauseUpdate retains partial download and resumeUpdate finishes via HTTP Range while removing notification`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(true)
        AppUpdater.canInstallOverride = true
        AppUpdater.httpClientOverride = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

        val payload = ByteArray(128 * 1024) { i -> ((i * 31) and 0xFF).toByte() }.apply {
            this[0] = 0x50 // 'P'
            this[1] = 0x4B // 'K'
        }
        val firstChunk = 16 * 1024
        val firstChunkSent = CountDownLatch(1)
        val allowReq1Close = CountDownLatch(1)
        var capturedRangeHeader: String? = null

        val server = ServerSocket(0)
        val serverThread = thread(start = true) {
            try {
                // Request 1: partial chunk then block until paused.
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "Content-Length: ${payload.size}\r\n" +
                            "Accept-Ranges: bytes\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                    )
                    out.write(payload, 0, firstChunk)
                    out.flush()
                    firstChunkSent.countDown()
                    allowReq1Close.await(5, TimeUnit.SECONDS)
                }
                // Request 2: must carry Range header and receive 206 Partial Content.
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", ignoreCase = true)) {
                            capturedRangeHeader = line.substringAfter(':').trim()
                        }
                    }
                    val offset = capturedRangeHeader?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                    val remaining = (payload.size - offset).coerceAtLeast(0)
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Range: bytes $offset-${payload.size - 1}/${payload.size}\r\n" +
                            "Content-Length: $remaining\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                    )
                    if (remaining > 0) out.write(payload, offset, remaining)
                    out.flush()
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val release = UpdateChecker.Release(
                version = "1.0.259",
                notes = "- Faster animations",
                apkUrl = "http://127.0.0.1:${server.localPort}/DanyFy.apk",
                pageUrl = "http://127.0.0.1:${server.localPort}/",
            )

            AppUpdater.startUpdate(app, release)
            assertTrue("server should send initial chunk", firstChunkSent.await(5, TimeUnit.SECONDS))

            val partFile = File(app.cacheDir, "updates/danyfy-1.0.259.apk.part")
            val observed = mutableListOf<AppUpdater.State>()
            val deadline1 = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline1) {
                val st = AppUpdater.state.value
                if (observed.lastOrNull() != st) observed += st
                if (st is AppUpdater.State.Downloading && st.downloadedBytes >= firstChunk / 2 && partFile.length() >= firstChunk) break
                Thread.sleep(20)
            }
            val downloading = AppUpdater.state.value as? AppUpdater.State.Downloading
            assertNotNull("expected State.Downloading with chunk bytes, actual=${AppUpdater.state.value}, observed=$observed", downloading)
            assertTrue("expected downloadedBytes > 0, got ${downloading!!.downloadedBytes}", downloading.downloadedBytes >= firstChunk / 2)

            AppUpdater.pauseUpdate(app)
            allowReq1Close.countDown()

            val paused = AppUpdater.state.value as? AppUpdater.State.Paused
            assertNotNull("expected State.Paused right after pauseUpdate", paused)
            assertTrue(paused!!.downloadedBytes >= firstChunk / 2)
            assertEquals(payload.size.toLong(), paused.totalBytes)

            assertTrue("partial file must remain on disk when paused", partFile.isFile && partFile.length() >= firstChunk)

            AppUpdater.resumeUpdate(app, release)
            val apkFile = File(app.cacheDir, "updates/danyfy-1.0.259.apk")
            val deadline2 = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline2) {
                shadowOf(Looper.getMainLooper()).idle()
                val st = AppUpdater.state.value
                if (apkFile.isFile && apkFile.length() == payload.size.toLong() &&
                    st !is AppUpdater.State.Downloading && st !is AppUpdater.State.Paused
                ) {
                    break
                }
                Thread.sleep(20)
            }

            val rangeHdr = capturedRangeHeader
            assertNotNull("resume must send HTTP Range header", rangeHdr)
            assertTrue("expected bytes=<n>- header, got $rangeHdr", rangeHdr != null && rangeHdr.startsWith("bytes=") && rangeHdr.endsWith("-"))
            assertTrue("completed APK should exist on disk", apkFile.isFile)
            assertArrayEquals(payload, apkFile.readBytes())
            assertFalse("part file should be promoted/removed after completion", partFile.exists())
            assertNull("download notification must be removed after download finishes", shadowOf(nm).getNotification(AppUpdater.NOTIFY_ID_PROGRESS))
            assertNull("no finished notification should linger", shadowOf(nm).getNotification(AppUpdater.NOTIFY_ID_READY))
        } finally {
            allowReq1Close.countDown()
            runCatching { server.close() }
            serverThread.join(1_000L)
        }
    }

    @Test
    fun `large ranged update downloads concurrently across 4 parallel HTTP Range connections and resumes via meta`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(true)
        AppUpdater.canInstallOverride = true
        AppUpdater.multiPartMinBytesOverride = 64 * 1024L
        AppUpdater.httpClientOverride = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

        val payload = ByteArray(256 * 1024) { i -> ((i * 73 + 17) and 0xFF).toByte() }.apply {
            this[0] = 0x50 // 'P'
            this[1] = 0x4B // 'K'
        }
        val expectedSliceLen = payload.size / AppUpdater.MULTI_PART_CONCURRENCY // 64 KB each
        val sliceHalf = 16 * 1024
        val phase1Paused = java.util.concurrent.atomic.AtomicBoolean(false)
        val phase1PartialSent = CountDownLatch(AppUpdater.MULTI_PART_CONCURRENCY)
        val releasePhase1Hold = CountDownLatch(1)
        val concurrentRangesBeforePause = CountDownLatch(AppUpdater.MULTI_PART_CONCURRENCY - 1)
        val concurrentPhase1Peak = java.util.concurrent.atomic.AtomicInteger(0)
        val activeHandlers = java.util.concurrent.atomic.AtomicInteger(0)
        val initialRangeHeaders = java.util.Collections.synchronizedList(mutableListOf<String>())
        val resumedRangeHeaders = java.util.Collections.synchronizedList(mutableListOf<String>())

        val server = ServerSocket(0)
        val handlers = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val acceptThread = thread(start = true) {
            try {
                while (!server.isClosed) {
                    val sock = try { server.accept() } catch (_: Exception) { break }
                    handlers += thread(start = true) {
                        sock.use { s ->
                            val nowActive = activeHandlers.incrementAndGet()
                            concurrentPhase1Peak.accumulateAndGet(nowActive, Math::max)
                            try {
                                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                                var rangeHeader: String? = null
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.startsWith("Range:", ignoreCase = true)) {
                                        rangeHeader = line.substringAfter(':').trim()
                                    }
                                }
                                val out = s.getOutputStream()
                                if (rangeHeader == null) {
                                    // Request 0: non-ranged initial stream (slice 0).
                                    out.write(
                                        ("HTTP/1.1 200 OK\r\n" +
                                            "Content-Length: ${payload.size}\r\n" +
                                            "Accept-Ranges: bytes\r\n" +
                                            "ETag: \"v10267\"\r\n" +
                                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                                    )
                                    out.write(payload, 0, sliceHalf)
                                    out.flush()
                                    phase1PartialSent.countDown()
                                    releasePhase1Hold.await(5, TimeUnit.SECONDS)
                                    return@use
                                }

                                val bounds = rangeHeader.removePrefix("bytes=").split('-')
                                val start = bounds[0].toInt()
                                val end = bounds.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: (payload.size - 1)
                                if (!phase1Paused.get()) {
                                    initialRangeHeaders += rangeHeader
                                    concurrentRangesBeforePause.countDown()
                                    // Prove all 3 additional range requests enter handler concurrently!
                                    concurrentRangesBeforePause.await(5, TimeUnit.SECONDS)
                                    val len = end - start + 1
                                    out.write(
                                        ("HTTP/1.1 206 Partial Content\r\n" +
                                            "Content-Range: bytes $start-$end/${payload.size}\r\n" +
                                            "Content-Length: $len\r\n" +
                                            "Accept-Ranges: bytes\r\n" +
                                            "ETag: \"v10267\"\r\n" +
                                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                                    )
                                    out.write(payload, start, minOf(sliceHalf, len))
                                    out.flush()
                                    phase1PartialSent.countDown()
                                    releasePhase1Hold.await(5, TimeUnit.SECONDS)
                                } else {
                                    resumedRangeHeaders += rangeHeader
                                    val len = end - start + 1
                                    out.write(
                                        ("HTTP/1.1 206 Partial Content\r\n" +
                                            "Content-Range: bytes $start-$end/${payload.size}\r\n" +
                                            "Content-Length: $len\r\n" +
                                            "Accept-Ranges: bytes\r\n" +
                                            "ETag: \"v10267\"\r\n" +
                                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                                    )
                                    out.write(payload, start, len)
                                    out.flush()
                                }
                            } catch (_: Throwable) {
                            } finally {
                                activeHandlers.decrementAndGet()
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val release = UpdateChecker.Release(
                version = "1.0.267",
                notes = "- Parallel updater",
                apkUrl = "http://127.0.0.1:${server.localPort}/DanyFy-1.0.267.apk",
                pageUrl = "http://127.0.0.1:${server.localPort}/",
            )

            AppUpdater.startUpdate(app, release)
            assertTrue("all 4 parallel streams should start transferring", phase1PartialSent.await(5, TimeUnit.SECONDS))
            assertEquals(AppUpdater.MULTI_PART_CONCURRENCY - 1, initialRangeHeaders.size)
            assertTrue("expected peak concurrency >= 4, got ${concurrentPhase1Peak.get()}", concurrentPhase1Peak.get() >= AppUpdater.MULTI_PART_CONCURRENCY)

            val deadline1 = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline1) {
                val st = AppUpdater.state.value
                if (st is AppUpdater.State.Downloading && st.downloadedBytes >= AppUpdater.MULTI_PART_CONCURRENCY * sliceHalf.toLong()) break
                Thread.sleep(20)
            }
            val downloading = AppUpdater.state.value as? AppUpdater.State.Downloading
            assertNotNull(downloading)
            assertTrue(downloading!!.downloadedBytes >= AppUpdater.MULTI_PART_CONCURRENCY * sliceHalf.toLong())

            AppUpdater.pauseUpdate(app)
            phase1Paused.set(true)
            releasePhase1Hold.countDown()

            val partFile = File(app.cacheDir, "updates/danyfy-1.0.267.apk.part")
            val metaFile = File(app.cacheDir, "updates/danyfy-1.0.267.apk.part.meta")
            val deadlineMeta = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadlineMeta) {
                if (metaFile.isFile && metaFile.readText().contains("slice.3=")) break
                Thread.sleep(20)
            }
            assertTrue("part file must remain on pause", partFile.isFile)
            assertTrue("meta file must remain with slice cursors on pause", metaFile.isFile)

            AppUpdater.resumeUpdate(app, release)
            val apkFile = File(app.cacheDir, "updates/danyfy-1.0.267.apk")
            val deadline2 = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline2) {
                shadowOf(Looper.getMainLooper()).idle()
                val st = AppUpdater.state.value
                if (apkFile.isFile && apkFile.length() == payload.size.toLong() &&
                    st !is AppUpdater.State.Downloading && st !is AppUpdater.State.Paused
                ) {
                    break
                }
                Thread.sleep(20)
            }

            assertTrue("completed APK should exist on disk", apkFile.isFile)
            assertArrayEquals(payload, apkFile.readBytes())
            assertFalse("part file should be cleaned up", partFile.exists())
            assertFalse("meta file should be cleaned up", metaFile.exists())
            assertEquals("all 4 slices should resume via Range requests without restarting from 0", AppUpdater.MULTI_PART_CONCURRENCY, resumedRangeHeaders.size)
            resumedRangeHeaders.forEach { hdr ->
                val startOffset = hdr.removePrefix("bytes=").substringBefore('-').toInt()
                assertTrue("resumed slice must start beyond byte ${sliceHalf - 1}, got $hdr", startOffset % expectedSliceLen >= sliceHalf)
            }
        } finally {
            AppUpdater.multiPartMinBytesOverride = null
            releasePhase1Hold.countDown()
            runCatching { server.close() }
            acceptThread.join(1_000L)
            handlers.toList().forEach { it.join(500L) }
        }
    }

    @Test
    fun `playback active throttles updater parallel slices to reduce audio contention`() {
        assertEquals(AppUpdater.MULTI_PART_CONCURRENCY, AppUpdater.targetSliceConcurrency())
        AppUpdater.playbackActiveOverride = { true }
        assertEquals(AppUpdater.PLAYBACK_MULTI_PART_CONCURRENCY, AppUpdater.targetSliceConcurrency())

        val payload = ByteArray(16_384) { (it * 13 + 5).toByte() }.also {
            it[0] = 0x50
            it[1] = 0x4B
        }
        AppUpdater.canInstallOverride = true
        AppUpdater.multiPartMinBytesOverride = 4_096L
        AppUpdater.httpClientOverride = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()

        val rangeHeaders = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = ServerSocket(0)
        val handlers = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val acceptThread = thread(start = true) {
            try {
                while (!server.isClosed) {
                    val sock = try { server.accept() } catch (_: Exception) { break }
                    handlers += thread(start = true) {
                        sock.use { s ->
                            runCatching {
                                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                                var rangeHeader: String? = null
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.startsWith("Range:", ignoreCase = true)) {
                                        rangeHeader = line.substringAfter(':').trim()
                                    }
                                }
                                val out = s.getOutputStream()
                                if (rangeHeader == null) {
                                    out.write(
                                        ("HTTP/1.1 200 OK\r\n" +
                                            "Content-Length: ${payload.size}\r\n" +
                                            "Accept-Ranges: bytes\r\n" +
                                            "ETag: \"v10270\"\r\n" +
                                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                                    )
                                    out.write(payload)
                                    out.flush()
                                } else {
                                    rangeHeaders += rangeHeader
                                    val bounds = rangeHeader.removePrefix("bytes=").split('-')
                                    val start = bounds[0].toInt()
                                    val end = bounds.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: (payload.size - 1)
                                    val len = end - start + 1
                                    out.write(
                                        ("HTTP/1.1 206 Partial Content\r\n" +
                                            "Content-Range: bytes $start-$end/${payload.size}\r\n" +
                                            "Content-Length: $len\r\n" +
                                            "Accept-Ranges: bytes\r\n" +
                                            "ETag: \"v10270\"\r\n" +
                                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                                    )
                                    out.write(payload, start, len)
                                    out.flush()
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val release = UpdateChecker.Release(
                version = "1.0.270",
                notes = "- Playback friendly updater",
                apkUrl = "http://127.0.0.1:${server.localPort}/DanyFy-1.0.270.apk",
                pageUrl = "http://127.0.0.1:${server.localPort}/",
            )
            AppUpdater.startUpdate(app, release)
            val apkFile = File(app.cacheDir, "updates/danyfy-1.0.270.apk")
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                val st = AppUpdater.state.value
                if (apkFile.isFile && apkFile.length() == payload.size.toLong() && st !is AppUpdater.State.Downloading) break
                Thread.sleep(20)
            }
            assertTrue("completed APK should exist on disk", apkFile.isFile)
            assertArrayEquals(payload, apkFile.readBytes())
            assertEquals(AppUpdater.PLAYBACK_MULTI_PART_CONCURRENCY - 1, rangeHeaders.size)
        } finally {
            AppUpdater.playbackActiveOverride = null
            AppUpdater.multiPartMinBytesOverride = null
            runCatching { server.close() }
            acceptThread.join(1_000L)
            handlers.toList().forEach { it.join(500L) }
        }
    }
}
