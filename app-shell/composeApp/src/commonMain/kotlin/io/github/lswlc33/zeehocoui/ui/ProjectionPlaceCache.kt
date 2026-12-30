package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.TimeSource

/** Session only. Nearby search returns a limited page, not full coverage of its 3 km radius. */
internal class ProjectionPlaceCache {
    private val areas = linkedMapOf<HistoryMapPoint, List<ProjectionNavPlace>>()
    private var failed: Pair<HistoryMapPoint, TimeSource.Monotonic.ValueTimeMark>? = null
    var target by mutableStateOf<HistoryMapPoint?>(null)
    var places by mutableStateOf(emptyList<ProjectionNavPlace>())
        private set

    fun needsQuery(point: HistoryMapPoint): Boolean {
        val hit = areas.keys.firstOrNull { projectionDistanceMeters(it, point) < 125.0 }
        if (hit != null) {
            areas[hit] = areas.remove(hit)!!
            return false
        }
        val failure = failed ?: return true
        return failure.second.elapsedNow().inWholeSeconds >= 30 || projectionDistanceMeters(failure.first, point) >= 125.0
    }

    fun record(point: HistoryMapPoint, result: List<ProjectionNavPlace>?) {
        if (result == null) {
            failed = point to TimeSource.Monotonic.markNow()
            return
        }
        areas[point] = result
        if (areas.size > 16) areas.remove(areas.keys.first())
        places = areas.values.flatten().distinctBy { it.name to it.point }
    }

    /** Interpolate along the remaining road, including routes with long, sparse segments. */
    fun ahead(center: HistoryMapPoint, route: ProjectionNavRoute): HistoryMapPoint? {
        var start = route.points.first()
        if (projectionDistanceMeters(center, start) > 125.0) return null
        var left = 260.0
        for (i in 1..route.points.lastIndex) {
            val end = route.points[i]
            val length = projectionDistanceMeters(start, end)
            if (length >= left) {
                val t = left / length
                return HistoryMapPoint(start.latitude + (end.latitude - start.latitude) * t,
                    start.longitude + (end.longitude - start.longitude) * t)
            }
            left -= length
            start = end
        }
        return null
    }
}
