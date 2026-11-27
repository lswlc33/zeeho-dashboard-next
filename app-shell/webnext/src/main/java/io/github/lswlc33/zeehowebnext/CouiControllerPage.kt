package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** 型号只决定入口呈现；调试时可进入所有车型，真实副作用仍要求当前有效的自有车辆。 */
internal fun controllerIdentity(state: CouiState): CouiTireSpeedPolicy.EditIdentity {
    fun CouiAccount.identity() = CouiTireSpeedPolicy.AccountIdentity(id, token, userid)
    return CouiTireSpeedPolicy.EditIdentity(state.accountEpoch, state.vehicleEpoch, state.account?.identity(),
        state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }?.identity(),
        state.selectedVin, state.demo, state.vehicle?.isSharedVehicle() != false)
}

@Composable
internal fun CouiControllerEntry(supported: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    // 调试要求灰显但能点；不能用 enabled=false，否则 COUI 会拦掉点击。
    ArrowPreference(title = stringResource(R.string.cc_title),
        summary = stringResource(if (supported) R.string.cc_entry_supported else R.string.cc_entry_test),
        modifier = modifier.alpha(if (supported) 1f else 0.45f), onClick = onOpen)
}

private data class ControllerSendReview(
    val session: CouiControllerSession, val attempt: Long, val target: List<String>,
    val voltage: Int, val current: Int,
)

private fun controllerTarget(value: JSONObject?): List<String> = listOf("address", "service", "characteristic", "writeMode")
    .map { value?.optString(it).orEmpty() }

private fun controllerRows(value: JSONArray?): List<JSONObject> =
    (0 until (value?.length() ?: 0)).mapNotNull { value?.optJSONObject(it) }

