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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/** 型号只决定入口呈现；调试可进入所有车型，写入仍要求有效的自有车辆。 */
internal fun controllerIdentity(state: CouiState): CouiTireSpeedPolicy.EditIdentity {
    fun CouiAccount.identity() = CouiTireSpeedPolicy.AccountIdentity(id, token, userid)
    return CouiTireSpeedPolicy.EditIdentity(state.accountEpoch, state.vehicleEpoch, state.account?.identity(),
        state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }?.identity(),
        state.selectedVin, state.demo, state.vehicle?.isSharedVehicle() != false)
}

@Composable
internal fun CouiControllerEntry(supported: Boolean, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    // 调试入口灰显但仍可点，不能用 enabled=false。
    ArrowPreference(title = stringResource(R.string.cc_title),
        summary = stringResource(if (supported) R.string.cc_entry_supported else R.string.cc_entry_test),
        modifier = modifier.alpha(if (supported) 1f else 0.45f), onClick = onOpen)
}

private data class ControllerSendReview(
    val session: CouiControllerSession, val attempt: Long, val target: List<String>,
    val voltage: Int, val current: Int, val nitro: Boolean,
)

private fun controllerTarget(value: JSONObject?): List<String> = listOf("address", "service", "characteristic", "writeMode")
    .map { value?.optString(it).orEmpty() }

