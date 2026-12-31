package io.github.lswlc33.zeehocoui.ui

// Ported verbatim from native 8c49713 CouiChargeCurveDisplay; display-only policy.

import kotlin.math.abs
import kotlin.math.max

/** Display-only threshold; business sampling and energy integration keep their own 5-minute policy. */
internal const val BATTERY_CHARGE_SOLID_GAP_MS = 10 * 60 * 1000L

private const val BRIDGE_MIN_R2 = 0.90
private const val BRIDGE_MAX_SLOPE_DELTA = 0.25
private const val BRIDGE_EPSILON = 1e-9
private const val BRIDGE_WINDOW_SIZE = 3

/**
 * Splits charge curves for rendering while preserving every real endpoint.
 *
 * Short gaps remain solid. A longer gap is display-only bridged when three
 * finite samples on each side describe the same stable linear trend. The
 * function never creates an interpolated point; a rejected bridge becomes a
 * separate run so the chart can render its connector as a dashed gap.
 */
internal fun batteryChargeChartSegments(
    rows: List<AndroidRidePoint>,
    maxSolidGapMs: Long = BATTERY_CHARGE_SOLID_GAP_MS,
): List<List<AndroidRidePoint>> {
    val ordered = rows
        .filter { it.timeMs > 0 }
        .sortedBy { it.timeMs }
    if (ordered.isEmpty()) return emptyList()

    val segments = mutableListOf<List<AndroidRidePoint>>()
    var current = mutableListOf<AndroidRidePoint>()
    ordered.forEachIndexed { index, point ->
        if (point.value?.isFinite() != true) {
            if (current.isNotEmpty()) segments += current
            current = mutableListOf()
            return@forEachIndexed
        }
        val previous = current.lastOrNull()
        if (previous == null) {
            current += point
            return@forEachIndexed
        }

        val deltaMs = point.timeMs - previous.timeMs
        val explicitHardGap = point.gapBefore && point.hardGapBefore
        val needsBridgeDecision = point.gapBefore || deltaMs > maxSolidGapMs
        val canContinue = !explicitHardGap &&
            (!needsBridgeDecision || deltaMs <= maxSolidGapMs || canBridgeGap(current, ordered, index))

        if (!canContinue) {
            segments += current
            current = mutableListOf()
        }
        current += point
    }
    if (current.isNotEmpty()) segments += current
    return segments
}

private fun canBridgeGap(
    leftRows: List<AndroidRidePoint>,
    allRows: List<AndroidRidePoint>,
    rightIndex: Int,
): Boolean {
    if (leftRows.size < BRIDGE_WINDOW_SIZE) return false
    val rightRows = allRows.drop(rightIndex).take(BRIDGE_WINDOW_SIZE)
    if (rightRows.size < BRIDGE_WINDOW_SIZE) return false
    if (rightRows.drop(1).any { it.gapBefore && it.hardGapBefore }) return false

    val leftFit = linearFit(leftRows.takeLast(BRIDGE_WINDOW_SIZE)) ?: return false
    val rightFit = linearFit(rightRows) ?: return false
    if (leftFit.rSquared < BRIDGE_MIN_R2 || rightFit.rSquared < BRIDGE_MIN_R2) return false
    if (!sameSlopeSign(leftFit.slope, rightFit.slope)) return false

    val scale = max(abs(leftFit.slope), abs(rightFit.slope))
    return abs(leftFit.slope - rightFit.slope) <= scale * BRIDGE_MAX_SLOPE_DELTA + BRIDGE_EPSILON
}

private data class LinearFit(val slope: Double, val rSquared: Double)

private fun linearFit(points: List<AndroidRidePoint>): LinearFit? {
    if (points.size < 2) return null
    val x = points.map { it.timeMs.toDouble() / 60_000.0 }
    val y = points.mapNotNull { it.value }
    if (y.size != points.size) return null
    val meanX = x.average()
    val meanY = y.average()
    var covariance = 0.0
    var varianceX = 0.0
    var varianceY = 0.0
    for (i in points.indices) {
        val dx = x[i] - meanX
        val dy = y[i] - meanY
        covariance += dx * dy
        varianceX += dx * dx
        varianceY += dy * dy
    }
    if (varianceX <= BRIDGE_EPSILON) return null
    val slope = covariance / varianceX
    val rSquared = if (varianceY <= BRIDGE_EPSILON) 1.0
    else (covariance * covariance) / (varianceX * varianceY)
    return LinearFit(slope, rSquared)
}

/** Values at the top of a plot come from this series only; a missing value at the selected time stays unknown. */
internal data class BatteryChargeChartReadout(val minimum: Double?, val maximum: Double?, val selected: Double?)

internal fun batteryChargeChartReadout(
    rows: List<AndroidRidePoint>, selectedAt: Long?, displayedValues: Map<Long, Double> = emptyMap(),
): BatteryChargeChartReadout {
    fun display(point: AndroidRidePoint): Double? = point.value?.takeIf { it.isFinite() }?.let {
        displayedValues[point.timeMs]?.takeIf { value -> value.isFinite() } ?: it
    }
    val values = rows.filter { it.timeMs > 0L }.mapNotNull(::display)
    val selected = selectedAt?.let { at -> rows.firstOrNull { it.timeMs == at }?.let(::display) }
    return BatteryChargeChartReadout(values.minOrNull(), values.maxOrNull(), selected)
}

/** Select the nearest visible sample on the time axis anywhere inside the chart rectangle. */
internal fun batteryChartHitIndex(
    positions: List<Pair<Float, Float>>, x: Float, y: Float, radius: Float,
): Int? {
    if (!x.isFinite() || !y.isFinite() || !radius.isFinite() || radius <= 0f) return null
    var nearest: Int? = null
    var nearestDistance = Double.POSITIVE_INFINITY
    positions.forEachIndexed { index, (px, py) ->
        if (!px.isFinite() || !py.isFinite()) return@forEachIndexed
        val distance = kotlin.math.abs(px.toDouble() - x)
        if (distance < nearestDistance) {
            nearest = index
            nearestDistance = distance
        }
    }
    return nearest
}

private fun sameSlopeSign(left: Double, right: Double): Boolean {
    val leftNearZero = abs(left) <= BRIDGE_EPSILON
    val rightNearZero = abs(right) <= BRIDGE_EPSILON
    return leftNearZero && rightNearZero || leftNearZero == rightNearZero && left * right > 0
}
