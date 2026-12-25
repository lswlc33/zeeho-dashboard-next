package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private data class CarPlayTarget(val id: String, val label: String, val width: Int, val height: Int)

private val carPlayTargets = listOf(
    CarPlayTarget("ZEEHO", "ZEEHO · 1024×480", 1024, 480),
    CarPlayTarget("ZEEHO_AE5I", "ZEEHO_AE5I · 1024×600", 1024, 600),
    CarPlayTarget("ZEEHO_AE4I", "ZEEHO_AE4I · 2048×968", 2048, 968),
    CarPlayTarget("ZEEHO_AE6", "ZEEHO_AE6 · 2048×968", 2048, 968),
    CarPlayTarget("ZEEHO_AE3", "ZEEHO_AE3 · 1600×770", 1600, 770),
    CarPlayTarget("ZEEHO_SEPLUS", "ZEEHO_SEPLUS · 800×480", 800, 480),
    CarPlayTarget("ZEEHO_AE2", "ZEEHO_AE2 · 1024×480", 1024, 480),
)


private data class CarPlayWifiProfile(val ssid: String, val password: String, val channel: String)

private fun carPlayVehicleWifi(state: AppState): CarPlayWifiProfile {
    val home = androidMediaVehicleHome(state)
    val raw = home.text("wifiAddress")
    val params = raw.substringAfter('?', raw).split('&', ';', '\n').mapNotNull { part ->
        val at = part.indexOf('=')
        if (at <= 0) null else decodeCarPlayWifiValue(part.substring(0, at)).lowercase() to decodeCarPlayWifiValue(part.substring(at + 1))
    }.toMap()
    val ssid = home.text("wifiSsid", "ssid").ifBlank { params["ssid"] ?: params["name"] ?: params["wifissid"].orEmpty() }
    val password = home.text("wifiPassword", "password", "wifiPwd").ifBlank { params["pwd"] ?: params["password"] ?: params["pass"] ?: params["psk"].orEmpty() }
    val channel = home.text("wifiChannel", "wifiChannelNum").ifBlank {
        (params["wifi_channel"] ?: params["wifichannel"] ?: params["channel"])?.toIntOrNull()?.takeIf { it in 1..196 }?.toString() ?: "36"
    }
    return CarPlayWifiProfile(ssid, password, channel)
}

private fun decodeCarPlayWifiValue(value: String): String {
    if ('%' !in value && '+' !in value) return value
    val bytes = mutableListOf<Byte>()
    var index = 0
    while (index < value.length) {
        if (value[index] == '+' ) {
            bytes += ' '.code.toByte()
            index++
        } else if (value[index] == '%' && index + 2 < value.length &&
            value[index + 1].digitToIntOrNull(16) != null && value[index + 2].digitToIntOrNull(16) != null) {
            bytes += ((value[index + 1].digitToInt(16) shl 4) or value[index + 2].digitToInt(16)).toByte()
            index += 3
        } else {
            bytes += value[index].toString().encodeToByteArray().toList()
            index++
        }
    }
    return bytes.toByteArray().decodeToString()
}

