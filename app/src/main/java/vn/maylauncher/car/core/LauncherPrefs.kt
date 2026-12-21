package vn.maylauncher.car.core

import android.content.Context
import android.content.SharedPreferences

enum class PipLayoutMode(val id: String, val visiblePipCount: Int, val showWidgets: Boolean) {
    ONE_PIP_WIDGET("1_pip_widget", 1, true),
    TWO_PIP_FULL("2_pip_full", 2, false),
    TWO_PIP_WIDGET("2_pip_widget", 2, true),
    THREE_PIP_STACKED("3_pip_stacked", 3, false),
    THREE_PIP_COLUMNS("3_pip_columns", 3, false);

    companion object {
        fun fromId(id: String?): PipLayoutMode =
            values().firstOrNull { it.id == id } ?: ONE_PIP_WIDGET
    }
}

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

    var pipLayoutMode: PipLayoutMode
        get() = PipLayoutMode.fromId(sp.getString(KEY_PIP_LAYOUT, PipLayoutMode.ONE_PIP_WIDGET.id))
        set(value) = sp.edit().putString(KEY_PIP_LAYOUT, value.id).apply()

    /** Percentage (40..70) allocated to PiP 1 in 2-PiP Full and 3-PiP Stacked modes. */
    var pipMainRatio: Int
        get() = sp.getInt(KEY_PIP_RATIO, 55).coerceIn(40, 70)
        set(value) = sp.edit().putInt(KEY_PIP_RATIO, value.coerceIn(40, 70)).apply()

    var autoRestorePip: Boolean
        get() = sp.getBoolean(KEY_AUTO_RESTORE_PIP, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_RESTORE_PIP, value).apply()

    var otaChannel: String
        get() = sp.getString(KEY_OTA_CHANNEL, "beta") ?: "beta"
        set(value) = sp.edit().putString(KEY_OTA_CHANNEL, value).apply()

    fun getPipPackage(slot: Int): String {
        val fallbackLegacy = if (slot == 1) sp.getString(KEY_PIP_LEGACY_PKG, "") ?: "" else ""
        return sp.getString("pip_slot_${slot}_pkg", fallbackLegacy) ?: ""
    }

    fun setPipPackage(slot: Int, pkg: String) {
        sp.edit().putString("pip_slot_${slot}_pkg", pkg).apply()
    }

    fun getPipDpi(slot: Int): Int {
        val fallbackLegacy = if (slot == 1) sp.getInt(KEY_PIP_LEGACY_DPI, 240) else 240
        return sp.getInt("pip_slot_${slot}_dpi", fallbackLegacy)
    }

    fun setPipDpi(slot: Int, dpi: Int) {
        sp.edit().putInt("pip_slot_${slot}_dpi", dpi).apply()
    }

    companion object {
        private const val KEY_MAP_PKG = "dock_map_pkg"
        private const val KEY_MUSIC_PKG = "dock_music_pkg"
        private const val KEY_CAR_PKG = "dock_car_pkg"
        private const val KEY_PIP_LEGACY_PKG = "pip_last_pkg"
        private const val KEY_PIP_LEGACY_DPI = "pip_dpi"
        private const val KEY_PIP_LAYOUT = "pip_layout_mode"
        private const val KEY_PIP_RATIO = "pip_main_ratio"
        private const val KEY_AUTO_RESTORE_PIP = "pip_auto_restore"
        private const val KEY_OTA_CHANNEL = "ota_channel"
    }
}
