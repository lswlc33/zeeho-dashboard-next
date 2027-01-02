package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesState
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioLayout
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesResult
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SystemSurfacesPage(controller: SystemSurfacesController, app: AppState, onBack: () -> Unit, notifications: Boolean = false) {
    val state by controller.state.collectAsState()
    val errorText = if (notifications) Res.string.widget_notifications_error else Res.string.widget_error
    val snackbar = remember(controller, app.accountEpoch, app.vehicleEpoch) { SnackbarHostState() }
    val task = rememberUiTask(snackbar)
    val scope = rememberCoroutineScope()
    var reportedError by remember(snackbar) { mutableStateOf("") }
    var inFlightKeys by remember(controller, app.accountEpoch, app.vehicleEpoch) {
        mutableStateOf(emptySet<SystemSurfaceActionKey>())
    }
    var initialSyncBusy by remember(controller) { mutableStateOf(false) }
    val pageWideBusy = initialSyncBusy || (!state.loaded && (task.busy || state.busy))

    fun actionBusy(key: SystemSurfaceActionKey): Boolean = key in inFlightKeys

    fun runAction(
        key: SystemSurfaceActionKey? = null,
        notifySuccess: Boolean = true,
        pageWide: Boolean = false,
        action: suspend () -> SystemSurfacesResult,
    ) {
        if (key != null && (pageWideBusy || actionBusy(key))) return
        if (key == null && task.busy) return
        val identity = controller.repository.captureFeatureIdentity()
        if (key != null) inFlightKeys += key

        suspend fun execute() {
            try {
                val result = try {
                    kotlinx.coroutines.withTimeoutOrNull(60_000) { action() }
                        ?: SystemSurfacesResult(false, "TIMEOUT")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    SystemSurfacesResult(false, "SURFACE_HOST_ERROR")
                }
                if (controller.repository.featureIdentityCurrent(identity)) {
                    reportedError = controller.state.value.errorCode
                    val message = if (!result.ok) errorText
                        else if (notifySuccess) Res.string.sys_done else null
                    if (message != null) scope.launch { snackbar.showSnackbar(getString(message)) }
                }
            } finally {
                if (key != null && controller.repository.featureIdentityCurrent(identity)) inFlightKeys -= key
            }
        }

        if (key == null) {
            if (pageWide) initialSyncBusy = true
            task.run {
                try { execute() }
                finally { if (pageWide) initialSyncBusy = false }
            }
        } else {
            scope.launch { execute() }
        }
    }

    LaunchedEffect(controller, snackbar, state.errorCode, task.busy) {
        if (task.busy) return@LaunchedEffect
        val error = controller.state.value.errorCode
        if (error.isEmpty()) reportedError = ""
        else if (error != "CANCELLED" && error != reportedError) {
            reportedError = error
            snackbar.showSnackbar(getString(errorText))
        }
    }

    LaunchedEffect(controller) {
        if (!controller.state.value.loaded) {
            runAction(notifySuccess = false, pageWide = true) { controller.synchronize() }
            return@LaunchedEffect
        }
        if (notifications && controller.state.value.presentationStatus in setOf("local", "unknown", "privacyPending")) {
            runAction(notifySuccess = false) { controller.readStudioStatus(); SystemSurfacesResult(true, "") }
        }
    }
    fun editPresentation(change: (SystemSurfacesState) -> SystemSurfacesState) {
        controller.editPresentation(app.accountEpoch, app.vehicleEpoch, change)
    }

    if (notifications) {
        val historyHost = LocalHistoryHostPort.current
        fun changeDesign(change: (SystemSurfaceDesign) -> SystemSurfaceDesign) {
            editPresentation { current -> current.copy(design = change(current.design)) }
        }

        LaunchedEffect(controller, app.accountEpoch, app.vehicleEpoch, state.enabled, state.liveActivityGeneration, state.keepAliveMode) {
            if (!state.enabled) return@LaunchedEffect
            while (true) {
                controller.readRuntime()
                val latest = controller.state.value
                when {
                    latest.liveActivityOutcome == "queued" -> delay(750)
                    latest.keepAliveMode != "off" -> delay(4_000)
                    else -> return@LaunchedEffect
                }
            }
        }

        fun liveActivity(vehicle: Boolean? = null, charging: Boolean? = null) {
            runAction(SystemSurfaceActionKey.LiveActivity) {
                val latest = controller.state.value
                controller.setLiveActivities(vehicle ?: latest.liveVehicle, charging ?: latest.liveCharging,
                    app.accountEpoch, app.vehicleEpoch)
            }
        }

        val liveStatus = when {
            !state.enabled || (!state.liveVehicle && !state.liveCharging && !state.design.liveGauge) -> Res.string.widget_status_live_off
            state.liveActivityOutcome == "unavailable" -> Res.string.widget_status_live_unavailable
            !state.liveActivityAuthorized -> Res.string.widget_status_live_denied
            else -> when (state.liveActivityOutcome) {
                "started", "updated" -> Res.string.widget_status_live_active
                "queued" -> Res.string.widget_status_live_queued
                "request_failed" -> Res.string.widget_status_live_failed
                "source_stale" -> Res.string.widget_status_live_stale
                "requires_foreground" -> Res.string.widget_status_live_foreground
                "ended" -> Res.string.widget_status_live_ended
                "disabled" -> Res.string.widget_status_live_inactive
                "idle" -> Res.string.widget_status_live_ready
                else -> Res.string.home_shared_unknown
            }
        }
        val liveStatusText = stringResource(liveStatus)
        val liveError = liveStatus == Res.string.widget_status_live_failed || liveStatus == Res.string.widget_status_live_stale ||
            liveStatus == Res.string.widget_status_live_denied || liveStatus == Res.string.widget_status_live_unavailable

        val keepAliveError = state.keepAliveStatus == "system_error" || state.keepAliveError.isNotEmpty()
        val keepAliveStatusText = when {
            keepAliveError -> stringResource(Res.string.widget_keepalive_error)
            state.keepAliveStatus == "off" -> stringResource(Res.string.widget_keepalive_off)
            state.keepAliveStatus == "permission_required" -> stringResource(Res.string.widget_keepalive_need_perm)
            state.keepAliveStatus == "waiting_for_charge" -> stringResource(Res.string.widget_keepalive_waiting_charge)
            state.keepAliveStatus == "running" && state.keepAliveActive -> stringResource(Res.string.widget_keepalive_running)
            else -> stringResource(Res.string.widget_keepalive_error)
        }

        val locationAuthLabel = when (state.locationAuth) {
            "always" -> stringResource(Res.string.widget_location_auth_always)
            "whenInUse" -> stringResource(Res.string.widget_location_auth_when_in_use)
            "denied" -> stringResource(Res.string.widget_location_auth_denied)
            else -> stringResource(Res.string.widget_location_auth_unset)
        }

        CouiPage(title = stringResource(Res.string.widget_notifications_title), onBack = onBack, snackbarHostState = snackbar) {
            if (state.supportsStudioActivity) {
                item(key = "sec-live") {
                    PreferenceCategory(title = stringResource(Res.string.widget_section_live_activity))
                }
                item(key = "card-live") {
                    val active = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.LiveActivity) && state.enabled
                    val editable = state.canEditPresentation
                    val design = state.design
                    RowsCard {
                        item {
                            BasicComponent(
                                title = stringResource(Res.string.widget_status_live),
                                endActions = { SurfaceTrailingText(liveStatusText, error = liveError) },
                            )
                        }
                        item {
                            SwitchPreference(
                                title = stringResource(Res.string.widget_vehicle_activity),
                                checked = state.liveVehicle, enabled = active,
                                onCheckedChange = { liveActivity(vehicle = it) },
                            )
                        }
                        item {
                            SwitchPreference(
                                title = stringResource(Res.string.widget_charging_activity),
                                checked = state.liveCharging, enabled = active,
                                onCheckedChange = { liveActivity(charging = it) },
                            )
                        }
                        item {
                            SwitchPreference(title = stringResource(Res.string.widget_studio_gauge_activity), checked = design.liveGauge,
                                enabled = editable, onCheckedChange = { value -> changeDesign { it.copy(liveGauge = value) } })
                        }
                        item {
                            SurfaceLockPrivacy(state) { value -> changeDesign { it.copy(lockPrivacy = value) } }
                        }
                    }
                    PreferenceCategory(title = stringResource(Res.string.widget_live_display))
                    RowsCard {
                        item {
                            SwitchPreference(title = stringResource(Res.string.widget_studio_smart_compact), checked = design.autoCompact,
                                enabled = editable, onCheckedChange = { value -> changeDesign { it.copy(autoCompact = value) } })
                        }
                        if (!design.autoCompact) {
                            item {
                                StudioCompactRow(stringResource(Res.string.widget_compact_leading), state.compactLeading, editable) { value ->
                                    editPresentation { it.copy(compactLeading = value) }
                                }
                            }
                            item {
                                StudioCompactRow(stringResource(Res.string.widget_compact_trailing), state.compactTrailing, editable) { value ->
                                    editPresentation { it.copy(compactTrailing = value) }
                                }
                            }
                        }
                        item {
                            SwitchPreference(title = stringResource(Res.string.widget_studio_receipt), checked = design.showReceipt,
                                enabled = editable, onCheckedChange = { value -> changeDesign { it.copy(showReceipt = value) } })
                        }
                    }
                    StudioSaveStatus(state)
                }
            }

            item(key = "sec-keepalive") {
                PreferenceCategory(title = stringResource(Res.string.widget_section_keepalive))
            }
            item(key = "card-keepalive") {
                val options = listOf(
                    Triple("off", Res.string.widget_keepalive_off, Res.string.widget_keepalive_off_hint),
                    Triple("charging", Res.string.widget_keepalive_charging, Res.string.widget_keepalive_charging_hint),
                    Triple("always", Res.string.widget_keepalive_always, Res.string.widget_keepalive_always_hint),
                )
                RowsCard {
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.widget_keepalive_status),
                            endActions = {
                                SurfaceTrailingText(
                                    keepAliveStatusText,
                                    error = keepAliveError || (state.keepAliveMode != "off" && state.locationAuth == "denied"),
                                )
                            },
                        )
                    }
                    if (state.keepAliveMode != "off") {
                        item {
                            BasicComponent(
                                title = stringResource(Res.string.widget_last_background_sample),
                                summary = if (state.backgroundSampleFailed) stringResource(Res.string.widget_background_failed) else null,
                                endActions = {
                                    SurfaceTrailingText(
                                        state.lastBackgroundSampleAt?.let { formatHomeLocalDateTime(it, "MM-dd HH:mm:ss") }
                                            ?: stringResource(Res.string.widget_studio_not_synced),
                                        error = state.backgroundSampleFailed,
                                    )
                                },
                            )
                        }
                    }
                    options.forEach { (mode, titleRes, hintRes) ->
                        item {
                            val selected = state.keepAliveMode == mode
                            val canSelect = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.KeepAliveMode) &&
                                state.supported && (mode == "off" || (state.enabled && app.account != null && app.vehicle != null))
                            val select = {
                                if (!selected && canSelect) runAction(SystemSurfaceActionKey.KeepAliveMode) {
                                    controller.setKeepAliveMode(mode, app.accountEpoch, app.vehicleEpoch)
                                }
                            }
                            BasicComponent(
                                title = stringResource(titleRes),
                                summary = stringResource(hintRes),
                                enabled = canSelect,
                                endActions = {
                                    RadioButton(
                                        selected = selected,
                                        enabled = canSelect,
                                        onClick = select,
                                    )
                                },
                                onClick = select,
                            )
                        }
                    }
                    if (state.keepAliveMode != "off") {
                        item {
                            ArrowPreference(
                                title = stringResource(Res.string.widget_location_auth),
                                summary = if (state.locationAuth != "always") stringResource(Res.string.widget_keepalive_open_settings) else null,
                                endActions = {
                                    SurfaceTrailingText(
                                        locationAuthLabel,
                                        error = state.locationAuth == "denied",
                                    )
                                },
                                onClick = { historyHost?.openLocationSettings() },
                            )
                        }
                    }
                }
            }
        }
        return
    }

    var editingSlot by remember(snackbar) { mutableStateOf<WidgetStatSlot?>(null) }
    var target by remember(snackbar) { mutableStateOf(WidgetEditTarget(WidgetStatSize.Medium.dimension)) }
    val studioSize = WidgetStatSize.entries.first { it.dimension == target.dimension }
    var installed by remember(controller) { mutableStateOf<List<WidgetEditTarget>?>(null) }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(controller, focused) {
        if (!focused) return@LaunchedEffect
        installed = controller.installedWidgetFamilies()?.let { active ->
            WidgetStatSize.entries.filter { it.family in active }.map { WidgetEditTarget(it.dimension, added = true) }
        }
        if (target.added && target !in installed.orEmpty()) {
            editingSlot = null
            target = WidgetEditTarget(target.dimension)
        }
    }
    var charging by remember(snackbar, target) { mutableStateOf(false) }
    DisposableEffect(controller) {
        controller.setStudioVisible(true)
        onDispose { controller.setStudioVisible(false) }
    }

    val canEditStats = state.canEditPresentation
    LaunchedEffect(canEditStats) { if (!canEditStats) editingSlot = null }
    fun selectStat(slot: WidgetStatSlot, field: String) {
        editPresentation { current -> slot.replace(current, field) }
    }

    val sharingStatusText = when {
        !state.appGroupAvailable -> stringResource(Res.string.widget_status_appgroup_missing)
        state.enabled -> stringResource(Res.string.widget_status_sharing_on)
        else -> stringResource(Res.string.widget_status_sharing_off)
    }

    val sourceSyncText = state.lastSyncAt?.let { formatHomeLocalDateTime(it, "yyyy-MM-dd HH:mm:ss") }
        ?: stringResource(Res.string.widget_studio_not_synced)

    CouiPage(
        title = stringResource(Res.string.widget_title),
        onBack = onBack,
        snackbarHostState = snackbar,
        overlays = {
            val slot = editingSlot
            val fields = slot?.let { state.widgetStats(it.size, it.charging) }.orEmpty()
            CouiBottomSheet(
                show = slot != null && canEditStats,
                title = stringResource(Res.string.asp_cws_stat_pick),
                subtitle = slot?.let { it.description() },
                onDismiss = { editingSlot = null },
            ) {
                RowsCard {
                    widgetStatOptions.forEach { (field, label) ->
                        // Legacy IDs remain readable, but the widget snapshot has no ETA or elapsed charge time.
                        if (!WidgetStudioPolicy.selectable(field, state.androidWidget)) return@forEach
                        item(key = field) {
                            val used = fields.indexOf(field)
                            val selected = slot != null && slot.index == used
                            RadioButtonPreference(
                                title = stringResource(label),
                                selected = selected,
                                summary = if (used >= 0 && !selected) stringResource(Res.string.asp_cws_swap_slot, used + 1) else null,
                                enabled = canEditStats && slot != null,
                                onClick = {
                                    editingSlot = null
                                    if (slot != null && !selected) selectStat(slot, field)
                                },
                            )
                        }
                    }
                }
            }
        },
    ) {
        item(key = "widget_target") {
            WidgetTargetPicker(target, installed, enabled = true) {
                editingSlot = null
                target = it
            }
        }
        item(key = "card-studio") {
            key(app.accountEpoch, app.vehicleEpoch) {
                SystemSurfaceStudio(
                    state = state, app = app, size = studioSize, charging = charging, onChargingChange = { charging = it },
                    edit = ::editPresentation, onSlotClick = { editingSlot = it },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Status overview
        item(key = "sec-status") {
            PreferenceCategory(title = stringResource(Res.string.widget_section_status))
        }
        item(key = "card-status") {
            RowsCard {
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_vehicles),
                        endActions = {
                            SurfaceTrailingText(
                                app.vehicle?.name?.takeIf { it.isNotBlank() }
                                    ?: stringResource(Res.string.widget_needs_vehicle)
                            )
                        },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_status_sharing),
                        summary = if (state.widgetCredentialUnavailable && state.appGroupAvailable)
                            stringResource(Res.string.widget_studio_snapshot_only) else null,
                        endActions = { SurfaceTrailingText(sharingStatusText, error = !state.appGroupAvailable) },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_studio_source_sync),
                        endActions = { SurfaceTrailingText(sourceSyncText) },
                    )
                }
                item {
                    val reportedAt = state.widgetTimelineAt
                    val source = when (state.widgetTimelineOrigin) {
                        "live" -> Res.string.widget_studio_timeline_live
                        "cache" -> Res.string.widget_studio_timeline_cache
                        "snapshot" -> Res.string.widget_studio_source_sync
                        else -> Res.string.widget_studio_timeline_empty
                    }
                    val reason = when (state.widgetTimelineReason) {
                        "" -> null
                        "timeout" -> Res.string.widget_studio_timeline_timeout
                        "credential" -> Res.string.widget_studio_timeline_credential
                        "changed" -> Res.string.widget_studio_timeline_changed
                        "network" -> Res.string.widget_studio_timeline_network
                        "login" -> Res.string.widget_studio_timeline_login
                        "throttled" -> Res.string.widget_studio_timeline_throttled
                        "invalid" -> Res.string.widget_studio_timeline_invalid
                        "storage" -> Res.string.widget_studio_timeline_storage
                        "server" -> Res.string.widget_studio_timeline_server
                        else -> Res.string.widget_studio_timeline_failed
                    }
                    BasicComponent(
                        title = stringResource(Res.string.widget_studio_timeline),
                        summary = when {
                            reportedAt == null -> stringResource(Res.string.widget_studio_timeline_missing)
                            reason == null -> stringResource(source)
                            else -> stringResource(Res.string.widget_studio_timeline_detail, stringResource(source), stringResource(reason))
                        },
                        endActions = {
                            if (reportedAt != null) SurfaceTrailingText(formatHomeLocalDateTime(reportedAt, "MM-dd HH:mm:ss"))
                        },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_sync),
                        enabled = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.Refresh),
                        onClick = { runAction(SystemSurfaceActionKey.Refresh, pageWide = true) { controller.refresh() } },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_reload),
                        enabled = app.account != null && app.vehicle != null && !pageWideBusy && !actionBusy(SystemSurfaceActionKey.Runtime),
                        onClick = { runAction(SystemSurfaceActionKey.Runtime, notifySuccess = false) { controller.readStudioStatus(); SystemSurfacesResult(true, "") } },
                    )
                }
            }
        }
    }
}

