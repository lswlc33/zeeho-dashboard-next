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
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Link
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

private data class DeviceFirmwareMetadata(
    val infoFailed: Boolean,
    val info: JsonObject?,
    val instrumentPackages: List<AndroidDeviceFirmwarePackage>,
    val contentFailed: Boolean,
    val officialPackages: List<AndroidDeviceFirmwarePackage>,
)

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
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("idle") }
    var metadata by remember { mutableStateOf<DeviceFirmwareMetadata?>(null) }
    fun check() {
        val page = handle ?: return
        if (busy || !page.active()) return
        busy = true; result = "checking"; metadata = null
        page.scope.launch {
            try {
                val replies = coroutineScope {
                    suspend fun read(id: String) = try { page.read(id) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                    val info = async { read("ota_info") }; val content = async { read("ota_content") }
                    info.await() to content.await()
                }
                if (!page.active()) return@launch
                val info = replies.first?.let { androidDevicePayload(it.data) }
                metadata = DeviceFirmwareMetadata(
                    replies.first == null, info,
                    replies.first?.let { androidDeviceFirmwarePackages(it.data, "fileInfo", "otaFileInfo", "fileInfoList") }.orEmpty(),
                    replies.second == null,
                    replies.second?.let { androidDeviceFirmwarePackages(it.data, "fileInfoList") }.orEmpty(),
                )
                val version = info?.text("softwareVersion", "currentVersion").orEmpty()
                val checked = when {
                    replies.first == null -> "failed"
                    version.isBlank() -> "unknown"
                    else -> when ((page.read("ota_check_version", mapOf("targetVersion" to version)).data as? JsonPrimitive)?.booleanOrNull) {
                        true -> "available"
                        false -> "current"
                        else -> "unknown"
                    }
                }
                if (page.active()) result = checked
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (page.active()) { result = "failed"; feedback.notice((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED") } }
            finally { if (page.active()) busy = false }
        }
    }
    val message = when {
        handle == null -> Res.string.device_acceptance_fwc_no_vehicle
        result == "checking" -> Res.string.device_acceptance_fwc_checking
        result == "available" -> Res.string.device_acceptance_fwc_available
        result == "current" -> Res.string.device_acceptance_fwc_current
        result == "unknown" -> Res.string.device_acceptance_fwc_unknown
        result == "failed" -> Res.string.device_acceptance_fwc_failed
        else -> Res.string.device_acceptance_fwc_hint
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
        item("firmware_check_result") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(Res.string.device_parity_fwc_check), summary = stringResource(message))
            }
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