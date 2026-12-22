package vn.maylauncher.car.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import vn.maylauncher.car.BuildConfig
import vn.maylauncher.car.license.DeviceIdProvider

data class SystemProbeResult(
    val androidRelease: String,
    val sdkInt: Int,
    val buildDisplay: String,
    val boardHardware: String,
    val model: String,
    val screenSpec: String,
    val uid: Int,
    val isSystemUid: Boolean,
    val freeformFeature: Boolean,
    val freeformSetting: Int,
    val pipFeature: Boolean,
    val paneFeature: Boolean,
    val forceResize: Boolean,
    val flavor: String,
    val versionName: String,
    val versionCode: Int,
    val deviceIdShort: String
)

object SystemProbe {
    fun inspect(context: Context): SystemProbeResult {
        val dm = context.resources.displayMetrics
        val pm = context.packageManager
        val uid = Process.myUid()
        val freeformSetting = try {
            Settings.Global.getInt(context.contentResolver, "enable_freeform_support", -1)
        } catch (_: Exception) {
            -1
        }
        val deviceId = DeviceIdProvider.getDeviceId(context)
        return SystemProbeResult(
            androidRelease = Build.VERSION.RELEASE ?: "?",
            sdkInt = Build.VERSION.SDK_INT,
            buildDisplay = Build.DISPLAY ?: "?",
            boardHardware = "${Build.BOARD} / ${Build.HARDWARE}",
            model = "${Build.MANUFACTURER} ${Build.MODEL}",
            screenSpec = "${dm.widthPixels}x${dm.heightPixels} @ ${dm.densityDpi}dpi",
            uid = uid,
            isSystemUid = uid == Process.SYSTEM_UID,
            freeformFeature = pm.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT),
            freeformSetting = freeformSetting,
            pipFeature = pm.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE),
            paneFeature = pm.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS),
            forceResize = Settings.Global.getInt(context.contentResolver, "force_resizable_activities", 0) == 1,
            flavor = BuildConfig.FLAVOR_KEY,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            deviceIdShort = deviceId.take(16)
        )
    }

    fun formatReport(r: SystemProbeResult): String = buildString {
        appendLine("App: May Launcher v${r.versionName} (${r.versionCode}) [${r.flavor.uppercase()}]")
        appendLine("Device ID: ${r.deviceIdShort}...")
        appendLine("Android: ${r.androidRelease} (SDK ${r.sdkInt}) | ${r.buildDisplay}")
        appendLine("Hardware: ${r.model} (${r.boardHardware})")
        appendLine("Màn hình: ${r.screenSpec}")
        appendLine("UID: ${r.uid} -> ${if (r.isSystemUid) "SYSTEM (Đủ quyền PiP & Silent OTA)" else "APP THƯỜNG"}")
        appendLine("App trong khung: ${if (r.paneFeature) "có" else "ROM không hỗ trợ"} | Ép co giãn: ${if (r.forceResize) "bật" else "tắt"}")
        append("Freeform feature=${r.freeformFeature}, setting=${r.freeformSetting} | PiP=${r.pipFeature}")
    }
}