@Composable
private fun StudioCompactRow(title: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    val values = SystemSurfacesController.compactFields.toList()
    StudioDropdown(title, values, values.map { stringResource(studioStatLabelRes(it)) }, value, enabled, onChange)
}

@Composable
private fun SurfaceTrailingText(text: String, error: Boolean = false) {
    Text(
        text = text,
        style = COUITheme.textStyles.bodyM,
        color = if (error) COUITheme.colorScheme.error else COUITheme.colorScheme.labelTertiary,
    )
}

private enum class SystemSurfaceActionKey { LiveActivity, KeepAliveMode, Refresh, Runtime }

internal val SystemSurfacesState.supportsStudioActivity: Boolean
    get() = WidgetStudioPolicy.capabilities(androidWidget, "small", iosMajor, iosMinor).live

internal enum class WidgetStatSize(
    val family: String, val dimension: String, val label: StringResource,
    val title: StringResource,
) {
    Small("small", "2x2", Res.string.widget_studio_small, Res.string.widget_stats_small_title),
    Medium("medium", "4x2", Res.string.widget_studio_medium, Res.string.widget_stats_medium_title),
    Large("large", "4x4", Res.string.widget_studio_large, Res.string.widget_stats_large_title);

    fun layout(design: SystemSurfaceDesign): WidgetStudioLayout =
        WidgetStudioPolicy.layout(family,
            showArt = when (this) {
                Small -> false
                Medium -> design.mediumArt
                Large -> design.largeArt
            },
            showControls = when (this) {
                Small -> design.smallControls
                Medium -> design.mediumControls
                Large -> design.largeControls
            },
        )
}