/** 自动准备连接，只有用户确认的当前档位才写入；离页、后台与身份变化会撤销会话。 */
@Composable
// 已废弃：主入口已迁移至 AndroidDeviceControllerPage (composeApp/src/commonMain/.../ui/AndroidDeviceConnectionPages.kt)，请勿再修改此旧页面。
@Deprecated("已废弃：已迁移至 AndroidDeviceControllerPage (composeApp/src/commonMain/.../ui/AndroidDeviceConnectionPages.kt)，请勿再修改此旧页面")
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
    var automaticAttempts by remember(identity) { mutableIntStateOf(0) }
    var permissionRequested by remember(identity) { mutableStateOf(false) }
    var bluetoothRequested by remember(identity) { mutableStateOf(false) }
    // 编辑草稿，不冒充车辆读回值；每次换车重新选择。
    var voltage by remember(identity) { mutableIntStateOf(2) }
    var current by remember(identity) { mutableIntStateOf(CouiVehicleSettingPolicy.ae4CurrentOptions.lastIndex) }
    var nitroSending by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<ControllerSendReview?>(null) }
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
        review = null
        session?.close(); session = null
        preparing = false; dispatching = false; projection = null
    }
    DisposableEffect(identity, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            val active = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            foreground.set(active); resumed = active
            if (!active) stop() else { automaticAttempts = 0; environmentRevision++ }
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
    val reason = projection?.optString("reason").orEmpty()
    val busy = preparing || dispatching || phase in setOf("scanning", "connecting", "discovering", "writing")
    val retired = reason in setOf("stale_session", "auth_expired", "identity_unavailable")
    val canOperate = editable && resumed && connectPermission && bluetooth && !retired
    val target = controllerTarget(projection)
    val ready = session != null && phase in setOf("ready", "done") && target.all { it.isNotBlank() }
    val sending = phase == "writing" || dispatching && ready
    fun withSession(action: (CouiControllerSession) -> Unit) {
        if (!canOperate || busy) return
        // 普通重试必须复用会话，保留 K2 排除与 K1 优先证据。
        session?.let { review = null; dispatching = true; action(it); return }
        stop(); preparing = true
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
                        preparing = false; dispatching = false; projection = value
                        if (value.optString("state") !in setOf("ready", "done")) review = null
                    }
                }
            })
            session = held
            action(held)
        }
    }
    fun offerSend(voltageIndex: Int = voltage, currentIndex: Int = current, nitro: Boolean = false) {
        val held = session ?: return
        if (!canOperate || !ready || busy || voltageIndex !in 0..2 || currentIndex !in 0..8) return
        if (nitro) { voltage = voltageIndex; current = currentIndex }
        review = ControllerSendReview(held, attempt, target, voltageIndex, currentIndex, nitro)
    }
    // 自动化只到连接就绪，绝不排队写入，也不在发送超时后自动重发。
    // 每次原生回执都重评，包括同一个 transport_busy 连续返回；仍受总次数限制。
    LaunchedEffect(identity, resumed, scanPermission, connectPermission, bluetooth, location, projection) {
        if (!editable || !resumed || retired) return@LaunchedEffect
        if (!scanPermission) {
            if (!permissionRequested) { permissionRequested = true; permissionLauncher.launch(requiredPermissions) }
            return@LaunchedEffect
        }
        if (!bluetooth) {
            if (!bluetoothRequested) { bluetoothRequested = true; runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } }
            return@LaunchedEffect
        }
        if (!location || busy || ready || review != null) return@LaunchedEffect
        val retryable = phase == "error" && reason in setOf("no_devices", "scan_failed", "connect_failed", "connection_failed",
            "disconnected", "connecting_timeout", "discovering_timeout", "discover_failed", "transport_busy")
        if ((projection == null || retryable) && automaticAttempts < 3) {
            if (automaticAttempts > 0) delay(1500)
            automaticAttempts++
            withSession { it.connectAutomatically() }
        }
    }
    fun retryConnection() {
        if (retired) stop()
        automaticAttempts = 0
        if (!retired && scanPermission && location) withSession { it.connectAutomatically() }
        else environmentRevision++
    }
    BackHandler { if (review != null) review = null else { stop(); onBack() } }
    val factory = stringResource(R.string.cvs_ae4_factory)
    val currentLabels = CouiVehicleSettingPolicy.ae4CurrentOptions.map { it?.let { amps -> "$amps A" } ?: factory }
    val voltageLabels = CouiVehicleSettingPolicy.ae4VoltageOptions.map { "$it V" }
    val home = state.obj("vehicle_home")
    val model = home.takeIf { it.optString("vinNo") == identity.vin }?.optString("vehicleType")
        ?: state.vehicle?.raw?.optString("vehicleType").orEmpty()
    val supported = CouiVehicleSettingPolicy.controllerSupported(model)
    val status = when {
        !editable -> R.string.cc_read_only
        !scanPermission -> R.string.cc_permission_note
        !bluetooth -> R.string.cc_bluetooth_unavailable
        !location -> R.string.cc_location_note
        preparing -> R.string.cc_preparing
        reason == "selection_required" -> R.string.cc_select_characteristic
        phase == "error" -> controllerFailure(reason)
        else -> controllerStatus(phase)
    }
    CouiPage(title = stringResource(R.string.cc_title), modifier = modifier, onBack = { stop(); onBack() },
        overlays = {
            val pending = review
            val reviewCurrent = pending != null && pending.session === session && pending.attempt == attempt &&
                pending.target == controllerTarget(projection) && controllerIdentity(repository.state.value) == identity && canOperate && ready && !busy
            CouiOverlayDialog(show = pending != null,
                title = stringResource(if (pending?.nitro == true) R.string.cc_nitro_preset else R.string.cc_confirm_title),
                summary = stringResource(R.string.cc_confirm_body,
                    pending?.voltage?.let { voltageLabels.getOrNull(it) }.orEmpty(),
                    pending?.current?.let { currentLabels.getOrNull(it) }.orEmpty(),
                    state.vehicle?.name ?: stringResource(R.string.cc_vehicle), projection?.optString("name").orEmpty()),
                onDismissRequest = { review = null }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(R.string.coui_cancel)) { review = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cc_save), enabled = reviewCurrent, recommended = true) {
                        val confirmed = review
                        review = null
                        // 确认快照绑定连接、特征与身份，不能跨重连重复使用。
                        if (confirmed != null && confirmed.session === session && confirmed.attempt == attempt &&
                            confirmed.target == controllerTarget(projection) && controllerIdentity(repository.state.value) == identity &&
                            foreground.get() && canOperate && ready && !busy) {
                            nitroSending = confirmed.nitro; dispatching = true
                            confirmed.session.send(confirmed.voltage, confirmed.current)
                        }
                    })
            }
        }) {
        item(key = "connection") {
            // 重连/授权收进卡片内右对齐的独立行：通栏按钮会被 CardListGroup 的 item
            // 压到卡片下沿，看起来和状态行黏在一起；塞进状态行末尾又会被长文案挤到换行。
            val needsAction = editable && !busy && (!scanPermission || !bluetooth || !location ||
                phase == "error" || reason == "selection_required")
            CouiControllerConnectionCard(
                title = state.vehicle?.name ?: stringResource(R.string.cc_vehicle),
                summary = stringResource(status),
                actionLabel = if (!needsAction) null else stringResource(when {
                    !scanPermission -> R.string.cc_permission
                    !bluetooth -> R.string.cc_enable_bluetooth
                    !location -> R.string.cc_enable_location
                    else -> R.string.cc_retry
                }),
                actionEnabled = resumed,
                primaryAction = scanPermission && bluetooth && location,
                onAction = {
                    when {
                        !scanPermission -> context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                        !bluetooth -> runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                        !location -> context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        else -> retryConnection()
                    }
                },
            )
        }
        item(key = "settings") {
            CouiControllerControls(voltage = voltage, current = current,
                onVoltageChange = { voltage = it; review = null }, onCurrentChange = { current = it; review = null },
                onSave = { offerSend() }, onNitro = { offerSend(2, 7, nitro = true) },
                editingEnabled = !sending && review == null,
                canSend = canOperate && ready && !busy && review == null,
                saving = sending && !nitroSending, nitroSaving = sending && nitroSending)
        }
        item(key = "hint") {
            Text(stringResource(if (phase == "done") R.string.cc_sent_note else R.string.cc_not_readings) +
                if (!supported) "\n" + stringResource(R.string.cc_test_note) else "",
                modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
    }
}

/** 连接状态卡；动作收在状态行右侧，避免通栏按钮被卡片下沿压住。 */
@Composable
internal fun CouiControllerConnectionCard(
    title: String, summary: String, actionLabel: String?, actionEnabled: Boolean,
    onAction: () -> Unit, modifier: Modifier = Modifier, primaryAction: Boolean = false,
) {
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup {
            item { BasicComponent(title = title, summary = summary) }
            // 动作单独占一行并内缩：放状态行末尾会被挤压到换行/截断，贴卡片下沿又会显得黏在一起。
            if (actionLabel != null) item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.End) {
                    if (primaryAction) Button(
                        onClick = onAction, enabled = actionEnabled,
                        minWidth = 0.dp, minHeight = 32.dp, cornerRadius = 16.dp,
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text(actionLabel, style = COUITheme.textStyles.bodyS) }
                    else SmallSecondaryButton(actionLabel, enabled = actionEnabled, onClick = onAction)
                }
            }
        }
    }
}

