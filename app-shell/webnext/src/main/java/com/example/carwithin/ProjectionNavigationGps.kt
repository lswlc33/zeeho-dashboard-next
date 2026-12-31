package com.example.carwithin

import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import io.github.lswlc33.zeehocoui.ui.ProjectionNavFix
import io.github.lswlc33.zeehowebnext.historyMapGcj

internal fun Location.projectionFix(): ProjectionNavFix? {
    val elapsedMs = elapsedRealtimeNanos / 1_000_000L
    if (SystemClock.elapsedRealtime() - elapsedMs !in 0L until 5_000L) return null
    return ProjectionNavFix(
        point = historyMapGcj(longitude, latitude),
        accuracyMeters = accuracy.toDouble().takeIf { hasAccuracy() },
        elapsedMs = elapsedMs,
        speedKph = speed.takeIf { hasSpeed() && it.isFinite() && it >= 0f }?.times(3.6),
    )
}

internal val ProjectionNavFix.validForMs get() = elapsedMs + 5_000L - SystemClock.elapsedRealtime()

/** One listener per instrument session. Removing it cannot recall an already queued fix. */
internal class ProjectionNavigationGps(
    private val manager: LocationManager,
    private val main: Handler,
    private val publish: (ProjectionNavFix?) -> Unit,
) : LocationListener {
    private val expire = Runnable { publish(null) }
    private var closed = false

    fun start() {
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, main.looper)
    }

    override fun onLocationChanged(location: Location) {
        if (closed) return
        val fix = location.projectionFix() ?: return
        main.removeCallbacks(expire)
        publish(fix)
        main.postDelayed(expire, fix.validForMs)
    }

    override fun onProviderDisabled(provider: String) {
        if (closed) return
        main.removeCallbacks(expire)
        publish(null)
    }

    override fun onProviderEnabled(provider: String) = Unit
    @Deprecated("Required on Android 8–10")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    fun close() {
        closed = true
        main.removeCallbacks(expire)
        manager.removeUpdates(this)
    }
}
