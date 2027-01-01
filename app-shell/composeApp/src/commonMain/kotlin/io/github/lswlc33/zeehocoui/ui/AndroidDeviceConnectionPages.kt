package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun AndroidDeviceControllerPage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier, searchFocus: String? = null) {
    val listState = rememberLazyListState()
    val flashAlpha = rememberSubpageSearchFlashAlpha(searchFocus != null, listState, 1)
    val highlightColor = searchFocusHighlightColor()
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    val connected = host.controller
    val phase = connected.text("state")
    val busy = phase in setOf("scanning", "connecting", "discovering", "writing")
    val ready = phase in setOf("ready", "done") && host.foreground
    var voltage by remember { mutableIntStateOf(2) }
    var current by remember { mutableIntStateOf(CouiVehicleSettingPolicy.ae4CurrentOptions.lastIndex) }
    var review by remember { mutableStateOf<Map<String, String>?>(null) }
    val factory = stringResource(Res.string.device_parity_cvs_ae4_factory)
    val voltageLabels = CouiVehicleSettingPolicy.ae4VoltageOptions.map { "$it V" }
    val currentLabels = CouiVehicleSettingPolicy.ae4CurrentOptions.map { it?.let { value -> "$value A" } ?: factory }
    val editable = androidDeviceVehicleReady(state)
    val session = LocalDeviceHostSession.current
    // Restore only the existing read/connection flow. Permissions and all writes still require a click.
    LaunchedEffect(session, host.foreground, editable) {
        if (!host.foreground || !editable || session == null) return@LaunchedEffect
        var attempts = 0
        val retryable = setOf("no_devices", "scan_failed", "connect_failed", "connection_failed", "disconnected",
            "connecting_timeout", "discovering_timeout", "discover_failed", "transport_busy")
        val environment = setOf("permission_required", "bluetooth_disabled", "location_disabled")
        while (currentCoroutineContext().isActive && session.state.value.foreground) {
            val projection = session.state.value.controller
            val stateName = projection.text("state")
            val reason = projection.text("reason")
            val shouldConnect = stateName.isBlank() || reason in environment || stateName == "error" && reason in retryable
            if (shouldConnect && attempts < 3) {
                if (attempts > 0) delay(1500)
                val latest = session.state.value.controller
                if (latest.text("state") !in setOf("ready", "done", "scanning", "connecting", "discovering", "writing")) {
                    try {
                        val response = session.perform(DeviceHostCommand(DeviceHostAction.ControllerConnect, mapOf("automatic" to "true")))
                        if (response.code !in setOf("PERMISSION_REQUIRED", "BLUETOOTH_REQUIRED", "LOCATION_REQUIRED")) attempts++
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { break }
                }
            }
            delay(1000)
        }
    }
    fun offer(v: Int = voltage, c: Int = current) {
        if (!ready || busy || !editable) return
        voltage = v; current = c
        review = mapOf("revision" to host.controllerRevision, "voltage" to v.toString(), "current" to c.toString())
    }
    LaunchedEffect(host.controllerRevision, host.foreground) { if (review?.get("revision") != host.controllerRevision || !host.foreground) review = null }
    CouiPage(title = stringResource(Res.string.device_parity_cc_title), onBack = onBack, modifier = modifier, listState = listState,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = review != null, title = stringResource(Res.string.device_parity_cc_save),
                summary = stringResource(Res.string.device_wiring_confirm_controller) + "\n" + voltageLabels[voltage] + " · " + currentLabels[current] + "\n" + connected.text("name"),
                onDismissRequest = { review = null }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { review = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), enabled = ready && !busy && review?.get("revision") == host.controllerRevision, recommended = true) {
                        val captured = review; review = null
                        if (captured != null) feedback.host(DeviceHostAction.ControllerWrite, captured)
                    })
            }
        }) {
        item("connection") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = state?.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.device_parity_ciu_no_vehicle),
                        summary = stringResource(if (!editable) Res.string.device_wiring_read_only else deviceConnectionNotice(phase, connected.text("reason")))) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cc_retry), enabled = editable && !busy && host.foreground,
                        onClick = { review = null; feedback.host(DeviceHostAction.ControllerConnect, emptyMap()) }) }
                    if (connected.text("reason") == "selection_required") (connected["characteristics"] as? JsonArray).orEmpty().forEach { value ->
                        val row = value as? JsonObject ?: return@forEach
                        item { BasicComponent(title = row.text("uuid"), summary = row.text("service"), onClick = {
                            feedback.host(DeviceHostAction.ControllerSelect, mapOf("service" to row.text("service"), "uuid" to row.text("uuid")))
                        }) }
                    }
                }
            }
        }
        item("settings") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).searchFocusFlashOverlay(if (searchFocus in setOf("local-controller", "controller-voltage", "controller-current")) flashAlpha else 0f, highlightColor, 18.dp)) {
                CardListGroup {
                    item { Box(Modifier.fillMaxWidth().searchFocusFlashOverlay(if (searchFocus == "controller-voltage") flashAlpha else 0f, highlightColor, 12.dp)) { SliderPreference(value = voltage.toFloat(), enabled = !busy && review == null,
                        onValueChange = { voltage = it.roundToInt().coerceIn(0, 2); review = null },
                        title = stringResource(Res.string.device_parity_cvs_ae4_voltage), summary = stringResource(Res.string.device_parity_cc_voltage_steps),
                        valueRange = 0f..2f, steps = 1,
                        endActions = { RollingMetric(voltageLabels[voltage], style = COUITheme.textStyles.headlineXS, color = COUITheme.colorScheme.primary) }) } }
                    item { Box(Modifier.fillMaxWidth().searchFocusFlashOverlay(if (searchFocus == "controller-current") flashAlpha else 0f, highlightColor, 12.dp)) { SliderPreference(value = current.toFloat(), enabled = !busy && review == null,
                        onValueChange = { current = it.roundToInt().coerceIn(0, 8); review = null },
                        title = stringResource(Res.string.device_parity_cvs_ae4_current), summary = stringResource(Res.string.device_parity_cc_current_steps),
                        valueRange = 0f..8f, steps = 7,
                        endActions = { RollingMetric(currentLabels[current], style = COUITheme.textStyles.headlineXS, color = COUITheme.colorScheme.primary) }) } }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { offer(2, 7) }, enabled = ready && !busy && editable, modifier = Modifier.weight(1f).searchFocusFlashOverlay(if (searchFocus == "controller-nitro") flashAlpha else 0f, highlightColor, 14.dp), minWidth = 0.dp, minHeight = 48.dp,
                    colors = ButtonDefaults.buttonColors(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cc_nitro_preset)) }
                Button(onClick = { offer() }, enabled = ready && !busy && editable, modifier = Modifier.weight(1f), minWidth = 0.dp, minHeight = 48.dp,
                    colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cc_save)) }
            }
        }
        item("draft_hint") { Text(stringResource(if (phase == "done") Res.string.device_wiring_controller_sent else Res.string.device_parity_cc_not_readings),
            Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary) }
    }
}

