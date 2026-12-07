package io.github.lswlc33.zeehowebnext

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 沿用已经验证的采样归一化；响应时间仍是实际请求结束时间，不能在画图时抬高。 */
internal object CouiNativeFeed {
    suspend fun apply(
        context: Context,
        state: CouiState,
        captured: NativeStore.Session,
        dischargeTrips: List<CouiDischargeTrip> = state.dischargeTrips,
    ) = withContext(Dispatchers.IO) {
        if (state.demo) return@withContext
        val account = state.account ?: return@withContext
        val vehicle = state.vehicle ?: return@withContext
        val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return@withContext
        if (captured.accountId != account.id || captured.token != account.token || captured.uid != account.userid ||
            captured.vin != vehicle.vin || captured.vehicleAccountId != owner.id || captured.vehicleToken != owner.token || captured.vehicleUid != owner.userid ||
            !NativeStore.sameVehicle(context, captured)) return@withContext
        fun timed(id: String): Poller.TimedResult {
            val reply = state.responses[id]
            if (reply == null || !reply.ok || reply.requestAt <= 0 || reply.receivedAt < reply.requestAt) return Poller.TimedResult(null, 0, 0)
            val result = ApiClient.Result().apply {
                ok = reply.ok; auth = reply.auth; http = reply.http; data = reply.data; code = reply.code
                requestVin = if (id == "msg_unread") "" else vehicle.vin
            }
            return Poller.TimedResult(result, reply.requestAt, reply.receivedAt)
        }
        val home = state.responses["vehicle_home"]?.obj()
        if (home != null && home.has("vinNo") && home.optString("vinNo") != vehicle.vin) return@withContext
        val old = NativeStore.status(context)
        val packet = Poller.packet(timed("vehicle_home"), timed("battery_info"), timed("msg_unread"), vehicle.vin,
            old?.updatedAt ?: 0, old?.batteryAt ?: 0, old?.msgAt ?: 0)
        // 来源 1986bcdf / dd887b29：六项统计与页面同口径；缺值显式清空。
        val ledger = readChargeLedger(context, captured)
        val range = CouiRangeStore.load(context, state, captured, ledger, dischargeTrips)
        if (!NativeStore.sameVehicle(context, captured)) return@withContext
        CouiRangeStore.attach(packet, range)
        StatusFeed.apply(context, packet, captured, AppState.foreground, false)
        WidgetProviders.updateAll(context)
        if (NativeStore.backgroundEnabled(context)) {
            MonitorScheduler.ensure(context)
            MonitorService.start(context)
        }
    }
}
