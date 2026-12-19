/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.danyfy.engine.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.LibraryOrder
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.LocalFilesPref
import com.music.spotui.radio.RadioFeaturePref
import com.music.spotui.ui.screens.LOCAL_PLAYLIST_PREFIX
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Adds the device's own rows and sorts the library on a worker when its inputs change. */
@Composable
internal fun rememberLibraryRootRows(entries: Response<List<LibraryEntry>>): Pair<List<LibraryEntry>, Int>? {
    if (entries is Response.Loading) return null

    val base = (entries as? Response.Success)?.data.orEmpty()
    val likedName = stringResource(R.string.collection_liked_songs_title)
    val packageName = LocalContext.current.packageName
    val localSubtitle = stringResource(R.string.assisted_curation_search_playlist) + " • " +
        stringResource(R.string.local_playlist_subtitle)
    val folders = listOfNotNull(
        if (LocalFilesPref.shown) LibraryEntry(
            Api.HomeCache.LOCAL_FILES_ID, stringResource(R.string.local_files_title), "",
            "android.resource://$packageName/drawable/local_files_cover", isPlaylist = true,
        ) else null,
        if (RadioFeaturePref.on) LibraryEntry(
            RadioFeaturePref.LIBRARY_ENTRY_ID, stringResource(R.string.live_radio_title), "",
            "android.resource://$packageName/drawable/live_radio_cover", isPlaylist = true,
        ) else null,
        if (OfflineStore.tracks.isNotEmpty() || OfflineDownloader.requests.isNotEmpty()) LibraryEntry(
            Api.HomeCache.DOWNLOADS_ID, stringResource(R.string.collection_downloaded), "", "", isPlaylist = true,
        ) else null,
    )
    val localPlaylists = LocalPlaylists.list()
    val sort = LibraryOrder.sort
    val version = LibraryOrder.version
    return produceState<Pair<List<LibraryEntry>, Int>?>(
        null, base, likedName, folders, localSubtitle, localPlaylists, sort, version,
    ) {
        value = withContext(Dispatchers.Default) {
            val at = base.indexOfFirst { it.spotifyId == Api.HomeCache.LIKED_SONGS_ID } + 1
            val rows = buildList {
                addAll(base.take((at - 1).coerceAtLeast(0)))
                if (at > 0) add(base[at - 1].copy(name = likedName, subtitle = ""))
                addAll(folders)
                localPlaylists.forEach {
                    add(LibraryEntry(LOCAL_PLAYLIST_PREFIX + it.id, it.name, localSubtitle, "", isPlaylist = true))
                }
                addAll(base.drop(at))
            }
            val pinned = at + folders.size
            LibraryOrder.arrange(rows, sort, LibraryOrder.custom(LibraryOrder.ROOT), pinned) to pinned
        }
    }.value
}