internal fun SystemSurfacesState.widgetStats(size: WidgetStatSize, charging: Boolean): List<String> {
    val layout = size.layout(design)
    val configured = when (size) {
        WidgetStatSize.Small -> listOf(if (charging && (androidWidget || design.smallChargingStat.isNotEmpty()))
            design.smallChargingStat else design.smallStat)
        WidgetStatSize.Medium -> if (charging && (androidWidget || mediumChargingStats.isNotEmpty()))
            mediumChargingStats else mediumStats
        WidgetStatSize.Large -> if (charging && (androidWidget || chargingStats.isNotEmpty())) chargingStats else stats
    }
    return WidgetStudioPolicy.fields(configured, layout.slots, charging, androidWidget)
}

internal data class WidgetStatSlot(val size: WidgetStatSize, val charging: Boolean, val index: Int) {
    @Composable
    fun description() = stringResource(Res.string.widget_studio_slot, stringResource(size.label),
        stringResource(if (charging) Res.string.widget_stats_mode_charging else Res.string.widget_stats_mode_default),
        index + 1)

    fun replace(current: SystemSurfacesState, field: String): SystemSurfacesState {
        val fields = current.widgetStats(size, charging)
        if (index !in fields.indices || field == fields[index]) return current
        return when (size) {
            WidgetStatSize.Small -> {
                require(WidgetStudioPolicy.selectable(field, current.androidWidget))
                if (charging) current.copy(design = current.design.copy(smallChargingStat = field))
                else current.copy(design = current.design.copy(smallStat = field))
            }
            WidgetStatSize.Medium -> {
                val next = replaceWidgetField(fields, index, field, current.androidWidget)
                if (charging) current.copy(mediumChargingStats = next) else current.copy(mediumStats = next)
            }
            WidgetStatSize.Large -> {
                val next = replaceWidgetField(fields, index, field, current.androidWidget)
                if (charging) current.copy(chargingStats = next) else current.copy(stats = next)
            }
        }
    }
}

