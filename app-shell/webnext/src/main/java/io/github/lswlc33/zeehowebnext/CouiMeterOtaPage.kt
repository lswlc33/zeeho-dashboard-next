package io.github.lswlc33.zeehowebnext

import android.content.ClipData
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** 推送开关（SpeedHunter OtaSettings 同款落盘口径）。 */
internal object MeterPushSettings {
    private const val PREFS = "coui_meter_push"
    private const val KEY_PUSH_ONLY = "push_only"

    /** 仅推包默认开（安全侧）；关=传完触发刷写。 */
    fun pushOnly(context: android.content.Context): Boolean =
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(KEY_PUSH_ONLY, true)

    fun setPushOnly(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PUSH_ONLY, on).apply()
    }
}

/** 琥珀警告横幅（SpeedHunter bg_warn 同色板，跟随 COUI 明暗）。 */
private data class MeterWarnPalette(val container: Color, val stroke: Color, val icon: Color, val title: Color, val body: Color)

private val METER_WARN_LIGHT = MeterWarnPalette(Color(0xFFFFF6E5), Color(0xFFF0B429), Color(0xFFB7791F), Color(0xFF8A5A00), Color(0xFF7A5B00))
private val METER_WARN_DARK = MeterWarnPalette(Color(0xFF3F300E), Color(0xFF9E8433), Color(0xFFFFC94D), Color(0xFFFFD149), Color(0xFFE9CD7E))

