/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.matchesFind
import com.music.spotui.ui.components.withRowKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Filter and sort long lists away from layout. Publish the rows and their matching keys together. */
@Composable
internal fun rememberContextTrackRows(
    page: ContextPageModel,
    find: String,
    sort: TrackOrder,
    reordering: Boolean,
): Pair<List<SongsModel>, List<String>> {
    val shown = remember(page.uri) { mutableStateOf<Pair<List<SongsModel>, List<String>>>(emptyList<SongsModel>() to emptyList()) }
    val liked = page.type == "liked" || page.type == "liked-artist"
    val findable = page.type == "liked" || page.type == "playlist"
    LaunchedEffect(page.uri, page.tracks, liked, findable, find, sort, reordering) {
        snapshotFlow { if (liked) SongPlayer.library.toMap() else emptyMap() }.collectLatest { saved ->
            shown.value = withContext(Dispatchers.Default) {
                val available = if (liked) page.tracks.filter { saved["spotify:track:${it.spotifyTrackId}"] != false }
                    else page.tracks
                val found = if (findable && find.isNotBlank()) {
                    available.filter { matchesFind(find, it.title, it.singer, it.album) }
                } else available
                val ordered = if (findable) sort.apply(found) else found
                withRowKeys(ordered) { if (reordering) PlaylistReorder.key(it) else it.id.toString() }
            }
        }
    }
    return shown.value
}
