package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Copy
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

internal class WallpaperTransferInput(val spec: String, val mainPng: String? = null, val speedPng: String? = null)

internal class CouiWallpaperTransfer(
    private val context: Context,
    private val frame: WallpaperIdentity,
    private val host: WallpaperTransferJobs.NativeHost,
    private val active: AtomicBoolean,
    private val local: Boolean,
    private val scope: CoroutineScope,
    private val readHome: suspend () -> JSONObject,
) {
    private val jobs = WallpaperTransferJobs(context, host)
    private val homeLock = Mutex()
    private var ticket = ""
    private var profile by mutableStateOf<WallpaperActivity.Spec?>(null)
    private var home: JSONObject? = null
    private var working by mutableStateOf(false)
    private var verified = false
    var revision by mutableIntStateOf(0)
        private set
    var snapshot by mutableStateOf(JSONObject())
        private set
    var error by mutableStateOf("")
        private set
    var confirm by mutableStateOf(false)
    var manual by mutableStateOf(!host.allowAuto())
    var loadingTarget by mutableStateOf(false)
        private set
    var sendHint by mutableIntStateOf(0)
        private set
    val busy get() = working || snapshot.optBoolean("busy")
    val packageReady get() = snapshot.optBoolean("packageReady")
    val terminal get() = snapshot.optString("status") == "done" || snapshot.optString("error") == "result_unknown"
    val canConfirm get() = !busy && !terminal && packageReady && (!local || snapshot.optBoolean("preparationConfirmed"))
    val ssid get() = profile?.profile?.ssid.orEmpty()
    val password get() = profile?.profile?.password.orEmpty()

    private suspend fun target(): JSONObject = withTimeoutOrNull(25_000) {
        // 同时约束自动预读和显式操作的排锁等待；底层 HTTP 的超时不覆盖仓库排队。
        homeLock.withLock {
            check(host.current())
            home?.let { return@withLock it }
            loadingTarget = true
            try {
                val captured = readHome()
                check(host.current() && captured.optString("vinNo") == frame.vin)
                val spec = JSONObject().put("wallpaperNum", "1").put("displayWallpaperSet", "1")
                    .put("wifiAddress", captured.get("wifiAddress") as String)
                if (captured.has("mmiWifiIp") && !captured.isNull("mmiWifiIp")) spec.put("carIp", captured.get("mmiWifiIp"))
                profile = WallpaperActivity.Spec.parse(spec.toString()).also { check(it.profile != null) }
                captured.also { home = it }
            } finally {
                loadingTarget = false
            }
        }
    } ?: error("wallpaper target unavailable")

    suspend fun loadTarget() {
        try { target() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* 手动连接区显示资料不可用；显式操作可以重试。 */ }
    }

    private suspend fun ensureTicket() {
        val spec = checkNotNull(profile)
        check(host.current() && host.foreground())
        if (ticket.isNotEmpty() && snapshot.optString("error") !in setOf("initialization_failed", "stale_session", "invalid_ticket")) return
        if (ticket.isNotEmpty()) jobs.cancel(null, ticket)
        val connectionSpec = JSONObject().put("wallpaperNum", "1").put("displayWallpaperSet", "1")
            .put("wifiAddress", spec.wifiAddress).put("carIp", spec.carIp)
        ticket = jobs.begin(null, frame.vin, frame.session.vehicleEpoch, connectionSpec.toString())
        check(ticket.isNotEmpty())
        revision++
        val ready = withTimeoutOrNull(16_000) {
            while (poll() && snapshot.optString("status") == "initializing") delay(60)
            snapshot.optString("status") == "ready"
        }
        if (ready != true) {
            jobs.cancel(null, ticket)
            ticket = ""
            snapshot = JSONObject()
            check(false) { "wallpaper ticket initialization failed" }
        }
    }

    private suspend fun startOperation(failure: String, operation: suspend (JSONObject) -> Unit) {
        if (busy || terminal || !host.foreground() || !host.current()) return
        error = ""
        working = true
        try {
            val home = target()
            ensureTicket()
            operation(home)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = if (profile == null) "target_unavailable" else failure
        } finally {
            working = false
        }
    }

    suspend fun prepare(read: suspend (JSONObject) -> WallpaperTransferInput) {
        if (packageReady) return
        sendHint = 0
        startOperation(if (local) "preparation_failed" else "download_failed") { home ->
            val input = read(home)
            check(host.current())
            receive(jobs.prepareNative(ticket, input.spec, if (local) input.mainPng.orEmpty() else null,
                if (local) input.speedPng.orEmpty() else null))
        }
    }

    fun connect() { scope.launch { startOperation("connection_failed") { run("connect") } } }

    fun openWifiSettings() {
        if (!host.current() || !host.foreground()) return
        error = if (host.openWifiSettings()) "" else "wifi_settings_failed"
    }

    fun requestSend() {
        if (busy || terminal) return
        sendHint = if (!canConfirm) R.string.cwt_prepare_first else 0
        confirm = canConfirm
    }

    fun send() {
        confirm = false
        if (canConfirm) run("apply", manual)
    }

    private fun run(action: String, manualApply: Boolean = false) {
        if (ticket.isEmpty() || !host.current() || !host.foreground()) return
        receive(jobs.action(null, ticket, action, manualApply))
    }

    private fun receive(result: String) {
        val reply = JSONObject(result)
        error = if (reply.optBoolean("accepted")) "" else reply.optString("error")
        snapshot = JSONObject(jobs.poll(null, ticket))
    }

    fun poll(): Boolean {
        if (ticket.isEmpty() || !host.current()) return false
        val next = JSONObject(jobs.poll(null, ticket))
        if (next.optString("ticket") != ticket) return false
        snapshot = next
        if (local && packageReady && !next.optBoolean("busy") && !next.optBoolean("preparationConfirmed") && host.foreground())
            run("confirm-preparation")
        return true
    }

    fun takeVerified(wallpaperId: String): Boolean {
        if (verified || snapshot.optString("status") != "done" || !host.current()) return false
        verified = true
        val receipt = CouiWallpaperReceipt.verified(context, frame.session, wallpaperId) ?: return false
        return CouiWallpaperReceipt.consume(receipt, frame.session, wallpaperId)
    }

    fun resumed() { jobs.resumed() }
    fun close() { if (active.getAndSet(false)) jobs.close() }

    fun copy(networkName: Boolean, label: String): Boolean {
        if (!host.current() || !host.foreground()) return false
        val value = if (networkName) ssid else password
        if (value.isEmpty()) return false
        return runCatching {
            val clip = ClipData.newPlainText(label, value)
            if (Build.VERSION.SDK_INT >= 24) clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }.isSuccess
    }
}

