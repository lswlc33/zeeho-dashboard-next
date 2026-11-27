package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/** One selected source for all camera states. Failure never changes the user's provider. No disk cache. */
internal suspend fun couiMapSourceTile(request: CouiMapTileRequest): Bitmap? = withContext(Dispatchers.IO) {
    val raw = if (request.provider == CouiMapProvider.AMAP2) {
        val center = CouiMapTileGeometry.center(request.z, request.x, request.y)
        // The static service supports only z3..17; callers choose tileZoom before layout.
        if (request.z !in 3..17) return@withContext null
        CouiAmapRegeo.staticMap(center.lat, center.lon, request.z, 256, 256)?.takeIf { it.width == 512 && it.height == 512 }
    } else {
        suspendCancellableCoroutine { continuation ->
            var connection: HttpURLConnection? = null
            continuation.invokeOnCancellation { connection?.disconnect() }
            try {
                val sub = (request.x + request.y) % 4 + 1
                connection = URL("https://webrd0$sub.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=${request.x}&y=${request.y}&z=${request.z}")
                    .openConnection() as HttpURLConnection
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.setRequestProperty("User-Agent", "okhttp/4.9.2")
                if (!continuation.isActive) return@suspendCancellableCoroutine
                val image = if (connection.responseCode in 200..299) connection.inputStream.use { BitmapFactory.decodeStream(it) } else null
                val valid = image?.takeIf { it.width == 256 && it.height == 256 }
                if (valid == null) image?.recycle()
                if (continuation.isActive) continuation.resume(valid) else valid?.recycle()
            } catch (_: Exception) {
                if (continuation.isActive) continuation.resume(null)
            } finally { connection?.disconnect() }
        }
    }
    if (raw != null && request.dark) mapDarkenedCopy(raw).also { if (it !== raw) raw.recycle() } else raw
}