private val widgetStatOptions = listOf(
    "today" to Res.string.widget_stat_today,
    "last" to Res.string.widget_stat_last,
    "duration" to Res.string.widget_stat_duration,
    "total" to Res.string.widget_stat_total,
    "soc" to Res.string.widget_stat_soc,
    "range" to Res.string.widget_stat_range,
    "voltage" to Res.string.widget_stat_voltage,
    "current" to Res.string.widget_stat_current,
    "power" to Res.string.widget_stat_power,
    "chargeState" to Res.string.widget_stat_charge_state,
    "fullAt" to Res.string.widget_stat_full_at,
    "charged" to Res.string.widget_stat_charged,
    "tireFront" to Res.string.widget_stat_tire_front,
    "tireRear" to Res.string.widget_stat_tire_rear,
    "tirePair" to Res.string.widget_stat_tire_pair,
    "tireTempFront" to Res.string.widget_stat_tire_temp_front,
    "tireTempRear" to Res.string.widget_stat_tire_temp_rear,
    "integral" to Res.string.widget_stat_integral,
    "unread" to Res.string.widget_stat_unread,
)

internal fun studioStatLabelRes(field: String) = widgetStatOptions.firstOrNull { it.first == field }?.second
    ?: Res.string.home_shared_unknown

internal fun replaceWidgetField(fields: List<String>, slot: Int, selected: String, android: Boolean): List<String> {
    require(slot in fields.indices && WidgetStudioPolicy.selectable(selected, android))
    val result = fields.toMutableList()
    val existing = fields.indexOf(selected)
    if (existing >= 0) result[existing] = fields[slot]
    result[slot] = selected
    return result
}
