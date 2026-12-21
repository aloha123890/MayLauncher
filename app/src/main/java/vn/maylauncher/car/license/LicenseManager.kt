package vn.maylauncher.car.license

import android.content.Context
import android.os.SystemClock
import vn.maylauncher.car.BuildConfig

interface LicenseProvider {
    fun getCurrentState(): LicenseState
}

/**
 * Phase 1 provider: unlocks all features locally for personal use.
 */
class LocalPersonalLicenseProvider(private val context: Context) : LicenseProvider {
    override fun getCurrentState(): LicenseState {
        return LicenseState(
            tier = LicenseTier.PERSONAL_OWNER,
            deviceId = DeviceIdProvider.getDeviceId(context),
            unlockedFeatures = FeatureFlag.values().toSet(),
            expiresAtEpochSec = null,
            note = "Chế độ Cá nhân (Phase 1) — Mở khóa 100% tính năng"
        )
    }
}

/**
 * Phase 2 commercial scaffold: validates Ed25519-signed offline tokens issued by Cloudflare Workers
 * and guards against system clock rollback using elapsedRealtime().
 */
class RemoteLicenseProviderStub(private val context: Context) : LicenseProvider {
    private val prefs = context.getSharedPreferences("may_license_store", Context.MODE_PRIVATE)

    fun detectClockRollback(): Boolean {
        val nowWall = System.currentTimeMillis()
        val lastWall = prefs.getLong("last_wall_ms", 0L)
        val nowElapsed = SystemClock.elapsedRealtime()
        val lastElapsed = prefs.getLong("last_elapsed_ms", 0L)

        // If device hasn't rebooted and wall clock moved backward by > 10 minutes
        val rolledBack = lastWall > 0 && nowElapsed >= lastElapsed && (nowWall + 600_000L < lastWall)
        if (!rolledBack && nowWall > lastWall) {
            prefs.edit()
                .putLong("last_wall_ms", nowWall)
                .putLong("last_elapsed_ms", nowElapsed)
                .apply()
        }
        return rolledBack
    }

    override fun getCurrentState(): LicenseState {
        // TODO Phase 2: Load cached signed JSON license token and verify Ed25519 signature with embedded Public Key
        val deviceId = DeviceIdProvider.getDeviceId(context)
        return LicenseState(
            tier = LicenseTier.FREE,
            deviceId = deviceId,
            unlockedFeatures = setOf(FeatureFlag.PIP_EMBED),
            expiresAtEpochSec = null,
            note = "Chế độ Thương mại (chưa gắn server bản quyền)"
        )
    }
}

class LicenseManager(context: Context) {
    private val provider: LicenseProvider = if (BuildConfig.PERSONAL_UNLOCK_MODE) {
        LocalPersonalLicenseProvider(context)
    } else {
        RemoteLicenseProviderStub(context)
    }

    fun getState(): LicenseState = provider.getCurrentState()

    fun hasFeature(flag: FeatureFlag): Boolean = provider.getCurrentState().hasFeature(flag)
}
