package com.music.spotui.pass

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.danyfy.host.android.Logbook
import com.danyfy.host.android.DanyFyRuntime
import com.danyfy.pass.PassCookie
import com.danyfy.pass.PassExtension
import com.danyfy.pass.PassPayload
import com.danyfy.pass.PassPref
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Android side of passing the setup between the user's devices (`:pass`): what this app sends
 * (its settings, its extensions, its Spotify session) and how it takes what another device sent.
 */
object PassAndroid {
    /** Emitted when a Wi-Fi device transfer applied a session on this device so MainActivity can activate it live. */
    val receivedSession = MutableSharedFlow<String>(extraBufferCapacity = 2)

    /** Preferences of this device only (caches, state, ids, web view's own), never sent. */
    private val NOT_SENT = setOf(
        "WebViewChromiumPrefs", "AwOriginVisitLoggerPrefs", "last_exit", "web_player", "library_outbox",
        "extension_answers", "extension_isrcs", "catalog_scripts", "danyfy_last_track", "support_reminder",
        "new_releases", "RecentItems",
        // Large/ephemeral local caches and device-specific state that bloated transfers & caused TV OOMs.
        "LibraryCache", "LikedSongs", "LikedSongsFromSpotify", "LikedAlbums", "FollowedArtists",
        "PlaybackState", "music_video", "ext_stream_identities", "updates", "app_updater",
        "offline_crypto", "danyfy_connect_choice", "danyfy_accounts", "accounts", "screen_cache", "lyrics",
    )
    private val NOT_SENT_PARTS = listOf("token", "device", "fingerprint", "profileinstaller", "android.app.", "cli", "pass", "cache")

    /** Maximum size of a single SharedPreferences XML file included in a transfer (skips giant caches). */
    private const val MAX_PREF_FILE_BYTES = 256 * 1024L
    /** Maximum size of a single extension file included in a transfer. */
    private const val MAX_EXT_FILE_BYTES = 8 * 1024 * 1024L
    /** Maximum total extension zip payload included in desktop compatibility `extensions` field. */
    private const val MAX_DESKTOP_EXT_BYTES = 4 * 1024 * 1024L

    private fun prefsDir(c: Context) = File(c.applicationInfo.dataDir, "shared_prefs")
    private fun extensionsDir(c: Context) = File(c.filesDir, "extensions")

    /** Keys of a sent file that stay this device's own: permissions and local TV preview state. */
    private val OWN_KEYS = mapOf(
        "danyfy_prefs" to setOf("SetupDone"),
        "settings_prefs" to setOf(com.music.spotui.ui.tv.Tv.PREF_PREVIEW),
    )
    private fun sentKey(file: String, key: String) = key !in OWN_KEYS[file].orEmpty()

    internal fun shouldSendPrefFile(name: String, sizeBytes: Long = 0L): Boolean =
        sizeBytes <= MAX_PREF_FILE_BYTES &&
            name !in NOT_SENT &&
            NOT_SENT_PARTS.none { name.contains(it, ignoreCase = true) }

    internal fun shouldSendExtensionFile(relativePath: String, sizeBytes: Long = 0L): Boolean {
        if (sizeBytes > MAX_EXT_FILE_BYTES) return false
        val normalized = relativePath.replace('\\', '/')
        val segments = normalized.split('/')
        if (segments.any { it == "cache" || it == "inbox" || it == "tmp" }) return false
        if (segments.lastOrNull() == "log.txt") return false
        return true
    }

