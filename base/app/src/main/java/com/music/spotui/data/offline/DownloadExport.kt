// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.music.spotui.data.offline

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.danyfy.engine.R
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

/**
 * User preferences for saving playable copies of downloaded tracks to File Manager / SD card.
 * Default destination (`treeUri` empty) is `Music/DanyFy` via Android MediaStore (no permissions
 * needed on Android 10+). A custom SAF tree URI (`OpenDocumentTree`) writes directly into any
 * chosen folder, including external SD cards.
 */
object DownloadExportPref {
    private const val PREF = "settings_prefs"
    private const val KEY_AUTO_SAVE = "download_export_auto_save"
    private const val KEY_TREE_URI = "download_export_tree_uri"
    private const val KEY_FOLDER_LABEL = "download_export_folder_label"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** Automatically export newly downloaded songs/episodes to File Manager or the chosen folder. */
    var autoSave by mutableStateOf(
        runCatching { prefs(Graph.app).getBoolean(KEY_AUTO_SAVE, false) }.getOrDefault(false),
    )
        private set

    /** Persisted SAF tree URI for a custom folder / SD card, or empty for default `Music/DanyFy`. */
    var treeUri by mutableStateOf(
        runCatching { prefs(Graph.app).getString(KEY_TREE_URI, "").orEmpty() }.getOrDefault(""),
    )
        private set

    /** Friendly display label for [treeUri], or empty when using default `Music/DanyFy`. */
    var folderLabel by mutableStateOf(
        runCatching { prefs(Graph.app).getString(KEY_FOLDER_LABEL, "").orEmpty() }.getOrDefault(""),
    )
        private set

    fun setAutoSave(context: Context, value: Boolean) {
        autoSave = value
        prefs(context).edit().putBoolean(KEY_AUTO_SAVE, value).apply()
    }

    /** Stores [uri] (with persistable read/write permission) or resets to default `Music/DanyFy` when null. */
    fun setTreeUri(context: Context, uri: Uri?) {
        if (uri == null) {
            treeUri = ""
            folderLabel = ""
            prefs(context).edit().remove(KEY_TREE_URI).remove(KEY_FOLDER_LABEL).apply()
            return
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
        val raw = uri.toString()
        val label = DownloadExport.displayNameForTreeUri(uri)
        treeUri = raw
        folderLabel = label
        prefs(context).edit().putString(KEY_TREE_URI, raw).putString(KEY_FOLDER_LABEL, label).apply()
    }

    /** True when a custom SAF folder is chosen and the app still holds persisted write permission. */
    fun hasValidTreePermission(context: Context): Boolean {
        val raw = treeUri.takeIf { it.isNotBlank() } ?: return false
        return runCatching {
            val target = Uri.parse(raw)
            context.contentResolver.persistedUriPermissions.any { it.uri == target && it.isWritePermission }
        }.getOrDefault(false)
    }

    /** Human-readable name of the currently active export destination. */
    fun activeDestinationLabel(context: Context): String =
        if (treeUri.isNotBlank()) folderLabel.ifBlank { DownloadExport.displayNameForTreeUri(Uri.parse(treeUri)) }
        else context.getString(R.string.download_export_default_folder)
}

/**
 * Exports DanyFy's local [OfflineStore] files as standard playable audio files visible in
 * Android File Manager (`Music/DanyFy`) or directly into any user-selected folder / SD card via
 * Storage Access Framework (`OpenDocumentTree`).
 */
object DownloadExport {
    private const val TAG = "DownloadExport"
    internal const val DEFAULT_SUBFOLDER = "DanyFy"
    internal val DEFAULT_RELATIVE_PATH: String = "${Environment.DIRECTORY_MUSIC}/$DEFAULT_SUBFOLDER"
    private const val MAX_BASE_NAME_CHARS = 120

    private val ILLEGAL_FS_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val SAFE_EXT = Regex("""[a-z0-9]{2,6}""")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val batchMutex = Mutex()

    enum class Outcome { EXPORTED, ALREADY_EXISTS, MISSING_SOURCE, FAILED }

    data class SingleResult(
        val outcome: Outcome,
        val fileName: String,
        val destination: String,
        val error: String? = null,
    )

    data class BatchResult(
        val exported: Int,
        val skipped: Int,
        val failed: Int,
        val destination: String,
        val busy: Boolean = false,
    )

    data class Progress(
        val done: Int,
        val total: Int,
        val exported: Int,
        val skipped: Int,
        val failed: Int,
    )

