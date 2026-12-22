package vn.maylauncher.car.core

import android.app.ActivityManager
import android.content.Context

enum class PerfMode(val id: String, val label: String) {
    AUTO("auto", "Tự động"),
    SAVER("saver", "Tiết kiệm"),
    BALANCED("balanced", "Cân bằng"),
    HIGH("high", "Đẹp nhất");

    companion object {
        fun fromId(id: String?): PerfMode = values().firstOrNull { it.id == id } ?: AUTO
    }
}

/** Các mức tiêu tốn tài nguyên, chọn theo cấu hình máy hoặc do người dùng đặt. */
data class PerfProfile(
    val mode: PerfMode,
    val renderScale: Float,
    val richGlass: Boolean,
    val gpsIntervalMs: Long,
    val iconCacheKb: Int,
    val restoreGapMs: Long
) {
    companion object {
        fun resolve(context: Context, prefs: LauncherPrefs): PerfProfile {
            val mode = prefs.perfMode.let { if (it == PerfMode.AUTO) detect(context) else it }
            val base = when (mode) {
                PerfMode.SAVER -> PerfProfile(mode, 0.75f, false, 2000L, 2 * 1024, 1200L)
                PerfMode.HIGH -> PerfProfile(mode, 1f, true, 1000L, 8 * 1024, 340L)
                else -> PerfProfile(PerfMode.BALANCED, 0.85f, true, 1000L, 4 * 1024, 700L)
            }
            val custom = prefs.renderScalePercent
            return if (custom == 0) base else base.copy(renderScale = custom / 100f)
        }

        private fun detect(context: Context): PerfMode {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val ramGb = info.totalMem / 1_073_741_824.0
            val cores = Runtime.getRuntime().availableProcessors()
            return when {
                am.isLowRamDevice || ramGb < 2.6 || cores <= 4 -> PerfMode.SAVER
                ramGb < 5.5 -> PerfMode.BALANCED // gồm SDM450 4 GB
                else -> PerfMode.HIGH
            }
        }
    }
}
