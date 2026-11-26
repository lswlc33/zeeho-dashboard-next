package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehowebnext.CouiProfileSummary.BackgroundIndicator

private var checked = 0
private fun <T> expect(actual: T, expected: T, label: String) {
    check(actual == expected) { "$label: expected=$expected, actual=$actual" }
    checked++
}

fun main() {
    val policy = CouiProfileSummary
    val ready = CouiProfileSummary.GuardFacts(
        background = true, running = true, scheduled = false, rootGranted = false,
        notifications = true, batteryIgnoring = true, exactAlarm = true, overlayProtected = true,
    )
    expect(policy.guard(ready).status, CouiProfileSummary.GuardStatus.ON, "全部可检测保护项完成")
    expect(policy.guard(ready.copy(background = false)).status, CouiProfileSummary.GuardStatus.OFF, "后台同步总开关关闭")
    expect(policy.guard(ready.copy(running = false)).status, CouiProfileSummary.GuardStatus.STOPPED, "开关不冒充实际运行")
    expect(policy.guard(ready.copy(running = false, scheduled = true)).runtime, CouiProfileSummary.Runtime.SCHEDULED, "真实排程可作为同步就绪依据")
    expect(policy.guard(ready.copy(running = null, scheduled = true)).status, CouiProfileSummary.GuardStatus.ON, "已核实排程不依赖未知服务")
    expect(policy.guard(ready.copy(running = false, scheduled = null)).status, CouiProfileSummary.GuardStatus.UNKNOWN, "未知排程不能认作运行")
    expect(policy.guard(ready.copy(rootGranted = null)).status, CouiProfileSummary.GuardStatus.UNKNOWN, "授权复核中不能沿用旧授权")
    expect(policy.guard(ready.copy(background = null)).status, CouiProfileSummary.GuardStatus.UNKNOWN, "未知开关不能认作开启")
    expect(policy.guard(CouiProfileSummary.GuardFacts()).status, CouiProfileSummary.GuardStatus.UNKNOWN, "首帧和读取失败不造开启状态")

    for (mask in 0 until 16) {
        val flags = (0 until 4).map { mask and (1 shl it) != 0 }
        val facts = ready.copy(notifications = flags[0], batteryIgnoring = flags[1], exactAlarm = flags[2], overlayProtected = flags[3])
        val summary = policy.guard(facts)
        expect(summary.status, if (mask == 15) CouiProfileSummary.GuardStatus.ON else CouiProfileSummary.GuardStatus.OPTIMIZE, "无 root 保护矩阵 $mask")
        expect(summary.optimized, Integer.bitCount(mask), "真实完成数量 $mask")
        expect(summary.total, 4, "仅统计可检测保护项 $mask")
        expect(summary.unknown, 0, "已知权限无未知项 $mask")
        expect(policy.guard(facts.copy(rootGranted = true)).status, CouiProfileSummary.GuardStatus.ROOT_ENHANCED, "确认 root 后进入增强模式 $mask")
        expect(policy.guard(facts.copy(background = false)).status, CouiProfileSummary.GuardStatus.OFF, "优化项不能替代总开关 $mask")
    }
    val unknownProtections = listOf(
        ready.copy(notifications = null), ready.copy(batteryIgnoring = null),
        ready.copy(exactAlarm = null), ready.copy(overlayProtected = null),
    )
    unknownProtections.forEachIndexed { index, facts ->
        expect(policy.guard(facts).status, CouiProfileSummary.GuardStatus.UNKNOWN, "任一保护项未知不显示开启 $index")
        expect(policy.guard(facts).unknown, 1, "未知数量 $index")
        expect(policy.guard(facts).optimized, 3, "未知不计入完成 $index")
    }
    val rootPaused = policy.guard(ready.copy(rootGranted = true, background = false, running = false))
    expect(rootPaused.status, CouiProfileSummary.GuardStatus.ROOT_ENHANCED, "已确认 root 模式独立于业务开关")
    expect(rootPaused.runtime, CouiProfileSummary.Runtime.PAUSED, "root 不冒充同步运行")
    expect(policy.guard(ready.copy(rootGranted = true, running = false)).runtime, CouiProfileSummary.Runtime.STOPPED, "root 离线业务仍如实报告")

    val both = policy.tasks(true, listOf("09:00"), listOf("09:00"))
    expect(both.status, CouiProfileSummary.TaskStatus.SCHEDULED, "生产单一全局时间")
    expect(both.signTimes, listOf("09:00"), "签到单独标注")
    expect(both.taskTimes, listOf("09:00"), "每日任务单独标注")
    val multiple = policy.tasks(true, listOf("21:30", "9:5", "09:05", "00:00"), listOf("12:00", "23:59"))
    expect(multiple.signTimes, listOf("00:00", "09:05", "21:30"), "多预设规范化去重并排序")
    expect(multiple.taskTimes, listOf("12:00", "23:59"), "两类预设保持独立")
    expect(policy.tasks(true, listOf("08:00")).taskTimes, emptyList(), "仅签到不补造每日任务")
    expect(policy.tasks(true, taskTimes = listOf("22:00")).signTimes, emptyList(), "仅任务不补造签到")
    expect(policy.tasks(false, listOf("08:00"), listOf("20:00")).status, CouiProfileSummary.TaskStatus.OFF, "关闭时不显示执行时间")
    expect(policy.tasks(false, listOf("08:00")).signTimes, emptyList(), "关闭时清除已排时间语义")
    expect(policy.tasks(null, listOf("08:00")).status, CouiProfileSummary.TaskStatus.UNKNOWN, "未知任务配置")
    expect(policy.tasks(true).status, CouiProfileSummary.TaskStatus.NO_SCOPE, "无参与范围不假称已排程")
    val noScope = policy.tasks(true, presetTimes = listOf("09:00"))
    expect(noScope.status, CouiProfileSummary.TaskStatus.NO_SCOPE, "无参与账号")
    expect(noScope.presetTimes, listOf("09:00"), "无参与账号仍保留实际预设时间")
    for (invalid in listOf("24:00", "12:60", "-1:00", "", "morning", "09:00,12:00", "9:00:00")) {
        expect(policy.tasks(true, listOf(invalid)).status, CouiProfileSummary.TaskStatus.UNKNOWN, "无效时间不造默认 $invalid")
    }

    expect(policy.notifications(null), null, "通知配置读取失败保留未知")
    expect(policy.notifications(List(13) { false })?.enabled, 0, "所有分组关闭为零")
    expect(policy.notifications(List(13) { true })?.enabled, 13, "所有分组实际开启数量")
    val mixed = policy.notifications(listOf(true, false, true, null))!!
    expect(mixed.enabled, 2, "按实际逐组值计数")
    expect(mixed.total, 4, "总数不写死")
    expect(mixed.unknown, 1, "读失败的分组不当成开启")
    expect(policy.notifications(List(17) { true })?.enabled, 17, "新分组自动纳入统计")

    expect(policy.guardIndicator(policy.guard(ready)), BackgroundIndicator.RUNNING, "服务实际运行")
    expect(policy.guardIndicator(policy.guard(ready.copy(rootGranted = true, running = false))), BackgroundIndicator.STOPPED, "root 授权不冒充服务运行")
    expect(policy.guardIndicator(policy.guard(ready.copy(rootGranted = true, background = false))), BackgroundIndicator.OFF, "root 授权不覆盖关闭状态")
    expect(policy.guardIndicator(policy.guard(ready.copy(running = false, scheduled = true))), BackgroundIndicator.PERIODIC, "周期排程不冒充服务运行")
    expect(policy.guardIndicator(policy.guard(ready.copy(running = false, scheduled = null))), BackgroundIndicator.UNKNOWN, "排程未知不能显示已开启")
    expect(policy.taskIndicator(both), BackgroundIndicator.ENABLED, "时间和参与范围只证实配置，不证实运行")
    expect(policy.taskIndicator(noScope), BackgroundIndicator.NEEDS_SETUP, "只有预设时间，没有参与范围")
    expect(policy.taskIndicator(policy.tasks(false)), BackgroundIndicator.OFF, "自动任务关闭")
    expect(policy.taskIndicator(policy.tasks(null)), BackgroundIndicator.UNKNOWN, "任务配置未确认")
    expect(policy.notificationIndicator(mixed, false), BackgroundIndicator.BLOCKED, "分组开启不能覆盖系统权限")
    expect(policy.notificationIndicator(mixed, null), BackgroundIndicator.UNKNOWN, "系统权限未知不能显示已启用")
    expect(policy.notificationIndicator(mixed, true), BackgroundIndicator.ENABLED, "权限已确认且有分组开启")
    expect(policy.notificationIndicator(policy.notifications(listOf(false, false)), true), BackgroundIndicator.OFF, "权限不等于打开任何通知")
    expect(policy.notificationIndicator(policy.notifications(listOf(false, null)), true), BackgroundIndicator.UNKNOWN, "分组读取不全不能判定全部关闭")
    expect(policy.notificationIndicator(null, true), BackgroundIndicator.UNKNOWN, "分组尚未读取")
    expect(policy.notificationIndicator(null, false), BackgroundIndicator.BLOCKED, "系统禁用是独立的确定事实")
    println("PASS Profile 生产纯策略：$checked 项断言（保护组合、root、未知态、多时间与通知数量）")
}
