package com.music.spotui.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.di.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Settings > Storage: what the app keeps in its cache folder, shown and emptied there. The media
 * cache holds streamed audio and Canvas videos. Glide's covers are cached separately.
 * Downloads are counted apart ([com.music.spotui.data.offline.OfflineStore]).
 */
object AppStorage {
    private const val PREFS = "danyfy_prefs"
    private const val KEY_MEDIA_MB = "media_cache_mb"
    private const val MEDIA_DEFAULT_MB = 256
    private const val RETIRED_ANALYSIS_DIR = "automix4"

    /**
     * The sizes offered for the media cache, in MB. 256 MB unless chosen: it holds the songs the
     * extensions stream (the next one read whole ahead), and a lossless song is 30 to 40 MB.
     */
    val MEDIA_CACHE_CHOICES = listOf(64, 256, 512, 1024)

    private fun readSavedMediaCacheMb(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, 0).getInt(KEY_MEDIA_MB, MEDIA_DEFAULT_MB)
            .takeIf { it in MEDIA_CACHE_CHOICES } ?: MEDIA_DEFAULT_MB

    /** The media cache's size as chosen, in MB (Compose state). */
    var mediaCacheMb by mutableStateOf(
        if (Graph.isInitialized) readSavedMediaCacheMb(Graph.app) else MEDIA_DEFAULT_MB
    )
        private set

    /** The size the open cache was given (null before its first use): the cache is sized once, so a change applies at the next start. */
    var mediaCacheMbOpen by mutableStateOf<Int?>(null)
        private set

    fun chooseMediaCacheMb(mb: Int) {
        mediaCacheMb = mb
        if (Graph.isInitialized) {
            Graph.app.getSharedPreferences(PREFS, 0).edit().putInt(KEY_MEDIA_MB, mb).apply()
        }
    }

    /** The media cache's limit in bytes, read once when the cache is opened. */
    fun mediaCacheLimit(context: Context? = null): Long {
        val mb = if (Graph.isInitialized) {
            mediaCacheMb
        } else {
            context?.let(::readSavedMediaCacheMb) ?: mediaCacheMb
        }
        mediaCacheMbOpen = mb
        return mb * 1024L * 1024
    }

    /** What each part takes, in bytes. */
    class Usage(val media: Long, val images: Long, private val retiredAnalysis: Long) {
        val caches get() = media + images + retiredAnalysis
    }

    suspend fun usage(context: Context): Usage = withContext(Dispatchers.IO) {
        Usage(
            media = size(File(context.cacheDir, "media")) +
                size(File(context.cacheDir, com.music.spotui.ui.components.CanvasPlayer.CACHE_DIR)),
            images = size(File(context.cacheDir, com.bumptech.glide.load.engine.cache.DiskCache.Factory.DEFAULT_DISK_CACHE_DIR)),
            retiredAnalysis = size(File(context.filesDir, RETIRED_ANALYSIS_DIR)) +
                size(File(context.cacheDir, RETIRED_ANALYSIS_DIR)),
        )
    }

    /** Clears the caches, then drops the covers held in memory on the main thread. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun clearCaches(context: Context) {
        withContext(Dispatchers.IO) {
            // Through the cache itself: it keeps an index of its files (a video playing finishes from its buffer).
            runCatching {
                val media = com.music.spotui.di.SongPlayer.mediaCache(context.applicationContext)
                media.keys.toList().forEach { runCatching { media.removeResource(it) } }
            }
            runCatching { com.music.spotui.ui.components.CanvasPlayer.clearCache(context.applicationContext) }
            runCatching { com.bumptech.glide.Glide.get(context).clearDiskCache() }
            runCatching { File(context.filesDir, RETIRED_ANALYSIS_DIR).deleteRecursively() }
            runCatching { File(context.cacheDir, RETIRED_ANALYSIS_DIR).deleteRecursively() }
        }
        withContext(Dispatchers.Main) { runCatching { com.bumptech.glide.Glide.get(context).clearMemory() } }
    }

    private fun size(dir: File): Long = runCatching { dir.walk().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
}
