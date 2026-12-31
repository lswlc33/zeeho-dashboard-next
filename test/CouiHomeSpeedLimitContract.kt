package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject

// 全部账号、token、UID、VIN 均为合成值；禁止接入真实网络或车辆。
private val viewer = CouiAccount("fixture_viewer", "fixture_viewer_token", "fixture_viewer_uid")
private val ownerA = CouiAccount("fixture_owner_a", "fixture_owner_a_token", "fixture_owner_a_uid")
private val ownerB = CouiAccount("fixture_owner_b", "fixture_owner_b_token", "fixture_owner_b_uid")
private val carA = CouiVehicle("SYNTHETIC_VIN_A", "合成车辆 A", ownerA.id)
private val carB = CouiVehicle("SYNTHETIC_VIN_B", "合成车辆 B", ownerB.id)
private var scenarios = 0
private var checks = 0
private fun eq(actual: Any?, expected: Any?, reason: String) {
    checks++
    check(actual == expected) { "$reason: expected=$expected actual=$actual" }
}
private suspend fun scenario(name: String, block: suspend () -> Unit) {
    withTimeout(10_000) { block() }
    scenarios++
    println("PASS $name")
}
@Suppress("UNCHECKED_CAST")
private fun stateFlow(repo: CouiRepository): MutableStateFlow<CouiState> = CouiRepository::class.java
    .getDeclaredField("mutableState").apply { isAccessible = true }.get(repo) as MutableStateFlow<CouiState>

private fun assertEnableRequest(request: CouiApi.Request, vehicle: CouiVehicle, owner: CouiAccount) {
    eq(request.endpoint.id, "set_property", "只调用 propertyOne 设置入口")
    eq(request.endpoint.method, "PUT", "设置方法必须是 PUT")
    eq(request.path, "/v1.0/app/cfmotoserverapp/vehicleSet/propertyOne/one", "使用生产登记的 propertyOne 路径")
    eq(request.query, emptyMap<String, String>(), "没有速度或身份查询参数")
    eq(request.token, owner.token, "独立使用目标车辆属主凭据，不借当前观察账号")
    eq(request.basicAuth, false, "车辆写入不使用登录 basicAuth")
    val body = checkNotNull(request.body) { "必须有生产 JSON 请求体" }
    eq(body.keys().asSequence().toSet(), setOf("commond", "commondParam", "relatedFunctions", "vcu", "version"),
        "精确字段集合，不能携带实际速度值")
    eq(body.opt("commond"), "71", "只开启开关，不能改用 69")
    eq(body.opt("commondParam"), "1", "参数是字符串 1，不能写实际速度值")
    eq(body.opt("version"), "v2", "协议版本固定 v2")
    eq(body.opt("vcu"), vehicle.vin, "vcu 使用捕获的目标 VIN")
    eq(body.opt("relatedFunctions"), JSONObject.NULL, "relatedFunctions 保留显式 JSON null")
}

private class OfflineTransport : CouiTransport {
    val calls = mutableListOf<CouiApi.Request>()
    val writes get() = calls.filter { it.endpoint.method != "GET" }
    var writeReply = CouiReply(ok = true, code = "200", data = true)
    var beforeWriteReply: (suspend (CouiApi.Request) -> CouiReply)? = null
    override suspend fun execute(request: CouiApi.Request): CouiReply {
        calls += request
        if (request.endpoint.id == "set_property") {
            return beforeWriteReply?.invoke(request) ?: writeReply
        }
        check(request.endpoint.method == "GET") { "意外写入端点：" + request.endpoint.id }
        return when (request.endpoint.id) {
            "vehicle_list" -> CouiReply(ok = true, data = JSONArray().also { rows ->
                listOf(carA to ownerA, carB to ownerB).filter { (_, owner) -> request.token == owner.token }
                    .forEach { (car, _) -> rows.put(JSONObject().put("vinNo", car.vin).put("vehicleName", car.name)) }
            })
            "vehicle_home", "battery_info", "tire_monitor", "ride_home", "vehicle_set_items", "vehicle_set_info",
            "user_info", "integral_total", "signin_count", "msg_unread" -> CouiReply(ok = true, data = JSONObject())
            else -> error("未登记的离线请求：" + request.endpoint.id)
        }
    }
}

