package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

// 全部身份、凭据、VIN 均为合成值；只调用注入的离线 Transport。
private val alpha = CouiAccount("list_alpha", "synthetic_list_alpha", "synthetic_uid_alpha")
private val beta = CouiAccount("list_beta", "synthetic_list_beta", "synthetic_uid_beta")
private val carA = CouiVehicle("SYNTHETIC_LIST_A", "A", alpha.id)
private val carB = CouiVehicle("SYNTHETIC_LIST_B", "B", beta.id)
private val ok = CouiReply(ok = true, data = JSONObject())
private val expired = CouiReply(code = "401", http = 401, auth = true)
private fun vehicles(vararg cars: CouiVehicle) = CouiReply(ok = true, data = JSONArray().also { rows ->
    cars.forEach { rows.put(JSONObject(it.raw.toString()).put("vinNo", it.vin).put("vehicleName", it.name)) }
})
private class Fixture(root: File, name: String, accounts: List<CouiAccount> = listOf(alpha, beta),
    cars: List<CouiVehicle> = listOf(carA, carB), deadline: Long = 2_000,
    reply: suspend (CouiApi.Request) -> CouiReply = { request ->
        if (request.endpoint.id == "vehicle_list") vehicles(*cars.filter { car ->
            accounts.first { it.id == car.ownerAccountId }.token == request.token
        }.toTypedArray()) else ok
    }) {
    val calls = CopyOnWriteArrayList<CouiApi.Request>()
    val context = Context(File(root, name))
    val repo = CouiRepository(context, CouiTransport { request -> calls += request; reply(request) }, deadline)
    init {
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
        @Suppress("UNCHECKED_CAST")
        val flow = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
            .get(repo) as MutableStateFlow<CouiState>
        flow.value = CouiState(accounts = accounts, currentAccountId = accounts.first().id,
            vehicles = cars, selectedVin = cars.firstOrNull()?.vin.orEmpty())
    }
}
private var passed = 0
private suspend fun scenario(name: String, test: suspend CoroutineScope.() -> Unit) {
    withTimeout(10_000, test); passed++; println("PASS $name")
}
fun main(args: Array<String>) = runBlocking {
    val root = File(args.single()).apply { mkdirs() }
    scenario("每次重开等待在途列表后再请求，且只有原有一次全量车况") {
        val first = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val lists = AtomicInteger()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val f = Fixture(root, "reopen", accounts = listOf(alpha), cars = listOf(carA)) { request ->
            if (request.endpoint.id != "vehicle_list") ok else {
                maximum.updateAndGet { maxOf(it, active.incrementAndGet()) }
                try {
                    val index = lists.incrementAndGet()
                    if (index == 1) { first.complete(Unit); release.await() }
                    vehicles(carA.copy(name = "round-$index"))
                } finally { active.decrementAndGet() }
            }
        }
        val full = async { f.repo.refresh() }
        first.await()
        val open = async(start = CoroutineStart.UNDISPATCHED) { f.repo.refreshVehicleLists() }
        val reopen = async(start = CoroutineStart.UNDISPATCHED) { f.repo.refreshVehicleLists() }
        check(lists.get() == 1 && f.repo.state.value.vehicleListRefreshing)
        release.complete(Unit)
        awaitAll(full, open, reopen)
        check(lists.get() == 3 && maximum.get() == 1)
        check(f.repo.state.value.vehicle?.name == "round-3")
        check(f.calls.count { it.endpoint.id == "msg_unread" } == 1)
        check(!f.repo.state.value.busy && !f.repo.state.value.vehicleListRefreshing)
    }
    scenario("空缓存可独立重试，失败不伪造车辆，成功填入列表且不请求车况") {
        var available = false
        val f = Fixture(root, "empty", accounts = listOf(alpha), cars = emptyList()) {
            if (!available) CouiReply(code = "NETWORK") else vehicles(carA)
        }
        f.repo.refreshVehicleLists()
        check(f.repo.state.value.vehicles.isEmpty() && f.repo.state.value.selectedVin.isEmpty())
        check(f.repo.state.value.failedAccountIds.isEmpty())
        available = true
        f.repo.refreshVehicleLists()
        check(f.repo.state.value.vehicles.single().vin == carA.vin)
        check(f.repo.state.value.selectedVin == carA.vin && f.repo.state.value.error.isEmpty())
        check(f.calls.size == 2 && f.calls.all { it.endpoint.id == "vehicle_list" })
    }
    scenario("逐账号 token 失效保留缓存台数，恢复后列表与授权均恢复") {
        var invalid = true
        val f = Fixture(root, "expired") { request ->
            if (request.endpoint.id != "vehicle_list") ok
            else if (request.token == alpha.token) { if (invalid) expired else vehicles(carA) }
            else vehicles(carB)
        }
        f.repo.refreshVehicleLists()
        check(f.repo.state.value.failedAccountIds == setOf(alpha.id))
        check(f.repo.state.value.vehicles.count { it.ownerAccountId == alpha.id } == 1)
        check(f.repo.state.value.vehicles.count { it.ownerAccountId == beta.id } == 1)
        check(f.repo.state.value.selectedVin == carA.vin)
        check(f.repo.call("vehicle_set_info").code == "AUTH_REQUIRED")
        invalid = false
        f.repo.refreshVehicleLists()
        check(f.repo.state.value.failedAccountIds.isEmpty() && f.repo.state.value.error.isEmpty())
        check(f.repo.call("vehicle_set_info").ok)
    }
    scenario("网络失败保留旧列表、选择及台数，不误报 token 失效并暂停写入") {
        val f = Fixture(root, "offline") { CouiReply(code = "NETWORK") }
        f.repo.refreshVehicleLists()
        check(f.repo.state.value.vehicles.map { it.vin }.toSet() == setOf(carA.vin, carB.vin))
        check(f.repo.state.value.selectedVin == carA.vin && f.repo.state.value.failedAccountIds.isEmpty())
        check(f.repo.control("horn").code == "ROUTE_UNAVAILABLE")
        check(f.calls.all { it.endpoint.id == "vehicle_list" })
    }
    scenario("较新成功回执拒绝迟到列表 401，较新请求可恢复失效展示") {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val f = Fixture(root, "old-auth", accounts = listOf(alpha), cars = listOf(carA)) { request ->
            if (request.endpoint.id == "vehicle_list") { entered.complete(Unit); finish.await(); expired } else ok
        }
        val old = async { f.repo.refreshVehicleLists() }
        entered.await()
        check(f.repo.call("msg_unread").ok)
        finish.complete(Unit); old.await()
        check(f.repo.state.value.failedAccountIds.isEmpty() && f.repo.state.value.vehicles.single().vin == carA.vin)

        val early = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Unit>()
        val invalidation = CompletableDeferred<Unit>()
        val recovery = CompletableDeferred<Unit>()
        val g = Fixture(root, "new-success", accounts = listOf(alpha), cars = listOf(carA)) { request ->
            when (request.endpoint.id) {
                "msg_unread" -> { early.complete(Unit); invalidation.await(); expired }
                "integral_total" -> { late.complete(Unit); recovery.await(); ok }
                else -> vehicles(carA)
            }
        }
        val invalid = async { g.repo.call("msg_unread") }; early.await()
        val restored = async { g.repo.call("integral_total") }; late.await()
        invalidation.complete(Unit); check(invalid.await().auth)
        check(g.repo.state.value.failedAccountIds == setOf(alpha.id))
        recovery.complete(Unit); check(restored.await().ok)
        check(g.repo.state.value.failedAccountIds.isEmpty())
    }
    scenario("换账号丢弃迟到列表，排队刷新使用当前账号代次") {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val f = Fixture(root, "identity") { request ->
            if (request.endpoint.id != "vehicle_list") ok
            else if (requests.incrementAndGet() <= 2) withContext(NonCancellable) {
                entered.complete(Unit); release.await(); vehicles(carA.copy(vin = "SYNTHETIC_STALE"))
            } else if (request.token == alpha.token) vehicles(carA) else vehicles(carB)
        }
        val old = async { f.repo.refreshVehicleLists() }; entered.await()
        val switched = async { f.repo.selectAccount(beta.id) }
        while (f.repo.state.value.currentAccountId != beta.id) yield()
        release.complete(Unit); awaitAll(old, switched)
        check(f.repo.state.value.currentAccountId == beta.id)
        check(f.repo.state.value.vehicles.none { it.vin == "SYNTHETIC_STALE" })
        check(f.repo.state.value.failedAccountIds.isEmpty() && !f.repo.state.value.vehicleListRefreshing)
    }
    scenario("超时与关闭取消均释放列表状态，并允许再次重试") {
        var hang = true
        val entered = CompletableDeferred<Unit>()
        val f = Fixture(root, "timeout", accounts = listOf(alpha), cars = listOf(carA), deadline = 80) {
            if (hang) { entered.complete(Unit); awaitCancellation() } else vehicles(carA)
        }
        f.repo.refreshVehicleLists()
        check(!f.repo.state.value.vehicleListRefreshing && f.repo.state.value.vehicles.single().vin == carA.vin)
        check(f.repo.state.value.error.contains("超时"))
        val opening = launch(start = CoroutineStart.UNDISPATCHED) { f.repo.refreshVehicleLists() }
        entered.await(); yield(); opening.cancelAndJoin()
        check(!f.repo.state.value.vehicleListRefreshing)
        hang = false; f.repo.refreshVehicleLists()
        check(f.repo.state.value.error.isEmpty())
    }
    scenario("同 VIN 的账号计数独立，只有聚合切车去重且保留共享专属 VIN") {
        val sharedX = carA.copy(ownerAccountId = beta.id, name = "Shared X", raw = JSONObject().put("sharedFlag", "1"))
        val sharedY = carB.copy(raw = JSONObject().put("sharedFlag", true))
        val f = Fixture(root, "memberships", cars = listOf(carA, sharedX, sharedY))
        repeat(2) { f.repo.refreshVehicleLists() }
        val state = f.repo.state.value
        check(state.vehicles.count { it.ownerAccountId == alpha.id } == 1)
        check(state.vehicles.count { it.ownerAccountId == beta.id } == 2)
        val separate = state.copy(currentAccountId = beta.id).vehiclePickerVehicles(aggregate = false)
        check(separate.size == 2 && separate.all { it.ownerAccountId == beta.id && it.isSharedVehicle() })
        val aggregate = state.vehiclePickerVehicles(aggregate = true)
        check(aggregate.map { it.vin } == listOf(carA.vin, carB.vin))
        check(aggregate.first().ownerAccountId == alpha.id && aggregate.last().ownerAccountId == beta.id)
        check(state.vehicles.size == 3)
        val native = NativeStore.session(f.context)
        check(native.getJSONArray("vehicles").length() == 2)
        check(native.getJSONArray("vehicles").getJSONObject(0).getString("accountId") == alpha.id)
    }
    scenario("所有账号均为共享车时只聚合重复 VIN，保留各账号全部关联") {
        val first = carA.copy(raw = JSONObject().put("sharedFlag", "true"))
        val second = first.copy(ownerAccountId = beta.id)
        val only = carB.copy(raw = JSONObject().put("shared", true))
        val f = Fixture(root, "shared-only", cars = listOf(first, second, only))
        f.repo.refreshVehicleLists()
        val state = f.repo.state.value
        check(state.vehicles.size == 3 && state.vehicles.all { it.isSharedVehicle() })
        check(state.copy(currentAccountId = beta.id).vehiclePickerVehicles(false).size == 2)
        val aggregate = state.vehiclePickerVehicles(true)
        check(aggregate.size == 2 && aggregate.first().ownerAccountId == alpha.id)
    }
    scenario("同 VIN 切换关联账号会更新车辆代次、接口凭据和原生路由") {
        val shared = carA.copy(ownerAccountId = beta.id, raw = JSONObject().put("sharedFlag", 1))
        val f = Fixture(root, "same-vin-selection", cars = listOf(carA, shared))
        f.repo.refreshVehicleLists()
        val before = f.repo.state.value.vehicleEpoch
        f.repo.selectAccount(beta.id, followVehicle = true)
        check(f.repo.state.value.vehicle?.ownerAccountId == beta.id && f.repo.state.value.vehicle!!.isSharedVehicle())
        check(f.repo.state.value.vehicleEpoch > before)
        f.calls.clear()
        check(f.repo.call("vehicle_home").ok)
        check(f.calls.single().token == beta.token)
        val native = NativeStore.session(f.context)
        check(native.getString("vehicleAccountId") == beta.id && native.getString("vehicleToken") == beta.token)
        check(native.getJSONArray("vehicles").getJSONObject(0).getString("accountId") == beta.id)
        val selected = f.repo.state.value.vehicleEpoch
        f.repo.selectVehicle(carA.vin, alpha.id)
        check(f.repo.state.value.currentAccountId == beta.id && f.repo.state.value.vehicle?.ownerAccountId == alpha.id)
        check(f.repo.state.value.vehicleEpoch > selected)
        f.calls.clear()
        check(f.repo.call("vehicle_home").ok && f.calls.single().token == alpha.token)
        check(runCatching { f.repo.selectVehicle(carA.vin, "synthetic_absent") }.isFailure)
    }
    scenario("聚合切换当前账号保持已选车辆关联，失效后不借同 VIN 其他凭据兜底") {
        var invalid = false
        val shared = carA.copy(ownerAccountId = beta.id, raw = JSONObject().put("sharedFlag", "1"))
        val f = Fixture(root, "no-credential-fallback", cars = listOf(carA, shared)) { request ->
            if (request.endpoint.id != "vehicle_list") ok
            else if (request.token == alpha.token) { if (invalid) expired else vehicles(carA) }
            else vehicles(shared)
        }
        f.repo.refreshVehicleLists()
        f.repo.selectVehicle(carA.vin, alpha.id)
        f.repo.selectAccount(beta.id, followVehicle = false)
        check(f.repo.state.value.vehicle?.ownerAccountId == alpha.id)
        invalid = true
        f.repo.refreshVehicleLists()
        f.calls.clear()
        check(f.repo.call("vehicle_set_info").code == "AUTH_REQUIRED" && f.calls.isEmpty())
        check(NativeStore.session(f.context).getJSONArray("vehicles").length() == 0)
        check(f.repo.state.value.vehicles.size == 2)
    }
    scenario("同 VIN 更换关联后丢弃旧接口响应，即使旧账号仍在列表里") {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var delayRead = false
        val shared = carA.copy(ownerAccountId = beta.id, raw = JSONObject().put("sharedFlag", 1))
        val f = Fixture(root, "same-vin-stale", cars = listOf(carA, shared)) { request ->
            when {
                request.endpoint.id == "vehicle_list" -> if (request.token == alpha.token) vehicles(carA) else vehicles(shared)
                delayRead && request.endpoint.id == "vehicle_home" && request.token == alpha.token -> withContext(NonCancellable) {
                    entered.complete(Unit); release.await(); CouiReply(ok = true, data = JSONObject().put("stale", true))
                }
                else -> ok
            }
        }
        f.repo.refreshVehicleLists()
        delayRead = true
        val old = async { f.repo.call("vehicle_home") }
        entered.await()
        f.repo.selectVehicle(carA.vin, beta.id)
        release.complete(Unit)
        check(old.await().code == "STALE")
        check(!f.repo.state.value.obj("vehicle_home").optBoolean("stale", false))
        check(f.repo.state.value.vehicle?.ownerAccountId == beta.id)
    }
    scenario("完整账号关联与所选账号落盘，离线重启和删号后不丢同车其他关联") {
        val shared = carA.copy(ownerAccountId = beta.id, raw = JSONObject().put("sharedFlag", 1))
        val f = Fixture(root, "persist-memberships", cars = listOf(carA, shared, carB))
        f.repo.refreshVehicleLists()
        f.repo.selectVehicle(carA.vin, beta.id)
        val saved = CouiAccountStorage(f.context).load()
        check(saved.vehicles?.size == 3 && saved.selectedVehicleAccountId == beta.id)
        val offline = CouiRepository(f.context, CouiTransport { CouiReply(code = "NETWORK") })
        offline.initialize()
        check(offline.state.value.vehicles.size == 3 && offline.state.value.vehicle?.ownerAccountId == beta.id)
        check(offline.state.value.vehiclePickerVehicles(false).size == 1)
        offline.removeAccount(alpha.id)
        check(offline.state.value.vehicles.size == 2 && offline.state.value.vehicle?.ownerAccountId == beta.id)
        check(CouiAccountStorage(f.context).load().vehicles?.size == 2)
        val legacy = Fixture(root, "legacy-cache", accounts = listOf(alpha), cars = emptyList())
        val storage = CouiAccountStorage(legacy.context)
        storage.save(CouiAccountStorage.Snapshot(listOf(alpha), alpha.id, ""))
        check(storage.load().vehicles == null && storage.load().selectedVehicleAccountId.isEmpty())
        storage.save(CouiAccountStorage.Snapshot(listOf(alpha), alpha.id, "", vehicles = emptyList()))
        check(storage.load().vehicles?.isEmpty() == true)
        val file = File(legacy.context.filesDir, "coui_accounts_v1.json")
        val valid = file.readText()
        for (malformed in listOf<Any>("invalid", JSONArray().put("invalid"))) {
            file.writeText(JSONObject(valid).put("vehicleMemberships", malformed).toString())
            check(runCatching { storage.load() }.isFailure)
        }
        file.writeText(valid)
        offline.removeAccount(beta.id)
        check(offline.state.value.accounts.isEmpty() && offline.state.value.vehicles.isEmpty())
        check(offline.state.value.selectedVehicleAccountId.isEmpty())
        check(CouiAccountStorage(f.context).load().selectedVehicleAccountId.isEmpty())
    }
    scenario("共享关联移除后明确记录新的选车账号，关联恢复时不自动切回") {
        var sharedPresent = true
        val shared = carA.copy(ownerAccountId = beta.id, raw = JSONObject().put("sharedFlag", 1))
        val f = Fixture(root, "selection-removed", cars = listOf(carA, shared)) { request ->
            if (request.endpoint.id != "vehicle_list") ok
            else if (request.token == alpha.token) vehicles(carA)
            else if (sharedPresent) vehicles(shared) else vehicles()
        }
        f.repo.refreshVehicleLists()
        f.repo.selectVehicle(carA.vin, beta.id)
        sharedPresent = false
        f.repo.refreshVehicleLists()
        check(f.repo.state.value.selectedVehicleAccountId == alpha.id)
        sharedPresent = true
        f.repo.refreshVehicleLists()
        check(f.repo.state.value.vehicle?.ownerAccountId == alpha.id)
        f.repo.removeAccount(alpha.id)
        check(f.repo.state.value.vehicle?.ownerAccountId == beta.id)
        check(f.repo.state.value.selectedVehicleAccountId == beta.id)
    }
    scenario("添加、删除再添加和备份导入都保留每账号共享关联") {
        val shared = carA.copy(ownerAccountId = beta.id, raw = JSONObject().put("sharedFlag", 1))
        val f = Fixture(root, "re-add-shared", accounts = listOf(alpha), cars = listOf(carA)) { request ->
            when (request.endpoint.id) {
                "account_uid_like" -> CouiReply(ok = true, data = JSONObject().put("ps0004_01_004_VO", JSONObject().put("id", beta.userid)))
                "vehicle_list" -> if (request.token == alpha.token) vehicles(carA) else vehicles(shared, carB)
                else -> ok
            }
        }
        f.repo.addToken(beta.token)
        val addedId = f.repo.state.value.accounts.first { it.userid == beta.userid }.id
        check(f.repo.state.value.vehicles.count { it.ownerAccountId == addedId } == 2)
        f.repo.removeAccount(addedId)
        check(f.repo.state.value.vehicles.single().ownerAccountId == alpha.id)
        f.repo.addToken(beta.token)
        val restoredId = f.repo.state.value.accounts.first { it.userid == beta.userid }.id
        check(f.repo.state.value.vehicles.count { it.ownerAccountId == restoredId } == 2)
        f.repo.importAccounts(JSONArray().put(JSONObject().put("token", beta.token).put("userid", beta.userid)).toString())
        check(f.repo.state.value.vehicles.size == 3)
        check(f.repo.state.value.vehicles.count { it.ownerAccountId == restoredId } == 2)
    }
    println("Vehicle list production contract: $passed scenarios passed (synthetic offline fixtures only)")
}
