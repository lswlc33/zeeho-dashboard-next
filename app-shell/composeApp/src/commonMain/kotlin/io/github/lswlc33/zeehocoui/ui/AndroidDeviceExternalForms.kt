package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.platform.*
import kotlin.math.round
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal typealias AndroidDeviceExternalFamily = DeviceExternalFamily
internal typealias AndroidDeviceExternalRow = DeviceExternalDevice
internal typealias AndroidDeviceExternalSnapshot = DeviceExternalSnapshot
internal fun androidDeviceExternalSecretValid(secret: String): Boolean =
    secret.trim().replace(" ", "").replace(":", "").replace("-", "").let { it.matches(Regex("[0-9]{6}")) || it.matches(Regex("[0-9a-fA-F]{12}")) }

@Composable
private fun AndroidDeviceExternalActionButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        minWidth = 0.dp,
        minHeight = 32.dp,
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(text, style = COUITheme.textStyles.bodyS, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

private fun externalFamilyLabel(family: AndroidDeviceExternalFamily): StringResource = when (family) {
    AndroidDeviceExternalFamily.UNKNOWN -> Res.string.device_parity_cext_family_unknown
    AndroidDeviceExternalFamily.ANT -> Res.string.device_parity_cext_family_ant
    AndroidDeviceExternalFamily.YANYANG -> Res.string.device_parity_cext_family_yanyang
    AndroidDeviceExternalFamily.JBD -> Res.string.device_parity_cext_family_jbd
    AndroidDeviceExternalFamily.GUOXUAN -> Res.string.device_parity_cext_family_guoxuan
    AndroidDeviceExternalFamily.JIKONG -> Res.string.device_parity_cext_family_jikong
    AndroidDeviceExternalFamily.YADI -> Res.string.device_parity_cext_family_yadi
    AndroidDeviceExternalFamily.MINGTANG -> Res.string.device_parity_cext_family_mingtang
    AndroidDeviceExternalFamily.LANBAO -> Res.string.device_parity_cext_family_lanbao
    AndroidDeviceExternalFamily.LUXING -> Res.string.device_parity_cext_family_luxing
    AndroidDeviceExternalFamily.XINGHENG -> Res.string.device_parity_cext_family_xingheng
    AndroidDeviceExternalFamily.ZHIBA -> Res.string.device_parity_cext_family_zhiba
    AndroidDeviceExternalFamily.SHANCHONG -> Res.string.device_parity_cext_family_shanchong
    AndroidDeviceExternalFamily.XIAOHA -> Res.string.device_parity_cext_family_xiaoha
}

@Composable
private fun DeviceExternalSnapshot.timedOut(): Boolean =
    stale && LocalAppHostCapabilities.current.platform == AppHostPlatform.Ios

private fun externalConnectionLabel(state: String, timedOut: Boolean): StringResource =
    if (timedOut) Res.string.device_acceptance_cext_error_timeout else when (state) {
        "CONNECTING" -> Res.string.device_acceptance_cext_connecting
        "DISCOVERING" -> Res.string.device_acceptance_cext_discovering
        "SUBSCRIBING" -> Res.string.device_acceptance_cext_subscribing
        "WAITING_DATA" -> Res.string.device_acceptance_cext_waiting_data
        "CONNECTED" -> Res.string.device_acceptance_cext_connected
        "RECONNECTING" -> Res.string.device_acceptance_cext_reconnecting
        else -> Res.string.device_acceptance_cext_disconnected
    }

private fun externalErrorLabel(error: String): StringResource = when (error) {
    "PERMISSION" -> Res.string.device_acceptance_cext_error_permission
    "BLUETOOTH_OFF" -> Res.string.device_acceptance_cext_error_bluetooth
    "LOCATION_OFF" -> Res.string.device_acceptance_cext_error_location
    "SCAN_FAILED", "SCAN_COOLDOWN" -> Res.string.device_acceptance_cext_error_scan
    "UNSUPPORTED_GATT" -> Res.string.device_acceptance_cext_error_gatt
    "NOTIFY_FAILED" -> Res.string.device_acceptance_cext_error_notify
    "WRITE_FAILED" -> Res.string.device_acceptance_cext_error_write
    "DATA_TIMEOUT" -> Res.string.device_acceptance_cext_error_timeout
    "UNSUPPORTED_FAMILY" -> Res.string.device_acceptance_cext_error_family
    "INVALID_SECRET" -> Res.string.device_acceptance_cext_error_secret
    "STORAGE_FAILED" -> Res.string.device_acceptance_cext_error_storage
    else -> Res.string.device_acceptance_cext_error_connect
}

@Composable
private fun LanbaoMatchingCode(secret: String, onChange: (String) -> Unit) {
    InputPreference(value = secret, onValueChange = { onChange(it.take(12)) },
        title = stringResource(Res.string.device_parity_cext_secret_title), hint = stringResource(Res.string.device_parity_cext_secret_hint),
        maxCount = 12, showPasswordToggle = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
        errorMessage = if (secret.isEmpty() || androidDeviceExternalSecretValid(secret)) "" else stringResource(Res.string.device_parity_cext_secret_invalid))
}

@Composable
internal fun AndroidDeviceExternalContent(onBack: () -> Unit, modifier: Modifier, snapshot: AndroidDeviceExternalSnapshot, searchFocus: String? = null) {
    val listState = rememberLazyListState()
    val targetIndex = when (searchFocus) { "external-scan" -> if (snapshot.telemetryDevice != null) 2 else 1; else -> if (snapshot.telemetryDevice != null) 1 else 0 }
    val flashAlpha = rememberSubpageSearchFlashAlpha(searchFocus != null, listState, targetIndex)
    val highlightColor = searchFocusHighlightColor()
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    var candidate by remember { mutableStateOf<AndroidDeviceExternalRow?>(null) }
    var retryId by remember { mutableStateOf<String?>(null) }
    var forget by remember { mutableStateOf<String?>(null) }
    var family by remember { mutableStateOf(AndroidDeviceExternalFamily.UNKNOWN) }
    var secret by remember { mutableStateOf("") }
    val ios = LocalAppHostCapabilities.current.platform == AppHostPlatform.Ios
    fun dismiss() { candidate = null; retryId = null; secret = "" }
    LaunchedEffect(snapshot.vehicleAvailable) { if (!snapshot.vehicleAvailable) { dismiss(); forget = null } }
    CouiPage(title = stringResource(Res.string.device_parity_cext_title), onBack = onBack, modifier = modifier, listState = listState,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = candidate != null && snapshot.vehicleAvailable, title = stringResource(Res.string.device_parity_cext_connect_title),
                summary = candidate?.name?.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) },
                onDismissRequest = ::dismiss, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_connect_hint)) }
                            item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_cext_family),
                                items = AndroidDeviceExternalFamily.entries.map { stringResource(externalFamilyLabel(it)) },
                                selectedIndex = family.ordinal, onSelectedIndexChange = { index ->
                                    family = AndroidDeviceExternalFamily.entries[index]
                                    secret = if (family == AndroidDeviceExternalFamily.LANBAO) "666666" else ""
                                }) } }
                            if (family == AndroidDeviceExternalFamily.UNKNOWN) item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_select_family)) }
                            else if (!family.supportsConnection) item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_identify_only)) }
                            if (family == AndroidDeviceExternalFamily.LANBAO) {
                                item { LanbaoMatchingCode(secret) { secret = it } }
                                item { BasicComponent(summary = stringResource(if (ios) Res.string.device_wiring_lanbao_session else Res.string.device_parity_cext_secret_note)) }
                            }
                        }
                    }
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_cancel)) { dismiss() },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_connect_remember), recommended = true,
                        enabled = host.foreground && snapshot.vehicleAvailable && snapshot.permissionGranted && snapshot.bluetoothSupported && snapshot.bluetoothEnabled &&
                            candidate?.let { chosen -> snapshot.devices.any { it.id == chosen.id } } == true && family.supportsConnection &&
                            (family != AndroidDeviceExternalFamily.LANBAO || androidDeviceExternalSecretValid(secret))) {
                        val chosen = candidate?.takeIf { current ->
                            host.foreground && snapshot.vehicleAvailable && snapshot.permissionGranted && snapshot.bluetoothSupported &&
                                snapshot.bluetoothEnabled && snapshot.devices.any { it.id == current.id } && family.supportsConnection &&
                                (family != AndroidDeviceExternalFamily.LANBAO || androidDeviceExternalSecretValid(secret))
                        }
                        if (chosen != null) {
                            val parameters = mapOf("id" to chosen.id, "family" to family.name, "secret" to secret)
                            dismiss()
                            feedback.host(DeviceHostAction.ExternalConnect, parameters)
                        }
                    })
            }
            CouiOverlayDialog(show = retryId != null && retryId == snapshot.remembered?.id && snapshot.vehicleAvailable,
                title = stringResource(Res.string.device_parity_cext_connect_title),
                summary = snapshot.remembered?.name, onDismissRequest = ::dismiss, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item { LanbaoMatchingCode(secret) { secret = it } }
                            item { BasicComponent(summary = stringResource(Res.string.device_wiring_lanbao_session)) }
                        }
                    }
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_cancel)) { dismiss() },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_retry_short), recommended = true,
                        enabled = host.foreground && snapshot.vehicleAvailable && !snapshot.busy && snapshot.needsMatchingCode &&
                            retryId == snapshot.remembered?.id && androidDeviceExternalSecretValid(secret)) {
                        val id = retryId
                        if (id != null && id == snapshot.remembered?.id && host.foreground && snapshot.vehicleAvailable &&
                            !snapshot.busy && snapshot.needsMatchingCode && androidDeviceExternalSecretValid(secret)) {
                            val parameters = mapOf("id" to id, "secret" to secret)
                            dismiss()
                            feedback.host(DeviceHostAction.ExternalRetry, parameters)
                        }
                    })
            }
            CouiOverlayDialog(show = forget != null && forget == snapshot.remembered?.id && snapshot.vehicleAvailable,
                title = stringResource(Res.string.device_parity_cext_forget_title), summary = stringResource(Res.string.device_parity_cext_forget_body), onDismissRequest = { forget = null }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_keep)) { forget = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_forget),
                        enabled = host.foreground && snapshot.vehicleAvailable && forget == snapshot.remembered?.id, recommended = true) {
                        val id = forget; forget = null
                        if (host.foreground && snapshot.vehicleAvailable && id != null && snapshot.remembered?.id == id) {
                            feedback.host(DeviceHostAction.ExternalForget, mapOf("id" to id))
                        }
                    })
            }
        }) {
        if (snapshot.telemetryDevice != null) item("telemetry") { AndroidDeviceExternalTelemetry(snapshot) }
        if (!snapshot.vehicleAvailable) item("vehicle_required") { EmptyState(title = stringResource(Res.string.device_acceptance_cext_vehicle_required)) }
        else {
            item("remembered") {
                PreferenceCategory(title = stringResource(Res.string.device_parity_cext_remembered_title))
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).searchFocusFlashOverlay(if (searchFocus in setOf("local-external-device", "external-remembered")) flashAlpha else 0f, highlightColor, 18.dp)) { CardListGroup { item {
                    val row = snapshot.remembered ?: snapshot.telemetryDevice
                    BasicComponent(title = row?.name?.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) }
                        ?: stringResource(Res.string.device_parity_cext_remembered_empty),
                        summary = row?.let { stringResource(externalFamilyLabel(it.family)) + " · " + it.id + "\n" + stringResource(externalConnectionLabel(snapshot.connection, snapshot.timedOut())) }
                            ?: stringResource(Res.string.device_parity_cext_remembered_hint), endActions = {
                            snapshot.remembered?.let { remembered -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                val disconnected = snapshot.connection in setOf("DISCONNECTED", "RECONNECTING")
                                AndroidDeviceExternalActionButton(
                                    text = stringResource(if (disconnected) Res.string.device_parity_cext_retry_short else Res.string.device_parity_cext_disconnect_short),
                                    enabled = host.foreground && snapshot.vehicleAvailable && snapshot.remembered?.id == remembered.id,
                                    onClick = {
                                        if (host.foreground && snapshot.vehicleAvailable && snapshot.remembered?.id == remembered.id) {
                                            when {
                                                !disconnected -> feedback.host(DeviceHostAction.ExternalDisconnect, emptyMap())
                                                snapshot.needsMatchingCode -> { secret = ""; retryId = remembered.id }
                                                else -> feedback.host(DeviceHostAction.ExternalRetry, mapOf("id" to remembered.id))
                                            }
                                        }
                                    },
                                )
                                AndroidDeviceExternalActionButton(
                                    text = stringResource(Res.string.device_parity_cext_forget_short),
                                    enabled = host.foreground && snapshot.vehicleAvailable && snapshot.remembered?.id == remembered.id,
                                    onClick = { if (host.foreground && snapshot.vehicleAvailable && snapshot.remembered?.id == remembered.id) forget = remembered.id },
                                )
                            } }
                        })
                } } }
            }
            item("scan") {
                PreferenceCategory(title = stringResource(Res.string.device_parity_cext_scan_title))
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).searchFocusFlashOverlay(if (searchFocus == "external-scan") flashAlpha else 0f, highlightColor, 18.dp)) { CardListGroup {
                    item {
                        val label = when {
                            !snapshot.permissionGranted -> if (snapshot.locationRequired) Res.string.device_acceptance_cext_allow_location_permission else Res.string.device_acceptance_cext_allow_permission
                            !snapshot.bluetoothEnabled -> Res.string.device_acceptance_cext_enable_bluetooth
                            snapshot.locationRequired && !snapshot.locationEnabled -> Res.string.device_acceptance_cext_enable_location
                            snapshot.scanning -> Res.string.device_wiring_stop_scan
                            else -> Res.string.device_parity_cext_start_scan
                        }
                        BasicComponent(title = stringResource(if (!snapshot.bluetoothSupported) Res.string.device_acceptance_cext_unsupported_bluetooth else if (snapshot.scanning) Res.string.device_wiring_scanning else Res.string.device_parity_cext_scan_stopped),
                            summary = stringResource(when {
                                !snapshot.permissionGranted -> Res.string.device_acceptance_cext_permission_hint
                                snapshot.locationRequired && !snapshot.locationEnabled -> Res.string.device_acceptance_cext_location_hint
                                else -> Res.string.device_parity_cext_scan_hint
                            }), endActions = { AndroidDeviceExternalActionButton(
                                text = stringResource(label), enabled = snapshot.bluetoothSupported && host.foreground,
                                onClick = {
                                    if (host.foreground && snapshot.bluetoothSupported) {
                                        feedback.host(if (snapshot.scanning) DeviceHostAction.ExternalStopScan else DeviceHostAction.ExternalScan, emptyMap())
                                    }
                                },
                            ) })
                    }
                    if (snapshot.error.isNotBlank()) item { BasicComponent(title = stringResource(Res.string.device_acceptance_cext_error_title), summary = stringResource(externalErrorLabel(snapshot.error))) }
                    if (!snapshot.permissionGranted && snapshot.bluetoothSupported) item { BasicComponent(
                        title = stringResource(Res.string.device_acceptance_cext_permission_settings), enabled = host.foreground,
                        onClick = { if (host.foreground) feedback.host(DeviceHostAction.ExternalPermissionSettings, emptyMap()) }) }
                } }
            }
            if (snapshot.devices.isEmpty()) item("empty") {
                EmptyState(title = stringResource(Res.string.device_parity_cext_no_devices))
                Text(stringResource(Res.string.device_parity_cext_no_devices_hint), Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            } else item("results") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
                    snapshot.devices.forEach { row -> item {
                        val labels = buildList {
                            add(stringResource(externalFamilyLabel(row.family)))
                            if (!row.family.supportsConnection && row.family != AndroidDeviceExternalFamily.UNKNOWN) add(stringResource(Res.string.device_parity_cext_identify_only))
                            if (snapshot.remembered?.id == row.id) add(stringResource(Res.string.device_acceptance_cext_remembered_tag))
                        }
                        BasicComponent(title = row.name.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) }, summary = labels.joinToString(" · ") + "\n" + row.id,
                            endActions = { row.rssi?.let {
                                RollingMetric(stringResource(Res.string.device_parity_cext_rssi, it),
                                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                                    rollOnesDigit = false, overflow = TextOverflow.Clip)
                            } },
                            onClick = { candidate = row; family = row.family; secret = if (row.family == AndroidDeviceExternalFamily.LANBAO) "666666" else "" })
                    } }
                } }
            }
        }
    }
}