@Composable
internal fun rememberCouiWallpaperTransfer(
    repository: CouiRepository,
    frame: WallpaperIdentity?,
    local: Boolean,
    wallpaperId: String = "",
    onVerified: () -> Unit = {},
): CouiWallpaperTransfer? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val latestVerified by rememberUpdatedState(onVerified)
    var permissionResult by remember { mutableStateOf<Consumer<Boolean>?>(null) }
    var requested by remember { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        val callback = permissionResult
        permissionResult = null
        callback?.accept(grants[requested] == true)
    }
    val transfer = remember(frame, lifecycle, repository, context, local, wallpaperId) {
        if (frame == null) null else {
            val active = AtomicBoolean(true)
            CouiWallpaperTransfer(context.applicationContext, frame, object : WallpaperTransferJobs.NativeHost {
                override fun current() = active.get() && wallpaperIdentityCurrent(repository.state.value, frame)
                override fun foreground() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                override fun allowAuto() = repository.state.value.vehicle?.raw?.optString("sharedFlag") !in setOf("1", "true")
                override fun openWifiSettings() = foreground() && runCatching {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                }.isSuccess
                override fun requestPermission(manual: Boolean, callback: Consumer<Boolean>) {
                    if (!current() || !foreground() || permissionResult != null) { callback.accept(false); return }
                    val fine = Manifest.permission.ACCESS_FINE_LOCATION
                    val permission = if (manual) fine else VehicleP2pConnection.permission(context)
                    if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) { callback.accept(true); return }
                    permissionResult = callback
                    requested = permission
                    try {
                        launcher.launch(if (permission == fine) arrayOf(fine, Manifest.permission.ACCESS_COARSE_LOCATION) else arrayOf(permission))
                    } catch (_: RuntimeException) {
                        permissionResult = null
                        callback.accept(false)
                    }
                }
            }, active, local, scope) {
                val cached = repository.state.value.obj("vehicle_home")
                if (cached.optString("vinNo") == frame.vin && cached.optString("wifiAddress").isNotBlank()) cached
                else repository.call("vehicle_home", isCurrent = {
                    active.get() && wallpaperIdentityCurrent(repository.state.value, frame)
                }).also { check(it.ok) }.obj()
            }
        }
    }
    DisposableEffect(transfer, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) transfer?.resumed() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); transfer?.close() }
    }
    LaunchedEffect(transfer) { transfer?.loadTarget() }
    LaunchedEffect(transfer, transfer?.revision) {
        while (transfer?.poll() == true) {
            if (transfer.takeVerified(wallpaperId)) latestVerified()
            delay(350)
        }
    }
    return transfer
}

