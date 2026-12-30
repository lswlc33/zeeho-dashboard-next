package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.ui.geometry.Offset
import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint as Point
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import io.github.lswlc33.zeehocoui.ui.ProjectionMapLabels
import io.github.lswlc33.zeehocoui.ui.ProjectionNavTrafficRoad
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2

/** One main-thread viewport and bounded memory cache per preview or instrument session. */
internal class ProjectionTileMap(context: Context, private val redraw: () -> Unit) {
    private val scope = MainScope()
    private val queue = CouiMapTileQueue<CouiMapTileRequest>(4)
    private val cache = LruCache<CouiMapTileRequest, Bitmap>(64)
    private val failed = mutableSetOf<CouiMapTileRequest>()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val credit = context.getString(R.string.projection_tiles_attribution)
    val unavailable = context.getString(R.string.projection_tiles_unavailable)
    private var visible = emptyList<CouiMapTileRequest>()

    fun move(tiles: List<ProjectionTile>) {
        val requests = tiles.map { it.request }
        if (requests == visible) return
        visible = requests
        load(queue.replace(this, requests.filter { cache.get(it) == null && it !in failed }))
    }

    private fun load(batch: List<CouiMapTileRequest>) {
        for (request in batch) scope.launch {
            val image = couiMapSourceTile(request, navigation = true)
            if (image != null) cache.put(request, image)
            if (image == null) failed.add(request)
            load(queue.complete(request))
            if (request in visible) redraw()
            if (image != null) return@launch
            delay(10_000L)
            failed.remove(request)
            if (request in visible) load(queue.replace(this@ProjectionTileMap, visible.filter { cache.get(it) == null && it !in failed }))
        }
    }

    fun close() {
        scope.cancel()
        queue.clear(this)
        cache.evictAll()
    }

