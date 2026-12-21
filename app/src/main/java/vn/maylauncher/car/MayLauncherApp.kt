package vn.maylauncher.car

import android.app.Application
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
        CrashHandler.install(this)
        prefs = LauncherPrefs(this)
        licenseManager = LicenseManager(this)
    }
}
