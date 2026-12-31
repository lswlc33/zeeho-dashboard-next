package io.github.lswlc33.zeehowebnext

import org.json.JSONObject

/**
 * 原生 battery_info 读取边界：温度/SOH 既可能在顶层，也可能只在 batteryInfoList 首项。
 * 纯读取，不做任何推算；0/越界值由调用方按各自口径过滤。
 */
internal fun couiBatteryNativeNumber(battery: JSONObject?, key: String): Double? {
    fun number(value: Any?): Double? = when (value) {
        is Number -> value.toDouble().takeIf { it.isFinite() }
        is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
    number(battery?.opt(key))?.let { return it }
    val first = battery?.optJSONArray("batteryInfoList")?.optJSONObject(0)
    return first?.let { number(it.opt(key)) }
}

internal fun couiBatteryNativeTempC(battery: JSONObject?): Double? =
    couiBatteryNativeNumber(battery, "batteryTemp")?.takeIf { it != 0.0 && it in -50.0..150.0 }

internal fun couiBatteryNativeSoh(battery: JSONObject?): Double? =
    couiBatteryNativeNumber(battery, "soh")?.takeIf { it > 0.0 && it <= 100.0 }
