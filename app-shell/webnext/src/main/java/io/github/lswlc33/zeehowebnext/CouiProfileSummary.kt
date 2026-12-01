package io.github.lswlc33.zeehowebnext

/** 「我的」页摘要的纯策略。null 表示事实未取得，不能折算为已授权或已开启。 */
internal object CouiProfileSummary {
    enum class GuardStatus { UNKNOWN, OFF, STOPPED, ROOT_ENHANCED, OPTIMIZE, ON }
    enum class Runtime { UNKNOWN, PAUSED, RUNNING, SCHEDULED, STOPPED }
    enum class TaskStatus { UNKNOWN, OFF, NO_SCOPE, SCHEDULED }
    enum class BackgroundIndicator { UNKNOWN, OFF, STOPPED, RUNNING, PERIODIC, NEEDS_SETUP, ENABLED, BLOCKED }

    fun guardIndicator(summary: GuardSummary): BackgroundIndicator = when (summary.runtime) {
        Runtime.UNKNOWN -> BackgroundIndicator.UNKNOWN
        Runtime.PAUSED -> BackgroundIndicator.OFF
        Runtime.RUNNING -> BackgroundIndicator.RUNNING
        Runtime.SCHEDULED -> BackgroundIndicator.PERIODIC
        Runtime.STOPPED -> BackgroundIndicator.STOPPED
    }

    fun taskIndicator(summary: TaskSummary): BackgroundIndicator = when (summary.status) {
        TaskStatus.UNKNOWN -> BackgroundIndicator.UNKNOWN
        TaskStatus.OFF -> BackgroundIndicator.OFF
        TaskStatus.NO_SCOPE -> BackgroundIndicator.NEEDS_SETUP
        TaskStatus.SCHEDULED -> BackgroundIndicator.ENABLED
    }

    fun notificationIndicator(summary: NotificationSummary?, allowed: Boolean?): BackgroundIndicator = when {
        allowed == false -> BackgroundIndicator.BLOCKED
        summary == null || summary.total == 0 -> BackgroundIndicator.UNKNOWN
        summary.enabled == 0 && summary.unknown == 0 -> BackgroundIndicator.OFF
        allowed == true && summary.enabled > 0 -> BackgroundIndicator.ENABLED
        else -> BackgroundIndicator.UNKNOWN
    }

    data class GuardFacts(
        val background: Boolean? = null,
        val running: Boolean? = null,
        val scheduled: Boolean? = null,
        val rootGranted: Boolean? = null,
        val notifications: Boolean? = null,
        val batteryIgnoring: Boolean? = null,
        val exactAlarm: Boolean? = null,
        val overlayProtected: Boolean? = null,
    )

    data class GuardSummary(
        val status: GuardStatus,
        val runtime: Runtime,
        val optimized: Int,
        val total: Int,
        val unknown: Int,
    )

    fun guard(facts: GuardFacts): GuardSummary {
        // 仅统计系统页能够核实的四项；厂商自启动和最近任务锁定没有可靠读取 API。
        val protections = listOf(facts.notifications, facts.batteryIgnoring, facts.exactAlarm, facts.overlayProtected)
        val runtime = when {
            facts.background == false -> Runtime.PAUSED
            facts.background == null -> Runtime.UNKNOWN
            facts.running == true -> Runtime.RUNNING
            facts.scheduled == true -> Runtime.SCHEDULED
            facts.running == null || facts.scheduled == null -> Runtime.UNKNOWN
            else -> Runtime.STOPPED
        }
        val status = when {
            // 已确认的授权表示 root 模式，不冒充监督器在线；实际同步情况仍独立呈现。
            facts.rootGranted == true -> GuardStatus.ROOT_ENHANCED
            facts.background == false -> GuardStatus.OFF
            facts.background == null || facts.rootGranted == null -> GuardStatus.UNKNOWN
            runtime == Runtime.STOPPED -> GuardStatus.STOPPED
            runtime == Runtime.UNKNOWN || protections.any { it == null } -> GuardStatus.UNKNOWN
            protections.all { it == true } -> GuardStatus.ON
            else -> GuardStatus.OPTIMIZE
        }
        return GuardSummary(status, runtime, protections.count { it == true }, protections.size, protections.count { it == null })
    }

    data class TaskSummary(
        val status: TaskStatus,
        val signTimes: List<String> = emptyList(),
        val taskTimes: List<String> = emptyList(),
        val presetTimes: List<String> = emptyList(),
        val randomRangeMinutes: Int? = null,
    )

    /** 两类任务独立归组，支持多个预设；只整理已经读取到的时间，不补造默认时间。 */
    fun tasks(
        enabled: Boolean?,
        signTimes: List<String> = emptyList(),
        taskTimes: List<String> = emptyList(),
        presetTimes: List<String> = signTimes + taskTimes,
    ): TaskSummary {
        if (enabled == null) return TaskSummary(TaskStatus.UNKNOWN)
        if (!enabled) return TaskSummary(TaskStatus.OFF)
        fun normalize(times: List<String>): List<String>? {
            val result = mutableListOf<String>()
            for (time in times) {
                if (!time.matches(Regex("[0-9]{1,2}:[0-9]{1,2}"))) return null
                val (hour, minute) = time.split(":").map(String::toInt)
                if (hour !in 0..23 || minute !in 0..59) return null
                result += hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
            }
            return result.distinct().sorted()
        }
        val signs = normalize(signTimes) ?: return TaskSummary(TaskStatus.UNKNOWN)
        val tasks = normalize(taskTimes) ?: return TaskSummary(TaskStatus.UNKNOWN)
        val presets = normalize(presetTimes) ?: return TaskSummary(TaskStatus.UNKNOWN)
        if (signs.isEmpty() && tasks.isEmpty()) return TaskSummary(TaskStatus.NO_SCOPE, presetTimes = presets)
        return TaskSummary(TaskStatus.SCHEDULED, signs, tasks, presets)
    }

    data class NotificationSummary(val enabled: Int, val total: Int, val unknown: Int)

    /** 统计设置分组本身，不能把系统通知权限当作全部分组的开关。 */
    fun notifications(groups: List<Boolean?>?): NotificationSummary? = groups?.let {
        NotificationSummary(it.count { on -> on == true }, it.size, it.count { on -> on == null })
    }
}
