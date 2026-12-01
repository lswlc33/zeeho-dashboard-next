package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject

// 全部账号、车辆和响应均为合成值；执行生产 Repository，不访问网络或真实车辆。
private val viewer = CouiAccount("refresh-viewer", "synthetic-viewer-token", "synthetic-viewer-uid")
private val owner = CouiAccount("refresh-owner", "synthetic-owner-token", "synthetic-owner-uid")
private val carA = CouiVehicle("SYNTHETIC_REFRESH_A", "合成车辆甲", owner.id)
private val carB = CouiVehicle("SYNTHETIC_REFRESH_B", "合成车辆乙", viewer.id)
private var checks = 0
private var scenarios = 0
private fun expect(value: Boolean, reason: String) { checks++; check(value) { "REFRESH_ASSERT: $reason" } }
@Suppress("UNCHECKED_CAST")
private fun mutable(repo: CouiRepository) = CouiRepository::class.java.getDeclaredField("mutableState")
    .apply { isAccessible = true }.get(repo) as MutableStateFlow<CouiState>
private class Transport : CouiTransport {
    val calls = CopyOnWriteArrayList<CouiApi.Request>()
    var hook: (suspend (CouiApi.Request) -> CouiReply?)? = null
    override suspend fun execute(request: CouiApi.Request): CouiReply {
        calls += request
        hook?.invoke(request)?.let { return it }
        val now = System.currentTimeMillis()
        val account = when (request.token) {
            viewer.token -> viewer
            owner.token -> owner
            else -> return CouiReply(ok = false, auth = true, code = "SYNTHETIC_UNKNOWN_TOKEN")
        }
        val data: Any = when (request.endpoint.id) {
            "vehicle_list" -> JSONArray().put(JSONObject().put("vinNo", if (account.id == owner.id) carA.vin else carB.vin)
                .put("vehicleName", "合成车辆"))
            // 与生产验证协议一致：身份来自该 token 的只读回执，不预置 proof。
            "account_uid_like", "account_uid_favorite", "account_uid_activity" ->
                JSONObject().put("ps0004_01_004_VO", JSONObject().put("id", account.userid))
            "vehicle_set_items" -> JSONArray()
            "user_info" -> {
                expect(request.path == "/v1.0/mine/cfmotoservermine/setting/other/${account.userid}", "档案路径匹配该 token 的 UID")
                expect(request.query.isEmpty(), "档案 UID 只进入路径")
                JSONObject().put("data", JSONObject().put("userInfo", JSONObject()
                    .put("userId", account.userid).put("nickName", "合成昵称")))
            }
            "vehicle_home", "battery_info", "tire_monitor", "ride_home", "vehicle_set_info",
            "integral_total", "signin_count", "msg_unread", "car_horn" ->
                JSONObject().put("bmssoc", 81).put("receipt", request.endpoint.id)
            else -> return CouiReply(ok = false, code = "SYNTHETIC_UNHANDLED_ENDPOINT")
        }
        return CouiReply(ok = true, data = data, requestAt = now, receivedAt = now)
    }
}
private class Fixture(root: File, name: String) {
    val context = Context(File(root, name))
    val transport = Transport()
    val repo = CouiRepository(context, transport, refreshDeadlineMs = 5_000)
    init {
        CouiAccountStorage(context).save(CouiAccountStorage.Snapshot(listOf(viewer, owner), viewer.id, carA.vin))
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
        CouiRepository::class.java.getDeclaredField("vehicleListsReadAt").apply { isAccessible = true }
            .setLong(repo, System.currentTimeMillis())
        mutable(repo).value = CouiState(accounts = listOf(viewer, owner), currentAccountId = viewer.id,
            vehicles = listOf(carA, carB), selectedVin = carA.vin, selectedVehicleAccountId = owner.id)
    }
    fun expire() {
        mutable(repo).value = repo.state.value.copy(responses = repo.state.value.responses.mapValues { (_, reply) ->
            reply.copy(requestAt = 1, receivedAt = 1)
        })
    }
}
private suspend fun scenario(name: String, block: suspend () -> Unit) {
    CouiNativeFeed.intercept = null
    withTimeout(8_000) { block() }
    scenarios++; println("PASS $name")
}
fun main(args: Array<String>) = runBlocking {
    val root = File(args.single()).apply { mkdirs() }
    scenario("后台旧车况立即更新且保持账号与属主分离") {
        val f = Fixture(root, "stale")
        mutable(f.repo).value = f.repo.state.value.copy(responses = mapOf("vehicle_home" to
            CouiReply(ok = true, data = JSONObject().put("bmssoc", 10), receivedAt = 1)))
        f.repo.refreshVisible()
        expect(f.repo.state.value.obj("vehicle_home").optInt("bmssoc") == 81, "立即读到新电量")
        expect(f.transport.calls.none { it.endpoint.id == "vehicle_list" }, "新鲜列表不阻塞当前车况")
        expect(f.transport.calls.filter { it.endpoint.id in setOf("vehicle_home", "battery_info") }.all { it.token == owner.token }, "车况只使用属主凭据")
        expect(f.transport.calls.filter { it.endpoint.id == "user_info" }.all { it.token == viewer.token }, "账号数据使用当前账号凭据")
        expect(f.transport.calls.none { it.endpoint.id in CouiRepository.SIDE_EFFECT_ENDPOINTS }, "前台同步只有读取")
        expect(!f.repo.state.value.busy, "静默刷新不置页面忙态")
    }
    scenario("短暂切换复用成功车况，过期和失败回执不能充当新鲜数据") {
        val f = Fixture(root, "fresh")
        f.repo.refreshVisible(); f.transport.calls.clear()
        f.repo.refreshVisible()
        expect(f.transport.calls.isEmpty(), "刚成功的车况不重复请求")
        f.expire(); f.repo.refreshVisible()
        expect(f.transport.calls.any { it.endpoint.id == "battery_info" }, "过期后立即重拉")
        f.transport.calls.clear()
        mutable(f.repo).value = f.repo.state.value.copy(responses = f.repo.state.value.responses +
            ("battery_info" to CouiReply(ok = false, receivedAt = System.currentTimeMillis())))
        f.repo.refreshVisible()
        expect(f.transport.calls.any { it.endpoint.id == "battery_info" }, "失败不能凭刷新完成时间被跳过")
    }
    scenario("当前车况与原生采样先完成，再等待低频列表") {
        val f = Fixture(root, "slow-list")
        CouiRepository::class.java.getDeclaredField("vehicleListsReadAt").apply { isAccessible = true }.setLong(f.repo, 0)
        val arrived = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.transport.hook = { request -> if (request.endpoint.id == "vehicle_list") { arrived.complete(Unit); release.await() }; null }
        coroutineScope {
            val run = async { f.repo.refreshVisible() }
            arrived.await()
            try {
                expect(f.repo.state.value.obj("vehicle_home").optInt("bmssoc") == 81, "慢账号列表前已经发布新电量")
                expect(f.repo.state.value.updatedAt > 0 && !f.repo.state.value.busy, "子页已获得完成信号且不置灰")
            } finally { release.complete(Unit) }
            run.await()
        }
        expect(listOf(viewer, owner).all { CouiAccountRetention.hasProof(f.context, it) }, "完整列表经过真实验证并保存双方 proof")
        expect(f.transport.calls.filter { it.endpoint.id == "account_uid_like" }.map { it.token }.toSet() ==
            setOf(viewer.token, owner.token), "当前账号和车辆属主各自取得身份回执")
        f.expire(); f.transport.calls.clear(); f.repo.refreshVisible()
        expect(f.transport.calls.none { it.endpoint.id == "vehicle_list" }, "完整列表按低频核验")
    }
    scenario("已有手动刷新完成后复用结果，不发重复车况") {
        val f = Fixture(root, "join")
        val arrived = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.transport.hook = { request -> if (request.endpoint.id == "battery_info") { arrived.complete(Unit); release.await() }; null }
        coroutineScope {
            val manual = async { f.repo.refresh() }; arrived.await()
            val visible = async { f.repo.refreshVisible() }; yield()
            try { expect(!visible.isCompleted, "前台事件等待在途刷新完成") } finally { release.complete(Unit) }
            manual.await(); visible.await()
        }
        expect(f.transport.calls.count { it.endpoint.id == "battery_info" } == 1, "在途成功结果只请求一次")
    }
    scenario("在途刷新失败后补读，多个前台请求合并") {
        val f = Fixture(root, "retry")
        val arrived = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var first = true
        f.transport.hook = { request ->
            if (request.endpoint.id == "battery_info" && first) {
                first = false; arrived.complete(Unit); release.await()
                CouiReply(ok = false, receivedAt = System.currentTimeMillis())
            } else null
        }
        coroutineScope {
            val manual = async { f.repo.refresh() }; arrived.await()
            val one = async { f.repo.refreshVisible() }; val two = async { f.repo.refreshVisible() }; yield()
            release.complete(Unit); manual.await(); one.await(); two.await()
        }
        expect(f.transport.calls.count { it.endpoint.id == "battery_info" } == 2, "失败后只追加一轮成功补读")
        expect(f.repo.state.value.responses["battery_info"]?.ok == true, "补读结果已进入页面")
    }
    scenario("自动读刷新不能取消已确认的独立车辆写入") {
        val f = Fixture(root, "independent-write")
        val arrived = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.transport.hook = { request -> if (request.endpoint.id == "car_horn") { arrived.complete(Unit); release.await() }; null }
        coroutineScope {
            // 仅合成传输层中的既有写入；真实前台刷新自身仍只发读请求。
            val write = async { f.repo.call("car_horn") }; arrived.await()
            try {
                f.repo.refreshVisible()
                expect(write.isActive, "自动刷新没有取消独立写请求")
            } finally { release.complete(Unit) }
            expect(write.await().ok, "已确认写入仍由其原调用方获得真实回执")
        }
    }
    scenario("本机采样写完之前不能通知历史页刷新") {
        val f = Fixture(root, "native-order")
        val arrived = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        CouiNativeFeed.intercept = { arrived.complete(Unit); release.await() }
        coroutineScope {
            val run = async { f.repo.refreshVisible() }; arrived.await()
            try {
                expect(f.repo.state.value.updatedAt == 0L, "写入阻塞时不提前发历史重读信号")
                expect(f.repo.state.value.responses["vehicle_home"]?.ok == true, "车况响应无需等历史写入才展示")
            } finally { release.complete(Unit) }
            run.await()
        }
        expect(f.repo.state.value.updatedAt > 0, "写入完成后发布历史重读信号")
    }
    scenario("退后台中断本机写入后，回前台必须补完刷新") {
        val f = Fixture(root, "cancel-native")
        val arrived = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        CouiNativeFeed.intercept = { arrived.complete(Unit); release.await() }
        coroutineScope {
            val run = async { f.repo.refreshVisible() }; arrived.await(); run.cancelAndJoin()
        }
        expect(f.repo.state.value.updatedAt == 0L, "中断的刷新不宣布完成")
        CouiNativeFeed.intercept = null
        f.transport.calls.clear(); f.repo.refreshVisible()
        expect(f.transport.calls.any { it.endpoint.id == "battery_info" }, "部分新响应不能使下次前台补读被跳过")
        expect(f.repo.state.value.updatedAt > 0, "补读后历史刷新信号恢复")
    }
    scenario("列表核验失败后下轮仍重试，不延迟五分钟") {
        val f = Fixture(root, "list-retry")
        CouiRepository::class.java.getDeclaredField("vehicleListsReadAt").apply { isAccessible = true }.setLong(f.repo, 0)
        f.transport.hook = { request -> if (request.endpoint.id == "vehicle_list") CouiReply(ok = false) else null }
        f.repo.refreshVisible(); f.expire(); f.transport.calls.clear(); f.repo.refreshVisible()
        expect(f.transport.calls.any { it.endpoint.id == "vehicle_list" }, "失败列表不会获得成功缓存期限")
        expect(f.repo.state.value.responses["vehicle_home"]?.ok == true, "列表失败不阻断车况")
    }
    scenario("等待刷新时切车再切回，旧前台事件不能再发请求") {
        val f = Fixture(root, "aba")
        val arrived = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var first = true
        CouiNativeFeed.intercept = {
            if (first) { first = false; arrived.complete(Unit); release.await() }
        }
        coroutineScope {
            val manual = async { f.repo.refresh() }; arrived.await()
            val visible = async { f.repo.refreshVisible() }; yield()
            f.repo.selectVehicle(carB.vin); f.repo.selectVehicle(carA.vin)
            val before = f.transport.calls.size
            release.complete(Unit); manual.await(); visible.await()
            expect(f.transport.calls.size == before, "旧代次前台事件被丢弃，不补发 A 车请求")
            expect(f.repo.state.value.selectedVin == carA.vin && f.repo.state.value.vehicleEpoch >= 2, "当前车辆代次保持正确")
        }
    }
    scenario("冷启动已成功取数时不再重复请求") {
        val f = Fixture(root, "cold")
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(f.repo, false)
        mutable(f.repo).value = CouiState()
        f.repo.initialize(); f.transport.calls.clear(); f.repo.refreshVisible()
        expect(f.transport.calls.isEmpty(), "初始化成功后首次可见轮询复用真实响应")
    }
    CouiNativeFeed.intercept = null
    println("COUI 前台刷新 Repository 契约通过：$scenarios 场景、$checks 断言（合成离线边界）")
}
