package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

private const val GAUGE_GPS_MAX_AGE_NANOS = 5_000_000_000L
private data class GaugeGpsFix(val speedKph: Double, val elapsedRealtimeNanos: Long)

/** Foreground precise-GPS speed only. Never requests permission or retains coordinates. */
@Composable
fun rememberGaugeGpsSpeed(enabled: Boolean): Double? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val manager = remember(context) { context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager }
    var fix by remember(context, enabled) { mutableStateOf<GaugeGpsFix?>(null) }
    DisposableEffect(manager, lifecycle, enabled) {
        var active = false
        fun hasPermission() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!active || !hasPermission() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
                val speed = if (location.hasSpeed()) location.speed.toDouble() * 3.6 else Double.NaN
                fix = if (location.provider == LocationManager.GPS_PROVIDER && age in 0..GAUGE_GPS_MAX_AGE_NANOS && speed.isFinite() && speed >= 0.0) {
                    GaugeGpsFix(speed, location.elapsedRealtimeNanos)
                } else null
            }
            override fun onProviderDisabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER) fix = null }
            override fun onProviderEnabled(provider: String) = Unit
            @Deprecated("Required for older Android LocationListener implementations")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        fun stop() {
            active = false
            fix = null
            if (manager != null) try { manager.removeUpdates(listener) } catch (_: SecurityException) { }
        }
        fun synchronize() {
            if (!enabled || manager == null || !hasPermission() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                stop()
                return
            }
            if (active) return
            try {
                if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) { fix = null; return }
                active = true
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
                manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let(listener::onLocationChanged)
            } catch (_: SecurityException) { stop() }
            catch (_: IllegalArgumentException) { stop() }
        }
        val observer = LifecycleEventObserver { _, _ -> synchronize() }
        lifecycle.addObserver(observer)
        synchronize()
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }
    LaunchedEffect(enabled, fix) {
        val sample = fix ?: return@LaunchedEffect
        val remaining = GAUGE_GPS_MAX_AGE_NANOS - (SystemClock.elapsedRealtimeNanos() - sample.elapsedRealtimeNanos)
        delay((remaining.coerceAtLeast(0L) / 1_000_000L) + 1L)
        if (fix == sample) fix = null
    }
    val sample = fix ?: return null
    return sample.speedKph.takeIf {
        enabled && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            SystemClock.elapsedRealtimeNanos() - sample.elapsedRealtimeNanos in 0..GAUGE_GPS_MAX_AGE_NANOS
    }
}
