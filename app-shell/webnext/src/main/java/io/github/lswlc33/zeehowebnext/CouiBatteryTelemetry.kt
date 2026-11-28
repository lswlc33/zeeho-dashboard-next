package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 一次本地采样；任一字段为 null 表示本轮报文没给这个读数，绝不能当 0 画。 */
internal data class CouiBatteryTelemetrySample(
    val timeMs: Long,
    val voltage: Double?,
    val tempC: Double?,
)

/**
 * 电压/温度的 app 本地历史。
 *
 * 数据只来自当前捕获身份下真实回包的 battery_info，按 VIN 分区存在 PanelStore；
 * 不跨账号、不跨车、不上传，也不拿缓存车况补齐缺字段。滑块和设置页只读这份历史。
 */
internal object CouiBatteryTelemetryStore {
    private const val KEY = "zeeho.coui.battery.telemetry.v1"
    private const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
    private const val MIN_GAP_MS = 60_000L
    private const val MAX_SAMPLES = 2400
    private const val VOLTAGE_EPS = 0.05
    private const val TEMP_EPS = 0.5

    /** 在 dashboard 根部调用：每次 battery_info 换一包才可能落一条，重复重组不会重复记。 */
    fun record(context: Context, state: CouiState) {
        val vin = state.selectedVin
        val reply = state.responses["battery_info"]?.takeIf { it.ok } ?: return
        if (state.demo || vin.isBlank() || state.vehicle == null || NativeStore.vin(context) != vin) return
        val t = reply.receivedAt.takeIf { it > 0 } ?: return
        val now = System.currentTimeMillis()
        if (t > now + 60_000L || t < now - RETENTION_MS) return
        val battery = reply.obj()
        val voltage = CouiVehicleSettingPolicy.telemetryVoltage(couiBatteryNativeNumber(battery, "voltage"))
        val temp = CouiVehicleSettingPolicy.telemetryTemperature(couiBatteryNativeTempC(battery))
        if (voltage == null && temp == null) return

        val stored = runCatching { JSONObject(PanelStore.get(context, KEY) ?: "{}") }.getOrDefault(JSONObject())
        val rows = stored.optJSONArray(vin) ?: JSONArray()
        val last = (rows.length() - 1 downTo 0).mapNotNull { rows.optJSONObject(it) }
            .firstOrNull { it.optLong("t", -1) > 0 }
        val lastAt = last?.optLong("t", -1) ?: -1L
        if (lastAt == t) return
        if (lastAt > 0 && t - lastAt < MIN_GAP_MS) {
            val lastVoltage = last?.let { valueOrNull(it.opt("v")) }
            val lastTemp = last?.let { valueOrNull(it.opt("c")) }
            if (same(voltage, lastVoltage, VOLTAGE_EPS) && same(temp, lastTemp, TEMP_EPS)) return
            // 短时间内读数真变了：改写这一条，不堆出一串密集点。
            val index = indexOfTime(rows, lastAt)
            if (index >= 0) rows.put(index, point(t, voltage, temp)) else rows.put(point(t, voltage, temp))
        } else {
            rows.put(point(t, voltage, temp))
        }
        trim(rows, t)
        stored.put(vin, rows)
        PanelStore.put(context, KEY, stored.toString())
    }

    fun samples(context: Context, vin: String): List<CouiBatteryTelemetrySample> {
        if (vin.isBlank()) return emptyList()
        val root = runCatching { JSONObject(PanelStore.get(context, KEY) ?: "{}") }.getOrDefault(JSONObject())
        val rows = root.optJSONArray(vin) ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val t = row.optLong("t", -1).takeIf { it > 0 } ?: return@mapNotNull null
            CouiBatteryTelemetrySample(t, valueOrNull(row.opt("v")), valueOrNull(row.opt("c")))
        }.filter { it.voltage != null || it.tempC != null }.sortedBy { it.timeMs }
    }

    private fun indexOfTime(rows: JSONArray, timeMs: Long): Int {
        for (index in rows.length() - 1 downTo 0) {
            if (rows.optJSONObject(index)?.optLong("t", -1) == timeMs) return index
        }
        return -1
    }

    private fun point(t: Long, voltage: Double?, temp: Double?): JSONObject = JSONObject()
        .put("t", t)
        .put("v", voltage?.let { round(it) } ?: JSONObject.NULL)
        .put("c", temp?.let { round(it) } ?: JSONObject.NULL)

    private fun valueOrNull(value: Any?): Double? = when (value) {
        is Number -> value.toDouble().takeIf { it.isFinite() }
        is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun same(a: Double?, b: Double?, eps: Double): Boolean =
        CouiVehicleSettingPolicy.telemetrySame(a, b, eps)

    private fun round(value: Double): Double = kotlin.math.round(value * 100.0) / 100.0

    private fun trim(rows: JSONArray, now: Long) {
        var index = 0
        while (index < rows.length()) {
            val t = rows.optJSONObject(index)?.optLong("t", -1) ?: -1
            if (t <= 0 || t < now - RETENTION_MS) rows.remove(index) else index++
        }
        while (rows.length() > MAX_SAMPLES) rows.remove(0)
    }
}
