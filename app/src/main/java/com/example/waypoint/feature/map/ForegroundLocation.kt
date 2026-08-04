package com.example.waypoint.feature.map

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Foreground-only, one-shot location lookup used solely for cold-start camera initialization. */
object ForegroundLocation {
    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @Suppress("MissingPermission")
    fun once(context: Context, callback: (Location?) -> Unit) {
        val manager = context.getSystemService(LocationManager::class.java) ?: run { callback(null); return }
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val provider = providers.firstOrNull() ?: run { callback(null); return }
        // A foreground fix is already available on the device. Use it immediately instead of
        // waiting indefinitely for a fresh GPS callback.
        val cached = providers.mapNotNull { candidate ->
            runCatching { manager.getLastKnownLocation(candidate) }.getOrNull()
        }.maxByOrNull { it.time }
        if (cached != null) {
            callback(cached)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.getCurrentLocation(provider, null, context.mainExecutor) { callback(it) }
        } else {
            callback(runCatching { manager.getLastKnownLocation(provider) }.getOrNull())
        }
    }
}