/** 可独立验收的编辑区；拖动只改草稿，两个按钮分别提交用户选择与氮气预设。 */
@Composable
internal fun CouiControllerControls(
    voltage: Int, current: Int, onVoltageChange: (Int) -> Unit, onCurrentChange: (Int) -> Unit,
    onSave: () -> Unit, onNitro: () -> Unit, modifier: Modifier = Modifier,
    editingEnabled: Boolean = true, canSend: Boolean = false, saving: Boolean = false, nitroSaving: Boolean = false,
) {
    val voltageLabels = CouiVehicleSettingPolicy.ae4VoltageOptions.map { "$it V" }
    val factory = stringResource(R.string.cvs_ae4_factory)
    val currentLabels = CouiVehicleSettingPolicy.ae4CurrentOptions.map { it?.let { amps -> "$amps A" } ?: factory }
    Column(modifier) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { SliderPreference(value = voltage.toFloat(), onValueChange = { onVoltageChange(it.roundToInt().coerceIn(0, 2)) },
                    title = stringResource(R.string.cvs_ae4_voltage), summary = stringResource(R.string.cc_voltage_steps),
                    valueRange = 0f..2f, steps = 1, enabled = editingEnabled,
                    endActions = { Text(voltageLabels[voltage.coerceIn(0, 2)], style = COUITheme.textStyles.headlineXS, color = COUITheme.colorScheme.primary) }) }
                item { SliderPreference(value = current.toFloat(), onValueChange = { onCurrentChange(it.roundToInt().coerceIn(0, 8)) },
                    title = stringResource(R.string.cvs_ae4_current), summary = stringResource(R.string.cc_current_steps),
                    valueRange = 0f..8f, steps = 7, enabled = editingEnabled,
                    endActions = { Text(currentLabels[current.coerceIn(0, 8)], style = COUITheme.textStyles.headlineXS, color = COUITheme.colorScheme.primary) }) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LoadingButton(text = stringResource(R.string.cc_nitro_preset), onClick = onNitro, modifier = Modifier.weight(1f),
                minWidth = 0.dp, minHeight = 48.dp, enabled = canSend || nitroSaving, isLoading = nitroSaving,
                loadingText = stringResource(R.string.cc_writing), colors = ButtonDefaults.textButtonColorsPrimary())
            LoadingButton(text = stringResource(R.string.cc_save), onClick = onSave, modifier = Modifier.weight(1f),
                minWidth = 0.dp, minHeight = 48.dp, enabled = canSend || saving, isLoading = saving,
                loadingText = stringResource(R.string.cc_writing), colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

private fun controllerStatus(phase: String): Int = when (phase) {
    "scanning" -> R.string.cc_scanning
    "connecting", "discovering" -> R.string.cc_connecting
    "ready" -> R.string.cc_ready
    "writing" -> R.string.cc_writing
    "done" -> R.string.cc_sent
    "error" -> R.string.cc_error
    else -> R.string.cc_preparing
}

private fun controllerFailure(reason: String): Int = when (reason) {
    "permission_denied", "permission_required" -> R.string.cc_permission_note
    "bluetooth_disabled", "bluetooth_unavailable" -> R.string.cc_bluetooth_unavailable
    "transport_busy" -> R.string.cc_transport_busy
    "stale_session", "identity_changed", "account_invalid", "owner_not_verified", "read_only", "auth_expired" -> R.string.cc_identity_changed
    "no_devices" -> R.string.cc_no_devices
    "scan_failed", "scan_timeout" -> R.string.cc_scan_failed
    "write_timeout", "writing_timeout" -> R.string.cc_write_uncertain
    "connect_timeout", "discovery_timeout", "connecting_timeout", "discovering_timeout" -> R.string.cc_timeout
    "no_writable_characteristic", "characteristic_not_selected", "unsupported_characteristic", "selection_required", "write_unavailable" -> R.string.cc_select_characteristic
    else -> R.string.cc_ble_error
}