private class Fixture(root: File, name: String) {
    val api = OfflineTransport()
    private val context = Context(File(root, name))
    val repo = CouiRepository(context, api)
    init {
        val accounts = listOf(viewer, ownerA, ownerB)
        CouiAccountStorage(context).save(CouiAccountStorage.Snapshot(accounts, viewer.id, carA.vin))
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
        stateFlow(repo).value = CouiState(accounts = accounts, currentAccountId = viewer.id,
            vehicles = listOf(carA, carB), selectedVin = carA.vin)
    }
    fun capture() = speedLimitCapturedIdentity(repo.state.value)
    fun isCurrent(captured: List<String>) = capture() == captured
    fun update(transform: (CouiState) -> CouiState) {
        stateFlow(repo).value = transform(repo.state.value)
    }
    fun changeAccount(id: String, transform: (CouiAccount) -> CouiAccount) {
        update { state -> state.copy(accounts = state.accounts.map { if (it.id == id) transform(it) else it }) }
    }
}

private enum class IdentityChange(val label: String) {
    ACCOUNT("当前账号切换"), VEHICLE("目标车辆切换"),
    ACCOUNT_TOKEN("当前账号 token 替换"), ACCOUNT_UID("当前账号 UID 替换"),
    OWNER_TOKEN("车辆属主 token 替换"), OWNER_UID("车辆属主 UID 替换"),
    VEHICLE_OWNER("车辆属主关系替换"),
    ACCOUNT_ROUND_TRIP("当前账号切换后又切回"), VEHICLE_ROUND_TRIP("目标车辆切换后又切回");

    suspend fun apply(f: Fixture) {
        when (this) {
            ACCOUNT -> f.repo.selectAccount(ownerA.id)
            VEHICLE -> f.repo.selectVehicle(carB.vin)
            ACCOUNT_TOKEN -> f.changeAccount(viewer.id) { it.copy(token = "fixture_replaced_viewer_token") }
            ACCOUNT_UID -> f.changeAccount(viewer.id) { it.copy(userid = "fixture_replaced_viewer_uid") }
            OWNER_TOKEN -> f.changeAccount(ownerA.id) { it.copy(token = "fixture_replaced_owner_token") }
            OWNER_UID -> f.changeAccount(ownerA.id) { it.copy(userid = "fixture_replaced_owner_uid") }
            VEHICLE_OWNER -> f.update { state -> state.copy(vehicles = state.vehicles.map {
                if (it.vin == carA.vin) it.copy(ownerAccountId = ownerB.id) else it
            }) }
            ACCOUNT_ROUND_TRIP -> { f.repo.selectAccount(ownerA.id); f.repo.selectAccount(viewer.id) }
            VEHICLE_ROUND_TRIP -> { f.repo.selectVehicle(carB.vin); f.repo.selectVehicle(carA.vin) }
        }
    }
}

