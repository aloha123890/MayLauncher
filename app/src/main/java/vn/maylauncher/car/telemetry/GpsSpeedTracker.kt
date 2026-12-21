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

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val kmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else 0
            currentSpeedKmh = if (kmh < 2) 0 else kmh // filter GPS drift when parked
            onSpeedUpdate(currentSpeedKmh, true)
        }

        override fun onProviderDisabled(provider: String) {
            currentSpeedKmh = 0
            onSpeedUpdate(0, false)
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
    fun start() {
        if (!hasLocationPermission()) {
            onSpeedUpdate(0, false)
            return
        }
        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 800L, 0f, listener)
            }
        } catch (_: Exception) {
            onSpeedUpdate(0, false)
        }
    }

    fun stop() {
        try {
            locationManager.removeUpdates(listener)
        } catch (_: Exception) {
        }
    }
}