internal fun LazyListScope.wallpaperTransferSteps(
    transfer: CouiWallpaperTransfer?, local: Boolean, prepareEnabled: Boolean, onPrepare: () -> Unit,
) {
    item("package") {
        PreferenceCategory(title = stringResource(R.string.cwt_step_prepare))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup {
                if (transfer?.packageReady == true) item { BasicComponent(title = stringResource(R.string.cwt_package_ready)) }
                else item { WallpaperAction(if (local) R.string.cwt_build else R.string.cwt_download,
                    enabled = prepareEnabled && transfer != null && !transfer.busy, onClick = onPrepare) }
                if (transfer?.snapshot?.optString("operation") in setOf("download", "prepare") && transfer?.busy == true) item {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        progress = transfer.snapshot.optInt("downloadProgress").takeIf { it > 0 }?.div(100f))
                }
            }
        }
    }
    item("vehicle_connection") { WallpaperConnectionStep(transfer) }
    item("send") { WallpaperSendStep(transfer) }
    item("transfer_log") { WallpaperTransferLog(transfer) }
}

@Composable
private fun WallpaperConnectionStep(transfer: CouiWallpaperTransfer?) {
    val manual = transfer?.manual == true
    val enabled = transfer != null && !transfer.busy
    PreferenceCategory(title = stringResource(R.string.cwt_step_connect))
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            item {
                SegmentButton(items = listOf(stringResource(R.string.cwt_auto), stringResource(R.string.cwt_manual)),
                    selectedIndex = if (manual) 1 else 0, enabled = enabled,
                    onSelectedIndexChange = { transfer?.manual = it == 1 },
                    modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
            if (manual) {
                item { WallpaperCredential(transfer, true) }
                item { WallpaperCredential(transfer, false) }
                item { WallpaperAction(R.string.cwt_wifi_settings, enabled = enabled, onClick = transfer::openWifiSettings) }
            } else item {
                val connecting = transfer?.snapshot?.optBoolean("connecting") == true
                WallpaperAction(if (connecting) R.string.cwt_connecting else R.string.cwt_connect_now,
                    enabled = enabled && !transfer.terminal,
                    onClick = { transfer?.connect() })
            }
        }
    }
}

@Composable
private fun WallpaperCredential(transfer: CouiWallpaperTransfer, networkName: Boolean) {
    val label = stringResource(if (networkName) R.string.cwt_ssid else R.string.cwt_password)
    val value = if (networkName) transfer.ssid else transfer.password
    val copyLabel = stringResource(if (networkName) R.string.cwt_copy_ssid else R.string.cwt_copy_password)
    BasicComponent(title = label, summary = value.ifBlank {
        stringResource(if (transfer.loadingTarget) R.string.cwt_log_init else R.string.cwt_target_unavailable)
    }, endActions = {
        IconButton(onClick = { transfer.copy(networkName, label) }, enabled = value.isNotEmpty(), material = false,
            minWidth = 48.dp, minHeight = 48.dp) {
            Icon(COUIIcons.Copy, contentDescription = copyLabel, modifier = Modifier.size(18.dp))
        }
    })
}

