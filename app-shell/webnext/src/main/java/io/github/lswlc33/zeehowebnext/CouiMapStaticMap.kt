package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import android.util.LruCache
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.tan

/**
 * 「几何源」「韭菜源」共用的官方静态图（REST staticmap）；身份由 provider 决定。
 *
 * 为什么不在交互地图上按 XYZ 瓦片逐块请求静态图：每张静态图都会各自渲染一份地名、水印和注记，
 * 拼起来会在每个瓦片边界重复水印、截断地名；拖动时边界扫过屏幕，看起来就是「瓦片不断跳动」。
 * 另外一张 512×512 的静态图解码后是 1MB，深色还要再来一份，逐块缓存很快就把内存挤满、
 * 反复淘汰重下，画面就一直闪。这里改成**一张图覆盖整个视野**：视野稳定后请求一次，
 * 拖动/缩放期间继续用免 key 的栅格瓦片，松手再补一张整图。
 *
 * 地理口径（实测，别随手改）：staticmap 的 `zoom=s` 覆盖的地理范围是 360°/2^(s+1)，
 * 与栅格瓦片 z=s+1 相同；`scale=2` 只是把返回像素翻倍（范围不变）。所以一张请求尺寸为
 * W 的静态图，画到相机 zoom 的画布上宽度是 W * 2^(zoom - s - 1)。
 */
internal class AmapStaticMapShot(
    val bitmap: Bitmap,
    val lat: Double,
    val lon: Double,
    val zoom: Int,
    val widthPx: Int,
    val heightPx: Int,
)

/** 静态图请求参数：请求层级 + `size` 宽高（CSS 像素，scale=2 时返回两倍像素）。 */
internal data class AmapStaticRequest(val zoom: Int, val widthPx: Int, val heightPx: Int)

internal object AmapStaticMap {

    /** 接口单张上限 1024×1024，超过会被拒。 */
    private const val MAX_SIZE = 1024

    /**
     * 请求层级封顶 16：实测 17 级在 scale=2 下返回的范围和 16 级一样（服务端静默封顶），
     * 按 17 级换算会把整图画大一倍、出现「整图一出现就跳」。16 级仍由 size 补偿成 1:1。
     */
    private const val MAX_ZOOM = 16

    /** 缓存坐标格：一张瓦片再切 64 格（z17 约 5 米一格）。吸附后平移几米还能命中同一张。 */
    private const val SNAP_DIV = 64

    /** 32MB：一张 1024×1024 的 ARGB 图约 4MB，够放深浅两版再加几张拖动途中的旧图。 */
    private const val MAX_BYTES = 32 * 1024 * 1024

    private const val RETRY_MS = 15_000L

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val failedAt = ConcurrentHashMap<String, Long>()

    /** 缓存命中用的格点（吸附后的坐标 + 格索引，索引拿来拼 key，避免浮点字符串抖动）。 */
    private class Grid(val lat: Double, val lon: Double, val ix: Long, val iy: Long)

    /**
     * 按当前展示层级反算请求参数。
     *
     * 关键：请求层级 s 越低，同样的 `size` 覆盖的地图范围越大；画到画布上时宽度是
     * `size * 2^(zoom - s - 1)`。要让整图铺满视野，`size = 视野像素 * 2^(s + 1 - zoom)`，
     * 并且不超过接口的 1024 上限。
     */
    fun request(currentZoom: Float, widthPx: Int, heightPx: Int): AmapStaticRequest {
        val safeW = widthPx.coerceAtLeast(1)
        val safeH = heightPx.coerceAtLeast(1)
        var z = currentZoom.roundToInt().coerceIn(3, MAX_ZOOM)
        while (z > 3) {
            val factor = 2.0.pow((z + 1 - currentZoom).toDouble())
            if (safeW * factor <= MAX_SIZE && safeH * factor <= MAX_SIZE) break
            z--
        }
        val factor = 2.0.pow((z + 1 - currentZoom).toDouble())
        return AmapStaticRequest(
            zoom = z,
            widthPx = (safeW * factor).roundToInt().coerceIn(1, MAX_SIZE),
            heightPx = (safeH * factor).roundToInt().coerceIn(1, MAX_SIZE),
        )
    }

