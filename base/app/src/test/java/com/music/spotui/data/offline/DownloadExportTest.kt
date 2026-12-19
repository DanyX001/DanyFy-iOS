// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.music.spotui.data.offline

import android.app.Application
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.di.Graph
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DownloadExportTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Graph.init(app)
    }

    private fun track(
        id: String = "trk123",
        title: String = "Starboy",
        artist: String = "The Weeknd",
        file: String = "trk123.flac",
    ) = OfflineTrack(
        trackId = id,
        title = title,
        artist = artist,
        album = "Starboy",
        albumId = "alb1",
        durationMs = 230_000L,
        coverUrl = "",
        file = file,
        cover = "",
        source = "FLAC",
        verified = true,
        bytes = 10_000L,
        addedAt = 1L,
    )

    @Test
    fun fileNameForBuildsCleanSdCardSafeNamesAndPreservesExtension() {
        assertEquals(
            "The Weeknd - Starboy.flac",
            DownloadExport.fileNameFor(track()),
        )
        assertEquals(
            "AC DC - Back In Black.m4a",
            DownloadExport.fileNameFor(track(artist = "AC/DC", title = "Back:In*Black?", file = "abc.M4A")),
        )
        assertEquals(
            "Only Title.mp3",
            DownloadExport.fileNameFor(track(artist = "   ", title = "Only Title...", file = "abc.mp3")),
        )
        // Very long titles are bounded cleanly for FAT32/exFAT SD card paths.
        val longName = DownloadExport.fileNameFor(track(artist = "Artist", title = "A".repeat(200), file = "id.flac"))
        assertTrue(longName.endsWith(".flac"))
        assertTrue(longName.removeSuffix(".flac").length <= 120)
        // Invalid extension falls back to flac.
        assertEquals("Artist - Song.flac", DownloadExport.fileNameFor(track(artist = "Artist", title = "Song", file = "noext")))
    }

    @Test
    fun displayNameForTreeUriFormatsInternalAndSdCardPaths() {
        val internal = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Music/DanyFy")
        assertEquals("Internal storage / Music/DanyFy", DownloadExport.displayNameForTreeUri(internal))

        val sdMusic = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "1A2B-3C4D:Music")
        assertEquals("SD card (1A2B-3C4D) / Music", DownloadExport.displayNameForTreeUri(sdMusic))

        val sdRoot = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "1A2B-3C4D:")
        assertEquals("SD card (1A2B-3C4D)", DownloadExport.displayNameForTreeUri(sdRoot))
    }

    @Test
    fun mimeTypesCoverAllOfflineAudioFormats() {
        assertEquals("audio/flac", DownloadExport.mimeTypeFor("flac"))
        assertEquals("audio/mp4", DownloadExport.mimeTypeFor("m4a"))
        assertEquals("audio/mpeg", DownloadExport.mimeTypeFor("mp3"))
        assertEquals("audio/ogg", DownloadExport.mimeTypeFor("ogg"))
        assertEquals("audio/opus", DownloadExport.mimeTypeFor("opus"))
    }

    @Test
    fun decryptToRoundTripsEncryptedAndPlainAudioFiles() {
        val dir = File(app.cacheDir, "export-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            // Seed a deterministic in-memory AES key for Robolectric (no AndroidKeyStore daemon).
            val keyField = OfflineCrypto::class.java.getDeclaredField("key").apply { isAccessible = true }
            val testKey = SecretKeySpec(ByteArray(32) { (it * 7 + 3).toByte() }, "AES")
            keyField.set(OfflineCrypto, testKey)

            // 1) Multi-chunk encrypted file (> 256 KB buffer size) decrypts bit-for-bit.
            val payload = ByteArray(310_000) { (it * 31 + 17).toByte() }
            val plainFile = File(dir, "plain.flac").apply { writeBytes(payload) }
            val encFile = File(dir, "enc.flac")
            OfflineCrypto.encrypt(app, plainFile, encFile)
            assertTrue(OfflineCrypto.isEncrypted(encFile))
            assertFalse(encFile.readBytes().contentEquals(payload))

            val decrypted = ByteArrayOutputStream()
            OfflineCrypto.decryptTo(app, encFile, decrypted)
            assertArrayEquals(payload, decrypted.toByteArray())

            // 2) Legacy unencrypted file copies verbatim.
            val legacyOut = ByteArrayOutputStream()
            OfflineCrypto.decryptTo(app, plainFile, legacyOut)
            assertArrayEquals(payload, legacyOut.toByteArray())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadExportPrefPersistsAutoSaveAndCustomFolder() {
        DownloadExportPref.setAutoSave(app, true)
        assertTrue(DownloadExportPref.autoSave)
        DownloadExportPref.setAutoSave(app, false)
        assertFalse(DownloadExportPref.autoSave)

        val sdUri = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "99AA-BBCC:MySongs")
        DownloadExportPref.setTreeUri(app, sdUri)
        assertEquals(sdUri.toString(), DownloadExportPref.treeUri)
        assertEquals("SD card (99AA-BBCC) / MySongs", DownloadExportPref.activeDestinationLabel(app))

        DownloadExportPref.setTreeUri(app, null)
        assertEquals("", DownloadExportPref.treeUri)
        assertEquals("Music/DanyFy", DownloadExportPref.activeDestinationLabel(app))
    }

    @Test
    fun batchAndSingleMessagesFormatCleanly() {
        val exported = DownloadExport.SingleResult(DownloadExport.Outcome.EXPORTED, "A - B.flac", "Music/DanyFy")
        assertTrue(DownloadExport.singleMessage(app, exported).contains("A - B.flac"))
        assertTrue(DownloadExport.singleMessage(app, exported).contains("Music/DanyFy"))

        val batch = DownloadExport.BatchResult(exported = 5, skipped = 2, failed = 0, destination = "SD card (1234-5678) / Music")
        val msg = DownloadExport.batchMessage(app, batch)
        assertTrue(msg.contains("5"))
        assertTrue(msg.contains("SD card (1234-5678) / Music"))
    }
}
