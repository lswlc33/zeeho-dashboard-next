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

data class CouiReply(
    val ok: Boolean = false,
    val code: String = "",
    val message: String = "",
    val data: Any? = null,
    val http: Int = 0,
    val auth: Boolean = false,
    val requestAt: Long = 0,
    val receivedAt: Long = 0,
) {
    fun obj(): JSONObject = data as? JSONObject ?: JSONObject()
    fun array(): JSONArray = data as? JSONArray ?: JSONArray()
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
) {
    val account: CouiAccount? get() = accounts.firstOrNull { it.id == currentAccountId }
    val vehicle: CouiVehicle? get() = vehicles.firstOrNull { it.vin == selectedVin }
    fun obj(id: String): JSONObject = responses[id]?.obj() ?: JSONObject()
}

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