internal fun androidDeviceNumber(value: Double?, digits: Int = 1, unit: String = ""): String {
    if (value == null || !value.isFinite()) return "—"
    val scale = when (digits) { 0 -> 1.0; 2 -> 100.0; 3 -> 1000.0; else -> 10.0 }
    val rounded = round(value * scale) / scale
    return (if (digits == 0) rounded.toLong().toString() else rounded.toString()) + if (unit.isEmpty()) "" else " " + unit
}

internal val DeviceExternalSnapshot.hasHomeTelemetry: Boolean
    get() = connected && vehicleAvailable && permissionGranted && bluetoothSupported && bluetoothEnabled &&
        connection in setOf("WAITING_DATA", "CONNECTED") && telemetryDevice != null && telemetryDevice.id == remembered?.id

@Composable
internal fun AndroidDeviceExternalTelemetry(snapshot: DeviceExternalSnapshot, onClick: (() -> Unit)? = null) {
    val device = snapshot.telemetryDevice ?: return
    val timedOut = snapshot.timedOut()
    val data = snapshot.takeUnless { timedOut }
    val values = listOf(
        Res.string.device_acceptance_cext_voltage to androidDeviceNumber(data?.voltage, 2),
        Res.string.device_acceptance_cext_current to androidDeviceNumber(data?.current, 2),
        Res.string.device_acceptance_cext_power to androidDeviceNumber(data?.power, 0),
        Res.string.device_acceptance_cext_delta to androidDeviceNumber(data?.deltaVoltage?.times(1000), 0),
        Res.string.device_acceptance_cext_temperature to androidDeviceNumber(data?.temperature, 1),
        Res.string.device_acceptance_cext_charge_state to stringResource(when (data?.chargeState) {
            "CHARGING" -> Res.string.device_acceptance_cext_charging
            "DISCHARGING" -> Res.string.device_acceptance_cext_discharging
            "IDLE" -> Res.string.device_acceptance_cext_idle
            else -> Res.string.device_wiring_unknown
        }))
    val surface = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)
    MediaHomeSurfaceCard(surface.then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(device.name.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) }, Modifier.weight(1f), style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(externalConnectionLabel(snapshot.connection, timedOut)), Modifier.weight(1f),
                    style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.End, maxLines = 2)
            }
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                values.chunked(3).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, value) -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(label), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
                        val color = if (snapshot.stale) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelPrimary
                        if (label == Res.string.device_acceptance_cext_charge_state) {
                            Text(value, style = COUITheme.textStyles.headlineXS, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        } else {
                            RollingMetric(value, style = COUITheme.textStyles.headlineXS, color = color,
                                rollOnesDigit = label == Res.string.device_acceptance_cext_temperature)
                        }
                    } }
                } }
            }
        }
    }
}