    /** Live batch export progress (null when idle); observed by Settings and Downloads UI. */
    var progress by mutableStateOf<Progress?>(null)
        private set

    /** Builds a clean, FAT32/exFAT/Android-safe filename (`Artist - Title.ext`) preserving audio extension. */
    fun fileNameFor(track: OfflineTrack): String {
        val ext = extensionOf(track.file)
        val artist = sanitizeSegment(track.artist)
        val title = sanitizeSegment(track.title)
        val rawBase = when {
            artist.isNotBlank() && title.isNotBlank() -> "$artist - $title"
            title.isNotBlank() -> title
            artist.isNotBlank() -> artist
            else -> sanitizeSegment(track.trackId).ifBlank { "track" }
        }
        val base = rawBase.take(MAX_BASE_NAME_CHARS).trim().trimEnd('.').ifBlank { "track" }
        return "$base.$ext"
    }

    internal fun extensionOf(fileName: String): String {
        val raw = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return if (raw.matches(SAFE_EXT)) raw else "flac"
    }

    internal fun sanitizeSegment(raw: String): String =
        raw.replace(ILLEGAL_FS_CHARS, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .trim('.')

    internal fun mimeTypeFor(ext: String): String = when (ext.lowercase(Locale.US)) {
        "flac" -> "audio/flac"
        "m4a", "mp4", "aac" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "wav" -> "audio/wav"
        else -> "audio/*"
    }

    /** Picks a MIME type matching Android's `MimeTypeMap` so SAF providers do not double-append extensions. */
    internal fun safMimeTypeFor(ext: String): String {
        val lower = ext.lowercase(Locale.US)
        return runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(lower) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: mimeTypeFor(lower)
    }

    /** Formats a SAF `OpenDocumentTree` URI into a readable label (e.g. `SD card (1234-5678) / Music`). */
    fun displayNameForTreeUri(uri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?: uri.lastPathSegment
            ?: return uri.toString()
        val colon = docId.indexOf(':')
        if (colon < 0) return docId.ifBlank { uri.toString() }
        val volume = docId.substring(0, colon)
        val rel = docId.substring(colon + 1).trim('/')
        val rootLabel = when {
            volume.equals("primary", ignoreCase = true) -> "Internal storage"
            volume.equals("home", ignoreCase = true) -> "Documents"
            volume.isNotBlank() -> "SD card ($volume)"
            else -> ""
        }
        return when {
            rootLabel.isNotBlank() && rel.isNotBlank() -> "$rootLabel / $rel"
            rootLabel.isNotBlank() -> rootLabel
            rel.isNotBlank() -> rel
            else -> uri.toString()
        }
    }

    /**
     * Background auto-export called right after a track finishes downloading. Failures are logged
     * and swallowed so offline playback is never disrupted if an SD card is unmounted.
     */
    fun autoExportIfEnabled(context: Context, track: OfflineTrack) {
        if (!DownloadExportPref.autoSave) return
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                val res = exportTrack(appCtx, track)
                if (res.outcome == Outcome.FAILED) {
                    Log.w(TAG, "auto-export failed for ${track.title}: ${res.error}")
                }
            }.onFailure { t ->
                if (t is CancellationException) throw t
                Log.w(TAG, "auto-export error for ${track.title}: ${t.message}")
            }
        }
    }

