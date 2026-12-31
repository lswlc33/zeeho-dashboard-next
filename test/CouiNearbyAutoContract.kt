package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.os.Build
import androidx.activity.compose.PermissionProbe
import androidx.compose.runtime.ComposeProbe
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject

private var checks = 0
private fun verifyAuto(value: Boolean, reason: String) { checks++; check(value) { reason } }
private const val SCAN = "android.permission.BLUETOOTH_SCAN"
private const val CONNECT = "android.permission.BLUETOOTH_CONNECT"
private const val FINE = "android.permission.ACCESS_FINE_LOCATION"
private const val COARSE = "android.permission.ACCESS_COARSE_LOCATION"
private fun autoFixture() = CouiState(
    accounts = listOf(CouiAccount("viewer", "viewer-token", "viewer-uid"), CouiAccount("owner", "owner-token", "owner-uid")),
    currentAccountId = "viewer", selectedVin = "VIN-A", vehicles = listOf(CouiVehicle("VIN-A", "合成车辆", "owner")),
    responses = mapOf("vehicle_home" to CouiReply(ok = true, data = JSONObject().put("bluetoothAddress", "AA:BB:CC:DD:EE:FF"))),
    accountEpoch = 7, vehicleEpoch = 8,
)

fun main() {
    val original = autoFixture()
    val native = NativeStore.active
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var input = original
    var hidden = true
    var repository = CouiRepository(original)
    fun reset(state: CouiState = original, permissions: List<String> = listOf(SCAN, CONNECT), sdk: Int = 31, erase: Boolean = true) {
        ComposeProbe.reset()
        Build.VERSION.SDK_INT = sdk
        if (erase) Context.preferences.clear()
        Context.granted.clear(); Context.granted.addAll(permissions)
        PermissionProbe.requests.clear(); PermissionProbe.result = null
        NativeStore.active = native
        lifecycle.currentState = Lifecycle.State.RESUMED
        LocalContext.current = Context()
        NearbyVehicle.beginCount = 0; NearbyVehicle.stopCount = 0
        input = state; hidden = true; repository = CouiRepository(state)
    }
    fun compose(): CouiNearbyState { ComposeProbe.begin(); return rememberCouiNearbyVehicle(input, repository, hidden) }
    fun update(state: CouiState) { input = state; repository.state.value = state }

    for ((label, state) in listOf(
        "初装空账号" to CouiState(), "演示" to original.copy(demo = true),
        "无所选车" to original.copy(selectedVin = ""), "无属主" to original.copy(accounts = original.accounts.take(1)),
        "空当前token" to original.copy(accounts = original.accounts.map { if (it.id == "viewer") it.copy(token = "") else it }),
        "空当前UID" to original.copy(accounts = original.accounts.map { if (it.id == "viewer") it.copy(userid = " ") else it }),
        "空属主token" to original.copy(accounts = original.accounts.map { if (it.id == "owner") it.copy(token = "") else it }),
        "首页失败" to original.copy(responses = mapOf("vehicle_home" to CouiReply(ok = false))),
        "无广播目标" to original.copy(responses = mapOf("vehicle_home" to CouiReply(ok = true, data = JSONObject().put("bluetoothAddress", "00:00:00:00:00:00").put("multimediaBluetoothName", "random")))),
    )) {
        reset(state, emptyList()); compose()
        verifyAuto(NearbyVehicle.beginCount == 0 && PermissionProbe.requests.isEmpty(), "$label 不扫描也不弹权限")
    }
    reset(permissions = emptyList()); hidden = false; compose()
    verifyAuto(PermissionProbe.requests.isEmpty() && NearbyVehicle.beginCount == 0, "位置显示时无权限请求和扫描")
    reset(permissions = emptyList()); lifecycle.currentState = Lifecycle.State.STARTED; compose()
    verifyAuto(PermissionProbe.requests.isEmpty() && NearbyVehicle.beginCount == 0, "页面非前台时无权限请求和扫描")
    reset(permissions = emptyList()); repository.state.value = original.copy(vehicleEpoch = 9); compose()
    verifyAuto(PermissionProbe.requests.isEmpty(), "旧页面代次不能申请权限")
    reset(permissions = emptyList()); NativeStore.active = native.copy(vehicleUid = "replacement"); compose()
    verifyAuto(PermissionProbe.requests.isEmpty(), "旧原生属主不能申请权限")

    reset(permissions = emptyList()); compose()
    verifyAuto(PermissionProbe.requests == listOf(listOf(SCAN, CONNECT)), "API31一次申请SCAN与CONNECT")
    repeat(8) { compose() }
    verifyAuto(PermissionProbe.requests.size == 1 && NearbyVehicle.beginCount == 0, "重组不重弹、不提前开扫")
    PermissionProbe.answer(emptyList()); compose()
    lifecycle.emit(Lifecycle.Event.ON_PAUSE); lifecycle.emit(Lifecycle.Event.ON_RESUME); compose()
    hidden = false; compose(); hidden = true; compose()
    update(original.copy(accountEpoch = 9, vehicleEpoch = 10)); compose()
    verifyAuto(PermissionProbe.requests.size == 1 && NearbyVehicle.beginCount == 0, "拒绝后恢复、隐私切换、身份变化均不重弹")
    reset(permissions = emptyList(), erase = false); compose()
    verifyAuto(PermissionProbe.requests.isEmpty(), "页面重建和持久记录阻止重复申请")
    Context.granted.addAll(listOf(SCAN, CONNECT))
    lifecycle.emit(Lifecycle.Event.ON_PAUSE); lifecycle.emit(Lifecycle.Event.ON_RESUME); compose()
    verifyAuto(NearbyVehicle.beginCount == 1, "设置中补齐权限后恢复前台自动扫描")

    reset(permissions = emptyList()); compose()
    lifecycle.emit(Lifecycle.Event.ON_PAUSE)
    PermissionProbe.answer(listOf(SCAN, CONNECT)); compose()
    verifyAuto(NearbyVehicle.beginCount == 0, "后台收到授权不启动扫描")
    lifecycle.emit(Lifecycle.Event.ON_RESUME); compose()
    verifyAuto(NearbyVehicle.beginCount == 1, "授权后当前页恢复自动短扫")
    reset(permissions = listOf(SCAN)); compose()
    verifyAuto(PermissionProbe.requests == listOf(listOf(CONNECT)), "只缺CONNECT时一次补齐")
    PermissionProbe.answer(emptyList()); compose()
    verifyAuto(NearbyVehicle.beginCount == 0, "仅SCAN权限不能误判为可扫描")
    reset(permissions = listOf(CONNECT)); compose()
    verifyAuto(PermissionProbe.requests == listOf(listOf(SCAN)), "只缺SCAN时只请求SCAN")
    for (sdk in listOf(26, 28, 29, 30)) {
        reset(permissions = emptyList(), sdk = sdk); compose()
        verifyAuto(PermissionProbe.requests == listOf(listOf(if (sdk >= 29) FINE else COARSE)), "API$sdk 请求正确旧位置权限")
        PermissionProbe.answer(listOf(if (sdk >= 29) FINE else COARSE)); compose()
        verifyAuto(NearbyVehicle.beginCount == 1, "API$sdk 授权后自动扫描")
    }
    reset(permissions = listOf(FINE), sdk = 26); compose()
    verifyAuto(NearbyVehicle.beginCount == 1 && PermissionProbe.requests.isEmpty(), "旧系统已有精确位置可替代粗略位置")
    reset(permissions = listOf(COARSE), sdk = 30); compose()
    verifyAuto(NearbyVehicle.beginCount == 0 && PermissionProbe.requests == listOf(listOf(FINE)), "API30粗略位置不足以BLE扫描")

    reset(); compose()
    val scan = NearbyVehicle.latest!!
    repeat(10) { compose() }
    verifyAuto(NearbyVehicle.beginCount == 1, "稳定前台只开一次有界扫描")
    val oldCallback = scan.callback!!
    val oldGuard = scan.currentGuard!!
    lifecycle.emit(Lifecycle.Event.ON_PAUSE)
    verifyAuto(!scan.active && !oldGuard(), "暂停事件同步停扫、失效租约")
    lifecycle.emit(Lifecycle.Event.ON_RESUME)
    oldCallback(-20)
    verifyAuto(!oldGuard(), "暂停恢复尚未重组时旧回执仍失效")
    verifyAuto(compose().rssi == null && NearbyVehicle.beginCount == 2, "恢复前台仅启动一次新扫描")
    scan.emit(-61)
    verifyAuto(compose().rssi == -61, "发现结果由现有首页返回状态消费")
    ComposeProbe.advance(59_999)
    verifyAuto(compose().rssi == -61, "发现结果在有效期内保留")
    compose().requestScan(); compose(); scan.emit(-61); compose()
    ComposeProbe.advance(1)
    verifyAuto(compose().rssi == -61, "同RSSI重扫重置有效期")
    ComposeProbe.advance(59_999)
    verifyAuto(compose().rssi == null, "60秒后清理过期发现，不后台轮扫")
    verifyAuto(NearbyVehicle.beginCount == 3, "有效期结束不会自行循环扫描")

    reset(CouiState()); compose()
    update(original); compose()
    verifyAuto(NearbyVehicle.beginCount == 1, "前台空账号经显式登录取得车辆后自动扫描")
    reset(original.copy(responses = emptyMap()), emptyList()); compose()
    verifyAuto(PermissionProbe.requests.isEmpty(), "真实首页目标尚未到达时不提前申请权限")
    update(original); compose()
    verifyAuto(PermissionProbe.requests.size == 1, "有效首页目标到达后自动申请一次权限")
    update(CouiState()); compose()
    PermissionProbe.answer(listOf(SCAN, CONNECT)); compose()
    verifyAuto(NearbyVehicle.beginCount == 0, "退出账号后收到迟到授权不会借旧车开扫")
    reset(); compose()
    val roundTrip = NearbyVehicle.latest!!
    val roundTripCallback = roundTrip.callback!!
    repository.state.value = original.copy(accountEpoch = 99)
    repository.state.value = original
    roundTripCallback(-1)
    verifyAuto(compose().rssi == null, "身份往返且未重组时被关闭的租约仍不能复活")
    for ((label, change) in listOf<Pair<String, (CouiState) -> CouiState>>(
        "账号代次" to { it.copy(accountEpoch = 99) }, "车辆代次" to { it.copy(vehicleEpoch = 99) },
        "当前账号token" to { it.copy(accounts = it.accounts.map { a -> if (a.id == "viewer") a.copy(token = "changed") else a }) },
        "属主UID" to { it.copy(accounts = it.accounts.map { a -> if (a.id == "owner") a.copy(userid = "changed") else a }) },
        "切车" to { it.copy(selectedVin = "VIN-B") }, "退出账号" to { CouiState() },
        "失败首页" to { it.copy(responses = mapOf("vehicle_home" to CouiReply(ok = false))) },
        "广播变化" to { it.copy(responses = mapOf("vehicle_home" to CouiReply(ok = true, data = JSONObject().put("bluetoothAddress", "11:22:33:44:55:66")))) },
    )) {
        reset(); compose(); val active = NearbyVehicle.latest!!; val callback = active.callback!!
        active.emit(-55); compose()
        repository.state.value = change(original)
        verifyAuto(!active.active && active.currentGuard?.invoke() == false, "$label 在仓库更新时主动停扫")
        callback(-10)
        verifyAuto(compose().rssi == null, "$label 不显示旧信号、不接受迟到回执")
    }
    reset(); compose(); val privacyScan = NearbyVehicle.latest!!; val privacyCallback = privacyScan.callback!!
    privacyScan.emit(-60); compose(); hidden = false
    verifyAuto(compose().rssi == null && !privacyScan.active, "显示位置立即清结果并停扫")
    privacyCallback(-10); hidden = true
    verifyAuto(compose().rssi == null, "隐藏位置重开新租约，不继承旧结果")
    privacyCallback(-10)
    verifyAuto(compose().rssi == null, "位置开关往返后旧回执不能复活")
    val finalCallback = privacyScan.callback!!
    ComposeProbe.reset(); finalCallback(-1)
    verifyAuto(privacyScan.currentGuard?.invoke() == false && !privacyScan.active, "卸载页面同步关闭扫描及旧租约")
    println("PASS: $checks nearby automatic permission/lifecycle/identity/TTL assertions; synthetic boundaries, production Kotlin executed")
}
