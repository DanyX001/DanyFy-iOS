package com.music.spotui.extensions

import com.danyfy.extensions.ActionRequest
import com.danyfy.extensions.Catalog
import com.danyfy.extensions.Manifest
import com.music.spotui.pass.PassAndroid
import com.music.spotui.ui.screens.isValidExtensionUrlInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionDevicePolicyTest {

    private fun entry(
        id: String,
        name: String,
        tags: List<String> = emptyList(),
        category: String = "other",
    ) = Catalog.Entry(
        id = id,
        name = name,
        version = "1.0.0",
        versionCode = 1,
        author = "DanyFy",
        description = "$name description",
        url = "$id.zip",
        sha256 = "0".repeat(64),
        category = category,
        tags = tags,
    )

    private fun zipPackage(manifestJson: String, mainJs: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifestJson.toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("main.js"))
            zos.write(mainJs.toByteArray())
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun hapticsExtensionsArePhoneOnlyWhileOtherExtensionsWorkOnTv() {
        val beatHaptics = entry(
            id = "io.danyfy.beathaptics",
            name = "Beat Haptics",
            tags = listOf("haptics", "beats", "vibration"),
            category = "playback",
        )
        val customHapticsTag = entry(
            id = "io.example.vibe",
            name = "Vibe",
            tags = listOf("bass", "Vibration"),
        )
        val motionCanvas = entry(
            id = "io.danyfy.motioncanvas",
            name = "Motion Canvas",
            tags = listOf("canvas", "motion", "artwork"),
            category = "look",
        )
        val lyrics = entry(
            id = "io.example.lrclib",
            name = "Synced Lyrics",
            tags = listOf("lyrics"),
            category = "lyrics",
        )

        assertTrue(ExtensionDevicePolicy.isPhoneOnly(beatHaptics))
        assertTrue(ExtensionDevicePolicy.isPhoneOnly(customHapticsTag))
        assertFalse(ExtensionDevicePolicy.isPhoneOnly(motionCanvas))
        assertFalse(ExtensionDevicePolicy.isPhoneOnly(lyrics))

        // Custom script calling danyfy.haptics is also treated as phone-only even without tags.
        val scriptHapticsManifest = Manifest(
            id = "io.example.custombuzz",
            name = "Custom Buzz",
            version = "1.0.0",
            author = "Tester",
            actions = listOf(ActionRequest("playback.events", "Follow playback")),
        )
        assertTrue(ExtensionDevicePolicy.isPhoneOnly(scriptHapticsManifest, "danyfy.haptics.configure({ enabled: true });"))
        assertFalse(ExtensionDevicePolicy.isPhoneOnly(scriptHapticsManifest, "danyfy.on('track', function() {});"))

        // Filtering hides haptics extensions on TV, while keeping all on phone.
        val all = listOf(motionCanvas, beatHaptics, customHapticsTag, lyrics)
        assertEquals(all.map { it.id }, ExtensionDevicePolicy.filterForDevice(isTv = false, all).map { it.id })
        assertEquals(
            listOf("io.danyfy.motioncanvas", "io.example.lrclib"),
            ExtensionDevicePolicy.filterForDevice(isTv = true, all).map { it.id },
        )
    }

    @Test
    fun urlDialogAcceptsHttpsOfficialPortalAndRepoShorthand() {
        assertTrue(isValidExtensionUrlInput("https://example.com/ext.zip", allowRepoShorthand = false))
        assertTrue(isValidExtensionUrlInput("${ExtensionStore.OFFICIAL_PORTAL_URL}extensions/index.json", allowRepoShorthand = false))
        assertFalse(isValidExtensionUrlInput("http://example.com/ext.zip", allowRepoShorthand = true))
        assertFalse(isValidExtensionUrlInput("owner/repo", allowRepoShorthand = false))
        assertTrue(isValidExtensionUrlInput("owner/repo", allowRepoShorthand = true))
        assertTrue(isValidExtensionUrlInput("gitlab:group/ext", allowRepoShorthand = true))
        assertTrue(isValidExtensionUrlInput("codeberg:alice/ext", allowRepoShorthand = true))
    }

    @Test
    fun passTransferToTvStripsPhoneOnlyHapticsExtensionsAndKeepsTvExtensions() {
        val root = Files.createTempDirectory("pass-tv-ext").toFile()
        try {
            val beatZip = zipPackage(
                """{"id":"io.danyfy.beathaptics","name":"Beat Haptics","version":"1.1.1","versionCode":5,"apiVersion":1,"author":"DanyFy","actions":[{"name":"playback.events","why":"Sync beats"}],"tags":["haptics"]}""",
                "danyfy.haptics.configure({ enabled: true });",
            )
            val customHapticsZip = zipPackage(
                """{"id":"io.example.buzz","name":"Custom Buzz","version":"1.0.0","versionCode":1,"apiVersion":1,"author":"Tester","actions":[{"name":"playback.events","why":"Sync beats"}]}""",
                "danyfy.haptics.pulse(200);",
            )
            val canvasZip = zipPackage(
                """{"id":"io.danyfy.motioncanvas","name":"Motion Canvas","version":"1.0.7","versionCode":8,"apiVersion":1,"author":"DanyFy","actions":[{"name":"canvas.provide","why":"Looping art"}],"tags":["canvas"]}""",
                "danyfy.provideCanvas(function() { return null; });",
            )

            File(root, "io.danyfy.beathaptics").mkdirs()
            File(root, "io.danyfy.beathaptics/package.zip").writeBytes(beatZip)
            File(root, "io.example.buzz").mkdirs()
            File(root, "io.example.buzz/package.zip").writeBytes(customHapticsZip)
            File(root, "io.danyfy.motioncanvas").mkdirs()
            File(root, "io.danyfy.motioncanvas/package.zip").writeBytes(canvasZip)

            val initial = Registry(
                extensions = listOf(
                    InstalledExtension("io.danyfy.beathaptics", "Beat Haptics", "1.1.1", 5, "DanyFy", "sha1", setOf("playback.events"), enabled = true),
                    InstalledExtension("io.example.buzz", "Custom Buzz", "1.0.0", 1, "Tester", "sha2", setOf("playback.events"), enabled = true),
                    InstalledExtension("io.danyfy.motioncanvas", "Motion Canvas", "1.0.7", 8, "DanyFy", "sha3", setOf("canvas.provide"), enabled = true),
                ),
            )
            val regFile = File(root, "registry.json")
            Registry.write(regFile, initial)

            val removed = PassAndroid.stripPhoneOnlyExtensions(root)
            assertEquals(2, removed)

            val cleaned = Registry.read(regFile)
            assertNull(cleaned.find("io.danyfy.beathaptics"))
            assertNull(cleaned.find("io.example.buzz"))
            assertNotNull(cleaned.find("io.danyfy.motioncanvas"))
            assertFalse(File(root, "io.danyfy.beathaptics").exists())
            assertFalse(File(root, "io.example.buzz").exists())
            assertTrue(File(root, "io.danyfy.motioncanvas/package.zip").isFile)
        } finally {
            root.deleteRecursively()
        }
    }
}