    /**
     * 取一张静态图。内部会吸附坐标格再请求，所以返回的 shot 带的是**吸附后**的经纬度，
     * 调用方画图时必须用它做锚点，否则标记会和底图错开。
     *
     * 缓存键 = provider + 坐标格 + zoom + size + dark（不同来源和深浅两版都分开存）。
     */
    suspend fun shot(
        provider: String,
        lat: Double,
        lon: Double,
        zoom: Int,
        widthPx: Int,
        heightPx: Int,
        dark: Boolean,
        retryFailed: Boolean = false,
    ): AmapStaticMapShot? {
        val z = zoom.coerceIn(3, MAX_ZOOM)
        val w = widthPx.coerceIn(1, MAX_SIZE)
        val h = heightPx.coerceIn(1, MAX_SIZE)
        val grid = snap(lat, lon, z)
        val key = keyOf(provider, grid, z, w, h, dark)
        cache.get(key)?.let { return AmapStaticMapShot(it, grid.lat, grid.lon, z, w, h) }
        if (dark) {
            // 深色版优先复用已缓存的白天原图只做像素变换：切深色不必再等一轮网络。
            val light = cache.get(keyOf(provider, grid, z, w, h, false))
            if (light != null) {
                val darkened = mapDarkenedCopy(light)
                cache.put(key, darkened)
                return AmapStaticMapShot(darkened, grid.lat, grid.lon, z, w, h)
            }
        }
        val now = System.currentTimeMillis()
        val failed = failedAt[key]
        if (!retryFailed && failed != null && now - failed < RETRY_MS) return null
        val raw = CouiAmapRegeo.staticMap(provider, grid.lat, grid.lon, z, w, h)
        if (raw == null) {
            failedAt[key] = now
            return null
        }
        failedAt.remove(key)
        cache.put(keyOf(provider, grid, z, w, h, false), raw)
        val out = if (dark) mapDarkenedCopy(raw) else raw
        cache.put(key, out)
        return AmapStaticMapShot(out, grid.lat, grid.lon, z, w, h)
    }

    /** 旧调用方未指定地图源时沿用几何源身份。 */
    suspend fun shot(
        lat: Double, lon: Double, zoom: Int, widthPx: Int, heightPx: Int, dark: Boolean, retryFailed: Boolean = false,
    ): AmapStaticMapShot? = shot(CouiMapProvider.AMAP2, lat, lon, zoom, widthPx, heightPx, dark, retryFailed)

    /** 用户点「重试」时清掉失败节流，让同一张图可以立刻再请求一次。 */
    fun clearFailures() = failedAt.clear()

    /** 把经纬度吸附到 1/SNAP_DIV 瓦片的格点上（墨卡托归一坐标里等距，避免高纬度横向拉伸）。 */
    private fun snap(lat: Double, lon: Double, z: Int): Grid {
        val nx = (lon + 180.0) / 360.0
        val rad = lat.coerceIn(-85.05112878, 85.05112878) * PI / 180.0
        val ny = (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
        val step = 1.0 / (SNAP_DIV * (1 shl z))
        val ix = (nx / step).roundToLong()
        val iy = (ny / step).roundToLong()
        val sx = ix * step
        val sy = iy * step
        val slon = sx * 360.0 - 180.0
        val n = PI - 2.0 * PI * sy
        val slat = (180.0 / PI) * atan(0.5 * (exp(n) - exp(-n)))
        return Grid(slat, slon, ix, iy)
    }

    private fun keyOf(provider: String, grid: Grid, z: Int, w: Int, h: Int, dark: Boolean): String =
        "$provider/$z/${grid.ix}/${grid.iy}/${w}x$h/" + (if (dark) "d" else "l")
}
