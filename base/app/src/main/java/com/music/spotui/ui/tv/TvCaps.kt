package com.music.spotui.ui.tv

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.danyfy.host.android.Logbook

/**
 * What a TV can carry, measured once at start: its memory, its cores and whether it runs 64-bit
 * apps. Many TVs run 32-bit apps with 1.5 to 2 GB on four slow cores, and the TV screens show
 * neither clips nor Canvas: those stay off there, and the energy saver goes on
 * when the TV is short of means. Nothing changes on a phone.
 */
object TvCaps {
    /** True on real Android TV hardware detected as memory- or CPU-constrained. */
    @Volatile var isWeak: Boolean = false
        private set

    /** True on any genuine Android TV / Google TV hardware (used to keep living-room UI ultra-lean). */
    @Volatile var isTvHardware: Boolean = false
        private set

    data class Caps(val ramMb: Long, val lowRam: Boolean, val abi64: Boolean, val cores: Int, val sdk: Int) {
        /** Too little for heavy 1080p/4K effects: under 3.5 GB, low-RAM flag, 32-bit, or <= 4 cores. */
        val weak: Boolean get() = lowRam || ramMb < 3_500 || !abi64 || cores <= 4
    }

    fun probe(context: Context): Caps {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
        return Caps(mem.totalMem / (1024 * 1024), am.isLowRamDevice, Build.SUPPORTED_64_BIT_ABIS.isNotEmpty(),
            Runtime.getRuntime().availableProcessors(), Build.VERSION.SDK_INT)
    }

    /**
     * Phase 1 (safe before [com.music.spotui.di.Graph.init]): detects real TV hardware & weak specs
     * using only Android system services so Glide/PerformanceMode know the TV tier immediately.
     */
    fun detect(context: Context) {
        val realTv = runCatching { Tv.isRealTv(context) }.getOrDefault(false)
        isTvHardware = realTv
        if (!realTv) {
            isWeak = false
            return
        }
        val c = runCatching { probe(context) }.getOrNull() ?: return
        isWeak = c.weak
        if (c.weak) {
            runCatching {
                if (!com.danyfy.power.EnergySettings.state.value.manualSaver) {
                    com.danyfy.power.EnergySettings.setSaver(true)
                }
                com.danyfy.power.PerformanceMode.setLowTier(true)
            }
        }
    }

    /**
     * Phase 2 (call after [com.music.spotui.di.Graph.init]): disables phone-only features on real TVs.
     */
    fun apply(context: Context) {
        detect(context)
        if (!isTvHardware) return
        val c = runCatching { probe(context) }.getOrNull()
        // Looked up for each song, shown by no TV screen.
        runCatching {
            if (com.music.spotui.di.Graph.isInitialized && com.music.spotui.data.preferences.MusicVideoPref.on) {
                com.music.spotui.data.preferences.MusicVideoPref.set(context, false)
            }
        }
        runCatching {
            if (com.danyfy.power.EnergySettings.state.value.canvasEnabled) {
                com.danyfy.power.EnergySettings.setCanvasEnabled(false)
            }
        }
        // Notifications are not read on a TV.
        runCatching {
            if (com.music.spotui.data.NewReleaseNotifier.on) {
                com.music.spotui.data.NewReleaseNotifier.setOn(context, false)
            }
        }
        if (c != null) {
            runCatching {
                Logbook.log("tv: ${c.ramMb} MB${if (c.lowRam) " (low RAM)" else ""}, ${c.cores} cores, ${if (c.abi64) "64" else "32"}-bit, Android ${c.sdk}: " +
                    "Clips, Canvas and release notices off${if (c.weak) ", low-overhead TV mode on" else ""}")
            }
        }
    }

    internal fun setForTest(tvHardware: Boolean, weak: Boolean) {
        isTvHardware = tvHardware
        isWeak = weak
    }
}