    /** Exports a single [track] to [treeUriOverride], or to the user's configured destination. */
    suspend fun exportTrack(
        context: Context,
        track: OfflineTrack,
        treeUriOverride: Uri? = null,
        skipExisting: Boolean = true,
    ): SingleResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val src = OfflineStore.audioFile(track)
        val fileName = fileNameFor(track)
        val targetTree = resolveTreeUri(appCtx, treeUriOverride)
        val destination = targetTree?.let(::displayNameForTreeUri)
            ?: appCtx.getString(R.string.download_export_default_folder)
        if (!src.isFile) {
            return@withContext SingleResult(Outcome.MISSING_SOURCE, fileName, destination, "source file missing")
        }
        exportOne(appCtx, track, src, fileName, targetTree, destination, existingNames = null, skipExisting = skipExisting)
    }

    /** Exports all [tracks] sequentially, skipping files already saved, and reporting live [progress]. */
    suspend fun exportAll(
        context: Context,
        tracks: List<OfflineTrack>,
        treeUriOverride: Uri? = null,
    ): BatchResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val targetTree = resolveTreeUri(appCtx, treeUriOverride)
        val destination = targetTree?.let(::displayNameForTreeUri)
            ?: appCtx.getString(R.string.download_export_default_folder)
        if (!batchMutex.tryLock()) {
            return@withContext BatchResult(0, 0, 0, destination, busy = true)
        }
        try {
            val total = tracks.size
            if (total == 0) return@withContext BatchResult(0, 0, 0, destination)
            var exported = 0
            var skipped = 0
            var failed = 0
            progress = Progress(0, total, 0, 0, 0)
            // Cache existing directory entries once per batch so large libraries avoid O(N^2) queries.
            val existing = if (targetTree != null) {
                listExistingTreeNames(appCtx, targetTree)
            } else {
                listExistingMediaStoreNames(appCtx)
            }
            for ((idx, track) in tracks.withIndex()) {
                val src = OfflineStore.audioFile(track)
                val fileName = fileNameFor(track)
                val res = if (!src.isFile) {
                    SingleResult(Outcome.MISSING_SOURCE, fileName, destination, "missing")
                } else {
                    exportOne(appCtx, track, src, fileName, targetTree, destination, existingNames = existing, skipExisting = true)
                }
                when (res.outcome) {
                    Outcome.EXPORTED -> {
                        exported++
                        existing?.add(fileName.lowercase(Locale.US))
                    }
                    Outcome.ALREADY_EXISTS -> skipped++
                    Outcome.MISSING_SOURCE, Outcome.FAILED -> failed++
                }
                progress = Progress(idx + 1, total, exported, skipped, failed)
            }
            BatchResult(exported, skipped, failed, destination)
        } finally {
            progress = null
            batchMutex.unlock()
        }
    }

    private fun resolveTreeUri(context: Context, override: Uri?): Uri? {
        if (override != null) return override
        val raw = DownloadExportPref.treeUri.takeIf { it.isNotBlank() } ?: return null
        return if (DownloadExportPref.hasValidTreePermission(context)) Uri.parse(raw) else null
    }

    private fun exportOne(
        context: Context,
        track: OfflineTrack,
        src: File,
        fileName: String,
        targetTree: Uri?,
        destination: String,
        existingNames: MutableSet<String>?,
        skipExisting: Boolean,
    ): SingleResult = try {
        val ext = extensionOf(track.file)
        val outcome = if (targetTree != null) {
            exportToSafTree(context, src, fileName, ext, targetTree, existingNames, skipExisting)
        } else {
            exportToMediaStore(context, track, src, fileName, ext, existingNames, skipExisting)
        }
        SingleResult(outcome, fileName, destination)
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Log.w(TAG, "export failed for $fileName: ${t.message}")
        SingleResult(Outcome.FAILED, fileName, destination, t.message ?: t.javaClass.simpleName)
    }

    private fun exportToMediaStore(
        context: Context,
        track: OfflineTrack,
        src: File,
        fileName: String,
        ext: String,
        existingNames: Set<String>?,
        skipExisting: Boolean,
    ): Outcome {
        if (skipExisting) {
            val already = existingNames?.contains(fileName.lowercase(Locale.US))
                ?: mediaStoreContains(context, fileName)
            if (already) return Outcome.ALREADY_EXISTS
        }
        val cr = context.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeTypeFor(ext))
            put(MediaStore.MediaColumns.RELATIVE_PATH, DEFAULT_RELATIVE_PATH)
            if (track.title.isNotBlank()) put(MediaStore.Audio.Media.TITLE, track.title)
            if (track.artist.isNotBlank()) put(MediaStore.Audio.Media.ARTIST, track.artist)
            if (track.album.isNotBlank()) put(MediaStore.Audio.Media.ALBUM, track.album)
            put(MediaStore.Audio.Media.IS_MUSIC, if (track.isEpisode) 0 else 1)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val itemUri = cr.insert(collection, values) ?: throw IOException("MediaStore insert returned null")
        try {
            val out: OutputStream = cr.openOutputStream(itemUri, "w")
                ?: throw IOException("could not open MediaStore stream")
            out.use { OfflineCrypto.decryptTo(context, src, it) }
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            cr.update(itemUri, ready, null, null)
            return Outcome.EXPORTED
        } catch (t: Throwable) {
            runCatching { cr.delete(itemUri, null, null) }
            throw t
        }
    }

    private fun mediaStoreContains(context: Context, fileName: String): Boolean {
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relSlash = "$DEFAULT_RELATIVE_PATH/"
        return runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND (${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?)",
                arrayOf(fileName, relSlash, DEFAULT_RELATIVE_PATH),
                null,
            )?.use { c ->
                val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                while (c.moveToNext()) {
                    if (sizeCol < 0 || c.getLong(sizeCol) > 0L) return@use true
                }
                false
            } ?: false
        }.getOrDefault(false)
    }

    private fun listExistingMediaStoreNames(context: Context): MutableSet<String>? {
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relSlash = "$DEFAULT_RELATIVE_PATH/"
        return runCatching {
            val names = HashSet<String>()
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(relSlash, DEFAULT_RELATIVE_PATH),
                null,
            )?.use { c ->
                val nameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                while (c.moveToNext()) {
                    val name = if (nameCol >= 0) c.getString(nameCol) else null
                    val size = if (sizeCol >= 0) c.getLong(sizeCol) else 1L
                    if (!name.isNullOrBlank() && size > 0L) names.add(name.lowercase(Locale.US))
                }
            }
            names
        }.getOrNull()
    }

    private fun exportToSafTree(
        context: Context,
        src: File,
        fileName: String,
        ext: String,
        treeUri: Uri,
        existingNames: Set<String>?,
        skipExisting: Boolean,
    ): Outcome {
        if (skipExisting) {
            val names = existingNames ?: listExistingTreeNames(context, treeUri)
            if (names != null && names.contains(fileName.lowercase(Locale.US))) {
                return Outcome.ALREADY_EXISTS
            }
        }
        val cr = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val createdUri = DocumentsContract.createDocument(cr, parentDocUri, safMimeTypeFor(ext), fileName)
            ?: throw IOException("could not create document in chosen folder")
        try {
            val out: OutputStream = cr.openOutputStream(createdUri, "w")
                ?: throw IOException("could not open document output stream")
            out.use { OfflineCrypto.decryptTo(context, src, it) }
            return Outcome.EXPORTED
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, createdUri) }
            throw t
        }
    }

    private fun listExistingTreeNames(context: Context, treeUri: Uri): MutableSet<String>? = runCatching {
        val cr = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val names = HashSet<String>()
        cr.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE),
            null,
            null,
            null,
        )?.use { c ->
            val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (c.moveToNext()) {
                val name = if (nameCol >= 0) c.getString(nameCol) else null
                val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else 1L
                if (!name.isNullOrBlank() && size > 0L) names.add(name.lowercase(Locale.US))
            }
        }
        names
    }.getOrNull()

    /** Formats a user-facing toast message for a completed [BatchResult]. */
    fun batchMessage(context: Context, res: BatchResult): String = when {
        res.busy -> context.getString(R.string.download_export_in_progress)
        res.exported > 0 && res.failed == 0 ->
            context.getString(R.string.download_export_done_count, res.exported, res.destination)
        res.exported > 0 ->
            context.getString(R.string.download_export_done_partial, res.exported, res.failed, res.destination)
        res.skipped > 0 && res.failed == 0 ->
            context.getString(R.string.download_export_all_already_saved, res.destination)
        else -> context.getString(R.string.download_export_failed)
    }

    /** Formats a user-facing toast message for a completed [SingleResult]. */
    fun singleMessage(context: Context, res: SingleResult): String = when (res.outcome) {
        Outcome.EXPORTED -> context.getString(R.string.download_export_saved_one, res.fileName, res.destination)
        Outcome.ALREADY_EXISTS -> context.getString(R.string.download_export_already_saved_one, res.destination)
        Outcome.MISSING_SOURCE, Outcome.FAILED -> context.getString(R.string.download_export_failed)
    }

    /** Runs a single-track export on the app-lifetime IO scope (survives sheet dismissal) and toasts the outcome. */
    fun exportTrackAsync(context: Context, track: OfflineTrack, treeUriOverride: Uri? = null) {
        val appCtx = context.applicationContext
        scope.launch {
            val res = exportTrack(appCtx, track, treeUriOverride = treeUriOverride)
            val msg = singleMessage(appCtx, res)
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Runs a batch export on the app-lifetime IO scope (survives screen navigation) and toasts the summary. */
    fun exportAllAsync(context: Context, tracks: List<OfflineTrack>, treeUriOverride: Uri? = null) {
        val appCtx = context.applicationContext
        scope.launch {
            val res = exportAll(appCtx, tracks, treeUriOverride = treeUriOverride)
            val msg = batchMessage(appCtx, res)
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