/** 仪表升级通过 Wi-Fi Direct 或仪表热点连接。 */
@Composable
internal fun CouiMeterOtaPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier,
                              onOpen: (String) -> Unit = {}) {
    val state by repository.state.collectAsState()
    if (ae3MeterModel(state)) {
        key(state.accountEpoch, state.vehicleEpoch) {
            CouiAe3MeterPackagePage(repository, state, onBack, modifier)
        }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var zip by remember { mutableStateOf<File?>(null) }
    var packName by remember { mutableStateOf("") }
    var packSize by remember { mutableStateOf(0L) }
    var verdict by remember { mutableStateOf<Int?>(null) }
    var packReady by remember { mutableStateOf(false) }
    var ae5iPack by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var meterBusy by remember { mutableStateOf(false) }
    var percent by remember { mutableStateOf(0) }
    var phase by remember { mutableStateOf("") }
    var resultKey by remember { mutableStateOf<Int?>(null) }
    val log = remember { mutableStateListOf<String>() }
    val logScroll = rememberScrollState()
    var leaveAsk by remember { mutableStateOf(false) }
    var flashAsk by remember { mutableStateOf(false) }
    var phoneAsk by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    var p2p by remember { mutableStateOf<MeterCarP2p?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var groupFormed by remember { mutableStateOf(false) }
    var groupOwner by remember { mutableStateOf("") }
    var groupInterface by remember { mutableStateOf("") }
    var connectedPeer by remember { mutableStateOf("") }
    val phoneOtaAvailable = ae5iMeterVehicle(state)
    val hotspot = observeMeterHotspot(context, !groupFormed)
    var peerName by remember { mutableStateOf("") }
    var peers by remember { mutableStateOf<List<WifiP2pDevice>>(emptyList()) }
    var targetMac by remember { mutableStateOf("") }

    fun append(line: String) {
        if (log.size > 600) log.removeRange(0, log.size - 500)
        log.add(line)
    }

    fun currentGroup() = Triple(groupOwner, groupInterface, connectedPeer)

    DisposableEffect(Unit) {
        val connection = MeterCarP2p(context, Handler(Looper.getMainLooper()), object : MeterCarP2p.Listener {
            override fun onLine(line: String) {
                append(line)
                scanning = p2p?.isScanning == true
                connecting = p2p?.isConnecting == true
            }

            override fun onPeers(list: List<WifiP2pDevice>) {
                peers = list
                if (!groupFormed && !connecting && list.none { it.deviceAddress.equals(targetMac, true) }) {
                    targetMac = (list.firstOrNull { MeterCarP2p.isCarName(it.deviceName) } ?: list.firstOrNull())
                        ?.deviceAddress.orEmpty()
                }
            }

            override fun onGroup(info: WifiP2pInfo, group: WifiP2pGroup?) {
                groupFormed = group != null
                connectedPeer = group?.owner?.deviceAddress.orEmpty()
                if (group != null) {
                    connecting = false; scanning = false
                    peerName = group.owner.deviceName.orEmpty()
                    targetMac = connectedPeer
                }
                groupInterface = group?.`interface`.orEmpty()
                groupOwner = if (group != null && info.groupOwnerAddress != null)
                    info.groupOwnerAddress.hostAddress.orEmpty() else ""
            }
        })
        p2p = connection
        connection.refreshGroup()
        onDispose { connection.close() }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.all { it }) p2p?.scan()
    }

    // Android 9 设备的 DocumentsUI（ACTION_OPEN_DOCUMENT）经常无法拉起；
    // SpeedHunter 同款走 ACTION_GET_CONTENT（ActivityResultContracts.GetContent）。
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null || busy || meterBusy) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; verdict = null; packReady = false; percent = 0; phase = "verify"; resultKey = null
            var copiedFile: File? = null
            try {
                val checked = withContext(Dispatchers.IO) {
                    val name = context.contentResolver.query(uri,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }.orEmpty()
                    if (name.length > 200 || name.contains('/') || name.contains('\\')) error("bad name")
                    val f = File.createTempFile("meterota-", ".pkg", context.cacheDir)
                    copyCapped(uri, context.contentResolver, f)
                    name to f
                }
                copiedFile = checked.second
                packName = checked.first
                packSize = checked.second.length()
                append(checked.first + " · " + checked.second.length() + " B")
                val result = withContext(Dispatchers.IO) { MeterPackVerify.verifyAny(checked.second) { } }
                zip = checked.second
                packReady = result.allOk()
                ae5iPack = packReady && result.packSize == MeterPackVerify.AE5I_PACK_SIZE
                verdict = if (packReady) R.string.cmota_ok else R.string.cmota_bad
                if (!packReady) append("✖ " + result.failedCount())
            } catch (t: Throwable) {
                copiedFile?.delete()
                verdict = R.string.cmota_bad
                packReady = false
                append("✖ " + t.message.orEmpty())
            } finally {
                busy = false; phase = ""
            }
        }
    }

    fun push() {
        val source = zip ?: return
        if (!packReady || busy || meterBusy || connecting) return
        val flash = !MeterPushSettings.pushOnly(context)
        val identity = state
        val group = currentGroup()
        val (owner, networkInterface) = group
        val journal = AppLog.application(context, "meter-pack-push").withRun("meter-pack-" + java.util.UUID.randomUUID())
        fun diagnostic(stage: String, detail: String, failed: Boolean = false) {
            AppLog.event(journal, "network", "仪表固件推送", stage, if (failed) "warn" else "info", detail)
        }
        busy = true; percent = 0; phase = "connect"; resultKey = null
        scope.launch {
            try {
                diagnostic("start", "port=${MeterPackPusher.PORT};flashRequested=$flash")
                val ok = runInterruptible(Dispatchers.IO) {
                    val route = meterRoute(context, owner, networkInterface) { diagnostic("route", it) }
                    val pack = MeterPackVerify.extractInnerPack(source)
                    diagnostic("pack-ready", "bytes=${pack.length()};target=${InstrumentSocketDiagnostics.localIpv4(route.address)}")
                    scope.launch { append(context.getString(R.string.cmota_target, route.address.hostAddress, MeterPackPusher.PORT)) }
                    val callback = object : MeterPackPusher.Callback {
                        override fun checkCurrent() {
                            val current = repository.state.value
                            if (current.accountEpoch != identity.accountEpoch || current.vehicleEpoch != identity.vehicleEpoch)
                                throw IOException(context.getString(R.string.cmota_phone_vehicle_changed))
                            if (currentGroup() != group || meterRoute(context, owner, networkInterface) != route)
                                throw IOException(context.getString(R.string.cmota_route_changed))
                        }

                        override fun onLog(line: String) {
                            scope.launch { append(line) }
                        }

                        override fun onProgress(sent: Long, total: Long) {
                            val pct = (sent * 100 / maxOf(1L, total)).toInt()
                            scope.launch { percent = pct }
                        }

                        override fun onPhase(p: String) {
                            diagnostic(p, "")
                            scope.launch { phase = p }
                        }

                        override fun onConnectAttempt(attempt: Int, local: java.net.InetAddress?, error: Exception?, elapsedMs: Long) {
                            val endpoint = InstrumentSocketDiagnostics.localIpv4(local)
                            val reason = InstrumentSocketDiagnostics.errorCode(error)
                            diagnostic("tcp-connect",
                                "port=${MeterPackPusher.PORT};attempt=$attempt;local=$endpoint;elapsedMs=$elapsedMs;error=$reason",
                                failed = error != null,
                            )
                        }

                        override fun onFailure(error: Exception) {
                            diagnostic("error", "error=${InstrumentSocketDiagnostics.errorCode(error)}", failed = true)
                        }
                    }
                    try {
                        MeterPackPusher.push(route.address, route::socket, pack, flash, callback)
                    } finally { if (pack != source) pack.delete() }
                }
                resultKey = if (ok && flash) R.string.cmota_done_flash
                else if (ok) R.string.cmota_done_push else R.string.cmota_done_fail
                diagnostic(if (ok) if (flash) "flash-request-sent" else "pack-sent" else "failed", "", failed = !ok)
                append(if (ok && flash) "✓ flash command sent" else if (ok) "✓ pushed" else "✖ failed")
            } catch (e: CancellationException) {
                diagnostic("cancelled", "")
                throw e
            } catch (t: Exception) {
                diagnostic("error", "error=${InstrumentSocketDiagnostics.errorCode(t)}", failed = true)
                append("✖ " + t.message.orEmpty())
                resultKey = R.string.cmota_done_fail
            } finally {
                busy = false; phase = ""
            }
        }
    }

    fun pushPhoneOta() {
        val source = zip ?: return
        if (!ae5iPack || !packReady || busy || meterBusy || connecting || !phoneOtaAvailable) return
        val identity = state
        val logScope = AppLog.account(context, identity.vehicle?.ownerAccountId.orEmpty(), "", "meter-phone-ota")
        val group = currentGroup()
        val (owner, networkInterface) = group
        busy = true; percent = 0; phase = "connect"; resultKey = null
        scope.launch {
            var started = false
            try {
                AppLog.networkPlatform(logScope, "meter_phone_ota", "start")
                runInterruptible(Dispatchers.IO) {
                    val route = meterRoute(context, owner, networkInterface)
                    val pack = MeterPackVerify.extractInnerPack(source)
                    try {
                        val version = MeterOtaWire.packageVersion(pack)
                        val md5 = MeterOtaWire.md5(pack)
                        fun checkVehicle() {
                            val current = repository.state.value
                            check(ae5iMeterVehicle(current) && current.accountEpoch == identity.accountEpoch &&
                                current.vehicleEpoch == identity.vehicleEpoch) {
                                context.getString(R.string.cmota_phone_vehicle_changed)
                            }
                        }
                        fun checkRoute() {
                            checkVehicle()
                            if (currentGroup() != group || meterRoute(context, owner, networkInterface) != route)
                                throw IOException(context.getString(R.string.cmota_route_changed))
                        }
                        checkRoute()
                        scope.launch { append(context.getString(R.string.cmota_target, route.address.hostAddress, MeterOtaWire.PORT)) }
                        route.connect(MeterOtaWire.PORT).use { socket ->
                            MeterOtaWire(socket).use { client ->
                                val installed = client.version()
                                checkRoute()
                                AppLog.networkPlatform(logScope, "meter_phone_ota", "ready")
                                scope.launch {
                                    append(context.getString(R.string.cmota_phone_versions, installed, version))
                                    phase = "data"
                                }
                                var lastPercent = -1
                                try {
                                    client.push(pack, MeterPackPusher.REMOTE_NAME, version, md5) { sent, total ->
                                        val pct = (sent * 100 / total).toInt()
                                        if (pct != lastPercent) {
                                            lastPercent = pct
                                            scope.launch {
                                                percent = pct
                                                if (pct == 100) phase = "wait"
                                            }
                                        }
                                    }
                                } finally { started = client.started }
                            }
                        }
                    } finally { if (pack != source) pack.delete() }
                }
                AppLog.networkPlatform(logScope, "meter_phone_ota", "install_requested")
                resultKey = R.string.cmota_phone_confirmed
            } catch (e: CancellationException) {
                AppLog.networkPlatform(logScope, "meter_phone_ota", "cancelled")
                if (started) AppLog.networkPlatform(logScope, "meter_phone_ota", "outcome_unknown")
                throw e
            } catch (e: Exception) {
                AppLog.networkPlatform(logScope, "meter_phone_ota", if (started) "outcome_unknown" else "error")
                append("✖ " + e.message.orEmpty())
                resultKey = if (started) R.string.cmota_phone_pending else R.string.cmota_done_fail
            } finally {
                AppLog.networkPlatform(logScope, "meter_phone_ota", "stop")
                busy = false; phase = ""
            }
        }
    }

    BackHandler(enabled = busy) { leaveAsk = true }

    CouiPage(
        title = stringResource(R.string.cmota_title),
        onBack = { if (busy) leaveAsk = true else onBack() },
        modifier = modifier,
        actions = {
            IconButton(onClick = { onOpen("ota_settings") }, enabled = !busy && !meterBusy) {
                Icon(CouiMaterialSymbols.Settings, stringResource(R.string.cmota_settings),
                    Modifier.width(20.dp).height(20.dp), tint = COUITheme.colorScheme.labelPrimary)
            }
        },
    ) {
        item(key = "warn") {
            val warn = if (COUITheme.colorScheme.isDark) METER_WARN_DARK else METER_WARN_LIGHT
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                    .background(warn.container, RoundedCornerShape(22.dp))
                    .border(1.dp, warn.stroke, RoundedCornerShape(22.dp))
                    .padding(14.dp),
            ) {
                Row {
                    Text("⚠", color = warn.icon, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            stringResource(R.string.cmota_warn_title),
                            color = warn.title, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.cmota_warn_lines),
                            color = warn.body, fontSize = 12.sp, style = COUITheme.textStyles.bodyS,
                        )
                    }
                }
            }
        }
        item(key = "pack") {
            PreferenceCategory(title = stringResource(R.string.cmota_pack))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                if (zip != null) "$packName · $packSize B" else "—",
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                            verdict?.let {
                                Spacer(Modifier.height(6.dp))
                                Text(stringResource(it), style = COUITheme.textStyles.bodyS,
                                    color = COUITheme.colorScheme.labelPrimary)
                            }
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = { picker.launch("*/*") },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !busy && !meterBusy,
                                colors = ButtonDefaults.buttonColorsPrimary(),
                                materialBackdrop = false,
                            ) { Text(stringResource(R.string.cmota_pick)) }
                        }
                    }
                }
            }
        }
        item(key = "link") {
            PreferenceCategory(title = stringResource(R.string.cmota_link))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Button(
                                onClick = {
                                    if (scanning) p2p?.stopScan()
                                    else if (VehicleP2pConnection.hasPermission(context)) p2p?.scan()
                                    else permissionLauncher.launch(arrayOf(VehicleP2pConnection.permission(context)))
                                },
                                modifier = Modifier.weight(1f),
                                enabled = !busy && !meterBusy && !connecting,
                                colors = ButtonDefaults.buttonColorsPrimary(),
                                materialBackdrop = false,
                            ) { Text(stringResource(if (scanning) R.string.cmota_stop_scan else R.string.cmota_scan)) }
                            Spacer(Modifier.width(8.dp))
                            // SpeedHunter 同口径：右键固定「停止连接」，连接中=取消建连、建组=拆组。
                            Button(
                                onClick = { if (connecting) p2p?.stopConnect() else p2p?.disconnect() },
                                modifier = Modifier.weight(1f),
                                enabled = !busy && !meterBusy && (connecting || groupFormed || scanning),
                                colors = ButtonDefaults.buttonColors(),
                                materialBackdrop = false,
                            ) { Text(stringResource(R.string.cmota_stop_connect)) }
                        }
                    }
                    if (peers.isNotEmpty()) item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                            // 行右按钮按 SpeedHunter 时机切换：断开（已建组）/ 停止连接（连接中）/
                            // 连接（预选目标）/ 选择（其余设备，点击即连并转为目标）。
                            peers.take(8).forEach { device ->
                                val connectedThis = groupFormed && device.deviceAddress.equals(targetMac, true)
                                val connectingThis = connecting && device.deviceAddress.equals(targetMac, true)
                                val isTarget = device.deviceAddress.equals(targetMac, true)
                                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(device.deviceName.ifBlank { device.deviceAddress },
                                            style = COUITheme.textStyles.bodyM,
                                            color = COUITheme.colorScheme.labelPrimary)
                                        Text(device.deviceAddress + " · " + stringResource(
                                            when {
                                                connectedThis -> R.string.cmota_peer_connected
                                                connectingThis -> R.string.cmota_peer_connected
                                                MeterCarP2p.isCarName(device.deviceName) -> R.string.cmota_peer_car
                                                else -> R.string.cmota_peer_avail
                                            }),
                                            style = COUITheme.textStyles.bodyS,
                                            color = COUITheme.colorScheme.labelSecondary)
                                    }
                                    Button(
                                        onClick = {
                                            when {
                                                connectedThis -> { peerName = device.deviceName; p2p?.disconnect() }
                                                connectingThis -> p2p?.stopConnect()
                                                else -> {
                                                    peerName = device.deviceName
                                                    targetMac = device.deviceAddress
                                                    p2p?.connect(device)
                                                }
                                            }
                                        },
                                        enabled = !busy && !meterBusy,
                                        colors = if (connectedThis || connectingThis) ButtonDefaults.buttonColors()
                                        else ButtonDefaults.buttonColorsPrimary(),
                                        materialBackdrop = false,
                                    ) { Text(stringResource(when {
                                        connectedThis -> R.string.cmota_disconnect
                                        connectingThis -> R.string.cmota_stop_connect
                                        isTarget -> R.string.cmota_peer_connect
                                        else -> R.string.cmota_peer_pick
                                    })) }
                                }
                            }
                        }
                    }
                    item {
                        Text(
                            if (peers.isEmpty()) {
                                stringResource(if (connecting) R.string.cmota_peer_connecting
                                else if (scanning) R.string.cmota_peer_scanning else R.string.cmota_peer_none)
                            } else stringResource(R.string.cmota_peer_found, peers.size),
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                }
            }
        }
        item(key = "carinfo") {
            PreferenceCategory(title = stringResource(R.string.cmota_carinfo))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            InfoRow(stringResource(R.string.cmota_device),
                                if (groupFormed && peerName.isNotBlank()) peerName else "—")
                            InfoRow(stringResource(R.string.cmota_owner_addr),
                                if (groupFormed) groupOwner else "—")
                            InfoRow(stringResource(R.string.cmota_role),
                                if (groupFormed) stringResource(R.string.cmota_role_client) else "—")
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(if (groupFormed || hotspot != null) R.string.cmota_link_ok else R.string.cmota_link_none),
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                        }
                    }
                }
            }
        }
        if (ae5iMeterVehicle(state)) item(key = "instrument_controls") {
            key(state.accountEpoch, state.vehicleEpoch, groupOwner, groupInterface, targetMac, hotspot) {
                CouiAe5iMeterControls(repository, state, groupOwner, groupInterface, hotspot,
                    enabled = !busy && !connecting && !scanning,
                    autoRead = !meterBusy && (hotspot != null || groupOwner.isNotEmpty() && groupInterface.isNotEmpty()),
                    onBusy = { meterBusy = it })
            }
        }
        item(key = "flash") {
            PreferenceCategory(title = stringResource(R.string.cmota_flash))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                when {
                                    busy && phase == "verify" -> stringResource(R.string.cmota_phase_verify)
                                    busy && phase == "connect" -> stringResource(R.string.cmota_phase_connect)
                                    busy && phase == "port_wait" -> stringResource(R.string.cmota_phase_port_wait)
                                    busy && phase == "data" -> stringResource(R.string.cmota_phase_data, percent)
                                    busy && phase == "wait" -> stringResource(R.string.cmota_phase_wait)
                                    busy -> stringResource(R.string.cmota_phase_connect)
                                    resultKey != null -> stringResource(resultKey!!)
                                    else -> stringResource(R.string.cmota_ready)
                                },
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                            Spacer(Modifier.height(10.dp))
                            // 进度条常驻按钮上方：就绪 0%，传输中按百分比，结束停在终值。
                            LinearProgressIndicator(
                                progress = percent / 100f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text("$percent%", style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = { if (!MeterPushSettings.pushOnly(context)) flashAsk = true else push() },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = packReady && !busy && !meterBusy && !connecting,
                                colors = ButtonDefaults.buttonColorsPrimary(),
                                materialBackdrop = false,
                            ) { Text(stringResource(if (MeterPushSettings.pushOnly(context)) R.string.cmota_push
                            else R.string.cmota_flash)) }
                            if (phoneOtaAvailable) {
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { phoneAsk = true },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = ae5iPack && packReady && !busy && !meterBusy && !connecting,
                                    materialBackdrop = false,
                                ) { Text(stringResource(R.string.cmota_phone_ota)) }
                            }
                        }
                    }
                }
            }
        }
        item(key = "log") {
            PreferenceCategory(title = stringResource(R.string.cmota_log))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Row(Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.cmota_log),
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.labelPrimary)
                                Spacer(Modifier.width(12.dp))
                                SmallSecondaryButton(
                                    stringResource(if (copied) R.string.cmota_copied else R.string.cmota_copy),
                                    enabled = log.isNotEmpty(),
                                ) {
                                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                        as android.content.ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("ota", log.joinToString("\n")))
                                    copied = true
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Box(
                                Modifier.fillMaxWidth().height(240.dp)
                                    .verticalScroll(logScroll).padding(12.dp),
                            ) {
                                Text(
                                    log.joinToString("\n").ifEmpty { " " },
                                    style = COUITheme.textStyles.bodyS,
                                    color = COUITheme.colorScheme.labelSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
        item(key = "tail") { Spacer(Modifier.height(16.dp)) }
    }

    if (flashAsk) {
        CouiOverlayDialog(
            show = true,
            title = stringResource(R.string.cmota_flash),
            summary = stringResource(R.string.cmota_confirm_flash),
            onDismissRequest = { flashAsk = false },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { flashAsk = false }),
                positive = DialogButtonBarAction(stringResource(R.string.cmota_start), recommended = true, onClick = { flashAsk = false; push() }),
            )
        }
    }
    if (phoneAsk) {
        CouiOverlayDialog(
            show = true,
            title = stringResource(R.string.cmota_phone_ota),
            summary = stringResource(R.string.cmota_phone_confirm),
            onDismissRequest = { phoneAsk = false },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { phoneAsk = false }),
                positive = DialogButtonBarAction(stringResource(R.string.cmota_start), recommended = true,
                    onClick = { phoneAsk = false; pushPhoneOta() }),
            )
        }
    }
    if (leaveAsk) {
        CouiOverlayDialog(
            show = true,
            title = stringResource(R.string.cmota_leave),
            summary = stringResource(R.string.cmota_leave_hint),
            onDismissRequest = { leaveAsk = false },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.cmota_stay), onClick = { leaveAsk = false }),
                positive = DialogButtonBarAction(stringResource(R.string.cmota_leave_ok), recommended = true, onClick = { leaveAsk = false; onBack() }),
            )
        }
    }
}

