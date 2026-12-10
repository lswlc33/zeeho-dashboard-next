package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.webkit.WebView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.setMain
import org.json.ContractJsonProbe
import org.json.JSONArray
import org.json.JSONObject

// Synthetic types at Android/native persistence boundaries only. No account or vehicle data.
internal data class CouiAccount(val id: String, val token: String = "fixture-token", val userid: String = "fixture-user")
internal data class CouiVehicle(val vin: String, val ownerAccountId: String)
internal data class CouiState(val account: CouiAccount? = null, val vehicle: CouiVehicle? = null,
    val accounts: List<CouiAccount> = emptyList(), val vehicles: List<CouiVehicle> = emptyList(),
    val accountEpoch: Long = 1, val vehicleEpoch: Long = 1, val updatedAt: Long = 0, val demo: Boolean = false,
    val dischargeTrips: List<CouiDischargeTrip> = emptyList()) {
    val currentAccountId get() = account?.id.orEmpty()
    val selectedVin get() = vehicle?.vin.orEmpty()
}
internal object CouiAccountNamePolicy {
    fun sameIdentity(a: CouiAccount?, b: CouiAccount?) = a == b
}
internal data class ChargeSession(val id: String, val ended: Boolean = true, val truncated: Boolean = false,
    val points: List<JSONObject> = listOf(JSONObject().put("t", 1).put("soc", 30)))
internal data class ChargeLedger(val sessions: List<ChargeSession> = emptyList())
internal data class CouiDischargeTrip(val startAt: Long = 0, val endAt: Long = 0)
internal data class CouiRangePreferences(val mode: String = "default")
internal object CouiRangeStore {
    fun read(c: Context, captured: NativeStore.Session) = CouiRangePreferences()
}
internal object CouiDynamicRideHistory {
    suspend fun load(c: Context, state: CouiState, captured: NativeStore.Session, now: Long,
        call: suspend (String, Map<String, String>, () -> Boolean) -> Any): List<CouiDischargeTrip> = emptyList()
}
internal object NativeStore {
    data class Session(val accountId: String = "account-a", val vehicleAccountId: String = "owner-a",
        val vehicleUid: String = "fixture-user", val vehicleToken: String = "fixture-token",
        val vin: String = "fixture-vin", val epoch: Long = 1, val vehicleEpoch: Long = 1) {
        fun vehicleReady() = accountId.isNotBlank() && vehicleAccountId.isNotBlank() && vin.isNotBlank()
    }
    @Volatile var current = Session()
    @Volatile var snapshotHook: (() -> Unit)? = null
    fun snapshot(c: Context): Session { snapshotHook?.invoke(); return current }
    fun receiptState(s: Session) = if (s == current) 1 else -1
    fun sameVehicle(c: Context, s: Session) = current.vehicleAccountId == s.vehicleAccountId &&
        current.vehicleUid == s.vehicleUid && current.vehicleToken == s.vehicleToken && current.vin == s.vin
    fun withVehicle(c: Context, s: Session, action: () -> Unit): Boolean {
        if (receiptState(s) != 1) return false
        action(); return true
    }
}
internal object CouiNativeFeed {
    var calls = 0
    suspend fun apply(c: Context, state: CouiState, captured: NativeStore.Session, trips: List<CouiDischargeTrip> = state.dischargeTrips) {
        if (NativeStore.receiptState(captured) == 1 && NativeStore.sameVehicle(c, captured)) calls++
    }
}
internal object PanelStore {
    var value = 1L
    fun revision() = value
    fun warmBatteryDisplay(c: Context) = Unit
    fun get(c: Context, key: String): String? = null
    fun batteryDisplayScale(c: Context, vin: String) = 1
    fun commitConditional(c: Context, text: String, revision: Long) = false
}
internal object BatteryHistory {
    var value = 1L
    fun generation() = value
    fun report(c: Context, vin: String, range: String) = "{\"ok\":true}"
    fun ocvReport(c: Context, vin: String) = "{\"ok\":true,\"samples\":[]}"
}
internal object CouiAccountRetention { fun vehicleKey(c: Context, vin: String): String? = vin }
internal object ShellBridge { fun refreshNativeBatteryDisplay(c: Context) = Unit }
internal fun historyNumber(v: Any?) = (v as? Number)?.toDouble()
internal fun readChargeLedger(c: Context) = ChargeLedger(listOf(ChargeSession("one"), ChargeSession("two")))
internal suspend fun call(id: String, values: Map<String, String>, vin: String?, current: () -> Boolean): Any = Unit
internal const val couiBatteryAlgorithmSource = "true"

