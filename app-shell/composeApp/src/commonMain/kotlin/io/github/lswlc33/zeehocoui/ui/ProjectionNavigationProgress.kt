package io.github.lswlc33.zeehocoui.ui

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong

data class ProjectionNavFix(
    val point: HistoryMapPoint,
    val accuracyMeters: Double?,
    val elapsedMs: Long,
    val speedKph: Double?,
)

/** Project fixes onto line segments, not just the sparse vertices returned by the planner. */
internal class ProjectionRouteProgress(private val plan: ProjectionNavRoute) {
    private val points = plan.points
    private val north = 6_371_000.0 * PI / 180.0
    private val east = north * cos(points.first().latitude * PI / 180.0)
    private val meters = DoubleArray(points.size).apply {
        for (i in 1..lastIndex) {
            this[i] = this[i - 1] + hypot((points[i].longitude - points[i - 1].longitude) * east,
                (points[i].latitude - points[i - 1].latitude) * north)
        }
    }
    private var segment = 0
    private var traveled = 0.0

    /** Null means the fix is outside the remaining route corridor. */
    fun remaining(fix: ProjectionNavFix): ProjectionNavRoute? {
        val tolerance = maxOf(12.0, (fix.accuracyMeters ?: 0.0) * 1.5)
        var nearest = Double.POSITIVE_INFINITY
        var along = traveled
        for (i in segment until points.lastIndex) {
            val start = points[i]
            val dx = (points[i + 1].longitude - start.longitude) * east
            val dy = (points[i + 1].latitude - start.latitude) * north
            val x = (fix.point.longitude - start.longitude) * east
            val y = (fix.point.latitude - start.latitude) * north
            val fraction = ((x * dx + y * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            val offset = hypot(x - fraction * dx, y - fraction * dy)
            val at = meters[i] + fraction * (meters[i + 1] - meters[i])
            if (at < traveled - tolerance || offset >= nearest) continue
            // Prefer the current leg over a later crossing within GPS noise.
            if (at > along + 50.0 && offset + 3.0 >= nearest && nearest <= tolerance) continue
            nearest = offset
            along = at
        }
        if (nearest > tolerance) return null
        traveled = if (meters.last() - along < 5.0 && nearest <= 8.0) meters.last() else maxOf(traveled, along)
        while (segment < points.lastIndex - 1 && meters[segment + 1] <= traveled) segment++
        val fractionLeft = (meters.last() - traveled) / meters.last()
        val index = plan.steps.indexOfFirst { it.endPointIndex > segment }
        val step = plan.steps.getOrNull(index)?.let { current ->
            val start = plan.steps.getOrNull(index - 1)?.endPointIndex ?: 0
            val end = meters[current.endPointIndex]
            val length = end - meters[start]
            val distance = current.distanceMeters.takeIf { it > 0 }?.toDouble() ?: length
            current.copy(
                distanceMeters = (distance * (end - traveled) / length).roundToLong(),
                endPointIndex = current.endPointIndex - segment,
            )
        }
        return plan.copy(
            points = points.subList(segment, points.size),
            distanceMeters = (plan.distanceMeters * fractionLeft).roundToLong(),
            durationSeconds = (plan.durationSeconds * fractionLeft).roundToLong(),
            steps = listOfNotNull(step),
        )
    }
}
