package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

/**
 * One selected source for all camera states. Failure never changes the user's provider. No disk cache.
 *
 * 「高德地图 2」的官方静态图不再按瓦片逐块请求：逐块静态图会在每个瓦片边界重复水印、
 * 截断地名，拖动时看起来就是瓦片在跳；一张 512×512 的位图也比栅格瓦片重 4 倍。
 * 交互地图统一用栅格瓦片保证连续与流畅，静态整图由 [AmapStaticMap] 在视野稳定后覆盖。
 */
internal suspend fun couiMapSourceTile(request: CouiMapTileRequest, satellite: Boolean = false, navigation: Boolean = false): Bitmap? {
    // Keep ownership until withContext has actually delivered to its caller.
    var undelivered: Bitmap? = null
    try {
        val result = withContext(Dispatchers.IO) {
            val raw = suspendCancellableCoroutine { continuation ->
                var connection: HttpURLConnection? = null
                continuation.invokeOnCancellation { connection?.disconnect() }
                try {
                    val sub = Math.floorMod(request.x + request.y, 4) + 1
                    // Explicit satellite mode uses AMap's satellite raster service.
                    val endpoint = if (satellite) "https://webst0$sub.is.autonavi.com/appmaptile?style=6"
                        else "https://webrd0$sub.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8"
                    // The 512px street base has the same XYZ bounds, without baked-in POI names.
                    val layer = if (navigation) "&scl=2" else ""
                    val edge = if (navigation) 512 else 256
                    connection = NetworkHttp.open(
                        URL("$endpoint$layer&x=${request.x}&y=${request.y}&z=${request.z}"),
                        "map_tiles",
                    )
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 8_000
                    connection.setRequestProperty("User-Agent", "okhttp/4.9.2")
                    if (!continuation.isActive) return@suspendCancellableCoroutine
                    val valid = if (connection.responseCode in 200..299) couiReadMapImage(connection, edge, edge) else null
                    continuation.resume(valid) { _, image, _ -> image?.recycle() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(null)
                } finally { connection?.disconnect() }
            }.also { undelivered = it }
            if (raw != null && request.dark && !satellite) {
                val darkened = mapDarkenedCopy(raw, navigation)
                undelivered = darkened
                if (darkened !== raw) raw.recycle()
                darkened
            } else raw
        }
        undelivered = null
        return result
    } finally { undelivered?.recycle() }
}
