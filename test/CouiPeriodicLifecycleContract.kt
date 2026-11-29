package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.ComposeProbe
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CompletableDeferred

/** 合成生命周期、定时器和连接替身；不执行真实蓝牙、VPN、投屏或账号操作。 */
private var checks = 0
private fun expectPeriodic(value: Boolean, reason: String) {
    checks++
    check(value) { "PERIODIC_ASSERT: $reason" }
}
private fun owner(state: Lifecycle.State = Lifecycle.State.RESUMED) =
    LifecycleOwner(Lifecycle().apply { currentState = state })

private fun polling() {
    ComposeProbe.reset()
    val first = owner()
    val calls = mutableListOf<String>()
    fun frame(held: LifecycleOwner = first, label: String = "current") {
        ComposeProbe.begin()
        CouiPagePolling(1000, held.lifecycle) { calls += "$label:$it" }
    }
    frame(label = "first")
    expectPeriodic(calls == listOf("first:0"), "前台绑定立即读取状态")
    ComposeProbe.advance(500)
    frame(label = "latest")
    expectPeriodic(calls.size == 1, "普通重组不重启轮询或反复立即读取")
    ComposeProbe.advance(500)
    expectPeriodic(calls.last() == "latest:1", "后续周期使用最新回调而非旧页面快照")
    first.lifecycle.emit(Lifecycle.Event.ON_PAUSE)
    frame(label = "paused-visible")
    expectPeriodic(calls.size == 2, "仍可见的系统弹窗暂停不会重启轮询")
    ComposeProbe.advance(1000)
    expectPeriodic(calls.last() == "paused-visible:2", "可见的 STARTED 页面保持观察")
    first.lifecycle.emit(Lifecycle.Event.ON_STOP)
    val stopped = calls.size
    ComposeProbe.advance(1000)
    expectPeriodic(calls.size == stopped, "后台没有重组机会也必须立即停止下一次轮询")
    frame()
    repeat(5) { ComposeProbe.advance(1000) }
    expectPeriodic(calls.size == stopped, "页面不可见后不再按秒读文件或系统状态")
    first.lifecycle.emit(Lifecycle.Event.ON_START)
    expectPeriodic(calls.last() == "current:0" && calls.size == stopped + 1, "回到可见状态立即补读，不等待重组或下一周期")
    frame(label = "return")
    val replacement = owner()
    frame(replacement, "replacement")
    expectPeriodic(calls.last() == "replacement:0", "换绑 owner 后建立一条当前轮询")
    val beforeOldCallback = calls.size
    first.lifecycle.emit(Lifecycle.Event.ON_STOP)
    frame(replacement, "still-current")
    expectPeriodic(calls.size == beforeOldCallback, "退役 owner 的迟到事件不能重启或暂停当前轮询")
    ComposeProbe.advance(1000)
    expectPeriodic(calls.last() == "still-current:1" && calls.size == beforeOldCallback + 1, "换绑后没有两条定时器重复执行")
    ComposeProbe.reset()
    val afterDispose = calls.size
    repeat(3) { ComposeProbe.advance(1000) }
    expectPeriodic(calls.size == afterDispose, "页面卸载完整取消定时器")

    val hidden = owner(Lifecycle.State.CREATED)
    frame(hidden, "hidden")
    expectPeriodic(calls.size == afterDispose, "初始不可见时不发起界面轮询")
    hidden.lifecycle.emit(Lifecycle.Event.ON_START)
    expectPeriodic(calls.size == afterDispose + 1 && calls.last() == "hidden:0", "首次变为可见时无需重组立即读取")
    frame(hidden, "shown")
    ComposeProbe.reset()
}

private fun pendingRead() {
    ComposeProbe.reset()
    val held = owner()
    val gate = CompletableDeferred<Unit>()
    var entered = 0
    var completed = 0
    fun frame() {
        ComposeProbe.begin()
        CouiPagePolling(1000, held.lifecycle) { entered++; gate.await(); completed++ }
    }
    frame()
    expectPeriodic(entered == 1 && completed == 0, "异步读取尚未返回")
    held.lifecycle.emit(Lifecycle.Event.ON_STOP)
    gate.complete(Unit)
    expectPeriodic(completed == 0, "没有重组时退到后台也丢弃已取消读取的迟到结果")
    frame()
    held.lifecycle.emit(Lifecycle.Event.ON_START)
    frame()
    expectPeriodic(entered == 2 && completed == 1, "回前台只使用新一轮读取")
    ComposeProbe.reset()
}

