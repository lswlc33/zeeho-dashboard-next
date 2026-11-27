package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.math.pow
import kotlin.math.roundToInt

/** Private visible-session cache: no location or image is persisted, and replay frames never request tiles. */
@Composable
internal fun CouiRideTrackBasemap(view: RideTrackViewport, size: IntSize, isCurrent: () -> Boolean, modifier: Modifier = Modifier) {
    val provider = rememberMapProvider()
    val dark = COUITheme.colorScheme.isDark
    val current = rememberUpdatedState(isCurrent)
    val tiles = remember(view, size) { RideTrackPolicy.tiles(view, size.width, size.height) }
    val cache = remember(provider, dark) { object : LruCache<RideTrackTileKey, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: RideTrackTileKey, value: Bitmap): Int = value.byteCount
    } }
    var revision by remember(provider, dark) { mutableIntStateOf(0) }
    var loading by remember(provider, dark) { mutableStateOf(true) }
    var shot by remember(provider, dark) { mutableStateOf<AmapStaticMapShot?>(null) }
    val colors = COUITheme.colorScheme
    LaunchedEffect(view, size, provider, dark) {
        loading = true
        shot = null
        delay(180) // Gestures can draw cached/local geometry immediately without an IO request per movement.
        if (!current.value()) return@LaunchedEffect
        if (provider == "amap2") {
            val request = AmapStaticMap.request(view.zoom.toFloat(), size.width, size.height)
            val result = withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                if (!current.value()) return@withContext null
                val lat = RideTrackPolicy.latitude(view.y)
                val lon = RideTrackPolicy.longitude(view.x)
                // Keep images in this visible session, rather than populating the shared map cache late.
                val raw = CouiAmapRegeo.staticMap(lat, lon, request.zoom, request.widthPx, request.heightPx)
                currentCoroutineContext().ensureActive()
                if (raw == null || !current.value()) return@withContext null
                val bitmap = if (dark) mapDarkenedCopy(raw).also { if (it !== raw) raw.recycle() } else raw
                AmapStaticMapShot(bitmap, lat, lon, request.zoom, request.widthPx, request.heightPx)
            }
            currentCoroutineContext().ensureActive()
            if (!current.value()) return@LaunchedEffect
            shot = result
        }
        if (shot == null) coroutineScope {
            tiles.map { it.key }.distinct().filter { cache.get(it) == null }.chunked(4).forEach { batch ->
                ensureActive()
                if (!current.value()) return@coroutineScope
                val loaded = batch.map { tile -> async { tile to rideTrackLoadTile(tile, dark) } }.awaitAll()
                ensureActive()
                if (!current.value()) return@coroutineScope
                loaded.forEach { (tile, bitmap) -> if (bitmap != null) cache.put(tile, bitmap) }
                revision++
            }
        }
        currentCoroutineContext().ensureActive()
        if (current.value()) loading = false
    }
    // Reading revision invalidates drawing after a batch; this effect is independent of the cursor.
    val visible = remember(tiles, revision, cache) { tiles.mapNotNull { tile -> cache.get(tile.key)?.let { tile to it } } }
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            val step = 32.dp.toPx()
            var x = 0f
            while (x < this.size.width) { drawLine(colors.labelSecondary.copy(alpha = 0.1f), Offset(x, 0f), Offset(x, this.size.height)); x += step }
            var y = 0f
            while (y < this.size.height) { drawLine(colors.labelSecondary.copy(alpha = 0.1f), Offset(0f, y), Offset(this.size.width, y)); y += step }
            visible.forEach { (tile, bitmap) ->
                drawImage(bitmap.asImageBitmap(), dstOffset = IntOffset(tile.left, tile.top), dstSize = IntSize(tile.width.coerceAtLeast(1), tile.height.coerceAtLeast(1)))
            }
            shot?.let { image ->
                val ratio = view.scale / (256.0 * 2.0.pow(image.zoom))
                var centerX = RideTrackPolicy.normX(image.lon)
                while (centerX - view.x > 0.5) centerX -= 1.0
                while (centerX - view.x < -0.5) centerX += 1.0
                val width = (image.widthPx * ratio).roundToInt().coerceAtLeast(1)
                val height = (image.heightPx * ratio).roundToInt().coerceAtLeast(1)
                drawImage(image.bitmap.asImageBitmap(), dstOffset = IntOffset(
                    (size.width / 2.0 + (centerX - view.x) * view.scale - width / 2.0).roundToInt(),
                    (size.height / 2.0 + (RideTrackPolicy.normY(image.lat) - view.y) * view.scale - height / 2.0).roundToInt()),
                    dstSize = IntSize(width, height))
            }
        }
        if (shot == null && visible.isEmpty()) Card(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
            Text(stringResource(if (loading) R.string.ctr_map_loading else R.string.ctr_map_offline),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
        }
    }
}

private suspend fun rideTrackLoadTile(tile: RideTrackTileKey, dark: Boolean): Bitmap? = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { continuation ->
        var connection: HttpURLConnection? = null
        continuation.invokeOnCancellation { connection?.disconnect() }
        try {
            val host = ((tile.x + tile.y) % 4) + 1
            connection = URL("https://webrd0$host.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=${tile.x}&y=${tile.y}&z=${tile.z}").openConnection() as HttpURLConnection
            connection.connectTimeout = 6_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            if (!continuation.isActive) return@suspendCancellableCoroutine
            val raw = if (connection.responseCode in 200..299) connection.inputStream.use { BitmapFactory.decodeStream(it) } else null
            val bitmap = if (raw != null && dark) mapDarkenedCopy(raw).also { if (it !== raw) raw.recycle() } else raw
            if (continuation.isActive) continuation.resume(bitmap) else bitmap?.recycle()
        } catch (_: Exception) {
            if (continuation.isActive) continuation.resume(null)
        } finally {
            connection?.disconnect()
        }
    }
}