private fun latchAwait(latch: CountDownLatch, label: String) = check(latch.await(5, TimeUnit.SECONDS)) { label }
private fun state() = CouiState(CouiAccount("account-a"), CouiVehicle("fixture-vin", "owner-a"),
    listOf(CouiAccount("account-a"), CouiAccount("owner-a")), listOf(CouiVehicle("fixture-vin", "owner-a")))
private val context = Context()
private val ledger = ChargeLedger(listOf(ChargeSession("one"), ChargeSession("two")))
private val events = CopyOnWriteArrayList<String>()
private fun resetEdges() {
    WebView.reset(); ContractJsonProbe.hook = null; NativeStore.snapshotHook = null
    NativeStore.current = NativeStore.Session(); CouiNativeFeed.calls = 0; events.clear()
}
private fun observeJson(blocked: String? = null, entered: CountDownLatch? = null, release: CountDownLatch? = null) {
    ContractJsonProbe.hook = Consumer { phase ->
        check(Thread.currentThread().name != "battery-main") { "$phase JSON ran on Main" }
        events += phase
        if (phase == blocked) { entered!!.countDown(); latchAwait(release!!, "$phase release timed out") }
    }
}
private suspend fun calculate() = calculateBoundary(context, ledger, JSONObject().put("samples", JSONArray()), JSONObject(), 1)
private fun destroyedOnce() {
    check(WebView.created == 1 && WebView.stopped == 1 && WebView.destroyed == 1) { "WebView lifetime: " + WebView.created + "/" + WebView.stopped + "/" + WebView.destroyed }
    check(WebView.threads.all { it == "battery-main" }) { "WebView accessed off Main: " + WebView.threads }
}

private suspend fun CoroutineScope.calculatorChecks() {
    resetEdges(); observeJson()
    val result = calculate()
    check(!result.optBoolean("error") && result.optJSONObject("capacity") == null) { "unknown capacity changed or calculation failed" }
    check(events.toList() == listOf("prepare", "prepare", "source", "decode")) { "Unexpected input/decode phases: $events" }
    check(WebView.evaluations.map { it.first } == listOf("init", "session", "session", "result"))
    destroyedOnce()
    println("PASS JSON prepare/source/decode off Main; sequential per-session IPC; all WebView operations on Main; unknown remains null")

    for (phase in listOf("prepare", "source", "decode")) {
        resetEdges()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        observeJson(phase, entered, release)
        var published = false
        val work = launch(Dispatchers.Default) { calculate(); published = true }
        try {
            latchAwait(entered, "$phase did not enter")
            withTimeout(1_000) { withContext(Dispatchers.Main.immediate) { events += "main-responsive" } }
            work.cancel()
        } finally { release.countDown() }
        work.join()
        check(!published && work.isCancelled) { "$phase cancellation was converted to a result" }
        destroyedOnce()
        if (phase == "prepare") check(WebView.evaluations.none { it.first == "session" })
        if (phase == "source") check(WebView.evaluations.none { it.first == "result" })
    }
    println("PASS cancellation during prepare/source/decode leaves Main responsive, sends no next IPC, destroys once, publishes nothing")

    for (phase in listOf("page", "init", "session", "result")) {
        resetEdges(); observeJson()
        val entered = CountDownLatch(1)
        WebView.hold = phase; WebView.held = { entered.countDown() }
        var published = false
        val work = launch(Dispatchers.Default) { calculate(); published = true }
        latchAwait(entered, "$phase callback did not suspend")
        work.cancelAndJoin()
        withContext(Dispatchers.Main.immediate) { WebView.late?.invoke() }
        check(!published && work.isCancelled) { "Late $phase callback published after cancellation" }
        destroyedOnce()
    }
    resetEdges(); observeJson(); WebView.hold = "result"
    val timed = withTimeoutOrNull(100) { calculate() }
    check(timed == null) { "Calculator swallowed timeout" }; destroyedOnce()
    withContext(Dispatchers.Main.immediate) { WebView.late?.invoke() }
    resetEdges(); observeJson(); WebView.reply = "not-json"
    check(calculate().optBoolean("error")) { "Malformed encoded response must be an error" }; destroyedOnce()
    resetEdges(); observeJson(); WebView.reply = "null"
    check(calculate().optBoolean("error")) { "null WebView response must be an error" }; destroyedOnce()
    println("PASS page/evaluate cancellation and late callbacks, timeout propagation, malformed/null replies and exactly-once Main cleanup")
}