@Composable
private fun CouiAe3MeterPackagePage(repository: CouiRepository, state: CouiState, onBack: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled = ae3MeterVehicle(state)
    val hotspot = observeMeterHotspot(context, enabled, MeterDisplayWire.audioHost(meterVehicleModel(state)))
    var busy by remember { mutableStateOf(false) }
    var audioBusy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null || busy || audioBusy || !enabled) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            result = ""
            try {
                result = runInterruptible(Dispatchers.IO) {
                    val copy = File.createTempFile("ae3-meter-ota-", ".zip", context.cacheDir)
                    try {
                        copyCapped(uri, context.contentResolver, copy)
                        val version = Ae3MeterPackage.verify(copy)
                        context.getString(R.string.cmota_ae3_verified, version, copy.length())
                    } finally {
                        copy.delete()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                result = context.getString(R.string.cmota_ae3_failed)
            } finally {
                busy = false
            }
        }
    }
    CouiPage(title = stringResource(R.string.cmota_ae3_title), onBack = onBack, modifier = modifier) {
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item { BasicComponent(summary = stringResource(R.string.cmota_ae3_hint)) }
                    item { ArrowPreference(title = stringResource(R.string.cmota_pick),
                        enabled = enabled && !busy && !audioBusy, onClick = { picker.launch("*/*") }) }
                    if (busy || result.isNotEmpty()) item {
                        BasicComponent(summary = if (busy) stringResource(R.string.cmota_phase_verify) else result)
                    }
                }
            }
        }
        if (enabled) item(key = "ae3_audio") {
            key(hotspot) {
                CouiAe5iMeterControls(repository, state, "", "", hotspot,
                    enabled = !busy && hotspot != null, autoRead = false, onBusy = { audioBusy = it }, audioOnly = true)
            }
        }
    }
}

