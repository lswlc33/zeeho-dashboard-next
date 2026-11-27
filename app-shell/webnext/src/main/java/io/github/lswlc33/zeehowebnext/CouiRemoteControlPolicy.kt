package io.github.lswlc33.zeehowebnext

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** 遥控支持与设置编辑权限不同；共享身份仍由原车辆凭据提交并由服务端鉴权。 */
internal object CouiRemoteControlPolicy {
    data class Availability(val horn: Boolean = false, val lock: Boolean = false, val seat: Boolean = false) {
        fun allows(action: String): Boolean = when (action) {
            "horn", "loud" -> horn
            "lock", "unlock" -> lock
            "seat" -> seat
            else -> false
        }
    }

    fun evaluate(state: CouiState, busy: Boolean = false, seatHidden: Boolean = false): Availability {
        val vehicle = state.vehicle ?: return Availability()
        val account = state.account ?: return Availability()
        val credentials = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return Availability()
        if (state.demo || state.busy || busy || vehicle.vin.isBlank() ||
            account.token.isBlank() || account.userid.isBlank() || credentials.token.isBlank() || credentials.userid.isBlank()) return Availability()
        val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.data as? JSONObject ?: return Availability()
        if (home.optString("onlineStatus").trim().lowercase(Locale.ROOT) in setOf("0", "false", "offline")) return Availability()
        val items = state.responses["vehicle_set_items"]?.takeIf { it.ok }?.data
        fun support(code: String): Boolean? {
            val reported = capability(items, code)
            if (reported != null) return reported
            val permanent = home.optJSONArray("homePagePermanentFunctionList") ?: return null
            for (i in 0 until minOf(permanent.length(), 500)) {
                val row = permanent.optJSONObject(i) ?: continue
                if (row.optString("functionCode") == code) return flag(row, "isSupport") ?: true
            }
            return null
        }
        // false 是当前不可操作，不可用静态能力兜底盖掉；只有缺字段才回退。
        fun available(key: String, code: String): Boolean =
            support(code) != false && (flag(home, key) ?: (support(code) == true))
        return Availability(
            horn = available("loudlySearchCar", "LOUDLY_SEARCH_CAR"),
            // 两个解锁字段是不同通道：任一明确支持即可，两个明确拒绝时不能被静态能力兜底覆盖。
            lock = lockAvailability(home, support("ON_AND_OFF")),
            seat = !seatHidden && available("openCushionFlag", "OPEN_CUSHION"),
        )
    }

    private fun lockAvailability(home: JSONObject, capability: Boolean?): Boolean {
        val network = flag(home, "supportNetworkUnlock")
        val legacy = flag(home, "supportUnlock")
        return when {
            network == true || legacy == true -> true
            network == false && legacy == false -> false
            else -> capability == true
        }
    }

    private fun flag(row: JSONObject, key: String): Boolean? {
        val raw = row.opt(key)?.takeUnless { it == JSONObject.NULL } ?: return null
        val text = raw.toString().trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return null
        return text in setOf("1", "true")
    }

    private fun capability(value: Any?, code: String, depth: Int = 0): Boolean? {
        if (depth > 6) return null
        var supported: Boolean? = null
        fun include(result: Boolean?) {
            if (result == false || supported == null) supported = result
        }
        if (value is JSONObject) {
            if (value.optString("functionCode") == code) return flag(value, "isSupport")
            val keys = value.keys()
            while (keys.hasNext()) include(capability(value.opt(keys.next()), code, depth + 1))
        } else if (value is JSONArray) {
            for (i in 0 until minOf(value.length(), 500)) include(capability(value.opt(i), code, depth + 1))
        }
        // isSupportSetting 仅描述设置编辑能力，不能否定遥控。
        return supported
    }
}
