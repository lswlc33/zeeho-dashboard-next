package io.github.lswlc33.zeehowebnext

import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CompProgressIndicator
import io.github.suqi8.coui.kmp.basic.CompProgressIndicatorType
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private object ExternalDevicesUiDefaults {
    val Margin = 16.dp
    val Gap = 12.dp
    val Corner = 18.dp
}

/** UI owns page visibility only; the host owns foreground lifecycle and controller disposal. */
@Composable
fun CouiExternalDevicesPage(
    controller: ExternalDeviceController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val context = LocalContext.current
    var candidate by remember(controller) { mutableStateOf<ExternalScanDevice?>(null) }
    var family by remember(controller) { mutableStateOf(ExternalFamily.UNKNOWN) }
    // Deliberately not rememberSaveable: a plaintext matching code must not enter saved state.
    var secret by remember(controller) { mutableStateOf("") }
    var forgetCandidate by remember(controller) { mutableStateOf<ExternalRememberedDevice?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        controller.refreshEnvironment()
        if (ExternalDeviceController.missingPermissions(context).isEmpty()) controller.startScan()
    }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.refreshEnvironment()
    }
    val locationSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.refreshEnvironment()
    }
    DisposableEffect(controller) {
        controller.setPageVisible(true)
        onDispose { controller.setPageVisible(false) }
    }
    fun dismissConnect() { candidate = null; family = ExternalFamily.UNKNOWN; secret = "" }
    fun choose(device: ExternalScanDevice) {
        candidate = device
        family = device.family
        secret = if (device.family == ExternalFamily.LANBAO) "666666" else ""
    }
    fun scanAction() {
        when {
            state.scanning -> controller.stopScan()
            !state.permissionGranted -> {
                val missing = ExternalDeviceController.missingPermissions(context)
                if (missing.isNotEmpty()) permission.launch(missing) else controller.refreshEnvironment()
            }
            !state.bluetoothEnabled -> try {
                enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: ActivityNotFoundException) { controller.refreshEnvironment() }
            catch (_: SecurityException) { controller.refreshEnvironment() }
            Build.VERSION.SDK_INT < 31 && !state.locationEnabled -> try {
                locationSettings.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            } catch (_: ActivityNotFoundException) { controller.refreshEnvironment() }
            else -> controller.startScan()
        }
    }
    BackHandler {
        when {
            candidate != null -> dismissConnect()
            forgetCandidate != null -> forgetCandidate = null
            else -> onBack()
        }
    }
    val shownDevice = state.remembered ?: state.activeDevice
    val scanActionLabel = when {
        state.scanning -> R.string.cext_stop_scan
        !state.permissionGranted && Build.VERSION.SDK_INT < 31 -> R.string.cext_allow_location_permission
        !state.permissionGranted -> R.string.cext_allow_permission
        !state.bluetoothEnabled -> R.string.cext_enable_bluetooth
        Build.VERSION.SDK_INT < 31 && !state.locationEnabled -> R.string.cext_enable_location
        else -> R.string.cext_start_scan
    }
    CouiPage(
        title = stringResource(R.string.cext_title), modifier = modifier, onBack = onBack,
        wide = isWideWindow(),
        overlays = {
            val chosen = candidate
            val secretValid = family != ExternalFamily.LANBAO || externalSecretValid(secret)
            val families = listOf(ExternalFamily.UNKNOWN) + ExternalFamily.values().filter { it != ExternalFamily.UNKNOWN }
            CouiOverlayDialog(
                show = chosen != null,
                title = stringResource(R.string.cext_connect_title),
                summary = chosen?.let { it.name.ifBlank { context.getString(R.string.cext_unnamed_device) } },
                onDismissRequest = ::dismissConnect,
                customContent = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item { BasicComponent(summary = stringResource(R.string.cext_connect_hint)) }
                            item {
                                OverlayDropdownPreference(
                                    title = stringResource(R.string.cext_family),
                                    items = families.map { stringResource(externalFamilyLabel(it)) },
                                    selectedIndex = families.indexOf(family).coerceAtLeast(0),
                                    onSelectedIndexChange = { index ->
                                        family = families[index]
                                        secret = if (family == ExternalFamily.LANBAO) "666666" else ""
                                    },
                                )
                            }
                            if (family == ExternalFamily.UNKNOWN) item {
                                BasicComponent(summary = stringResource(R.string.cext_select_family))
                            } else if (!family.supportsConnection) item {
                                BasicComponent(summary = stringResource(R.string.cext_identify_only))
                            }
                            if (family == ExternalFamily.LANBAO) {
                                item {
                                    InputPreference(
                                        value = secret,
                                        onValueChange = { secret = it.take(12) },
                                        title = stringResource(R.string.cext_secret_title),
                                        hint = stringResource(R.string.cext_secret_hint),
                                        maxCount = 12,
                                        showPasswordToggle = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                        visualTransformation = PasswordVisualTransformation(),
                                        errorMessage = if (secretValid) "" else stringResource(R.string.cext_secret_invalid),
                                    )
                                }
                                item { BasicComponent(summary = stringResource(R.string.cext_secret_note)) }
                            }
                        }
                    }
                },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cext_cancel)) { dismissConnect() },
                    positive = DialogButtonBarAction(
                        stringResource(R.string.cext_connect_remember),
                        enabled = chosen != null && family != ExternalFamily.UNKNOWN && family.supportsConnection && secretValid,
                    ) {
                        val device = candidate
                        val selectedFamily = family
                        val matchingCode = secret
                        dismissConnect()
                        if (device != null) controller.connect(device, selectedFamily, matchingCode)
                    },
                )
            }
            CouiOverlayDialog(
                show = forgetCandidate != null, title = stringResource(R.string.cext_forget_title),
                summary = stringResource(R.string.cext_forget_body),
                onDismissRequest = { forgetCandidate = null },
            ) {
                DialogButtonBar(
                    negative = null,
                    positive = DialogButtonBarAction(stringResource(R.string.cext_keep)) { forgetCandidate = null },
                    neutral = DialogButtonBarAction(stringResource(R.string.cext_forget)) {
                        val forgotten = forgetCandidate
                        forgetCandidate = null
                        if (forgotten != null && controller.state.value.remembered?.id == forgotten.id) controller.forget()
                    },
                )
            }
        },
    ) {
        if (state.telemetryDevice != null) item(key = "external_telemetry") {
            ExternalTelemetrySurface(state, Modifier.fillMaxWidth().padding(horizontal = ExternalDevicesUiDefaults.Margin)
                .padding(bottom = ExternalDevicesUiDefaults.Margin))
        }
        item(key = "external_remembered") {
            PreferenceCategory(title = stringResource(if (state.remembered == null && state.activeDevice != null)
                R.string.cext_session_title else R.string.cext_remembered_title))
            ExternalPreferenceCard {
                item {
                    BasicComponent(
                        title = shownDevice?.name?.ifBlank { stringResource(R.string.cext_unnamed_device) }
                            ?: stringResource(R.string.cext_remembered_empty),
                        summary = shownDevice?.let {
                            stringResource(externalFamilyLabel(it.family)) + " · " + it.id + "\n" +
                                stringResource(externalConnectionLabel(state.connection))
                        } ?: stringResource(R.string.cext_remembered_hint),
                    )
                }
                if (state.remembered != null && state.connection in setOf(ExternalConnectionState.DISCONNECTED, ExternalConnectionState.RECONNECTING)) item {
                    BasicComponent(title = stringResource(R.string.cext_retry), onClick = controller::retry)
                }
                if (state.connection != ExternalConnectionState.DISCONNECTED) item {
                    BasicComponent(title = stringResource(R.string.cext_disconnect), onClick = controller::disconnect)
                }
                if (state.remembered != null) item {
                    BasicComponent(title = stringResource(R.string.cext_forget), onClick = { forgetCandidate = state.remembered })
                }
            }
        }
        item(key = "external_scan_controls") {
            PreferenceCategory(title = stringResource(R.string.cext_scan_title))
            ExternalPreferenceCard {
                item { BasicComponent(summary = stringResource(R.string.cext_scan_hint)) }
                item {
                    BasicComponent(
                        title = stringResource(if (!state.bluetoothSupported) R.string.cext_unsupported_bluetooth
                            else if (state.scanning) R.string.cext_scanning else R.string.cext_scan_stopped),
                        summary = when {
                            !state.permissionGranted -> stringResource(R.string.cext_permission_hint)
                            Build.VERSION.SDK_INT < 31 && !state.locationEnabled -> stringResource(R.string.cext_location_hint)
                            else -> null
                        },
                        endActions = { if (state.scanning) CompProgressIndicator(type = CompProgressIndicatorType.Small) },
                    )
                }
                state.error?.let { error -> item {
                    BasicComponent(title = stringResource(R.string.cext_error_title), summary = stringResource(externalErrorLabel(error)))
                } }
                item {
                    BasicComponent(title = stringResource(scanActionLabel), enabled = state.bluetoothSupported,
                        onClick = ::scanAction)
                }
                if (!state.permissionGranted && state.bluetoothSupported) item {
                    BasicComponent(title = stringResource(R.string.cext_permission_settings), onClick = {
                        try {
                            locationSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)))
                        } catch (_: ActivityNotFoundException) { controller.refreshEnvironment() }
                    })
                }
            }
        }
        if (state.devices.isEmpty()) item(key = "external_empty") {
            EmptyState(title = stringResource(R.string.cext_no_devices))
            Text(stringResource(R.string.cext_no_devices_hint),
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
        items(state.devices, key = { "external_scan_" + it.id }) { device ->
            ExternalPreferenceCard {
                item {
                    val labels = buildList {
                        add(stringResource(externalFamilyLabel(device.family)))
                        if (!device.family.supportsConnection && device.family != ExternalFamily.UNKNOWN) add(stringResource(R.string.cext_identify_only))
                        if (state.remembered?.id == device.id) add(stringResource(R.string.cext_remembered_tag))
                        if (state.activeDevice?.id == device.id) add(stringResource(R.string.cext_active_tag))
                    }
                    BasicComponent(
                        title = device.name.ifBlank { stringResource(R.string.cext_unnamed_device) },
                        summary = labels.joinToString(" · ") + "\n" + device.id,
                        endActions = { Text(stringResource(R.string.cext_rssi, device.rssi),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary) },
                        onClick = { choose(device) },
                    )
                }
                item {
                    val none = stringResource(R.string.cext_none_advertised)
                    BasicComponent(title = stringResource(R.string.cext_services), summary =
                        stringResource(R.string.cext_service_list, device.serviceUuids.joinToString().ifBlank { none }) + "\n" +
                            stringResource(R.string.cext_manufacturer_list,
                                device.manufacturerIds.joinToString { String.format(Locale.ROOT, "0x%04X", it) }.ifBlank { none }))
                }
            }
        }
        item(key = "external_gatt_note") {
            Text(stringResource(R.string.cext_services_hint), modifier = Modifier.padding(horizontal = 24.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
    }
}

/** Shared home/page preview. Values and charge direction have already been normalized by the controller. */
@Composable
fun CouiExternalTelemetryCard(
    state: ExternalDevicesState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.telemetryDevice != null) ExternalTelemetrySurface(state, modifier, onClick)
}

@Composable
private fun ExternalTelemetrySurface(
    state: ExternalDevicesState,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val unknown = stringResource(R.string.cext_unknown_value)
    val reading = state.reading
    val values = listOf(
        R.string.cext_voltage to externalNumber(reading.voltage, 2, unknown),
        R.string.cext_current to externalNumber(reading.current, 2, unknown),
        R.string.cext_power to externalNumber(reading.power, 0, unknown),
        R.string.cext_delta to externalNumber(reading.deltaVoltage?.times(1000.0), 0, unknown),
        R.string.cext_temperature to externalNumber(reading.temperature, 1, unknown),
        R.string.cext_charge_state to when (reading.chargeState) {
            ExternalChargeState.CHARGING -> stringResource(R.string.cext_charging)
            ExternalChargeState.DISCHARGING -> stringResource(R.string.cext_discharging)
            ExternalChargeState.IDLE -> stringResource(R.string.cext_idle)
            null -> unknown
        },
    )
    Card(modifier = modifier, cornerRadius = ExternalDevicesUiDefaults.Corner,
        insideMargin = PaddingValues(14.dp), onClick = onClick) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Text(state.telemetryDevice?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.cext_unnamed_device),
                modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyM,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(externalConnectionLabel(state.connection)), modifier = Modifier.weight(1f),
                style = COUITheme.textStyles.bodyXS, textAlign = TextAlign.End,
                color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
        }
        Column(Modifier.fillMaxWidth().padding(vertical = ExternalDevicesUiDefaults.Gap),
            verticalArrangement = Arrangement.spacedBy(ExternalDevicesUiDefaults.Gap)) {
            values.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, value) ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(stringResource(label), style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
                            Text(value, style = COUITheme.textStyles.headlineXS,
                                color = if (state.stale) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelPrimary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        val description = when {
            state.lastDataAtMs <= 0 -> stringResource(R.string.cext_no_data)
            state.stale -> stringResource(R.string.cext_stale)
            else -> stringResource(R.string.cext_last_data,
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(state.lastDataAtMs)))
        }
        Text(description, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
        Text(stringResource(R.string.cext_sign_note), modifier = Modifier.padding(top = 4.dp),
            style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
    }
}

@Composable
private fun ExternalPreferenceCard(content: io.github.suqi8.coui.kmp.basic.CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = ExternalDevicesUiDefaults.Margin)
        .padding(bottom = ExternalDevicesUiDefaults.Margin), cornerRadius = ExternalDevicesUiDefaults.Corner,
        insideMargin = PaddingValues(0.dp)) {
        CardListGroup(content = content)
    }
}

private fun externalNumber(value: Double?, decimals: Int, unknown: String): String =
    value?.takeIf { it.isFinite() }?.let { String.format(Locale.getDefault(), "%." + decimals + "f", it) } ?: unknown

private fun externalSecretValid(value: String): Boolean =
    value.matches(Regex("[0-9]{6}")) || value.matches(Regex("[0-9a-fA-F]{12}"))

private fun externalFamilyLabel(family: ExternalFamily): Int = when (family) {
    ExternalFamily.ANT -> R.string.cext_family_ant
    ExternalFamily.YANYANG -> R.string.cext_family_yanyang
    ExternalFamily.JBD -> R.string.cext_family_jbd
    ExternalFamily.JIKONG -> R.string.cext_family_jikong
    ExternalFamily.YADI -> R.string.cext_family_yadi
    ExternalFamily.MINGTANG -> R.string.cext_family_mingtang
    ExternalFamily.LANBAO -> R.string.cext_family_lanbao
    ExternalFamily.LUXING -> R.string.cext_family_luxing
    ExternalFamily.XINGHENG -> R.string.cext_family_xingheng
    ExternalFamily.ZHIBA -> R.string.cext_family_zhiba
    ExternalFamily.SHANCHONG -> R.string.cext_family_shanchong
    ExternalFamily.XIAOHA -> R.string.cext_family_xiaoha
    ExternalFamily.UNKNOWN -> R.string.cext_family_unknown
}

private fun externalConnectionLabel(connection: ExternalConnectionState): Int = when (connection) {
    ExternalConnectionState.DISCONNECTED -> R.string.cext_disconnected
    ExternalConnectionState.CONNECTING -> R.string.cext_connecting
    ExternalConnectionState.DISCOVERING -> R.string.cext_discovering
    ExternalConnectionState.SUBSCRIBING -> R.string.cext_subscribing
    ExternalConnectionState.WAITING_DATA -> R.string.cext_waiting_data
    ExternalConnectionState.CONNECTED -> R.string.cext_connected
    ExternalConnectionState.RECONNECTING -> R.string.cext_reconnecting
}

private fun externalErrorLabel(error: ExternalError): Int = when (error) {
    ExternalError.PERMISSION -> R.string.cext_error_permission
    ExternalError.BLUETOOTH_OFF -> R.string.cext_error_bluetooth
    ExternalError.LOCATION_OFF -> R.string.cext_error_location
    ExternalError.SCAN_FAILED -> R.string.cext_error_scan
    ExternalError.CONNECT_FAILED -> R.string.cext_error_connect
    ExternalError.UNSUPPORTED_GATT -> R.string.cext_error_gatt
    ExternalError.NOTIFY_FAILED -> R.string.cext_error_notify
    ExternalError.WRITE_FAILED -> R.string.cext_error_write
    ExternalError.DATA_TIMEOUT -> R.string.cext_error_timeout
    ExternalError.UNSUPPORTED_FAMILY -> R.string.cext_error_family
    ExternalError.INVALID_SECRET -> R.string.cext_error_secret
    ExternalError.STORAGE_FAILED -> R.string.cext_error_storage
}
