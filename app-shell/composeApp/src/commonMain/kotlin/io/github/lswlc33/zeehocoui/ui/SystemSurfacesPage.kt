package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesResult
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SystemSurfacesPage(controller: SystemSurfacesController, app: AppState, onBack: () -> Unit) {
    val state by controller.state.collectAsState()
    val historyHost = LocalHistoryHostPort.current
    val snackbar = remember(controller, app.accountEpoch, app.vehicleEpoch) { SnackbarHostState() }
    val task = rememberUiTask(snackbar)
    val scope = rememberCoroutineScope()
    var reportedError by remember(snackbar) { mutableStateOf("") }
    var inFlightKeys by remember(controller, app.accountEpoch, app.vehicleEpoch) {
        mutableStateOf(emptySet<SystemSurfaceActionKey>())
    }
    var initialSyncBusy by remember(controller) { mutableStateOf(false) }
    val presentationMutex = remember(controller, app.accountEpoch, app.vehicleEpoch) { Mutex() }
    var editingSlot by remember { mutableStateOf<WidgetStatSlot?>(null) }
    var statsSegment by remember { mutableStateOf(WidgetStatsSegment.Default) }
    var studioDesign by remember(controller, app.accountEpoch, app.vehicleEpoch) { mutableStateOf(state.design) }
    var studioDesignDirty by remember(controller, app.accountEpoch, app.vehicleEpoch) { mutableStateOf(false) }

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
                    val message = if (!result.ok) Res.string.widget_error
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
            snackbar.showSnackbar(getString(Res.string.widget_error))
        }
    }

    val chargingStatsActive = statsSegment == WidgetStatsSegment.Charging
    val canEditStats = state.enabled && !pageWideBusy && !actionBusy(SystemSurfaceActionKey.Stats)
    val displayedStats = remember(state.stats, state.chargingStats, chargingStatsActive) {
        if (chargingStatsActive) visibleChargingStats(state.chargingStats, state.stats) else visibleWidgetStats(state.stats)
    }
    val displayedMediumStats = remember(state.mediumStats, state.mediumChargingStats, chargingStatsActive) {
        if (chargingStatsActive) visibleMediumChargingStats(state.mediumChargingStats, state.mediumStats)
        else visibleMediumStats(state.mediumStats)
    }
    LaunchedEffect(controller) {
        if (!controller.state.value.loaded) runAction(notifySuccess = false, pageWide = true) { controller.synchronize() }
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
    LaunchedEffect(controller, app.accountEpoch, app.vehicleEpoch) {
        inFlightKeys = emptySet()
        editingSlot = null
        statsSegment = WidgetStatsSegment.Default
        studioDesign = controller.state.value.design
        studioDesignDirty = false
    }
    LaunchedEffect(controller, state.loaded, state.design) {
        if (state.loaded && !studioDesignDirty) studioDesign = state.design
    }

    fun presentation(
        key: SystemSurfaceActionKey,
        vehicle: Boolean? = null,
        charging: Boolean? = null,
        name: Boolean? = null,
        time: Boolean? = null,
        dark: Int? = null,
        stats: List<String>? = null,
        chargingStats: List<String>? = null,
        mediumStats: List<String>? = null,
        mediumChargingStats: List<String>? = null,
        compactLeading: String? = null,
        compactTrailing: String? = null,
        design: SystemSurfaceDesign? = null,
    ) {
        runAction(key) {
            presentationMutex.withLock {
                val latest = controller.state.value
                controller.setPresentation(
                    liveVehicle = vehicle ?: latest.liveVehicle,
                    liveCharging = charging ?: latest.liveCharging,
                    showName = name ?: latest.showName,
                    showTime = time ?: latest.showTime,
                    darkMode = dark ?: latest.darkMode,
                    stats = stats ?: latest.stats,
                    statsHidden = latest.statsHidden,
                    chargingStats = chargingStats,
                    mediumStats = mediumStats,
                    mediumChargingStats = mediumChargingStats,
                    compactLeading = compactLeading,
                    compactTrailing = compactTrailing,
                    design = design ?: latest.design,
                    expectedAccountEpoch = app.accountEpoch,
                    expectedVehicleEpoch = app.vehicleEpoch,
                )
            }
        }
    }

    fun applyStudioDesign(next: SystemSurfaceDesign) {
        studioDesign = next
        studioDesignDirty = true
        presentation(SystemSurfaceActionKey.Design, design = next)
    }

    fun selectStat(slot: WidgetStatSlot, field: String) {
        val key = SystemSurfaceActionKey.Stats
        if (slot.size == WidgetStatSize.Medium) {
            val next = replaceMediumWidgetStat(displayedMediumStats, slot.index, field)
            if (chargingStatsActive) return presentation(key, mediumChargingStats = next)
            return presentation(key, mediumStats = next)
        }
        val next = replaceWidgetStat(displayedStats, slot.index, field)
        if (chargingStatsActive) return presentation(key, chargingStats = next)
        presentation(key, stats = next)
    }

    val themeValues = listOf(-1, 0, 1)
    val themeItems = listOf(
        Res.string.widget_theme_system,
        Res.string.widget_theme_light,
        Res.string.widget_theme_dark,
    ).map { stringResource(it) }
    val themeIndex = themeValues.indexOf(state.darkMode).coerceAtLeast(0)

    val sharingStatusText = when {
        !state.appGroupAvailable -> stringResource(Res.string.widget_status_appgroup_missing)
        state.enabled -> stringResource(Res.string.widget_status_sharing_on)
        else -> stringResource(Res.string.widget_status_sharing_off)
    }

    val liveStatus = when {
        !state.enabled || (!state.liveVehicle && !state.liveCharging) -> Res.string.widget_status_live_off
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

    val sourceSyncText = state.lastSyncAt?.let { formatHomeLocalDateTime(it, "yyyy-MM-dd HH:mm:ss") }
        ?: stringResource(Res.string.widget_studio_not_synced)

    val locationAuthLabel = when (state.locationAuth) {
        "always" -> stringResource(Res.string.widget_location_auth_always)
        "whenInUse" -> stringResource(Res.string.widget_location_auth_when_in_use)
        "denied" -> stringResource(Res.string.widget_location_auth_denied)
        else -> stringResource(Res.string.widget_location_auth_unset)
    }

    CouiPage(
        title = stringResource(Res.string.widget_title),
        onBack = onBack,
        snackbarHostState = snackbar,
        overlays = {
            val slot = editingSlot
            val medium = slot?.size == WidgetStatSize.Medium
            val fields = if (medium) displayedMediumStats else displayedStats
            val labels = if (medium) mediumSlotLabels else widgetSlotLabels
            CouiBottomSheet(
                show = slot != null && canEditStats,
                title = stringResource(Res.string.widget_statistics),
                subtitle = slot?.let { stringResource(labels[it.index]) },
                onDismiss = { editingSlot = null },
            ) {
                RowsCard {
                    widgetStatOptions.forEach { (field, label) ->
                        // Legacy IDs remain readable, but the widget snapshot has no ETA or elapsed charge time.
                        if (field == "fullAt" || field == "charged") return@forEach
                        item(key = field) {
                            val selected = slot != null && fields[slot.index] == field
                            RadioButtonPreference(
                                title = stringResource(label),
                                selected = selected,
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
        // 1. Status overview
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
                        title = stringResource(Res.string.widget_status_live),
                        endActions = { SurfaceTrailingText(liveStatusText, error = liveError) },
                    )
                }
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
                        endActions = { SurfaceTrailingText(stringResource(Res.string.widget_studio_refresh_hint)) },
                        onClick = { runAction(SystemSurfaceActionKey.Refresh, pageWide = true) { controller.refresh() } },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_reload),
                        enabled = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.Runtime),
                        endActions = { SurfaceTrailingText(stringResource(Res.string.widget_studio_runtime_hint)) },
                        onClick = { runAction(SystemSurfaceActionKey.Runtime, notifySuccess = false) { controller.readRuntime(); SystemSurfacesResult(true, "") } },
                    )
                }
            }
        }

        item(key = "sec-studio") {
            PreferenceCategory(title = stringResource(Res.string.widget_studio_title))
        }
        item(key = "card-studio") {
            SystemSurfaceStudio(
                design = studioDesign,
                enabled = state.enabled,
                busy = pageWideBusy || actionBusy(SystemSurfaceActionKey.Design),
                showName = state.showName,
                showTime = state.showTime,
                compactLeading = state.compactLeading,
                compactTrailing = state.compactTrailing,
                chargingStatsActive = chargingStatsActive,
                displayedStats = displayedStats,
                displayedMediumStats = displayedMediumStats,
                onDesignChange = ::applyStudioDesign,
                onCompactLeadingChange = { presentation(SystemSurfaceActionKey.Compact, compactLeading = it) },
                onCompactTrailingChange = { presentation(SystemSurfaceActionKey.Compact, compactTrailing = it) },
                onSlotClick = { medium, index -> editingSlot = WidgetStatSlot(if (medium) WidgetStatSize.Medium else WidgetStatSize.Large, index) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 3. Live Activities (Dynamic Island & Lock Screen)
        item(key = "sec-live") {
            PreferenceCategory(title = stringResource(Res.string.widget_section_live_activity))
        }
        item(key = "card-live") {
            RowsCard {
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_vehicle_activity),
                        checked = state.liveVehicle,
                        enabled = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.LiveVehicle) && state.enabled,
                        onCheckedChange = { presentation(SystemSurfaceActionKey.LiveVehicle, vehicle = it) },
                    )
                }
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_charging_activity),
                        checked = state.liveCharging,
                        enabled = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.LiveCharging) && state.enabled,
                        onCheckedChange = { presentation(SystemSurfaceActionKey.LiveCharging, charging = it) },
                    )
                }
            }
        }

        // 4. Background Location Keep-Alive (Off / Charging-only / Always)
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

        // 5. Widget Appearance
        item(key = "sec-appearance") {
            PreferenceCategory(title = stringResource(Res.string.widget_section_appearance))
        }
        item(key = "card-appearance") {
            RowsCard {
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_show_name),
                        checked = state.showName,
                        enabled = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.ShowName) && state.enabled,
                        onCheckedChange = { presentation(SystemSurfaceActionKey.ShowName, name = it) },
                    )
                }
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_show_time),
                        checked = state.showTime,
                        enabled = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.ShowTime) && state.enabled,
                        onCheckedChange = { presentation(SystemSurfaceActionKey.ShowTime, time = it) },
                    )
                }
                item {
                    CouiOverlayLifetime {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.widget_theme),
                            items = themeItems,
                            selectedIndex = themeIndex,
                            enabled = !pageWideBusy && !actionBusy(SystemSurfaceActionKey.Theme) && state.enabled,
                            onSelectedIndexChange = { index ->
                                val value = themeValues.getOrNull(index) ?: return@OverlayDropdownPreference
                                if (state.darkMode != value) presentation(SystemSurfaceActionKey.Theme, dark = value)
                            },
                        )
                    }
                }
            }
        }

        item(key = "sec-stats") {
            PreferenceCategory(title = stringResource(Res.string.widget_section_stats))
        }
        item(key = "stats-segment") {
            SegmentButton(
                items = listOf(
                    stringResource(Res.string.widget_stats_mode_default),
                    stringResource(Res.string.widget_stats_mode_charging),
                ),
                selectedIndex = statsSegment.ordinal,
                onSelectedIndexChange = { index ->
                    if (!pageWideBusy) statsSegment = WidgetStatsSegment.entries.getOrNull(index)
                        ?: WidgetStatsSegment.Default
                },
                enabled = state.enabled && !pageWideBusy,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
        if (state.enabled) {
            item(key = "sec-stats-medium") {
                PreferenceCategory(title = stringResource(Res.string.widget_stats_medium_title))
            }
            item(key = "card-stats-medium") {
                RowsCard {
                    mediumSlotLabels.forEachIndexed { slotIndex, titleRes ->
                        val fieldKey = displayedMediumStats[slotIndex]
                        val fieldLabel = widgetStatOptions.firstOrNull { it.first == fieldKey }?.second
                            ?: Res.string.widget_stat_total
                        item(key = "medium_$slotIndex") {
                            ArrowPreference(
                                title = stringResource(titleRes),
                                enabled = canEditStats,
                                endActions = { SurfaceTrailingText(stringResource(fieldLabel)) },
                                onClick = { editingSlot = WidgetStatSlot(WidgetStatSize.Medium, slotIndex) },
                            )
                        }
                    }
                }
            }
            item(key = "sec-stats-large") {
                PreferenceCategory(title = stringResource(Res.string.widget_stats_large_title))
            }
            item(key = "card-stats-large") {
                RowsCard {
                    widgetSlotLabels.forEachIndexed { slotIndex, titleRes ->
                        val fieldKey = displayedStats[slotIndex]
                        val fieldLabel = widgetStatOptions.firstOrNull { it.first == fieldKey }?.second
                            ?: Res.string.widget_stat_total
                        item(key = "large_$slotIndex") {
                            ArrowPreference(
                                title = stringResource(titleRes),
                                enabled = canEditStats,
                                endActions = { SurfaceTrailingText(stringResource(fieldLabel)) },
                                onClick = { editingSlot = WidgetStatSlot(WidgetStatSize.Large, slotIndex) },
                            )
                        }
                    }
                }
            }
        }

    }
}

