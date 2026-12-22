package vn.maylauncher.car.telemetry

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * Pure Android LocationManager GPS tracker (zero Google Play Services dependency).
 */
class GpsSpeedTracker(
    private val context: Context,
    private val onSpeedUpdate: (speedKmh: Int, hasFix: Boolean) -> Unit
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    var currentSpeedKmh: Int = 0
        private set

    private var lastSentSpeed = -1
    private var lastSentFix = false

    /** Chỉ báo lên giao diện khi số thật sự đổi. */
    private fun publish(speed: Int, hasFix: Boolean) {
        if (speed == lastSentSpeed && hasFix == lastSentFix) return
        lastSentSpeed = speed
        lastSentFix = hasFix
        onSpeedUpdate(speed, hasFix)
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val kmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else 0
            currentSpeedKmh = if (kmh < 2) 0 else kmh // filter GPS drift when parked
            publish(currentSpeedKmh, true)
        }

        override fun onProviderDisabled(provider: String) {
            currentSpeedKmh = 0
            publish(0, false)
        }

        override fun onProviderEnabled(provider: String) {}

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun start(intervalMs: Long = 1000L) {
        if (!hasLocationPermission()) {
            publish(0, false)
            return
        }
        try {
            // Đăng ký cả khi GPS đang tắt để tự chạy lại lúc người dùng bật GPS.
            locationManager.removeUpdates(listener)
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 0f, listener)
        } catch (_: Exception) {
            publish(0, false)
        }
    }

    fun stop() {
        try {
            locationManager.removeUpdates(listener)
        } catch (_: Exception) {
        }
    }
}
