package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*
import kotlin.math.abs
import kotlin.math.round

/** Same sensor identity/range/wire types as the production Android tire policy. */
internal object AppFeatureTirePolicy {
    private fun string(row: JsonObject, key: String): String? = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun number(value: JsonElement?): Double? = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf(Double::isFinite)
    private fun tenth(value: Double): Boolean = value.isFinite() && abs(round(value * 10) / 10 - value) <= 0.000001

    fun validate(body: JsonObject, state: AppState) {
        val vin = state.vehicle?.vin ?: fail("NO_VEHICLE")
        val monitoring = state.responses["tire_monitor"]?.takeIf { it.ok }?.data as? JsonObject ?: fail("TIRE_READ_REQUIRED")
        val bodySensor=string(body, "sensorId") ?: fail("FEATURE_BODY_INVALID")
        val settingReply=state.responses["tire_sensor_setting:"+bodySensor] ?: state.responses["tire_sensor_setting"]
        val setting=settingReply?.takeIf { it.ok }?.data as? JsonObject ?: fail("TIRE_READ_REQUIRED")
        if (string(monitoring, "vinNo") != vin || string(setting, "vinNo") != vin) fail("TIRE_READ_REQUIRED")
        val rows = monitoring["realTimeData"] as? JsonArray ?: fail("TIRE_READ_REQUIRED")
        if (rows.size != 2) fail("TIRE_READ_REQUIRED")
        val sensors = rows.map { element ->
            val row = element as? JsonObject ?: fail("TIRE_READ_REQUIRED")
            val id = string(row, "sensorId")?.takeIf { Regex("[0-9]{1,128}").matches(it) } ?: fail("TIRE_READ_REQUIRED")
            val position = number(row["sensorPosition"])?.takeIf { it == 1.0 || it == 2.0 }?.toInt() ?: fail("TIRE_READ_REQUIRED")
            id to position
        }
        if (sensors.map { it.first }.toSet().size != 2 || sensors.map { it.second }.toSet() != setOf(1,2)) fail("TIRE_READ_REQUIRED")
        val id = string(setting, "sensorId") ?: fail("TIRE_READ_REQUIRED")
        val sensor = sensors.firstOrNull { it.first == id } ?: fail("TIRE_READ_REQUIRED")
        if (number(setting["sensorPosition"]) != sensor.second.toDouble()) fail("TIRE_READ_REQUIRED")
        val range = setting["safePressOptionalRange"] as? JsonArray ?: fail("TIRE_READ_REQUIRED")
        if (range.size != 2) fail("TIRE_READ_REQUIRED")
        val minimum = number(range[0]) ?: fail("TIRE_READ_REQUIRED")
        val maximum = number(range[1]) ?: fail("TIRE_READ_REQUIRED")
        val previousLow = number(setting["safePressureMin"]) ?: fail("TIRE_READ_REQUIRED")
        val previousHigh = number(setting["safePressureMax"]) ?: fail("TIRE_READ_REQUIRED")
        if (minimum <= 0 || minimum >= maximum || !tenth(minimum) || !tenth(maximum) ||
            !tenth(previousLow) || !tenth(previousHigh) || previousLow < minimum || previousHigh > maximum || previousLow >= previousHigh)
            fail("TIRE_READ_REQUIRED")
        if (body.keys != setOf("safePressureMax", "safePressureMin", "sensorId") || string(body, "sensorId") != id) fail("FEATURE_BODY_INVALID")
        fun pressure(key: String): Double {
            val raw = string(body, key) ?: fail("FEATURE_BODY_INVALID")
            if (!Regex("(?:0|[1-9][0-9]*)[.][0-9]").matches(raw)) fail("FEATURE_BODY_INVALID")
            return raw.toDoubleOrNull()?.takeIf { it.isFinite() && tenth(it) } ?: fail("FEATURE_BODY_INVALID")
        }
        val low = pressure("safePressureMin")
        val high = pressure("safePressureMax")
        if (low < minimum || high > maximum || low >= high) fail("FEATURE_BODY_INVALID")
    }
}
