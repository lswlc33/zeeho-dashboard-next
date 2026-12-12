package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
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

    fun runAction(notifySuccess: Boolean = true, action: suspend () -> SystemSurfacesResult) {
        val identity = controller.repository.captureFeatureIdentity()
        task.run {
            val result = try { action() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { SystemSurfacesResult(false, "SURFACE_HOST_ERROR") }
            if (!controller.repository.featureIdentityCurrent(identity)) return@run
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
    var themeSheetOpen by remember { mutableStateOf(false) }
    var editingSlot by remember { mutableStateOf<Int?>(null) }

    val busy = task.busy || state.busy
    val canShare = app.accountsLoaded && app.vehicle != null && state.supported
    val displayedStats = remember(state.stats) { visibleWidgetStats(state.stats) }

    LaunchedEffect(controller) { runAction(notifySuccess = false) { controller.synchronize() } }
    LaunchedEffect(app.accountEpoch, app.vehicleEpoch) {
        consent = ""
        consentEpoch = null
        themeSheetOpen = false
        editingSlot = null
    }

    fun requestConsent(kind: String) {
        consentEpoch = app.accountEpoch to app.vehicleEpoch
        consent = kind
    }

    fun presentation(
        vehicle: Boolean = state.liveVehicle,
        charging: Boolean = state.liveCharging,
        name: Boolean = state.showName,
        time: Boolean = state.showTime,
        dark: Int = state.darkMode,
        stats: List<String> = state.stats,
        hidden: Boolean = state.statsHidden,
    ) {
        runAction { controller.setPresentation(vehicle, charging, name, time, dark, stats, hidden) }
    }

    val themeLabels = listOf(
        -1 to Res.string.widget_theme_system,
        0 to Res.string.widget_theme_light,
        1 to Res.string.widget_theme_dark,
    )
    val currentThemeLabel = stringResource(
        themeLabels.firstOrNull { it.first == state.darkMode }?.second ?: Res.string.widget_theme_system
    )

    val sharingStatusText = when {
        !state.appGroupAvailable -> stringResource(Res.string.widget_status_appgroup_missing)
        state.enabled -> stringResource(Res.string.widget_status_sharing_on)
        else -> stringResource(Res.string.widget_status_sharing_off)
    }

    val liveStatusText = when {
        !state.liveActivityAuthorized -> stringResource(Res.string.widget_status_live_denied)
        !state.enabled || (!state.liveVehicle && !state.liveCharging) -> stringResource(Res.string.widget_status_live_off)
        state.liveActivityOutcome in setOf("started", "updated") -> stringResource(Res.string.widget_status_live_active)
        else -> stringResource(Res.string.widget_status_live_ready)
    }

    val keepAliveStatusText = when {
        state.keepAliveMode == "off" -> stringResource(Res.string.widget_keepalive_off)
        state.locationAuth == "denied" -> stringResource(Res.string.widget_keepalive_need_perm)
        state.keepAliveActive -> stringResource(Res.string.widget_keepalive_running)
        state.keepAliveMode == "charging" -> stringResource(Res.string.widget_keepalive_waiting_charge)
        else -> stringResource(Res.string.widget_keepalive_need_perm)
    }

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
            CouiOverlayDialog(
                show = consent.isNotEmpty(),
                title = stringResource(
                    if (consent == "background") Res.string.widget_background_confirm else Res.string.widget_enable_confirm
                ),
                summary = stringResource(
                    if (consent == "background") Res.string.widget_background_body else Res.string.widget_enable_body
                ),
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
                            if (approved == "background") {
                                controller.setBackgroundRefresh(
                                    true,
                                    credentialApproved = true,
                                    expectedAccountEpoch = expected.first,
                                    expectedVehicleEpoch = expected.second,
                                )
                            } else {
                                controller.setEnabled(
                                    true,
                                    expectedAccountEpoch = expected.first,
                                    expectedVehicleEpoch = expected.second,
                                )
                            }
                        }
                    },
                )
            }

            CouiBottomSheet(
                show = themeSheetOpen,
                title = stringResource(Res.string.widget_theme),
                onDismiss = { themeSheetOpen = false },
            ) {
                Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                    themeLabels.forEachIndexed { idx, (value, labelRes) ->
                        val choose = {
                            themeSheetOpen = false
                            if (!busy && state.darkMode != value) presentation(dark = value)
                        }
                        BasicComponent(
                            title = stringResource(labelRes),
                            endActions = { RadioButton(selected = state.darkMode == value, onClick = choose) },
                            onClick = choose,
                        )
                        if (idx < themeLabels.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    }
                }
            }

            val slot = editingSlot
            CouiBottomSheet(
                show = slot != null,
                title = slot?.let { stringResource(Res.string.widget_slot, it + 1) },
                onDismiss = { editingSlot = null },
            ) {
                if (slot != null) {
                    val currentKey = displayedStats.getOrElse(slot) { widgetStatOptions.first().first }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 16.dp)
                    ) {
                        widgetStatOptions.forEachIndexed { idx, (key, labelRes) ->
                            val choose = {
                                editingSlot = null
                                if (!busy) presentation(stats = replaceWidgetStat(displayedStats, slot, key))
                            }
                            BasicComponent(
                                title = stringResource(labelRes),
                                endActions = { RadioButton(selected = currentKey == key, onClick = choose) },
                                onClick = choose,
                            )
                            if (idx < widgetStatOptions.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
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
                        endActions = { SurfaceTrailingText(sharingStatusText, error = !state.appGroupAvailable) },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_status_live),
                        endActions = { SurfaceTrailingText(liveStatusText, error = !state.liveActivityAuthorized) },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_keepalive_status),
                        endActions = {
                            SurfaceTrailingText(
                                keepAliveStatusText,
                                error = state.keepAliveMode != "off" && state.locationAuth == "denied",
                            )
                        },
                    )
                }
            }
        }

        // 2. Home screen widget sharing & sync
        item(key = "sec-sharing") {
            PreferenceCategory(title = stringResource(Res.string.widget_section_sharing))
        }
        item(key = "card-sharing") {
            RowsCard {
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_enable),
                        summary = stringResource(Res.string.widget_enable_hint),
                        checked = state.enabled,
                        enabled = !busy && (canShare || state.enabled),
                        onCheckedChange = { checked ->
                            if (checked) requestConsent("sharing") else runAction { controller.setEnabled(false) }
                        },
                    )
                }
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_background),
                        summary = stringResource(Res.string.widget_background_hint),
                        checked = state.backgroundRefresh,
                        enabled = !busy && state.enabled,
                        onCheckedChange = { checked ->
                            if (checked) requestConsent("background") else runAction { controller.setBackgroundRefresh(false) }
                        },
                    )
                }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        LoadingButton(
                            text = stringResource(Res.string.widget_sync),
                            isLoading = busy,
                            loadingText = stringResource(Res.string.ios_working),
                            enabled = state.enabled && canShare,
                            onClick = {
                                runAction {
                                    val result = controller.refresh()
                                    val error = controller.repository.state.value.error
                                    if (error.isBlank()) result else SystemSurfacesResult(false, error)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            materialBackdrop = false,
                        )
                    }
                }
            }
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
                        enabled = !busy && state.enabled,
                        onCheckedChange = { presentation(vehicle = it) },
                    )
                }
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_charging_activity),
                        checked = state.liveCharging,
                        enabled = !busy && state.enabled,
                        onCheckedChange = { presentation(charging = it) },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.widget_activity_hint),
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
                        val select = {
                            if (!busy && !selected) runAction { controller.setKeepAliveMode(mode) }
                        }
                        BasicComponent(
                            title = stringResource(titleRes),
                            summary = stringResource(hintRes),
                            enabled = !busy && state.supported,
                            endActions = {
                                RadioButton(
                                    selected = selected,
                                    enabled = !busy && state.supported,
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
                        enabled = !busy && state.enabled,
                        onCheckedChange = { presentation(name = it) },
                    )
                }
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_show_time),
                        checked = state.showTime,
                        enabled = !busy && state.enabled,
                        onCheckedChange = { presentation(time = it) },
                    )
                }
                item {
                    ArrowPreference(
                        title = stringResource(Res.string.widget_theme),
                        enabled = !busy && state.enabled,
                        endActions = { SurfaceTrailingText(currentThemeLabel) },
                        onClick = { themeSheetOpen = true },
                    )
                }
            }
        }

        // 6. Statistics (all 6 slots grouped cleanly in one card)
        item(key = "sec-stats") {
            PreferenceCategory(title = stringResource(Res.string.widget_section_stats))
        }
        item(key = "card-stats") {
            RowsCard {
                item {
                    SwitchPreference(
                        title = stringResource(Res.string.widget_show_statistics),
                        summary = stringResource(Res.string.widget_stats_hint),
                        checked = !state.statsHidden,
                        enabled = !busy && state.enabled,
                        onCheckedChange = { presentation(hidden = !it) },
                    )
                }
                if (state.enabled && !state.statsHidden) {
                    repeat(6) { slotIndex ->
                        val fieldKey = displayedStats.getOrElse(slotIndex) { widgetStatOptions.first().first }
                        val fieldLabel = widgetStatOptions.firstOrNull { it.first == fieldKey }?.second
                            ?: Res.string.widget_stat_total
                        item {
                            ArrowPreference(
                                title = stringResource(Res.string.widget_slot, slotIndex + 1),
                                enabled = !busy,
                                endActions = { SurfaceTrailingText(stringResource(fieldLabel)) },
                                onClick = { editingSlot = slotIndex },
                            )
                        }
                    }
                }
            }
        }

        // 7. Privacy & Diagnostics
        item(key = "sec-about") {
            PreferenceCategory(title = stringResource(Res.string.widget_section_about))
        }
        item(key = "card-about") {
            RowsCard {
                item {
                    ArrowPreference(
                        title = stringResource(Res.string.widget_reload),
                        enabled = !busy,
                        onClick = { runAction { controller.synchronize() } },
                    )
                }
                item { BasicComponent(title = stringResource(Res.string.widget_controls_hint)) }
                item { BasicComponent(title = stringResource(Res.string.widget_privacy)) }
                item { BasicComponent(title = stringResource(Res.string.widget_limitations)) }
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

/** Selecting an occupied field swaps slots, keeping the native unique-field contract. */
internal fun replaceWidgetStat(stats: List<String>, slot: Int, selected: String): List<String> {
    require(slot in 0..5 && widgetStatOptions.any { it.first == selected })
    val result = visibleWidgetStats(stats).toMutableList()
    val existing = result.indexOf(selected)
    if (existing >= 0) result[existing] = result[slot]
    result[slot] = selected
    return result
}
