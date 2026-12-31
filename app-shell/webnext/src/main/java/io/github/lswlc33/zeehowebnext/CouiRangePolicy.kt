package io.github.lswlc33.zeehowebnext

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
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

/**
 * A reusable discharge observation.  [dSoc] is the raw percentage point drop,
 * [mass] is a bounded confidence multiplier, and time is represented by
 * the recorded interval.  The range estimator never needs a charge anchor.
 */
data class CouiDischargeTrip(
    val startAt: Long,
    val endAt: Long,
    val km: Double,
    val dSoc: Double,
    val mass: Double = 1.0,
) {
    val durationMs: Long get() = endAt - startAt
}

internal data class CouiRangeEfficiency(
    val kmPerDSoc: Double? = null,
    val reason: String = "insufficient",
)

internal object CouiRangePolicy {
    const val MIN_DISCHARGE_DSOC = 2.0
    private const val MAX_FULL_KM = 2000.0
    private const val RECENCY_HALF_LIFE_DAYS = 7.0
    private const val MAX_DSOC_BOOST = 1.20
    val modes = listOf("default", "custom", "estimated")
    private fun Double?.finite() = this?.takeIf { it.isFinite() }
    private fun rounded(value: Double) = floor(value * 10 + 0.5) / 10
    fun preferences(mode: String?, fullKm: Double?): CouiRangePreferences = CouiRangePreferences(
        mode?.takeIf { it in modes } ?: "default", fullKm.finite()?.takeIf { it > 0 && it <= MAX_FULL_KM },
    )
    fun usable(soc: Double) = max(soc - 5, 0.0)

    /** Validate and aggregate discharge trips into km per SOC percentage point. */
    fun efficiency(trips: List<CouiDischargeTrip>, now: Long? = null): CouiRangeEfficiency {
        if (trips.isEmpty()) return CouiRangeEfficiency(reason = "no-history")
        val valid = trips.filter(::validTrip)
        if (valid.isEmpty()) return CouiRangeEfficiency(reason = "insufficient")

        // Recency is the primary weight. dSOC can improve confidence only by
        // at most 20%, so one large discharge cannot buy a dominant weight.
        val referenceAt = now?.takeIf { it > 0 } ?: valid.maxOf { it.endAt }
        if (valid.any { it.endAt > referenceAt }) return CouiRangeEfficiency(reason = "future-sample")
        fun weight(trip: CouiDischargeTrip): Double {
            val ageDays = ((referenceAt - trip.endAt).coerceAtLeast(0L)) / 86_400_000.0
            val timeWeight = exp(-ln(2.0) * ageDays / RECENCY_HALF_LIFE_DAYS)
            val dSocBoost = 1.0 + ((trip.dSoc - MIN_DISCHARGE_DSOC) / 20.0)
                .coerceIn(0.0, MAX_DSOC_BOOST - 1.0)
            val mass = trip.mass.coerceIn(0.25, 1.0)
            return timeWeight * dSocBoost * mass
        }
        val values = valid.map { trip -> trip.km / trip.dSoc to weight(trip) }
        val center = weightedMedian(values)
        if (!center.isFinite() || center <= 0.0) return CouiRangeEfficiency(reason = "insufficient")
        // Winsorize around the robust center. This keeps a single bad sample
        // visible in the input while preventing it from setting the estimate.
        val lower = center * 0.5
        val upper = center * 1.5
        var totalWeight = 0.0
        var total = 0.0
        values.forEach { (value, sampleWeight) ->
            totalWeight += sampleWeight
            total += value.coerceIn(lower, upper) * sampleWeight
        }
        val result = total / totalWeight
        return if (result.isFinite() && result > 0.0) CouiRangeEfficiency(result, "")
        else CouiRangeEfficiency(reason = "insufficient")
    }

    private fun validTrip(trip: CouiDischargeTrip): Boolean =
        trip.startAt > 0 && trip.endAt > trip.startAt && trip.durationMs <= 7 * 86_400_000L &&
            trip.km.isFinite() && trip.km > 0.0 && trip.km <= MAX_FULL_KM &&
            trip.dSoc.isFinite() && trip.dSoc > MIN_DISCHARGE_DSOC && trip.dSoc <= 100.0 &&
            trip.mass.isFinite() && trip.mass > 0.0

    private fun weightedMedian(values: List<Pair<Double, Double>>): Double {
        val sorted = values.sortedBy { it.first }
        val total = sorted.sumOf { it.second }
        var cumulative = 0.0
        sorted.forEach { (value, weight) ->
            cumulative += weight
            if (cumulative >= total / 2.0) return value
        }
        return sorted.last().first
    }

    /** New dynamic estimator. Current SOC changes only [remainingKm]. */
    fun estimateDynamic(trips: List<CouiDischargeTrip>, reading: CouiRangeReading, now: Long): CouiRangeEstimate {
        val empty = CouiRangeEstimate(basis = "dynamic")
        val soc = reading.soc.finite()
        if (soc == null || soc !in 0.0..100.0) return empty.copy(reason = "no-reading")
        if (now <= 0) return empty.copy(reason = "no-reading")
        val recent = trips.filter { it.endAt in 1..now && it.startAt <= it.endAt }
        if (recent.isEmpty()) return empty.copy(reason = if (trips.isEmpty()) "no-history" else "insufficient")
        val rate = efficiency(recent, now)
        val kmPerDSoc = rate.kmPerDSoc ?: return empty.copy(reason = rate.reason)
        val full = kmPerDSoc * 100.0
        if (!full.isFinite() || full <= 0.0 || full > MAX_FULL_KM)
            return empty.copy(reason = "invalid-distance")
        return CouiRangeEstimate(
            fullKm = rounded(full),
            remainingKm = rounded(full * usable(soc) / 100.0),
            km = null,
            used = null,
            basis = "dynamic",
            reason = "",
        )
    }

    /** Existing callers retain the legacy anchor semantics. New dynamic callers use estimateDynamic. */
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
            if (!full.isFinite() || full <= 0 || full > MAX_FULL_KM) return empty.copy(reason = "invalid-distance", basis = basis)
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

    /** Legacy signature retained for stored/status compatibility; no derived per10+SOC fallback. */
    fun widgetRemaining(selected: Double?, per10: Double?, soc: Double?): Double? = selected.finite()
}
