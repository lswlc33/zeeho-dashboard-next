package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppFailure
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.data.text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidDeviceFirmwarePage(onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val handle = LocalAndroidDeviceCloud.current
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("idle") }
    var info by remember { mutableStateOf<JsonObject?>(null) }
    var packages by remember { mutableStateOf<List<AndroidDeviceFirmwarePackage>?>(null) }
    var partial by remember { mutableStateOf(false) }
    fun check() {
        val page = handle ?: return
        if (busy || !page.active()) return
        busy = true; result = "checking"; info = null; packages = null; partial = false
        page.scope.launch {
            try {
                val replies = coroutineScope {
                    suspend fun read(id: String) = try { page.read(id) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                    val metadata = async { read("ota_info") }; val content = async { read("ota_content") }
                    metadata.await() to content.await()
                }
                if (!page.active()) return@launch
                val metadata = replies.first?.let { androidDevicePayload(it.data) }
                info = metadata
                packages = replies.second?.let { androidDeviceFirmwarePackages(it.data) }
                partial = replies.first == null || replies.second == null
                val version = metadata?.text("softwareVersion", "currentVersion").orEmpty()
                result = when {
                    replies.first == null -> "failed"
                    version.isBlank() -> "unknown"
                    else -> when ((page.read("ota_check_version", mapOf("targetVersion" to version)).data as? JsonPrimitive)?.booleanOrNull) {
                        true -> "available"
                        false -> "current"
                        else -> "unknown"
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (page.active()) { result = "failed"; feedback.notice((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED") } }
            finally { if (page.active()) busy = false }
        }
    }
    CouiPage(title = stringResource(Res.string.device_parity_firmware_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, actions = {
            IconButton(onClick = { onOpen("ota_push") }) {
                Icon(CouiMaterialSymbols.Settings, stringResource(Res.string.device_parity_fwc_advanced), Modifier.size(22.dp))
            }
        }) {
        item("firmware_check_result") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_fwc_check), summary = stringResource(when (result) {
                        "checking" -> Res.string.device_wiring_loading
                        "available" -> Res.string.device_wiring_check_available
                        "current" -> Res.string.device_wiring_check_current
                        "unknown" -> Res.string.device_wiring_check_unknown
                        "failed" -> Res.string.device_wiring_failed
                        else -> Res.string.device_wiring_check_idle
                    })) }
                    if (partial) item { BasicComponent(summary = stringResource(Res.string.device_wiring_partial)) }
                    info?.let { metadata ->
                        item { BasicComponent(title = stringResource(Res.string.device_wiring_software), summary = metadata.text("softwareVersion", "currentVersion").ifBlank { "—" }) }
                        item { BasicComponent(title = stringResource(Res.string.device_wiring_target), summary = metadata.text("otaVersion", "targetVersion").ifBlank { "—" }) }
                        item { BasicComponent(title = stringResource(Res.string.device_wiring_upgrade_status), summary = metadata.text("upgradeStatus", "status").ifBlank { "—" }) }
                    }
                }
            }
        }
        packages?.let { list -> item("packages") {
            PreferenceCategory(title = stringResource(Res.string.device_wiring_packages))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    if (list.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.device_wiring_no_packages)) }
                    list.forEach { pack -> item { BasicComponent(title = pack.name, summary = pack.sizeBytes?.let { it.toString() + " B" }) } }
                }
            }
        } }
        item("firmware_check_action") {
            Button(onClick = ::check, enabled = handle != null && !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_fwc_check)) }
        }
    }
}

