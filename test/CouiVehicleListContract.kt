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
    cars.forEach { rows.put(JSONObject().put("vinNo", it.vin).put("vehicleName", it.name)) }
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
    println("Vehicle list production contract: $passed scenarios passed (synthetic offline fixtures only)")
}
