package com.example.carwithin

import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint as Point
import io.github.lswlc33.zeehocoui.ui.ProjectionHudState
import io.github.lswlc33.zeehocoui.ui.ProjectionHudIcon
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import io.github.lswlc33.zeehocoui.ui.ProjectionMapHeadingMode
import androidx.compose.ui.graphics.asAndroidPath
import org.maplibre.android.geometry.LatLngBounds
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
    private val args: JsonObject,
    private val onError: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val maxWidth = ((args["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1280).coerceIn(320, 3840)
    private val maxHeight = ((args["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 720).coerceIn(240, 2160)
    private val dark = (args["dark"] as? JsonPrimitive)?.contentOrNull == "true"
    private val speedUnit = stringArg("speedUnit").ifBlank { "km/h" }
    private var view = ProjectionHudState(
        headingMode = ProjectionMapHeadingMode.entries.firstOrNull { it.name == stringArg("headingMode") } ?: ProjectionMapHeadingMode.Route,
        phoneHeading = null, overview = false, speedText = null,
        origin = point(args["origin"] as? JsonObject),
        destination = point(args["destination"] as? JsonObject),
        route = points(args["route"] as? JsonArray),
        routeBearing = (args["heading"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
        action = stringArg("action"),
        guidanceDistance = stringArg("guidanceDistance"),
        guidanceTitle = stringArg("guidanceTitle"),
        tripTitle = stringArg("tripTitle"),
        tripDetail = stringArg("tripDetail"),
    )
    private val origin get() = view.origin
    private val destination get() = view.destination
    private val route get() = view.route
    private val routeBearing get() = view.routeBearing
    private val desiredBearing: Double get() = when {
        view.overview || view.headingMode == ProjectionMapHeadingMode.North -> 0.0
        view.headingMode == ProjectionMapHeadingMode.Phone -> view.phoneHeading ?: routeBearing
        else -> routeBearing
    }
    private var heading = 0.0
    private var snapshotter: MapSnapshotter? = null
    private var base: Bitmap? = null
    private var routePixels: List<PointF> = emptyList()
    private var destinationPixel: PointF? = null
    private var originPixel: PointF? = null
    private var running = false
    private var snapshot: MapSnapshot? = null
    private var fallbackNotified = false
    private var width = 0
    private var height = 0
    private lateinit var hud: ProjectionHudLayout
    private var pendingMap = false
    private var mapMoved = false
    private val refreshCamera = Runnable { refreshMap(keepBase = true) }
    val preview = VideoPreview { profile, margins ->
        main.post { if (running) configure(profile, margins) }
    }

    fun start(profile: StreamProfile, margins: DisplayArea): Boolean {
        if (origin == null) return false
        running = true
        configure(profile, margins)
        return true
    }

    private fun configure(profile: StreamProfile, margins: DisplayArea) {
        val area = margins.takeIf { it.validFor(profile.width(), profile.height()) } ?: DisplayArea.FULL
        val availableWidth = profile.width() - area.left() - area.right()
        val availableHeight = profile.height() - area.top() - area.bottom()
        // The selected resolution caps the buffer, not the instrument aspect ratio.
        val ratio = minOf(1f, maxWidth.toFloat() / availableWidth, maxHeight.toFloat() / availableHeight)
        val w = (availableWidth * ratio).roundToInt()
        val h = (availableHeight * ratio).roundToInt()
        if (width == w && height == h) return
        width = w
        height = h
        hud = ProjectionHudLayout(w.toFloat(), h.toFloat())
        refreshMap()
    }

    fun updateHud(next: ProjectionHudState) {
        val previous = view
        view = next
        if (next.overview != previous.overview || next.headingMode != previous.headingMode) {
            refreshMap()
            return
        }
        val routeChanged = next.route != previous.route || next.destination != previous.destination
        if (routeChanged || next.origin != previous.origin) {
            updatePixels(routeChanged)
            mapMoved = routeChanged || !view.overview || route.isEmpty() || mapMoved
        }
        if (next != previous.copy(phoneHeading = next.phoneHeading)) drawFrame()
        scheduleMap()
    }

    private fun scheduleMap() {
        // Keep drawing fixes on the current base while a new camera snapshot loads.
        val delta = kotlin.math.abs((desiredBearing - heading + 540.0) % 360.0 - 180.0)
        if ((mapMoved || delta >= 4.0) && snapshotter == null && !pendingMap) {
            pendingMap = true
            main.postDelayed(refreshCamera, if (mapMoved) 150L else 600L)
        }
    }

    private fun refreshMap(keepBase: Boolean = false) {
        pendingMap = false
        mapMoved = false
        main.removeCallbacks(refreshCamera)
        val retired = snapshotter
        snapshotter = null
        retired?.cancel()
        val cameraHeading = desiredBearing
        if (!keepBase || (snapshot == null && heading != cameraHeading)) {
            heading = cameraHeading
            useFallback(null)
        }
        val home = origin ?: return
        try {
            MapLibre.getInstance(appContext)
            val target = wgs84(home)
            val fitRoute = view.overview && route.size > 1
            // Camera-only snapshots center their target. Crop an oversized snapshot at
            // the top left so target and projected route pixels share the same anchor.
            val bufferWidth = if (fitRoute) width else (width * 2 * hud.anchorX).roundToInt()
            val bufferHeight = if (fitRoute) height else (height * 2 * hud.anchorY).roundToInt()
            val options = MapSnapshotter.Options(bufferWidth, bufferHeight)
                .withLogo(false).withAttribution(false).withLocalIdeographFontFamily("sans-serif")
            if (fitRoute) {
                val bounds = LatLngBounds.Builder().include(target)
                route.forEach { bounds.include(wgs84(it)) }
                destination?.let { bounds.include(wgs84(it)) }
                options.withRegion(bounds.build()).withPadding(hud.overviewArea.left.roundToInt(), hud.overviewArea.top.roundToInt(),
                    (width - hud.overviewArea.right).roundToInt(), (height - hud.overviewArea.bottom).roundToInt())
            } else {
                options.withCameraPosition(CameraPosition.Builder().target(target)
                    .zoom(if (view.overview) 14.2 else 18.2).tilt(if (view.overview) 0.0 else 58.0)
                    .bearing(cameraHeading).build())
            }
            if (dark) options.withStyleJson(darkStyleJson()) else options.withStyle(DAY_STYLE)
            val next = MapSnapshotter(appContext, options)
            snapshotter = next
            next.start(object : MapSnapshotter.SnapshotReadyCallback {
                override fun onSnapshotReady(snapshot: MapSnapshot) {
                    if (snapshotter !== next) return
                    snapshotter = null
                    heading = cameraHeading
                    this@ProjectionNavigationRenderer.snapshot = snapshot
                    Canvas(requireNotNull(base)).drawBitmap(snapshot.bitmap, 0f, 0f, null)
                    updatePixels()
                    drawFrame()
                    scheduleMap()
                }
            }, object : MapSnapshotter.ErrorHandler {
                override fun onError(error: String) {
                    if (snapshotter !== next) return
                    snapshotter = null
                    heading = cameraHeading
                    useFallback("导航底图不可用，已切换简化导航图：$error")
                    scheduleMap()
                }
            })
        } catch (failure: Exception) {
            snapshotter = null
            heading = cameraHeading
            useFallback("导航底图不可用，已切换简化导航图：" + (failure.message ?: failure.javaClass.simpleName))
        }
    }

    fun stop() {
        running = false
        main.removeCallbacks(refreshCamera)
        val retired = snapshotter
        snapshotter = null
        retired?.cancel()
        snapshot = null
        base?.recycle()
        base = null
        preview.clear()
    }

    /**
     * Builds an offline-safe base frame from the route coordinates. This intentionally
     * contains no labels from an external provider: it is a clear route canvas that keeps
     * the destination, next turn and distance visible until a real map snapshot arrives.
     */
    private fun useFallback(message: String?) {
        if (!running) return
        snapshot = null
        if (!message.isNullOrBlank() && !fallbackNotified) {
            fallbackNotified = true
            onError(message)
        }
        updatePixels()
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
    }

    private fun updatePixels(routeChanged: Boolean = true) {
        val current = snapshot
        if (current != null) {
            originPixel = origin?.let { current.pixelForLatLng(wgs84(it)) }
            if (routeChanged) {
                routePixels = route.map { current.pixelForLatLng(wgs84(it)) }
                destinationPixel = destination?.let { current.pixelForLatLng(wgs84(it)) }
            }
            return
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
    }

    private fun projectFallback(points: List<Point>): List<PointF> {
        val home = requireNotNull(origin)
        val radians = -heading * PI / 180.0
        val longitudeScale = cos(home.latitude * PI / 180.0)
        val projected = points.map { point ->
            val east = (point.longitude - home.longitude) * longitudeScale * 111_320.0
            val south = (home.latitude - point.latitude) * 111_320.0
            PointF((east * cos(radians) - south * sin(radians)).toFloat(),
                (east * sin(radians) + south * cos(radians)).toFloat())
        }
        if (!view.overview || route.size < 2) {
            val pixelsPerMeter = hud.scale * (if (view.overview) 0.15f else 2.4f)
            return projected.map { PointF(width * hud.anchorX + it.x * pixelsPerMeter, height * hud.anchorY + it.y * pixelsPerMeter) }
        }
        val minX = projected.minOf { it.x }
        val minY = projected.minOf { it.y }
        val spanX = projected.maxOf { it.x } - minX
        val spanY = projected.maxOf { it.y } - minY
        val area = hud.overviewArea
        val factor = min(area.width / spanX.coerceAtLeast(1f), area.height / spanY.coerceAtLeast(1f))
        val centerX = area.center.x
        val centerY = area.center.y
        return projected.map {
            PointF(centerX + (it.x - minX - spanX / 2f) * factor, centerY + (it.y - minY - spanY / 2f) * factor)
        }
    }

    private fun drawFallbackGrid(canvas: Canvas) {
        val scale = hud.scale * 0.68f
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
        val scale = hud.scale
        drawRoute(canvas, scale * (if (view.overview) 0.40f else 0.76f))
        if (!view.overview) drawOriginCompass(canvas, scale)
        drawHud(canvas, scale)
        if (snapshot == null) drawFallbackTag(canvas, scale) else drawAttribution(canvas, scale)
        preview.update(frame)
        frame.recycle()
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
        originPixel?.let {
            canvas.save()
            canvas.rotate((routeBearing - heading).toFloat(), it.x, it.y)
            drawOriginArrow(canvas, it, scale)
            canvas.restore()
        }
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
        val radius = 70f * scale
        val ring = strokePaint(2f * scale, Color.argb(90, 255, 255, 255))
        canvas.drawCircle(point.x, point.y, radius, ring)
        val labels = listOf("N" to Color.rgb(255, 90, 95), "E" to Color.WHITE, "S" to Color.WHITE, "W" to Color.WHITE)
        val paint = textPaint(24f * scale, Color.WHITE, bold = true).apply {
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
        val surface = if (dark) Color.argb(245, 9, 22, 38) else Color.argb(249, 255, 255, 255)
        val foreground = if (dark) Color.WHITE else Color.rgb(11, 21, 32)
        val muted = if (dark) Color.rgb(181, 199, 222) else Color.rgb(71, 85, 105)
        val accent = if (dark) Color.rgb(88, 228, 253) else Color.rgb(0, 106, 181)
        val margin = hud.inset
        val bottom = height - margin
        val right = margin + hud.cardWidth
        drawGuidanceCard(canvas, RectF(margin, margin, right, margin + hud.guidanceHeight), scale, surface, foreground, accent)
        drawTripCard(canvas, RectF(margin, bottom - hud.tripHeight, right, bottom), scale, surface, foreground, muted)
        val radius = hud.speedSize / 2f
        val cx = width - margin - hud.controlWidth / 2f
        drawSpeedBubble(canvas, cx, margin + radius, radius, scale, surface, foreground, muted)
        val cy = bottom - hud.buttonSize / 2f
        drawHudButton(canvas, cx, cy - hud.buttonSize - hud.buttonGap, surface, accent,
            if (view.overview) ProjectionHudIcon.Recenter else ProjectionHudIcon.Overview)
        drawHudButton(canvas, cx, cy, surface, accent, ProjectionHudIcon.heading(view.headingMode))
    }

    private fun drawGuidanceCard(canvas: Canvas, rect: RectF, scale: Float, surface: Int, foreground: Int, accent: Int) {
        drawRoundedSurface(canvas, rect, hud.corner, surface, scale)
        val left = rect.left + hud.inset
        val end = rect.right - hud.inset
        val iconSize = hud.leadingSize
        val cy = if (view.guidanceDistance.isEmpty()) rect.centerY() else rect.top + 61f * scale
        val showTurn = view.action != "Unknown"
        if (showTurn) drawManeuverIcon(canvas, left + iconSize / 2f, cy, iconSize, accent, view.action)
        val textLeft = if (showTurn) left + iconSize + hud.inset else left
        if (view.guidanceDistance.isEmpty()) {
            drawLineText(canvas, view.guidanceTitle, textLeft, cy, end - textLeft, 45f * scale, foreground)
            return
        }
        drawLineText(canvas, view.guidanceDistance, textLeft, cy, end - textLeft, 92f * scale, foreground, 0.40f)
        drawLineText(canvas, view.guidanceTitle, left, rect.bottom - 39f * scale, end - left, 44f * scale, foreground, 0.76f)
    }

    private fun drawTripCard(canvas: Canvas, rect: RectF, scale: Float, surface: Int, foreground: Int, muted: Int) {
        drawRoundedSurface(canvas, rect, hud.corner, surface, scale)
        val left = rect.left + hud.inset
        val space = rect.width() - 2f * hud.inset
        drawLineText(canvas, view.tripTitle, left, rect.top + 43f * scale, space, 46f * scale, foreground, 0.54f)
        drawLineText(canvas, view.tripDetail, left, rect.bottom - 36f * scale, space, 34f * scale, muted)
    }

    private fun drawLineText(canvas: Canvas, text: String, x: Float, cy: Float, width: Float, size: Float, color: Int, minimum: Float = 0.65f) {
        val paint = textPaint(size, color, bold = true)
        val measured = paint.measureText(text)
        if (measured > width) paint.textSize = size * max(minimum, width / measured)
        val line = android.text.TextUtils.ellipsize(text, android.text.TextPaint(paint), width, android.text.TextUtils.TruncateAt.END)
        canvas.drawText(line.toString(), x, cy - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    private fun drawSpeedBubble(canvas: Canvas, cx: Float, cy: Float, radius: Float, scale: Float, surface: Int, foreground: Int, muted: Int) {
        drawCircleSurface(canvas, cx, cy, radius, surface, scale)
        canvas.drawCircle(cx, cy, radius - 2f * scale, strokePaint(4f * scale, Color.rgb(50, 138, 255)))
        val speed = view.speedText ?: "--"
        val number = textPaint((if (speed.length > 2) 58f else 68f) * scale, foreground, bold = true).apply { textAlign = Paint.Align.CENTER }
        val unit = textPaint(23f * scale, muted, bold = true).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText(speed, cx, cy - 14f * scale - (number.ascent() + number.descent()) / 2f, number)
        canvas.drawText(speedUnit, cx, cy + 35f * scale - (unit.ascent() + unit.descent()) / 2f, unit)
    }

    private fun drawHudButton(canvas: Canvas, cx: Float, cy: Float, surface: Int, tint: Int, icon: ProjectionHudIcon) {
        val halfWidth = hud.controlWidth / 2f
        val halfHeight = hud.buttonSize / 2f
        val rect = RectF(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight)
        drawRoundedSurface(canvas, rect, hud.corner, surface, hud.scale, Color.argb(61, Color.red(tint), Color.green(tint), Color.blue(tint)))
        canvas.save()
        canvas.translate(cx, cy)
        val unit = hud.buttonSize * ProjectionHudIcon.SIZE_FRACTION / 24f
        canvas.scale(unit, unit)
        canvas.translate(-12f, -12f)
        canvas.drawPath(icon.path.asAndroidPath(), strokePaint(ProjectionHudIcon.STROKE, tint))
        canvas.restore()
    }

    private fun drawAttribution(canvas: Canvas, scale: Float) {
        val paint = textPaint(12f * scale, if (dark) Color.argb(180, 255, 255, 255) else Color.argb(180, 20, 30, 40))
        val text = "© OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors"
        val left = hud.cardWidth + hud.inset * 2
        paint.textScaleX = min(1f, (width - left - hud.controlWidth - hud.inset * 2) / paint.measureText(text))
        canvas.drawText(text, left, height - 8f * scale, paint)
    }

    private fun drawFallbackTag(canvas: Canvas, scale: Float) {
        val paint = textPaint(19f * scale, Color.WHITE).apply { textAlign = Paint.Align.CENTER }
        val label = if (appContext.resources.configuration.locales[0].language == "zh") "离线地图" else "Offline"
        val half = paint.measureText(label) / 2f + 12f * scale
        val cx = width - hud.inset - hud.speedSize / 2f
        val top = hud.inset * 2 + hud.speedSize
        val rect = RectF(cx - half, top, cx + half, top + 38f * scale)
        drawRoundedSurface(canvas, rect, 19f * scale, Color.argb(190, 8, 13, 20), scale)
        canvas.drawText(label, cx, rect.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    private fun drawRoundedSurface(
        canvas: Canvas, rect: RectF, radius: Float, color: Int, scale: Float,
        borderColor: Int = if (dark) Color.argb(34, 255, 255, 255) else Color.argb(22, 0, 0, 0),
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
            setShadowLayer(24f * scale, 0f, 10f * scale, Color.argb(120, 0, 0, 0))
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, hud.border)
            this.color = borderColor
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
            strokeWidth = max(1f, hud.border)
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

    private fun stringArg(name: String): String = (args[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun point(value: JsonObject?): Point? {
        if (value == null) return null
        val lat = (value["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val lon = (value["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null
        return Point(lat, lon)
    }

    private fun points(value: JsonArray?): List<Point> = value?.mapNotNull { point(it as? JsonObject) }.orEmpty()

    private fun wgs84(point: Point): LatLng {
        if (point.longitude !in 72.004..137.8347 || point.latitude !in 0.8293..55.8271) return LatLng(point.latitude, point.longitude)
        val dLat = transformLat(point.longitude - 105.0, point.latitude - 35.0)
        val dLon = transformLon(point.longitude - 105.0, point.latitude - 35.0)
        val radLat = point.latitude / 180.0 * Math.PI
        val magic = 1.0 - 0.00669342162296594323 * sin(radLat) * sin(radLat)
        val sqrtMagic = sqrt(magic)
        return LatLng(point.latitude - dLat * 180.0 / ((6378245.0 * (1 - 0.00669342162296594323)) / (magic * sqrtMagic)), point.longitude - dLon * 180.0 / (6378245.0 / sqrtMagic * cos(radLat)))
    }

    private fun transformLat(x: Double, y: Double): Double = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(kotlin.math.abs(x)) + (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0 + (20.0 * sin(y * Math.PI) + 40.0 * sin(y / 3.0 * Math.PI)) * 2.0 / 3.0 + (160.0 * sin(y / 12.0 * Math.PI) + 320.0 * sin(y * Math.PI / 30.0)) * 2.0 / 3.0
    private fun transformLon(x: Double, y: Double): Double = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(kotlin.math.abs(x)) + (20.0 * sin(6.0 * x * Math.PI) + 20.0 * sin(2.0 * x * Math.PI)) * 2.0 / 3.0 + (20.0 * sin(x * Math.PI) + 40.0 * sin(x / 3.0 * Math.PI)) * 2.0 / 3.0 + (150.0 * sin(x / 12.0 * Math.PI) + 300.0 * sin(x / 30.0 * Math.PI)) * 2.0 / 3.0

    private fun darkStyleJson(): String = appContext.assets.open("projection-dark-style.json").bufferedReader().use { it.readText() }

    private companion object {
        const val DAY_STYLE = "https://tiles.openfreemap.org/styles/liberty"
    }
}
