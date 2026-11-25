package io.github.lswlc33.zeehowebnext

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.tan

/**
 * 爱车页「停车位置」的真实地图瓦片（原版用 Leaflet + 高德瓦片）。
 *
 * 为什么自研：COUI 没有地图组件，项目也没接地图 SDK。这里直接按 Web Mercator 公式算出
 * 以目标经纬度为中心的 3×3 瓦片，用 Canvas 拼成一张图——和原版 .mapbox 的视觉一致，
 * 且不引入任何第三方依赖（瓦片用的就是原版那套 autonavi 接口）。
 *
 * 坐标系说明：高德瓦片是 GCJ-02，原版同样直接把 WGS-84 车机坐标拿去取瓦片（有几十米偏移），
 * 这里保持同一口径，避免和原版位置不一致。
 *
 * 深色口径（2026-11-24 用户反馈修正）：不再依赖 Compose 的 ColorFilter / 半透明遮罩——
 * 那个方案在目标机型上会被渲染路径吞掉，地图看着仍是白天图。现在改成**下载后逐像素变换**
 * 出一张暗色位图（等价于网页 `--map-filter`），再原样绘制；深浅两版位图分开缓存，不会串色。
 */
@Composable
fun MapTiles(
    latitude: Double,
    longitude: Double,
    modifier: Modifier = Modifier,
    height: Dp = 96.dp,
    zoom: Int = 16,
    dark: Boolean = false,
) {
    // 地图源做成可观察状态（[rememberMapProvider]）：用户在下拉里换源后这里立刻重组，
    // 不会像以前那样「设置了但地图根本不读这个值」而毫无变化。
    val provider = rememberMapProvider()
    // 高德瓦片在 z19+ 是 202 字节的空白图（实测），直接用会整块纯黑，只剩地名图例也消失。
    // 这里把取瓦片层级封顶到 18；超过 18 仍用 18 级瓦片 cover 放大——地图始终有图 + 地标。
    val effectiveZoom = zoom.coerceIn(3, 18)
    // 静态图接口要按控件像素尺寸算 size，所以先量一下自己多大（0 = 还没测量完）。
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    // dark / provider 都进 key：切主题、切地图源时必须重新取（并换缓存里那一版）位图。
    // 值里的 Boolean 标记这张图是不是静态图：静态图按控件宽高比请求、直接铺满；回退来的瓦片
    // 仍是 1024 方形网格图，要按 cover 裁切，否则会被拉成长条变形。
    var frame by remember(latitude, longitude, effectiveZoom, dark, provider) {
        mutableStateOf<Pair<Bitmap, Boolean>?>(null)
    }

    // 只有静态图需要尺寸；瓦片模式把它折成 Zero 当 key，布局完成的那一次 onSizeChanged
    // 就不会白白触发一遍「重下同一张瓦片」。
    val requiredSize = if (provider == CouiMapProvider.AMAP2) sizePx else IntSize.Zero

    LaunchedEffect(latitude, longitude, effectiveZoom, dark, provider, requiredSize) {
        // 静态图必须知道控件尺寸；还没测量到时先不请求，等 onSizeChanged 把它填上再触发。
        if (provider == CouiMapProvider.AMAP2 && (sizePx.width <= 0 || sizePx.height <= 0)) return@LaunchedEffect
        frame = withContext(Dispatchers.IO) {
            val staticBitmap = if (provider == CouiMapProvider.AMAP2) {
                runCatching {
                    val request = AmapStaticMap.request(effectiveZoom.toFloat(), sizePx.width, sizePx.height)
                    AmapStaticMap.shot(latitude, longitude, request.zoom, request.widthPx, request.heightPx, dark)?.bitmap
                }.getOrNull()
            } else {
                null
            }
            if (staticBitmap != null) {
                staticBitmap to true
            } else {
                // 静态图失败（没网、key 额度用完、签名被拒）一律回退瓦片：宁可画旧样式，也不能留空。
                runCatching { TileLoader.grid(latitude, longitude, effectiveZoom, dark) }.getOrNull()?.let { it to false }
            }
        }
    }

    Box(modifier = modifier.fillMaxWidth().height(height).onSizeChanged { sizePx = it }) {
        val frameValue = frame
        if (frameValue != null) {
            val image = frameValue.first.asImageBitmap()
            val isStatic = frameValue.second
            ComposeCanvas(Modifier.fillMaxWidth().height(height)) {
                if (isStatic) {
                    // 静态图就是按这个控件的宽高比请求的，直接铺满，不再裁切（裁掉就没地名了）。
                    drawImage(
                        image = image,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                } else {
                    // cover：先按短边铺满，再居中裁切多余部分，保持瓦片比例不变形。
                    val scale = max(size.width / image.width, size.height / image.height)
                    val drawWidth = image.width * scale
                    val drawHeight = image.height * scale
                    val left = (size.width - drawWidth) / 2f
                    val top = (size.height - drawHeight) / 2f
                    drawImage(
                        image = image,
                        dstOffset = IntOffset(left.toInt(), top.toInt()),
                        dstSize = IntSize(drawWidth.toInt(), drawHeight.toInt()),
                    )
                }
            }
        }
        // 失败时不画错误文案：卡片本身已有位置状态行，留空白底即可。
    }
}

// ---------------------------------------------------------------------------
// 地图源：唯一可观察来源
// ---------------------------------------------------------------------------

/**
 * 地图源（SharedPreferences `coui_ui` 里的 `map_provider`）。
 *
 * 为什么单独搞一层：设置页只负责把值写进 SharedPreferences，而地图渲染必须**订阅**这个值，
 * 否则切换后要等页面重建才生效（用户反馈的「换了地图源没反应」就是这个）。
 *
 * 取值约定：`amap` = 高德免 key 瓦片（默认）、`amap2` = 高德静态地图、`tianditu` = 天地图。
 * 天地图需要自己的 token，项目里没有可用 token，所以它目前仍走瓦片，见 [rememberMapProvider] 的说明。
 */
object CouiMapProvider {
    const val KEY = "map_provider"
    const val AMAP = "amap"
    const val AMAP2 = "amap2"
    const val TIANDITU = "tianditu"

    /** 只认这三个值；其它（含空串、老版本脏数据）一律当默认的 amap，不要让地图整块消失。 */
    fun normalize(value: String?): String = when (value) {
        AMAP2 -> AMAP2
        TIANDITU -> TIANDITU
        else -> AMAP
    }
}

/**
 * 读取并订阅地图源。任何地图组件都应该用它，而不是自己去 getString 一次。
 *
 * 订阅方式选 `OnSharedPreferenceChangeListener` 而不是轮询：设置页写的是同一份
 * `coui_ui` 实例（`getSharedPreferences` 有进程内缓存），监听器就一定收得到变更。
 * 监听器必须被 remember 强引用，SharedPreferences 内部只持弱引用。
 */
@Composable
fun rememberMapProvider(): String {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("coui_ui", 0) }
    // 用 MutableState 显式持有，而不是 `var provider by remember`：监听器里要写回它，
    // 显式 state 的捕获语义最直白，也不依赖编译器对「局部委托属性被闭包捕获」的处理。
    val provider = remember(preferences) {
        mutableStateOf(CouiMapProvider.normalize(preferences.getString(CouiMapProvider.KEY, null)))
    }
    val listener = remember(preferences) {
        SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            // key 为 null 表示 clear()/全部替换；这种情况也重新读一遍最稳。
            if (key == null || key == CouiMapProvider.KEY) {
                provider.value = CouiMapProvider.normalize(changed?.getString(CouiMapProvider.KEY, null))
            }
        }
    }
    DisposableEffect(preferences, listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return provider.value
}

