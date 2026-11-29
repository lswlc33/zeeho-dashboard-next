package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONObject

/** 仅恢复原生已接受的车辆路由；账号 ID、token、UID 必须全部匹配当前私有账号库。 */
internal fun restoreCouiRoutes(context: Context, accounts: List<CouiAccount>): List<CouiVehicle> =
    NativeStore.vehicleSessions(context).mapNotNull { route ->
        val owner = accounts.firstOrNull {
            it.id == route.vehicleAccountId && it.token == route.vehicleToken && it.userid == route.vehicleUid
        } ?: return@mapNotNull null
        if (!route.vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) return@mapNotNull null
        // 原生路由不包含共享权限与车型能力，未知时按共享车收敛，联网回读前不开放属主专用写入。
        CouiVehicle(route.vin, route.name, owner.id, JSONObject().put("vinNo", route.vin)
            .put("vehicleName", route.name).put("sharedFlag", "1"))
    }.distinctBy { it.ownerAccountId to it.vin }
