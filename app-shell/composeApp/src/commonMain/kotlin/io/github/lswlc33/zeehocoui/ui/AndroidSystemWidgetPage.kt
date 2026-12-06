package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Android widget settings forms. This draft never creates a native widget or fabricates its preview. */
@Composable
internal fun AndroidSystemWidgetsPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    var size by remember { mutableIntStateOf(3) }
    var dark by remember { mutableIntStateOf(0) }
    var showName by remember { mutableStateOf(true) }
    var showTime by remember { mutableStateOf(true) }
    var timeMode by remember { mutableIntStateOf(0) }
    var tap by remember { mutableIntStateOf(0) }
    var vehicle by remember(state.accountEpoch, state.vehicleEpoch) { mutableIntStateOf(0) }
    var stats4x4 by remember { mutableStateOf(listOf("today", "last", "duration", "tireFront", "tireRear", "integral")) }
    var stats4x2 by remember { mutableStateOf(listOf("today", "tirePair")) }
    var slot by remember { mutableIntStateOf(-1) }
    val sizes = listOf("1×1", "2×2", "4×2", "4×4")
    val fields = if (size == 3) stats4x4 else if (size == 2) stats4x2 else emptyList()
    CouiPage(title = stringResource(Res.string.asp_coui_widgets), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, overlays = {
            CouiBottomSheet(show = slot >= 0, title = stringResource(Res.string.asp_cws_stat_pick), onDismiss = { slot = -1 }) {
                Text(stringResource(Res.string.asp_cws_stat_swap), style = COUITheme.textStyles.bodyM,
                    color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(16.dp))
                AndroidSystemCard {
                    androidWidgetMetrics.forEach { metric -> item(key = metric.first) {
                        val used = fields.indexOf(metric.first)
                        RadioButtonPreference(title = stringResource(metric.second), selected = used == slot,
                            summary = if (used >= 0 && used != slot) stringResource(Res.string.asp_cws_swap_slot, used + 1) else "",
                            onClick = {
                                if (slot in fields.indices) {
                                    val next = fields.toMutableList()
                                    if (used >= 0) next[used] = next[slot]
                                    next[slot] = metric.first
                                    if (size == 3) stats4x4 = next else stats4x2 = next
                                    feedback.draft()
                                }
                                slot = -1
                            })
                    } }
                }
            }
        }) {
        item("widget_target") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_target))
            AndroidSystemCard {
                item { AndroidSystemDropdown(Res.string.asp_cws_target, listOf(stringResource(Res.string.asp_cws_global)), 0, {}) }
                item { BasicComponent(title = stringResource(Res.string.asp_cws_global_hint)) }
                item { AndroidSystemDropdown(Res.string.asp_cws_preview_size, sizes, size, { size = it; slot = -1; feedback.draft() }) }
            }
        }
        item("widget_preview") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_preview))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(Res.string.asp_widget_preview_unavailable), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    Text(stringResource(Res.string.asp_cws_preview_hint), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    BasicComponent(title = stringResource(Res.string.asp_cws_reload), onClick = feedback.unavailable)
                }
            }
        }
        item("widget_appearance") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_appearance))
            AndroidSystemCard {
                item { AndroidSystemDropdown(Res.string.asp_cs_widget_theme,
                    listOf(Res.string.asp_cs_widget_dark_system, Res.string.asp_cs_widget_dark_light, Res.string.asp_cs_widget_dark_dark, Res.string.asp_cws_theme_white, Res.string.asp_cws_theme_black).map { stringResource(it) },
                    dark, { dark = it; feedback.draft() }) }
                item { SwitchPreference(title = stringResource(Res.string.asp_cs_widget_name), checked = showName, onCheckedChange = { showName = it; feedback.draft() }) }
                item { SwitchPreference(title = stringResource(Res.string.asp_cs_widget_time), checked = showTime, onCheckedChange = { showTime = it; feedback.draft() }) }
                item { AndroidSystemDropdown(Res.string.asp_cws_time_mode, listOf(stringResource(Res.string.asp_cws_time_relative), stringResource(Res.string.asp_cws_time_absolute)), timeMode, { timeMode = it; feedback.draft() }, showTime) }
                item { AndroidSystemDropdown(Res.string.asp_cws_tap, listOf(stringResource(Res.string.asp_cws_tap_open), stringResource(Res.string.asp_cws_tap_refresh)), tap, { tap = it; feedback.draft() }) }
            }
        }
        item("widget_vehicle") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_widget_vehicle))
            AndroidSystemCard {
                item { AndroidSystemDropdown(Res.string.asp_cs_widget_vehicle,
                    listOf(stringResource(Res.string.asp_cs_widget_follow)) + state.vehicles.map { it.name.ifBlank { stringResource(Res.string.asp_cws_unnamed_vehicle) } },
                    vehicle, { vehicle = it; feedback.draft() }) }
                item { BasicComponent(title = stringResource(Res.string.asp_cws_effective_vehicle),
                    summary = (if (vehicle == 0) state.vehicle else state.vehicles.getOrNull(vehicle - 1))?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.asp_cws_no_vehicle)) }
            }
        }
        item("widget_stats") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_stats))
            AndroidSystemCard {
                if (fields.isEmpty()) item { BasicComponent(title = stringResource(Res.string.asp_cws_no_stats)) }
                else {
                    item { BasicComponent(title = stringResource(if (size == 2) Res.string.asp_cws_stats_order_two else Res.string.asp_cws_stats_order_six)) }
                    fields.forEachIndexed { index, metric -> item(key = index) {
                        ArrowPreference(title = stringResource(Res.string.asp_cws_slot, index + 1),
                            summary = androidWidgetMetrics.firstOrNull { it.first == metric }?.let { stringResource(it.second) }.orEmpty(), onClick = { slot = index })
                    } }
                }
            }
        }
        item("widget_wallpaper") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_wallpaper))
            AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_cws_wallpaper_hint)) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cws_system_wallpaper), onClick = feedback.unavailable) }
            }
        }
        item("widget_reset") {
            AndroidSystemCard { item { ArrowPreference(title = stringResource(Res.string.asp_cws_reset_global), onClick = {
                dark = 0; showName = true; showTime = true; timeMode = 0; tap = 0; vehicle = 0
                stats4x4 = listOf("today", "last", "duration", "tireFront", "tireRear", "integral")
                stats4x2 = listOf("today", "tirePair"); feedback.draft()
            }) } }
        }
        item("widget_pin") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_add))
            AndroidSystemCard { sizes.forEach { pinSize -> item(key = pinSize) {
                BasicComponent(title = stringResource(Res.string.asp_cws_add_size, pinSize), summary = stringResource(Res.string.asp_cws_pin_hint), onClick = feedback.unavailable)
            } } }
        }
    }
}

