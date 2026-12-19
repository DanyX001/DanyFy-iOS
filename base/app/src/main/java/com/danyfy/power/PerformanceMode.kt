// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.danyfy.power

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.music.spotui.rust.DanyFyRustAudio

/**
 * How much visual work this device can afford, independent of the battery saver.
 *
 * The tier is detected once at start (a weak phone: low-RAM flag, a tight heap, an old system, or
 * four cores with little memory) and then only changes what costs frames invisibly: fewer blurred
 * small surfaces, a coarser glass capture, static skeletons, fewer snowflakes. Layout, colors and
 * navigation stay the same in both tiers, so the Immersive look does not change.
 *
 * The user can override the detection in Settings; the preference lives in the same
 * `energy_settings` file [EnergySettings] uses.
 */
object PerformanceMode {
    private const val PREF = "performance_mode"

    private var app: Application? = null
    private var preferences: SharedPreferences? = null
    private var autoLow = false
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }

    /** LOW tier, as Compose state: read it in composition to follow a Settings change live. */
    var low by mutableStateOf(false)
        private set

    fun init(context: Context) {
        if (app != null) return
        val application = context.applicationContext as? Application ?: return
        app = application
        preferences = application.getSharedPreferences("energy_settings", Context.MODE_PRIVATE)
        val am = application.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val cores = Runtime.getRuntime().availableProcessors()
        val memoryClassMb = am?.memoryClass ?: 256
        val totalMemMb = run {
            val info = ActivityManager.MemoryInfo()
            if (am != null) am.getMemoryInfo(info)
            (info.totalMem / (1024 * 1024)).toInt()
        }
        val lowRam = am?.isLowRamDevice == true
        val sdk = Build.VERSION.SDK_INT
        // One rule, two implementations: the native engine scores the device; the Kotlin fallback
        // below mirrors it exactly for a build with no .so loaded.
        val tier = DanyFyRustAudio.perfTierOrNull(cores, memoryClassMb, totalMemMb, lowRam, sdk)
            ?: if (lowRam || memoryClassMb <= 192 || sdk < 31 || (cores <= 4 && totalMemMb < 3584)) 1 else 0
        autoLow = tier == 1
        preferences?.registerOnSharedPreferenceChangeListener(listener)
        refresh()
    }

    fun setLowTier(enabled: Boolean) {
        preferences?.edit { putBoolean(PREF, enabled) }
        refresh()
    }

    private fun refresh() {
        val prefs = preferences ?: return
        low = if (prefs.contains(PREF)) prefs.getBoolean(PREF, false) else autoLow
    }

    /** The original Liquid Glass capture resolution, tuned slightly down on low-memory devices. */
    val glassScale: Float get() = if (low) 0.28f else 0.33f

    /** Match the version 256 glass on normal devices; retain a lighter blur on low-memory phones. */
    val frostBlurDp: Float get() = if (low) 14f else 24f

    /** How often the glass re-blurs while the page is moving (16 ms before tuning). */
    val backdropRefreshMs: Long get() = if (low) 60L else 50L

    /** Multiplier on the snowflake budget: fewer flakes, same snow. */
    val snowScale: Float get() = if (low) 0.5f else 1f

    /** The small circular buttons skip their own page capture on LOW. */
    val cheapSmallGlass: Boolean get() = low
}