    fun draw(
        canvas: Canvas, camera: ProjectionTileCamera, tiles: List<ProjectionTile>, dark: Boolean, width: Float, height: Float,
        origin: Point, destination: Point?, route: List<Point>, bearing: Double, scale: Float, overview: Boolean,
        traffic: List<ProjectionNavTrafficRoad>, labels: ProjectionMapLabels, hud: ProjectionHudLayout?,
    ): Boolean {
        canvas.drawColor(if (dark) Color.rgb(12, 27, 41) else Color.rgb(230, 237, 241))
        canvas.save()
        canvas.rotate(-camera.heading.toFloat(), camera.anchor.x, camera.anchor.y)
        val rect = RectF()
        var painted = false
        for (tile in tiles) {
            val image = cache.get(tile.request) ?: continue
            rect.set(tile.left, tile.top, tile.left + tile.size + 0.5f, tile.top + tile.size + 0.5f)
            canvas.drawBitmap(image, null, rect, bitmapPaint)
            painted = true
        }
        canvas.restore()

        val routeScale = scale * if (overview) 0.40f else 0.76f
        val pixels = route.map(camera::pixel)
        val arrow = if (pixels.size > 1) {
            val delta = pixels[1] - pixels[0]
            atan2(delta.x, -delta.y) * 180f / PI.toFloat()
        } else (bearing - camera.heading).toFloat()
        if (pixels.size > 1) {
            val path = Path().apply { moveTo(pixels.first().x, pixels.first().y) }
            for (i in 1..pixels.lastIndex) path.lineTo(pixels[i].x, pixels[i].y)
            val glow = strokePaint(64f * routeScale, Color.argb(48, 43, 140, 255)).apply {
                setShadowLayer(18f * routeScale, 0f, 0f, Color.argb(120, 43, 140, 255))
            }
            canvas.drawPath(path, glow)
            canvas.drawPath(path, strokePaint(32f * routeScale, Color.argb(238, 230, 242, 255)))
            canvas.drawPath(path, strokePaint(24f * routeScale, Color.rgb(43, 140, 255)))
            canvas.drawPath(path, strokePaint(5.5f * routeScale, Color.argb(238, 143, 203, 255)))
            drawRouteChevrons(canvas, path, routeScale)
        }
        for (road in traffic) {
            val color = when (road.status) {
                2 -> 0xFFFACC15.toInt()
                3 -> 0xFFEF4444.toInt()
                4 -> 0xFF991B1B.toInt()
                else -> continue
            }
            val path = Path()
            road.points.forEachIndexed { i, point ->
                val p = camera.pixel(point)
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            canvas.drawPath(path, strokePaint(5f * routeScale, color))
        }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) Color.WHITE else Color.rgb(30, 49, 65)
            textSize = 18f * scale
            setShadowLayer(3f * scale, 0f, 0f, if (dark) Color.BLACK else Color.WHITE)
        }
        val originPixel = camera.pixel(origin)
        drawLabels(canvas, camera, width, height, scale, dark, hud, overview, originPixel,
            destination?.let(camera::pixel), pixels, traffic, labels)
        destination?.let { drawDestination(canvas, camera.pixel(it), routeScale) }
        canvas.save()
        canvas.rotate(arrow, originPixel.x, originPixel.y)
        drawOriginArrow(canvas, originPixel, routeScale)
        canvas.restore()
        val offline = !painted && tiles.any { it.request in failed }
        label.textAlign = Paint.Align.CENTER
        label.textSize = 15f * scale
        canvas.drawText(if (offline) unavailable else credit, width / 2f, height - 8f * scale, label)
        return offline
    }

    private fun drawLabels(
        canvas: Canvas, camera: ProjectionTileCamera, width: Float, height: Float, scale: Float, dark: Boolean,
        hud: ProjectionHudLayout?, overview: Boolean, origin: Offset, destination: Offset?, route: List<Offset>,
        traffic: List<ProjectionNavTrafficRoad>, labels: ProjectionMapLabels,
    ) {
        val layout = ProjectionLabelLayout(width, height, scale, hud, origin, destination, overview)
        val foreground = if (dark) Color.WHITE else Color.rgb(29, 47, 64)
        val emphasis = if (dark) Color.rgb(135, 220, 255) else Color.rgb(11, 72, 148)
        val outline = if (dark) Color.rgb(11, 24, 40) else Color.WHITE
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4f * scale
        }
        val used = mutableSetOf<String>()
        fun label(name: String, p: Offset, size: Float, gap: Float, pin: Boolean = false) {
            if (name.isBlank() || name in used || p.x !in 0f..width || p.y !in 0f..height) return
            val text = if (name.length > 12) name.take(11) + "…" else name
            paint.textSize = size * scale
            paint.isFakeBoldText = !pin
            val box = layout.place(p, paint.measureText(text), paint.descent() - paint.ascent(), gap, pin) ?: return
            used += name
            val baseline = box.center.y - (paint.ascent() + paint.descent()) / 2f
            paint.style = Paint.Style.STROKE
            paint.color = outline
            canvas.drawText(text, box.center.x, baseline, paint)
            if (pin) canvas.drawCircle(p.x, p.y, 4f * scale, paint)
            paint.style = Paint.Style.FILL
            paint.color = if (pin) foreground else emphasis
            canvas.drawText(text, box.center.x, baseline, paint)
            if (pin) canvas.drawCircle(p.x, p.y, 4f * scale, paint)
        }
        if (destination != null) label(labels.destinationName, destination, 22f, 22f)

        // The remaining polyline replaces its first point but retains the original suffix.
        // Use the original step indices rather than the single active instruction in the HUD.
        val plan = labels.plan
        if (plan != null && route.size > 1) {
            val skipped = plan.points.size - route.size
            var start = 0
            val target = Offset(camera.anchor.x, height * 0.35f)
            for (step in plan.steps) {
                val end = step.endPointIndex - skipped
                if (end <= 0) continue
                if (step.road.isNotBlank() && step.road !in used) {
                    var best = Float.POSITIVE_INFINITY
                    var point = route[start]
                    for (i in start until end) {
                        val a = route[i]
                        val delta = route[i + 1] - a
                        val length = delta.getDistanceSquared()
                        if (length == 0f) continue
                        val v = target - a
                        val t = ((v.x * delta.x + v.y * delta.y) / length).coerceIn(0f, 1f)
                        val candidate = a + delta * t
                        val distance = (candidate - target).getDistanceSquared()
                        if (distance >= best) continue
                        best = distance
                        point = candidate
                    }
                    label(step.road, point, 20f, 18f)
                }
                start = end
                if (used.size >= 5) break
            }
        }
        if (camera.zoom < 14.0) return
        val limit = when { camera.zoom < 16.0 -> 5; camera.zoom < 18.0 -> 9; else -> 14 }
        for (road in traffic) {
            if (used.size >= limit / 2) break
            if (road.name.isBlank() || road.name in used) continue
            val p = road.points.asSequence().map(camera::pixel).firstOrNull { it.x in 0f..width && it.y in 0f..height } ?: continue
            label(road.name, p, 18f, 10f)
        }
        val visible = labels.places.mapNotNull { place ->
            val p = camera.pixel(place.point)
            if (p.x in 0f..width && p.y in 0f..height) place.name to p else null
        }.sortedBy { (_, p) -> (p - camera.anchor).getDistanceSquared() }
        for ((name, p) in visible) {
            if (used.size >= limit) break
            label(name, p, 18f, 7f, pin = true)
        }
    }

    private fun drawRouteChevrons(canvas: Canvas, path: Path, scale: Float) {
        val measure = PathMeasure(path, false)
        val spacing = 150f * scale
        val chevron = Path()
        val paint = strokePaint(6.5f * scale, Color.WHITE)
        var distance = spacing * 0.5f
        val position = FloatArray(2)
        val tangent = FloatArray(2)
        while (distance < measure.length) {
            if (!measure.getPosTan(distance, position, tangent)) break
            // Jump across the off-screen part of long routes without skipping visible arrows.
            val outside = maxOf(-position[0], position[0] - canvas.width, -position[1], position[1] - canvas.height)
            if (outside > spacing) {
                distance += (outside / spacing).toInt() * spacing
                continue
            }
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

    private fun drawOriginArrow(canvas: Canvas, point: Offset, scale: Float) {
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

    private fun drawDestination(canvas: Canvas, point: Offset, scale: Float) {
        canvas.drawCircle(point.x, point.y, 18f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 77, 79)
            setShadowLayer(10f * scale, 0f, 4f * scale, Color.argb(100, 0, 0, 0))
        })
        canvas.drawCircle(point.x, point.y, 18f * scale, strokePaint(5f * scale, Color.WHITE))
        canvas.drawCircle(point.x, point.y, 5f * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
    }

    private fun strokePaint(width: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
}