@Composable
internal fun AndroidDeviceExternalPage(onBack: () -> Unit, modifier: Modifier = Modifier, searchFocus: String? = null) {
    AndroidDeviceExternalContent(onBack, modifier, deviceHostSnapshot().external, searchFocus = searchFocus)
}

@Composable
internal fun AndroidDeviceInductivePage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier, searchHighlight: Boolean = false) {
    val listState = rememberLazyListState()
    val flashAlpha = rememberSubpageSearchFlashAlpha(searchHighlight, listState, 1)
    val highlightColor = searchFocusHighlightColor()
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    val data = host.inductive
    val busy = (data["busy"] as? JsonPrimitive)?.booleanOrNull == true
    val eligible = androidDeviceOwnedMeter(state)
    val pairable = eligible && (data["canPair"] as? JsonPrimitive)?.booleanOrNull == true && host.foreground && !busy
    var confirm by remember { mutableStateOf(false) }
    val session = LocalDeviceHostSession.current
    LaunchedEffect(session, host.foreground, eligible) {
        if (!host.foreground) { confirm = false; return@LaunchedEffect }
        if (eligible && session != null) {
            try { session.perform(DeviceHostCommand(DeviceHostAction.InductiveRefresh)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback.notice("DEVICE_REQUEST_FAILED") }
        }
    }
    CouiPage(title = stringResource(Res.string.device_parity_ciu_title), onBack = onBack, modifier = modifier, listState = listState,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        actions = {
            IconButton(onClick = { feedback.host(DeviceHostAction.InductiveRefresh, mapOf("explicit" to "true")) },
                enabled = androidDeviceOwnedMeter(state) && !busy && host.foreground) {
                Icon(COUIIcons.Refresh, stringResource(Res.string.device_parity_cap_refresh))
            }
        },
        overlays = {
            CouiOverlayDialog(show = confirm, title = stringResource(Res.string.device_parity_ciu_pair_step_pair),
                summary = stringResource(if (LocalAppHostCapabilities.current.platform == AppHostPlatform.Ios)
                    Res.string.device_wiring_inductive_confirm else Res.string.device_wiring_pair_confirm),
                onDismissRequest = { confirm = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { confirm = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), enabled = pairable, recommended = true) {
                        confirm = false; feedback.host(DeviceHostAction.InductivePair, emptyMap())
                    })
            }
        }) {
        item("vehicle") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu_vehicle_label),
                        summary = state?.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.device_parity_ciu_no_vehicle)) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu_version_label),
                        summary = if (data["ownerVerified"] != JsonPrimitive(true)) stringResource(Res.string.device_parity_ciu_status_unknown)
                        else when ((data["generation"] as? JsonPrimitive)?.intOrNull) {
                            0 -> stringResource(Res.string.device_acceptance_ciu_state_off)
                            1 -> "1.0"
                            2 -> "2.0"
                            3 -> "3.0"
                            else -> stringResource(Res.string.device_parity_ciu_status_unknown)
                        }) }
                    item { BasicComponent(title = stringResource(deviceConnectionNotice(data.text("state"), data.text("reason")))) }
                }
            }
        }
        item("pair_action") {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).searchFocusFlashOverlay(flashAlpha, highlightColor, 16.dp)) {
                Button(onClick = { confirm = true }, enabled = pairable, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
                    Text(stringResource(Res.string.device_parity_ciu_pair_step_pair))
                }
            }
        }
    }
}

