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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.preference.SwitchPreference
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

/** 前台、当前账号与车辆的真实 BLE1 仪表；只有用户发起的连接意图可在回前台后恢复。 */
@Composable
fun CouiGaugePage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext
    val preferences = remember(app) { app.getSharedPreferences("coui_ui", 0) }
    var gpsEnabled by remember(preferences) { mutableStateOf(preferences.getBoolean("zeeho.gauge.gps-speed.v1", false)) }
    val state by repository.state.collectAsState()
    val identity = gaugeIdentity(state)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    var session by remember { mutableStateOf<CouiGaugeSession?>(null) }
    var projection by remember(identity) { mutableStateOf<JSONObject?>(null) }
    var attempt by remember { mutableLongStateOf(0L) }
    var preparing by remember(identity) { mutableStateOf(false) }
    var requested by remember(identity) { mutableStateOf(false) }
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
    val gpsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { environmentRevision++ }
    fun requestGpsPermission() {
        gpsPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { environmentRevision++ }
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
    val gpsActive = gpsEnabled && fineLocation && gpsAvailable && linked
    val gpsSample = rememberCouiGaugeGps(gpsActive, identity)
    val vehicleSpeed = if (linked) CouiGaugePolicy.metric(projection, "speedKph", now) else null
    val gpsSpeed = CouiGaugePolicy.gpsSpeed(gpsActive, vehicleSpeed, gpsSample?.metersPerSecond,
        gpsSample?.elapsedMs ?: 0L, SystemClock.elapsedRealtime())
    val view = LocalView.current
    DisposableEffect(view, linked) {
        val previous = view.keepScreenOn
        if (linked) view.keepScreenOn = true
        onDispose { if (linked) view.keepScreenOn = previous }
    }
    BackHandler { stop(reason = "page_disposed"); onBack() }
    val busy = preparing || projection?.optBoolean("busy") == true
    fun connect() {
        if (busy || !resumed || !permission || !bluetooth) return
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
    LaunchedEffect(requested, resumed, permission, bluetooth, identity) {
        if (requested && resumed && permission && bluetooth && session == null && !preparing) connect()
    }
    val status = if (!resumed) R.string.cg_disconnected else if (preparing) R.string.cg_verifying else gaugeStatus(projection, now)
    val unknown = stringResource(R.string.cg_unknown)
    val format = remember { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1; isGroupingUsed = false } }
    val gpsFormat = remember { NumberFormat.getNumberInstance().apply { minimumFractionDigits = 1; maximumFractionDigits = 1; isGroupingUsed = false } }
    val speedText = gpsSpeed?.let { gpsFormat.format(it) } ?: vehicleSpeed?.let { format.format(it) } ?: unknown
    fun reading(key: String): String = CouiGaugePolicy.metric(projection, key, now)?.let { format.format(it) } ?: unknown
    CouiPage(title = stringResource(R.string.cg_title), modifier = modifier, onBack = { stop(reason = "page_disposed"); onBack() }) {
        item(key = "connection") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = state.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.cg_vehicle),
                        summary = stringResource(status)) }
                    if (!permission) item {
                        BasicComponent(title = stringResource(R.string.cg_permission), summary = stringResource(R.string.cg_permission_note),
                            enabled = resumed, onClick = { if (Build.VERSION.SDK_INT >= 31) permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) })
                    }
                    if (permission && !bluetooth) item {
                        BasicComponent(title = stringResource(R.string.cg_bluetooth), summary = stringResource(R.string.cg_bluetooth_note),
                            enabled = resumed, onClick = { runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } })
                    }
                    item { BasicComponent(title = stringResource(if (requested || linked || busy) R.string.cg_disconnect else R.string.cg_connect),
                        summary = stringResource(R.string.cg_read_only),
                        enabled = resumed && (requested || linked || busy || (permission && bluetooth && state.vehicle != null && !state.demo)),
                        onClick = { if (requested || linked || busy) stop() else { requested = true; connect() } }) }
                    if (projection?.optString("state") == "error") item {
                        BasicComponent(title = stringResource(R.string.cg_connection_failed), summary = stringResource(gaugeFailure(projection?.optString("reason").orEmpty())))
                    }
                    if (!permission) item {
                        BasicComponent(title = stringResource(R.string.cg_open_settings), enabled = resumed, onClick = {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                        })
                    }
                }
            }
        }
        item(key = "speed") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.cg_speed), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    Text(speedText, style = COUITheme.textStyles.bodyM.copy(fontSize = 64.sp, lineHeight = 76.sp, fontWeight = FontWeight.Medium),
                        color = if (vehicleSpeed != null) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary)
                    Text(stringResource(R.string.cg_speed_unit), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    if (gpsSpeed != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(COUIIcons.Location, null, Modifier.size(14.dp), tint = COUITheme.colorScheme.primary)
                        Text(stringResource(R.string.cg_gps_badge), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primary)
                    }
                    Text(stringResource(if (gpsSpeed != null) R.string.cg_gps_source else R.string.cg_speed_note), modifier = Modifier.padding(top = 12.dp),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
        item(key = "telemetry") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(R.string.cg_soc), summary = stringResource(R.string.cg_value_percent, reading("socPercent"))) }
                    item { BasicComponent(title = stringResource(R.string.cg_voltage), summary = stringResource(R.string.cg_value_voltage, reading("voltageV"))) }
                    item { BasicComponent(title = stringResource(R.string.cg_temperature), summary = stringResource(R.string.cg_value_temp, reading("tempC"))) }
                    item { BasicComponent(title = stringResource(R.string.cg_power_raw), summary = reading("powerDeltaRaw")) }
                    item { BasicComponent(title = stringResource(R.string.cg_mode),
                        summary = stringResource(gaugeMode(CouiGaugePolicy.gearCode(CouiGaugePolicy.metric(projection, "modeRaw", now))))) }
                    item { BasicComponent(title = stringResource(R.string.cg_mode_raw), summary = reading("modeRaw")) }
                    item { BasicComponent(summary = stringResource(R.string.cg_raw_note)) }
                }
            }
        }
        item(key = "evidence") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(R.string.cg_period), summary = stringResource(when {
                        projection?.optBoolean("periodUnavailable") == true -> R.string.cg_period_unavailable
                        linked && projection?.optBoolean("telemetryRunning") == true -> R.string.cg_period_active
                        else -> R.string.cg_not_active
                    })) }
                    item { BasicComponent(title = stringResource(R.string.cg_dash), summary = stringResource(when {
                        !linked -> R.string.cg_not_active
                        projection?.optBoolean("dashConfirmed") == true -> R.string.cg_acknowledged
                        projection?.optBoolean("dashRunning") == true -> R.string.cg_requested
                        else -> R.string.cg_not_active
                    })) }
                    item { BasicComponent(summary = stringResource(R.string.cg_fresh_note)) }
                }
            }
        }
        item(key = "gps_speed_settings") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { SwitchPreference(title = stringResource(R.string.cg_gps_option), summary = stringResource(R.string.cg_gps_option_note),
                        checked = gpsEnabled, enabled = resumed, onCheckedChange = { enabled ->
                            gpsEnabled = enabled
                            preferences.edit().putBoolean("zeeho.gauge.gps-speed.v1", enabled).apply()
                            if (enabled && !fineLocation) requestGpsPermission()
                        }) }
                    if (gpsEnabled) item { BasicComponent(summary = stringResource(when {
                        !fineLocation -> R.string.cg_gps_permission_note
                        !gpsAvailable -> R.string.cg_gps_disabled
                        gpsSpeed != null -> R.string.cg_gps_source
                        else -> R.string.cg_gps_waiting
                    })) }
                    if (gpsEnabled && !fineLocation) item {
                        BasicComponent(title = stringResource(R.string.cg_gps_permission), enabled = resumed, onClick = { requestGpsPermission() })
                    }
                }
            }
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
