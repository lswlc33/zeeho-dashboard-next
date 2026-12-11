package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppReply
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
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Link
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

internal data class DeviceFirmwareMetadata(
    val infoFailed: Boolean,
    val info: JsonObject?,
    val instrumentPackages: List<AndroidDeviceFirmwarePackage>,
    val contentFailed: Boolean,
    val officialPackages: List<AndroidDeviceFirmwarePackage>,
)

internal class DeviceFirmwareCheck(
    private val active: () -> Boolean,
    private val read: suspend (String, Map<String, String>) -> AppReply,
    private val notice: (String) -> Unit,
) {
    var busy by mutableStateOf(false)
        private set
    var metadata by mutableStateOf<DeviceFirmwareMetadata?>(null)
        private set

    suspend fun check() {
        if (busy || !active()) return
        busy = true; metadata = null
        var code: String? = null
        try {
            val replies = coroutineScope {
                suspend fun metadataRead(id: String) = try { read(id, emptyMap()) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    if ((failure as? AppFailure)?.code in setOf("STALE", "STALE_RESULT")) throw failure
                    null
                }
                val info = async { metadataRead("ota_info") }; val content = async { metadataRead("ota_content") }
                info.await() to content.await()
            }
            currentCoroutineContext().ensureActive()
            if (!active()) return
            val info = replies.first?.let { androidDevicePayload(it.data) }
            metadata = DeviceFirmwareMetadata(
                replies.first == null, info,
                replies.first?.let { androidDeviceFirmwarePackages(it.data, "fileInfo", "otaFileInfo", "fileInfoList") }.orEmpty(),
                replies.second == null,
                replies.second?.let { androidDeviceFirmwarePackages(it.data, "fileInfoList") }.orEmpty(),
            )
            val version = info?.text("softwareVersion", "currentVersion").orEmpty()
            code = when {
                replies.first == null -> "DEVICE_FIRMWARE_FAILED"
                version.isBlank() -> "DEVICE_FIRMWARE_UNKNOWN"
                else -> when ((read("ota_check_version", mapOf("targetVersion" to version)).data as? JsonPrimitive)?.booleanOrNull) {
                    true -> "DEVICE_FIRMWARE_AVAILABLE"
                    false -> "DEVICE_FIRMWARE_CURRENT"
                    else -> "DEVICE_FIRMWARE_UNKNOWN"
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            val failureCode = (failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED"
            if (failureCode !in setOf("STALE", "STALE_RESULT")) code = failureCode
        } finally { busy = false }
        // 短反馈不等待 Snackbar 消失；取消或身份过期的结果不得通知到后续页面。
        currentCoroutineContext().ensureActive()
        if (active()) code?.let(notice)
    }
}

@Composable
internal fun AndroidDeviceFirmwarePage(onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier, state: AppState? = null) {
    val feedback = rememberDevicePageFeedback()
    val handle = LocalAndroidDeviceCloud.current
    val model = androidDeviceMeterModel(state)
    val ae3 = model in setOf("AE3", "AE3PRO", "AE3I", "AE3IPRO")
    val catalogModel = when (model) {
        "AE3", "AE3PRO", "AE3I", "AE3IPRO" -> "ae3"
        "AE5", "AE5I", "AE5IPRO" -> "ae5"
        else -> null
    }
    val firmwareCheck = remember(handle, feedback) {
        DeviceFirmwareCheck({ handle?.active() == true }, { endpoint, params ->
            checkNotNull(handle).read(endpoint, params)
        }, feedback.notice)
    }
    val busy = firmwareCheck.busy
    val metadata = firmwareCheck.metadata
    fun check() {
        val page = handle ?: return
        if (busy || !page.active()) return
        page.scope.launch { firmwareCheck.check() }
    }
    val metadataLines = metadata?.let { value -> buildList {
        if (value.infoFailed) add(stringResource(Res.string.device_acceptance_fwc_info_failed))
        else if (value.info.isNullOrEmpty()) add(stringResource(Res.string.device_acceptance_fwc_info_missing))
        value.info?.let { info ->
            info.text("softwareVersion", "currentVersion").takeIf(String::isNotBlank)?.let { add(stringResource(Res.string.device_acceptance_fwc_cloud_version, it)) }
            info.text("otaVersion", "targetVersion").takeIf(String::isNotBlank)?.let { add(stringResource(Res.string.device_acceptance_fwc_target_version, it)) }
            info.text("upgradeStatus", "status").takeIf(String::isNotBlank)?.let { add(stringResource(Res.string.device_acceptance_fwc_upgrade_status, it)) }
        }
        value.instrumentPackages.forEach { add(stringResource(Res.string.device_acceptance_fwc_instrument_package, it.name, it.sizeBytes?.let { bytes -> " · $bytes B" }.orEmpty())) }
        if (value.contentFailed) add(stringResource(Res.string.device_acceptance_fwc_content_failed))
        else if (value.officialPackages.isEmpty()) add(stringResource(Res.string.device_acceptance_fwc_no_official_packages))
        value.officialPackages.forEach { add(stringResource(Res.string.device_acceptance_fwc_official_package, it.name, it.sizeBytes?.let { bytes -> " · $bytes B" }.orEmpty())) }
        if (value.officialPackages.isNotEmpty()) add(stringResource(Res.string.device_acceptance_fwc_package_scope))
    }.joinToString("\n") }.orEmpty()
    CouiPage(title = stringResource(Res.string.device_parity_firmware_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, actions = {
            catalogModel?.let { catalog -> IconButton(onClick = { feedback.host(DeviceHostAction.FirmwareCatalog, mapOf("model" to catalog)) }) {
                Icon(COUIIcons.Link, stringResource(Res.string.device_acceptance_fwc_catalog), Modifier.size(22.dp))
            } }
            if (!ae3 || androidDeviceOwnedMeter(state)) IconButton(onClick = { onOpen("ota_push") }) {
                Icon(CouiMaterialSymbols.Settings, stringResource(Res.string.device_parity_fwc_advanced), Modifier.size(22.dp))
            }
        }) {
        item("firmware_check_hint") {
            Text(stringResource(if (handle == null) Res.string.device_acceptance_fwc_no_vehicle else Res.string.device_acceptance_fwc_hint),
                Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
        if (metadataLines.isNotEmpty()) item("firmware_cloud_metadata") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(Res.string.device_acceptance_fwc_cloud_info), summary = metadataLines)
            }
        }
        item("firmware_check_action") {
            Button(onClick = ::check, enabled = handle != null && !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
                Text(stringResource(if (busy) Res.string.device_acceptance_fwc_checking else Res.string.device_parity_fwc_check))
            }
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
        // 2026-12-09 起固定「传完触发刷写」，不再有仅推包分支：确认框一律说明会刷写、不可逆。
        val title = if (action == DeviceHostAction.MeterPhoneOta) Res.string.device_parity_cmota_phone_ota else Res.string.device_parity_cmota_flash
        val summary = if (action == DeviceHostAction.MeterPhoneOta) Res.string.device_wiring_phone_confirm else Res.string.device_parity_cmota_confirm_flash
        review = AndroidDeviceMeterReview(title, DeviceHostCommand(action, mapOf("packageId" to meter.text("packageId"),
            "revision" to meter.text("revision"), "flash" to "true")), summary)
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
            val scanning = meter["scanning"] == JsonPrimitive(true)
            val linked = meter["connected"] == JsonPrimitive(true)
            val peers = (meter["peers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_link))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { feedback.host(DeviceHostAction.MeterScan, emptyMap()) }, enabled = owned && !busy && !connecting,
                            modifier = Modifier.weight(1f), minWidth = 0.dp, colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
                            Text(stringResource(if (scanning) Res.string.device_wiring_stop_scan else Res.string.device_parity_cmota_scan))
                        }
                        Button(onClick = { feedback.host(DeviceHostAction.MeterStop, emptyMap()) }, enabled = !busy && (connecting || linked || scanning),
                            modifier = Modifier.weight(1f), minWidth = 0.dp, materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cmota_stop_connect)) }
                    } }
                    peers.forEach { peer -> item {
                        val connectedThis = peer["connected"] == JsonPrimitive(true)
                        val connectingThis = peer["connecting"] == JsonPrimitive(true)
                        BasicComponent(title = peer.text("name").ifBlank { peer.text("id") },
                            summary = peer.text("id") + " · " + stringResource(when {
                                connectedThis -> Res.string.device_acceptance_cmota_peer_connected
                                connectingThis -> Res.string.device_acceptance_cmota_peer_connecting
                                peer["preferred"] == JsonPrimitive(true) -> Res.string.device_acceptance_cmota_peer_car
                                else -> Res.string.device_acceptance_cmota_peer_avail
                            }), endActions = {
                                Button(onClick = {
                                    if (connectedThis || connectingThis) feedback.host(DeviceHostAction.MeterStop, emptyMap())
                                    else feedback.host(DeviceHostAction.MeterConnect, mapOf("id" to peer.text("id")))
                                }, enabled = owned && !busy, minWidth = 0.dp, materialBackdrop = false,
                                    colors = if (connectedThis || connectingThis) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColorsPrimary()) {
                                    Text(stringResource(when {
                                        connectedThis -> Res.string.device_acceptance_disconnect
                                        connectingThis -> Res.string.device_parity_cmota_stop_connect
                                        peer["selected"] == JsonPrimitive(true) -> Res.string.device_acceptance_cmota_peer_connect
                                        else -> Res.string.device_acceptance_cmota_peer_pick
                                    }))
                                }
                            })
                    } }
                    item { BasicComponent(summary = if (peers.isNotEmpty()) stringResource(Res.string.device_acceptance_cmota_peer_found, peers.size) else stringResource(when {
                        connecting -> Res.string.device_acceptance_cmota_peer_connecting
                        scanning -> Res.string.device_acceptance_cmota_peer_scanning
                        else -> Res.string.device_parity_cmota_peer_none
                    })) }
                }
            }
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_carinfo))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_device), summary = if (linked) meter.text("peerName").ifBlank { "—" } else "—") }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_owner_addr), summary = if (linked) meter.text("groupOwner").ifBlank { "—" } else "—") }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cmota_role), summary = if (linked) stringResource(Res.string.device_acceptance_cmota_role_client) else "—") }
                    item { BasicComponent(summary = stringResource(if (linked) Res.string.device_acceptance_cmota_link_ok else Res.string.device_parity_cmota_link_none)) }
                }
            }
        }
        if (owned && (ae3 || model == "AE5I")) item("meter_controls") { AndroidDeviceMeterControls(onReview = { review = it }, feedback = feedback, audioOnly = ae3) }
        if (!ae3) item("flash") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_flash))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    val percent = (meter["progress"] as? JsonPrimitive)?.intOrNull?.coerceIn(0, 100) ?: 0
                    Text(when {
                        busy -> when (meter.text("phase")) {
                            "verify" -> stringResource(Res.string.device_acceptance_cmota_phase_verify)
                            "port_wait" -> stringResource(Res.string.device_acceptance_cmota_phase_port_wait)
                            "data" -> stringResource(Res.string.device_acceptance_cmota_phase_data, "$percent%")
                            "wait" -> stringResource(Res.string.device_acceptance_cmota_phase_wait)
                            else -> stringResource(Res.string.device_acceptance_cmota_phase_connect)
                        }
                        meter.text("result") == "outcome_unknown" -> stringResource(Res.string.device_wiring_transfer_unknown)
                        meter.text("error").isNotBlank() -> stringResource(deviceNotice(meter.text("error")))
                        meter.text("result") == "transferred" -> stringResource(Res.string.device_wiring_transfer_complete)
                        else -> stringResource(Res.string.device_parity_cmota_ready)
                    })
                    if (busy) Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(size = 24.dp)
                        if (meter.text("phase") == "data") Text("$percent%", style = COUITheme.textStyles.bodyS)
                    }
                    if (meter.text("installedVersion").isNotBlank()) BasicComponent(title = stringResource(Res.string.device_wiring_software), summary = meter.text("installedVersion"))
                    if (meter.text("targetVersion").isNotBlank()) BasicComponent(title = stringResource(Res.string.device_wiring_target), summary = meter.text("targetVersion"))
                    Button(onClick = { offer(DeviceHostAction.MeterFlash) }, enabled = owned && !busy && !connecting && meter["packageReady"] == JsonPrimitive(true), modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cmota_flash)) }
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