@Composable
internal fun AndroidDeviceInductive3Page(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier, searchHighlight: Boolean = false) {
    val listState = rememberLazyListState()
    val flashAlpha = rememberSubpageSearchFlashAlpha(searchHighlight, listState, 1)
    val highlightColor = searchFocusHighlightColor()
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    val data = host.inductive
    val busy = (data["busy"] as? JsonPrimitive)?.booleanOrNull == true
    val generation = (data["generation"] as? JsonPrimitive)?.intOrNull ?: meterInductiveGeneration(null, state?.vehicle?.raw)
    val session = LocalDeviceHostSession.current
    val eligible = androidDeviceOwnedMeter(state)
    val pairable3 = generation == 3 && eligible && host.foreground && !busy
    var confirm3 by remember { mutableStateOf(false) }
    LaunchedEffect(session, host.foreground, eligible) {
        if (!host.foreground) { confirm3 = false; return@LaunchedEffect }
        if (eligible && session != null) {
            try { session.perform(DeviceHostCommand(DeviceHostAction.InductiveRefresh)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback.notice("DEVICE_REQUEST_FAILED") }
        }
    }
    val ble1 = data.text("ble1").ifBlank { state?.vehicle?.raw?.text("bluetoothAddress", "bleMac").orEmpty() }.ifBlank { stringResource(Res.string.device_parity_ciu_status_unknown) }
    val ble2 = data.text("ble2").ifBlank { state?.vehicle?.raw?.text("hmiBluetoothAddress").orEmpty() }.ifBlank { stringResource(Res.string.device_parity_ciu_status_unknown) }
    CouiPage(title = stringResource(Res.string.device_parity_ciu3_title), onBack = onBack, modifier = modifier, listState = listState,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        actions = {
            IconButton(onClick = { feedback.host(DeviceHostAction.InductiveRefresh, mapOf("explicit" to "true")) },
                enabled = androidDeviceOwnedMeter(state) && !busy && host.foreground) {
                Icon(COUIIcons.Refresh, stringResource(Res.string.device_parity_cap_refresh))
            }
        },
        overlays = {
            CouiOverlayDialog(show = confirm3, title = stringResource(Res.string.device_parity_ciu3_pair_action),
                summary = stringResource(Res.string.device_parity_ciu3_pair_confirm), onDismissRequest = { confirm3 = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { confirm3 = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), enabled = pairable3, recommended = true) {
                        confirm3 = false
                        feedback.host(DeviceHostAction.InductivePair, mapOf("generation" to "3"))
                    },
                )
            }
        }) {
        item("vehicle3") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu_vehicle_label),
                        summary = state?.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.device_parity_ciu_no_vehicle)) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu_version_label),
                        summary = when (generation) {
                            0 -> stringResource(Res.string.device_acceptance_ciu_state_off)
                            1 -> "1.0"
                            2 -> "2.0"
                            3 -> "3.0 (C-link OS)"
                            else -> stringResource(Res.string.device_parity_ciu_status_unknown)
                        }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu3_ble1_label), summary = ble1) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu3_ble2_label), summary = ble2) }
                    item { BasicComponent(title = stringResource(deviceConnectionNotice(data.text("state"), data.text("reason")))) }
                    if (generation != 3) {
                        item { BasicComponent(summary = stringResource(Res.string.device_parity_ciu3_not_gen3)) }
                    }
                }
            }
        }
        item("pair_action3") {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).searchFocusFlashOverlay(flashAlpha, highlightColor, 16.dp)) {
                Button(onClick = { confirm3 = true }, enabled = pairable3, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
                    Text(stringResource(Res.string.device_parity_ciu3_pair_action))
                }
            }
        }
        item("flow3") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu3_flow_title),
                        summary = stringResource(Res.string.device_parity_ciu3_flow_body)) }
                }
            }
        }
    }
}
