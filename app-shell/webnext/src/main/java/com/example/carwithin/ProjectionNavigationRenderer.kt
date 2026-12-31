package com.example.carwithin

import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint as Point
import io.github.lswlc33.zeehocoui.ui.ProjectionHudState
import io.github.lswlc33.zeehocoui.ui.ProjectionHudIcon
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import io.github.lswlc33.zeehocoui.ui.ProjectionMapHeadingMode
import androidx.compose.ui.graphics.asAndroidPath
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import io.github.lswlc33.zeehowebnext.ProjectionTileCamera
import io.github.lswlc33.zeehowebnext.ProjectionTileMap
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Produces navigation content frames independently from the phone window. */
internal class ProjectionNavigationRenderer(
    context: Context,
    private val main: Handler,
    private val args: JsonObject,
    private val onError: (String) -> Unit,
) {
    private val maxWidth = ((args["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1280).coerceIn(320, 3840)
    private val maxHeight = ((args["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 720).coerceIn(240, 2160)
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
        dark = (args["dark"] as? JsonPrimitive)?.contentOrNull == "true",
    )
    private val dark get() = view.dark
    private val origin get() = view.origin
    private val destination get() = view.destination
    private val route get() = view.route
    private val routeBearing get() = view.routeBearing
    private val desiredBearing: Double get() = when {
        view.overview || view.headingMode == ProjectionMapHeadingMode.North -> 0.0
        view.headingMode == ProjectionMapHeadingMode.Phone -> view.phoneHeading ?: routeBearing
        else -> routeBearing
    }
    private val map = ProjectionTileMap(context) { scheduleFrame() }
    private var frame: Bitmap? = null
    private var lastCamera: ProjectionTileCamera? = null
    private var manual: ProjectionTileCamera? = null
    private var running = false
    private var offline = false
    private var width = 0
    private var height = 0
    private lateinit var hud: ProjectionHudLayout
    private var pending = false
    private val redraw = Runnable {
        pending = false
        drawFrame()
    }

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
        manual = null
        hud = ProjectionHudLayout(w.toFloat(), h.toFloat())
        frame?.recycle()
        frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawFrame()
    }

    fun transform(size: IntSize, focus: Offset, pan: Offset, factor: Float, rotation: Float) {
        val camera = manual ?: lastCamera ?: return
        manual = camera.transformPreview(size, width, height, focus, pan, factor, rotation) ?: return
        scheduleFrame()
    }

    fun updateHud(next: ProjectionHudState) {
        if (view == next) return
        if (view.cameraActionId != next.cameraActionId || view.headingMode != next.headingMode || view.overview != next.overview) manual = null
        view = next
        scheduleFrame()
    }

    // Collapse sensor events and tile arrivals into the next instrument frame.
    private fun scheduleFrame() {
        if (!running || pending) return
        pending = true
        main.postDelayed(redraw, if (manual == null) 100L else 32L)
    }

    fun stop() {
        running = false
        main.removeCallbacks(redraw)
        map.close()
        frame?.recycle()
        frame = null
        preview.clear()
    }

    private fun drawFrame() {
        val target = frame ?: return
        val home = origin ?: return
        val canvas = Canvas(target)
        val scale = hud.scale
        val ratio = maxOf(1f, scale)
        val camera = manual ?: if (view.overview) {
            ProjectionTileCamera.overview(home, route, destination, hud.overviewArea, 18.2, ratio)
        } else ProjectionTileCamera.follow(home, Offset(width * hud.anchorX, height * hud.anchorY), 18.2, desiredBearing, ratio)
        lastCamera = camera
        view.labels.onTarget(camera.placeTarget)
        val tiles = camera.viewport(width, height, dark)
        map.move(tiles)
        val unavailable = map.draw(canvas, camera, tiles, dark, width.toFloat(), height.toFloat(), home,
            destination, route, routeBearing, scale, view.overview, view.traffic, view.labels, hud)
        if (unavailable && !offline) onError(map.unavailable)
        offline = unavailable
        if (!view.overview) drawOriginCompass(canvas, scale, camera.pixel(home), camera.heading)
        drawHud(canvas, scale)
        preview.update(target)
    }

    private fun drawOriginCompass(canvas: Canvas, scale: Float, point: Offset, heading: Double) {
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
        drawGuidanceCard(canvas, RectF(margin, margin, right, margin + hud.guidanceHeight), hud.cardScale, surface, foreground, accent)
        drawTripCard(canvas, RectF(margin, bottom - hud.tripHeight, right, bottom), hud.cardScale, surface, foreground, muted)
        val radius = hud.speedSize / 2f
        val cx = width - margin - hud.controlWidth / 2f
        drawSpeedBubble(canvas, cx, margin + radius, radius, scale, surface, foreground, muted)
        val cy = bottom - hud.buttonSize / 2f
        drawHudButton(canvas, cx, cy - hud.buttonSize - hud.buttonGap, surface, accent,
            if (view.overview) ProjectionHudIcon.Recenter else ProjectionHudIcon.Overview)
        drawHudButton(canvas, cx, cy, surface, accent, ProjectionHudIcon.heading(view.headingMode))
    }

    private fun drawGuidanceCard(canvas: Canvas, rect: RectF, scale: Float, surface: Int, foreground: Int, accent: Int) {
        drawRoundedSurface(canvas, rect, hud.corner, surface, hud.scale)
        val left = rect.left + hud.cardInset
        val end = rect.right - hud.cardInset
        val iconSize = hud.leadingSize
        val cy = if (view.guidanceDistance.isEmpty()) rect.centerY() else rect.top + 61f * scale
        val showTurn = view.action != "Unknown"
        if (showTurn) drawManeuverIcon(canvas, left + iconSize / 2f, cy, iconSize, accent, view.action)
        val textLeft = if (showTurn) left + iconSize + hud.cardInset else left
        if (view.guidanceDistance.isEmpty()) {
            drawLineText(canvas, view.guidanceTitle, textLeft, cy, end - textLeft, 45f * scale, foreground)
            return
        }
        drawLineText(canvas, view.guidanceDistance, textLeft, cy, end - textLeft, 92f * scale, foreground, 0.40f)
        drawLineText(canvas, view.guidanceTitle, left, rect.bottom - 39f * scale, end - left, 44f * scale, foreground, 0.76f)
    }

    private fun drawTripCard(canvas: Canvas, rect: RectF, scale: Float, surface: Int, foreground: Int, muted: Int) {
        drawRoundedSurface(canvas, rect, hud.corner, surface, hud.scale)
        val left = rect.left + hud.cardInset
        val space = rect.width() - 2f * hud.cardInset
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
}
