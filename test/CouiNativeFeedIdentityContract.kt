package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

// Synthetic boundary types: no Android runtime, credentials, vehicle or network access.
internal data class CouiAccount(val id: String, val token: String, val userid: String)
internal data class CouiVehicle(val vin: String, val ownerAccountId: String)
internal data class CouiReply(val ok: Boolean = true, val auth: Boolean = false, val http: Int = 200,
    val data: Any? = null, val code: String = "", val requestAt: Long = 100L, val receivedAt: Long = 101L) {
    fun obj(): JSONObject? = data as? JSONObject
}
internal data class CouiState(val account: CouiAccount?, val vehicle: CouiVehicle?, val accounts: List<CouiAccount>,
    val responses: Map<String, CouiReply>, val demo: Boolean = false)
internal object NativeStore {
    data class Session(val accountId: String, val token: String, val uid: String, val vin: String,
        val vehicleAccountId: String, val vehicleToken: String, val vehicleUid: String,
        val epoch: Long, val vehicleEpoch: Long)
    data class Status(val updatedAt: Long = 0L, val batteryAt: Long = 0L, val msgAt: Long = 0L)
    @Volatile lateinit var current: Session
    fun snapshot(c: Context) = current
    fun sameVehicle(c: Context, s: Session) = s == current
    fun status(c: Context) = Status() // NativeStore clears active freshness when identity changes.
    fun backgroundEnabled(c: Context) = true
}
internal class ApiClient { class Result {
    var ok = false; var auth = false; var http = 0; var data: Any? = null; var code = ""; var requestVin = ""
} }
internal object Poller {
    data class TimedResult(val result: ApiClient.Result?, val requestAt: Long, val receivedAt: Long)
    fun packet(home: TimedResult, battery: TimedResult, msg: TimedResult, vin: String,
        oldHome: Long, oldBattery: Long, oldMessage: Long): JSONObject = JSONObject().put("at", home.receivedAt)
}
internal fun readChargeLedger(c: Context, s: NativeStore.Session) = Unit
internal object CouiRangeStore {
    fun load(c: Context, state: CouiState, s: NativeStore.Session, ledger: Unit) = Unit
    fun attach(packet: JSONObject, range: Unit) = Unit
}
internal object AppState { const val foreground = true }
internal object StatusFeed {
    val accepted = mutableListOf<NativeStore.Session>()
    fun apply(c: Context, packet: JSONObject, captured: NativeStore.Session, foreground: Boolean, manual: Boolean) {
        if (NativeStore.sameVehicle(c, captured) && packet.optLong("at") > 0) accepted += captured
    }
}
internal object WidgetProviders { var calls = 0; fun updateAll(c: Context) { calls++ } }
internal object MonitorScheduler { var calls = 0; fun ensure(c: Context) { calls++ } }
internal object MonitorService { var calls = 0; fun start(c: Context) { calls++ } }

private fun account(id: String) = CouiAccount(id, "synthetic-token-" + id, "synthetic-user-" + id)
private fun session(account: CouiAccount, owner: CouiAccount, vin: String, epoch: Long, vehicleEpoch: Long) =
    NativeStore.Session(account.id, account.token, account.userid, vin, owner.id, owner.token, owner.userid, epoch, vehicleEpoch)
private fun state(account: CouiAccount, owner: CouiAccount, vin: String) = CouiState(account,
    CouiVehicle(vin, owner.id), listOf(account, owner).distinctBy { it.id }, mapOf("vehicle_home" to CouiReply()))

fun main() = runBlocking {
    val context = Context()
    val a = account("account-a"); val b = account("account-b"); val owner = account("owner-a")
    val original = session(a, owner, "synthetic-vin-a", 1, 1)
    val originalState = state(a, owner, original.vin)
    fun reset() {
        NativeStore.current = original; StatusFeed.accepted.clear()
        WidgetProviders.calls = 0; MonitorScheduler.calls = 0; MonitorService.calls = 0
    }
    reset()
    applyCaptured(context, originalState, original)
    check(StatusFeed.accepted == listOf(original)) { "current source session must publish" }

    suspend fun delayed(label: String, switches: List<NativeStore.Session>) {
        reset()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val blocker = launch(Dispatchers.IO) {
            entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) { "fixture IO gate timed out" }
        }
        check(entered.await(10, TimeUnit.SECONDS)) { "fixture IO worker did not start" }
        val old = async(start = CoroutineStart.UNDISPATCHED) { applyCaptured(context, originalState, original) }
        try { switches.forEach { NativeStore.current = it } } finally { release.countDown() }
        blocker.join(); old.await()
        check(StatusFeed.accepted.isEmpty()) { label + ": stale source rebound to epoch=" +
            StatusFeed.accepted.joinToString { it.epoch.toString() + "/" + it.vehicleEpoch } }
        check(WidgetProviders.calls == 0 && MonitorScheduler.calls == 0 && MonitorService.calls == 0) {
            label + ": stale source triggered projection side effects"
        }
    }
    delayed("account A-B-A", listOf(session(b, owner, original.vin, 2, 2), original.copy(epoch = 3, vehicleEpoch = 3)))
    delayed("vehicle A-B-A", listOf(original.copy(vin = "synthetic-vin-b", vehicleEpoch = 2), original.copy(vehicleEpoch = 3)))
    delayed("owner credentials A-B-A", listOf(original.copy(vehicleToken = "synthetic-replacement", vehicleEpoch = 2), original.copy(vehicleEpoch = 3)))
    delayed("account A-B", listOf(session(b, owner, original.vin, 2, 2)))
    println("PASS native feed identity: current projection, queued account/vehicle/owner ABA, switched account, zero stale writes/widgets/scheduler/service")
}
