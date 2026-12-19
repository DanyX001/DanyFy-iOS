// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.music.spotui.data.local

import android.app.Application
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalMusicFoldersTest {

    private fun track(id: Long, title: String, folder: String) = LocalTrack(
        id = id,
        uri = Uri.parse("content://media/external/audio/media/$id"),
        title = title,
        artist = "Artist $id",
        album = "Album $id",
        durationMs = 180_000L,
        artUri = Uri.EMPTY,
        folder = folder,
    )

    @Test
    fun folderDisplayNameAndSubtitleHandleNestedTopLevelAndRoot() {
        assertEquals("DanyFy", LocalMusic.folderDisplayName("Music/DanyFy/", "Device storage"))
        assertEquals("Music/DanyFy", LocalMusic.folderRelativeSubtitle("Music/DanyFy/"))

        assertEquals("Music", LocalMusic.folderDisplayName("Music/", "Device storage"))
        assertEquals("", LocalMusic.folderRelativeSubtitle("Music/"))

        assertEquals("Device storage", LocalMusic.folderDisplayName("", "Device storage"))
        assertEquals("", LocalMusic.folderRelativeSubtitle(""))

        assertEquals("Device storage", LocalMusic.folderDisplayName(" / ", "Device storage"))
        assertEquals("", LocalMusic.folderRelativeSubtitle(" / "))
    }

    @Test
    fun folderGroupsSortsAlphabeticallyWithRootLastAndPreservesTrackOrder() {
        val tracks = listOf(
            track(1, "Alpha", ""),
            track(2, "Bravo", "Music/DanyFy/"),
            track(3, "Charlie", "Music/"),
            track(4, "Delta", "Music/DanyFy/"),
            track(5, "Echo", "Download/"),
            track(6, "Foxtrot", "Music/Favorites/"),
            track(7, "Golf", "Download/Favorites/"),
        )

        val groups = LocalMusic.folderGroups(tracks, rootLabel = "Device storage")

        assertEquals(
            listOf("Music/DanyFy/", "Download/", "Download/Favorites/", "Music/Favorites/", "Music/", ""),
            groups.map { it.path },
        )
        assertEquals(
            listOf("DanyFy", "Download", "Favorites", "Favorites", "Music", "Device storage"),
            groups.map { it.name },
        )
        assertEquals(
            listOf("Music/DanyFy", "", "Download/Favorites", "Music/Favorites", "", ""),
            groups.map { it.relativePath },
        )

        val danyfy = groups.first()
        assertEquals(2, danyfy.count)
        assertEquals(listOf(2L, 4L), danyfy.tracks.map { it.id })
    }

    @Test
    fun folderGroupsEmptyListReturnsEmpty() {
        assertTrue(LocalMusic.folderGroups(emptyList(), "Device storage").isEmpty())
    }

    @Test
    fun contextUrisAreDistinctPerScope() {
        val folderA = LocalMusic.folderContextUri("Music/DanyFy/")
        val folderB = LocalMusic.folderContextUri("Download/")
        assertNotEquals(LocalMusic.CONTEXT_URI_ALL, folderA)
        assertNotEquals(folderA, folderB)
    }
}
