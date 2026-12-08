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
internal fun HistoryPage(repository: AppRepository, state: AppState, onBack: () -> Unit, onOpen: ((String) -> Unit)? = null) {
    val identity = state.historyIdentity()
    val host = LocalHistoryHostPort.current
    var settings by remember(repository, identity) { mutableStateOf(false) }
    var range by remember(repository, identity) { mutableStateOf("24h") }
    var revision by remember(repository, identity) { mutableIntStateOf(0) }
    var loading by remember(repository, identity) { mutableStateOf(false) }
    var failed by remember(repository, identity) { mutableStateOf(false) }
    var local by remember(repository, host, identity, range) { mutableStateOf<HistoryHostReadout?>(null) }
    val requestKey = range to revision
    val currentRequest = rememberUpdatedState(requestKey)
    LaunchedEffect(repository, host, identity, range, revision) {
        if (identity == null || !repository.featureIdentityCurrent(identity)) return@LaunchedEffect
        val capture = repository.captureFeatureIdentity()
        if (capture != identity) return@LaunchedEffect
        val current = { repository.featureIdentityCurrent(identity) && currentRequest.value == requestKey }
        loading = true
        failed = false
        try {
            val reply = repository.callFeature(capture, "battery_info")
            if (!current()) return@LaunchedEffect
            failed = !reply.ok
            val result = host?.read(HistoryReadRequest(identity, range, includeAnalysis = true, force = revision > 0))
            if (current() && result?.identity == identity) local = result
            else if (host != null && current()) failed = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) failed = true }
        finally { if (current()) loading = false }
    }
    val snapshot = batteryHistorySnapshot(state, range, local, loading, failed,
        kotlin.time.Clock.System.now().toEpochMilliseconds()).copy(canOpenSettings = host != null && identity != null)
    val flow = remember(repository, identity) { MutableStateFlow(snapshot) }
    SideEffect { flow.value = snapshot }
    val currentOpen = rememberUpdatedState(onOpen)
    val port = remember(repository, identity) {
        object : BatteryHistoryPort {
            override val state: StateFlow<BatteryHistoryState> = flow
            override fun refresh() { if (identity != null && !loading && repository.featureIdentityCurrent(identity)) revision++ }
            override fun selectRange(value: String) { if (value in setOf("24h", "3d", "7d", "30d")) range = value }
            override fun openSettings() { if (identity != null && repository.featureIdentityCurrent(identity)) settings = true }
            override fun openChargeSession(id: String) {
                if (identity != null && repository.featureIdentityCurrent(identity)) currentOpen.value?.invoke("charge?session=" + androidRideEncode(id))
            }
            override fun formatTime(timeMs: Long): String = formatBatteryObservationTime(timeMs)
        }
    }
    BatteryHistoryPage(port, onBack, overlays = {
        AndroidRideBatterySettings(settings, snapshot, identity, repository, host,
            onDismiss = { settings = false }, onSaved = { revision++ })
    })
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