/** 不存蓝牙地址/档位，不自动连接；离页、切后台、换号换车都先撤销会话权限。 */
@Composable
fun CouiControllerPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext
    val state by repository.state.collectAsState()
    val identity = controllerIdentity(state)
    val editable = CouiTireSpeedPolicy.editable(identity)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    val foreground = remember(identity, lifecycle) { AtomicBoolean(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var session by remember { mutableStateOf<CouiControllerSession?>(null) }
    var projection by remember(identity) { mutableStateOf<JSONObject?>(null) }
    var attempt by remember { mutableLongStateOf(0L) }
    var preparing by remember { mutableStateOf(false) }
    var dispatching by remember { mutableStateOf(false) }
    var environmentRevision by remember { mutableIntStateOf(0) }
    var address by remember(identity) { mutableStateOf("") }
    var voltage by remember(identity) { mutableIntStateOf(-1) }
    var current by remember(identity) { mutableIntStateOf(-1) }
    var review by remember { mutableStateOf<ControllerSendReview?>(null) }
    var connectReview by remember { mutableStateOf<String?>(null) }
    val requiredPermissions = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    val scanPermission = environmentRevision.let { requiredPermissions.all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } }
    val connectPermission = environmentRevision.let { Build.VERSION.SDK_INT < 31 || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED }
    val bluetooth = environmentRevision.let { connectPermission && runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false) }
    val location = environmentRevision.let { Build.VERSION.SDK_INT >= 31 || runCatching {
        val manager = app.getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 28) manager?.isLocationEnabled == true
        else manager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true || manager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
    }.getOrDefault(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { environmentRevision++ }
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { environmentRevision++ }
    fun stop() {
        attempt++
        review = null; connectReview = null
        session?.close(); session = null
        preparing = false; dispatching = false; projection = null
    }
    DisposableEffect(identity, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            val active = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            foreground.set(active)
            resumed = active
            if (!active) stop() else environmentRevision++
        }
        lifecycle.addObserver(observer)
        onDispose { foreground.set(false); lifecycle.removeObserver(observer); stop() }
    }
    LaunchedEffect(identity, resumed) {
        while (resumed) { delay(1000); environmentRevision++ }
    }
    LaunchedEffect(connectPermission, bluetooth, editable) {
        if ((!connectPermission || !bluetooth || !editable) && session != null) stop()
    }
    val phase = projection?.optString("state").orEmpty()
    val busy = preparing || dispatching || phase in setOf("scanning", "connecting", "discovering", "writing")
    val retired = projection?.optString("reason") in setOf("stale_session", "auth_expired", "identity_unavailable")
    val canOperate = editable && resumed && connectPermission && bluetooth && !retired
    val target = controllerTarget(projection)
    val ready = session != null && phase in setOf("ready", "done") && target.all { it.isNotBlank() }
    fun withSession(action: (CouiControllerSession) -> Unit) {
        if (!canOperate || busy) return
        // 普通错误重试保留扫描证据，不能通过重建会话绕过 K2 排除或 K1 优先。
        session?.let { review = null; dispatching = true; action(it); return }
        stop()
        preparing = true
        val serial = attempt
        scope.launch {
            val frame = withContext(Dispatchers.IO) { runCatching { NativeStore.snapshot(app) }.getOrNull() }
            if (serial != attempt || !foreground.get() || controllerIdentity(repository.state.value) != identity) return@launch
            if (frame == null || !couiWidgetIdentityMatches(repository.state.value, frame) || NativeStore.receiptState(frame) != 1) {
                preparing = false
                projection = InductiveKeyManager.json("state", "error", "reason", "stale_session")
                return@launch
            }
            val held = CouiControllerSession(app, frame, {
                val now = repository.state.value
                foreground.get() && controllerIdentity(now) == identity && CouiTireSpeedPolicy.editable(controllerIdentity(now)) &&
                    couiWidgetIdentityMatches(now, frame)
            }, { value ->
                main.post {
                    if (serial == attempt && foreground.get() && controllerIdentity(repository.state.value) == identity) {
                        preparing = false; dispatching = false
                        if (value.optString("state") == "scanning" && projection?.optString("state") != "scanning") {
                            address = ""; connectReview = null
                        }
                        if (value.optString("reason") == "scan_complete" && projection?.optString("state") == "scanning" ||
                            value.optString("reason") == "prefer_k1") {
                            address = value.optString("preferredAddress"); connectReview = null
                        }
                        projection = value
                        if (value.optString("state") !in setOf("ready", "done")) review = null
                    }
                }
            })
            session = held
            action(held)
        }
    }
    fun offerSend() {
        val held = session ?: return
        if (!canOperate || !ready || busy || voltage !in 0..2 || current !in 0..8) return
        review = ControllerSendReview(held, attempt, target, voltage, current)
    }
    BackHandler {
        when {
            review != null -> review = null
            connectReview != null -> connectReview = null
            else -> { stop(); onBack() }
        }
    }
    val factory = stringResource(R.string.cvs_ae4_factory)
    val voltageLabels = CouiVehicleSettingPolicy.ae4VoltageOptions.map { "$it V" }
    val currentLabels = CouiVehicleSettingPolicy.ae4CurrentOptions.map { it?.let { amps -> "$amps A" } ?: factory }
    val home = state.obj("vehicle_home")
    val model = home.takeIf { it.optString("vinNo") == identity.vin }?.optString("vehicleType")
        ?: state.vehicle?.raw?.optString("vehicleType").orEmpty()
    val supported = CouiVehicleSettingPolicy.controllerSupported(model)
    val devices = controllerRows(projection?.optJSONArray("devices"))
    val characteristics = controllerRows(projection?.optJSONArray("characteristics"))
    CouiPage(title = stringResource(R.string.cc_title), modifier = modifier, onBack = { stop(); onBack() },
        overlays = {
            val pending = review
            val pendingCurrent = pending?.current?.let { currentLabels.getOrNull(it) }.orEmpty()
            val pendingVoltage = pending?.voltage?.let { voltageLabels.getOrNull(it) }.orEmpty()
            val reviewCurrent = pending != null && pending.session === session && pending.attempt == attempt &&
                pending.target == controllerTarget(projection) && controllerIdentity(repository.state.value) == identity &&
                canOperate && ready && !busy
            CouiOverlayDialog(show = pending != null, title = stringResource(R.string.cc_confirm_title),
                summary = stringResource(R.string.cc_confirm_body, pendingVoltage, pendingCurrent,
                    pending?.target?.getOrNull(0).orEmpty(), pending?.target?.getOrNull(1).orEmpty(),
                    pending?.target?.getOrNull(2).orEmpty(), pending?.target?.getOrNull(3).orEmpty()),
                onDismissRequest = { review = null }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.coui_cancel)) { review = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cc_send_once), enabled = reviewCurrent) {
                        val confirmed = review
                        review = null
                        // 在点击回调中再核对会话、特征和身份；弹窗旧快照不能跨连接重用。
                        if (confirmed != null && confirmed.session === session && confirmed.attempt == attempt &&
                            confirmed.target == controllerTarget(projection) && controllerIdentity(repository.state.value) == identity &&
                            foreground.get() && canOperate && ready && !busy) {
                            dispatching = true
                            confirmed.session.send(confirmed.voltage, confirmed.current)
                        }
                    })
            }
            CouiOverlayDialog(show = connectReview != null, title = stringResource(R.string.cc_connect),
                summary = stringResource(R.string.cc_connect_confirm, connectReview.orEmpty()), onDismissRequest = { connectReview = null }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.coui_cancel)) { connectReview = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cc_connect), enabled = canOperate && !busy) {
                        val selected = connectReview
                        connectReview = null
                        if (selected != null) withSession { it.connect(selected) }
                    })
            }
        }) {
        item(key = "scope") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = state.vehicle?.name ?: stringResource(R.string.cc_vehicle),
                        summary = stringResource(if (supported) R.string.cc_models else R.string.cc_test_note)) }
                    if (!editable) item { BasicComponent(summary = stringResource(R.string.cc_read_only)) }
                    item { BasicComponent(summary = stringResource(R.string.cc_safety)) }
                }
            }
        }
        item(key = "connection") {
            PreferenceCategory(title = stringResource(R.string.cc_connection))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(R.string.cc_status), summary = stringResource(if (preparing) R.string.cc_preparing else controllerStatus(phase))) }
                    if (target[0].isNotBlank()) item { BasicComponent(title = projection?.optString("name").orEmpty().ifBlank { stringResource(R.string.cc_unnamed) }, summary = target[0]) }
                    if (projection?.optString("reason").orEmpty() !in setOf("", "gatt_only", "scan_complete")) item {
                        BasicComponent(title = stringResource(R.string.cc_reason), summary = stringResource(controllerFailure(projection?.optString("reason").orEmpty())))
                    }
                    if (!scanPermission) item { BasicComponent(title = stringResource(R.string.cc_permission),
                        summary = stringResource(if (Build.VERSION.SDK_INT >= 31) R.string.cc_permission_note else R.string.cc_location_permission_note),
                        enabled = resumed, onClick = { permissionLauncher.launch(requiredPermissions) }) }
                    if (!scanPermission) item { BasicComponent(title = stringResource(R.string.cc_app_settings), onClick = {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                    }) }
                    if (connectPermission && !bluetooth) item { BasicComponent(title = stringResource(R.string.cc_enable_bluetooth), enabled = resumed,
                        onClick = { runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } }) }
                    if (scanPermission && bluetooth && !location) item { BasicComponent(title = stringResource(R.string.cc_enable_location),
                        summary = stringResource(R.string.cc_location_note), onClick = { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) }
                    item { BasicComponent(title = stringResource(R.string.cc_scan), summary = stringResource(R.string.cc_scan_note),
                        enabled = canOperate && scanPermission && location && !busy && phase != "scanning", onClick = { withSession { it.scan() } }) }
                    if (projection?.optString("preferredAddress").orEmpty().isNotBlank()) item {
                        BasicComponent(title = stringResource(R.string.cc_auto_selected),
                            summary = projection?.optString("preferredName").orEmpty() + " · " + projection?.optString("preferredAddress").orEmpty())
                    }
                    item { InputPreference(value = address, onValueChange = { address = it.take(17); connectReview = null },
                        title = stringResource(R.string.cc_manual_address), hint = stringResource(R.string.cc_address_hint), maxCount = 17, enabled = !busy) }
                    item { BasicComponent(title = stringResource(R.string.cc_connect), enabled = canOperate && !busy && BluetoothAdapter.checkBluetoothAddress(address.trim().uppercase()),
                        onClick = { connectReview = address.trim().uppercase() }) }
                    if (session != null || preparing || retired) item { BasicComponent(title = stringResource(R.string.cc_disconnect), summary = stringResource(R.string.cc_cancel_note), onClick = ::stop) }
                }
            }
        }
        item(key = "devices") {
            PreferenceCategory(title = stringResource(R.string.cc_devices))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    if (devices.isEmpty()) item { BasicComponent(summary = stringResource(R.string.cc_no_devices)) }
                    devices.forEach { device -> item(key = device.optString("address")) {
                        BasicComponent(title = device.optString("name").ifBlank { stringResource(R.string.cc_unnamed) },
                            summary = stringResource(R.string.cc_device_detail, device.optString("address"), device.optInt("rssi")),
                            enabled = canOperate && !busy, onClick = { connectReview = device.optString("address") })
                    } }
                }
            }
        }
        if (characteristics.isNotEmpty()) item(key = "characteristics") {
            PreferenceCategory(title = stringResource(R.string.cc_characteristics))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(summary = stringResource(R.string.cc_characteristics_note)) }
                    characteristics.forEach { characteristic -> item(key = characteristic.optString("service") + characteristic.optString("uuid")) {
                        val selected = target[1].equals(characteristic.optString("service"), true) && target[2].equals(characteristic.optString("uuid"), true)
                        BasicComponent(title = stringResource(if (selected) R.string.cc_characteristic_selected else R.string.cc_characteristic_choose),
                            summary = listOf(characteristic.optString("service"), characteristic.optString("uuid"),
                                if (characteristic.optBoolean("noResponse")) "WRITE_NO_RESPONSE" else "WRITE").joinToString("\n"),
                            enabled = canOperate && !busy, onClick = { review = null; dispatching = true; session?.select(characteristic.optString("service"), characteristic.optString("uuid")) })
                    } }
                }
            }
        }
        item(key = "settings") {
            PreferenceCategory(title = stringResource(R.string.cc_parameters))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(summary = stringResource(R.string.cc_not_readings)) }
                    item { OverlayDropdownPreference(title = stringResource(R.string.cvs_ae4_voltage),
                        items = listOf(stringResource(R.string.cc_choose)) + voltageLabels, selectedIndex = voltage + 1,
                        enabled = !busy, onSelectedIndexChange = { voltage = it - 1; review = null }) }
                    item { OverlayDropdownPreference(title = stringResource(R.string.cvs_ae4_current),
                        items = listOf(stringResource(R.string.cc_choose)) + currentLabels, selectedIndex = current + 1,
                        enabled = !busy, onSelectedIndexChange = { current = it - 1; review = null }) }
                    item { BasicComponent(title = stringResource(R.string.cc_nitro_preset), summary = stringResource(R.string.cc_nitro_note),
                        enabled = !busy, onClick = { voltage = 2; current = 7; review = null }) }
                    item { BasicComponent(title = stringResource(R.string.cc_review_send), summary = stringResource(R.string.cc_send_note),
                        enabled = canOperate && ready && !busy && voltage in 0..2 && current in 0..8, onClick = ::offerSend) }
                    if (phase == "done") item { BasicComponent(title = stringResource(R.string.cc_sent), summary = stringResource(R.string.cc_sent_note)) }
                }
            }
        }
    }
}

