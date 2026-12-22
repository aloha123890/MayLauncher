package vn.maylauncher.car

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import vn.maylauncher.car.core.CrashHandler
import vn.maylauncher.car.core.LauncherPrefs
import vn.maylauncher.car.license.LicenseManager

class MayLauncherApp : Application() {
    lateinit var prefs: LauncherPrefs
        private set
    lateinit var licenseManager: LicenseManager
        private set

    override fun onCreate() {
        super.onCreate()
        // Tiến trình hiện màn báo lỗi thì không tự báo lỗi nữa, tránh lặp
        if (!getProcessName().orEmpty().endsWith(":crash")) CrashHandler.install(this)
        prefs = LauncherPrefs(this)
        applyTheme()
        licenseManager = LicenseManager(this)
    }

    fun applyTheme() {
        AppCompatDelegate.setDefaultNightMode(
            if (prefs.lightTheme) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        )
    }
}
