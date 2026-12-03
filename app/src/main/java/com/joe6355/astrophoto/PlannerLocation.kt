package com.joe6355.astrophoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.time.ZoneId
import kotlin.coroutines.resume
import kotlin.math.round
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal fun Context.hasPlannerLocationPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun Location.usable(): Boolean {
    val age = SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos
    return age in 0L..300_000_000_000L && latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        (!hasAccuracy() || accuracy <= 10_000f)
}

private fun LocationManager.stopListening(listener: LocationListener) {
    try { removeUpdates(listener) } catch (_: SecurityException) { /* Permission was revoked. */ }
}

// Providers are owned by Android. No geocoding, Play Services or network call is made by AstroPhoto.
@SuppressLint("MissingPermission")
internal suspend fun Context.locatePlannerPlace(): PlannerPlace? {
    if (!hasPlannerLocationPermission()) return null
    val manager = getSystemService(LocationManager::class.java) ?: return null
    if (!LocationManagerCompat.isLocationEnabled(manager)) return null
    val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val providers = manager.getProviders(true).filter {
        it == "fused" || it == LocationManager.NETWORK_PROVIDER || (fine && it == LocationManager.GPS_PROVIDER)
    }
    if (providers.isEmpty()) return null
    val recent = providers.mapNotNull { provider ->
        try { manager.getLastKnownLocation(provider) } catch (_: SecurityException) { null }
    }.filter { it.usable() }
    val cached = recent.firstOrNull { fine && it.provider == LocationManager.GPS_PROVIDER }
        ?: recent.maxByOrNull { it.elapsedRealtimeNanos }
    val fix = cached ?: withTimeoutOrNull(20_000L) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (location.usable() && continuation.isActive) {
                        manager.stopListening(this)
                        continuation.resume(location)
                    }
                }
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
                @Deprecated("Required before Android 11")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            var requested = false
            for (provider in providers) {
                try {
                    manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    requested = true
                } catch (_: IllegalArgumentException) { /* Provider disappeared. */ }
                catch (_: SecurityException) { /* Permission changed while the picker was open. */ }
            }
            continuation.invokeOnCancellation { manager.stopListening(listener) }
            if (!requested) continuation.resume(null)
        }
    } ?: return null
    return PlannerPlace("Моё местоположение", round(fix.latitude * 100) / 100,
        round(fix.longitude * 100) / 100, ZoneId.systemDefault())
}
