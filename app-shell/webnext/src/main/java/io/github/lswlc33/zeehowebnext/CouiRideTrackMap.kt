package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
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
import androidx.compose.runtime.snapshotFlow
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Private visible-session cache: no persistence; only changing visible tile keys schedules requests. */
@Composable
internal fun CouiRideTrackBasemap(view: RideTrackViewport, size: IntSize, isCurrent: () -> Boolean, modifier: Modifier = Modifier,
    satellite: Boolean = false, interactive: Boolean = true, requestsActive: Boolean = true, darkOverride: Boolean? = null) {
    val provider = rememberMapProvider()
    // Satellite photographs retain their original colours in both themes.
    val dark = (darkOverride ?: COUITheme.colorScheme.isDark) && !satellite
    val current = rememberUpdatedState(isCurrent)
    val tiles = remember(view, size, provider, satellite) {
        RideTrackPolicy.tiles(view, size.width, size.height,
            maxZoom = if (CouiMapProvider.usesStaticMap(provider) && !satellite) 17 else 18, minZoom = 3).sortedBy { tile ->
            val dx = tile.left + tile.width / 2.0 - size.width / 2.0
            val dy = tile.top + tile.height / 2.0 - size.height / 2.0
            dx * dx + dy * dy
        }
    }
    val cache = remember(provider, dark, satellite) { object : LruCache<RideTrackTileKey, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: RideTrackTileKey, value: Bitmap): Int = value.byteCount
    } }
    var revision by remember(provider, dark, satellite) { mutableIntStateOf(0) }
    var loading by remember(provider, dark, satellite) { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    val colors = COUITheme.colorScheme
    val requestedKeys = rememberUpdatedState(tiles.map { it.key }.toSet())
    LaunchedEffect(provider, dark, satellite, retry, requestsActive) {
        if (!requestsActive) return@LaunchedEffect
        // A moving view changes pixel placement each frame. Observe key sets, finish the in-flight
        // batch, and conflate pending views so continuous playback cannot starve tile IO.
        RideTrackPolicy.collectTileRequests(snapshotFlow { requestedKeys.value }) {
            loading = true
            delay(180)
            if (!current.value()) return@collectTileRequests
            coroutineScope {
                requestedKeys.value.filter { cache.get(it) == null }.chunked(4).forEach { batch ->
                    ensureActive()
                    if (!current.value()) return@coroutineScope
                    val needed = batch.filter { it in requestedKeys.value && cache.get(it) == null }
                    val loaded = needed.map { tile -> async { tile to couiMapSourceTile(CouiMapTileRequest(provider, tile.z, tile.x, tile.y, dark), satellite = satellite) } }.awaitAll()
                    ensureActive()
                    if (!current.value()) return@coroutineScope
                    loaded.forEach { (tile, bitmap) -> if (bitmap != null) cache.put(tile, bitmap) }
                    if (loaded.isNotEmpty()) revision++
                }
            }
            currentCoroutineContext().ensureActive()
            if (current.value()) loading = false
        }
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

        }
        if (visible.isEmpty() && interactive && !loading) Card(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
            Text(stringResource(if (loading) R.string.ctr_map_loading else R.string.map_basemap_unavailable),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
            if (!loading && interactive) io.github.suqi8.coui.kmp.basic.Button(onClick = { if (current.value()) retry++ }) { Text(stringResource(R.string.map_basemap_retry)) }
        }
    }
}