package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.activity.compose.PermissionProbe
import androidx.compose.runtime.ComposeProbe
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import io.github.lswlc33.zeehocoui.ui.home.homeRideMonthResponseKey
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

// 所有身份、凭据和车辆均为合成值；Home 的实际函数由 JS 从生产文件提取到临时编译目录。
private var assertions = 0
private fun expectReview(value: Boolean, reason: String) {
    check(value) { "REVIEW_ASSERT: $reason" }
    assertions++
}
private val viewer = CouiAccount("viewer", "fixture_viewer_token", "uid_viewer")
private val owner = CouiAccount("owner", "fixture_owner_token", "uid_owner")
private val carA = CouiVehicle("VIN_A", "合成车辆 A", owner.id)
private val carB = CouiVehicle("VIN_B", "合成车辆 B", viewer.id)
private fun profile(uid: String, name: String) = CouiReply(ok = true,
    data = JSONObject().put("userId", uid).put("nickName", name))
@Suppress("UNCHECKED_CAST")
private fun stateFlow(repository: CouiRepository) = CouiRepository::class.java
    .getDeclaredField("mutableState").apply { isAccessible = true }.get(repository) as MutableStateFlow<CouiState>

private class ReviewTransport : CouiTransport {
    val calls = mutableListOf<CouiApi.Request>()
    var intercept: (suspend (CouiApi.Request) -> CouiReply?)? = null
    override suspend fun execute(request: CouiApi.Request): CouiReply {
        calls += request
        intercept?.invoke(request)?.let { return it }
        val account = listOf(viewer, owner).firstOrNull { it.token == request.token }
        return when (request.endpoint.id) {
            "vehicle_list" -> CouiReply(ok = true, data = JSONArray().also { rows ->
                listOf(carA, carB).filter { it.ownerAccountId == account?.id }.forEach {
                    rows.put(JSONObject().put("vinNo", it.vin).put("vehicleName", it.name))
                }
            })
            "user_info" -> profile(account?.userid.orEmpty(), "合成用户名")
            else -> CouiReply(ok = true, data = JSONObject().put("receipt", request.endpoint.id))
        }
    }
}
private class ReviewFixture(root: File, name: String) {
    val context = Context(File(root, name))
    val transport = ReviewTransport()
    val repository = CouiRepository(context, transport)
    init {
        CouiAccountStorage(context).save(CouiAccountStorage.Snapshot(listOf(viewer, owner), viewer.id, carA.vin))
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repository, true)
        stateFlow(repository).value = CouiState(accounts = listOf(viewer, owner), currentAccountId = viewer.id,
            vehicles = listOf(carA, carB), selectedVin = carA.vin,
            accountsLoaded = true,
            responses = mapOf("vehicle_home" to CouiReply(ok = true,
                data = JSONObject().put("bluetoothAddress", "AA:BB:CC:DD:EE:FF"))))
    }
}