@Composable
internal fun AndroidDeviceOtaPushPage(onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier, state: AppState? = null) {
    val model = androidDeviceMeterModel(state)
    val owned = androidDeviceOwnedMeter(state)
    val ae3 = model in setOf("AE3", "AE3PRO", "AE3I", "AE3IPRO")
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    val meter = host.meter
    val busy = meter["busy"] == JsonPrimitive(true)
    val connecting = meter["connecting"] == JsonPrimitive(true)
    var review by remember { mutableStateOf<AndroidDeviceMeterReview?>(null) }
    var leave by remember { mutableStateOf(false) }
    LaunchedEffect(meter.text("revision"), host.foreground) { if (review?.command?.params?.get("revision") != meter.text("revision") || !host.foreground) review = null }
    fun back() { if (busy) leave = true else onBack() }
    fun offer(action: DeviceHostAction) {
        val title = if (action == DeviceHostAction.MeterPhoneOta) Res.string.device_parity_cmota_phone_ota else if (host.pushOnly) Res.string.device_wiring_push else Res.string.device_parity_cmota_flash
        val summary = if (action == DeviceHostAction.MeterPhoneOta) Res.string.device_wiring_phone_confirm else if (host.pushOnly) Res.string.device_wiring_push_confirm else Res.string.device_parity_cmota_confirm_flash
        review = AndroidDeviceMeterReview(title, DeviceHostCommand(action, mapOf("packageId" to meter.text("packageId"),
            "revision" to meter.text("revision"), "flash" to (!host.pushOnly).toString())), summary)
    }
    CouiPage(title = stringResource(if (ae3) Res.string.device_parity_cmota_ae3_title else Res.string.device_parity_cmota_title),
        onBack = ::back, modifier = modifier, snackbarHostState = feedback.snackbar,
        overlays = {
            AndroidDeviceMeterReviewDialog(review, feedback) { review = null }
            CouiOverlayDialog(show = leave, title = stringResource(Res.string.device_wiring_leave), summary = stringResource(Res.string.device_wiring_leave_body), onDismissRequest = { leave = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_keep)) { leave = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), recommended = true) { leave = false; onBack() })
            }
        }, actions = {
            IconButton(onClick = { onOpen("ota_settings") }, enabled = !busy) { Icon(CouiMaterialSymbols.Settings, stringResource(Res.string.device_parity_cmota_settings), Modifier.size(22.dp)) }
        }) {
        item("warn") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(Res.string.device_parity_cmota_warn_title), summary = stringResource(if (ae3) Res.string.device_parity_cmota_ae3_hint else Res.string.device_parity_cmota_warn_lines))
            }
        }
        item("package") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_pack))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = meter.text("packageName").ifBlank { "—" }, summary = meter.text("packageBytes").takeIf(String::isNotBlank)?.plus(" B")) }
                    if (meter.containsKey("packageReady")) item { BasicComponent(summary = stringResource(if (meter["packageReady"] == JsonPrimitive(true)) Res.string.device_wiring_package_ready else Res.string.device_wiring_package_failed)) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_pick), enabled = owned && !busy,
                        onClick = { feedback.host(DeviceHostAction.MeterPickPackage, emptyMap()) }) }
                }
            }
        }
        if (!ae3) item("connection") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_link))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(if (meter["scanning"] == JsonPrimitive(true)) Res.string.device_wiring_stop_scan else Res.string.device_parity_cmota_scan), enabled = owned && !busy && !connecting,
                        onClick = { feedback.host(DeviceHostAction.MeterScan, emptyMap()) }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_stop_connect), enabled = !busy,
                        onClick = { feedback.host(DeviceHostAction.MeterStop, emptyMap()) }) }
                    val peers = (meter["peers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    if (peers.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.device_parity_cmota_peer_none)) }
                    peers.forEach { peer -> item { BasicComponent(title = peer.text("name").ifBlank { peer.text("id") }, summary = peer.text("id"), enabled = !busy && !connecting,
                        onClick = { feedback.host(DeviceHostAction.MeterConnect, mapOf("id" to peer.text("id"))) }) } }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_device), summary = meter.text("peerName").ifBlank { "—" }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_owner_addr), summary = meter.text("groupOwner").ifBlank { "—" }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_role), summary = stringResource(if (meter["connected"] == JsonPrimitive(true)) Res.string.device_wiring_client else Res.string.device_parity_cmota_link_none)) }
                }
            }
        }
        if (owned && (ae3 || model == "AE5I")) item("meter_controls") { AndroidDeviceMeterControls(onReview = { review = it }, feedback = feedback, audioOnly = ae3) }
        if (!ae3) item("flash") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_flash))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    val percent = (meter["progress"] as? JsonPrimitive)?.intOrNull?.coerceIn(0, 100) ?: 0
                    Text(stringResource(when {
                        meter.text("result") == "outcome_unknown" -> Res.string.device_wiring_transfer_unknown
                        meter.text("error").isNotBlank() -> deviceNotice(meter.text("error"))
                        meter.text("result") == "transferred" -> Res.string.device_wiring_transfer_complete
                        busy -> Res.string.device_wiring_busy
                        else -> Res.string.device_parity_cmota_ready
                    }))
                    LinearProgressIndicator(progress = percent / 100f, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
                    Text("$percent%", style = COUITheme.textStyles.bodyS)
                    if (meter.text("installedVersion").isNotBlank()) BasicComponent(title = stringResource(Res.string.device_wiring_software), summary = meter.text("installedVersion"))
                    if (meter.text("targetVersion").isNotBlank()) BasicComponent(title = stringResource(Res.string.device_wiring_target), summary = meter.text("targetVersion"))
                    Button(onClick = { offer(DeviceHostAction.MeterFlash) }, enabled = owned && !busy && !connecting && meter["packageReady"] == JsonPrimitive(true), modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(if (host.pushOnly) Res.string.device_wiring_push else Res.string.device_parity_cmota_flash)) }
                    if (model == "AE5I") Button(onClick = { offer(DeviceHostAction.MeterPhoneOta) }, enabled = owned && !busy && !connecting && meter["packageReady"] == JsonPrimitive(true), modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cmota_phone_ota)) }
                }
            }
        }
        item("log") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_log))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    BasicComponent(title = stringResource(Res.string.device_parity_cmota_copy), onClick = { feedback.host(DeviceHostAction.MeterCopyLog, emptyMap()) })
                    Text((meter["log"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n").ifBlank { "—" },
                        Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()), style = COUITheme.textStyles.bodyS)
                    if (meter.text("error").isNotBlank()) Text(stringResource(deviceNotice(meter.text("error"))))
                }
            }
        }
    }
}

@Composable
internal fun AndroidDeviceOtaSettingsPage(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    var disableAsk by remember { mutableStateOf(false) }
    CouiPage(title = stringResource(Res.string.device_parity_cmota_settings), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = disableAsk, title = stringResource(Res.string.device_parity_cmota_push_only), summary = stringResource(Res.string.device_parity_cmota_push_only_hint), onDismissRequest = { disableAsk = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { disableAsk = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), recommended = true) {
                        disableAsk = false; feedback.host(DeviceHostAction.MeterPushOnly, mapOf("enabled" to "false"))
                    })
            }
        }) {
        item("switches") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_settings))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { SwitchPreference(title = stringResource(Res.string.device_parity_cmota_push_only),
                    summary = stringResource(Res.string.device_parity_cmota_push_only_hint), checked = host.pushOnly,
                    onCheckedChange = { if (it) feedback.host(DeviceHostAction.MeterPushOnly, mapOf("enabled" to "true")) else disableAsk = true }) } }
            }
        }
    }
}