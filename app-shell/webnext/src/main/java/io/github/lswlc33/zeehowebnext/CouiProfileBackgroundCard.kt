package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.CouiProfileSummary.BackgroundIndicator
import io.github.lswlc33.zeehowebnext.HomeSurfaceCard as Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.TagView
import io.github.suqi8.coui.kmp.basic.TagViewDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Alarm
import io.github.suqi8.coui.kmp.icon.extended.Tasks
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun CouiProfileBackgroundCard(
    guard: CouiProfileSummary.GuardSummary,
    tasks: CouiProfileSummary.TaskSummary,
    notifications: CouiProfileSummary.NotificationSummary?,
    notificationsAllowed: Boolean?,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(stringResource(R.string.me_bg_title), style = COUITheme.textStyles.headlineS)
                Text(stringResource(R.string.me_bg_sub), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary)
            }
            CardListGroup {
                item {
                    BackgroundPreference(
                        title = stringResource(R.string.me_bg_guard),
                        summary = guardDetail(guard),
                        icon = painterResource(R.drawable.ic_background_sync),
                        status = CouiProfileSummary.guardIndicator(guard),
                        label = if (guard.status == CouiProfileSummary.GuardStatus.ROOT_ENHANCED) R.string.cps_guard_root
                            else when (guard.runtime) {
                                CouiProfileSummary.Runtime.UNKNOWN -> R.string.cps_guard_unknown_short
                                CouiProfileSummary.Runtime.PAUSED -> R.string.me_bg_chip_off
                                CouiProfileSummary.Runtime.RUNNING -> R.string.cps_guard_running
                                CouiProfileSummary.Runtime.SCHEDULED -> R.string.cps_guard_scheduled
                                CouiProfileSummary.Runtime.STOPPED -> R.string.cs_stopped
                            },
                        enabled = interactive, onClick = { onOpen("background") },
                    )
                }
                item {
                    BackgroundPreference(
                        title = stringResource(R.string.me_bg_tasks),
                        summary = taskDetail(tasks),
                        icon = rememberVectorPainter(COUIIcons.Tasks),
                        status = CouiProfileSummary.taskIndicator(tasks),
                        enabled = interactive, onClick = { onOpen("automation") },
                    )
                }
                item {
                    BackgroundPreference(
                        title = stringResource(R.string.me_bg_notify),
                        summary = notificationDetail(notifications),
                        icon = rememberVectorPainter(COUIIcons.Alarm),
                        status = CouiProfileSummary.notificationIndicator(notifications, notificationsAllowed),
                        enabled = interactive, onClick = { onOpen("notifications") },
                    )
                }
            }
        }
    }
}

@Composable
private fun BackgroundPreference(title: String, summary: String?, icon: Painter, status: BackgroundIndicator, label: Int? = null, enabled: Boolean, onClick: () -> Unit) {
    ArrowPreference(
        title = title,
        summary = summary,
        startAction = { Icon(icon, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary) },
        endActions = { BackgroundStatusTag(status, label) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun BackgroundStatusTag(status: BackgroundIndicator, labelResource: Int?) {
    val colors = COUITheme.colorScheme
    val resource = when (status) {
        BackgroundIndicator.UNKNOWN -> R.string.cf_unknown
        BackgroundIndicator.OFF -> R.string.me_bg_chip_off
        BackgroundIndicator.STOPPED -> R.string.cs_stopped
        BackgroundIndicator.RUNNING -> R.string.cs_running
        BackgroundIndicator.PERIODIC -> R.string.cs_scheduled
        BackgroundIndicator.NEEDS_SETUP -> R.string.cs_stat_unset
        BackgroundIndicator.ENABLED -> R.string.cps_guard_on
        BackgroundIndicator.BLOCKED -> R.string.cs_notify_denied
    }
    val (fill, label) = when (status) {
        BackgroundIndicator.RUNNING, BackgroundIndicator.PERIODIC, BackgroundIndicator.ENABLED ->
            colors.primary.copy(alpha = 0.14f) to colors.primary
        BackgroundIndicator.STOPPED, BackgroundIndicator.NEEDS_SETUP, BackgroundIndicator.BLOCKED ->
            colors.error.copy(alpha = 0.14f) to colors.error
        BackgroundIndicator.UNKNOWN, BackgroundIndicator.OFF ->
            colors.divider.copy(alpha = 0.12f) to colors.labelSecondary
    }
    TagView(
        text = stringResource(labelResource ?: resource),
        shape = CircleShape,
        colors = TagViewDefaults.tagViewColors(containerColor = fill, contentColor = label),
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun guardDetail(summary: CouiProfileSummary.GuardSummary): String? {
    return when {
        summary.unknown == summary.total -> null
        summary.unknown > 0 -> stringResource(R.string.cps_protections_unknown, summary.optimized, summary.total, summary.unknown)
        else -> stringResource(R.string.cps_protections, summary.optimized, summary.total)
    }
}

@Composable
private fun taskDetail(summary: CouiProfileSummary.TaskSummary): String? {
    val context = LocalContext.current
    val separator = stringResource(R.string.cps_time_separator)
    val range = summary.randomRangeMinutes
    fun timesText(times: List<String>) = times.joinToString(separator) { time ->
        if (range == null) time else context.getString(R.string.cu_auto_random_time, time, range)
    }
    return when (summary.status) {
        CouiProfileSummary.TaskStatus.UNKNOWN, CouiProfileSummary.TaskStatus.OFF -> null
        CouiProfileSummary.TaskStatus.NO_SCOPE -> if (summary.presetTimes.isEmpty()) {
            stringResource(R.string.cps_tasks_no_scope)
        } else stringResource(R.string.cps_tasks_preset_no_scope, timesText(summary.presetTimes))
        CouiProfileSummary.TaskStatus.SCHEDULED -> {
            val signs = if (summary.signTimes.isNotEmpty()) {
                stringResource(R.string.cps_tasks_sign, timesText(summary.signTimes))
            } else null
            val tasks = if (summary.taskTimes.isNotEmpty()) {
                stringResource(R.string.cps_tasks_daily, timesText(summary.taskTimes))
            } else null
            listOfNotNull(signs, tasks).joinToString("\n")
        }
    }
}

@Composable
private fun notificationDetail(summary: CouiProfileSummary.NotificationSummary?): String? = when {
    summary == null || summary.total == 0 -> null
    summary.unknown > 0 -> stringResource(R.string.cps_notifications_partial, summary.enabled, summary.total, summary.unknown)
    else -> stringResource(R.string.cps_notifications_count, summary.enabled, summary.total)
}