private val androidWidgetMetrics: List<Pair<String, StringResource>> = listOf(
    "today" to Res.string.asp_widget_today_ride,
    "last" to Res.string.asp_widget_last_ride,
    "duration" to Res.string.asp_widget_duration_label,
    "tireFront" to Res.string.asp_widget_front_tire_label,
    "tireRear" to Res.string.asp_widget_rear_tire_label,
    "tirePair" to Res.string.asp_widget_tire_today,
    "integral" to Res.string.asp_widget_integral,
    "total" to Res.string.asp_widget_total_mile_label,
    "voltage" to Res.string.asp_widget_voltage_label,
    "power" to Res.string.asp_widget_power_label,
    "soc" to Res.string.asp_widget_soc_label,
    "current" to Res.string.asp_widget_current_label,
    "chargeState" to Res.string.asp_widget_charge_state_label,
    "fullAt" to Res.string.asp_widget_full_at_label,
    "charged" to Res.string.asp_widget_charged_label,
    "unread" to Res.string.asp_widget_unread_label,
    "tireTempFront" to Res.string.asp_widget_tire_temp_front_label,
    "tireTempRear" to Res.string.asp_widget_tire_temp_rear_label,
    "range" to Res.string.asp_widget_range_label,
    "batteryTemp" to Res.string.asp_widget_battery_temp_label,
    "soh" to Res.string.asp_widget_battery_soh_label,
    "chargeCount" to Res.string.asp_widget_charge_count_label,
    "chargeDays" to Res.string.asp_widget_charge_days_label,
    "chargeKm" to Res.string.asp_widget_charge_km_label,
    "chargeUsed" to Res.string.asp_widget_charge_used_label,
    "per10" to Res.string.asp_widget_per_10_label,
    "remaining" to Res.string.asp_widget_remaining_label,
    "perAh" to Res.string.asp_widget_per_ah_label,
)
