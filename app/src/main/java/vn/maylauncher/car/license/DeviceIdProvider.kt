package vn.maylauncher.car.license

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest

/**
 * Builds a collision-resistant device fingerprint for Android car head units
 * (where Build.SERIAL is frequently hardcoded to 0123456789ABCDEF).
 */
object DeviceIdProvider {
    @SuppressLint("HardwareIds")
    fun getDeviceId(context: Context): String {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val raw = listOf(androidId, Build.BOARD, Build.HARDWARE, Build.MODEL, Build.MANUFACTURER)
            .joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