@Composable
private fun SurfaceTrailingText(text: String, error: Boolean = false) {
    Text(
        text = text,
        style = COUITheme.textStyles.bodyM,
        color = if (error) COUITheme.colorScheme.error else COUITheme.colorScheme.labelTertiary,
    )
}

/** 当前正在编辑的统计格：4×2 两格与 4×4 六格各自定位，不共用槽位编号。 */
private enum class SystemSurfaceActionKey {
    LiveVehicle,
    LiveCharging,
    KeepAliveMode,
    ShowName,
    ShowTime,
    Theme,
    Stats,
    Design,
    Compact,
    Refresh,
    Runtime,
}

private enum class WidgetStatsSegment { Default, Charging }

private enum class WidgetStatSize { Medium, Large }
private data class WidgetStatSlot(val size: WidgetStatSize, val index: Int)

private val mediumSlotLabels = listOf(
    Res.string.widget_medium_slot_top, Res.string.widget_medium_slot_bottom,
)

private val widgetSlotLabels = listOf(
    Res.string.widget_slot_tl, Res.string.widget_slot_tm, Res.string.widget_slot_tr,
    Res.string.widget_slot_bl, Res.string.widget_slot_bm, Res.string.widget_slot_br,
)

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

internal fun visibleWidgetStats(stats: List<String>): List<String> {
    val allowed = widgetStatOptions.map { it.first }
    val defaults = listOf("total", "tireFront", "tireRear", "voltage", "integral", "range")
    return (stats.filter { it in allowed } + defaults + allowed).distinct().take(6)
}

