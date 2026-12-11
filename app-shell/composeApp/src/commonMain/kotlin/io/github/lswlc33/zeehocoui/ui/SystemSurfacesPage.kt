package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesResult
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SystemSurfacesPage(controller: SystemSurfacesController, app: AppState, onBack: () -> Unit) {
    val state by controller.state.collectAsState()
    val snackbar = remember(controller, app.accountEpoch, app.vehicleEpoch) { SnackbarHostState() }
    val task = rememberUiTask(snackbar)
    val scope = rememberCoroutineScope()
    var reportedError by remember(snackbar) { mutableStateOf("") }
    fun runAction(notifySuccess: Boolean = true, action: suspend () -> SystemSurfacesResult) {
        val identity = controller.repository.captureFeatureIdentity()
        task.run {
            val result = try { action() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { SystemSurfacesResult(false, "SURFACE_HOST_ERROR") }
            if (!controller.repository.featureIdentityCurrent(identity)) return@run
            // 事务也会发布 errorCode；由返回结果统一报告本次反馈，
            // 包括相同错误的重试，以及未更新控制器状态的刷新失败。
            reportedError = controller.state.value.errorCode
            val message = if (!result.ok) Res.string.widget_error else if (notifySuccess) Res.string.sys_done else null
            if (message != null) scope.launch { snackbar.showSnackbar(getString(message)) }
        }
    }
    LaunchedEffect(controller, snackbar, state.errorCode, task.busy) {
        if (task.busy) return@LaunchedEffect
        val error = controller.state.value.errorCode
        if (error.isEmpty()) reportedError = ""
        else if (error != "CANCELLED" && error != reportedError) {
            reportedError = error
            snackbar.showSnackbar(getString(Res.string.widget_error))
        }
    }
    var consent by remember { mutableStateOf("") }
    var consentEpoch by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    val busy = task.busy || state.busy
    val canShare = app.accountsLoaded && app.vehicle != null && state.supported
    LaunchedEffect(controller) { runAction(notifySuccess = false) { controller.synchronize() } }
    LaunchedEffect(app.accountEpoch, app.vehicleEpoch) { consent = ""; consentEpoch = null }
    fun requestConsent(kind: String) {
        consentEpoch = app.accountEpoch to app.vehicleEpoch
        consent = kind
    }
    fun presentation(
        vehicle: Boolean = state.liveVehicle, charging: Boolean = state.liveCharging,
        name: Boolean = state.showName, time: Boolean = state.showTime,
        dark: Int = state.darkMode, stats: List<String> = state.stats, hidden: Boolean = state.statsHidden,
    ) { runAction { controller.setPresentation(vehicle, charging, name, time, dark, stats, hidden) } }
    CouiPage(
        title = stringResource(Res.string.widget_title), onBack = onBack, snackbarHostState = snackbar,
        overlays = {
            CouiOverlayDialog(
                show = consent.isNotEmpty(),
                title = stringResource(if (consent == "background") Res.string.widget_background_confirm else Res.string.widget_enable_confirm),
                summary = stringResource(if (consent == "background") Res.string.widget_background_body else Res.string.widget_enable_body),
                onDismissRequest = { consent = "" },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { consent = "" },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm), recommended = true) {
                        val approved = consent
                        val expected = consentEpoch ?: return@DialogButtonBarAction
                        consent = ""
                        consentEpoch = null
                        runAction {
                            if (approved == "background") controller.setBackgroundRefresh(true, credentialApproved = true, expectedAccountEpoch = expected.first, expectedVehicleEpoch = expected.second)
                            else controller.setEnabled(true, expectedAccountEpoch = expected.first, expectedVehicleEpoch = expected.second)
                        }
                    },
                )
            }
        },
    ) {
        item {
            RowsCard {
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_enable), summary = stringResource(Res.string.widget_enable_hint),
                        endActions = {
                            Switch(checked = state.enabled, enabled = !busy && (canShare || state.enabled), onCheckedChange = { checked ->
                                if (checked) requestConsent("sharing") else runAction { controller.setEnabled(false) }
                            })
                        },
                    )
                }
                if (!canShare) item { BasicComponent(title = stringResource(Res.string.widget_needs_vehicle)) }
                item { BasicComponent(title = stringResource(Res.string.ios_vehicles), summary = app.vehicle?.name.orEmpty()) }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_background), summary = stringResource(Res.string.widget_background_hint),
                        endActions = {
                            Switch(checked = state.backgroundRefresh, enabled = !busy && state.enabled, onCheckedChange = { checked ->
                                if (checked) requestConsent("background") else runAction { controller.setBackgroundRefresh(false) }
                            })
                        },
                    )
                }
                item { BasicComponent(title = stringResource(Res.string.widget_controls_hint)) }
            }
        }
        item {
            RowsCard {
                item { SurfaceSwitch(Res.string.widget_vehicle_activity, state.liveVehicle, !busy && state.enabled) { presentation(vehicle = it) } }
                item { SurfaceSwitch(Res.string.widget_charging_activity, state.liveCharging, !busy && state.enabled) { presentation(charging = it) } }
                item { BasicComponent(title = stringResource(Res.string.widget_activity_hint)) }
            }
        }
        item {
            RowsCard {
                item { SurfaceSwitch(Res.string.widget_show_name, state.showName, !busy && state.enabled) { presentation(name = it) } }
                item { SurfaceSwitch(Res.string.widget_show_time, state.showTime, !busy && state.enabled) { presentation(time = it) } }
                if (state.enabled) item {
                    CouiOverlayLifetime {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.widget_theme),
                            items = listOf(stringResource(Res.string.widget_theme_system), stringResource(Res.string.widget_theme_light), stringResource(Res.string.widget_theme_dark)),
                            selectedIndex = (state.darkMode + 1).coerceIn(0, 2),
                            onSelectedIndexChange = { if (!busy) presentation(dark = it - 1) },
                        )
                    }
                }
            }
        }
        item { RowsCard {
            item { BasicComponent(title = stringResource(Res.string.widget_statistics), summary = stringResource(Res.string.widget_stats_hint)) }
            item { SurfaceSwitch(Res.string.widget_show_statistics, !state.statsHidden, !busy && state.enabled) { presentation(hidden = !it) } }
        } }
        if (state.enabled) {
            val displayed = visibleWidgetStats(state.stats)
            repeat(6) { slot ->
                item(key = "widget-stat-" + slot) {
                    RowsCard {
                        item {
                            CouiOverlayLifetime {
                                OverlayDropdownPreference(
                                    title = stringResource(Res.string.widget_slot, slot + 1),
                                    items = widgetStatOptions.map { stringResource(it.second) },
                                    selectedIndex = widgetStatOptions.indexOfFirst { it.first == displayed[slot] }.coerceAtLeast(0),
                                    onSelectedIndexChange = { index ->
                                        if (!busy) presentation(stats = replaceWidgetStat(displayed, slot, widgetStatOptions[index].first))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            LoadingButton(
                text = stringResource(Res.string.widget_sync), isLoading = busy, loadingText = stringResource(Res.string.ios_working),
                enabled = state.enabled && canShare,
                onClick = { runAction {
                    val result = controller.refresh()
                    val error = controller.repository.state.value.error
                    if (error.isBlank()) result else SystemSurfacesResult(false, error)
                } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
        item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.widget_reload), enabled = !busy, onClick = { runAction { controller.synchronize() } }) }
                item { BasicComponent(title = stringResource(Res.string.widget_privacy)) }
                item { BasicComponent(title = stringResource(Res.string.widget_limitations)) }
            }
        }
    }
}

@Composable
private fun SurfaceSwitch(title: StringResource, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    BasicComponent(title = stringResource(title), endActions = { Switch(checked = checked, enabled = enabled, onCheckedChange = onChange) })
}

private val widgetStatOptions = listOf(
    "today" to Res.string.widget_stat_today, "last" to Res.string.widget_stat_last, "duration" to Res.string.widget_stat_duration,
    "total" to Res.string.widget_stat_total, "soc" to Res.string.widget_stat_soc, "range" to Res.string.widget_stat_range,
    "voltage" to Res.string.widget_stat_voltage, "current" to Res.string.widget_stat_current, "power" to Res.string.widget_stat_power,
    "chargeState" to Res.string.widget_stat_charge_state, "fullAt" to Res.string.widget_stat_full_at, "charged" to Res.string.widget_stat_charged,
    "tireFront" to Res.string.widget_stat_tire_front, "tireRear" to Res.string.widget_stat_tire_rear, "tirePair" to Res.string.widget_stat_tire_pair,
    "tireTempFront" to Res.string.widget_stat_tire_temp_front, "tireTempRear" to Res.string.widget_stat_tire_temp_rear,
    "integral" to Res.string.widget_stat_integral, "unread" to Res.string.widget_stat_unread,
)

internal fun visibleWidgetStats(stats: List<String>): List<String> {
    val allowed = widgetStatOptions.map { it.first }
    val defaults = listOf("total", "tireFront", "tireRear", "voltage", "integral", "range")
    return (stats.filter { it in allowed } + defaults + allowed).distinct().take(6)
}

/** Selecting an occupied field swaps slots, keeping the native unique-field contract. */
internal fun replaceWidgetStat(stats: List<String>, slot: Int, selected: String): List<String> {
    require(slot in 0..5 && widgetStatOptions.any { it.first == selected })
    val result = visibleWidgetStats(stats).toMutableList()
    val existing = result.indexOf(selected)
    if (existing >= 0) result[existing] = result[slot]
    result[slot] = selected
    return result
}
