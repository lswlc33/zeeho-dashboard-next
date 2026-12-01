package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

// Real Repository + CouiNetworkLog adapter; only Android/journal I/O and transport are synthetic.
private val owner = CouiAccount("log_owner", "synthetic_log_owner_token", "synthetic_log_owner_uid")
private val personal = CouiAccount("log_personal", "synthetic_log_personal_token", "synthetic_log_personal_uid")
private val third = CouiAccount("log_third", "synthetic_log_third_token", "synthetic_log_third_uid")
private val vin = "SYNTHETIC_LOG_VIN"
private val accepted = CouiReply(ok = true, code = "0", http = 200, data = true)
private var assertions = 0
private val failures = ArrayList<String>()
private fun expect(value: Boolean, why: String) { assertions++; if (!value) failures += why }
private fun field(name: String) = CouiRepository::class.java.getDeclaredField(name).apply { isAccessible = true }
private data class Fixture(val repo: CouiRepository, val state: MutableStateFlow<CouiState>, val mutex: Mutex,
    val calls: CopyOnWriteArrayList<CouiApi.Request>)
private fun fixture(root: File, name: String, deadlineMs: Long = 25_000,
    response: suspend (CouiApi.Request) -> CouiReply = { accepted }): Fixture {
    val c = Context(File(root, name))
    val accounts = listOf(personal, owner, third)
    val vehicle = CouiVehicle(vin, "合成车辆", owner.id)
    CouiAccountStorage(c).save(CouiAccountStorage.Snapshot(accounts, personal.id, vin, owner.id, listOf(vehicle),
        proofs = accounts.map { CouiAccountRetention.verified(it, if (it == owner) listOf(vin) else emptyList()) }))
    val calls = CopyOnWriteArrayList<CouiApi.Request>()
    val repo = CouiRepository(c, CouiTransport { request ->
        calls += request
        request.observation?.executing()
        request.observation?.sent()
        try {
            response(request).also {
                request.observation?.headers(it.http)
                request.observation?.complete(it.code, it.ok && !(request.sideEffect && it.data == false), false)
            }
        } catch (cancelled: CancellationException) {
            request.observation?.cancelled(); throw cancelled
        }
    }, refreshDeadlineMs = deadlineMs)
    field("initialized").setBoolean(repo, true)
    @Suppress("UNCHECKED_CAST")
    val state = field("mutableState").get(repo) as MutableStateFlow<CouiState>
    state.value = CouiState(accounts = accounts, currentAccountId = personal.id, vehicles = listOf(vehicle),
        selectedVin = vin, selectedVehicleAccountId = owner.id)
    return Fixture(repo, state, field("mutex").get(repo) as Mutex, calls)
}
private fun last(id: String) = AppLog.network.last { it.api == id }
private fun vehicleList(request: CouiApi.Request): CouiReply = CouiReply(ok = true, code = "0", http = 200,
    data = JSONArray().also { rows -> if (request.token == owner.token)
        rows.put(JSONObject().put("vinNo", vin).put("vehicleName", "合成车辆")) })
private fun expectPreserved(log: AppLog.NetworkRequest, label: String) {
    expect(log.events.contains("http:200") && log.events.contains("complete:0:true:false"), "$label preserves HTTP/business facts")
    expect(log.disposition == "discarded" && !log.events.contains("adopted"), "$label is discarded without early adoption")
    expect(log.events.count { it == "discarded" } == 1, "$label receives exactly one disposition")
}
private suspend fun hydrate(f: Fixture): Job = f.mutex.withLock {
    // Isolate optional-name hydration from the independent whole-page refresh.
    field("activeRefresh").set(f.repo, 1L)
    val frame = CouiRepository::class.java.getDeclaredMethod("captureLocked").apply { isAccessible = true }.invoke(f.repo)
    val verifiedClass = CouiRepository::class.java.declaredClasses.single { it.simpleName == "Verified" }
    val verified = verifiedClass.declaredConstructors.single { it.parameterCount == 5 }.apply { isAccessible = true }
        .newInstance(owner.token, owner.userid, JSONArray(), "", null)
    val seedClass = CouiRepository::class.java.declaredClasses.single { it.simpleName == "AuthRefresh" }
    val seed = seedClass.declaredConstructors.single { it.parameterCount == 3 }.apply { isAccessible = true }
        .newInstance(frame, owner, verified)
    CouiRepository::class.java.getDeclaredMethod("scheduleAuthHydrationLocked", seedClass)
        .apply { isAccessible = true }.invoke(f.repo, seed)
    field("authHydration").get(f.repo) as Job
}
private suspend fun awaitReturnedList(f: Fixture) {
    withTimeout(5_000) {
        while (true) {
            val returned = AppLog.network.any { it.api == "vehicle_list" && it.scope.accountId == personal.id &&
                it.events.contains("complete:0:true:false") }
            val pending = f.mutex.withLock { (field("requests").get(f.repo) as Map<*, *>).size }
            if (returned && pending == 1) return@withTimeout
            yield()
        }
    }
}

