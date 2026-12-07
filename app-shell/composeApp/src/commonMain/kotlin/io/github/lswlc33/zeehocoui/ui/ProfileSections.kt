package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

/** Same heading, card and native battery-pair position as Android's original profile. */
@Composable
internal fun ProfileBatteryCard(
    onOpen: (String) -> Unit,
    readOnly: Boolean,
    values: @Composable () -> Unit,
    cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit,
) {
    cardSurface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().clickable(enabled = !readOnly) { onOpen("battery_history") }.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Text(stringResource(Res.string.profile_shared_battery), Modifier.weight(1f), style = COUITheme.textStyles.headlineS)
                Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary)
            }
            // A host may replace the unknown pair with locally derived capacity/manual nominal readings.
            values()
        }
    }
}

/** Preserve both original labels even when the host has no local battery analysis. */
@Composable
internal fun ProfileUnknownBatteryPair() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ProfileUnknownBatteryStat(stringResource(Res.string.profile_shared_battery_health), "%", Modifier.weight(1f))
        ProfileUnknownBatteryStat(stringResource(Res.string.profile_shared_battery_capacity), "Ah", Modifier.weight(1f))
    }
}

/** Exact Android first-run display only; never used for a real account or stored reading. */
@Composable
internal fun ProfileFirstRunBatteryPair() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ProfileUnknownBatteryStat(stringResource(Res.string.profile_shared_battery_health), "%", Modifier.weight(1f), "96.5")
        ProfileUnknownBatteryStat(stringResource(Res.string.profile_shared_battery_capacity), "Ah", Modifier.weight(1f), "38.6")
    }
}

@Composable
private fun ProfileUnknownBatteryStat(label: String, unit: String, modifier: Modifier = Modifier, value: String = "—") {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = COUITheme.textStyles.headlineS, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            Text(unit, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.padding(start = 3.dp, bottom = 2.dp))
        }
    }
}

@Composable
internal fun ProfileVehicleCard(vehicle: ProfileVehicleModel,
    cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit) {
    cardSurface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                Text(stringResource(Res.string.profile_shared_vehicle), style = COUITheme.textStyles.headlineS)
                if (vehicle.name.isNotBlank() && vehicle.name != vehicle.vin) Text(vehicle.name,
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            CardListGroup {
                item { ProfileProperty(stringResource(Res.string.profile_shared_model), vehicle.model, COUIIcons.GridView) }
                item { ProfileProperty(stringResource(Res.string.profile_shared_vin), vehicle.vin, COUIIcons.Scan) }
                item { ProfileProperty(stringResource(Res.string.profile_shared_cloud_box), vehicle.cloudBoxVersion, COUIIcons.CloudFill) }
                item { ProfileProperty(stringResource(Res.string.profile_shared_activated), vehicle.activationDate, COUIIcons.Months) }
            }
        }
    }
}

@Composable
private fun ProfileProperty(title: String, value: String, icon: ImageVector) {
    BasicComponent(title = title,
        startAction = { Icon(icon, null, Modifier.size(24.dp)) },
        endActions = { ProfileTrailingValue(value.ifBlank { stringResource(Res.string.profile_shared_unavailable) }) })
}

@Composable
internal fun ProfileTrailingValue(value: String) {
    // Preference endActions are queried for intrinsic width. A subcomposed
    // BoxWithConstraints cannot answer that query, even inside an offscreen pager page.
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val width = (windowWidth.coerceAtLeast(240.dp) * 0.45f).coerceAtMost(240.dp)
    Text(value, modifier = Modifier.widthIn(max = width),
        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
        textAlign = TextAlign.End)
}

@Composable
internal fun ProfileBackgroundCard(model: ProfileBackgroundModel, onOpen: (String) -> Unit,
    readOnly: Boolean, cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit) {
    cardSurface(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(stringResource(Res.string.profile_shared_background), style = COUITheme.textStyles.headlineS)
                Text(stringResource(Res.string.profile_shared_background_summary), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary)
            }
            CardListGroup {
                item { ProfileBackgroundPreference(stringResource(Res.string.profile_shared_guard),
                    profileGuardDetail(model), ProfileBackgroundSync, model.guard, !readOnly,
                    if (model.rootEnhanced) "ROOT" else if (model.guard == ProfileBackgroundIndicator.UNKNOWN)
                        stringResource(Res.string.profile_shared_guard_unknown) else null) { onOpen("background") } }
                item { ProfileBackgroundPreference(stringResource(Res.string.profile_shared_daily_tasks),
                    profileTaskDetail(model), COUIIcons.Tasks, model.tasks, !readOnly) { onOpen("automation") } }
                item { ProfileBackgroundPreference(stringResource(Res.string.profile_shared_notifications),
                    profileNotificationDetail(model), COUIIcons.Alarm, model.notifications, !readOnly) { onOpen("notifications") } }
            }
        }
    }
}

