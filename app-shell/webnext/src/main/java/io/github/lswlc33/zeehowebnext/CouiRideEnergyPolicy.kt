package io.github.lswlc33.zeehowebnext

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.round

/** Result of applying the strict discharge threshold to one ride. */
internal data class CouiRideEnergyResult(
    val dSoc: Double? = null,
    val trip: CouiDischargeTrip? = null,
    val reason: String = "unknown",
) {
    val known: Boolean get() = trip != null && dSoc != null
}

/** Read-only trip summaries: no coordinates, fabricated endpoints, SOC rescaling or network access. */
internal object CouiRideEnergyPolicy {
    private val clockFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** Recorded timestamps are milliseconds; never guess seconds or invent a wall-clock axis. */
    fun millis(value: Any?): Long? {
        val number = when (value) {
            is Number -> value.toDouble()
            is String -> value.trim().toDoubleOrNull()
            else -> null
        } ?: return null
        return number.takeIf { it.isFinite() && it % 1.0 == 0.0 && it in 946684800000.0..4102444800000.0 }?.toLong()
    }

    private fun clock(value: String?): Long? = runCatching {
        LocalDateTime.parse(value.orEmpty().trim().replace('.', '-').replace('T', ' ').take(19), clockFormat)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()?.let(::millis)

    fun bounds(start: String?, end: String?, trajectory: String?): LongRange? {
        val from = clock(start)
        val to = clock(end)
        if (from != null && to != null) return (from..to).takeIf { to > from }
        // Parse only the fourth field (recorded time), never location/geometry for a hidden preview.
        val rawRows = trajectory.orEmpty().splitToSequence('&').take(100_001).toList()
        if (rawRows.size > 100_000) return null
        val times = rawRows.mapNotNull { row -> millis(row.split(',', limit = 5).getOrNull(3)) }
        val first = from ?: times.minOrNull() ?: return null
        val last = to ?: times.maxOrNull() ?: return null
        return (first..last).takeIf { last > first }
    }

    /**
     * Build the reusable discharge input used by dynamic range estimation.
     * The raw SOC delta is checked before any display rounding: exactly 2.0
     * percentage points is insufficient.
     */
    fun dischargeTrip(
        samples: List<CouiHistoryPoint>,
        trip: LongRange,
        km: Double?,
        mass: Double = 1.0,
    ): CouiRideEnergyResult {
        if (trip.last <= trip.first || km == null || !km.isFinite() || km <= 0.0 ||
            mass.isNaN() || !mass.isFinite() || mass <= 0.0) return CouiRideEnergyResult(reason = "insufficient")
        val rows = rideChartRows(samples, 0.0, 100.0)
        if (rows.any { it.gapBefore && it.timeMs in trip }) return CouiRideEnergyResult(reason = "unknown")
        val start = rideChartSocAt(rows, trip.first) ?: return CouiRideEnergyResult(reason = "unknown")
        val end = rideChartSocAt(rows, trip.last) ?: return CouiRideEnergyResult(reason = "unknown")
        val dSoc = start - end
        if (!dSoc.isFinite() || dSoc < 0.0) return CouiRideEnergyResult(reason = "unknown")
        if (dSoc <= CouiRangePolicy.MIN_DISCHARGE_DSOC) return CouiRideEnergyResult(dSoc = dSoc, reason = "insufficient")
        val input = CouiDischargeTrip(trip.first, trip.last, km, dSoc, mass)
        return CouiRideEnergyResult(dSoc = dSoc, trip = input, reason = "")
    }

    /** Compute Wh/km only from an upstream-validated full pack energy value. */
    fun whPerKm(trustedFullEnergyWh: Double?, usedPercent: Double?, km: Double?): Double? {
        val energy = trustedFullEnergyWh?.takeIf { it.isFinite() && it in 500.0..100_000.0 } ?: return null
        val used = usedPercent?.takeIf { it.isFinite() && it in 0.0..100.0 } ?: return null
        val distance = km?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        return (energy * used / 100.0 / distance).takeIf { it.isFinite() && it >= 0.0 }
    }

    /** Same thresholded assessment with an explicit name for call sites. */
    fun assess(samples: List<CouiHistoryPoint>, trip: LongRange, km: Double?, mass: Double = 1.0) =
        dischargeTrip(samples, trip, km, mass)

    /**
     * 行程消耗的百分比只看**首尾两个瞬时电量**：两点各自由两侧采样补间得到，中间断多久都不影响。
     * 端点附近取不到可信补间（两侧采样相隔超过 10 分钟、跨充电断点、电量回涨）时保持未知。
     */
    fun used(samples: List<CouiHistoryPoint>, trip: LongRange): Double? {
        if (trip.last <= trip.first) return null
        val rows = rideChartRows(samples, 0.0, 100.0)
        // 窗口内出现过充电就不再报「消耗」：电可能被充上去，首尾差值没有意义。
        if (rows.any { it.gapBefore && it.timeMs in trip }) return null
        return rideChartEnergyUsed(rows, trip)
    }

    /** 百分比只给整数：补间出来的小数位没有意义；四舍五入用 half-up，与 rideChartEnergyUsed 一致（kotlin.math.round 是 ties-to-even）。 */
    fun percent(value: Double?): String =
        value?.takeIf { it.isFinite() && it >= 0.0 }?.let { floor(it + 0.5).toInt().toString() } ?: "—"

    fun compact(value: Double?): String = value?.takeIf { it.isFinite() && it >= 0.0 }?.let {
        String.format(Locale.ROOT, "%.1f", it).removeSuffix(".0")
    } ?: "—"

    fun minutes(value: Double?): String = compact(value?.takeIf { it.isFinite() && it >= 0.0 }?.let(::round))
}
