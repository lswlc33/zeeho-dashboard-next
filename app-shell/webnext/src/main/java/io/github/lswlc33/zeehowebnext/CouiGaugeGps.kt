package io.github.lswlc33.zeehowebnext

import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal data class CouiGaugeGpsSample(val metersPerSecond: Double, val elapsedMs: Long)

/** 仅当前仪表前台会话订阅 GPS；不保存坐标、不读取缓存定位、不启动后台服务。 */
@Composable
internal fun rememberCouiGaugeGps(active: Boolean, identity: List<Any?>): CouiGaugeGpsSample? {
    val app = LocalContext.current.applicationContext
    var sample by remember(app, active, identity) { mutableStateOf<CouiGaugeGpsSample?>(null) }
    DisposableEffect(app, active, identity) {
        val manager = app.getSystemService(LocationManager::class.java)
        var accepting = active
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!accepting) return
                sample = if (location.provider == LocationManager.GPS_PROVIDER && location.hasSpeed())
                    CouiGaugeGpsSample(location.speed.toDouble(), location.elapsedRealtimeNanos / 1_000_000L)
                else null
            }
            override fun onProviderDisabled(provider: String) { if (accepting) sample = null }
            override fun onProviderEnabled(provider: String) = Unit
            @Deprecated("Required on Android 8–10")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        if (active && manager != null) {
            try {
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            } catch (_: SecurityException) { accepting = false; sample = null }
              catch (_: IllegalArgumentException) { accepting = false; sample = null }
        }
        onDispose {
            accepting = false
            if (active && manager != null) runCatching { manager.removeUpdates(listener) }
            sample = null
        }
    }
    return if (active) sample else null
}
