package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class BatteryChargeReadings(
    val powerW: Double?,
    val currentA: Double?,
    val temperatureC: Double?,
    val chargedMinutes: Double?,
)

/** Native chargeWatt/chargeAmp: correct raw measurements before the one display projection. */
internal fun batteryChargeReadings(home: JsonObject?, battery: JsonObject?, scale: Int = 1): BatteryChargeReadings {
    val voltage = battery?.number("voltage", "bmsVoltage")?.takeIf { it > 0 }
        ?: home?.number("voltage", "bmsVoltage")?.takeIf { it > 0 }
    val amps = battery?.number("current")
    val declared = (battery?.number("power") ?: home?.number("batteryPower"))?.takeIf { abs(it) > 0 }
    val rawWatts = declared ?: if (voltage != null && amps != null) voltage * amps else null
    val watts = rawWatts?.takeIf { it.isFinite() }?.roundToInt()?.toDouble()
    val correctedAmps = if (declared != null && voltage != null &&
        (amps == null || abs(voltage * amps - declared) > abs(declared) * 0.2)) {
        (declared / voltage * 10).takeIf { it.isFinite() }?.roundToInt()?.div(10.0)
    } else amps
    // The native reader checks the top-level field before batteryInfoList's first entry.
    val nativeTemp = (battery?.number("batteryTemp")
        ?: ((battery?.get("batteryInfoList") as? JsonArray)?.firstOrNull() as? JsonObject)?.number("batteryTemp"))
        ?.takeIf { it != 0.0 && it in -50.0..150.0 }
    val temperature = listOfNotNull(nativeTemp, battery?.number("temp"), home?.number("batteryTemp", "temp"))
        .firstOrNull { it != 0.0 && it in -50.0..150.0 }
    val multiplier = if (scale == 2) 2 else 1
    return BatteryChargeReadings(
        powerW = watts?.times(multiplier),
        currentA = correctedAmps?.takeIf { it.isFinite() }?.times(multiplier),
        temperatureC = temperature,
        chargedMinutes = batteryChargeElapsedMinutes(home?.text("chargeTimeString")),
    )
}

/** The same accepted vehicle_home format as native chargeChargedMinutes (for example 1h54min). */
internal fun batteryChargeElapsedMinutes(text: String?): Double? {
    val match = Regex("^(?:(\\d+)\\s*h)?\\s*(\\d+)\\s*min$", RegexOption.IGNORE_CASE)
        .matchEntire(text?.trim().orEmpty()) ?: return null
    val hours = match.groupValues[1].toDoubleOrNull() ?: 0.0
    val minutes = match.groupValues[2].toDoubleOrNull() ?: return null
    return (hours * 60 + minutes).takeIf { it.isFinite() && it > 0 }
}

/** Only the host's current, fresh local session can supply an ETA; no SOC-based guess. */
internal fun batteryChargeEtaAt(history: JsonObject?, nowMs: Long): Long? {
    val current = history?.get("current") as? JsonObject ?: return null
    if (current.text("ended") != "false") return null
    val latest = (current["pts"] as? JsonArray)?.filterIsInstance<JsonObject>()
        ?.mapNotNull { it.number("t")?.takeIf { time -> time > 0 && time <= nowMs }?.toLong() }
        ?.maxOrNull() ?: return null
    if (nowMs - latest > 5 * 60_000L) return null
    val eta = current["eta"] as? JsonObject ?: return null
    if (eta.text("stalled") == "true") return null
    return eta.number("at")?.takeIf { it >= nowMs && it <= nowMs + 12 * 60 * 60_000L }?.toLong()
}

internal fun batteryChargeDurationShort(minutes: Double?): String {
    if (minutes == null || !minutes.isFinite() || minutes < 0) return "—"
    val total = minutes.toInt()
    return when {
        total < 60 -> "${total}m"
        total % 60 == 0 -> "${total / 60}h"
        else -> "${total / 60}h${total % 60}m"
    }
}
