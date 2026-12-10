package io.github.lswlc33.zeehocoui.battery

import io.github.lswlc33.zeehoshared.BatteryHistoryPoint
import io.github.lswlc33.zeehoshared.BatteryOcvPoint

internal data class BatteryHistoryReadout(val value: Double?, val timeMs: Long? = null)
internal data class BatteryHistoryRange(val minimum: Double?, val maximum: Double?)

/** 64dp diameter: forgiving for fingers without turning blank chart space into a sample. */
internal const val BATTERY_HISTORY_TOUCH_RADIUS_DP = 32f

internal fun batteryHistorySamples(points: List<BatteryHistoryPoint>): List<BatteryHistoryPoint> =
    points.filter { it.timeMs > 0L && it.value?.isFinite() == true }

internal fun batteryOcvSamples(points: List<BatteryOcvPoint>): List<BatteryOcvPoint> =
    points.filter { it.soc.isFinite() && it.soc in 0.0..100.0 && it.voltage.isFinite() && it.voltage > 0.0 }

internal fun batteryOcvReadout(points: List<BatteryOcvPoint>, selectedIndex: Int?): BatteryOcvPoint? =
    selectedIndex?.let { batteryOcvSamples(points).getOrNull(it) }

/**
 * Only screen positions of real drawn observations are candidates. Never project onto a line,
 * interpolate across missing samples/GAPs, or retain an old selection after a miss.
 * The caller converts the dp radius using the same density as drawing.
 */
internal fun batteryHistoryTouchIndex(
    positions: List<Pair<Float, Float>>, x: Float, y: Float,
    width: Float, height: Float, radius: Float,
): Int? {
    if (!x.isFinite() || !y.isFinite() || !width.isFinite() || !height.isFinite() ||
        !radius.isFinite() || width <= 0f || height <= 0f || radius <= 0f ||
        x < 0f || y < 0f || x > width || y > height) return null
    var nearest: Int? = null
    var nearestDistance = radius.toDouble() * radius
    positions.forEachIndexed { index, (px, py) ->
        if (!px.isFinite() || !py.isFinite() || px < 0f || py < 0f || px > width || py > height) return@forEachIndexed
        val dx = px.toDouble() - x
        val dy = py.toDouble() - y
        val distance = dx * dx + dy * dy
        if (distance <= nearestDistance && (nearest == null || distance < nearestDistance)) {
            nearest = index
            nearestDistance = distance
        }
    }
    return nearest
}

/** The resting range is from real finite observations, including isolated samples, never curve controls. */
internal fun batteryHistoryRange(points: List<BatteryHistoryPoint>): BatteryHistoryRange {
    val valid = points.filter { it.timeMs > 0L }.mapNotNull { it.value?.takeIf(Double::isFinite) }
    return BatteryHistoryRange(valid.minOrNull(), valid.maxOrNull())
}

/** The probe indexes real finite samples; the resting readout is their unweighted mean. */
internal fun batteryHistoryReadout(points: List<BatteryHistoryPoint>, selectedIndex: Int? = null): BatteryHistoryReadout {
    val valid = batteryHistorySamples(points)
    val selected = selectedIndex?.let { valid.getOrNull(it) }
    if (selected != null) return BatteryHistoryReadout(selected.value, selected.timeMs)
    val average = valid.takeIf { it.isNotEmpty() }?.let { samples -> samples.sumOf { it.value!! } / samples.size }
    return BatteryHistoryReadout(average?.takeIf { it.isFinite() })
}
