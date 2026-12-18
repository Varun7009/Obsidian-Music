package com.varun.obsidian.core.utils

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * Global reduced-effects switch for low-RAM / older devices.
 * Auto-detects by default; the user can override it in Settings.
 */
object PerformanceMode {
    private const val PREFS_NAME = "obsidian_prefs"
    private const val KEY_MODE = "reduced_effects_mode" // -1 auto, 0 full effects, 1 reduced
    const val MODE_AUTO = -1
    const val MODE_FULL = 0
    const val MODE_REDUCED = 1

    @Volatile private var reduced = false

    internal fun isLowEndDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClass = am?.memoryClass ?: 256
        return am?.isLowRamDevice == true ||
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.R ||
            memoryClass <= 192
    }

    fun init(context: Context) {
        val mode = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_MODE, MODE_AUTO)
        reduced = when (mode) {
            MODE_REDUCED -> true
            MODE_FULL -> false
            else -> isLowEndDevice(context)
        }
    }

    fun getMode(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_MODE, MODE_AUTO)

    fun setMode(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_MODE, mode).apply()
        reduced = when (mode) {
            MODE_REDUCED -> true
            MODE_FULL -> false
            else -> isLowEndDevice(context)
        }
    }

    fun isReducedEffects(): Boolean = reduced
}
