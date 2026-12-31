package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehoshared.BatteryChargeSession
import kotlinx.serialization.json.*
import kotlin.math.abs

internal data class BatteryChargeUsage(
    val untilMs: Long, val elapsedMs: Long, val untilNextCharge: Boolean,
    val distanceKm: Double?, val usedPoints: Double?, val kmPerTenPoints: Double?,
)

private const val CHARGE_EDGE_WINDOW_MS = 300_000L

/** Raw charge samples carry metres. Only the actual boundary point can supply a measurement. */
private fun JsonObject.chargeEdge(from: Long, to: Long): JsonObject? {
    val at = text("t").toLongOrNull() ?: return null
    if (at !in from..to || text("state") != "1" || text("gap") == "true" || text("healthGap") == "true") return null
    return this
}

private fun chargeUsage(
    end: Long, point: JsonObject?, until: Long, nextCharge: Boolean,
    odoM: Double?, soc: Double?, aligned: Boolean = true,
): BatteryChargeUsage {
    val startM = point?.number("odo")?.takeIf { it >= 0 }
    val startSoc = point?.number("soc")?.takeIf { it in 0.0..100.0 }
    val elapsed = until - end
    val km = if (startM != null && odoM != null && odoM >= startM)
        ((odoM - startM) / 1000.0).takeIf { it <= 130.0 * elapsed / 3_600_000.0 } else null
    val used = if (startSoc != null && soc != null && soc in 0.0..startSoc) startSoc - soc else null
    // CouiRangePolicy.usage: avoid magnifying SOC rounding over a very small drop.
    val perTen = if (aligned && km != null && km > 0 && used != null && used >= 5) km * 10.0 / used else null
    return BatteryChargeUsage(until, elapsed, nextCharge, km, used, perTen)
}

private fun liveChargeUsage(state: AppState, end: Long, point: JsonObject?, now: Long): BatteryChargeUsage? {
    fun live(key: String) = state.responses[key]?.takeIf {
        it.live && it.requestAt in 1..it.receivedAt && it.receivedAt in end..now && now - it.receivedAt <= CHARGE_EDGE_WINDOW_MS
    }
    val home = live("vehicle_home")
    val battery = live("battery_info")
    val cell = (battery?.obj()?.get("batteryInfoList") as? JsonArray)?.firstOrNull() as? JsonObject
    val codes = listOfNotNull(home?.obj(), battery?.obj(), cell).mapNotNull { row ->
        (row["charging"] as? JsonPrimitive)?.booleanOrNull?.let { if (it) 1.0 else 0.0 }
            ?: row.number("chargeState", "chargeStatus", "chargingStatus", "chargeCode")
    }
    if (codes.isEmpty() || codes.any { it != 0.0 && it != 2.0 }) return null
    fun JsonObject.soc() = number("bmssoc", "soc", "batteryLevel")?.takeIf { it in 0.0..100.0 }
    val batterySoc = battery?.obj()?.soc() ?: cell?.soc()
    val soc = batterySoc ?: home?.obj()?.soc()
    val socAt = if (batterySoc != null) battery?.receivedAt else home?.receivedAt?.takeIf { soc != null }
    val km = home?.obj()?.number("totalRideMile", "totalMileage", "mileage")?.takeIf { it >= 0 }
    val odoAt = home?.receivedAt?.takeIf { km != null }
    val until = listOfNotNull(odoAt, socAt).maxOrNull() ?: return null
    return chargeUsage(end, point, until, false, km?.times(1000.0), soc,
        aligned = odoAt != null && socAt != null && abs(odoAt - socAt) <= 90_000L)
}

/** Expose scoped iOS ledger IDs to the same battery-detail links as Android. */
internal fun batteryChargeSessions(history: JsonObject?): List<BatteryChargeSession> {
    val rows = listOfNotNull(history?.get("current") as? JsonObject) +
        (history?.get("sessions") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    return rows.mapNotNull { row ->
        val from = row.text("from").toLongOrNull() ?: return@mapNotNull null
        val to = row.text("to").toLongOrNull() ?: return@mapNotNull null
        val points = row["pts"] as? JsonArray ?: return@mapNotNull null
        fun soc(point: JsonElement?) = (point as? JsonObject)?.number("soc")?.takeIf { it in 0.0..100.0 }
        BatteryChargeSession(row.text("id"), from, to, row.text("ended") == "true",
            socStart = soc(points.firstOrNull()), socEnd = soc(points.lastOrNull()),
            minutes = androidRideSessionMinutes(row), hidden = row.text("hidden") == "true",
            truncated = row.text("truncated") == "true", raw = row)
    }
}

/** Both hosts supply their scoped ledger newest first. Hidden, empty and active entries are still boundaries. */
internal fun batteryChargeUsage(history: JsonObject?, session: JsonObject, state: AppState, now: Long): BatteryChargeUsage? {
    if (history == null || session.text("ended") != "true" || state.account == null || state.vehicle == null) return null
    if (!history.text("vin").equals(state.selectedVin, ignoreCase = true) || history.text("ownerId") != state.selectedVehicleAccountId) return null
    val rows = history["sessions"] as? JsonArray ?: return null
    val index = rows.indexOf(session)
    if (index < 0) return null
    val from = session.text("from").toLongOrNull() ?: return null
    val end = session.text("to").toLongOrNull() ?: return null
    if (from <= 0 || end <= from || end > now) return null
    val last = (session["pts"] as? JsonArray)?.lastOrNull() as? JsonObject
    val point = last?.chargeEdge(maxOf(from, end - CHARGE_EDGE_WINDOW_MS), end)
    val next = if (index == 0) history["current"] else rows[index - 1]
    if (next == null || next is JsonNull) {
        if (index != 0 || history.text("state") == "1") return null
        return liveChargeUsage(state, end, point, now)
    }
    if (next !is JsonObject) return null
    val until = next.text("from").toLongOrNull()?.takeIf { it in end..now } ?: return null
    val first = (next["pts"] as? JsonArray)?.firstOrNull() as? JsonObject
    val start = first?.takeUnless { next.text("truncated") == "true" }
        ?.chargeEdge(until, minOf(next.text("to").toLongOrNull() ?: now, now, until + CHARGE_EDGE_WINDOW_MS))
    return chargeUsage(end, point, until, true, start?.number("odo"), start?.number("soc"))
}

/** The compact Home summary uses the same validated latest endpoint as the full charge detail. */
fun BatteryRangeReadout.withLatestChargeUsage(
    state: AppState, fromMs: Long, endMs: Long, last: JsonObject?, now: Long,
): BatteryRangeReadout {
    if (!state.matchesHistory(identity) || fromMs <= 0 || endMs <= fromMs || endMs > now) return this
    val point = last?.chargeEdge(maxOf(fromMs, endMs - CHARGE_EDGE_WINDOW_MS), endMs)
    val usage = liveChargeUsage(state, endMs, point, now) ?: return this
    return copy(daysSinceCharge = (usage.elapsedMs / 86_400_000L).toInt(), drivenKm = usage.distanceKm,
        usedPercent = usage.usedPoints, kmPerTenPercent = usage.kmPerTenPoints)
}
