package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.*

/** Local preferences only; calculations stay in the host's existing CouiRangeStore/policy. */
data class BatteryRangePreferences(val mode: String = "default", val fullKm: Double? = null) {
    val valid: Boolean get() = mode in listOf("default", "custom", "estimated") &&
        (fullKm == null || fullKm.isFinite() && fullKm > 0 && fullKm <= 2000) && (mode != "custom" || fullKm != null)
}
data class BatteryRangeReadout(val identity: AppFeatureIdentity, val preferences: BatteryRangePreferences,
    val basis: String = "", val reason: String = "", val remainingKm: Double? = null,
    val daysSinceCharge: Int? = null, val drivenKm: Double? = null, val usedPercent: Double? = null,
    val kmPerTenPercent: Double? = null, val lowReserve: Boolean = false, val depleted: Boolean = false)

internal data class BatteryChargeEnergy(val kwh: Double?, val estimatedMinutes: Double?, val observedMinutes: Double?, val missingMinutes: Double?) {
    val estimated: Boolean get() = estimatedMinutes?.let { it > 0 } == true
}
internal fun batteryChargeEnergy(session: JsonObject?): BatteryChargeEnergy {
    val energy = session?.get("energy") as? JsonObject
    return BatteryChargeEnergy((energy?.number("totalKwh") ?: session?.number("kwh"))?.takeIf { it >= 0 },
        energy?.number("estimatedMin")?.takeIf { it >= 0 }, energy?.number("observedMin")?.takeIf { it >= 0 },
        energy?.number("missingMin")?.takeIf { it >= 0 })
}
internal fun batteryChargeVisibleSessions(sessions: List<JsonObject>?): List<JsonObject> =
    sessions.orEmpty().filterNot { it.text("hidden") == "true" }
internal fun batteryChargeSelected(sessions: List<JsonObject>?, id: String?): JsonObject? =
    id?.let { key -> batteryChargeVisibleSessions(sessions).firstOrNull { androidRideSessionKey(it) == key } }
internal fun batteryTelemetryWindow(samples: List<io.github.lswlc33.zeehocoui.data.AppHistorySample>, days: Long, nowMs: Long) =
    samples.filter { it.timeMs in (nowMs - days * 86_400_000L)..nowMs && (it.voltage != null || it.temperatureC != null) }