fun main(args: Array<String>) = runBlocking {
    val root = File(args.single()).apply { mkdirs() }
    scenario("捕获确认身份不发请求；显式确认后仅发一次 71/1 PUT") {
        val f = Fixture(root, "confirm")
        val captured = f.capture()
        yield()
        eq(f.api.calls.size, 0, "尚未调用确认操作时没有任何生产请求")
        // 显式确认边界：直接调用生产 saveSetting；按钮绑定另由运行器检查生产调用点。
        val reply = f.repo.saveSetting("71", "1") { f.isCurrent(captured) }
        eq(reply.ok, true, "明确接受后才报告成功")
        eq(reply.data, true, "保留服务端接受回执")
        eq(f.api.calls.size, 1, "没有额外读取、69 或速度写入")
        eq(f.api.writes.size, 1, "一次确认只产生一次副作用")
        assertEnableRequest(f.api.writes.single(), carA, ownerA)
        eq(f.repo.state.value.responses["set_property"]?.ok, true, "当前身份可保存成功回执")
    }
    for (message in listOf("", "合成服务端拒绝")) {
        scenario("显式 data=false 拒绝成功并保留失败状态（message=$message）") {
            val f = Fixture(root, "false-${message.length}")
            f.api.writeReply = CouiReply(ok = true, code = "200", data = false, message = message)
            val captured = f.capture()
            val reply = f.repo.saveSetting("71", "1") { f.isCurrent(captured) }
            eq(reply.ok, false, "HTTP/业务外层成功不能覆盖显式 data=false")
            eq(reply.data, false, "保留明确拒绝值")
            eq(reply.message.isNotBlank(), true, "明确失败需要可显示消息")
            if (message.isNotBlank()) eq(reply.message, message, "保留服务端失败消息")
            eq(f.repo.state.value.responses["set_property"]?.ok, false, "仓库状态也不能标记成功")
            eq(f.repo.state.value.responses["set_property"]?.data, false, "状态保留拒绝数据")
            eq(f.api.calls.size, 1, "拒绝后不重试、不补发实际速度")
            assertEnableRequest(f.api.writes.single(), carA, ownerA)
        }
    }
    scenario("服务端失败不可因 data=true 被改成成功") {
        val f = Fixture(root, "denied")
        f.api.writeReply = CouiReply(ok = false, code = "FIXTURE_DENIED", message = "合成拒绝", data = true)
        val captured = f.capture()
        val reply = f.repo.saveSetting("71", "1") { f.isCurrent(captured) }
        eq(reply.ok, false, "保留业务失败")
        eq(reply.code, "FIXTURE_DENIED", "保留失败码")
        eq(f.api.writes.size, 1, "失败没有自动重发")
    }
    scenario("71 开关不能把具体速度值当作确认参数发送") {
        val f = Fixture(root, "speed-values")
        val captured = f.capture()
        for (value in listOf("10", "15", "20", "25")) {
            val reply = f.repo.saveSetting("71", value) { f.isCurrent(captured) }
            eq(reply.ok, false, "速度值不是开关参数")
            eq(reply.code, "SETTING_VALUE", "生产校验拒绝速度值")
        }
        eq(f.api.calls.size, 0, "非法速度值完全不进入离线传输边界")
    }
    scenario("没有目标车辆时确认拒发") {
        val f = Fixture(root, "no-vehicle")
        f.update { it.copy(vehicles = emptyList(), selectedVin = "") }
        val captured = f.capture()
        val reply = f.repo.saveSetting("71", "1") { f.isCurrent(captured) }
        eq(reply.code, "NO_VEHICLE", "缺少目标 VIN 直接拒绝")
        eq(reply.ok, false, "无车辆不成功")
        eq(f.api.calls.size, 0, "无车辆不能发出请求")
    }
    scenario("目标车辆缺少属主凭据时不借当前账号发送") {
        val f = Fixture(root, "no-owner")
        f.update { state -> state.copy(accounts = state.accounts.filter { it.id != ownerA.id }) }
        val captured = f.capture()
        val reply = f.repo.saveSetting("71", "1") { f.isCurrent(captured) }
        eq(reply.code, "NO_ACCOUNT", "缺少车辆属主凭据直接拒绝")
        eq(reply.ok, false, "不借观察账号兜底")
        eq(f.api.calls.size, 0, "不发送观察账号 token")
    }
    scenario("演示状态不能通过限速确认发送") {
        val f = Fixture(root, "demo")
        f.update { it.copy(demo = true) }
        val reply = f.repo.saveSetting("71", "1") { true }
        eq(reply.code, "DEMO", "演示数据只读")
        eq(reply.ok, false, "演示状态不成功")
        eq(f.api.calls.size, 0, "演示状态不请求")
    }
    for (change in IdentityChange.entries.filter { it != IdentityChange.ACCOUNT_ROUND_TRIP && it != IdentityChange.VEHICLE_ROUND_TRIP }) {
        scenario("确认前${change.label}：捕获身份过期必须拒发") {
            val f = Fixture(root, "before-${change.name}")
            val captured = f.capture()
            change.apply(f)
            val previousCalls = f.api.calls.size
            var guardCalls = 0
            val reply = f.repo.saveSetting("71", "1") { guardCalls++; f.isCurrent(captured) }
            eq(guardCalls, 1, "实际执行传入的 isCurrent")
            eq(reply.code, "STALE", "确认前过期身份必须拒绝")
            eq(reply.ok, false, "拒发不成功")
            eq(f.api.calls.size, previousCalls, "拒发不能新增任何请求")
            eq(f.api.writes.size, 0, "身份切换的背景 GET 不得夹带限速写入")
            eq(f.repo.state.value.responses["set_property"], null, "没有保存伪成功")
        }
    }
    for (change in IdentityChange.entries) {
        scenario("发送后${change.label}：迟到的成功回包必须丢弃") {
            val f = Fixture(root, "late-${change.name}")
            val captured = f.capture()
            coroutineScope {
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                f.api.beforeWriteReply = {
                    entered.complete(Unit)
                    // 模拟已经送达、无法撤回的请求；即使仓库取消任务也让真实成功回执迟到。
                    withContext(NonCancellable) { release.await() }
                    CouiReply(ok = true, code = "200", data = true)
                }
                val pending = async { f.repo.saveSetting("71", "1") { f.isCurrent(captured) } }
                entered.await()
                try {
                    eq(f.api.writes.size, 1, "切换前仅已发送一次")
                    assertEnableRequest(f.api.writes.single(), carA, ownerA)
                    change.apply(f)
                } finally { release.complete(Unit) }
                val reply = pending.await()
                eq(reply.code, "STALE", "迟到成功应转为 STALE")
                eq(reply.ok, false, "迟到成功不能应用到切换后的身份")
                eq(f.repo.state.value.responses["set_property"], null, "不污染当前身份回执")
                eq(f.api.writes.size, 1, "切换后不自动重试或补发 69")
            }
        }
    }
    println("PASS COUI home speed limit: $scenarios production scenarios, $checks assertions; offline fixtures, no Gradle/network/vehicle/UI")
}