private fun controllerStatus(phase: String): Int = when (phase) {
    "scanning" -> R.string.cc_scanning
    "connecting" -> R.string.cc_connecting
    "discovering" -> R.string.cc_discovering
    "ready" -> R.string.cc_ready
    "writing" -> R.string.cc_writing
    "done" -> R.string.cc_sent
    "error" -> R.string.cc_error
    else -> R.string.cc_idle
}

private fun controllerFailure(reason: String): Int = when (reason) {
    "permission_denied", "permission_required" -> R.string.cc_permission_note
    "bluetooth_disabled", "bluetooth_unavailable" -> R.string.cc_bluetooth_unavailable
    "transport_busy" -> R.string.cc_transport_busy
    "stale_session", "identity_changed", "account_invalid", "owner_not_verified", "read_only", "auth_expired" -> R.string.cc_identity_changed
    "invalid_address" -> R.string.cc_address_invalid
    "unsupported_device" -> R.string.cc_unsupported_device
    "prefer_k1" -> R.string.cc_prefer_k1
    "operation_busy" -> R.string.cc_scanning
    "scan_failed", "scan_timeout" -> R.string.cc_scan_failed
    "connect_timeout", "discovery_timeout", "write_timeout", "connecting_timeout", "discovering_timeout", "writing_timeout" -> R.string.cc_timeout
    "no_writable_characteristic", "characteristic_not_selected", "unsupported_characteristic", "select_characteristic", "selection_required", "selection_unavailable", "write_unavailable" -> R.string.cc_select_characteristic
    "write_failed", "write_not_sent", "gatt_error", "connection_failed", "connect_failed", "discover_failed", "disconnected" -> R.string.cc_ble_error
    else -> R.string.cc_unknown_error
}
