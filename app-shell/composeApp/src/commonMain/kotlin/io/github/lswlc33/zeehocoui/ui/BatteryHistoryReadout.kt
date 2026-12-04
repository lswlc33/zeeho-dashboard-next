package io.github.lswlc33.zeehocoui.battery

import io.github.lswlc33.zeehoshared.BatteryHistoryPoint

internal data class BatteryHistoryReadout(val value: Double?, val timeMs: Long? = null)

/** The probe indexes real finite samples; the resting readout is their unweighted mean. */
internal fun batteryHistoryReadout(points: List<BatteryHistoryPoint>, selectedIndex: Int? = null): BatteryHistoryReadout {
    val valid = points.filter { it.value?.isFinite() == true }
    val selected = selectedIndex?.let { valid.getOrNull(it) }
    if (selected != null) return BatteryHistoryReadout(selected.value, selected.timeMs)
    val average = valid.takeIf { it.isNotEmpty() }?.let { samples -> samples.sumOf { it.value!! } / samples.size }
    return BatteryHistoryReadout(average?.takeIf { it.isFinite() })
}
