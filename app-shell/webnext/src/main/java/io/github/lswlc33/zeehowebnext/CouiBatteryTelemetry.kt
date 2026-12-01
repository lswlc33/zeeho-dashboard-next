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
 * 数据只来自当前捕获身份下真实回包的 battery_info，按账号、属主及 VIN 分区；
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
    fun record(context: Context, state: CouiState, current: () -> CouiState) {
        val key = scopeKey(state) ?: return
        if (CouiAccountRetention.vehicleKey(context, state.selectedVin) == null) return
        val reply = state.responses["battery_info"]?.takeIf { it.ok } ?: return
        val t = reply.receivedAt.takeIf { it > 0 } ?: return
        val now = System.currentTimeMillis()
        if (t > now + 60_000L || t < now - RETENTION_MS) return
        val battery = reply.obj()
        val voltage = CouiVehicleSettingPolicy.telemetryVoltage(couiBatteryNativeNumber(battery, "voltage"))
        val temp = CouiVehicleSettingPolicy.telemetryTemperature(couiBatteryNativeTempC(battery))
        if (voltage == null && temp == null) return

        synchronized(NativeStore.LOCK) {
            val nowState = current()
            if (nowState.accountEpoch != state.accountEpoch || nowState.vehicleEpoch != state.vehicleEpoch || scopeKey(nowState) != key) return
            val captured = NativeStore.snapshot(context)
            val account = state.account ?: return
            val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId } ?: return
            if (captured.accountId != account.id || captured.token != account.token || captured.uid != account.userid ||
                captured.vin != state.selectedVin || captured.vehicleAccountId != owner.id ||
                captured.vehicleToken != owner.token || captured.vehicleUid != owner.userid) return
            recordLocked(context, CouiAccountRetention.scopeKey(owner.id, owner.userid, state.selectedVin), t, voltage, temp, requestAt = reply.requestAt)
        }
    }

    @JvmStatic fun record(context: Context, ticket: MonitorIdentity.VehicleTicket, json: JSONObject) {
        val t = json.optLong("batteryAt", 0)
        if (t <= 0 || t > System.currentTimeMillis() || t < System.currentTimeMillis() - RETENTION_MS) return
        val voltage = CouiVehicleSettingPolicy.telemetryVoltage(valueOrNull(json.opt("voltage")))
        val temp = CouiVehicleSettingPolicy.telemetryTemperature(valueOrNull(json.opt("batteryTemp")))
        if (voltage == null && temp == null) return
        if (MonitorIdentity.authorized(context, ticket, "telemetry_prepare"))
            recordLocked(context, ticket.vehicleKey, t, voltage, temp, ticket, json.optLong("batteryRequestAt", t))
    }

    private val storeLock = Any()
    private fun recordLocked(context: Context, key: String, t: Long, voltage: Double?, temp: Double?, ticket: MonitorIdentity.VehicleTicket? = null, requestAt: Long): Unit = synchronized(storeLock) {
        val mark = HistoryClear.capture(context, key, requestAt, t) ?: return
        val stored = runCatching { JSONObject(PanelStore.get(context, KEY) ?: "{}") }.getOrNull() ?: return
        val rows = stored.optJSONArray(key) ?: JSONArray()
        val last = (rows.length() - 1 downTo 0).asSequence().mapNotNull { rows.optJSONObject(it) }
            .firstOrNull { it.optLong("t", -1) > 0 }
        val lastAt = last?.optLong("t", -1) ?: -1L
        if (lastAt >= t) return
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
        stored.put(key, rows)
        PanelStore.putHistory(context, KEY, stored.toString(), ticket, mark)
    }

    @JvmStatic fun clearAll(context: Context) = synchronized(storeLock) {
        check(PanelStore.put(context, KEY, "{}")) { "TELEMETRY_CLEAR_FAILED" }
    }

    @JvmStatic fun clearScope(context: Context, key: String, ownerId: String, vin: String) = synchronized(storeLock) {
        val stored = JSONObject(PanelStore.get(context, KEY) ?: "{}")
        val remove = mutableListOf<String>()
        stored.keys().forEach { old ->
            val fields = runCatching { JSONArray(old) }.getOrNull()
            if (old == key || fields?.length() == 3 && fields.optString(1) == ownerId && fields.optString(2) == vin) remove += old
        }
        remove.forEach { stored.remove(it) }
        check(PanelStore.put(context, KEY, stored.toString())) { "TELEMETRY_CLEAR_FAILED" }
    }

    fun scopeKey(state: CouiState): String? {
        val account = state.account ?: return null
        val vehicle = state.vehicle ?: return null
        if (state.demo || vehicle.vin.isBlank() || vehicle.vin != state.selectedVin || vehicle.ownerAccountId.isBlank()) return null
        return JSONArray().put(account.id).put(vehicle.ownerAccountId).put(vehicle.vin).toString()
    }

    fun samples(context: Context, key: String?): List<CouiBatteryTelemetrySample> {
        if (key == null) return emptyList()
        val scope = runCatching { JSONArray(key) }.getOrNull() ?: return emptyList()
        if (scope.length() != 3) return emptyList()
        val captured = NativeStore.vehicleSession(context, scope.getString(2)) ?: return emptyList()
        if (captured.accountId != scope.opt(0) || captured.vehicleAccountId != scope.opt(1) ||
            CouiAccountRetention.vehicleKey(context, scope.getString(2)) == null) return emptyList()
        val root = JSONObject(PanelStore.get(context, KEY) ?: "{}")
        val rows = JSONArray()
        val frozen = CouiAccountRetention.frozenTelemetry(context, key)
        val stable = CouiAccountRetention.scopeKey(captured.vehicleAccountId, captured.vehicleUid, captured.vin)
        val arrays = mutableListOf(frozen, root.optJSONArray(stable) ?: JSONArray())
        // Compatibility: only keys with the same verified owner and VIN; viewer is never authority.
        root.keys().forEach { old ->
            val fields = runCatching { JSONArray(old) }.getOrNull()
            if (fields?.length() == 3 && fields.optString(1) == captured.vehicleAccountId && fields.optString(2) == captured.vin)
                arrays += root.optJSONArray(old) ?: JSONArray()
        }
        for (array in arrays) for (index in 0 until array.length()) rows.put(array.opt(index))
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val t = row.optLong("t", -1).takeIf { it > 0 } ?: return@mapNotNull null
            CouiBatteryTelemetrySample(t, valueOrNull(row.opt("v")), valueOrNull(row.opt("c")))
        }.filter { (it.voltage != null || it.tempC != null) && HistoryClear.after(context, stable, it.timeMs) }.associateBy { it.timeMs }.values.sortedBy { it.timeMs }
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