private fun externalLifetime() {
    ComposeProbe.reset()
    ExternalDeviceController.created = 0
    val repository = CouiRepository(CouiState())
    var heldState = repository.state.value
    val first = owner()
    fun frame(held: LifecycleOwner = first): ExternalDeviceController {
        LocalLifecycleOwner.current = held
        ComposeProbe.begin()
        return rememberCouiExternalDeviceController(heldState, repository)
    }
    val connected = frame()
    expectPeriodic(connected.foreground && !connected.closed, "外设控制器前台可用")
    expectPeriodic(frame() === connected && connected.closes == 0, "重组复用当前外设会话")
    val replacement = owner()
    expectPeriodic(frame(replacement) === connected && !connected.closed, "owner 换绑不能永久关闭仍被记忆的控制器")
    first.lifecycle.emit(Lifecycle.Event.ON_STOP)
    expectPeriodic(connected.foreground && connected.closes == 0, "旧 owner 迟到停止不能影响当前外设")
    replacement.lifecycle.emit(Lifecycle.Event.ON_STOP)
    expectPeriodic(!connected.foreground && !connected.closed, "退后台只暂停连接能力，保留控制器供恢复")
    replacement.lifecycle.emit(Lifecycle.Event.ON_START)
    expectPeriodic(connected.foreground && connected.closes == 0, "回到前台仍可复用未退役控制器")
    heldState = CouiState(identity = 2, accountEpoch = 2, vehicleEpoch = 2)
    repository.state.value = heldState
    val next = frame(replacement)
    expectPeriodic(next !== connected && connected.closes == 1 && next.foreground, "身份切换关闭旧对象并建立新对象")
    expectPeriodic(ExternalDeviceController.created == 2, "换绑或定时刷新不额外创建连接对象")
    ComposeProbe.reset()
    expectPeriodic(next.closes == 1 && connected.closes == 1, "页面卸载各控制器只清理一次")
}

private fun foregroundRefresh() {
    ComposeProbe.reset()
    val held = owner()
    LocalLifecycleOwner.current = held
    val repository = CouiRepository(CouiState())
    fun frame() {
        ComposeProbe.begin()
        CouiForegroundRefresh(repository, repository.state.value)
    }
    frame(); frame()
    expectPeriodic(repository.initializes == 1 && repository.refreshes == 1, "前台初始化一次并立即同步")
    frame()
    expectPeriodic(repository.refreshes == 1, "普通重组不会重复刷新")
    held.lifecycle.emit(Lifecycle.Event.ON_STOP)
    ComposeProbe.advance(90_000)
    expectPeriodic(repository.refreshes == 1, "后台期间不执行页面车况请求")
    held.lifecycle.emit(Lifecycle.Event.ON_START)
    expectPeriodic(repository.refreshes == 2, "通知、桌面或最近任务返回后立即同步")
    ComposeProbe.advance(30_000)
    expectPeriodic(repository.refreshes == 3, "可见期间维持三十秒刷新")
    repository.state.value = repository.state.value.copy(vehicleEpoch = 2)
    frame()
    expectPeriodic(repository.refreshes == 4, "换车立即切换轮询身份")
    held.lifecycle.emit(Lifecycle.Event.ON_PAUSE)
    held.lifecycle.emit(Lifecycle.Event.ON_RESUME)
    expectPeriodic(repository.refreshes == 4, "仍可见的短暂暂停不重复刷新")
    ComposeProbe.reset()
    val empty = CouiRepository(CouiState(account = null))
    ComposeProbe.begin(); CouiForegroundRefresh(empty, empty.state.value)
    ComposeProbe.begin(); CouiForegroundRefresh(empty, empty.state.value)
    expectPeriodic(empty.initializes == 1 && empty.refreshes == 0, "首次空账号不请求车况")
    ComposeProbe.reset()
}

private fun settingsSync() {
    ComposeProbe.reset()
    var state = CouiState(updatedAt = 1, responses = mapOf(
        "vehicle_set_items" to CouiReply(value = 1), "vehicle_set_info" to CouiReply(value = 1)))
    val applied = mutableListOf<Int>()
    fun frame(blocked: Boolean = false) {
        ComposeProbe.begin()
        CouiVehicleSettingsSync(state, blocked) { _, info, _, _ -> applied += info.value }
    }
    frame()
    expectPeriodic(applied == listOf(1), "车辆设置接收已经完成的全局快照")
    state = state.copy(updatedAt = 2, responses = state.responses + ("vehicle_set_info" to CouiReply(value = 2)))
    frame(true)
    expectPeriodic(applied == listOf(1), "编辑、确认或写入期间不覆盖页面值")
    frame()
    expectPeriodic(applied == listOf(1, 2), "编辑结束后补用最新快照")
    frame()
    expectPeriodic(applied.size == 2, "普通重组不重复应用设置")
    state = state.copy(updatedAt = 0, responses = emptyMap(), vehicleEpoch = 2)
    frame()
    expectPeriodic(applied.size == 2, "切车后的未完成快照不能借用旧设置")
    ComposeProbe.reset()
}

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "polling" -> { polling(); pendingRead() }
        "external" -> externalLifetime()
        else -> { polling(); pendingRead(); externalLifetime(); foregroundRefresh(); settingsSync() }
    }
    println("COUI 周期观察/外设生命周期契约通过：$checks 项（合成调度；未验真实设备）")
}
