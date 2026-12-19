package com.music.spotui.extensions

import android.content.Context
import com.danyfy.extensions.Catalog
import com.danyfy.extensions.ExtensionPackage
import com.danyfy.extensions.Manifest
import com.music.spotui.ui.tv.Tv

/**
 * Device-capability rules for extensions.
 *
 * Beat Haptics (and any extension built around phone vibration/haptics) stays phone-only so
 * Android TV users never see, install, or run haptics extensions that do nothing on a TV and
 * would unnecessarily force PCM offload bypass.
 */
object ExtensionDevicePolicy {
    private val PHONE_ONLY_IDS = setOf(
        "io.danyfy.beathaptics",
    )

    private val PHONE_ONLY_TAGS = setOf(
        "haptics",
        "haptic",
        "vibration",
        "vibrate",
    )

    private val HAPTICS_SCRIPT_MARKERS = listOf(
        "danyfy.haptics",
        "spotui.haptics",
    )

    fun isPhoneOnly(
        id: String,
        tags: Collection<String> = emptyList(),
        script: String? = null,
    ): Boolean {
        val normId = id.trim().lowercase()
        if (normId in PHONE_ONLY_IDS) return true
        if (tags.any { it.trim().lowercase() in PHONE_ONLY_TAGS }) return true
        if (!script.isNullOrBlank() && HAPTICS_SCRIPT_MARKERS.any { script.contains(it) }) return true
        return false
    }

    fun isPhoneOnly(entry: Catalog.Entry): Boolean = isPhoneOnly(entry.id, entry.tags)

    fun isPhoneOnly(manifest: Manifest, script: String? = null): Boolean =
        isPhoneOnly(manifest.id, manifest.tags, script)

    fun isPhoneOnly(pkg: ExtensionPackage): Boolean =
        isPhoneOnly(pkg.manifest.id, pkg.manifest.tags, pkg.script)

    fun isAllowedOnDevice(
        isTv: Boolean,
        id: String,
        tags: Collection<String> = emptyList(),
        script: String? = null,
    ): Boolean = !isTv || !isPhoneOnly(id, tags, script)

    fun isAllowedOnDevice(isTv: Boolean, entry: Catalog.Entry): Boolean =
        !isTv || !isPhoneOnly(entry)

    fun isAllowedOnDevice(isTv: Boolean, manifest: Manifest, script: String? = null): Boolean =
        !isTv || !isPhoneOnly(manifest, script)

    fun isAllowedOnDevice(isTv: Boolean, pkg: ExtensionPackage): Boolean =
        !isTv || !isPhoneOnly(pkg)

    fun isAllowedOnDevice(context: Context, entry: Catalog.Entry): Boolean =
        isAllowedOnDevice(Tv.isTv(context), entry)

    fun isAllowedOnDevice(context: Context, pkg: ExtensionPackage): Boolean =
        isAllowedOnDevice(Tv.isTv(context), pkg)

    fun filterForDevice(isTv: Boolean, entries: List<Catalog.Entry>): List<Catalog.Entry> =
        if (!isTv) entries else entries.filterNot(::isPhoneOnly)
}