@Composable
private fun ProfileBackgroundPreference(title: String, summary: String?, icon: ImageVector,
    status: ProfileBackgroundIndicator, enabled: Boolean, label: String? = null, onClick: () -> Unit) {
    ArrowPreference(title = title, summary = summary,
        startAction = { Icon(icon, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary) },
        endActions = { ProfileBackgroundStatus(status, label) }, enabled = enabled, onClick = onClick)
}

@Composable
private fun ProfileBackgroundStatus(status: ProfileBackgroundIndicator, label: String?) {
    val colors = COUITheme.colorScheme
    val text = label ?: stringResource(when (status) {
        ProfileBackgroundIndicator.UNKNOWN -> Res.string.profile_shared_unknown
        ProfileBackgroundIndicator.OFF -> Res.string.profile_shared_off
        ProfileBackgroundIndicator.STOPPED -> Res.string.profile_shared_stopped
        ProfileBackgroundIndicator.RUNNING -> Res.string.profile_shared_running
        ProfileBackgroundIndicator.PERIODIC -> Res.string.profile_shared_scheduled
        ProfileBackgroundIndicator.NEEDS_SETUP -> Res.string.profile_shared_unset
        ProfileBackgroundIndicator.ENABLED -> Res.string.profile_shared_enabled
        ProfileBackgroundIndicator.BLOCKED -> Res.string.profile_shared_blocked
    })
    val (fill, foreground) = when (status) {
        ProfileBackgroundIndicator.RUNNING, ProfileBackgroundIndicator.PERIODIC, ProfileBackgroundIndicator.ENABLED -> colors.primary.copy(alpha = 0.14f) to colors.primary
        ProfileBackgroundIndicator.STOPPED, ProfileBackgroundIndicator.NEEDS_SETUP, ProfileBackgroundIndicator.BLOCKED -> colors.error.copy(alpha = 0.14f) to colors.error
        ProfileBackgroundIndicator.UNKNOWN, ProfileBackgroundIndicator.OFF -> colors.divider.copy(alpha = 0.12f) to colors.labelSecondary
    }
    TagView(text = text, shape = CircleShape,
        colors = TagViewDefaults.tagViewColors(containerColor = fill, contentColor = foreground),
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp))
}

@Composable
private fun profileGuardDetail(model: ProfileBackgroundModel): String? = when {
    model.protectionTotal == 0 || model.protectionUnknown == model.protectionTotal -> null
    model.protectionUnknown > 0 -> stringResource(Res.string.profile_shared_protections_unknown,
        model.optimized, model.protectionTotal, model.protectionUnknown)
    else -> stringResource(Res.string.profile_shared_protections, model.optimized, model.protectionTotal)
}

@Composable
private fun profileTaskDetail(model: ProfileBackgroundModel): String? {
    val separator = stringResource(Res.string.profile_shared_time_separator)
    fun times(values: List<String>) = values.joinToString(separator)
    val range = model.randomRangeMinutes
    val signs = mutableListOf<String>()
    val tasks = mutableListOf<String>()
    val presets = mutableListOf<String>()
    for (time in model.signTimes) signs += if (range == null) time else stringResource(Res.string.profile_shared_random_time, time, range)
    for (time in model.taskTimes) tasks += if (range == null) time else stringResource(Res.string.profile_shared_random_time, time, range)
    for (time in model.presetTimes) presets += if (range == null) time else stringResource(Res.string.profile_shared_random_time, time, range)
    val signTimes = times(signs)
    val taskTimes = times(tasks)
    return when (model.tasks) {
        ProfileBackgroundIndicator.NEEDS_SETUP -> if (model.presetTimes.isEmpty()) stringResource(Res.string.profile_shared_no_task_accounts)
            else stringResource(Res.string.profile_shared_task_presets, times(presets))
        ProfileBackgroundIndicator.ENABLED -> listOfNotNull(
            signTimes.takeIf { it.isNotBlank() }?.let { stringResource(Res.string.profile_shared_sign_schedule, it) },
            taskTimes.takeIf { it.isNotBlank() }?.let { stringResource(Res.string.profile_shared_task_schedule, it) },
        ).joinToString("\n").takeIf { it.isNotBlank() }
        else -> null
    }
}

@Composable
private fun profileNotificationDetail(model: ProfileBackgroundModel): String? = when {
    model.notificationTotal == 0 -> null
    model.notificationUnknown > 0 -> stringResource(Res.string.profile_shared_notification_partial,
        model.notificationEnabled, model.notificationTotal, model.notificationUnknown)
    else -> stringResource(Res.string.profile_shared_notification_count, model.notificationEnabled, model.notificationTotal)
}

private val ProfileBackgroundSync: ImageVector by lazy {
    ImageVector.Builder(name = "ProfileBackgroundSync", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f).apply {
        addPath(pathData = addPathNodes("M12,4a8,8 0,0 1,7.45 5H22l-4,4 -4,-4h3.25A6,6 0,0 0,6.4 7.1L4.95,5.65A7.97,7.97 0,0 1,12 4zM6,11l4,4H6.75A6,6 0,0 0,17.6 16.9l1.45,1.45A8,8 0,0 1,4.55 15H2z"), fill = SolidColor(Color.Black))
    }.build()
}
