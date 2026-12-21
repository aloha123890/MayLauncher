package vn.maylauncher.car.core

import android.content.Context
import android.content.SharedPreferences

class LauncherPrefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("may_launcher_prefs", Context.MODE_PRIVATE)

    var mapPackage: String
        get() = sp.getString(KEY_MAP_PKG, "com.google.android.apps.maps") ?: "com.google.android.apps.maps"
        set(value) = sp.edit().putString(KEY_MAP_PKG, value).apply()

    var musicPackage: String
        get() = sp.getString(KEY_MUSIC_PKG, "com.spotify.music") ?: "com.spotify.music"
        set(value) = sp.edit().putString(KEY_MUSIC_PKG, value).apply()

    var carInfoPackage: String
        get() = sp.getString(KEY_CAR_PKG, "") ?: ""
        set(value) = sp.edit().putString(KEY_CAR_PKG, value).apply()

    var pipPackage: String
        get() = sp.getString(KEY_PIP_PKG, "") ?: ""
        set(value) = sp.edit().putString(KEY_PIP_PKG, value).apply()

    var pipDpi: Int
        get() = sp.getInt(KEY_PIP_DPI, 240)
        set(value) = sp.edit().putInt(KEY_PIP_DPI, value).apply()

    var otaChannel: String
        get() = sp.getString(KEY_OTA_CHANNEL, "beta") ?: "beta"
        set(value) = sp.edit().putString(KEY_OTA_CHANNEL, value).apply()

    companion object {
        private const val KEY_MAP_PKG = "dock_map_pkg"
        private const val KEY_MUSIC_PKG = "dock_music_pkg"
        private const val KEY_CAR_PKG = "dock_car_pkg"
        private const val KEY_PIP_PKG = "pip_last_pkg"
        private const val KEY_PIP_DPI = "pip_dpi"
        private const val KEY_OTA_CHANNEL = "ota_channel"
    }
}
