// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.danyfy.api

import kotlinx.coroutines.flow.StateFlow

/** Connection status for a modular [SpotifyPlaybackBackend]. */
sealed interface BackendConnection {
    data object Disconnected : BackendConnection
    data object Connecting : BackendConnection
    data class Connected(val backendName: String, val capabilities: PlaybackCapabilities) : BackendConnection
    data class Error(val message: String, val requiresSpotifyAppInstall: Boolean = false) : BackendConnection
}

/**
 * Runtime capabilities reported by the active playback backend.
 *
 * On iOS via Spotify's official App Remote SDK, Spotify Free accounts support authentication,
 * real-time playback state, play/pause, shuffle, and limited skips, while direct on-demand
 * arbitrary track URI playback requires Premium on Spotify's side. Surfacing these flags keeps
 * the UI honest and lets future backends upgrade capabilities without changing any UI code.
 */
data class PlaybackCapabilities(
    val canPlayOnDemand: Boolean = true,
    val canSkipNext: Boolean = true,
    val canSkipPrevious: Boolean = true,
    val canSeek: Boolean = true,
    val canToggleShuffle: Boolean = true,
    val canToggleRepeat: Boolean = true,
    val requiresOfficialSpotifyApp: Boolean = false,
)

/**
 * Modular Spotify playback backend contract shared across platforms.
 *
 * - Android uses the existing Spotify Web Player / `:engine` backend.
 * - iOS uses Spotify's official `SpotifyiOS` App Remote SDK (`SpotifyAppRemoteBackend`).
 * - Independent local files, downloads, radio, and extension audio play through each platform's
 *   local player (`Media3` on Android, `AVFoundation` on iOS) without touching this backend.
 */
interface SpotifyPlaybackBackend {
    val id: String
    val connection: StateFlow<BackendConnection>
    val state: StateFlow<PlayerState?>

    suspend fun connect()
    suspend fun disconnect()
    suspend fun play(contextUri: Uri, trackUri: Uri? = null, shuffle: Boolean = false)
    suspend fun pause()
    suspend fun resume()
    suspend fun seek(positionMs: Long)
    suspend fun next()
    suspend fun previous()
    suspend fun setShuffle(on: Boolean)
    suspend fun setRepeat(mode: Repeat)
}

/** Pure KMP folder-grouping rules shared by Android and iOS Local Files screens. */
object LocalFolderRules {
    data class FolderEntry<T>(
        val path: String,
        val name: String,
        val relativePath: String,
        val items: List<T>,
    ) {
        val count: Int get() = items.size
    }

    fun displayName(path: String, rootLabel: String): String {
        val trimmed = path.trim().trim('/')
        return if (trimmed.isBlank()) rootLabel else trimmed.substringAfterLast('/')
    }

    fun relativeSubtitle(path: String): String {
        val trimmed = path.trim().trim('/')
        return if (trimmed.contains('/')) trimmed else ""
    }

    fun <T> group(items: List<T>, rootLabel: String, folderOf: (T) -> String): List<FolderEntry<T>> {
        if (items.isEmpty()) return emptyList()
        return items
            .groupBy(folderOf)
            .map { (rawPath, list) ->
                FolderEntry(
                    path = rawPath,
                    name = displayName(rawPath, rootLabel),
                    relativePath = relativeSubtitle(rawPath),
                    items = list,
                )
            }
            .sortedWith(
                compareBy<FolderEntry<T>>(
                    { it.path.trim().trim('/').isBlank() },
                    { it.name.lowercase() },
                    { it.path.lowercase() },
                ),
            )
    }
}
