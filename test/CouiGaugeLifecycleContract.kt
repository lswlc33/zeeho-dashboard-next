package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.ComposeProbe
import androidx.lifecycle.Lifecycle

/** 合成生命周期与 effect 调度；不代表 Android 界面或真实 BLE 验收。 */
private var assertions = 0
private fun expectGauge(value: Boolean, reason: String) {
    assertions++
    check(value) { "GAUGE_LIFETIME_ASSERT: $reason" }
}

fun main() {
    ComposeProbe.reset()
    val first = Lifecycle()
    val replacement = Lifecycle()
    val foreground = mutableListOf<Boolean>()
    var retired = 0
    var callbackRevision = 0
    fun render(identity: List<Any?>, owner: Lifecycle, revision: Int) {
        ComposeProbe.begin()
        ObserveCouiGaugeLifecycle(identity, owner,
            onResumed = { foreground += it; callbackRevision = revision },
            onRetired = { retired++ },
        )
    }
    val identity = listOf<Any?>(1L, "synthetic-owner", "synthetic-vehicle")
    render(identity, first, 1)
    expectGauge(foreground == listOf(true) && retired == 0, "绑定已在前台的 owner 立即同步状态")
    render(identity, first, 2)
    expectGauge(retired == 0 && foreground.size == 1, "普通重组不重新订阅或清理连接")
    first.emit(Lifecycle.Event.ON_RESUME)
    expectGauge(foreground.size == 1, "绑定回放或重复生命周期通知只交付一次前台状态")
    render(identity, replacement, 3)
    expectGauge(retired == 0 && foreground == listOf(true, true), "同一页面替换前台 owner 保留连接意图与会话")
    val delivered = foreground.size
    first.emit(Lifecycle.Event.ON_PAUSE)
    expectGauge(foreground.size == delivered && retired == 0, "旧 owner 的迟到暂停不再关闭当前会话")
    render(identity, replacement, 4)
    replacement.emit(Lifecycle.Event.ON_PAUSE)
    expectGauge(foreground.last() == false && callbackRevision == 4, "真实暂停立即撤权并使用最新回调")
    replacement.emit(Lifecycle.Event.ON_RESUME)
    expectGauge(foreground.last() && callbackRevision == 4, "真实回前台通知当前会话入口")
    render(listOf(2L, "synthetic-owner", "synthetic-vehicle"), replacement, 5)
    expectGauge(retired == 1, "身份代次变化仍立即退役旧连接")
    ComposeProbe.reset()
    expectGauge(retired == 2, "页面卸载只退役一次会话")
    val afterDispose = foreground.size
    replacement.emit(Lifecycle.Event.ON_PAUSE)
    expectGauge(foreground.size == afterDispose, "卸载后无遗留生命周期观察器")

    val background = Lifecycle().apply { currentState = Lifecycle.State.STARTED }
    render(identity, background, 6)
    expectGauge(!foreground.last(), "换绑到非前台 owner 无需等待后续事件即可撤权")
    ComposeProbe.reset()
    println("COUI 仪表生命周期契约通过：$assertions 项（合成调度，未验真实 BLE）")
}
