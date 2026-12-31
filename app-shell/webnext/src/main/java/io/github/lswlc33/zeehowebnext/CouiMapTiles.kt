package io.github.lswlc33.zeehowebnext

import android.content.SharedPreferences
import android.graphics.Bitmap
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
import kotlin.math.roundToInt

/** Location preview uses the exact provider tile geometry used by the full map. */
@Composable
fun MapTiles(latitude: Double, longitude: Double, modifier: Modifier = Modifier, height: Dp = 96.dp,
    zoom: Int = 16, dark: Boolean = false) {
    val provider = rememberMapProvider()
    val z = CouiMapTileGeometry.zoom(provider, zoom.toFloat())
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    // Boolean = 这张图是不是官方静态整图：整图按控件宽高请求，直接铺满；回退来的瓦片网格按原尺寸画。
    var frame by remember(latitude, longitude, z, dark, provider, sizePx) { mutableStateOf<Pair<Bitmap, Boolean>?>(null) }
    LaunchedEffect(latitude, longitude, z, dark, provider, sizePx) {
        if (sizePx.width <= 0 || sizePx.height <= 0) return@LaunchedEffect
        frame = withContext(Dispatchers.IO) {
            // 「几何源」「韭菜源」各用一张静态整图：预览卡很小，逐块瓦片既慢又会在卡里重复水印。
            val shot = if (CouiMapProvider.usesStaticMap(provider)) {
                val request = AmapStaticMap.request(z.toFloat(), sizePx.width, sizePx.height)
                AmapStaticMap.shot(provider, latitude, longitude, request.zoom, request.widthPx, request.heightPx, dark)
            } else null
            shot?.let { it.bitmap to true }
                ?: TileLoader.grid(provider, latitude, longitude, z, sizePx, dark)?.let { it to false }
        }
    }
    Box(modifier.fillMaxWidth().height(height).onSizeChanged { sizePx = it }) {
        frame?.let { (bitmap, isStatic) ->
            val image = bitmap.asImageBitmap()
            ComposeCanvas(Modifier.fillMaxWidth().height(height)) {
                if (isStatic) {
                    drawImage(
                        image = image,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                } else {
                    drawImage(image)
                }
            }
        }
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
 * 取值约定：`amap` = 高德免 key 瓦片（默认）、`amap2` = 几何源、`amap3` = 韭菜源。
 * 后两者都是高德静态地图，只是构建期身份不同。
 * 旧值 `tianditu` 实际也走高德瓦片，读取时回退为 `amap`，不再作为独立来源显示。
 */
object CouiMapProvider {
    const val KEY = "map_provider"
    const val AMAP = "amap"
    const val AMAP2 = "amap2"
    const val AMAP3 = "amap3"
    /** 未知或过期的值回退为默认高德瓦片，不改写用户设置。 */
    fun normalize(value: String?): String = when (value) {
        AMAP2 -> AMAP2
        AMAP3 -> AMAP3
        else -> AMAP
    }

    /** 静态整图源；每个来源各自绑定一套构建期高德身份。 */
    fun usesStaticMap(value: String): Boolean = value == AMAP2 || value == AMAP3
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

/** Provider-specific preview cache; output preserves the requested fractional camera center. */
private object TileLoader {
    private val cache = object : LruCache<CouiMapTileRequest, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: CouiMapTileRequest, value: Bitmap): Int = value.byteCount
    }
    private val failedAt = object : LruCache<CouiMapTileRequest, Long>(256) {}
    suspend fun grid(provider: String, lat: Double, lon: Double, zoom: Int, size: IntSize, dark: Boolean): Bitmap? {
        val out = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var any = false
        for (placement in CouiMapTileGeometry.viewport(provider, lat, lon, zoom, size.width, size.height, dark)) {
            val request = placement.request
            var bitmap = cache.get(request)
            if (bitmap == null) {
                val failed = failedAt.get(request)
                if (failed != null && System.currentTimeMillis() - failed < 10_000L) continue
                bitmap = couiMapSourceTile(request)
                if (bitmap == null) { failedAt.put(request, System.currentTimeMillis()); continue }
                cache.put(request, bitmap)
                failedAt.remove(request)
            }
            any = true
            canvas.drawBitmap(bitmap, null, android.graphics.RectF(placement.left.toFloat(), placement.top.toFloat(),
                (placement.left + placement.width).toFloat(), (placement.top + placement.height).toFloat()), paint)
        }
        return if (any) out else { out.recycle(); null }
    }
}

// ---------------------------------------------------------------------------
// 深色瓦片：逐像素复刻网页 --map-filter
// ---------------------------------------------------------------------------

// Navigation uses a road-only raster. Expand the light end of its palette so white
// streets remain distinct from off-white blocks, without inverting the other maps.
internal fun projectionNightColor(pixel: Int): Int {
    val r = pixel ushr 16 and 255
    val g = pixel ushr 8 and 255
    val b = pixel and 255
    val light = ((r + 2 * g + b) / 4 - 223).coerceAtLeast(0)
    val rgb = when {
        g - r > 12 && g - b > 8 -> 0x1D3E41
        b - r > 18 && b > g -> 0x173453
        r - b > 30 && r >= g -> 0x526681
        else -> 0x1C273C + 0x010101 * (light * light / 23)
    }
    return (pixel and 0xFF000000.toInt()) or rgb
}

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
internal fun mapDarkenedCopy(src: Bitmap, navigation: Boolean = false): Bitmap {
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
        if (navigation) {
            pixels[index] = projectionNightColor(pixel)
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