/** 4×2 中号两格默认顺序，与原生 `WidgetStatField.defaultMedium` 保持一致。 */
private val mediumStatDefaults = listOf("total", "tirePair")

/** 4×2 中号两格统计；与大号六格各自独立，改大号不会重排这里。 */
internal fun visibleMediumStats(stats: List<String>): List<String> {
    val allowed = widgetStatOptions.map { it.first }
    return (stats.filter { it in allowed } + mediumStatDefaults + allowed).distinct().take(2)
}

/** 4×2 充电态两格：空配置时与原生一致，回落到日常中号顺序而不是另造一套默认值。 */
internal fun visibleMediumChargingStats(stats: List<String>, daily: List<String>): List<String> =
    visibleMediumStats(stats.ifEmpty { daily })

internal fun visibleChargingStats(stats: List<String>, daily: List<String>): List<String> =
    visibleWidgetStats(stats.ifEmpty { daily })

/** 4×2 内选择已在另一格出现的指标时交换两格，和 4×4 的规则一致。 */
internal fun replaceMediumWidgetStat(stats: List<String>, slot: Int, selected: String): List<String> {
    require(slot in 0..1 && widgetStatOptions.any { it.first == selected })
    val result = visibleMediumStats(stats).toMutableList()
    val existing = result.indexOf(selected)
    if (existing >= 0) result[existing] = result[slot]
    result[slot] = selected
    return result
}

internal fun replaceWidgetStat(stats: List<String>, slot: Int, selected: String): List<String> {
    require(slot in 0..5 && widgetStatOptions.any { it.first == selected })
    val result = visibleWidgetStats(stats).toMutableList()
    val existing = result.indexOf(selected)
    if (existing >= 0) result[existing] = result[slot]
    result[slot] = selected
    return result
}