    /** Everything this app passes, read now. Off the main thread (the cookies are read on it). */
    suspend fun collect(c: Context): PassPayload {
        val prefs = prefsDir(c).listFiles { f -> f.name.endsWith(".xml") }.orEmpty()
            .filter { shouldSendPrefFile(it.name.removeSuffix(".xml"), it.length()) }
            .associate { file ->
                val name = file.name.removeSuffix(".xml")
                name to c.getSharedPreferences(name, Context.MODE_PRIVATE).all.mapNotNull { (k, v) ->
                    k to when (v) {
                        is Boolean -> PassPref("b", v.toString())
                        is Int -> PassPref("i", v.toString())
                        is Long -> PassPref("l", v.toString())
                        is Float -> PassPref("f", v.toString())
                        is String -> PassPref("s", v)
                        is Set<*> -> PassPref("ss", set = v.filterIsInstance<String>())
                        else -> return@mapNotNull null
                    }
                }.toMap()
            }.filterValues { it.isNotEmpty() }

        val root = extensionsDir(c)
        val b64 = Base64.getEncoder()
        val files = if (root.isDirectory) {
            root.walkTopDown()
                .filter { it.isFile && shouldSendExtensionFile(it.relativeTo(root).path, it.length()) }
                .associate { it.relativeTo(root).path to b64.encodeToString(it.readBytes()) }
        } else {
            emptyMap()
        }
        val extensions = extensions(c, maxTotalBytes = MAX_DESKTOP_EXT_BYTES)
        val cookies = onMain {
            val jar = DanyFyRuntime.host.cookies()
            val merged = LinkedHashMap<String, String>()
            for (url in listOf(SPOTIFY, SPOTIFY_ACCOUNTS)) {
                jar.getCookie(url).orEmpty().split(';').forEach { part ->
                    val name = part.substringBefore('=').trim()
                    if (name.isNotEmpty() && part.contains('=')) {
                        merged.putIfAbsent(name, part.substringAfter('=').trim())
                    }
                }
            }
            merged.entries.map { (k, v) -> PassCookie(k, v) }
        }
        return PassPayload(
            from = android.os.Build.MODEL.orEmpty(),
            prefs = prefs,
            extensions = extensions,
            extensionFiles = files,
            cookies = cookies,
        )
    }