// ---------------------------------------------------------------------------
// 高德静态地图（地图源 amap2）：请求参数换算 + 内存缓存
// ---------------------------------------------------------------------------

/** 一张已取回的静态图：位图 + 它真正对应的中心/层级/请求尺寸（画的时候要拿它做地理锚定）。 */
internal class AmapStaticMapShot(
    val bitmap: Bitmap,
    val lat: Double,
    val lon: Double,
    val zoom: Int,
    val widthPx: Int,
    val heightPx: Int,
)

/** 静态图请求参数：请求层级 + `size` 宽高（都是「该层级下的地图像素」，不是屏幕像素）。 */
internal data class AmapStaticRequest(val zoom: Int, val widthPx: Int, val heightPx: Int)

internal object AmapStaticMap {

    /** 接口单张上限 1024×1024，超过会被拒。 */
    private const val MAX_SIZE = 1024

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
     * 为什么不是直接拿当前层级去请求：静态图最大只有 1024×1024，而手机地图区可能有 1100×1700 像素；
     * 请求层级降一级就能覆盖两倍地理范围，配合 `scale=2`（返回两倍像素）仍是 1:1 清晰。
     */
    fun request(currentZoom: Float, widthPx: Int, heightPx: Int): AmapStaticRequest {
        val safeW = widthPx.coerceAtLeast(1)
        val safeH = heightPx.coerceAtLeast(1)
        // 静态图最高 17 级（高德限制），比它高的展示层级靠拉伸已有像素。
        var z = currentZoom.roundToInt().coerceIn(3, 17)
        while (z > 3) {
            val shrink = 2.0.pow((currentZoom - z).toDouble())
            if ((safeW / shrink) <= MAX_SIZE && (safeH / shrink) <= MAX_SIZE) break
            z--
        }
        val shrink = 2.0.pow((currentZoom - z).toDouble())
        return AmapStaticRequest(
            zoom = z,
            widthPx = (safeW / shrink).roundToInt().coerceIn(1, MAX_SIZE),
            heightPx = (safeH / shrink).roundToInt().coerceIn(1, MAX_SIZE),
        )
    }

