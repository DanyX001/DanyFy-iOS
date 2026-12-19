package com.danyfy.power

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Battery optimization off for DanyFy: without it, Android may put the app to sleep in
 * the background (music stopping, a Connect device no longer followed with the screen off).
 */
object BatteryExemption {
    private const val PREFS = "danyfy_prefs"
    private const val KEY_ASKED = "BatteryExemptionAsked"

    fun isIgnoringOptimization(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    fun isBackgroundRestricted(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true

    fun isExempt(context: Context): Boolean =
        isIgnoringOptimization(context) && !isBackgroundRestricted(context)

    /** The system "Allow unrestricted battery?" dialog, or the settings list if it is unavailable. */
    @SuppressLint("BatteryLife")
    fun request(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, true).apply()
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        runCatching { context.startActivity(direct) }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    /** Samsung adds its own sleeping lists on top of Android's: the exemption alone does not always keep the music going. */
    fun isSamsung(): Boolean = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /** OPPO / realme / OnePlus ColorOS devices also gate background sockets behind "Allow background activity". */
    fun isColorOsFamily(): Boolean = Build.MANUFACTURER.let { m ->
        m.equals("oppo", ignoreCase = true) ||
            m.equals("realme", ignoreCase = true) ||
            m.equals("oneplus", ignoreCase = true)
    }

    /** Requests battery exemption first, or opens App Info when background activity itself is restricted. */
    fun requestOrOpenAppSettings(context: Context) {
        if (isIgnoringOptimization(context) && isBackgroundRestricted(context)) {
            openAppSettings(context)
        } else {
            request(context)
        }
    }

    /** The app's own system settings page (its battery entry is one tap away); nothing else is opened. */
    fun openAppSettings(context: Context) {
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
    }

}
