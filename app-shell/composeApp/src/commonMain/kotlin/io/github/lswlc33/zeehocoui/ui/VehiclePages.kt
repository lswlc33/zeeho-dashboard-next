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
import io.github.lswlc33.zeehocoui.battery.*
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun VehiclesPage(repository: AppRepository, state: AppState, onBack: () -> Unit) {
    val task = rememberUiTask()
    val busy = task.busy || state.busy
    val (pulling, pull) = rememberCouiPullRefresh(busy) { task.run { repository.refresh() } }
    CouiPage(title = stringResource(Res.string.ios_vehicles), onBack = onBack, refreshing = pulling, onRefresh = pull) {
        item { OperationNotice(task.error.ifBlank { state.error }, replies = state.responses) }
        item {
            VehiclePickerContent(state, busy,
                onSelect = { vehicle -> task.run { repository.selectVehicle(vehicle.ownerAccountId, vehicle.vin); onBack() } },
                onRefresh = { task.run { repository.refresh() } })
        }
    }
}

@Composable
internal fun HistoryPage(repository: AppRepository, state: AppState, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val selectedRangeState = remember { MutableStateFlow("24h") }
    fun snapshot(app: AppState, selectedRange: String): BatteryHistoryState {
        val vehicle = app.vehicle
        val identity = BatteryHistoryIdentity(app.currentAccountId, app.selectedVehicleAccountId,
            app.selectedVin, app.accountEpoch, app.vehicleEpoch)
        val duration = when (selectedRange) { "3d" -> 3L; "7d" -> 7L; "30d" -> 30L; else -> 1L } * 86_400_000L
        val end = app.updatedAt
        val samples = app.history.filter { vehicle != null && it.accountId == app.currentAccountId &&
            it.ownerAccountId == vehicle.ownerAccountId && it.vin == vehicle.vin && (end <= 0 || it.timeMs >= end - duration) }
            .sortedBy { it.timeMs }
        val report = buildJsonObject {
            put("points", buildJsonArray { samples.forEach { sample -> add(buildJsonObject {
                put("t", sample.timeMs)
                sample.soc?.let { put("soc", it) }
                sample.voltage?.let { put("v", it) }
            }) } })
        }
        return BatteryHistoryState(identity, vehicle?.name.orEmpty(), selectedRange, app.busy,
            app.error.isNotBlank(), BatteryAnalysis(history = report), canOpenSettings = false,
            localAnalysisAvailable = false)
    }
    val port = remember(repository) {
        object : BatteryHistoryPort {
            override val state = combine(repository.state, selectedRangeState, ::snapshot)
                .stateIn(scope, SharingStarted.WhileSubscribed(5_000), snapshot(repository.state.value, selectedRangeState.value))
            override fun refresh() { scope.launch { repository.refresh() } }
            override fun selectRange(range: String) { if (range in setOf("24h", "3d", "7d", "30d")) selectedRangeState.value = range }
            override fun openSettings() = Unit
            override fun openChargeSession(id: String) = Unit
            override fun formatTime(timeMs: Long): String = formatBatteryObservationTime(timeMs)
        }
    }
    BatteryHistoryPage(port, onBack)
}

@Composable
internal fun SettingsPage(repository: AppRepository, state: AppState, onBack: (() -> Unit)?, onCapabilities: () -> Unit, onWidgets: (() -> Unit)? = null,
    openCarPlay: ((Boolean, Map<String, String>) -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    onVehicles: (() -> Unit)? = null,
    onAppearance: (() -> Unit)? = null,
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
        item { OperationNotice(task.error.ifBlank { state.error }, replies = state.responses) }
        item {
            RowsCard {
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_location_privacy), summary = stringResource(Res.string.ios_location_privacy_hint),
                        enabled = !task.busy && state.accountsLoaded,
                        endActions = { Switch(checked = state.mapVisible, onCheckedChange = { checked -> task.run { repository.setMapVisible(checked) } }, enabled = !task.busy && state.accountsLoaded) },
                    )
                }
                if (onAppearance != null) item { BasicComponent(title = stringResource(Res.string.appearance_shared_title), onClick = onAppearance) }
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