@Composable
private fun InfoRow(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, Modifier.width(110.dp), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
        Text(value, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelPrimary)
    }
}

/** OTA推送设置（SpeedHunter 二级设置页形态）。 */
@Composable
internal fun CouiMeterOtaSettingsPage(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var pushOnly by remember { mutableStateOf(MeterPushSettings.pushOnly(context)) }
    CouiPage(title = stringResource(R.string.cmota_settings), onBack = onBack, modifier = modifier) {
        item(key = "switches") {
            PreferenceCategory(title = stringResource(R.string.cmota_settings))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item {
                        SwitchPreference(
                            title = stringResource(R.string.cmota_push_only),
                            summary = stringResource(R.string.cmota_push_only_hint),
                            checked = pushOnly,
                            onCheckedChange = {
                                pushOnly = it
                                MeterPushSettings.setPushOnly(context, it)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** SAF 拷贝到私有缓存；上限 512 MiB，空文件拒绝。 */
private fun copyCapped(uri: android.net.Uri, resolver: android.content.ContentResolver, target: File) {
    val stream = resolver.openInputStream(uri) ?: throw java.io.IOException("unreadable")
    stream.use { source ->
        java.io.FileOutputStream(target).use { out ->
            val buffer = ByteArray(1 shl 16)
            var size = 0L
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                size += n
                if (size > 512L * 1024 * 1024) throw java.io.IOException("too large")
                out.write(buffer, 0, n)
            }
            if (size == 0L) throw java.io.IOException("empty")
        }
    }
}
