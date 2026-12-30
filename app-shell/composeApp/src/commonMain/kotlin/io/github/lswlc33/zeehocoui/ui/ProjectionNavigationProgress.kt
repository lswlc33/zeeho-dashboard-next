package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
        var nearestSegment = segment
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
            nearestSegment = i
        }
        if (nearest > tolerance) return null
        val distanceToEnd = hypot((fix.point.longitude - points.last().longitude) * east,
            (fix.point.latitude - points.last().latitude) * north)
        if (distanceToEnd <= maxOf(5.0, fix.accuracyMeters ?: 0.0)) return plan.copy(
            points = listOf(points.last()), distanceMeters = 0, durationSeconds = 0, steps = emptyList(),
        )
        traveled = maxOf(traveled, along)
        while (segment < points.lastIndex - 1 && meters[segment + 1] <= traveled) segment++
        val fraction = ((traveled - meters[nearestSegment]) / (meters[nearestSegment + 1] - meters[nearestSegment])).coerceIn(0.0, 1.0)
        val remainingPoints = listOf(HistoryMapPoint(
            points[nearestSegment].latitude + (points[nearestSegment + 1].latitude - points[nearestSegment].latitude) * fraction,
            points[nearestSegment].longitude + (points[nearestSegment + 1].longitude - points[nearestSegment].longitude) * fraction,
        )) + points.drop(nearestSegment + 1)
        val fractionLeft = (meters.last() - traveled) / meters.last()
        val index = plan.steps.indexOfFirst { it.endPointIndex > segment }
        val step = plan.steps.getOrNull(index)?.let { current ->
            val start = plan.steps.getOrNull(index - 1)?.endPointIndex ?: 0
            val end = meters[current.endPointIndex]
            val length = end - meters[start]
            val distance = current.distanceMeters.takeIf { it > 0 }?.toDouble() ?: length
            current.copy(
                distanceMeters = maxOf(1L, (distance * (end - traveled) / length).roundToLong()),
                endPointIndex = current.endPointIndex - segment,
            )
        }
        return plan.copy(
            points = remainingPoints,
            distanceMeters = maxOf(1L, (plan.distanceMeters * fractionLeft).roundToLong()),
            durationSeconds = (plan.durationSeconds * fractionLeft).roundToLong(),
            steps = listOfNotNull(step),
        )
    }
}

/** Updated by GPS and route events; no phone display frame is required to advance the trip. */
internal class ProjectionNavigationTrack {
    var route by mutableStateOf<ProjectionNavRoute?>(null)
        private set
    var remaining by mutableStateOf<ProjectionNavRoute?>(null)
        private set
    var replanStart by mutableStateOf<HistoryMapPoint?>(null)
        private set
    var replanFailed by mutableStateOf(false)
        private set
    private var progress: ProjectionRouteProgress? = null
    private var lastReplanMs = -8_000L

    fun setPlan(plan: ProjectionNavRoute?) {
        route = plan
        remaining = plan
        progress = plan?.let(::ProjectionRouteProgress)
        replanStart = null
        replanFailed = false
    }

    fun resetReplan() {
        replanStart = null
        replanFailed = false
        lastReplanMs = -8_000L
    }

    fun advance(fix: ProjectionNavFix) {
        val progress = progress ?: return
        if ((fix.accuracyMeters ?: 0.0) > 35.0) return
        val matched = progress.remaining(fix)
        if (matched != null) {
            remaining = matched
            resetReplan()
            return
        }
        if (replanStart == null && fix.elapsedMs - lastReplanMs >= 8_000L) {
            lastReplanMs = fix.elapsedMs
            replanStart = fix.point
            replanFailed = false
        }
    }

    fun completeReplan(result: ProjectionNavRoute?) {
        if (result != null) return setPlan(result)
        replanStart = null
        replanFailed = true
    }
}
