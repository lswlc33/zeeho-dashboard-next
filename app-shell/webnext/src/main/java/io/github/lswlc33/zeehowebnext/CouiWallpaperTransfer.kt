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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.TabRowWithContour
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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
) {
    private val jobs = WallpaperTransferJobs(context, host)
    private var ticket = ""
    private var profile by mutableStateOf<WallpaperActivity.Spec?>(null)
    private var preparing by mutableStateOf(false)
    private var enqueueDownload = false
    private var verified = false
    var revision by mutableIntStateOf(0)
        private set
    var snapshot by mutableStateOf(JSONObject())
        private set
    var error by mutableStateOf("")
        private set
    var confirm by mutableStateOf(false)
    val busy get() = preparing || snapshot.optBoolean("busy")
    val opened get() = profile != null
    val packageReady get() = snapshot.optBoolean("packageReady")
    val terminal get() = snapshot.optString("status") == "done" || snapshot.optString("error") == "result_unknown"
    val auto get() = profile?.autoAvailable == true && host.allowAuto()
    val connected get() = snapshot.optBoolean("connected")
    val canSend get() = !busy && !terminal && snapshot.optBoolean("canApply")
    val ssid get() = profile?.profile?.ssid.orEmpty()
    val password get() = profile?.profile?.password.orEmpty()

    suspend fun prepare(read: suspend () -> WallpaperTransferInput) {
        if (busy || packageReady || !host.foreground() || !host.current()) return
        error = ""
        if (!local && opened && snapshot.optString("error") !in setOf("initialization_failed", "stale_session")) {
            run("download")
            return
        }
        preparing = true
        try {
            val input = read()
            if (!host.current()) return
            val checked = if (local) WallpaperLocalPackage.parse(input.spec).spec else WallpaperActivity.Spec.parse(input.spec)
            check(checked.profile != null)
            if (ticket.isNotEmpty()) jobs.cancel(null, ticket)
            ticket = if (local) jobs.beginLocal(null, frame.vin, frame.session.vehicleEpoch,
                input.spec, input.mainPng.orEmpty(), input.speedPng.orEmpty())
            else jobs.begin(null, frame.vin, frame.session.vehicleEpoch, input.spec)
            check(ticket.isNotEmpty())
            profile = checked
            enqueueDownload = !local
            snapshot = jobs.poll(null, ticket).let(::JSONObject)
            revision++
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "initialization_failed"
        } finally {
            preparing = false
        }
    }

    fun run(action: String) {
        if (ticket.isEmpty() || !host.current() || !host.foreground()) return
        val reply = JSONObject(jobs.action(null, ticket, action))
        error = if (reply.optBoolean("accepted")) "" else reply.optString("error")
        snapshot = JSONObject(jobs.poll(null, ticket))
    }

    fun poll(): Boolean {
        if (ticket.isEmpty() || !host.current()) return false
        val next = JSONObject(jobs.poll(null, ticket))
        if (next.optString("ticket") != ticket) return false
        snapshot = next
        if (enqueueDownload && next.optString("status") == "ready" && host.foreground()) {
            enqueueDownload = false
            run("download")
        }
        if (local && packageReady && !next.optBoolean("preparationConfirmed") && host.foreground()) run("confirm-preparation")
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
            }, active, local)
        }
    }
    DisposableEffect(transfer, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) transfer?.resumed() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); transfer?.close() }
    }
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
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup {
                item { BasicComponent(title = stringResource(R.string.cwt_step_prepare)) }
                item { ArrowPreference(title = stringResource(if (local) R.string.cwt_build else R.string.cwt_download),
                    enabled = prepareEnabled && transfer != null && !transfer.busy && !transfer.packageReady, onClick = onPrepare) }
                if (transfer?.packageReady == true) item { BasicComponent(summary = stringResource(R.string.cwt_package_ready)) }
                if (transfer?.snapshot?.optString("operation") == "download" && transfer.busy) item {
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
    val auto = transfer?.auto == true
    var manual by remember(transfer, auto) { mutableStateOf(!auto) }
    val enabled = transfer != null && transfer.packageReady && !transfer.busy && !transfer.terminal
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            item { BasicComponent(title = stringResource(R.string.cwt_step_connect)) }
            if (transfer?.opened == true) {
                if (auto) item {
                    TabRowWithContour(tabs = listOf(stringResource(R.string.cwt_auto), stringResource(R.string.cwt_manual)),
                        selectedTabIndex = if (manual) 1 else 0,
                        onTabSelected = { if (!transfer.busy && !transfer.terminal) manual = it == 1 },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                } else item { BasicComponent(title = stringResource(R.string.cwt_manual), summary = stringResource(R.string.cwt_auto_unavailable)) }
                if (manual) {
                    item { WallpaperCredential(transfer, true) }
                    item { WallpaperCredential(transfer, false) }
                    item { ArrowPreference(title = stringResource(R.string.cwt_wifi_settings), enabled = enabled,
                        onClick = { transfer.run("wifi-settings") }) }
                }
                item { ArrowPreference(title = stringResource(if (manual) R.string.cwt_check else R.string.cwt_connect),
                    enabled = enabled, onClick = { transfer.run(if (manual) "check" else "connect") }) }
                item { BasicComponent(summary = stringResource(when {
                    transfer.snapshot.optBoolean("connecting") -> R.string.cwt_connecting
                    transfer.connected && transfer.snapshot.optString("connectionMode") == "p2p" -> R.string.cwt_p2p_verified
                    transfer.connected -> R.string.cwt_wifi_verified
                    else -> R.string.cwt_no_connection
                })) }
            } else item { BasicComponent(summary = stringResource(R.string.cwt_prepare_first)) }
        }
    }
}

@Composable
private fun WallpaperCredential(transfer: CouiWallpaperTransfer, networkName: Boolean) {
    val label = stringResource(if (networkName) R.string.cwt_ssid else R.string.cwt_password)
    var copied by remember(transfer, networkName) { mutableStateOf(false) }
    BasicComponent(title = label, summary = if (networkName) transfer.ssid else transfer.password)
    ArrowPreference(title = stringResource(when {
        copied -> R.string.cwt_copied
        networkName -> R.string.cwt_copy_ssid
        else -> R.string.cwt_copy_password
    }), onClick = { copied = transfer.copy(networkName, label) })
    LaunchedEffect(copied) { if (copied) { delay(1600); copied = false } }
}

@Composable
private fun WallpaperSendStep(transfer: CouiWallpaperTransfer?) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        CardListGroup {
            item { BasicComponent(title = stringResource(R.string.cwt_step_send)) }
            item { ArrowPreference(title = stringResource(R.string.cwt_send), enabled = transfer?.canSend == true,
                onClick = { transfer?.confirm = true }) }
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
internal fun WallpaperTransferConfirmation(transfer: CouiWallpaperTransfer?) {
    CouiOverlayDialog(show = transfer?.confirm == true, title = stringResource(R.string.cwt_send),
        summary = stringResource(R.string.cwt_send_confirm), onDismissRequest = { transfer?.confirm = false }) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cw_cancel)) { transfer?.confirm = false },
            positive = DialogButtonBarAction(stringResource(R.string.cw_confirm), enabled = transfer?.canSend == true) {
                transfer?.confirm = false
                transfer?.run("apply")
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