    /**
     * 取一张静态图。内部会吸附坐标格再请求，所以返回的 shot 带的是**吸附后**的经纬度，
     * 调用方画图时必须用它做锚点，否则标记会和底图错开。
     *
     * 缓存键 = 坐标格 + zoom + size + dark（深浅两版分开存，切主题不会串色）。
     */
    suspend fun shot(lat: Double, lon: Double, zoom: Int, widthPx: Int, heightPx: Int, dark: Boolean): AmapStaticMapShot? {
        val z = zoom.coerceIn(3, 17)
        val w = widthPx.coerceIn(1, MAX_SIZE)
        val h = heightPx.coerceIn(1, MAX_SIZE)
        val grid = snap(lat, lon, z)
        val key = keyOf(grid, z, w, h, dark)
        cache.get(key)?.let { return AmapStaticMapShot(it, grid.lat, grid.lon, z, w, h) }
        if (dark) {
            // 深色版优先复用已缓存的白天原图只做像素变换：切深色不必再等一轮网络。
            val light = cache.get(keyOf(grid, z, w, h, false))
            if (light != null) {
                val darkened = mapDarkenedCopy(light)
                cache.put(key, darkened)
                return AmapStaticMapShot(darkened, grid.lat, grid.lon, z, w, h)
            }
        }
        val now = System.currentTimeMillis()
        val failed = failedAt[key]
        if (failed != null && now - failed < RETRY_MS) return null
        val raw = CouiAmapRegeo.staticMap(grid.lat, grid.lon, z, w, h)
        if (raw == null) {
            failedAt[key] = now
            return null
        }
        failedAt.remove(key)
        cache.put(keyOf(grid, z, w, h, false), raw)
        val out = if (dark) mapDarkenedCopy(raw) else raw
        cache.put(key, out)
        return AmapStaticMapShot(out, grid.lat, grid.lon, z, w, h)
    }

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

    private fun keyOf(grid: Grid, z: Int, w: Int, h: Int, dark: Boolean): String =
        "${z}/${grid.ix}/${grid.iy}/${w}x$h/" + (if (dark) "d" else "l")
}

/** 瓦片下载与拼接（3×3 网格）。 */
private object TileLoader {
    // 深浅两版位图分开缓存：同一片瓦片在切主题后要立刻换色，不能靠「重下同一张再改」串色。
    // 32MB 够同时装下 9 片白天原图 + 9 片暗化图（每片 512×512×4B≈1MB），切主题不会抖。
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    // 失败节流：一次网络抖动不该被每次重组放大成请求风暴。
    private val failedAt = ConcurrentHashMap<String, Long>()

    // 与原版 ui.js 的 amapTileUrl 同一套接口与参数。
    // 注意：带上 scl=2 拿到的是 2 倍像素但**没有中文地名**的纯底图；去掉 scl 才有地名标识。
    // 用户反馈「看不到地名」→ 这里用默认 256px 带地名的瓦片（清晰度靠 cover 放大即可）。
    private fun url(z: Int, x: Int, y: Int, sub: Int) =
        "https://webrd0$sub.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=$x&y=$y&z=$z"

