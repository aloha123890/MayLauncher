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

    /** Primary horizontal split percentage (25..75). */
    var pipMainRatio: Int
        get() = sp.getInt(KEY_PIP_RATIO, 55).coerceIn(25, 75)
        set(value) = sp.edit().putInt(KEY_PIP_RATIO, value.coerceIn(25, 75)).apply()

    /** Secondary split percentage (25..75) for PiP 2/3 or PiP 2/Widget. */
    var pipSubRatio: Int
        get() = sp.getInt(KEY_PIP_SUB_RATIO, 50).coerceIn(25, 75)
        set(value) = sp.edit().putInt(KEY_PIP_SUB_RATIO, value.coerceIn(25, 75)).apply()

    /** Swaps Widget Column with its adjacent PiP side (left/right). */
    var swapWidgetSide: Boolean
        get() = sp.getBoolean(KEY_SWAP_WIDGET_SIDE, false)
        set(value) = sp.edit().putBoolean(KEY_SWAP_WIDGET_SIDE, value).apply()

    /** Persisted permutation of PiP slots [1, 2, 3]. */
    var pipSlotOrder: List<Int>
        get() {
            val raw = sp.getString(KEY_SLOT_ORDER, "1,2,3") ?: "1,2,3"
            val parsed = raw.split(",").mapNotNull { it.trim().toIntOrNull() }
            return if (parsed.size == 3 && parsed.toSet() == setOf(1, 2, 3)) parsed else listOf(1, 2, 3)
        }
        set(value) {
            if (value.size == 3 && value.toSet() == setOf(1, 2, 3)) {
                sp.edit().putString(KEY_SLOT_ORDER, value.joinToString(",")).apply()
            }
        }

    var lockPipOrientation: Boolean
        get() = sp.getBoolean(KEY_LOCK_PIP_ORIENTATION, true)
        set(value) = sp.edit().putBoolean(KEY_LOCK_PIP_ORIENTATION, value).apply()

    var autoRestorePip: Boolean
        get() = sp.getBoolean(KEY_AUTO_RESTORE_PIP, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_RESTORE_PIP, value).apply()

    var perfMode: PerfMode
        get() = PerfMode.fromId(sp.getString("perf_mode", null))
        set(value) = sp.edit().putString("perf_mode", value.id).apply()

    /** Độ nét khung PiP theo %, 0 = tự chọn theo chế độ hiệu năng. */
    var renderScalePercent: Int
        get() = sp.getInt("pip_render_scale", 0).let { if (it == 0) 0 else it.coerceIn(50, 100) }
        set(value) = sp.edit().putInt("pip_render_scale", value).apply()

    var suspendWhenHidden: Boolean
        get() = sp.getBoolean("pip_suspend_hidden", false)
        set(value) = sp.edit().putBoolean("pip_suspend_hidden", value).apply()

    var wallpaperId: String
        get() = sp.getString("ui_wallpaper", "peaks") ?: "peaks"
        set(value) = sp.edit().putString("ui_wallpaper", value).apply()

    /** Độ đậm của kính theo %. */
    var glassDepth: Int
        get() = sp.getInt("ui_glass_depth", 52).coerceIn(20, 90)
        set(value) = sp.edit().putInt("ui_glass_depth", value).apply()

    /** Màn phụ: "mã,x,y,rộng,cao" cách nhau bằng dấu chấm phẩy. Rỗng: dùng mặc định. "-": không có thẻ nào. */
    var dashLayout: String
        get() = sp.getString("dash_layout", "") ?: ""
        set(value) = sp.edit().putString("dash_layout", value).apply()

    /** Các thẻ ở cột tiện ích cạnh khung app, cùng cách ghi với [dashLayout]. */
    var columnLayout: String
        get() = sp.getString("column_layout", "") ?: ""
        set(value) = sp.edit().putString("column_layout", value).apply()

    /** Chỗ hiện giờ, ngày và Wi-Fi: dock, top hoặc off. */
    var statusPlace: String
        get() = sp.getString("status_place", "dock") ?: "dock"
        set(value) = sp.edit().putString("status_place", value).apply()

    var dockItems: List<String>
        get() = (sp.getString("dock_items", null) ?: "map,music,car,apps,layout,screen,controls,settings")
            .split(",").filter { it.isNotBlank() }
        set(value) = sp.edit().putString("dock_items", value.joinToString(",")).apply()

    var dockAtBottom: Boolean
        get() = sp.getBoolean("dock_bottom", false)
        set(value) = sp.edit().putBoolean("dock_bottom", value).apply()

    /** Khung hẹp thì tự giảm DPI để app vẫn đủ chỗ bày nội dung. */
    var autoFitDpi: Boolean
        get() = sp.getBoolean("pip_auto_fit", true)
        set(value) = sp.edit().putBoolean("pip_auto_fit", value).apply()

    /** Lần khởi động máy lúc bật chế độ ép co giãn; Android 9 chỉ áp dụng từ lần khởi động sau. */
    var forceResizeBoot: Int
        get() = sp.getInt("force_resize_boot", -1)
        set(value) = sp.edit().putInt("force_resize_boot", value).apply()

    var tpmsUnit: String
        get() = sp.getString("tpms_unit", "bar") ?: "bar"
        set(value) = sp.edit().putString("tpms_unit", value).apply()

    /** Lựa chọn của bản 1.8 trở về trước, chỉ dùng để dựng bố cục cột lần đầu. */
    val tpmsInColumn: Boolean
        get() = sp.getBoolean("tpms_column", false)

    var weatherPlace: String
        get() = sp.getString("weather_place", "") ?: ""
        set(value) = sp.edit().putString("weather_place", value).apply()

    var weatherCache: String
        get() = sp.getString("weather_cache", "") ?: ""
        set(value) = sp.edit().putString("weather_cache", value).apply()

    var weatherKey: String
        get() = sp.getString("weather_key", "") ?: ""
        set(value) = sp.edit().putString("weather_key", value).apply()

    var weatherAt: Long
        get() = sp.getLong("weather_at", 0L)
        set(value) = sp.edit().putLong("weather_at", value).apply()

    var lightTheme: Boolean
        get() = sp.getBoolean("ui_light", true)
        set(value) = sp.edit().putBoolean("ui_light", value).apply()

    var use24Hour: Boolean
        get() = sp.getBoolean("ui_clock_24h", true)
        set(value) = sp.edit().putBoolean("ui_clock_24h", value).apply()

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
        private const val KEY_PIP_SUB_RATIO = "pip_sub_ratio"
        private const val KEY_SWAP_WIDGET_SIDE = "pip_swap_widget_side"
        private const val KEY_SLOT_ORDER = "pip_slot_order"
        private const val KEY_LOCK_PIP_ORIENTATION = "pip_lock_orientation"
        private const val KEY_AUTO_RESTORE_PIP = "pip_auto_restore"
        private const val KEY_OTA_CHANNEL = "ota_channel"
    }
}