@Composable
private fun WallpaperSendStep(transfer: CouiWallpaperTransfer?) {
    PreferenceCategory(title = stringResource(R.string.cwt_step_send))
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            item { WallpaperAction(R.string.cwt_send, enabled = transfer != null && !transfer.busy && !transfer.terminal,
                onClick = { transfer?.requestSend() }) }
            val sendHint = transfer?.sendHint ?: 0
            if (sendHint != 0) item { BasicComponent(summary = stringResource(sendHint)) }
            if (transfer?.snapshot?.optString("operation") == "apply" && !transfer.busy) {
                val error = transfer.snapshot.optString("error")
                if (error.isNotBlank()) item { BasicComponent(summary = stringResource(wallpaperLogLabel(error))) }
            }
            if (transfer?.snapshot?.optString("operation") == "apply" && transfer.busy) item {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp), progress = transfer.snapshot.optInt("sendProgress") / 100f)
            }
            if (transfer?.snapshot?.optString("status") == "done") item {
                BasicComponent(summary = stringResource(R.string.cwp_local_verified))
            }
        }
    }
}

@Composable
private fun WallpaperAction(label: Int, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        minHeight = 44.dp, colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
        Text(stringResource(label))
    }
}

@Composable
internal fun WallpaperTransferConfirmation(transfer: CouiWallpaperTransfer?) {
    CouiOverlayDialog(show = transfer?.confirm == true, title = stringResource(R.string.cwt_send),
        summary = stringResource(R.string.cwt_send_confirm), onDismissRequest = { transfer?.confirm = false }) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cw_cancel)) { transfer?.confirm = false },
            positive = DialogButtonBarAction(stringResource(R.string.cw_confirm), enabled = transfer?.canConfirm == true, recommended = true) {
                transfer?.send()
            },
        )
    }
}

@Composable
private fun WallpaperTransferLog(transfer: CouiWallpaperTransfer?) {
    val snapshot = transfer?.snapshot
    val logs = snapshot?.optJSONArray("logs")
    val error = transfer?.error.orEmpty().ifEmpty { snapshot?.optString("error").orEmpty() }
    val time = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(stringResource(R.string.cwt_log), style = COUITheme.textStyles.bodyM)
            if (error.isNotBlank()) Text(stringResource(wallpaperLogLabel(error)), color = COUITheme.colorScheme.labelPrimary)
            if (logs == null || logs.length() == 0) Text(stringResource(R.string.cwt_log_empty), color = COUITheme.colorScheme.labelSecondary)
            else LazyColumn(Modifier.fillMaxWidth().height((logs.length().coerceIn(3, 8) * 23).dp)) {
                items(logs.length()) { index ->
                    val entry = logs.optJSONObject(logs.length() - 1 - index) ?: return@items
                    Text(time.format(Date(entry.optLong("at"))) + "  " + stringResource(wallpaperLogLabel(entry.optString("text"))),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.padding(vertical = 2.dp))
                }
            }
        }
    }
}

private fun wallpaperLogLabel(code: String): Int = when (code) {
    "initializing" -> R.string.cwt_log_init
    "prepare" -> R.string.cwt_log_build
    "download" -> R.string.cwt_log_download
    "prepared", "downloaded" -> R.string.cwt_package_ready
    "ready" -> R.string.cwt_log_ready
    "wifi-settings" -> R.string.cwt_wifi_settings
    "connect" -> R.string.cwt_connect
    "check" -> R.string.cwt_check
    "route_missing", "not_connected" -> R.string.cwt_no_connection
    "route_verified" -> R.string.cwt_log_route
    "apply" -> R.string.cwt_log_send
    "hashing" -> R.string.cwt_log_hash
    "waiting_info_ack" -> R.string.cwt_log_info
    "waiting_complete_ack" -> R.string.cwt_log_complete
    "waiting_verification" -> R.string.cwt_log_verify
    "verified", "done" -> R.string.cwp_local_verified
    "permission_denied" -> R.string.cwt_error_permission
    "initialization_failed", "stale_session" -> R.string.cw_native_metadata
    "target_unavailable" -> R.string.cwt_target_unavailable
    "target_changed" -> R.string.cwt_target_changed
    "package_not_ready", "preparation_not_confirmed" -> R.string.cwt_prepare_first
    "stale_navigation", "invalid_ticket" -> R.string.cwt_error_stale
    "auto_unavailable" -> R.string.cwt_auto_unavailable
    "internet_unavailable" -> R.string.cwt_error_internet
    "download_failed", "download_unavailable" -> R.string.cwt_error_download
    "preparation_failed" -> R.string.cwt_error_build
    "connection_failed", "wifi_settings_failed" -> R.string.cwt_error_connection
    "timeout" -> R.string.cwt_error_timeout
    "result_unknown", "result_locked" -> R.string.cwt_error_unknown
    else -> R.string.cwt_error_generic
}