private fun nearbyReview(root: File) {
    for ((index, settings) in listOf(
        Triple(true, false, true), Triple(true, true, true),
        Triple(false, false, true), Triple(false, true, true), Triple(false, true, false),
    ).withIndex()) {
        val (savedShown, granted, active) = settings
        ComposeProbe.reset()
        Context.preferences.clear(); Context.granted.clear()
        PermissionProbe.requests.clear(); PermissionProbe.result = null
        NearbyVehicle.beginCount = 0; NearbyVehicle.stopCount = 0
        LocalLifecycleOwner.current.lifecycle.currentState = Lifecycle.State.RESUMED
        val fixture = ReviewFixture(root, "nearby-$index")
        LocalContext.current = fixture.context
        NativeStore.active = NativeStore.Session(viewer.id, viewer.token, viewer.userid,
            carA.vin, owner.id, owner.token, owner.userid)
        CouiLocationPrivacy.savedShown = savedShown
        if (granted) Context.granted.addAll(listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"))
        fun frame(): ReviewHomeFrame {
            ComposeProbe.begin()
            return reviewHomeFrame(fixture.repository.state.value, fixture.repository, active)
        }
        val first = frame()
        expectReview(!first.visibility.ready, "覆盖真实偏好读取未完成的首帧")
        expectReview(PermissionProbe.requests.isEmpty(), "隐私未确定时不得提前申请权限")
        expectReview(NearbyVehicle.beginCount == 0, "隐私未确定时不得提前扫描")
        ComposeProbe.advance(1)
        val loaded = frame()
        expectReview(loaded.visibility.ready && loaded.visibility.shown == savedShown, "真实可见性状态读到持久偏好")
        val eligible = active && !savedShown
        expectReview(PermissionProbe.requests.size == if (eligible && !granted) 1 else 0,
            "只有确认隐藏位置且前台时才能申请权限")
        expectReview(NearbyVehicle.beginCount == if (eligible && granted) 1 else 0,
            "只有确认隐藏位置、有效前台且已有权限才能开扫")
        repeat(3) { frame() }
        expectReview(PermissionProbe.requests.size <= 1 && NearbyVehicle.beginCount <= 1, "稳定重组不得重复申请或扫描")
    }
    ComposeProbe.reset()
    Context.preferences.clear(); Context.granted.clear(); PermissionProbe.requests.clear()
    NearbyVehicle.beginCount = 0
    val fixture = ReviewFixture(root, "nearby-first-run")
    LocalContext.current = fixture.context
    CouiLocationPrivacy.savedShown = false
    repeat(3) {
        ComposeProbe.begin()
        val frame = reviewHomeFrame(CouiState(accountsLoaded = true), fixture.repository, active = true)
        expectReview(!frame.visibility.ready && frame.nearby == null, "只读预览不建立位置或 Nearby 状态")
        ComposeProbe.advance(1)
    }
    expectReview(PermissionProbe.requests.isEmpty() && NearbyVehicle.beginCount == 0, "首装只读预览不申请权限或扫描")
    ComposeProbe.reset()
    println("PASS Home 隐私读取与 Nearby 门禁：6 个场景")
}

private suspend fun speedReview(root: File, route: String) = coroutineScope {
    val fixture = ReviewFixture(root, "speed-$route")
    val repository = fixture.repository
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    var first = true
    fixture.transport.intercept = { request ->
        if (request.endpoint.id == "vehicle_set_info" && first) {
            first = false; entered.complete(Unit)
            // 模拟已发送的旧请求无法撤销，刻意在切换身份后才结束。
            withContext(NonCancellable) { release.await() }
            CouiReply(ok = true, data = JSONObject())
        } else null
    }
    val ui = ReviewSpeedUi(repository, fixture.context)
    val worker = ui.start(this)
    try {
        withTimeout(5_000) { entered.await() }
        expectReview(ui.speedLimitRequest == null, "受理后确认面板已关闭，允许用户切换车辆")
        when (route) {
            "switch" -> repository.selectVehicle(carB.vin)
            "roundtrip" -> { repository.selectVehicle(carB.vin); repository.selectVehicle(carA.vin) }
            "account-roundtrip" -> { repository.selectAccount(owner.id); repository.selectAccount(viewer.id) }
        }
    } finally { release.complete(Unit) }
    withTimeout(5_000) { worker.join() }
    val writes = fixture.transport.calls.filter { it.endpoint.id == "set_property" }
    expectReview(writes.size == 1 && writes.single().body?.optString("vcu") == carA.vin,
        "实际 Repository 只向最初捕获的车辆发送一次指令")
    expectReview(!ui.enablingSpeedLimit, "旧协程结束后释放忙态")
    if (route == "unchanged") {
        expectReview(ui.notices.size == 1 && ui.notices.single().first == carA.vin, "同身份成功回读仍应显示成功提示")
    } else {
        expectReview(ui.notices.isEmpty(), "$route 后不得显示旧身份的限速成功提示")
    }
    if (route.endsWith("roundtrip")) {
        expectReview(repository.state.value.selectedVin == carA.vin, "往返后 VIN 相同，必须依赖代次使旧提示失效")
    }
    println("PASS Home 限速实际回调及 Repository：$route")
}

private suspend fun profileBatchReview(root: File) = coroutineScope {
    val fixture = ReviewFixture(root, "profile-batch")
    val repository = fixture.repository
    val endpoints = setOf("analyse", "service_recharge", "account_uid_like", "integral_total")
    val arrived = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val started = mutableSetOf<String>()
    fixture.transport.intercept = { request ->
        if (request.endpoint.id !in endpoints) null else {
            started += request.endpoint.id
            if (started == endpoints) arrived.complete(Unit)
            release.await()
            if (request.endpoint.id == "service_recharge") throw IllegalStateException("fixture failure")
            null
        }
    }
    val batch = launch { repository.refreshProfileSummary(0, 0) }
    try { withTimeout(3_000) { arrived.await() } } finally { release.complete(Unit) }
    batch.join()
    val firstCalls = fixture.transport.calls.filter { it.endpoint.id in endpoints }
    expectReview(firstCalls.size == endpoints.size, "all four reads start before any reply")
    expectReview(firstCalls.filter { it.endpoint.id in setOf("analyse", "service_recharge") }.all { it.token == owner.token },
        "vehicle reads keep the captured owner")
    expectReview(firstCalls.filter { it.endpoint.id !in setOf("analyse", "service_recharge") }.all { it.token == viewer.token },
        "account reads keep the captured viewer")
    expectReview(repository.state.value.responses.keys.containsAll(endpoints - "service_recharge"), "one failed read does not suppress siblings")
    fixture.transport.calls.clear()
    fixture.transport.intercept = null
    repository.refreshProfileSummary(0, 0, includePoints = false)
    expectReview(fixture.transport.calls.map { it.endpoint.id }.toSet() == endpoints - "integral_total",
        "pull-refresh does not fetch points twice")
    repository.selectVehicle(carB.vin)
    expectReview(repository.state.value.vehicleEpoch != 0L, "the live vehicle generation changed")
    fixture.transport.calls.clear()
    repository.refreshProfileSummary(0, 0)
    expectReview(fixture.transport.calls.none { it.endpoint.id in endpoints }, "stale UI generation cannot start profile reads")
    println("PASS Profile summary: four concurrent, independent reads with captured identities")
}

private fun namesReview() {
    val account = viewer.copy(name = "保留备注", confirmedName = "持久新昵称")
    val state = CouiState(accounts = listOf(account, owner), currentAccountId = account.id)
    val old = CouiReply(ok = true, data = JSONObject().put("ps0004_01_002_VO",
        JSONObject().put("userId", account.userid).put("nickName", "旧点赞档案")))
    fun label(reply: CouiReply?, selected: CouiAccount = account, legacy: CouiReply? = old): String {
        val responses = buildMap {
            if (reply != null) put("user_info", reply)
            if (legacy != null) put("account_uid_like", legacy)
        }
        return homeAccountLabel(selected, state.copy(responses = responses), 1)
    }
    expectReview(label(profile(account.userid, "实时新昵称")) == "实时新昵称", "同 UID 成功实时档案优先")
    expectReview(label(CouiReply(ok = false)) == "持久新昵称", "实时失败时持久新昵称优先于旧点赞档案")
    expectReview(label(profile(owner.userid, "冲突昵称")) == "持久新昵称", "UID 冲突档案不能借 UI 展示")
    expectReview(label(null) == "持久新昵称", "离线时保留已确认用户名")
    expectReview(label(null, account.copy(confirmedName = "")) == "旧点赞档案", "缺少持久用户名时保留合法旧档案兼容")
    expectReview(label(null, account.copy(confirmedName = ""), null) == "保留备注", "没有档案时保留既有备注")
    expectReview(label(null, account.copy(name = "", confirmedName = ""), null) == "账号2", "空名称回退账号序号")
    expectReview(label(profile(account.userid, "观察者档案"), owner.copy(confirmedName = "属主昵称")) == "属主昵称",
        "未选中账号不能借用当前账号档案")
    expectReview(reviewIdentity(state) != reviewIdentity(state.copy(accountEpoch = state.accountEpoch + 1)), "账号代次属于生产首页身份")
    expectReview(reviewIdentity(state) != reviewIdentity(state.copy(vehicleEpoch = state.vehicleEpoch + 1)), "车辆代次属于生产首页身份")
    println("PASS Home 用户名来源优先级及身份代次")
}

private suspend fun homeRideMonthReview(root: File) = coroutineScope {
    val fixture = ReviewFixture(root, "ride-months")
    val repository = fixture.repository
    val olderEntered = CompletableDeferred<Unit>()
    val olderRelease = CompletableDeferred<Unit>()
    fixture.transport.intercept = { request ->
        if (request.endpoint.id != "ride_month") null else {
            val month = request.query.getValue("month")
            expectReview(request.token == owner.token, "Monthly ride reads use the captured vehicle owner")
            if (month == "2032.02") { olderEntered.complete(Unit); olderRelease.await() }
            CouiReply(ok = true, data = JSONObject().put("requestedMonth", month))
        }
    }
    val previous = async { repository.call("ride_month", mapOf("month" to "2032-02")) }
    withTimeout(5_000) { olderEntered.await() }
    repository.call("ride_month", mapOf("month" to "2032-03"))
    olderRelease.complete(Unit)
    previous.await()
    val cached = repository.state.value.responses
    expectReview(cached[homeRideMonthResponseKey("2032-02")]?.obj()?.optString("requestedMonth") == "2032.02", "A late previous-month reply keeps its own key")
    expectReview(cached[homeRideMonthResponseKey("2032-03")]?.obj()?.optString("requestedMonth") == "2032.03", "Previous-month completion cannot overwrite current-month cache")
    expectReview("ride_month" !in cached, "No ambiguous undated month cache remains")

    val sameEntered = CompletableDeferred<Unit>()
    val sameRelease = CompletableDeferred<Unit>()
    var reads = 0
    fixture.transport.intercept = { request ->
        if (request.endpoint.id != "ride_month") null else {
            val read = ++reads
            if (read == 1) { sameEntered.complete(Unit); sameRelease.await() }
            CouiReply(ok = true, data = JSONObject().put("revision", read))
        }
    }
    val stale = async { repository.call("ride_month", mapOf("month" to "2032-03")) }
    withTimeout(5_000) { sameEntered.await() }
    repository.call("ride_month", mapOf("month" to "2032-03"))
    sameRelease.complete(Unit); stale.await()
    expectReview(repository.state.value.responses[homeRideMonthResponseKey("2032-03")]?.obj()?.optInt("revision") == 2,
        "A late same-month request cannot overwrite the newer request")
    repository.selectVehicle(carB.vin)
    expectReview(listOf("2032-02", "2032-03").none { homeRideMonthResponseKey(it) in repository.state.value.responses }, "Vehicle switching clears previous vehicle monthly snapshots before refreshing the new vehicle")

    val lateEntered = CompletableDeferred<Unit>()
    val lateRelease = CompletableDeferred<Unit>()
    fixture.transport.intercept = { request ->
        if (request.endpoint.id != "ride_month" || request.query["month"] != "2032.03") null else {
            lateEntered.complete(Unit)
            withContext(NonCancellable) { lateRelease.await() }
            CouiReply(ok = true, data = JSONObject().put("revision", 9))
        }
    }
    val late = async { runCatching { repository.call("ride_month", mapOf("month" to "2032-03")) } }
    withTimeout(5_000) { lateEntered.await() }
    repository.selectVehicle(carA.vin)
    lateRelease.complete(Unit); late.await()
    expectReview(homeRideMonthResponseKey("2032-03") !in repository.state.value.responses, "A previous vehicle's late reply cannot repopulate month cache")
    println("PASS Home ride-month repository: cross-month ordering, same-month concurrency, owner credentials and vehicle-switch invalidation")
}

fun main(args: Array<String>) = runBlocking {
    val root = File(args[0]).apply { mkdirs() }
    val group = args.getOrElse(1) { "all" }
    when (group) {
        "all" -> {
            nearbyReview(root)
            for (route in listOf("unchanged", "switch", "roundtrip", "account-roundtrip")) speedReview(root, route)
            namesReview()
            profileBatchReview(root)
            homeRideMonthReview(root)
        }
        "nearby" -> nearbyReview(root)
        "speed-switch" -> speedReview(root, "switch")
        "speed-roundtrip" -> speedReview(root, "roundtrip")
        "names" -> namesReview()
        "ride-months" -> homeRideMonthReview(root)
        else -> error("未知复审分组：$group")
    }
    println("PASS Home lifecycle independent review: $assertions assertions; synthetic boundaries, actual Home/Repository/Nearby executed")
}