    fun grid(lat: Double, lon: Double, zoom: Int, dark: Boolean): Bitmap? {
        val n = 1 shl zoom
        val latRad = lat * PI / 180.0
        val xTile = (lon + 180.0) / 360.0 * n
        val yTile = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
        val cx = floor(xTile).toInt()
        val cy = floor(yTile).toInt()
        // 拼成 1024×1024 而不是 3×512=1536：预览卡只有 116dp 高（3x 屏约 350px），
        // 1536 那张占 9.4MB，纯属浪费内存；1024 够清晰且只要 4MB。
        val out = Bitmap.createBitmap(GRID_PX, GRID_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(if (dark) MAP_DARK_BACKGROUND else MAP_LIGHT_BACKGROUND)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var any = false
        for (dx in -1..1) for (dy in -1..1) {
            val tx = ((cx + dx) % n + n) % n
            val ty = (cy + dy).coerceIn(0, n - 1)
            val sub = min(3, Math.abs(tx + ty) % 4) + 1
            val tile = tile(zoom, tx, ty, sub, dark) ?: continue
            any = true
            val slot = ((dx + 1) * SLOT_PX).toFloat()
            canvas.drawBitmap(
                tile,
                null,
                android.graphics.RectF(slot, ((dy + 1) * SLOT_PX).toFloat(), slot + SLOT_PX, ((dy + 2) * SLOT_PX).toFloat()),
                paint,
            )
        }
        return if (any) out else null
    }

    private fun tile(z: Int, x: Int, y: Int, sub: Int, dark: Boolean): Bitmap? {
        val key = "$z/$x/$y/" + (if (dark) "d" else "l")
        cache.get(key)?.let { return it }
        // 深色版优先复用已缓存的白天原图，只做像素变换：用户切到深色后不必再等一轮网络，
        // 也不会出现「切了深色地图还是白的」那种空窗。
        val lightKey = "$z/$x/$y/l"
        if (dark) {
            val light = cache.get(lightKey)
            if (light != null) {
                val darkened = mapDarkenedCopy(light)
                cache.put(key, darkened)
                return darkened
            }
        }
        val now = System.currentTimeMillis()
        val failed = failedAt[key]
        if (failed != null && now - failed < TILE_RETRY_MS) return null
        val raw = fetch(url(z, x, y, sub))
        if (raw == null) {
            failedAt[key] = now
            return null
        }
        failedAt.remove(key)
        // 白天原图顺手也缓存一份，切回浅色时不用再下。
        cache.put(lightKey, raw)
        val tile = if (dark) mapDarkenedCopy(raw) else raw
        cache.put(key, tile)
        return tile
    }

    private fun fetch(address: String): Bitmap? = try {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "okhttp/4.9.2")
        }
        connection.inputStream.use { BitmapFactory.decodeStream(it) }
    } catch (_: Exception) {
        null
    }

    private const val TILE_RETRY_MS = 10_000L

    /** 拼图边长与每片占位（3×341≈1024）：保留 3×3 结构，但不为 512 原始尺寸付内存。 */
    private const val GRID_PX = 1024
    private const val SLOT_PX = GRID_PX / 3
}

// ---------------------------------------------------------------------------
// 深色瓦片：逐像素复刻网页 --map-filter
// ---------------------------------------------------------------------------

/**
 * 把白天瓦片复制一份并做「invert + hue-rotate(180°) + brightness .88 + contrast .92
 * + saturate .7」的像素变换，得到真正的深底浅字地图。
 *
 * 为什么在像素层做：Compose 的 `drawImage(colorFilter=...)` 在目标机型上不稳定（用户实测
 * 没有效果），叠加半透明遮罩又会把街道文字一起压暗、地图看起来仍像白天图。像素层一次算好，
 * 之后就是普通位图绘制，任何渲染路径都绕不开。
 *
 * 系数由 CSS 滤镜链依次合成（见 [MapDarkFilter]），运行时只做一次 3×3 + 偏移的乘加。
 */
internal fun mapDarkenedCopy(src: Bitmap): Bitmap {
    val width = src.width
    val height = src.height
    if (width <= 0 || height <= 0) return src
    val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height)
    src.getPixels(pixels, 0, width, 0, 0, width, height)
    val rr = MapDarkFilter.r
    val gg = MapDarkFilter.g
    val bb = MapDarkFilter.b
    for (index in pixels.indices) {
        val pixel = pixels[index]
        val alpha = pixel ushr 24
        if (alpha == 0) {
            pixels[index] = 0
            continue
        }
        val r = ((pixel shr 16) and 0xFF).toFloat()
        val g = ((pixel shr 8) and 0xFF).toFloat()
        val b = (pixel and 0xFF).toFloat()
        val nr = (rr[0] * r + rr[1] * g + rr[2] * b + rr[3]).toInt().coerceIn(0, 255)
        val ng = (gg[0] * r + gg[1] * g + gg[2] * b + gg[3]).toInt().coerceIn(0, 255)
        val nb = (bb[0] * r + bb[1] * g + bb[2] * b + bb[3]).toInt().coerceIn(0, 255)
        pixels[index] = (alpha shl 24) or (nr shl 16) or (ng shl 8) or nb
    }
    out.setPixels(pixels, 0, width, 0, 0, width, height)
    return out
}

