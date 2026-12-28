package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.snapshotter.MapSnapshot
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
    private val heading = (args["heading"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
    private val distanceMeters = (args["distanceMeters"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0L
    private val durationSeconds = (args["durationSeconds"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0L
    private val origin = point(args["origin"] as? JsonObject)
    private val destination = point(args["destination"] as? JsonObject)
    private val destinationName = ((args["destination"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val instruction = (args["instruction"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val instructionDistance = (args["instructionDistance"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0L
    private val route = points(args["route"] as? JsonArray)
    private val action = stringArg("action")
    private val guidanceDistance = stringArg("guidanceDistance").ifBlank {
        if (instructionDistance > 0L) "$instructionDistance 米" else ""
    }
    private val guidanceTitle = stringArg("guidanceTitle").ifBlank {
        if (instruction.isNotBlank()) instruction.take(18) else "沿路线行驶"
    }
    private val tripTitle = stringArg("tripTitle").ifBlank { "${max(1L, durationSeconds / 60L)} 分钟" }
    private val tripDetail = stringArg("tripDetail").ifBlank {
        if (destinationName.isNotBlank()) "前往 ${destinationName.take(16)}" else "导航帧投放中"
    }
    private val speedUnit = stringArg("speedUnit").ifBlank { "km/h" }
    private val overviewLabel = stringArg("overviewLabel").ifBlank { "全览" }
    private val headingMode = stringArg("headingMode").ifBlank { "Route" }
    private val headingPhoneLabel = stringArg("headingPhoneLabel").ifBlank { "朝向朝前" }
    private val headingRouteLabel = stringArg("headingRouteLabel").ifBlank { "路径朝前" }
    private val headingNorthLabel = stringArg("headingNorthLabel").ifBlank { "正北朝前" }
    private var snapshotter: MapSnapshotter? = null
    private var base: Bitmap? = null
    private var routePixels: List<PointF> = emptyList()
    private var destinationPixel: PointF? = null
    private var originPixel: PointF? = null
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
            val camera = CameraPosition.Builder()
                .target(LatLng(target.latitude, target.longitude))
                .zoom(18.0)
                .tilt(58.0)
                .bearing(heading)
                .build()
            val options = MapSnapshotter.Options(width, height)
                .withCameraPosition(camera)
                .withLogo(false)
                .withAttribution(false)
                .withLocalIdeographFontFamily("sans-serif")
                .withPadding((width * 0.44f).roundToInt(), (height * 0.28f).roundToInt(), 0, 0)
            if (dark) options.withStyleJson(darkStyleJson()) else options.withStyle(DAY_STYLE)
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
                    drawFrame()
                    startFrameLoop()
                }
            }, object : MapSnapshotter.ErrorHandler {
                override fun onError(error: String) {
                    if (running) useFallback("导航底图不可用，已切换简化导航图：$error")
                }
            })
            return true
        } catch (failure: Exception) {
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
        base?.recycle()
        base = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            val colors = if (dark) intArrayOf(Color.rgb(6, 16, 30), Color.rgb(9, 27, 46), Color.rgb(5, 13, 24))
            else intArrayOf(Color.rgb(236, 243, 247), Color.rgb(226, 236, 242), Color.rgb(216, 228, 236))
            val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), colors, null, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)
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
        val left = width * 0.40f
        val right = width - 26f * scale
        val top = 70f * scale
        val bottom = height - 110f * scale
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
            strokeWidth = (0.8f * scale).coerceAtLeast(1f)
            color = if (dark) Color.argb(20, 150, 190, 220) else Color.argb(26, 70, 100, 110)
        }
        val step = (112f * scale).coerceAtLeast(56f)
        var x = 0f
        while (x <= width) { canvas.drawLine(x, 0f, x, height.toFloat(), paint); x += step }
        var y = 0f
        while (y <= height) { canvas.drawLine(0f, y, width.toFloat(), y, paint); y += step }
        val road = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (30f * scale).coerceAtLeast(12f)
            color = if (dark) Color.argb(36, 52, 92, 130) else Color.argb(32, 80, 120, 140)
        }
        canvas.drawLine(width * .08f, height * .82f, width * .88f, height * .18f, road)
        canvas.drawLine(width * .05f, height * .24f, width * .84f, height * .78f, road)
        val minor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (10f * scale).coerceAtLeast(4f)
            color = if (dark) Color.argb(28, 60, 104, 144) else Color.argb(28, 90, 130, 150)
        }
        canvas.drawLine(width * .40f, 0f, width * .58f, height.toFloat(), minor)
        canvas.drawLine(width * .62f, 0f, width * .30f, height.toFloat(), minor)
    }

    private fun drawFrame() {
        val source = base ?: return
        if (!running) return
        val frame = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(frame)
        val scale = layoutScale()
        drawRoute(canvas, scale)
        drawOriginCompass(canvas, scale)
        drawHud(canvas, scale)
        drawAttribution(canvas, scale)
        if (fallbackMode) drawFallbackTag(canvas, scale)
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
            val glow = strokePaint(64f * scale, Color.argb(48, 43, 140, 255)).apply {
                setShadowLayer(18f * scale, 0f, 0f, Color.argb(120, 43, 140, 255))
            }
            canvas.drawPath(path, glow)
            canvas.drawPath(path, strokePaint(32f * scale, Color.argb(238, 230, 242, 255)))
            canvas.drawPath(path, strokePaint(24f * scale, Color.rgb(43, 140, 255)))
            canvas.drawPath(path, strokePaint(5.5f * scale, Color.argb(238, 143, 203, 255)))
            drawRouteChevrons(canvas, path, scale)
        }
        destinationPixel?.let { drawDestination(canvas, it, scale) }
        originPixel?.let { drawOriginArrow(canvas, it, scale) }
    }

    private fun drawRouteChevrons(canvas: Canvas, path: Path, scale: Float) {
        val measure = PathMeasure(path, false)
        val spacing = 150f * scale
        val chevron = Path()
        val paint = strokePaint(6.5f * scale, Color.WHITE)
        var distance = spacing * 0.5f
        while (distance < measure.length) {
            val position = FloatArray(2)
            val tangent = FloatArray(2)
            if (!measure.getPosTan(distance, position, tangent)) break
            val angle = atan2(tangent[1], tangent[0]) * 180f / PI.toFloat() + 90f
            canvas.save()
            canvas.translate(position[0], position[1])
            canvas.rotate(angle)
            chevron.reset()
            chevron.moveTo(-11f * scale, 9f * scale)
            chevron.lineTo(0f, -9f * scale)
            chevron.lineTo(11f * scale, 9f * scale)
            canvas.drawPath(chevron, paint)
            canvas.restore()
            distance += spacing
        }
    }

    private fun drawOriginArrow(canvas: Canvas, point: PointF, scale: Float) {
        canvas.drawCircle(point.x, point.y, 40f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(48, 43, 140, 255) })
        val arrow = Path().apply {
            moveTo(point.x, point.y - 44f * scale)
            lineTo(point.x + 28f * scale, point.y + 27f * scale)
            lineTo(point.x, point.y + 12f * scale)
            lineTo(point.x - 28f * scale, point.y + 27f * scale)
            close()
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(43, 140, 255)
            setShadowLayer(14f * scale, 0f, 6f * scale, Color.argb(120, 0, 0, 0))
        }
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, strokePaint(8f * scale, Color.WHITE))
    }

    private fun drawDestination(canvas: Canvas, point: PointF, scale: Float) {
        canvas.drawCircle(point.x, point.y, 18f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 77, 79)
            setShadowLayer(10f * scale, 0f, 4f * scale, Color.argb(100, 0, 0, 0))
        })
        canvas.drawCircle(point.x, point.y, 18f * scale, strokePaint(5f * scale, Color.WHITE))
        canvas.drawCircle(point.x, point.y, 5f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
    }

    private fun drawOriginCompass(canvas: Canvas, scale: Float) {
        val point = originPixel ?: return
        val radius = 86f * scale
        val ring = strokePaint(2f * scale, Color.argb(90, 255, 255, 255))
        canvas.drawCircle(point.x, point.y, radius, ring)
        val labels = listOf("N" to Color.rgb(255, 90, 95), "E" to Color.WHITE, "S" to Color.WHITE, "W" to Color.WHITE)
        val paint = textPaint(28f * scale, Color.WHITE, bold = true).apply {
            textAlign = Paint.Align.CENTER
            setShadowLayer(6f * scale, 0f, 2f * scale, Color.argb(160, 0, 0, 0))
        }
        labels.forEachIndexed { index, (label, color) ->
            val angle = (-heading + index * 90.0) * PI / 180.0
            val x = point.x + radius * sin(angle).toFloat()
            val y = point.y - radius * cos(angle).toFloat()
            paint.color = color
            canvas.drawText(label, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }

    private fun drawHud(canvas: Canvas, scale: Float) {
        val surface = if (dark) Color.argb(247, 8, 13, 20) else Color.argb(247, 255, 255, 255)
        val foreground = if (dark) Color.WHITE else Color.rgb(11, 21, 32)
        val muted = if (dark) Color.rgb(168, 184, 202) else Color.rgb(71, 85, 105)
        val margin = 26f * scale
        val gap = 18f * scale
        val leftWidth = width * 0.5f - margin * 2f
        val top = 24f * scale
        val bottom = height - 24f * scale
        drawGuidanceCard(canvas, RectF(margin, top, margin + leftWidth, top + 196f * scale), scale, surface, foreground)
        val tripHeight = 154f * scale
        drawTripCard(canvas, RectF(margin, bottom - tripHeight, margin + leftWidth, bottom), scale, surface, foreground, muted)
        val rightWidth = min(width * 0.22f, 240f * scale)
        val rightLeft = width - margin - rightWidth
        val bubbleSize = 108f * scale
        drawSpeedBubble(canvas, rightLeft + rightWidth / 2f, top + bubbleSize / 2f, bubbleSize, scale, surface, foreground, muted)
        val overviewTop = top + bubbleSize + 12f * scale
        val overviewHeight = 66f * scale
        drawOverviewButton(canvas, RectF(rightLeft, overviewTop, rightLeft + rightWidth, overviewTop + overviewHeight), scale, surface, foreground)
        val switchTop = overviewTop + overviewHeight + 12f * scale
        val rowHeight = 50f * scale
        drawHeadingSwitch(canvas, RectF(rightLeft, switchTop, rightLeft + rightWidth, switchTop + rowHeight * 3f + 12f * scale), rowHeight, scale, surface, muted)
    }

    private fun drawGuidanceCard(canvas: Canvas, rect: RectF, scale: Float, surface: Int, foreground: Int) {
        drawRoundedSurface(canvas, rect, 34f * scale, surface, scale)
        val padH = 26f * scale
        val iconSize = 92f * scale
        drawManeuverIcon(canvas, rect.left + padH + iconSize / 2f, rect.centerY(), iconSize, foreground, action)
        val textLeft = rect.left + padH + iconSize + 22f * scale
        val maxTextWidth = (rect.right - padH - textLeft).coerceAtLeast(1f)
        val distancePaint = textPaint(72f * scale, foreground, bold = true)
        val titlePaint = textPaint(40f * scale, foreground, bold = true)
        val distance = if (guidanceDistance.isNotBlank()) fitText(guidanceDistance, distancePaint, maxTextWidth) else ""
        val title = if (guidanceTitle.isNotBlank()) fitText(guidanceTitle, titlePaint, maxTextWidth) else ""
        val gap = 6f * scale
        val total = (if (distance.isNotEmpty()) distancePaint.textSize else 0f) + (if (distance.isNotEmpty() && title.isNotEmpty()) gap else 0f) + (if (title.isNotEmpty()) titlePaint.textSize else 0f)
        var baseline = rect.centerY() - total / 2f
        if (distance.isNotEmpty()) {
            baseline += distancePaint.textSize * 0.82f
            drawTextBaseline(canvas, distance, textLeft, baseline, distancePaint)
            baseline += distancePaint.textSize * 0.18f + gap
        }
        if (title.isNotEmpty()) {
            baseline += titlePaint.textSize * 0.82f
            drawTextBaseline(canvas, title, textLeft, baseline, titlePaint)
        }
    }

    private fun drawTripCard(canvas: Canvas, rect: RectF, scale: Float, surface: Int, foreground: Int, muted: Int) {
        drawRoundedSurface(canvas, rect, 34f * scale, surface, scale)
        val padH = 18f * scale
        val iconSize = 76f * scale
        val iconCx = rect.left + padH + iconSize / 2f
        val iconCy = rect.centerY()
        canvas.drawCircle(iconCx, iconCy, iconSize / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) Color.argb(31, 255, 255, 255) else Color.argb(31, 11, 21, 32) })
        val exit = strokePaint(7f * scale, foreground)
        canvas.drawLine(iconCx - 16f * scale, iconCy - 16f * scale, iconCx + 16f * scale, iconCy + 16f * scale, exit)
        canvas.drawLine(iconCx - 16f * scale, iconCy + 16f * scale, iconCx + 16f * scale, iconCy - 16f * scale, exit)
        val textLeft = rect.left + padH + iconSize + 20f * scale
        val maxTextWidth = (rect.right - padH - textLeft).coerceAtLeast(1f)
        val titlePaint = textPaint(54f * scale, foreground, bold = true)
        val detailPaint = textPaint(30f * scale, muted)
        val title = fitText(tripTitle, titlePaint, maxTextWidth)
        val detail = fitText(tripDetail, detailPaint, maxTextWidth)
        val gap = 4f * scale
        val total = titlePaint.textSize + gap + detailPaint.textSize
        val top = rect.centerY() - total / 2f
        drawTextBaseline(canvas, title, textLeft, top + titlePaint.textSize * 0.82f, titlePaint)
        drawTextBaseline(canvas, detail, textLeft, top + titlePaint.textSize + gap + detailPaint.textSize * 0.82f, detailPaint)
    }

    private fun drawSpeedBubble(canvas: Canvas, cx: Float, cy: Float, size: Float, scale: Float, surface: Int, foreground: Int, muted: Int) {
        drawCircleSurface(canvas, cx, cy, size / 2f, surface, scale)
        val speedPaint = textPaint(size * 0.42f, foreground, bold = true).apply { textAlign = Paint.Align.CENTER }
        val unitPaint = textPaint(size * 0.16f, muted).apply { textAlign = Paint.Align.CENTER }
        drawTextBaseline(canvas, "--", cx, cy - size * 0.04f, speedPaint)
        drawTextBaseline(canvas, speedUnit, cx, cy + size * 0.24f, unitPaint)
    }

    private fun drawOverviewButton(canvas: Canvas, rect: RectF, scale: Float, surface: Int, foreground: Int) {
        drawRoundedSurface(canvas, rect, rect.height() / 2f, surface, scale)
        val paint = textPaint(rect.height() * 0.40f, foreground, bold = true).apply { textAlign = Paint.Align.CENTER }
        val label = fitText(overviewLabel, paint, rect.width() - 16f * scale)
        drawTextBaseline(canvas, label, rect.centerX(), rect.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    private fun drawHeadingSwitch(canvas: Canvas, rect: RectF, rowHeight: Float, scale: Float, surface: Int, muted: Int) {
        drawRoundedSurface(canvas, rect, 28f * scale, surface, scale)
        val labels = listOf(headingPhoneLabel, headingRouteLabel, headingNorthLabel)
        val modes = listOf("Phone", "Route", "North")
        val selected = modes.indexOf(headingMode).let { if (it < 0) 1 else it }
        val pad = 6f * scale
        val paint = textPaint(20f * scale, Color.WHITE, bold = true).apply { textAlign = Paint.Align.CENTER }
        labels.forEachIndexed { index, label ->
            val top = rect.top + pad + index * rowHeight
            if (index == selected) {
                val selectedRect = RectF(rect.left + pad, top, rect.right - pad, top + rowHeight - pad)
                canvas.drawRoundRect(selectedRect, (rowHeight - pad) / 2f, (rowHeight - pad) / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(43, 140, 255) })
            }
            paint.color = if (index == selected) Color.WHITE else muted
            val text = fitText(label, paint, rect.width() - pad * 4f)
            drawTextBaseline(canvas, text, rect.centerX(), top + rowHeight / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }

    private fun drawAttribution(canvas: Canvas, scale: Float) {
        val paint = textPaint(20f * scale, if (dark) Color.argb(150, 255, 255, 255) else Color.argb(150, 20, 30, 40)).apply { textAlign = Paint.Align.RIGHT }
        canvas.drawText("© OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors", width - 24f * scale, height - 18f * scale, paint)
    }

    private fun drawFallbackTag(canvas: Canvas, scale: Float) {
        val paint = textPaint(24f * scale, Color.argb(190, 255, 255, 255)).apply { textAlign = Paint.Align.CENTER }
        val label = "离线地图"
        val pillWidth = paint.measureText(label) + 32f * scale
        val left = width - 26f * scale - pillWidth
        val top = 24f * scale
        val height = 48f * scale
        drawRoundedSurface(canvas, RectF(left, top, left + pillWidth, top + height), height / 2f, Color.argb(165, 8, 13, 20), scale)
        drawTextBaseline(canvas, label, left + pillWidth / 2f, top + height / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    private fun drawRoundedSurface(canvas: Canvas, rect: RectF, radius: Float, color: Int, scale: Float) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
            setShadowLayer(24f * scale, 0f, 10f * scale, Color.argb(120, 0, 0, 0))
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 1.2f * scale)
            this.color = if (dark) Color.argb(34, 255, 255, 255) else Color.argb(22, 0, 0, 0)
        }
        canvas.drawRoundRect(rect, radius, radius, border)
    }

    private fun drawCircleSurface(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int, scale: Float) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
            setShadowLayer(20f * scale, 0f, 8f * scale, Color.argb(120, 0, 0, 0))
        }
        canvas.drawCircle(cx, cy, radius, fill)
        canvas.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 1.2f * scale)
            this.color = if (dark) Color.argb(34, 255, 255, 255) else Color.argb(22, 0, 0, 0)
        })
    }

    private fun drawManeuverIcon(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int, action: String) {
        val paint = strokePaint(size * 0.085f, color)
        val s = size
        canvas.save()
        canvas.translate(cx, cy)
        when (action) {
            "Left" -> {
                canvas.drawLine(s * 0.16f, s * 0.34f, s * 0.16f, 0f, paint)
                canvas.drawLine(s * 0.16f, 0f, -s * 0.16f, 0f, paint)
                drawArrowHead(canvas, -s * 0.22f, 0f, 180f, s * 0.15f, paint)
            }
            "SlightLeft" -> {
                canvas.drawLine(s * 0.18f, s * 0.34f, s * 0.18f, s * 0.06f, paint)
                canvas.drawLine(s * 0.18f, s * 0.06f, -s * 0.06f, -s * 0.16f, paint)
                drawArrowHead(canvas, -s * 0.11f, -s * 0.20f, -135f, s * 0.15f, paint)
            }
            "SharpLeft" -> {
                canvas.drawLine(s * 0.18f, s * 0.34f, s * 0.18f, -s * 0.04f, paint)
                canvas.drawLine(s * 0.18f, -s * 0.04f, -s * 0.14f, s * 0.14f, paint)
                drawArrowHead(canvas, -s * 0.20f, s * 0.18f, 140f, s * 0.15f, paint)
            }
            "Right" -> {
                canvas.drawLine(-s * 0.16f, s * 0.34f, -s * 0.16f, 0f, paint)
                canvas.drawLine(-s * 0.16f, 0f, s * 0.16f, 0f, paint)
                drawArrowHead(canvas, s * 0.22f, 0f, 0f, s * 0.15f, paint)
            }
            "SlightRight" -> {
                canvas.drawLine(-s * 0.18f, s * 0.34f, -s * 0.18f, s * 0.06f, paint)
                canvas.drawLine(-s * 0.18f, s * 0.06f, s * 0.06f, -s * 0.16f, paint)
                drawArrowHead(canvas, s * 0.11f, -s * 0.20f, -45f, s * 0.15f, paint)
            }
            "SharpRight" -> {
                canvas.drawLine(-s * 0.18f, s * 0.34f, -s * 0.18f, -s * 0.04f, paint)
                canvas.drawLine(-s * 0.18f, -s * 0.04f, s * 0.14f, s * 0.14f, paint)
                drawArrowHead(canvas, s * 0.20f, s * 0.18f, 40f, s * 0.15f, paint)
            }
            "UTurn" -> {
                val path = Path().apply {
                    moveTo(s * 0.18f, s * 0.34f)
                    lineTo(s * 0.18f, -s * 0.08f)
                    cubicTo(s * 0.18f, -s * 0.32f, -s * 0.18f, -s * 0.32f, -s * 0.18f, -s * 0.08f)
                    lineTo(-s * 0.18f, s * 0.02f)
                }
                canvas.drawPath(path, paint)
                drawArrowHead(canvas, -s * 0.18f, s * 0.12f, 90f, s * 0.15f, paint)
            }
            "Roundabout" -> {
                canvas.drawArc(RectF(-s * 0.22f, -s * 0.22f, s * 0.22f, s * 0.22f), 30f, 280f, false, paint)
                drawArrowHead(canvas, s * 0.12f, -s * 0.22f, -40f, s * 0.15f, paint)
            }
            "Arrive" -> {
                canvas.drawCircle(0f, -s * 0.08f, s * 0.16f, paint)
                canvas.drawLine(0f, s * 0.08f, 0f, s * 0.34f, paint)
            }
            else -> {
                canvas.drawLine(0f, s * 0.34f, 0f, -s * 0.34f, paint)
                drawArrowHead(canvas, 0f, -s * 0.40f, -90f, s * 0.16f, paint)
            }
        }
        canvas.restore()
    }

    private fun drawArrowHead(canvas: Canvas, tipX: Float, tipY: Float, angle: Float, size: Float, paint: Paint) {
        val radians = angle * PI.toFloat() / 180f
        listOf(-35f, 35f).forEach { delta ->
            val wing = radians + delta * PI.toFloat() / 180f
            canvas.drawLine(tipX, tipY, tipX - size * cos(wing), tipY - size * sin(wing), paint)
        }
    }

    private fun textPaint(size: Float, color: Int, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun strokePaint(width: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }

    private fun drawTextBaseline(canvas: Canvas, text: String, x: Float, baseline: Float, paint: Paint) {
        canvas.drawText(text, x, baseline, paint)
    }

    private fun fitText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    private fun stringArg(name: String): String = (args[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun point(value: JsonObject?): Point? {
        if (value == null) return null
        val lat = (value["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val lon = (value["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null
        return Point(lat, lon)
    }

    private fun points(value: JsonArray?): List<Point> = value?.mapNotNull { point(it as? JsonObject) }.orEmpty()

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

    private fun darkStyleJson(): String = appContext.assets.open("projection-dark-style.json").bufferedReader().use { it.readText() }

    private companion object {
        const val DAY_STYLE = "https://tiles.openfreemap.org/styles/liberty"
    }
}
