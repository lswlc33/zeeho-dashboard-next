package io.github.lswlc33.zeehowebnext

import android.content.Context
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Consumes shared HTTP observations once; never polls, prompts or starts background work. */
internal class AndroidKmpStatusFeed(context: Context, private val repository: AppRepository) {
    private val app = context.applicationContext
    fun bind(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        var lastIdentity: io.github.lswlc33.zeehocoui.data.AppFeatureIdentity? = null
        var lastHome: AppReply? = null
        var lastBattery: AppReply? = null
        var lastUnread: AppReply? = null
        var lastRide: AppReply? = null
        var lastTire: AppReply? = null
        var lastScore: AppReply? = null
        var lastUser: AppReply? = null
        var lastAnalyse: AppReply? = null
        var lastRideMonth: AppReply? = null
        repository.state.collect { state ->
            val active = state.account ?: return@collect
            val vehicle = state.vehicle ?: return@collect
            val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return@collect
            val identity = repository.captureFeatureIdentity()
            val home = state.responses["vehicle_home"]
            val battery = state.responses["battery_info"]
            val unread = state.responses["msg_unread"]
            val ride = state.responses["ride_home"]
            val tire = state.responses["tire_monitor"]
            val score = state.responses["profile:integral_total"] ?: state.responses["integral_total"]
            val user = state.responses["profile:user_info"] ?: state.responses["user_info"]
            val analyse = state.responses.entries.firstOrNull { it.key.startsWith("profile:analyse:") }?.value ?: state.responses["analyse"]
            val month = LocalDate.now().toString().take(7)
            val rideMonth = state.responses["ride_month:$month"]
            if (identity == lastIdentity && home === lastHome && battery === lastBattery && unread === lastUnread &&
                ride === lastRide && tire === lastTire && score === lastScore && user === lastUser && analyse === lastAnalyse && rideMonth === lastRideMonth) return@collect
            // 合并首屏并发到达的多个接口，避免连续抢锁写盘与多次全量重绘小组件。
            delay(250)
            try {
                val native = NativeStore.snapshot(app)
                fun current() = repository.featureIdentityCurrent(identity) && NativeStore.sameVehicle(app, native) &&
                    native.accountId == active.id && native.token == active.token && native.uid == active.userid &&
                    native.vin == vehicle.vin && native.vehicleAccountId == owner.id &&
                    native.vehicleToken == owner.token && native.vehicleUid == owner.userid
                if (!current()) return@collect
                fun objOf(reply: AppReply?): JSONObject? {
                    if (reply == null || !reply.ok || reply.auth) return null
                    val payload = reply.data as? JsonObject ?: return null
                    return runCatching { JSONObject(payload.toString()) }.getOrNull()
                }
                fun timed(id: String): Poller.TimedResult {
                    val reply: AppReply = state.responses[id] ?: return Poller.TimedResult(null, 0, 0)
                    if (!reply.ok || reply.requestAt <= 0 || reply.receivedAt < reply.requestAt) return Poller.TimedResult(null, 0, 0)
                    val value = ApiClient.Result().apply {
                        ok = reply.ok; http = reply.http; code = reply.code; auth = reply.auth
                        data = when (val payload = reply.data) {
                            is JsonObject -> JSONObject(payload.toString())
                            is JsonArray -> JSONArray(payload.toString())
                            else -> null
                        }
                        requestVin = if (id == "msg_unread") "" else vehicle.vin
                    }
                    return Poller.TimedResult(value, reply.requestAt, reply.receivedAt)
                }
                val old = NativeStore.status(app)
                val packet = Poller.packet(timed("vehicle_home"), timed("battery_info"), timed("msg_unread"),
                    vehicle.vin, old.updatedAt, old.batteryAt, old.msgAt)
                val rideChanged = ride !== lastRide || identity != lastIdentity
                val scoreChanged = score !== lastScore || identity != lastIdentity
                val tireChanged = tire !== lastTire || identity != lastIdentity
                val userChanged = user !== lastUser || identity != lastIdentity
                val analyseChanged = analyse !== lastAnalyse || identity != lastIdentity
                Poller.putExtras(
                    packet,
                    if (rideChanged) objOf(ride) else null,
                    if (scoreChanged) objOf(score) else null,
                    if (tireChanged) objOf(tire) else null,
                )
                if (userChanged) Poller.putUserFields(packet, objOf(user))
                if (analyseChanged) Poller.putAnalyseFields(packet, objOf(analyse))
                Poller.putRideMonthDays(packet, objOf(rideMonth), month)
                // 在锁外（IO 线程）计算充后统计（每10%续航 / 每Ah续航 / 充后天数等）与剩余续航，避免在 NativeStore.LOCK 内解密 Keystore 引发卡顿。
                CouiRangeStore.attachDerivedRangeMetrics(app, native, packet, old)
                if (current()) {
                    StatusFeed.apply(app, packet, native, AppState.foreground, false)
                    lastIdentity = identity; lastHome = home; lastBattery = battery; lastUnread = unread
                    lastRide = ride; lastTire = tire; lastScore = score; lastUser = user; lastAnalyse = analyse
                    lastRideMonth = rideMonth
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep last accepted native observations; do not invent a sample. */ }
        }
    }
}
