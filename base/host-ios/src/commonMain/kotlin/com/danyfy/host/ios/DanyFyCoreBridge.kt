// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.danyfy.host.ios

import com.danyfy.api.LocalFolderRules
import com.danyfy.api.PlaybackCapabilities

/**
 * Swift-friendly entry points exported inside `DanyFyCore.xcframework`.
 *
 * Keeps iOS native Swift bridges (`SpotifyAppRemoteBackend`, `AvFoundationLocalPlayer`,
 * `IosLocalFilesProvider`) aligned with DanyFy's shared Kotlin rules from Phase 1 onward.
 */
object DanyFyIosCore {
    const val REDIRECT_URI = "danyfy://spotify-login-callback"
    const val DEFAULT_BUNDLE_ID = "com.danyfy.ios"

    /** Capabilities matching Spotify's official iOS App Remote SDK on a Free account. */
    fun freeAppRemoteCapabilities(
        canSkipNext: Boolean,
        canSkipPrevious: Boolean,
        canSeek: Boolean,
        canToggleShuffle: Boolean,
        canToggleRepeat: Boolean,
    ): PlaybackCapabilities = PlaybackCapabilities(
        canPlayOnDemand = false,
        canSkipNext = canSkipNext,
        canSkipPrevious = canSkipPrevious,
        canSeek = canSeek,
        canToggleShuffle = canToggleShuffle,
        canToggleRepeat = canToggleRepeat,
        requiresOfficialSpotifyApp = true,
    )

    fun folderDisplayName(relativePath: String, rootLabel: String): String =
        LocalFolderRules.displayName(relativePath, rootLabel)

    fun folderRelativeSubtitle(relativePath: String): String =
        LocalFolderRules.relativeSubtitle(relativePath)
}
