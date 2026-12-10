package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/** One selected source for all camera states. Failure never changes the user's provider. No disk cache. */
internal suspend fun couiMapSourceTile(request: CouiMapTileRequest, satellite: Boolean = false): Bitmap? {
    // Keep ownership until withContext has actually delivered to its caller.
    var undelivered: Bitmap? = null
    try {
        val result = withContext(Dispatchers.IO) {
            val raw = (if (request.provider == CouiMapProvider.AMAP2 && !satellite) {
                val center = CouiMapTileGeometry.center(request.z, request.x, request.y)
                // Static zoom is measured one level below XYZ for size=256, scale=2.
                val staticZoom = CouiMapTileGeometry.staticZoom(request.z) ?: return@withContext null
                CouiAmapRegeo.staticMap(center.lat, center.lon, staticZoom, 256, 256)
            } else {
                suspendCancellableCoroutine { continuation ->
                    var connection: HttpURLConnection? = null
                    continuation.invokeOnCancellation { connection?.disconnect() }
                    try {
                        val sub = Math.floorMod(request.x + request.y, 4) + 1
                        // Explicit satellite mode uses AMap's satellite raster service. The static REST
                        // service has no satellite layer; failures never change the saved provider.
                        val endpoint = if (satellite) "https://webst0$sub.is.autonavi.com/appmaptile?style=6"
                            else "https://webrd0$sub.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8"
                        connection = NetworkHttp.open(
                            URL("$endpoint&x=${request.x}&y=${request.y}&z=${request.z}"),
                            "map_tiles",
                        )
                        connection.instanceFollowRedirects = false
                        connection.connectTimeout = 8_000
                        connection.readTimeout = 8_000
                        connection.setRequestProperty("User-Agent", "okhttp/4.9.2")
                        if (!continuation.isActive) return@suspendCancellableCoroutine
                        val valid = if (connection.responseCode in 200..299) couiReadMapImage(connection, 256, 256) else null
                        continuation.resume(valid) { _, image, _ -> image?.recycle() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (continuation.isActive) continuation.resume(null)
                    } finally { connection?.disconnect() }
                }
            }).also { undelivered = it }
            if (raw != null && request.dark && !satellite) {
                val darkened = mapDarkenedCopy(raw)
                undelivered = darkened
                if (darkened !== raw) raw.recycle()
                darkened
            } else raw
        }
        undelivered = null
        return result
    } finally { undelivered?.recycle() }
}
