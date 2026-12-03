package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun VehiclesPage(repository: AppRepository, state: AppState, onBack: () -> Unit) {
    val task = rememberUiTask()
    val (pulling, pull) = rememberCouiPullRefresh(task.busy || state.busy) { task.run { repository.refresh() } }
    CouiPage(title = stringResource(Res.string.ios_vehicles), onBack = onBack, refreshing = pulling, onRefresh = pull) {
        item { OperationNotice(task.error.ifBlank { state.error }) }
        item {
            LoadingButton(
                text = stringResource(Res.string.ios_refresh), isLoading = task.busy || state.vehicleListRefreshing,
                loadingText = stringResource(Res.string.ios_working), enabled = state.account != null,
                onClick = { task.run { repository.refresh() } },
                modifier = Modifier.fillMaxWidth().padding(16.dp), colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
        if (state.vehicles.isEmpty()) item {
            EmptyState(title = stringResource(Res.string.ios_no_vehicle), subtitle = stringResource(Res.string.ios_no_vehicle_hint), modifier = Modifier.fillMaxWidth().height(240.dp))
        }
        state.vehicles.forEach { vehicle ->
            item(key = vehicle.ownerAccountId + ":" + vehicle.vin) {
                val selected = vehicle.ownerAccountId == state.selectedVehicleAccountId && vehicle.vin == state.selectedVin
                RowsCard {
                    item {
                        BasicComponent(
                            title = vehicle.name.ifBlank { stringResource(Res.string.ios_vehicle_fallback) },
                            summary = stringResource(Res.string.ios_owner, accountLabel(state.accounts, vehicle.ownerAccountId)),
                            enabled = !task.busy,
                            onClick = { task.run { repository.selectVehicle(vehicle.ownerAccountId, vehicle.vin); onBack() } },
                        )
                    }
                    item { BasicComponent(title = stringResource(Res.string.ios_vehicle_id, vehicle.vin.takeLast(4)), summary = if (selected) stringResource(Res.string.ios_selected) else "") }
                }
            }
        }
    }
}

@Composable
internal fun HistoryPage(state: AppState, onBack: () -> Unit) {
    val selected = state.vehicle
    val samples = remember(state.history, state.currentAccountId, selected) {
        state.history.filter { sample ->
            selected != null && sample.accountId == state.currentAccountId && sample.ownerAccountId == selected.ownerAccountId && sample.vin == selected.vin
        }.sortedByDescending { it.timeMs }.take(100)
    }
    CouiPage(title = stringResource(Res.string.ios_history), onBack = onBack) {
        item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.ios_health_capacity), summary = stringResource(Res.string.ios_health_unknown)) }
                item { BasicComponent(title = stringResource(Res.string.ios_cycle_history), summary = stringResource(Res.string.ios_cycle_unknown)) }
                item { BasicComponent(title = stringResource(Res.string.ios_ocv), summary = stringResource(Res.string.ios_ocv_unknown)) }
                item { BasicComponent(title = stringResource(Res.string.ios_charge_history), summary = stringResource(Res.string.ios_charge_unknown)) }
            }
        }
        item { RowsCard { item { BasicComponent(title = stringResource(Res.string.ios_observations), summary = stringResource(Res.string.ios_observation_hint)) } } }
        if (samples.isEmpty()) item {
            EmptyState(title = stringResource(Res.string.ios_no_observations), modifier = Modifier.fillMaxWidth().height(160.dp))
        }
        samples.forEachIndexed { index, sample ->
            item(key = "sample-" + sample.timeMs + "-" + index) {
                RowsCard {
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.ios_sample_title, samples.size - index),
                            summary = stringResource(Res.string.ios_sample_values, reading(sample.soc, "%"), reading(sample.voltage, ""), reading(sample.temperatureC, "")),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsPage(repository: AppRepository, state: AppState, onBack: (() -> Unit)?, onCapabilities: () -> Unit, onWidgets: (() -> Unit)? = null,
    openCarPlay: ((Boolean, Map<String, String>) -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    onVehicles: (() -> Unit)? = null,
) {
    val task = rememberUiTask()
    val colors = COUITheme.colorScheme
    CouiPage(title = stringResource(if (onVehicles != null) Res.string.ios_vehicle_settings else Res.string.ios_settings), onBack = onBack, bottomBar = bottomBar) {
        if (onVehicles != null) item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.ios_vehicles),
                    summary = state.vehicle?.name?.ifBlank { null } ?: stringResource(Res.string.ios_no_vehicle), onClick = onVehicles) }
            }
        }
        item { OperationNotice(task.error.ifBlank { state.error }) }
        item {
            RowsCard {
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_location_privacy), summary = stringResource(Res.string.ios_location_privacy_hint),
                        enabled = !task.busy && state.accountsLoaded,
                        endActions = { Switch(checked = state.mapVisible, onCheckedChange = { checked -> task.run { repository.setMapVisible(checked) } }, enabled = !task.busy && state.accountsLoaded) },
                    )
                }
                item { BasicComponent(title = stringResource(Res.string.ios_storage_security), summary = stringResource(Res.string.ios_storage_security_hint)) }
                if (onWidgets != null) item { BasicComponent(title = stringResource(Res.string.widget_title), summary = stringResource(Res.string.widget_summary), onClick = onWidgets) }
                item { BasicComponent(title = stringResource(Res.string.ios_capabilities), onClick = onCapabilities) }
            }
        }
        if (openCarPlay != null) item(key = "instrument-carplay") {
            PreferenceCategory(title = stringResource(Res.string.ios_instrument_settings))
            RowsCard {
                item {
                    BasicComponent(title = stringResource(Res.string.ios_carplay), onClick = {
                        openCarPlay(colors.isDark, mapOf(
                            "page" to colors.backgroundWithCard.hex(),
                            "surface" to colors.card.hex(),
                            "inset" to colors.backgroundWithCard.hex(),
                            "text" to colors.labelPrimary.hex(),
                            "muted" to colors.labelSecondary.hex(),
                            "primary" to colors.primary.hex(),
                        ))
                    })
                }
            }
        }
    }
}

@Composable
internal fun CapabilitiesPage(onBack: () -> Unit) {
    CouiPage(title = stringResource(Res.string.ios_capabilities), onBack = onBack) {
        item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.ios_cap_core), summary = stringResource(Res.string.ios_cap_core_body)) }
                item { BasicComponent(title = stringResource(Res.string.ios_cap_hardware), summary = stringResource(Res.string.ios_cap_hardware_body)) }
                item { BasicComponent(title = stringResource(Res.string.ios_cap_android), summary = stringResource(Res.string.ios_cap_android_body)) }
                item { BasicComponent(title = stringResource(Res.string.ios_cap_verification), summary = stringResource(Res.string.ios_cap_verification_body)) }
            }
        }
    }
}

private fun Color.hex(): String = "#" + (toArgb() and 0xFFFFFF).toString(16).padStart(6, '0')
