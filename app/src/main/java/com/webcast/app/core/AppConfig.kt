package com.webcast.app.core

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings

object AppConfig {
    const val HTTP_PORT = 8765
    const val WS_PORT = 8766
    const val UDP_DISCOVERY_PORT = 8767

    const val NSD_SERVICE_TYPE = "_webcasttv._tcp."
    const val UDP_PROBE_MAGIC = "WEBCAST_TV_DISCOVER_V1"
    const val UDP_REPLY_TYPE = "WEBCAST_TV_ANNOUNCE_V1"

    private const val PREFS = "webcast_unified_prefs"
    private const val KEY_MODE_OVERRIDE = "mode_override" // "auto", "tv", "phone"

    enum class AppMode { TV, PHONE }

    fun isAndroidTvDevice(context: Context): Boolean {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val isTvUi = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val hasLeanback = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        val hasNoTouch = !context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        return isTvUi || hasLeanback || hasNoTouch
    }

    /** The name the person gave this device in system settings, or its model. */
    fun deviceName(context: Context): String {
        val custom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        } else {
            null
        }
        return custom?.trim()?.ifEmpty { null } ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    }

    fun hasTouchscreen(context: Context): Boolean {
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    fun resolveAppMode(context: Context): AppMode {
        val override = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODE_OVERRIDE, "auto")
        return when (override) {
            "tv" -> AppMode.TV
            "phone" -> AppMode.PHONE
            else -> if (isAndroidTvDevice(context)) AppMode.TV else AppMode.PHONE
        }
    }

    fun setModeOverride(context: Context, mode: AppMode) {
        val naturalMode = if (isAndroidTvDevice(context)) AppMode.TV else AppMode.PHONE
        val value = if (mode == naturalMode) "auto" else if (mode == AppMode.TV) "tv" else "phone"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE_OVERRIDE, value)
            .apply()
    }
}
