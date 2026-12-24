package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Handler
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.contentOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.snapshotter.MapSnapshot
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlin.math.atan2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Produces navigation content frames independently from the phone window. */
internal class ProjectionNavigationRenderer(
    context: Context,
    private val main: Handler,
    private val preview: VideoPreview,
    private val args: JsonObject,
    private val onError: (String) -> Unit,
) {
    private data class Point(val latitude: Double, val longitude: Double)
    private val appContext = context.applicationContext
    private val width = ((args["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1280).coerceIn(320, 3840)
    private val height = ((args["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 720).coerceIn(240, 2160)
    private val dark = (args["dark"] as? JsonPrimitive)?.contentOrNull == "true"
    private val mode = (args["mode"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val heading = (args["heading"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    private val distanceMeters = (args["distanceMeters"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0L
    private val durationSeconds = (args["durationSeconds"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0L
    private val origin = point(args["origin"] as? JsonObject)
    private val destination = point(args["destination"] as? JsonObject)
    private val destinationName = ((args["destination"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val instruction = (args["instruction"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val instructionDistance = (args["instructionDistance"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0L
    private val route = points(args["route"] as? JsonArray)
    private val places = ((args["places"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::pointWithName) } ?: emptyList()).take(5)
    private var snapshotter: MapSnapshotter? = null
    private var base: Bitmap? = null
    private var routePixels: List<PointF> = emptyList()
    private var destinationPixel: PointF? = null
    private var originPixel: PointF? = null
    private var placePixels: List<Pair<PointF, String>> = emptyList()
    private var running = false
    private var fallbackMode = false
    private var fallbackNotified = false
    private val fps = 10L
    private val frameTick = object : Runnable {
        override fun run() {
            if (!running) return
            drawFrame()
            main.postDelayed(this, 1000L / fps)
        }
    }

    fun start(): Boolean {
        if (running) return true
        val home = origin ?: return false
        running = true
        // Render a usable route frame immediately. The online vector style is an
        // enhancement and may be unavailable while the phone is connected to the
        // vehicle Wi‑Fi, so it must never be the only source of frames.
        useFallback(null)
        try {
            MapLibre.getInstance(appContext)
            val target = wgs84(home)
            val camera = CameraPosition.Builder().target(LatLng(target.latitude, target.longitude)).zoom(16.4).tilt(58.0).bearing(heading).build()
            val options = MapSnapshotter.Options(width, height)
                .withStyle(if (dark) DARK_STYLE else DAY_STYLE)
                .withCameraPosition(camera)
                .withLogo(false)
                .withAttribution(true)
                .withLocalIdeographFontFamily("sans-serif")
            val next = MapSnapshotter(appContext, options)
            snapshotter = next
            next.start(object : MapSnapshotter.SnapshotReadyCallback {
                override fun onSnapshotReady(snapshot: MapSnapshot) {
                    if (!running) return
                    fallbackMode = false
                    val bitmap = snapshot.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                    base?.recycle()
                    base = bitmap
                    routePixels = route.mapNotNull { snapshot.pixelForLatLng(LatLng(wgs84(it).latitude, wgs84(it).longitude)) }
                    originPixel = snapshot.pixelForLatLng(LatLng(target.latitude, target.longitude))
                    destinationPixel = destination?.let { point -> val value = wgs84(point); snapshot.pixelForLatLng(LatLng(value.latitude, value.longitude)) }
                    placePixels = places.mapNotNull { (point, name) ->
                        val value = wgs84(point)
                        snapshot.pixelForLatLng(LatLng(value.latitude, value.longitude))?.let { it to name }
                    }
                    drawFrame()
                    startFrameLoop()
                }
            }, object : MapSnapshotter.ErrorHandler {
                override fun onError(error: String) {
                    if (running) useFallback("导航底图不可用，已切换简化导航图：$error")
                }
            })
            return true
        } catch (failure: RuntimeException) {
            snapshotter = null
            useFallback("导航底图不可用，已切换简化导航图：" + (failure.message ?: failure.javaClass.simpleName))
            return true
        }
    }

    fun stop() {
        running = false
        main.removeCallbacks(frameTick)
        snapshotter?.cancel()
        snapshotter = null
        base?.recycle()
        base = null
        preview.clear()
    }

    private fun startFrameLoop() {
        main.removeCallbacks(frameTick)
        main.post(frameTick)
    }

    /**
     * Builds an offline-safe base frame from the route coordinates. This intentionally
     * contains no labels from an external provider: it is a clear route canvas that keeps
     * the destination, next turn and distance visible until a real map snapshot arrives.
     */
    private fun useFallback(message: String?) {
        if (!running) return
        fallbackMode = true
        if (!message.isNullOrBlank() && !fallbackNotified) {
            fallbackNotified = true
            onError(message)
        }
        val points = buildList {
            addAll(route)
            origin?.let(::add)
            destination?.let(::add)
        }
        val projected = projectFallback(points)
        routePixels = projected.take(route.size)
        var cursor = route.size
        originPixel = origin?.let { projected.getOrNull(cursor++) }
        destinationPixel = destination?.let { projected.getOrNull(cursor) }
        placePixels = places.mapNotNull { (place, name) ->
            projectFallback(listOf(place)).firstOrNull()?.let { it to name }
        }
        base?.recycle()
        base = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            val background = if (dark) Color.rgb(9, 20, 31) else Color.rgb(231, 239, 242)
            canvas.drawColor(background)
            drawFallbackGrid(canvas)
        }
        drawFrame()
        startFrameLoop()
    }

    private fun projectFallback(points: List<Point>): List<PointF> {
        if (points.isEmpty()) return emptyList()
        val minLon = points.minOf { it.longitude }
        val maxLon = points.maxOf { it.longitude }
        val minLat = points.minOf { it.latitude }
        val maxLat = points.maxOf { it.latitude }
        val lonSpan = (maxLon - minLon).coerceAtLeast(0.00001)
        val latSpan = (maxLat - minLat).coerceAtLeast(0.00001)
        val scale = layoutScale()
        val left = 42f * scale
        val right = width - 42f * scale
        val top = 166f * scale
        val bottom = height - 166f * scale
        val usableWidth = (right - left).coerceAtLeast(1f)
        val usableHeight = (bottom - top).coerceAtLeast(1f)
        return points.map { point ->
            val x = left + (((point.longitude - minLon) / lonSpan).toFloat() * usableWidth)
            val y = bottom - (((point.latitude - minLat) / latSpan).toFloat() * usableHeight)
            PointF(x, y)
        }
    }

    private fun drawFallbackGrid(canvas: Canvas) {
        val scale = layoutScale()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (1f * scale).coerceAtLeast(1f)
            color = if (dark) Color.argb(55, 170, 210, 230) else Color.argb(55, 70, 100, 110)
        }
        val step = (96f * scale).coerceAtLeast(48f)
        var x = 0f
        while (x <= width) { canvas.drawLine(x, 0f, x, height.toFloat(), paint); x += step }
        var y = 0f
        while (y <= height) { canvas.drawLine(0f, y, width.toFloat(), y, paint); y += step }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) Color.argb(170, 200, 225, 235) else Color.argb(170, 45, 70, 80)
            textSize = (18f * scale).coerceAtLeast(12f)
        }
        canvas.drawText("离线导航图", 34f * scale, height - 116f * scale, label)
    }

    private fun drawFrame() {
        val source = base ?: return
        if (!running) return
        val frame = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(frame)
        val scale = layoutScale()
        drawRoute(canvas, scale)
        drawPlaces(canvas, scale)
        drawTopCard(canvas, scale)
        drawBottomCard(canvas, scale)
        drawCompass(canvas, scale)
        preview.update(frame)
        frame.recycle()
    }

    private fun layoutScale(): Float {
        // Keep the same physical card proportions in portrait and landscape. The
        // old landscape-only scale made portrait output tiny and left most of the
        // frame empty.
        val portrait = height > width
        val value = if (portrait) min(width / 720f, height / 1280f)
        else min(width / 1280f, height / 720f)
        return value.coerceIn(0.5f, 2f)
    }

    private fun drawRoute(canvas: Canvas, scale: Float) {
        if (routePixels.size > 1) {
            val path = Path().apply { moveTo(routePixels.first().x, routePixels.first().y) }
            routePixels.drop(1).forEach { path.lineTo(it.x, it.y) }
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 17f * scale; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.argb(110, 30, 138, 255) }
            canvas.drawPath(path, glow)
            glow.strokeWidth = 7f * scale
            glow.color = if (dark) Color.rgb(115, 214, 255) else Color.rgb(22, 107, 255)
            canvas.drawPath(path, glow)
        }
        originPixel?.let { drawPin(canvas, it, Color.rgb(26, 116, 255), scale) }
        destinationPixel?.let { drawPin(canvas, it, Color.rgb(240, 67, 67), scale) }
    }

    private fun drawPlaces(canvas: Canvas, scale: Float) {
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 158, 11); style = Paint.Style.FILL }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 21f * scale; setShadowLayer(5f * scale, 0f, 1f * scale, Color.BLACK) }
        placePixels.forEachIndexed { index, (point, name) ->
            canvas.drawCircle(point.x, point.y, 6f * scale, dot)
            if (index < 3 && name.isNotBlank()) canvas.drawText(name.take(12), point.x + 9f * scale, point.y - 8f * scale, text)
        }
    }

    private fun drawTopCard(canvas: Canvas, scale: Float) {
        val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(226, 11, 24, 39) }
        val left = 24f * scale
        val top = 22f * scale
        val right = min(width.toFloat() - 24f * scale, 560f * scale)
        val bottom = 132f * scale
        canvas.drawRoundRect(RectF(left, top, right, bottom), 22f * scale, 22f * scale, card)
        val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 48f * scale; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        canvas.drawText("↗", left + 18f * scale, top + 58f * scale, arrow)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 26f * scale; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val detail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 220, 232, 241); textSize = 18f * scale }
        canvas.drawText(if (instruction.isBlank()) "沿路线行驶" else instruction.take(24), left + 86f * scale, top + 38f * scale, title)
        canvas.drawText(if (instructionDistance > 0) "${instructionDistance} 米后" else modeLabel(), left + 86f * scale, top + 77f * scale, detail)
        if (destinationName.isNotBlank()) canvas.drawText(destinationName.take(22), left + 86f * scale, top + 105f * scale, detail)
    }

    private fun drawBottomCard(canvas: Canvas, scale: Float) {
        val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(226, 11, 24, 39) }
        val left = 24f * scale
        val bottom = height - 20f * scale
        val top = bottom - 82f * scale
        val right = min(width.toFloat() - 24f * scale, 610f * scale)
        canvas.drawRoundRect(RectF(left, top, right, bottom), 20f * scale, 20f * scale, card)
        val primary = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f * scale; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val secondary = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 220, 232, 241); textSize = 17f * scale }
        val minutes = max(1L, durationSeconds / 60L)
        canvas.drawText("${minutes} 分钟", left + 18f * scale, top + 31f * scale, primary)
        canvas.drawText(if (distanceMeters > 0) "${formatDistance(distanceMeters)} · ${modeLabel()}" else modeLabel(), left + 18f * scale, top + 61f * scale, secondary)
        canvas.drawText("导航帧投放中", right - 148f * scale, top + 31f * scale, secondary)
    }

    private fun drawCompass(canvas: Canvas, scale: Float) {
        val cx = width - 58f * scale
        val cy = 58f * scale
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 11, 24, 39); style = Paint.Style.FILL }
        canvas.drawCircle(cx, cy, 27f * scale, circle)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 18f * scale; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        canvas.drawText("N", cx, cy - 4f * scale, text)
        canvas.drawText("${heading.toInt()}°", cx, cy + 17f * scale, text)
    }

    private fun drawPin(canvas: Canvas, point: PointF, color: Int, scale: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        canvas.drawCircle(point.x, point.y, 9f * scale, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * scale
        paint.color = Color.WHITE
        canvas.drawCircle(point.x, point.y, 11f * scale, paint)
    }

    private fun modeLabel() = when (mode) { "Bicycle" -> "自行车"; "Motorcycle" -> "摩托"; else -> "驾车" }
    private fun formatDistance(meters: Long): String = if (meters >= 1000) "%.1f 公里".format(java.util.Locale.ROOT, meters / 1000.0) else "${meters} 米"

    private fun point(value: JsonObject?): Point? {
        if (value == null) return null
        val lat = (value["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val lon = (value["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null
        return Point(lat, lon)
    }

    private fun points(value: JsonArray?): List<Point> = value?.mapNotNull { point(it as? JsonObject) }.orEmpty()
    private fun pointWithName(value: JsonObject): Pair<Point, String>? = point(value)?.let { it to ((value["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()) }

    private fun wgs84(point: Point): Point {
        val dLat = transformLat(point.longitude - 105.0, point.latitude - 35.0)
        val dLon = transformLon(point.longitude - 105.0, point.latitude - 35.0)
        val radLat = point.latitude / 180.0 * Math.PI
        val magic = 1.0 - 0.00669342162296594323 * sin(radLat) * sin(radLat)
        val sqrtMagic = sqrt(magic)
        return Point(point.latitude - dLat * 180.0 / ((6378245.0 * (1 - 0.00669342162296594323)) / (magic * sqrtMagic)), point.longitude - dLon * 180.0 / (6378245.0 / sqrtMagic * cos(radLat)))
    }

    private fun transformLat(x: Double, y: Double): Double = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(kotlin.math.abs(x)) + (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0 + (20.0 * sin(y * Math.PI) + 40.0 * sin(y / 3.0 * Math.PI)) * 2.0 / 3.0 + (160.0 * sin(y / 12.0 * Math.PI) + 320.0 * sin(y * Math.PI / 30.0)) * 2.0 / 3.0
    private fun transformLon(x: Double, y: Double): Double = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(kotlin.math.abs(x)) + (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0 + (20.0 * sin(x * Math.PI) + 40.0 * sin(x / 3.0 * Math.PI)) * 2.0 / 3.0 + (150.0 * sin(x / 12.0 * Math.PI) + 300.0 * sin(x / 30.0 * Math.PI)) * 2.0 / 3.0

    private companion object {
        const val DAY_STYLE = "https://tiles.openfreemap.org/styles/liberty"
        const val DARK_STYLE = "https://tiles.openfreemap.org/styles/dark"
    }
}
