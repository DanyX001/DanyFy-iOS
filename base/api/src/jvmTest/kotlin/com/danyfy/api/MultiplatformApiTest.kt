// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.danyfy.api

import com.danyfy.api.account.SignedOut
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class MultiplatformApiTest {
    @Test
    fun localFileDecodesUtf8AndPreservesMalformedEscapes() {
        val track = LocalFile.track("spotify:local:Artist+%C8%99:Album+One:Track%3A+%D0%9F%D1%80%D0%B8%D0%B2%D0%B5%D1%82:215")
        assertNotNull(track)
        assertEquals("Artist ș", track!!.artists.first().name)
        assertEquals("Album One", track.album?.name)
        assertEquals("Track: Привет", track.name)
        assertEquals(215_000L, track.durationMs)

        val fallback = LocalFile.track("spotify:local:Bad%ZZ:Alb:Title:60")
        assertEquals("Bad%ZZ", fallback!!.artists.first().name)
    }

    @Test
    fun localFolderRulesSortAndDisambiguateSubfolders() {
        val grouped = LocalFolderRules.group(
            items = listOf("" to "RootSong", "Music/DanyFy/" to "A", "Music/" to "B", "Download/DanyFy/" to "C"),
            rootLabel = "On My iPhone",
            folderOf = { it.first },
        )
        assertEquals(listOf("Download/DanyFy/", "Music/DanyFy/", "Music/", ""), grouped.map { it.path })
        assertEquals(listOf("DanyFy", "DanyFy", "Music", "On My iPhone"), grouped.map { it.name })
        assertEquals(listOf("Download/DanyFy", "Music/DanyFy", "", ""), grouped.map { it.relativePath })
    }

    @Test
    fun signedOutRemainsIoExceptionOnJvm() {
        val ex: Throwable = SignedOut("spotify")
        assertTrue(ex is IOException)
    }
}
