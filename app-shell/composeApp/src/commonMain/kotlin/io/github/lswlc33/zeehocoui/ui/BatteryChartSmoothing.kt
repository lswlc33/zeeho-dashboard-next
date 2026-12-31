package io.github.lswlc33.zeehocoui.battery

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Drawing-only coordinates: interpolated geometry is never an observation or a probe reading. */
internal data class CouiCurvePoint(val x: Double, val y: Double)

internal data class CouiCurveCubic(
    val start: CouiCurvePoint,
    val control1: CouiCurvePoint,
    val control2: CouiCurvePoint,
    val end: CouiCurvePoint,
) {
    /** X controls are at one/three and two/three of the interval, so X(t) is linear. */
    fun valueAt(x: Double): Double? {
        if (!x.isFinite() || x < start.x || x > end.x) return null
        if (x == start.x) return start.y
        if (x == end.x) return end.y
        val t = (x - start.x) / (end.x - start.x)
        fun mix(a: Double, b: Double): Double = a * (1.0 - t) + b * t
        val a = mix(start.y, control1.y)
        val b = mix(control1.y, control2.y)
        val c = mix(control2.y, end.y)
        return mix(mix(a, b), mix(b, c))
    }
}

internal data class CouiCurveRun(
    val points: List<CouiCurvePoint>,
    val cubics: List<CouiCurveCubic>,
) {
    /** Evaluate display geometry only; no extrapolation, gap filling, or source-data mutation. */
    fun valueAt(x: Double): Double? {
        if (!x.isFinite() || points.isEmpty() || x < points.first().x || x > points.last().x) return null
        val index = points.binarySearchBy(x) { it.x }
        if (index >= 0) return points[index].y
        return cubics.getOrNull(-index - 2)?.valueAt(x)
    }
}

/**
 * PCHIP / weighted harmonic tangents for non-uniform sample spacing.
 * A shared tangent gives C1 continuity. Extrema and plateaus have zero tangent;
 * every Bezier control stays inside its two observations, so there are no invented peaks.
 * Invalid/non-increasing coordinates start a new run instead of making a solid bridge.
 * Known missing-data/time gaps must also be split by the caller before this drawing-only fit.
 */
internal fun couiShapePreservingRuns(points: List<CouiCurvePoint>): List<CouiCurveRun> {
    val result = ArrayList<CouiCurveRun>()
    var run = ArrayList<CouiCurvePoint>()
    fun flush() {
        if (run.isNotEmpty()) result += fitCouiCurveRun(run.toList())
        run = ArrayList()
    }
    for (point in points) {
        if (!point.x.isFinite() || !point.y.isFinite()) {
            flush()
            continue
        }
        val previous = run.lastOrNull()
        if (previous != null) {
            val width = point.x - previous.x
            val secant = (point.y - previous.y) / width
            if (width <= 0.0 || !width.isFinite() || !secant.isFinite()) flush()
        }
        run += point
    }
    flush()
    return result
}

private fun fitCouiCurveRun(points: List<CouiCurvePoint>): CouiCurveRun {
    if (points.size < 2) return CouiCurveRun(points, emptyList())
    val widths = DoubleArray(points.size - 1) { points[it + 1].x - points[it].x }
    val secants = DoubleArray(widths.size) { (points[it + 1].y - points[it].y) / widths[it] }
    val tangents = DoubleArray(points.size)
    if (points.size == 2) {
        tangents[0] = secants[0]
        tangents[1] = secants[0]
    } else {
        tangents[0] = couiCurveEndpoint(widths[0], widths[1], secants[0], secants[1])
        tangents[tangents.lastIndex] = couiCurveEndpoint(widths.last(), widths[widths.lastIndex - 1],
            secants.last(), secants[secants.lastIndex - 1])
        for (i in 1 until points.lastIndex) {
            val before = secants[i - 1]
            val after = secants[i]
            if (before == 0.0 || after == 0.0 || (before > 0.0) != (after > 0.0)) continue
            // Normalize widths and slopes to avoid reciprocal overflow at near-flat samples.
            val scale = max(widths[i - 1], widths[i])
            val h0 = widths[i - 1] / scale
            val h1 = widths[i] / scale
            val weight = (2.0 * h1 + h0) / (3.0 * (h0 + h1))
            val base = min(abs(before), abs(after))
            val magnitude = base / (weight * (base / abs(before)) + (1.0 - weight) * (base / abs(after)))
            tangents[i] = if (before > 0.0) magnitude else -magnitude
        }
    }
    val cubics = widths.indices.map { i ->
        val a = points[i]
        val b = points[i + 1]
        val third = widths[i] / 3.0
        val low = min(a.y, b.y)
        val high = max(a.y, b.y)
        CouiCurveCubic(a,
            CouiCurvePoint(a.x + third, (a.y + tangents[i] * third).coerceIn(low, high)),
            CouiCurvePoint(b.x - third, (b.y - tangents[i + 1] * third).coerceIn(low, high)), b)
    }
    return CouiCurveRun(points, cubics)
}

private fun couiCurveEndpoint(h0: Double, h1: Double, d0: Double, d1: Double): Double {
    if (d0 == 0.0) return 0.0
    val scale = max(h0, h1)
    val weight = (h0 / scale) / (h0 / scale + h1 / scale)
    val tangent = (1.0 + weight) * d0 - weight * d1
    if (!tangent.isFinite()) return d0
    if ((tangent > 0.0) != (d0 > 0.0)) return 0.0
    if ((d0 > 0.0) != (d1 > 0.0) && abs(tangent / d0) > 3.0) return 3.0 * d0
    return tangent
}