@Composable
internal fun CarPlayEntryPage(
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSettings: () -> Unit = {},
    settings: Boolean = false,
) {
    val bridge = LocalIosCarPlayBridge.current
    val mediaHost = LocalMediaHostPort.current
    val mediaIdentity = state.historyIdentity()
    val projectionScope = rememberCoroutineScope()
    val carPlayState by bridge.state.collectAsState()
    val colors = COUITheme.colorScheme
    val vehicle = state.vehicle
    val savedSettings by bridge.projectionSettingsState.collectAsState()
    var fps by remember(bridge, savedSettings["fps"]) { mutableIntStateOf(savedSettings["fps"]?.toIntOrNull()?.takeIf { it == 30 || it == 60 } ?: 60) }
    var highQuality by remember(bridge, savedSettings["quality"]) { mutableStateOf(savedSettings["quality"] != "standard") }
    var targetId by remember(bridge, savedSettings["model"]) { mutableStateOf(savedSettings["model"]?.takeIf { id -> carPlayTargets.any { it.id == id } } ?: "ZEEHO") }
    val wifiMode = savedSettings["wifiMode"]?.takeIf { it == "custom" } ?: "vehicle"
    val vehicleWifi = remember(state.vehicle?.vin, state.responses["vehicle_home"]) { carPlayVehicleWifi(state) }
    val customWifiSsid = savedSettings["customSsid"] ?: savedSettings["ssid"].orEmpty()
    val wifiSsid = if (wifiMode == "vehicle") vehicleWifi.ssid else customWifiSsid
    val passwordRevision = savedSettings["passwordRevision"]
    var customWifiPassword by remember(bridge, wifiSsid, passwordRevision) { mutableStateOf(bridge.wifiPassword(wifiSsid)) }
    var customWifiChannel by remember(bridge, savedSettings["customChannel"], savedSettings["channel"]) {
        mutableStateOf(savedSettings["customChannel"] ?: savedSettings["channel"]?.takeIf { it.isNotBlank() } ?: "36")
    }
    val wifiPassword = if (wifiMode == "vehicle") vehicleWifi.password else customWifiPassword
    val wifiChannel = if (wifiMode == "vehicle") vehicleWifi.channel else customWifiChannel
    val target = carPlayTargets.firstOrNull { it.id == targetId } ?: carPlayTargets.first()
    val canConfigure = carPlayState.phase in setOf(IosCarPlayPhase.Idle, IosCarPlayPhase.Failed)
    val channelNumber = wifiChannel.toIntOrNull()
    val wifiSsidValid = wifiSsid.encodeToByteArray().size in 1..32 && '\u0000' !in wifiSsid
    val wifiPasswordValid = wifiPassword.isEmpty() || (wifiPassword.encodeToByteArray().size in 8..63 && '\u0000' !in wifiPassword)
    val wifiChannelValid = channelNumber != null && channelNumber in 1..196
    fun saveSettings(changes: Map<String, String> = emptyMap()) {
        bridge.saveProjectionSettings(mapOf(
            "fps" to fps.toString(),
            "quality" to if (highQuality) "high" else "standard",
            "model" to targetId,
            "wifiMode" to wifiMode,
            "customSsid" to customWifiSsid,
            "customChannel" to customWifiChannel,
        ) + changes)
    }
    val wifiProblem = when {
        wifiMode == "vehicle" && !wifiSsidValid -> stringResource(Res.string.carplay_vehicle_wifi_unavailable)
        !wifiSsidValid -> stringResource(Res.string.carplay_wifi_name_invalid)
        !wifiPasswordValid -> stringResource(Res.string.carplay_wifi_password_invalid)
        !wifiChannelValid -> stringResource(Res.string.carplay_wifi_channel_invalid)
        else -> null
    }

    if (settings) {
        CouiPage(title = stringResource(Res.string.carplay_settings), onBack = onBack, modifier = modifier) {
            item("settings") {
                RowsCard {
                    item { CouiOverlayLifetime {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.carplay_fps),
                            items = listOf("30 FPS", "60 FPS"),
                            selectedIndex = if (fps == 60) 1 else 0,
                            enabled = canConfigure,
                            onSelectedIndexChange = { fps = if (it == 0) 30 else 60; saveSettings() },
                        )
                    } }
                    item { CouiOverlayLifetime {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.carplay_quality),
                            items = listOf(stringResource(Res.string.carplay_quality_high), stringResource(Res.string.carplay_quality_standard)),
                            selectedIndex = if (highQuality) 0 else 1,
                            enabled = canConfigure,
                            onSelectedIndexChange = { highQuality = it == 0; saveSettings() },
                        )
                    } }
                }
            }

            item("wifi") {
                PreferenceCategory(title = stringResource(Res.string.carplay_wifi))
                SegmentButton(
                    items = listOf(stringResource(Res.string.carplay_wifi_vehicle), stringResource(Res.string.carplay_wifi_custom)),
                    selectedIndex = if (wifiMode == "custom") 1 else 0,
                    onSelectedIndexChange = { if (canConfigure) saveSettings(mapOf("wifiMode" to if (it == 0) "vehicle" else "custom")) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
                if (wifiMode == "vehicle") {
                    RowsCard {
                        item {
                            BasicComponent(
                                title = stringResource(Res.string.carplay_wifi_vehicle),
                                summary = if (vehicleWifi.ssid.isBlank()) stringResource(Res.string.carplay_vehicle_wifi_unavailable) else vehicleWifi.ssid,
                                enabled = canConfigure,
                            )
                        }
                    }
                } else {
                    RowsCard {
                        item {
                            InputPreference(
                                value = customWifiSsid,
                                onValueChange = { raw -> saveSettings(mapOf("customSsid" to raw.take(32))) },
                                title = stringResource(Res.string.carplay_wifi_name),
                                hint = stringResource(Res.string.carplay_wifi_name_hint),
                                enabled = canConfigure,
                                maxCount = 32,
                            )
                        }
                        item {
                            InputPreference(
                                value = customWifiPassword,
                                onValueChange = { raw ->
                                    customWifiPassword = raw.take(63)
                                    if (wifiSsid.encodeToByteArray().size in 1..32) bridge.saveWifiPassword(wifiSsid, customWifiPassword)
                                },
                                title = stringResource(Res.string.carplay_wifi_password),
                                hint = stringResource(Res.string.carplay_wifi_password_hint),
                                enabled = canConfigure,
                                maxCount = 63,
                            )
                        }
                        item {
                            InputPreference(
                                value = customWifiChannel,
                                onValueChange = { raw ->
                                    customWifiChannel = raw.filter { it in '0'..'9' }.take(3)
                                    saveSettings(mapOf("customChannel" to customWifiChannel))
                                },
                                title = stringResource(Res.string.carplay_wifi_channel),
                                hint = stringResource(Res.string.carplay_wifi_channel_hint),
                                enabled = canConfigure,
                                maxCount = 3,
                            )
                        }
                    }
                }
            }
        }
        return
    }

    fun options() = mapOf(
        "fps" to fps.toString(),
        "width" to (if (highQuality) target.width else minOf(target.width, 1024)).toString(),
        "height" to (if (highQuality) target.height else maxOf(1, target.height * minOf(target.width, 1024) / target.width)).toString(),
        "model" to target.id,
        "dark" to colors.isDark.toString(),
        "page" to "background", "surface" to "card", "inset" to "background",
        "text" to "labelPrimary", "muted" to "labelSecondary", "primary" to "primary",
        "vehicleVin" to (vehicle?.vin ?: ""), "vehicleModel" to (vehicle?.name ?: ""),
        "ssid" to wifiSsid, "password" to wifiPassword, "channel" to wifiChannel,
    )
    fun startProjection() {
        val identity = mediaIdentity ?: return
        val projectionOptions = JsonObject(options().mapValues { (_, value) -> JsonPrimitive(value) })
        projectionScope.launch {
            mediaHost.unifiedProjection(identity, UnifiedProjectionTarget.CarLife, "start", projectionOptions)
        }
    }
    fun stopProjection() {
        val identity = mediaIdentity ?: return
        projectionScope.launch {
            mediaHost.unifiedProjection(identity, UnifiedProjectionTarget.CarLife, "stop")
        }
    }
    val phaseText = when (carPlayState.phase) {
        IosCarPlayPhase.Idle -> stringResource(Res.string.carplay_state_idle)
        IosCarPlayPhase.Starting -> stringResource(Res.string.carplay_state_starting)
        IosCarPlayPhase.Connected -> stringResource(Res.string.carplay_state_connected)
        IosCarPlayPhase.Streaming -> stringResource(Res.string.carplay_state_streaming)
        IosCarPlayPhase.Stopping -> stringResource(Res.string.carplay_state_stopping)
        IosCarPlayPhase.Failed -> stringResource(Res.string.carplay_state_failed)
    }
    val activePhases = setOf(IosCarPlayPhase.Starting, IosCarPlayPhase.Connected, IosCarPlayPhase.Streaming)
    val canStart = bridge.available && carPlayState.phase in setOf(IosCarPlayPhase.Idle, IosCarPlayPhase.Failed) && wifiProblem == null
    val canStop = bridge.available && carPlayState.phase in activePhases
    val connected = carPlayState.phase in setOf(IosCarPlayPhase.Connected, IosCarPlayPhase.Streaming)
    val previewing = carPlayState.phase in activePhases || carPlayState.phase == IosCarPlayPhase.Stopping
    VehicleLinkShell(
        title = stringResource(Res.string.carplay_title), onBack = onBack, modifier = modifier,
        actions = {
            IconButton(onClick = onOpenSettings) {
                Icon(COUIIcons.Settings, stringResource(Res.string.carplay_settings))
            }
        },
        startup = {
            item("startup") {
                PreferenceCategory(title = stringResource(Res.string.vehicle_link_start_category))
                RowsCard {
                    item {
                        ArrowPreference(
                            title = stringResource(if (canStop) Res.string.carplay_stop else Res.string.carplay_try_start),
                            enabled = if (canStop) canStop else canStart,
                            onClick = { if (canStop) stopProjection() else startProjection() },
                        )
                    }
                    item { BasicComponent(title = stringResource(Res.string.vehicle_link_preview_window), summary = phaseText) }
                }
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Box(
                        modifier = Modifier.padding(12.dp).fillMaxWidth().aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(COUITheme.colorScheme.backgroundWithCard),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (previewing) {
                            bridge.Preview(Modifier.fillMaxSize())
                            if (!carPlayState.previewReady) {
                                Text(
                                    text = if (carPlayState.phase == IosCarPlayPhase.Streaming) stringResource(Res.string.carplay_preview_waiting) else phaseText,
                                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp),
                                    color = COUITheme.colorScheme.labelSecondary,
                                    style = COUITheme.textStyles.bodyS,
                                )
                            }
                        } else {
                            Text(
                                text = when {
                                    wifiProblem != null -> wifiProblem
                                    carPlayState.phase == IosCarPlayPhase.Failed -> when (carPlayState.message) {
                                        "MFi accessory identity is unavailable" -> stringResource(Res.string.carplay_identity_required)
                                        "Wi-Fi IPv4 address unavailable" -> stringResource(Res.string.carplay_wifi_unavailable)
                                        else -> carPlayState.message.ifBlank { phaseText }
                                    }
                                    else -> stringResource(Res.string.vehicle_link_preview_empty)
                                },
                                modifier = Modifier.padding(16.dp),
                                color = COUITheme.colorScheme.labelTertiary,
                                style = COUITheme.textStyles.bodyS,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        },
        projection = {
            item("projection") {
                PreferenceCategory(title = stringResource(Res.string.vehicle_link_projection_category))
                RowsCard {
                    item {
                        CouiOverlayLifetime {
                            OverlayDropdownPreference(
                                title = stringResource(Res.string.media_cl_target_model),
                                summary = stringResource(Res.string.media_cl_target_model_summary),
                                items = carPlayTargets.map { it.label },
                                selectedIndex = carPlayTargets.indexOfFirst { it.id == targetId }.coerceAtLeast(0),
                                enabled = bridge.available && canConfigure,
                                onSelectedIndexChange = { targetId = carPlayTargets[it].id; saveSettings() },
                            )
                        }
                    }
                    item {
                        ArrowPreference(
                            title = stringResource(if (connected) Res.string.media_cl_disconnect else Res.string.media_cl_connect),
                            enabled = if (connected) canStop else canStart,
                            onClick = { if (connected) stopProjection() else startProjection() },
                        )
                    }
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.media_cl_send_output),
                            enabled = bridge.available && connected,
                            onClick = { bridge.action("keyframe") },
                        )
                    }
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.vehicle_link_dynamic_test),
                            enabled = bridge.available && connected,
                            onClick = { bridge.action("keyframe") },
                        )
                    }
                }
            }
        },
        logs = {
            item("logs") {
                PreferenceCategory(title = stringResource(Res.string.vehicle_link_logs_category))
                RowsCard {
                    if (carPlayState.logs.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.carplay_logs_empty)) }
                    else carPlayState.logs.takeLast(20).forEach { log -> item { BasicComponent(summary = log) } }
                }
            }
        },
    )
}