private suspend fun CoroutineScope.storeChecks() {
    for (barrier in listOf("receipt", "owner", "generation", "revision")) {
        resetEdges()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        observeJson("decode", entered, release)
        val work = async(Dispatchers.Default) { CouiBatteryStore.load(context, state(), "24h", force = true) }
        try {
            latchAwait(entered, "$barrier final decode did not enter")
            when (barrier) {
                "receipt" -> NativeStore.current = NativeStore.current.copy(epoch = NativeStore.current.epoch + 2, vehicleEpoch = NativeStore.current.vehicleEpoch + 2)
                "owner" -> NativeStore.current = NativeStore.current.copy(vehicleAccountId = "owner-b", vehicleEpoch = NativeStore.current.vehicleEpoch + 1)
                "generation" -> BatteryHistory.value++
                "revision" -> PanelStore.value++
            }
        } finally { release.countDown() }
        check(work.await().error) { "Stale $barrier result was published" }; destroyedOnce()
        ContractJsonProbe.hook = null
        if (barrier == "receipt" || barrier == "owner") NativeStore.current = NativeStore.Session()
        val created = WebView.created
        check(!CouiBatteryStore.load(context, state(), "24h").error)
        check(WebView.created == created + 1) { "Rejected $barrier result entered cache" }
    }
    resetEdges(); observeJson()
    check(!CouiBatteryStore.load(context, state(), "24h", force = true).error)
    check(!CouiBatteryStore.load(context, state(), "7d").error)
    check(WebView.created == 1) { "Range-only load rebuilt calculator" }
    check(!CouiBatteryStore.load(context, state(), "24h", force = true).error)
    check(WebView.created == 2) { "force stopped invalidating cache" }
    android.os.SystemClock.now += 30_000
    check(!CouiBatteryStore.load(context, state(), "24h").error)
    check(WebView.created == 3) { "30s TTL changed" }
    resetEdges()
    val entered = CountDownLatch(1); val release = CountDownLatch(1)
    observeJson("decode", entered, release)
    var published = false
    val work = launch(Dispatchers.Default) { CouiBatteryStore.load(context, state(), "24h", force = true); published = true }
    try { latchAwait(entered, "load decode did not enter"); work.cancel() } finally { release.countDown() }
    work.join(); check(!published && work.isCancelled); destroyedOnce()
    ContractJsonProbe.hook = null
    check(!CouiBatteryStore.load(context, state(), "24h").error)
    check(WebView.created == 2) { "Cancelled result entered cache" }
    println("PASS load rejects final receipt/owner/clear-generation/panel-revision changes; no stale/cancelled cache; range reuse, force and 30s TTL preserved")
}

