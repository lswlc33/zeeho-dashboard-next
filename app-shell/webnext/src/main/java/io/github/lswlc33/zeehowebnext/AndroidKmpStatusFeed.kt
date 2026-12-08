package io.github.lswlc33.zeehowebnext

import android.content.Context
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject

/** Consumes shared HTTP observations once; never polls, prompts or starts background work. */
internal class AndroidKmpStatusFeed(context: Context, private val repository: AppRepository) {
    private val app = context.applicationContext
    fun bind(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        repository.state.collect { state ->
            val active = state.account ?: return@collect
            val vehicle = state.vehicle ?: return@collect
            val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return@collect
            val identity = repository.captureFeatureIdentity()
            try {
                val native = NativeStore.snapshot(app)
                fun current() = repository.featureIdentityCurrent(identity) && NativeStore.sameVehicle(app, native) &&
                    native.accountId == active.id && native.token == active.token && native.uid == active.userid &&
                    native.vin == vehicle.vin && native.vehicleAccountId == owner.id &&
                    native.vehicleToken == owner.token && native.vehicleUid == owner.userid
                if (!current()) return@collect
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
                if (current()) StatusFeed.apply(app, packet, native, AppState.foreground, false)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep last accepted native observations; do not invent a sample. */ }
        }
    }
}
