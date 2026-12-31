package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import io.github.lswlc33.zeehocoui.ui.HistoryMapLocationError
import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.*

/** Explicit one-shot user action. No subscriptions survive cancellation or the visible map. */
@Suppress("MissingPermission")
internal suspend fun historyMapLocateOnce(context: Context): HistoryMapPoint? {
    if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    if (providers.isEmpty()) return null
    val previous = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    if (previous != null && System.currentTimeMillis() - previous.time in 0..30_000L) return historyMapGcj(previous.longitude, previous.latitude)
    val fresh = withTimeoutOrNull(12_000) {
        suspendCancellableCoroutine<HistoryMapPoint?> { continuation ->
            val resumed = AtomicBoolean(false)
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (!resumed.compareAndSet(false, true)) return
                    runCatching { manager.removeUpdates(this) }
                    continuation.resume(historyMapGcj(location.longitude, location.latitude))
                }
            }
            continuation.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
            try { providers.forEach { manager.requestLocationUpdates(it, 0L, 0f, listener, Looper.getMainLooper()) } }
            catch (_: Exception) {
                runCatching { manager.removeUpdates(listener) }
                if (resumed.compareAndSet(false, true)) continuation.resume(null)
            }
        }
    }
    return fresh
}

/** A visible-map subscription; its listener is removed as soon as the map loses its session. */
internal class HistoryMapLocationUpdates(
    private val manager: LocationManager,
    private val listener: LocationListener,
) {
    private val stopped = AtomicBoolean(false)

    fun stop() {
        if (stopped.compareAndSet(false, true)) runCatching { manager.removeUpdates(listener) }
    }
}

@Suppress("MissingPermission")
internal fun historyMapStartUpdates(
    context: Context,
    onLocation: (HistoryMapPoint, Double?) -> Unit,
    onError: (HistoryMapLocationError) -> Unit,
): HistoryMapLocationUpdates? {
    if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
        onError(HistoryMapLocationError.Permission)
        return null
    }
    val manager = context.getSystemService(LocationManager::class.java) ?: run {
        onError(HistoryMapLocationError.Unsupported)
        return null
    }
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    if (providers.isEmpty()) {
        onError(HistoryMapLocationError.NoService)
        return null
    }
    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onLocation(historyMapGcj(location.longitude, location.latitude), location.bearingDegrees())
        }
    }
    try {
        providers.forEach { manager.requestLocationUpdates(it, 1_000L, 1f, listener, Looper.getMainLooper()) }
    } catch (_: SecurityException) {
        runCatching { manager.removeUpdates(listener) }
        onError(HistoryMapLocationError.Permission)
        return null
    } catch (_: Exception) {
        runCatching { manager.removeUpdates(listener) }
        onError(HistoryMapLocationError.Other)
        return null
    }
    val previous = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
        .maxByOrNull { it.time }
    if (previous != null && System.currentTimeMillis() - previous.time in 0..30_000L)
        onLocation(historyMapGcj(previous.longitude, previous.latitude), previous.bearingDegrees())
    return HistoryMapLocationUpdates(manager, listener)
}

private fun Location.bearingDegrees(): Double? = bearing.takeIf { hasBearing() && it.isFinite() }?.toDouble()?.let {
    ((it % 360.0) + 360.0) % 360.0
}
/** Same projection policy as the original native map; map coordinates are GCJ-02, device fixes are WGS-84. */
internal fun historyMapOutsideChina(lon: Double, lat: Double): Boolean = lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271
internal fun historyMapTransformLat(x: Double, y: Double): Double {
    var r = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
    r += ((20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0) / 3.0
    r += ((20.0 * sin(y * PI) + 40.0 * sin((y / 3.0) * PI)) * 2.0) / 3.0
    r += ((160.0 * sin((y / 12.0) * PI) + 320.0 * sin((y / 30.0) * PI)) * 2.0) / 3.0
    return r
}
internal fun historyMapTransformLon(x: Double, y: Double): Double {
    var r = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
    r += ((20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0) / 3.0
    r += ((20.0 * sin(x * PI) + 40.0 * sin((x / 3.0) * PI)) * 2.0) / 3.0
    r += ((150.0 * sin((x / 12.0) * PI) + 300.0 * sin((x * PI) / 30.0)) * 2.0) / 3.0
    return r
}
internal fun historyMapWgs(lon: Double, lat: Double): Pair<Double, Double> {
    if (historyMapOutsideChina(lon, lat)) return lon to lat
    var wLon = lon; var wLat = lat
    repeat(3) {
        val dLat = historyMapTransformLat(wLon - 105.0, wLat - 35.0)
        val dLon = historyMapTransformLon(wLon - 105.0, wLat - 35.0)
        val radLat = wLat / 180.0 * PI
        val magic = 1 - 0.00669342162296594323 * sin(radLat).pow(2)
        val root = sqrt(magic)
        val mLat = dLat * 180.0 / ((6378245.0 * (1 - 0.00669342162296594323) / (magic * root)) * PI)
        val mLon = dLon * 180.0 / ((6378245.0 / root) * cos(radLat) * PI)
        wLat = lat - mLat; wLon = lon - mLon
    }
    return wLon to wLat
}
internal fun historyMapGcj(lon: Double, lat: Double): HistoryMapPoint {
    if (historyMapOutsideChina(lon, lat)) return HistoryMapPoint(lat, lon)
    var gLon = lon; var gLat = lat
    repeat(3) { val (wLon, wLat) = historyMapWgs(gLon, gLat); gLon += lon - wLon; gLat += lat - wLat }
    return HistoryMapPoint(gLat, gLon)
}
