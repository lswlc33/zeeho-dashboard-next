package io.github.lswlc33.zeehowebnext

import org.json.JSONArray
import org.json.JSONObject

/** 当前账号与车辆属主分开保存，切换之后不能借另一份凭据兜底。 */
data class CouiAccount(
    val id: String,
    val token: String,
    val userid: String,
    val name: String = "",
    // 与显示名分开：旧版非空 name 可能是用户备注，不能把它当成自动用户名覆盖。
    val confirmedName: String = "",
)

data class CouiVehicle(
    val vin: String,
    val name: String,
    val ownerAccountId: String,
    val raw: JSONObject = JSONObject(),
)

/** Optional transport observation; no Android or logger dependency in model/fake fixtures. */
interface CouiRequestObservation {
    fun executing() {}
    fun sent() {}
    fun headers(status: Int) {}
    fun complete(code: String, ok: Boolean, unknown: Boolean) {}
    fun failed(reason: String) {}
    fun cancelled() {}
    fun timeout() {}
    fun rejected() {}
    fun adopted() {}
    fun discarded() {}
    /** 详细模式开启时补充头与正文；默认忽略，模型与假传输不需要关心日志。 */
    fun detail(headers: Map<String, String>, body: String?) {}
    /** 详细模式下的响应摘要；默认忽略。 */
    fun detailResponse(body: String?) {}
}

data class CouiReply(
    val ok: Boolean = false,
    val code: String = "",
    val message: String = "",
    val data: Any? = null,
    val http: Int = 0,
    val auth: Boolean = false,
    val requestAt: Long = 0,
    val receivedAt: Long = 0,
    val observation: CouiRequestObservation? = null,
) {
    fun obj(): JSONObject = data as? JSONObject ?: JSONObject()
    fun array(): JSONArray = data as? JSONArray ?: JSONArray()
}

data class CouiBatteryAlert(val removedAt: Long = 0L, val reportedAt: Long = 0L) {
    val isRemoved: Boolean get() = removedAt > 0L && removedAt >= reportedAt
}

data class CouiState(
    val accounts: List<CouiAccount> = emptyList(),
    val currentAccountId: String = "",
    val vehicles: List<CouiVehicle> = emptyList(),
    val selectedVin: String = "",
    val responses: Map<String, CouiReply> = emptyMap(),
    val busy: Boolean = false,
    val error: String = "",
    val updatedAt: Long = 0,
    val accountEpoch: Long = 0,
    val vehicleEpoch: Long = 0,
    val demo: Boolean = false,
    val failedAccountIds: Set<String> = emptySet(),
    val vehicleListRefreshing: Boolean = false,
    val selectedVehicleAccountId: String = "",
    val accountsLoaded: Boolean = false,
    // 仅本次会话完整账号池成功返回原始空车辆数组后为 true；不持久化。
    val noVehicleConfirmed: Boolean = false,
    val batteryAlerts: Map<String, CouiBatteryAlert> = emptyMap(),
    /** Recent verified discharge evidence; memory only, never persisted as raw history. */
    internal val dischargeTrips: List<CouiDischargeTrip> = emptyList(),
) {
    val account: CouiAccount? get() = accounts.firstOrNull { it.id == currentAccountId }
    val vehicle: CouiVehicle? get() = vehicles.firstOrNull {
        it.vin == selectedVin && it.ownerAccountId == selectedVehicleAccountId
    } ?: vehicles.filter { it.vin == selectedVin }.minByOrNull { if (it.isSharedVehicle()) 1 else 0 }
    fun obj(id: String): JSONObject = responses[id]?.obj() ?: JSONObject()
}

/** 同 VIN 可关联多个账号；只有聚合切车视图去重，账号台数始终读取完整关联。 */
internal fun CouiState.vehiclePickerVehicles(aggregate: Boolean): List<CouiVehicle> {
    val candidates = if (aggregate) vehicles else vehicles.filter { it.ownerAccountId == currentAccountId }
    val ordered = candidates.sortedBy { if (it.isSharedVehicle()) 1 else 0 }
    return if (aggregate) ordered.distinctBy { it.vin } else ordered
}

/** sharedFlag 为 1/true 或 shared 为 true 表示别人分享给该账号的车。 */
internal fun CouiVehicle.isSharedVehicle(): Boolean =
    raw.optString("sharedFlag") in setOf("1", "true") || raw.optBoolean("shared", false)

internal fun JSONObject.vehicleMessageUnread(): Boolean = when (val value = opt("unread")) {
    is Boolean -> value
    else -> value?.toString() == "0"
}

fun JSONObject.couiText(vararg keys: String, fallback: String = "—"): String {
    for (key in keys) {
        val value = opt(key)
        if (value != null && value != JSONObject.NULL && value.toString().isNotBlank() && value.toString() != "null") {
            return value.toString()
        }
    }
    return fallback
}

fun JSONArray.couiObjects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