/**
 * 网页 `--map-filter: invert(1) hue-rotate(180deg) brightness(.88) contrast(.92) saturate(.7)`
 * 的通道矩阵（输出空间 0..255）。
 *
 * 合成顺序必须与 CSS 一致：反相 → 色相旋转 → 亮度 → 对比度 → 饱和度。
 * hue-rotate 用 Filter Effects 规范的 180° 特化矩阵；contrast 绕 0.5 展开；saturation 用
 * 0.213/0.715/0.072 的 luma 权重。最后统一把 0..1 的系数/偏移换到 0..255。
 */
private object MapDarkFilter {
    /** 每行 = [r 系数, g 系数, b 系数, 常量偏移]。 */
    val r: FloatArray
    val g: FloatArray
    val b: FloatArray

    init {
        // 1) invert：v' = -v + 1
        var m = doubleArrayOf(-1.0, 0.0, 0.0, 0.0, -1.0, 0.0, 0.0, 0.0, -1.0)
        var o = doubleArrayOf(1.0, 1.0, 1.0)

        // 2) hue-rotate(180deg)：cos=-1, sin=0
        val hue = doubleArrayOf(
            -0.574, 1.430, 0.144,
            0.426, 0.430, 0.144,
            0.426, 1.430, -0.856,
        )
        m = multiplyMatrix(hue, m)
        o = multiplyVector(hue, o)

        // 3) brightness(.88)
        val brightness = 0.88
        m = m.map { it * brightness }.toDoubleArray()
        o = o.map { it * brightness }.toDoubleArray()

        // 4) contrast(.92)：绕 0.5 展开
        val contrast = 0.92
        m = m.map { it * contrast }.toDoubleArray()
        o = o.map { (it - 0.5) * contrast + 0.5 }.toDoubleArray()

        // 5) saturate(.7)
        val s = 0.7
        val sat = doubleArrayOf(
            0.213 + s * 0.787, 0.715 - s * 0.715, 0.072 - s * 0.072,
            0.213 - s * 0.213, 0.715 + s * 0.285, 0.072 - s * 0.072,
            0.213 - s * 0.213, 0.715 - s * 0.715, 0.072 + s * 0.928,
        )
        m = multiplyMatrix(sat, m)
        o = multiplyVector(sat, o)

        // 矩阵在 0..1 空间推导；像素是 0..255，所以 out = M*in + o*255：
        // 线性系数原样保留，只有常量偏移要乘 255（系数再乘 255 会把图彻底打白）。
        r = floatArrayOf(m[0].toFloat(), m[1].toFloat(), m[2].toFloat(), (o[0] * 255.0).toFloat())
        g = floatArrayOf(m[3].toFloat(), m[4].toFloat(), m[5].toFloat(), (o[1] * 255.0).toFloat())
        b = floatArrayOf(m[6].toFloat(), m[7].toFloat(), m[8].toFloat(), (o[2] * 255.0).toFloat())
    }

    /** 3×3 行主序矩阵相乘。 */
    private fun multiplyMatrix(left: DoubleArray, right: DoubleArray): DoubleArray = doubleArrayOf(
        left[0] * right[0] + left[1] * right[3] + left[2] * right[6],
        left[0] * right[1] + left[1] * right[4] + left[2] * right[7],
        left[0] * right[2] + left[1] * right[5] + left[2] * right[8],
        left[3] * right[0] + left[4] * right[3] + left[5] * right[6],
        left[3] * right[1] + left[4] * right[4] + left[5] * right[7],
        left[3] * right[2] + left[4] * right[5] + left[5] * right[8],
        left[6] * right[0] + left[7] * right[3] + left[8] * right[6],
        left[6] * right[1] + left[7] * right[4] + left[8] * right[7],
        left[6] * right[2] + left[7] * right[5] + left[8] * right[8],
    )

    /** 矩阵作用于向量（用于把偏移量一起传递下去）。 */
    private fun multiplyVector(matrix: DoubleArray, vector: DoubleArray): DoubleArray = doubleArrayOf(
        matrix[0] * vector[0] + matrix[1] * vector[1] + matrix[2] * vector[2],
        matrix[3] * vector[0] + matrix[4] * vector[1] + matrix[5] * vector[2],
        matrix[6] * vector[0] + matrix[7] * vector[1] + matrix[8] * vector[2],
    )
}

// 瓦片没加载出来的空档底色（深色比起暗化后的瓦片再深一点，加载过程不闪白）。
// 用 val 而不是 const：0xFFxxxxxx 是 Long 字面量，.toInt() 不是 Kotlin 的编译期常量表达式。
private val MAP_LIGHT_BACKGROUND: Int = 0xFFECF0F3.toInt()
private val MAP_DARK_BACKGROUND: Int = 0xFF141E28.toInt()
