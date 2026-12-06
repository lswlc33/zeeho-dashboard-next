package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.location.LocationManager
import android.os.SystemClock
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Location
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TopTips
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.NumberFormat

private fun gaugeIdentity(state: CouiState): List<Any?> {
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.accountEpoch, state.vehicleEpoch, state.currentAccountId, state.selectedVin,
        state.account?.token, state.account?.userid, owner?.id, owner?.token, owner?.userid, state.demo)
}

/** 前台、当前账号与车辆的真实 BLE1 仪表；进入页面自动订阅，后台暂停，离开或身份切换时释放。 */
@Composable
fun CouiGaugePage(
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    externalDevices: ExternalDevicesState = ExternalDevicesState(),
    onOpenExternalDevices: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val state by repository.state.collectAsState()
    val identity = gaugeIdentity(state)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var session by remember { mutableStateOf<CouiGaugeSession?>(null) }
    var projection by remember(identity) { mutableStateOf<JSONObject?>(null) }
    var attempt by remember { mutableLongStateOf(0L) }
    var preparing by remember(identity) { mutableStateOf(false) }
    var requested by remember(identity) { mutableStateOf(true) }
    var settingsOpen by remember(identity) { mutableStateOf(false) }
    val preferences by rememberGaugePreferences()
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var environmentRevision by remember { mutableIntStateOf(0) }
    // 每次样本触发重组都取当前时间；秒级环境轮询只负责无新帧时让读数过期。
    // 缓存上一秒的时间会把本秒新来的 BLE 样本判为“来自未来”，造成读数周期闪烁。
    val now = environmentRevision.let { System.currentTimeMillis() }
    val permission = environmentRevision.let {
        Build.VERSION.SDK_INT < 31 || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }
    val bluetooth = environmentRevision.let {
        permission && runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)
    }
    val fineLocation = environmentRevision.let {
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val gpsAvailable = environmentRevision.let {
        runCatching { app.getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true }.getOrDefault(false)
    }
    var permissionDenied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionDenied = !granted
        environmentRevision++
    }
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { environmentRevision++ }
    fun stop(clearRequest: Boolean = true, reason: String = "manual_disconnect") {
        if (clearRequest) requested = false
        attempt++
        session?.close(reason); session = null
        preparing = false
        projection = null
    }
    ObserveCouiGaugeLifecycle(identity, lifecycle,
        onResumed = { value ->
            resumed = value
            if (!resumed) stop(clearRequest = false, reason = "background") else environmentRevision++
        },
        onRetired = {
            stop(reason = if (gaugeIdentity(repository.state.value) == identity) "page_disposed" else "identity_changed")
        },
    )
    LaunchedEffect(resumed, identity) {
        while (resumed) { delay(1000); environmentRevision++ }
    }
    LaunchedEffect(permission, bluetooth) {
        if ((!permission || !bluetooth) && (requested || preparing || session != null)) stop(reason = "environment_changed")
    }
    val linked = CouiGaugePolicy.linked(projection) && resumed
    val view = LocalView.current
    DisposableEffect(view, linked) {
        val previous = view.keepScreenOn
        if (linked) view.keepScreenOn = true
        onDispose { if (linked) view.keepScreenOn = previous }
    }
    BackHandler(enabled = !settingsOpen) { stop(reason = "page_disposed"); onBack() }
    val busy = preparing || projection?.optBoolean("busy") == true
    fun connect() {
        if (busy || !resumed || !permission || !bluetooth || state.vehicle == null || state.demo) return
        stop(clearRequest = false, reason = "restart_requested")
        preparing = true
        val serial = attempt
        scope.launch {
            val frame = withContext(Dispatchers.IO) { runCatching { NativeStore.snapshot(app) }.getOrNull() }
            if (serial != attempt || !requested || !resumed || gaugeIdentity(repository.state.value) != identity) return@launch
            if (frame == null) {
                requested = false
                preparing = false
                projection = InductiveKeyManager.json("state", "error", "reason", "initialization_failed")
                return@launch
            }
            if (!couiWidgetIdentityMatches(state, frame) || NativeStore.receiptState(frame) != 1) {
                requested = false
                preparing = false
                projection = InductiveKeyManager.json("state", "stale_session")
                return@launch
            }
            val held = CouiGaugeSession(app, frame, {
                val current = repository.state.value
                gaugeIdentity(current) == identity && couiWidgetIdentityMatches(current, frame)
            }, { value ->
                main.post {
                    if (attempt == serial && resumed && gaugeIdentity(repository.state.value) == identity) {
                        preparing = false
                        projection = if (NativeStore.receiptState(frame) == 1) value
                            else InductiveKeyManager.json("state", "stale_session")
                        if (projection?.optString("state") in listOf("error", "stale_session", "disconnected")) {
                            requested = false
                            session?.close("terminal_state"); session = null
                        }
                    }
                }
            })
            session = held
            held.start()
        }
    }
    // A new foreground/environment entry re-arms auto-connect; terminal failures stay bounded until then.
    LaunchedEffect(resumed, permission, bluetooth, identity) {
        if (resumed && permission && bluetooth && state.vehicle != null && !state.demo) requested = true
    }
    LaunchedEffect(requested, resumed, permission, bluetooth, identity) {
        if (requested && resumed && permission && bluetooth && session == null && !preparing) connect()
    }
    val status = if (!resumed) R.string.cg_disconnected else if (preparing) R.string.cg_verifying else gaugeStatus(projection, now)
    val terminalFailure = projection?.optString("state") in listOf("error", "stale_session", "disconnected")
    val failureReason = projection?.optString("reason").orEmpty()
    // 灯效位逐帧可能回零（转向灯闪烁、完整布局补 0），横幅跟着收起展开就成了“来回变换”；
    // 这里把最后一次有效灯效保持一小段时间，让提示只在真正换灯时变化。
    val lightMessage = rememberStableLightMessage(CouiGaugePolicy.metric(projection, "lightRaw", now), now)
    // 灯效是否显示只看链路本身是否健康，不再跟车速等单字段时效绑定：
    // 之前用 status == cg_live 判定，车速样本一过期横幅就在“灯效”和连接文案之间来回切。
    val linkReady = permission && bluetooth && !terminalFailure && !preparing && !busy && linked
    val showLightTip = linkReady && lightMessage != null
    val topTipVisible = resumed && !settingsOpen && (!permission || !bluetooth || busy || terminalFailure ||
        (linked && (status != R.string.cg_live || lightMessage != null)))
    val topTipMessage = when {
        !permission -> stringResource(R.string.cg_permission_note)
        !bluetooth -> stringResource(R.string.cg_bluetooth_note)
        terminalFailure && (failureReason.contains("timeout", ignoreCase = true) || failureReason.contains("timed_out", ignoreCase = true)) -> stringResource(R.string.cg_timeout_note)
        terminalFailure -> stringResource(gaugeFailure(failureReason))
        preparing -> stringResource(R.string.cg_verifying)
        busy || status != R.string.cg_live -> stringResource(status)
        else -> lightMessage?.text ?: stringResource(status)
    }
    val topTipAction = when {
        !permission -> stringResource(if (permissionDenied) R.string.cg_open_settings else R.string.cg_permission)
        !bluetooth -> stringResource(R.string.cg_bluetooth)
        terminalFailure -> stringResource(R.string.cg_retry)
        else -> null
    }
    val topTipClick: (() -> Unit)? = when {
        !permission -> ({ if (resumed) {
            if (permissionDenied) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            else if (Build.VERSION.SDK_INT >= 31) permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } })
        !bluetooth -> ({ if (resumed) runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } })
        terminalFailure -> ({ if (resumed && !busy) requested = true })
        else -> null
    }
    // 一次链路抖动不该让仪表永久停在“连接未完成”上：按 2s、4s、8s 退避自动重连三次。
    // 只有自愈类失败才重试；授权过期、权限/蓝牙关闭、身份变化仍要用户自己处理。
    var autoRetries by remember(identity) { mutableStateOf(0) }
    LaunchedEffect(identity, status, autoRetries, busy, resumed, permission, bluetooth, settingsOpen) {
        if (status == R.string.cg_live) { autoRetries = 0; return@LaunchedEffect }
        if (settingsOpen || !terminalFailure || gaugeNeedsUser(failureReason) || !resumed || !permission || !bluetooth) return@LaunchedEffect
        if (busy || autoRetries >= 3) return@LaunchedEffect
        delay(2_000L shl autoRetries)
        autoRetries += 1
        requested = true
    }
    val unknown = stringResource(R.string.cg_unknown)
    val externalUnknown = stringResource(R.string.cext_unknown_value)
    val format = remember { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1; isGroupingUsed = false } }
    fun metric(key: String): Double? = CouiGaugePolicy.metric(projection, key, now)
    fun number(value: Double?): String = value?.let { format.format(it) } ?: unknown
    fun withUnit(value: Double?, unit: String): String = value?.let { "${number(it)} $unit" } ?: unknown
    fun power(value: Double?): String = value?.let {
        if (kotlin.math.abs(it) >= 1000.0) withUnit(it / 1000.0, "kW") else withUnit(it, "W")
    } ?: unknown
    val vehicleSpeed = metric("speedKph")
    val gpsActive = preferences.useGpsAbove45 && fineLocation && gpsAvailable && linked && !settingsOpen &&
        vehicleSpeed != null && vehicleSpeed >= 45.0
    val gpsSample = rememberCouiGaugeGps(gpsActive, identity)
    val gpsSpeed = CouiGaugePolicy.gpsSpeed(gpsActive, vehicleSpeed, gpsSample?.metersPerSecond,
        gpsSample?.elapsedMs ?: 0L, SystemClock.elapsedRealtime())
    val speed = gpsSpeed ?: vehicleSpeed
    val gpsFormat = remember { NumberFormat.getNumberInstance().apply { minimumFractionDigits = 1; maximumFractionDigits = 1; isGroupingUsed = false } }
    val speedText = gpsSpeed?.let { gpsFormat.format(it) } ?: number(vehicleSpeed)
    val voltage = metric("voltageV")
    // Decoder exposes raw minus 1500; restore x before applying the user's formula exactly once.
    val powerRaw = metric("powerDeltaRaw")?.plus(1500.0)
    val powerW = powerRaw?.let { CouiGaugePowerPolicy.evaluate(preferences.powerFormula, it) }
    val currentA = CouiGaugePowerPolicy.currentAmps(powerW, voltage)
    val vehicleTiles = listOf(
        GaugeTile(stringResource(R.string.cg_soc), withUnit(metric("socPercent"), "%")),
        GaugeTile(stringResource(R.string.cg_temperature), withUnit(metric("tempC"), "°C")),
        GaugeTile(stringResource(R.string.cg_mode), stringResource(gaugeMode(CouiGaugePolicy.gearCode(CouiGaugePolicy.metric(projection, "modeRaw", now)))), number(metric("modeRaw"))),
        GaugeTile(stringResource(R.string.cg_voltage), withUnit(voltage, "V")),
        GaugeTile(stringResource(R.string.cg_current_calculated), withUnit(currentA, "A")),
        GaugeTile(stringResource(R.string.cg_power_calculated), power(powerW), number(powerRaw)),
    )
    val tireA = metric("tireKpaA")
    val tireB = metric("tireKpaB")
    val tireTempA = metric("tireTempCA")
    val tireTempB = metric("tireTempCB")
    // 协议解码值是 kPa；界面和首页胎压气泡统一用 bar，固定两位小数。
    val tireBarFormat = remember { NumberFormat.getNumberInstance().apply {
        minimumFractionDigits = 2; maximumFractionDigits = 2; isGroupingUsed = false
    } }
    fun tireBar(value: Double?): String = value?.takeIf { it.isFinite() }
        ?.let { "${tireBarFormat.format(it / 100.0)} bar" } ?: unknown
    fun tireTemperature(value: Double?): String = value?.let { "${number(it)}°C" } ?: unknown
    val frontTireLabel = stringResource(R.string.cg_tire_label, stringResource(R.string.cg_tire_front), tireTemperature(tireTempA))
    val rearTireLabel = stringResource(R.string.cg_tire_label, stringResource(R.string.cg_tire_rear), tireTemperature(tireTempB))
    val externalDevice = externalDevices.telemetryDevice
    // Separate panel: never relabel a vehicle BLE value as an external-device reading.
    val externalSnapshot = DashboardTelemetryPolicy.aggregate(
        vehicleCandidates = emptyList(), external = externalDevices.dashboardTelemetryReadings(), nowMs = now)
    fun external(key: String): Double? = externalSnapshot[key].value
    val externalCharge = externalDevices.reading.chargeState?.takeIf {
        externalDevice != null && externalDevices.lastDataAtMs > 0 && now >= externalDevices.lastDataAtMs && now - externalDevices.lastDataAtMs <= 15_000
    }
    if (settingsOpen) {
        CouiGaugeSettingsPage(onBack = { settingsOpen = false }, onOpenExternalDevices = {
            settingsOpen = false; stop(reason = "page_disposed"); onOpenExternalDevices()
        }, modifier = modifier)
        return
    }
    CouiPage(title = stringResource(R.string.cg_title), modifier = modifier,
        onBack = { stop(reason = "page_disposed"); onBack() }, actions = {
            IconButton(onClick = { settingsOpen = true }) {
                Icon(COUIIcons.Settings, stringResource(R.string.cg_settings))
            }
        }, topBarContainer = { topBar ->
            Column {
                topBar()
                if (showLightTip) {
                    GaugeLightTopTips(text = lightMessage ?: AnnotatedString(topTipMessage), visible = topTipVisible,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                } else {
                    TopTips(text = topTipMessage, visible = topTipVisible, actionText = topTipAction, onAction = topTipClick,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                }
            }
        }) {
        item(key = "speed") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.cg_vehicle),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    GaugeSpeedDial(speedText, speed)
                    if (gpsSpeed != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(COUIIcons.Location, null, Modifier.size(14.dp), tint = COUITheme.colorScheme.primary)
                        Text(stringResource(R.string.cg_gps_badge), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primary)
                    }
                    Text(stringResource(if (gpsSpeed != null) R.string.cg_gps_source else R.string.cg_speed_vehicle),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
        item(key = "telemetry") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                GaugeTileGrid(vehicleTiles)
            }
        }
        item(key = "tires") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(8.dp)) {
                    GaugeTireTile(frontTireLabel, tireBar(tireA), Modifier.weight(1f))
                    GaugeTireTile(rearTireLabel, tireBar(tireB), Modifier.weight(1f))
                }
            }
        }
        if (externalDevice != null) item(key = "external-telemetry") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Text(externalDevice.name, modifier = Modifier.padding(start = 16.dp, top = 14.dp),
                    style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                GaugeTileGrid(listOf(
                    GaugeTile(stringResource(R.string.cext_voltage), externalNumber(external("voltage_v"), 2, externalUnknown)),
                    GaugeTile(stringResource(R.string.cext_current), externalNumber(external("current_a"), 2, externalUnknown)),
                    GaugeTile(stringResource(R.string.cext_power), externalNumber(external("power_w"), 0, externalUnknown)),
                    GaugeTile(stringResource(R.string.cext_temperature), externalNumber(external("temperature_c"), 1, externalUnknown)),
                    GaugeTile(stringResource(R.string.cext_delta), externalNumber(externalDeltaMillivolts(external("delta_voltage_v")), 0, externalUnknown)),
                    GaugeTile(stringResource(R.string.cg_charge_state), stringResource(when (externalCharge) {
                        ExternalChargeState.CHARGING -> R.string.cg_charge_charging
                        ExternalChargeState.DISCHARGING -> R.string.cg_charge_discharging
                        ExternalChargeState.IDLE -> R.string.cg_charge_idle
                        null -> R.string.cg_unknown
                    })),
                ))
            }
        }
    }
}

