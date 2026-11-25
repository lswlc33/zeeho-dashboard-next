package io.github.lswlc33.zeehowebnext

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * 来源：legacy@eb693559，0390dea7 / dd887b29 的 battery-range.js 与 chargelog.js。
 * 纯算法：里程锚点用米，当前里程用 km；缺失历史不借 API 续航替代。
 */
internal data class CouiRangeCycle(
    val startAt: Long, val endAt: Long,
    val odo0: Double? = null, val odo0Soc: Double? = null, val odo0At: Long? = null,
    val odo1: Double? = null, val odo1Soc: Double? = null, val socEnd: Double? = odo1Soc,
)
internal data class CouiRangeReading(
    val soc: Double?, val charging: Boolean?, val totalKm: Double?,
    val homeAt: Long?, val socAt: Long?,
)
internal data class CouiRangeEstimate(
    val fullKm: Double? = null, val remainingKm: Double? = null,
    val km: Double? = null, val used: Double? = null,
    val basis: String = "", val reason: String = "no-history",
)
internal data class CouiRangeUsage(
    val days: Int? = null, val km: Double? = null, val used: Double? = null, val per10: Double? = null,
)
internal data class CouiRangePreferences(val mode: String = "default", val fullKm: Double? = null)
internal data class CouiRangeDisplay(val value: Double?, val low: Boolean, val empty: Boolean)

internal object CouiRangePolicy {
    val modes = listOf("default", "custom", "estimated")
    private fun Double?.finite() = this?.takeIf { it.isFinite() }
    private fun rounded(value: Double) = floor(value * 10 + 0.5) / 10
    fun preferences(mode: String?, fullKm: Double?): CouiRangePreferences = CouiRangePreferences(
        mode?.takeIf { it in modes } ?: "default", fullKm.finite()?.takeIf { it > 0 && it <= 2000 },
    )
    fun usable(soc: Double) = max(soc - 5, 0.0)

    fun estimate(sessions: List<CouiRangeCycle>, reading: CouiRangeReading, now: Long,
        current: CouiRangeCycle? = null): CouiRangeEstimate {
        val empty = CouiRangeEstimate()
        val soc = reading.soc.finite()
        if (soc == null || soc !in 0.0..100.0 || reading.charging == null) return empty.copy(reason = "no-reading")
        val homeAt = reading.homeAt
        val socAt = reading.socAt
        if (homeAt != null && (homeAt <= 0 || homeAt > now) || socAt != null && (socAt <= 0 || socAt > now) ||
            homeAt != null && socAt != null && abs(homeAt - socAt) > 90_000) return empty.copy(reason = "unaligned")
        val rows = sessions.filter { it.endAt in 1..now && it.startAt in 1..it.endAt }.sortedByDescending { it.endAt }
        val last = rows.firstOrNull() ?: return empty
        if (homeAt != null && homeAt < last.endAt || socAt != null && socAt < last.endAt) return empty.copy(reason = "stale")
        fun calculate(km: Double, used: Double, basis: String): CouiRangeEstimate {
            if (!km.isFinite() || !used.isFinite() || km <= 0 || used !in 5.0..100.0)
                return empty.copy(reason = "insufficient", basis = basis)
            val full = km / used * 100
            if (!full.isFinite() || full <= 0 || full > 2000) return empty.copy(reason = "invalid-distance", basis = basis)
            return CouiRangeEstimate(rounded(full), rounded(full * usable(soc) / 100), rounded(km), rounded(used), basis, "")
        }
        if (soc <= 80 && !reading.charging) {
            val endOdo = last.odo1.finite()
            val odo = reading.totalKm.finite()
            val endSoc = last.odo1Soc.finite()
            if (endOdo == null || endOdo < 0 || odo == null || odo < 0 || odo * 1000 < endOdo ||
                endSoc == null || endSoc < soc || endSoc > 100) return empty.copy(reason = "no-anchor")
            val km = (floor(odo * 1000 + 0.5) - endOdo) / 1000
            if (homeAt != null && km > 0 && (homeAt <= last.endAt || km / ((homeAt - last.endAt) / 3600000.0) > 130))
                return empty.copy(reason = "invalid-distance")
            val result = calculate(km, endSoc - soc, "current")
            if (result.remainingKm != null) return result
        }
        val next = if (reading.charging) current else last
        val previous = if (reading.charging) last else rows.getOrNull(1)
        if (next == null || previous == null || next.startAt < previous.endAt) return empty
        val odo0 = next.odo0.finite()
        val odo1 = previous.odo1.finite()
        val soc0 = next.odo0Soc.finite()
        val soc1 = previous.odo1Soc.finite()
        if (odo0 == null || odo1 == null || odo0 < 0 || odo1 < 0 || odo0 < odo1 || soc0 == null || soc1 == null ||
            soc0 < 0 || soc1 > 100 || soc0 > soc1) return empty.copy(reason = "no-anchor", basis = "previous")
        val km = (odo0 - odo1) / 1000
        val hours = ((next.odo0At ?: next.startAt) - previous.endAt) / 3600000.0
        if (km > 0 && (hours <= 0 || km / hours > 130)) return empty.copy(reason = "invalid-distance")
        return calculate(km, soc1 - soc0, "previous")
    }

    fun usage(last: CouiRangeCycle?, reading: CouiRangeReading, now: Long): CouiRangeUsage {
        if (last == null || last.endAt !in 1..now || reading.charging != false) return CouiRangeUsage()
        val endSoc = last.socEnd.finite()
        val soc = reading.soc.finite()
        val used = if ((reading.socAt == null || reading.socAt >= last.endAt) && endSoc != null && endSoc in 0.0..100.0 &&
            soc != null && soc in 0.0..endSoc) endSoc - soc else null
        val odo = reading.totalKm.finite()
        val endOdo = last.odo1.finite()
        val km = if ((reading.homeAt == null || reading.homeAt >= last.endAt) && endOdo != null && endOdo >= 0 &&
            odo != null && odo >= 0 && odo * 1000 >= endOdo) (odo * 1000 - endOdo) / 1000 else null
        val aligned = reading.homeAt == null && reading.socAt == null ||
            reading.homeAt != null && reading.socAt != null && abs(reading.homeAt - reading.socAt) <= 90_000
        return CouiRangeUsage(((now - last.endAt) / 86_400_000).toInt(), km, used,
            if (aligned && km != null && km > 0 && used != null && used >= 5) km / used * 10 else null)
    }

    fun display(prefs: CouiRangePreferences, reading: CouiRangeReading, apiRange: Double?, estimate: CouiRangeEstimate): CouiRangeDisplay {
        val soc = reading.soc.finite()?.takeIf { it in 0.0..100.0 }
        val value = when (prefs.mode) {
            "custom" -> if (soc != null) prefs.fullKm?.let { rounded(it * usable(soc) / 100) } else null
            "estimated" -> estimate.remainingKm
            else -> apiRange.finite()?.takeIf { it >= 0 }
        }
        return CouiRangeDisplay(value, prefs.mode != "default" && soc != null && soc > 0 && soc <= 5, soc != null && soc == 0.0)
    }

    fun widgetRemaining(selected: Double?, per10: Double?, soc: Double?): Double? {
        selected.finite()?.let { return it }
        val level = soc.finite()?.takeIf { it > 0 && it <= 100 } ?: return null
        val rate = per10.finite()?.takeIf { it > 0 } ?: return null
        return (rate * usable(level) / 10).takeIf { it.isFinite() && it in 0.0..2000.0 }
    }
}
