package io.github.lswlc33.zeehowebnext

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import kotlin.math.abs
import kotlin.math.atan2

internal const val PIN_HALF_WIDTH = 13f
internal const val PIN_HEIGHT = 32f
internal data class ProjectionRoadLabel(val center: Offset, val angle: Float)

/** Screen-space bounds shared by icons, text, road names and the HUD. */
internal class ProjectionLabelLayout(
    width: Float, height: Float, private val scale: Float, hud: ProjectionHudLayout?,
    origin: Offset, destination: Offset?, overview: Boolean,
) {
    private val screen = Rect(0f, 0f, width, height)
    private val safe = Rect(4f * scale, 4f * scale, width - 4f * scale, height - 26f * scale)
    private val occupied = mutableListOf<Rect>()

    init {
        val radius = if (hud != null && !overview) 85f else if (overview) 22f else 38f
        occupied += Rect(origin, radius * scale)
        if (destination != null) occupied += Rect(destination, (if (overview) 10f else 17f) * scale)
        if (hud != null) {
            val x = hud.inset + hud.cardWidth
            val right = width - hud.inset - hud.controlWidth
            occupied += Rect(0f, 0f, x, hud.inset + hud.guidanceHeight)
            occupied += Rect(0f, height - hud.inset - hud.tripHeight, x, height)
            occupied += Rect(right, 0f, width, hud.inset + hud.speedSize)
            occupied += Rect(right, height - hud.inset - 2 * hud.buttonSize - hud.buttonGap, width, height)
        }
    }

    private fun free(box: Rect) = box.topLeft in safe && box.bottomRight in safe && occupied.none { it.overlaps(box) }

    fun place(p: Offset, textWidth: Float, textHeight: Float, gap: Float, pin: Boolean): Rect? {
        if (p !in screen) return null
        val radius = PIN_HALF_WIDTH * scale
        val icon = if (pin) Rect(p.x - radius, p.y - PIN_HEIGHT * scale, p.x + radius, p.y).inflate(2f * scale) else null
        if (icon != null && !free(icon)) return null
        val w = textWidth / 2 + 4f * scale
        val h = textHeight / 2 + 3f * scale
        val anchor = icon?.center ?: p
        val dx = w + gap * scale + (icon?.width ?: 0f) / 2
        val dy = h + gap * scale + (icon?.height ?: 0f) / 2
        for (delta in listOf(Offset(dx, 0f), Offset(-dx, 0f), Offset(0f, -dy), Offset(0f, dy))) {
            val center = anchor + delta
            val box = Rect(center.x - w, center.y - h, center.x + w, center.y + h)
            if (!free(box)) continue
            occupied += box.inflate(3f * scale)
            if (icon != null) occupied += icon
            return box
        }
        return null
    }

    fun placeRoad(points: List<Offset>, target: Offset, textWidth: Float, textHeight: Float, clearance: Float): ProjectionRoadLabel? {
        val w = textWidth / 2 + 4f * scale
        val h = textHeight / 2 + 3f * scale
        var bestDistance = Float.POSITIVE_INFINITY
        var best: ProjectionRoadLabel? = null
        var bounds: Rect? = null
        var start = 0
        while (start < points.lastIndex) {
            val a = points[start]
            var end = start + 1
            val first = points[end] - a
            if (first == Offset.Zero) { start++; continue }
            // Coalesce dense samples on the same straight stretch, never bridge a turn.
            val tangent = first / first.getDistance()
            while (end < points.lastIndex) {
                val next = points[end + 1] - a
                if (abs(next.x * tangent.y - next.y * tangent.x) > 4f * scale) break
                val step = points[end + 1] - points[end]
                if (step.x * tangent.x + step.y * tangent.y < 0f) break
                end++
            }
            start = end
            val segment = points[end] - a
            val length = segment.getDistance()
            if (length < 2f * w) continue
            val dir = segment / length
            val v = target - a
            val along = (v.x * dir.x + v.y * dir.y).coerceIn(w, length - w)
            val normal = Offset(-dir.y, dir.x) * (h + clearance * scale)
            val rx = abs(dir.x) * w + abs(dir.y) * h
            val ry = abs(dir.y) * w + abs(dir.x) * h
            for (distance in floatArrayOf(along, along - w, along + w)) {
                if (distance < w || distance > length - w) continue
                val foot = a + dir * distance
                if (foot !in screen) continue
                for (side in intArrayOf(-1, 1)) {
                    val center = foot + normal * side.toFloat()
                    val score = (center - target).getDistanceSquared()
                    if (score >= bestDistance) continue
                    val box = Rect(center.x - rx, center.y - ry, center.x + rx, center.y + ry)
                    if (!free(box)) continue
                    val upright = if (dir.x < 0f) -dir else dir
                    best = ProjectionRoadLabel(center, Math.toDegrees(atan2(upright.y, upright.x).toDouble()).toFloat())
                    bounds = box
                    bestDistance = score
                }
            }
        }
        if (bounds != null) occupied += bounds.inflate(3f * scale)
        return best
    }
}