private suspend fun CoroutineScope.refreshChecks() {
    fun fresh() = RefreshBoundary(context).also { it.mutableState.value = state() }
    resetEdges()
    val current = fresh()
    NativeStore.snapshotHook = {
        check(Thread.currentThread().name != "battery-main") { "snapshot waited on Main" }
        check(current.mutex.isLocked) { "state and snapshot escaped mutex" }
    }
    withContext(Dispatchers.Main.immediate) { current.refresh() }
    check(CouiNativeFeed.calls == 1 && current.completedRefresh == 1L && current.mutableState.value.updatedAt > 0)

    resetEdges()
    val blocked = fresh(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
    NativeStore.snapshotHook = { check(Thread.currentThread().name != "battery-main"); entered.countDown(); latchAwait(release, "snapshot release timed out") }
    val work = launch(Dispatchers.Main.immediate) { blocked.refresh() }
    try {
        latchAwait(entered, "snapshot did not enter")
        withTimeout(1_000) { withContext(Dispatchers.Main.immediate) { check(blocked.mutex.isLocked) } }
        work.cancel()
    } finally { release.countDown() }
    work.join()
    check(CouiNativeFeed.calls == 0 && blocked.completedRefresh == 0L && blocked.mutableState.value.updatedAt == 0L)

    for (kind in listOf("account-ABA", "vehicle-ABA", "owner")) {
        resetEdges(); val queued = fresh()
        val ioEntered = CountDownLatch(1); val ioRelease = CountDownLatch(1)
        val blocker = launch(Dispatchers.IO) { ioEntered.countDown(); latchAwait(ioRelease, "IO queue release timed out") }
        latchAwait(ioEntered, "IO blocker did not enter")
        val old = async(start = CoroutineStart.UNDISPATCHED) { withContext(Dispatchers.Main.immediate) { queued.refresh() } }
        withContext(Dispatchers.Main.immediate) { Unit }
        try {
            queued.mutex.withLock {
                queued.vehicleEpoch = 3; queued.refreshEpoch = 3
                if (kind == "account-ABA") queued.accountEpoch = 3
                if (kind == "owner") queued.mutableState.value = state().copy(vehicle = CouiVehicle("fixture-vin", "owner-b"))
            }
        } finally { ioRelease.countDown() }
        blocker.join(); old.await()
        check(CouiNativeFeed.calls == 0 && queued.completedRefresh == 0L && queued.mutableState.value.updatedAt == 0L) { "Queued $kind adopted stale result" }
    }
    println("PASS production refresh capture holds mutex on IO, Main responsive while snapshot blocks; cancellation skips feed/updatedAt; queued account/vehicle ABA and owner switch rejected")
}

fun main() = runBlocking {
    val main = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "battery-main") }.asCoroutineDispatcher()
    Dispatchers.setMain(main)
    try {
        withTimeout(45_000) {
            calculatorChecks()
            storeChecks()
            refreshChecks()
        }
        println("COUI battery/refresh threading: synthetic production-boundary checks passed; no device/vehicle acceptance or measured speedup claimed.")
    } finally { ContractJsonProbe.hook = null; NativeStore.snapshotHook = null; main.close() }
}

// WEBVIEW BOUNDARY
package android.webkit

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject

open class WebViewClient { open fun onPageFinished(webView: WebView?, url: String?) = Unit }
class WebSettings {
    var javaScriptEnabled = false; var blockNetworkLoads = false
    var allowFileAccess = true; var allowContentAccess = true; var domStorageEnabled = true
}
class WebView(context: Context) {
    companion object {
        var created = 0; var stopped = 0; var destroyed = 0
        val threads = CopyOnWriteArrayList<String>()
        val evaluations = CopyOnWriteArrayList<Pair<String, String>>()
        @Volatile var hold: String? = null
        @Volatile var held: (() -> Unit)? = null
        @Volatile var late: (() -> Unit)? = null
        var reply: String? = JSONObject.quote("{\"summaries\":{},\"displaySummaries\":{},\"capacity\":null,\"health\":null,\"ocv\":null}")
        fun reset() {
            created = 0; stopped = 0; destroyed = 0; threads.clear(); evaluations.clear()
            hold = null; held = null; late = null
            reply = JSONObject.quote("{\"summaries\":{},\"displaySummaries\":{},\"capacity\":null,\"health\":null,\"ocv\":null}")
        }
        fun mainOnly() { threads += Thread.currentThread().name; check(Thread.currentThread().name == "battery-main") { "WebView operation off Main" } }
    }
    init { mainOnly(); created++ }
    val settings: WebSettings get() { mainOnly(); return webSettings }
    private val webSettings = WebSettings()
    var webViewClient = WebViewClient()
    fun loadDataWithBaseURL(base: String?, html: String, mime: String, encoding: String, history: String?) {
        mainOnly()
        check(webSettings.javaScriptEnabled && webSettings.blockNetworkLoads && !webSettings.allowFileAccess && !webSettings.allowContentAccess && !webSettings.domStorageEnabled)
        val finish = { webViewClient.onPageFinished(this, "about:blank") }
        if (hold == "page") { late = finish; held?.invoke() } else finish()
    }
    fun evaluateJavascript(source: String, callback: (String?) -> Unit) {
        mainOnly()
        val phase = if (source.contains("window.__batterySummaries={}")) "init" else if (source.startsWith("(function(s)")) "session" else "result"
        evaluations += phase to source
        val finish = { callback(if (phase == "result") reply else "true") }
        if (hold == phase) { late = finish; held?.invoke() } else finish()
    }
    fun stopLoading() { mainOnly(); stopped++ }
    fun destroy() { mainOnly(); destroyed++ }
}
// END WEBVIEW BOUNDARY