fun main(args: Array<String>) = runBlocking {
    val root = File(args.single())
    withTimeout(15_000) {
        AppLog.network.clear()
        val f = fixture(root, "firmware") { CouiReply(ok = true, code = "0", http = 200, data = false) }
        val reply = f.repo.call("ota_check_version")
        val log = last("ota_check_version")
        expect(reply.ok && reply.data == false, "current firmware is a successful read with no update")
        expect(f.calls.size == 1, "check firmware dispatches exactly once")
        expect(!f.calls.single().sideEffect, "firmware check never becomes a write")
        expect(log.scope.accountId == owner.id, "vehicle owner captured independently from personal account")
        expect(log.events.contains("http:200") && log.events.contains("complete:0:true:false"), "transport and business facts retained")
        expect(log.disposition == "adopted", "matching firmware result accepted")
        f.repo.call("msg_unread")
        expect(last("msg_unread").scope.accountId == personal.id, "personal endpoint uses personal credentials")
        val count = AppLog.network.size
        val blocked = f.repo.call("set_charge_power", body = JSONObject())
        expect(!blocked.ok && AppLog.network.size == count, "unsent preflight does not create fake HTTP lifecycle")
    }
    withTimeout(15_000) {
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val f = fixture(root, "late-account") { started.complete(Unit); release.await(); accepted }
        val task = async { f.repo.call("ota_check_version") }
        started.await()
        f.mutex.withLock {
            val next = f.state.value.copy(currentAccountId = third.id, accountEpoch = 1)
            field("accountEpoch").setLong(f.repo, 1); f.state.value = next
        }
        release.complete(Unit)
        val reply = task.await(); val log = last("ota_check_version")
        expect(reply.code == "STALE", "late account response is not published")
        expect(log.events.contains("complete:0:true:false"), "late response keeps its actual successful transport fact")
        expect(log.disposition == "discarded" && !log.events.contains("adopted"), "late success clearly marked discarded")
        expect(log.scope.accountId == owner.id && f.calls.size == 1, "old captured scope retained and no resend")
    }
    withTimeout(15_000) {
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var current = true
        val f = fixture(root, "page-left") { started.complete(Unit); release.await(); accepted }
        val task = async { f.repo.call("ota_check_version", isCurrent = { current }) }
        started.await(); current = false; release.complete(Unit)
        expect(task.await().code == "STALE", "caller generation revoked during response")
        expect(last("ota_check_version").disposition == "discarded", "page-revoked result discarded")
    }
    withTimeout(15_000) {
        val started = CompletableDeferred<Unit>()
        val f = fixture(root, "cancelled") { started.complete(Unit); awaitCancellation() }
        val task = launch { f.repo.call("ota_check_version") }
        started.await(); task.cancelAndJoin()
        val log = last("ota_check_version")
        expect(log.events.contains("cancelled") && log.disposition == "discarded", "cancelled request has explicit cancellation and discard")
        expect(!log.events.contains("adopted"), "cancelled request cannot be reported accepted")
    }
    withTimeout(15_000) {
        val f = fixture(root, "business-false") { CouiReply(ok = true, code = "0", http = 200, data = false) }
        val reply = f.repo.call("post_delete", mapOf("postId" to "synthetic_post"))
        expect(!reply.ok && f.calls.single().sideEffect, "business false write is classified as rejected by existing policy")
        val log = last("post_delete")
        expect(log.events.contains("complete:0:false:false") && log.disposition == "adopted", "business rejection visible independently of response adoption")
    }
    withTimeout(15_000) {
        val start = AppLog.network.size
        val f = fixture(root, "aggregate-lists") { request ->
            if (request.endpoint.id == "vehicle_list") {
                val vehicles = JSONArray()
                if (request.token == owner.token) vehicles.put(JSONObject().put("vinNo", vin).put("vehicleName", "合成车辆"))
                CouiReply(ok = true, code = "0", http = 200, data = vehicles)
            } else accepted
        }
        f.repo.refresh()
        val lists = AppLog.network.drop(start).filter { it.api == "vehicle_list" }
        expect(lists.any { it.scope.accountId == third.id }, "nonselected aggregate account keeps its own log scope")
        expect(lists.all { it.disposition != "pending" }, "completed list replies have explicit adoption or discard")
    }
    for (end in listOf("cancel", "timeout", "exception")) withTimeout(15_000) {
        val start = AppLog.network.size
        val waiting = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val f = fixture(root, "partial-list-$end", deadlineMs = if (end == "timeout") 300 else 25_000) { request ->
            if (request.endpoint.id == "vehicle_list" && request.token == owner.token) {
                waiting.complete(Unit)
                if (end == "exception") { release.await(); error("synthetic transport failure") }
                else awaitCancellation()
            }
            vehicleList(request)
        }
        val job = launch { f.repo.refreshVehicleLists() }
        waiting.await(); awaitReturnedList(f)
        when (end) {
            "cancel" -> job.cancelAndJoin()
            "exception" -> { release.complete(Unit); job.join() }
            else -> job.join()
        }
        val returned = AppLog.network.drop(start).filter { it.api == "vehicle_list" &&
            it.events.contains("complete:0:true:false") }
        expect(returned.isNotEmpty(), "partial list $end fixture completed at least one HTTP request")
        returned.forEach { expectPreserved(it, "partial list $end") }
    }
    withTimeout(15_000) {
        val start = AppLog.network.size
        val f = fixture(root, "list-save-failed") { vehicleList(it) }
        val before = f.state.value.vehicles
        val blocked = File(root, "list-save-failed/files/coui_accounts_v1.json.new")
        check(blocked.mkdirs())
        try { f.repo.refreshVehicleLists() } finally { check(blocked.delete()) }
        val logs = AppLog.network.drop(start).filter { it.api == "vehicle_list" }
        expect(logs.size == 3, "save-failed list round receives every synthetic account reply")
        logs.forEach { expectPreserved(it, "list storage failure") }
        expect(f.state.value.vehicles == before, "list storage failure does not publish new vehicle state")
    }
    withTimeout(15_000) {
        lateinit var f: Fixture
        val locked = CompletableDeferred<Unit>()
        val data = object : JSONObject() {
            override fun opt(key: String): Any? {
                if (key == "nickName" && !locked.isCompleted) {
                    check(f.mutex.tryLock())
                    locked.complete(Unit)
                }
                return super.opt(key)
            }
        }.put("nickName", "Synthetic owner")
        f = fixture(root, "name-wait-cancel") { accepted.copy(data = data) }
        val job = hydrate(f)
        locked.await()
        try { job.cancel() } finally { f.mutex.unlock() }
        job.join()
        expectPreserved(last("user_info"), "name cancelled while awaiting adoption lock")
    }
    withTimeout(15_000) {
        val f = fixture(root, "name-save-failed") { accepted.copy(data = JSONObject().put("nickName", "Synthetic owner")) }
        val blocked = File(root, "name-save-failed/files/coui_accounts_v1.json.new")
        check(blocked.mkdirs())
        try { hydrate(f).join() } finally { check(blocked.delete()) }
        expectPreserved(last("user_info"), "name storage failure")
        expect(f.state.value.accounts.single { it.id == owner.id }.confirmedName.isEmpty(),
            "name storage failure does not publish a confirmed name")
    }
    withTimeout(15_000) {
        val data = object : JSONObject() {
            override fun opt(key: String): Any? { if (key == "nickName") error("synthetic parse failure"); return super.opt(key) }
        }
        val f = fixture(root, "name-parse-failed") { accepted.copy(data = data) }
        hydrate(f).join()
        expectPreserved(last("user_info"), "name parsing failure")
    }
    withTimeout(15_000) {
        val f = fixture(root, "name-commit-success") { accepted.copy(data = JSONObject().put("nickName", "Synthetic owner")) }
        hydrate(f).join()
        val log = last("user_info")
        expect(log.disposition == "adopted" && log.events.count { it == "adopted" } == 1 && !log.events.contains("discarded"),
            "successful persisted name is adopted exactly once")
        expect(CouiAccountStorage(Context(File(root, "name-commit-success"))).load().accounts.single { it.id == owner.id }.confirmedName == "Synthetic owner",
            "name adoption follows actual persisted state")
    }
    withTimeout(15_000) {
        val name = "Synthetic committed owner"
        val f = fixture(root, "name-commit-cancel") { accepted.copy(data = JSONObject().put("nickName", name)) }
        AppLog.onAdopted = { log -> if (log.api == "user_info") {
            val saved = CouiAccountStorage(Context(File(root, "name-commit-cancel"))).load()
            expect(saved.accounts.single { it.id == owner.id }.confirmedName == name,
                "name is already durable at the exact adoption callback")
            expect(f.state.value.accounts.single { it.id == owner.id }.confirmedName == name,
                "name is already published at the exact adoption callback")
            (field("authHydration").get(f.repo) as Job).cancel()
        } }
        try { hydrate(f).join() } finally { AppLog.onAdopted = null }
        val log = last("user_info")
        expect(log.disposition == "adopted" && log.events.count { it == "adopted" } == 1 && !log.events.contains("discarded"),
            "prompt cancellation after committed name never discards committed evidence")
    }
    withTimeout(15_000) {
        val start = AppLog.network.size
        val f = fixture(root, "list-commit-cancel") { vehicleList(it) }
        val job = launch(start = CoroutineStart.LAZY) { f.repo.refreshVehicleLists() }
        var cancelled = false
        AppLog.onAdopted = { log -> if (log.api == "vehicle_list" && !cancelled) {
            val saved = CouiAccountStorage(Context(File(root, "list-commit-cancel"))).load()
            expect(saved.vehicles?.map { Triple(it.vin, it.name, it.ownerAccountId) } ==
                f.state.value.vehicles.map { Triple(it.vin, it.name, it.ownerAccountId) },
                "list is durable and published at the exact first adoption callback")
            cancelled = true
            job.cancel()
        } }
        try { job.start(); job.join() } finally { AppLog.onAdopted = null }
        val logs = AppLog.network.drop(start).filter { it.api == "vehicle_list" }
        expect(cancelled && logs.size == 3, "list cancellation is injected at the actual commit boundary")
        expect(logs.all { it.disposition == "adopted" && it.events.count { event -> event == "adopted" } == 1 && !it.events.contains("discarded") },
            "prompt cancellation after committed list keeps all committed observations adopted exactly once")
    }
    withTimeout(15_000) {
        val allowed=java.util.concurrent.atomic.AtomicBoolean(true)
        val f=fixture(root,"sound-write-guard") { request ->
            expect(request.isCurrent?.invoke()==true,"101 carries live approval into transport")
            allowed.set(false)
            expect(request.isCurrent?.invoke()==false,"101 predicate observes invalidation at transport boundary")
            accepted
        }
        val parameter=JSONObject().put("soundType",3).put("nr","11").toString()
        f.repo.saveSetting("101",parameter) { allowed.get() }
        expect(f.calls.size==1,"valid sound binding reaches transport exactly once")
        expect(f.calls.single().body?.optString("commond")=="101","sound binding retains command101")
        val count=f.calls.size
        f.repo.saveSetting("101",parameter) { false }
        expect(f.calls.size==count,"invalid approval blocks101 before dispatch")
        for (bad in listOf("0","1", "{\"soundType\":0,\"nr\":\"9\"}",
            "{\"soundType\":1,\"nr\":\"0\"}", "{\"soundType\":1,\"nr\":9}")) {
            expect(!f.repo.saveSetting("101",bad).ok,"invalid101 JSON rejected: $bad")
        }
        expect(f.calls.size==count,"invalid101 values never reach transport")
    }
    check(failures.isEmpty()) { failures.joinToString("\n") }
    println("PASS Repository network attribution/adoption: $assertions assertions (synthetic boundary only)")
}