private data class GaugeTile(val label: String, val value: String, val raw: String? = null)

@Composable
private fun GaugeTileGrid(tiles: List<GaugeTile>) {
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        tiles.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { tile -> GaugeMetricTile(tile, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun GaugeMetricTile(tile: GaugeTile, modifier: Modifier = Modifier) {
    var rawHeld by remember(tile.label) { mutableStateOf(false) }
    val gesture = if (tile.raw == null) Modifier else Modifier.pointerInput(tile.label) {
        detectTapGestures(onLongPress = { rawHeld = true }, onPress = {
            try { tryAwaitRelease() } finally { rawHeld = false }
        })
    }
    Column(modifier.then(gesture).heightIn(min = 88.dp).padding(horizontal = 4.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(if (rawHeld) tile.raw ?: tile.value else tile.value,
            style = COUITheme.textStyles.bodyM.copy(fontSize = 22.sp, fontWeight = FontWeight.Medium),
            color = COUITheme.colorScheme.labelPrimary, textAlign = TextAlign.Center)
        Text(if (rawHeld) stringResource(R.string.cg_raw_value) else tile.label,
            modifier = Modifier.padding(top = 4.dp), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun GaugeTireTile(label: String, reading: String, modifier: Modifier = Modifier) {
    Column(modifier.heightIn(min = 88.dp).padding(horizontal = 4.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(reading, modifier = Modifier.fillMaxWidth(), style = COUITheme.textStyles.bodyM,
            color = COUITheme.colorScheme.labelPrimary, textAlign = TextAlign.Center,
            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 20.sp), maxLines = 1)
        Text(label, modifier = Modifier.padding(top = 4.dp), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun GaugeSpeedDial(value: String, speed: Double?) {
    val trackColor = COUITheme.colorScheme.labelTertiary.copy(alpha = 0.18f)
    val activeColor = COUITheme.colorScheme.primary
    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(216.dp)) {
            val inset = 10.dp.toPx()
            val arcSize = Size(size.width - 2 * inset, size.height - 2 * inset)
            drawArc(trackColor, 150f, 240f, false, Offset(inset, inset), arcSize, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
            if (speed != null) drawArc(activeColor, 150f, 240f * (speed / 120.0).coerceIn(0.0, 1.0).toFloat(), false,
                Offset(inset, inset), arcSize, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = COUITheme.textStyles.bodyM.copy(fontSize = 72.sp, lineHeight = 82.sp, fontWeight = FontWeight.Medium), color = activeColor)
            Text(stringResource(R.string.cg_speed_unit), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
        }
    }
}

private fun gaugeStatus(value: JSONObject?, now: Long): Int = when (CouiGaugePolicy.status(value, now)) {
    "idle" -> R.string.cg_idle
    "refreshing", "initializing" -> R.string.cg_verifying
    "connecting", "discovering", "authenticating", "bonding", "connected", "reconnecting" -> R.string.cg_connecting
    "subscribing", "dash_starting" -> R.string.cg_subscribing
    "live" -> R.string.cg_live
    "expired" -> R.string.cg_expired
    "awaiting_sample" -> R.string.cg_waiting_sample
    "unconfirmed" -> R.string.cg_unconfirmed
    "stale_session" -> R.string.cg_stale
    "error" -> R.string.cg_connection_failed
    else -> R.string.cg_disconnected
}

private fun gaugeMode(code: Int): Int = when (code) {
    0 -> R.string.ride_gear_assist
    1 -> R.string.ride_gear_eco
    2 -> R.string.ride_gear_street
    3 -> R.string.ride_gear_sport
    4 -> R.string.ride_gear_park
    5 -> R.string.ride_gear_hold
    else -> R.string.ride_gear_unknown
}

private fun gaugeFailure(reason: String): Int = when (reason) {
    "permission_denied" -> R.string.cg_permission_note
    "bluetooth_disabled", "bluetooth_unavailable" -> R.string.cg_bluetooth_note
    "transport_busy" -> R.string.cg_transport_busy
    "owner_not_verified" -> R.string.cg_owner_failed
    "refresh_required", "cloud_auth_expired", "renew_auth_expired" -> R.string.cg_auth_expired
    "material_encoding", "missing_bluetooth_address", "invalid_vehicle_data" -> R.string.cg_material_failed
    "stale_session" -> R.string.cg_stale
    else -> R.string.cg_retry_note
}

/** 这些失败不会自己好：自动重连只会白耗一次连接，留给用户和设置页处理。 */
private fun gaugeNeedsUser(reason: String): Boolean = when (reason) {
    "permission_denied", "bluetooth_disabled", "bluetooth_unavailable", "bluetooth_permission_denied",
    "cloud_auth_expired", "renew_auth_expired", "owner_not_verified",
    "material_encoding", "missing_bluetooth_address", "invalid_vehicle_data" -> true
    else -> false
}