    /** The extensions installed here, each with its package, grants, state, store and settings. */
    fun extensions(c: Context, maxTotalBytes: Long = Long.MAX_VALUE): List<PassExtension> {
        val root = extensionsDir(c)
        val b64 = Base64.getEncoder()
        var total = 0L
        return runCatching {
            val registry = Json.parseToJsonElement(File(root, "registry.json").readText()).jsonObject
            (registry["extensions"] as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e.jsonObject
                val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val zip = File(root, "$id/package.zip").takeIf { it.isFile } ?: return@mapNotNull null
                if (total + zip.length() > maxTotalBytes) return@mapNotNull null
                total += zip.length()
                PassExtension(
                    id = id,
                    packageZip = b64.encodeToString(zip.readBytes()),
                    granted = (o["granted"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
                    enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                    storage = File(root, "$id/storage.json").takeIf { it.isFile }?.readText(),
                    settings = File(root, "$id/settings.json").takeIf { it.isFile }?.readText(),
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Takes what another device sent: commits settings synchronously, installs extensions (stripping
     * phone-only extensions on TV), writes Spotify session cookies and waits for CookieManager flush.
     */
    fun apply(c: Context, p: PassPayload): Boolean {
        for ((name, values) in p.prefs) {
            if (!shouldSendPrefFile(name)) continue
            val e = c.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            for ((k, v) in values) if (sentKey(name, k)) when (v.t) {
                "b" -> e.putBoolean(k, v.v.toBoolean())
                "i" -> v.v.toIntOrNull()?.let { e.putInt(k, it) }
                "l" -> v.v.toLongOrNull()?.let { e.putLong(k, it) }
                "f" -> v.v.toFloatOrNull()?.let { e.putFloat(k, it) }
                "s" -> e.putString(k, v.v)
                "ss" -> e.putStringSet(k, v.set.toSet())
            }
            e.commit()
        }
        if (p.cookies.isNotEmpty()) {
            // Ensure the signed-in flag is durably committed whenever a Spotify session arrives.
            c.getSharedPreferences("danyfy_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean("LoggedIn", true).commit()
        }
        if (p.extensionFiles.isNotEmpty()) {
            val root = extensionsDir(c)
            val fresh = File(c.filesDir, "extensions.passing").apply { deleteRecursively(); mkdirs() }
            val d = Base64.getDecoder()
            for ((path, data) in p.extensionFiles) {
                if (!shouldSendExtensionFile(path)) continue
                val f = File(fresh, path)
                // Only inside the folder: a path that climbs out of it is not written.
                if (!f.canonicalPath.startsWith(fresh.canonicalPath + File.separator)) continue
                f.parentFile?.mkdirs()
                runCatching { f.writeBytes(d.decode(data)) }
            }
            if (com.music.spotui.ui.tv.Tv.isTv(c)) {
                stripPhoneOnlyExtensions(fresh)
            }
            root.deleteRecursively()
            if (!fresh.renameTo(root)) {
                runCatching { fresh.copyRecursively(root, overwrite = true); fresh.deleteRecursively() }
            }
        }
        if (p.cookies.isNotEmpty()) {
            val targets = listOf(SPOTIFY, SPOTIFY_ACCOUNTS)
            val cookieLatch = CountDownLatch(p.cookies.size * targets.size)
            val posted = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    val jar = DanyFyRuntime.host.cookies()
                    for (url in targets) {
                        for (cookie in p.cookies) {
                            val header = "${cookie.name}=${cookie.value}; Domain=.spotify.com; Path=/; Max-Age=31536000; Secure"
                            jar.setCookie(url, header) { cookieLatch.countDown() }
                        }
                    }
                }.onFailure {
                    while (cookieLatch.count > 0) cookieLatch.countDown()
                }
                posted.countDown()
            }
            posted.await(5, TimeUnit.SECONDS)
            cookieLatch.await(5, TimeUnit.SECONDS)
            val flushed = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                runCatching { DanyFyRuntime.host.cookies().flush() }
                flushed.countDown()
            }
            flushed.await(3, TimeUnit.SECONDS)
        }
        Logbook.log("pass: received from ${p.from.take(30)}: ${p.prefs.size} settings files, ${p.extensionFiles.size} extension files, cookies=${p.cookies.size}")
        return true
    }

    /**
     * Activates a received setup safely:
     * - On Android TV: reloads extensions and the WebView in-process and transitions MainActivity
     *   straight into the signed-in TV Home screen (never calling `exit(0)` which Android TV often
     *   fails to relaunch from background/applicationContext, looking like a crash).
     * - On phones: notifies MainActivity to activate immediately, or relaunches cleanly if needed.
     */
    fun activateReceived(c: Context, from: String) {
        val app = c.applicationContext
        Handler(Looper.getMainLooper()).post {
            runCatching { com.music.spotui.extensions.Extensions.reloadFromDisk() }
            if (DanyFyRuntime.isStarted) {
                runCatching { DanyFyRuntime.host.reload() }
            }
            if (com.music.spotui.ui.tv.Tv.isTv(app)) {
                receivedSession.tryEmit(from)
            } else {
                restart(app)
            }
        }
    }

    /** Starts the app again, to read the settings, extensions and session it just took. */
    fun restart(c: Context) {
        val app = c.applicationContext
        val launch = (app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: app.packageManager.getLeanbackLaunchIntentForPackage(app.packageName))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        Handler(Looper.getMainLooper()).postDelayed({
            if (launch != null) {
                runCatching { app.startActivity(launch) }
                // Give ActivityManager time to dispatch the new task before terminating the old process.
                Handler(Looper.getMainLooper()).postDelayed({
                    Runtime.getRuntime().exit(0)
                }, 400)
            } else {
                receivedSession.tryEmit("")
            }
        }, 800)
    }

    /**
     * Removes phone-only extensions (such as Beat Haptics) from a transferred extensions folder
     * before applying it on Android TV so haptics stay phone-only across QR setup transfers.
     */
    internal fun stripPhoneOnlyExtensions(root: File): Int {
        val regFile = File(root, "registry.json")
        if (!regFile.isFile) return 0
        var removed = 0
        runCatching {
            val registry = com.music.spotui.extensions.Registry.read(regFile)
            val phoneOnlyIds = registry.extensions.mapNotNull { ext ->
                val pkg = runCatching {
                    File(root, "${ext.id}/package.zip").takeIf { it.isFile }?.readBytes()
                        ?.let { com.danyfy.extensions.ExtensionPackage.read(it) }
                }.getOrNull()
                val phoneOnly = com.music.spotui.extensions.ExtensionDevicePolicy.isPhoneOnly(ext.id) ||
                    (pkg != null && com.music.spotui.extensions.ExtensionDevicePolicy.isPhoneOnly(pkg))
                ext.id.takeIf { phoneOnly }
            }.toSet()
            if (phoneOnlyIds.isEmpty()) return 0
            var cleaned = registry
            phoneOnlyIds.forEach { id ->
                cleaned = cleaned.remove(id)
                File(root, id).deleteRecursively()
                removed++
            }
            com.music.spotui.extensions.Registry.write(regFile, cleaned)
        }
        return removed
    }

    private suspend fun <T> onMain(block: () -> T): T {
        val r = CompletableDeferred<T>()
        Handler(Looper.getMainLooper()).post { r.completeWith(runCatching(block)) }
        return r.await()
    }

    private const val SPOTIFY = "https://open.spotify.com"
    private const val SPOTIFY_ACCOUNTS = "https://accounts.spotify.com"
}
