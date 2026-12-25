package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource
internal enum class MediaCastStage(val label: org.jetbrains.compose.resources.StringResource) {
    Unavailable(Res.string.media_cmc_profile_unavailable),
    Disconnected(Res.string.media_meter_wifi_disconnected),
    Connecting(Res.string.media_cm_phase_provisioning),
    WifiReady(Res.string.media_cmc_wifi_verified),
    Starting(Res.string.media_cmc_cast_starting),
    Handshaking(Res.string.media_cm_phase_handshaking),
    Waiting(Res.string.media_cm_phase_ready),
    Casting(Res.string.media_cm_phase_casting),
    Adapting(Res.string.media_cm_phase_adapting),
    Stopping(Res.string.media_cm_phase_stopping),
    Failed(Res.string.media_cm_phase_failed);

    val canConnect get() = this == Disconnected || this == Failed
    val canStart get() = this == WifiReady
}

internal fun mediaCastStage(status: JsonObject): MediaCastStage {
    val phase = status.text("phase")
    if (status.text("sessionActive") == "true") return when (phase) {
        "handshaking" -> MediaCastStage.Handshaking
        "ready" -> MediaCastStage.Waiting
        "casting", "active" -> MediaCastStage.Casting
        "adapting" -> MediaCastStage.Adapting
        "stopping" -> MediaCastStage.Stopping
        else -> MediaCastStage.Starting
    }
    // A previous wifi-ready callback may outlive the route. Only the fresh target check enables start.
    return when {
        status.text("wifiVerified") == "true" -> MediaCastStage.WifiReady
        status.text("profileAvailable") != "true" -> MediaCastStage.Unavailable
        phase == "connecting" || phase == "provisioning" -> MediaCastStage.Connecting
        phase == "failed" -> MediaCastStage.Failed
        else -> MediaCastStage.Disconnected
    }
}

@Composable
internal fun AndroidMediaCastPage(
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier,
    onOpenSettings: () -> Unit = onBack,
) {
    val session = rememberAndroidMediaSession()
    val snapshot by session.host.snapshot.collectAsState()
    var manualMode by remember(session) { mutableStateOf(false) }
    var tier by remember { mutableIntStateOf(0) }
    val ws = usesWsFirmware(state)
    var displayMode by remember(state.selectedVin, ws) { mutableIntStateOf(0) }
    val displayModeId = if (ws && displayMode == 1) "fullscreen" else "original"
    val tierId = listOf("auto", "compatibility", "performance", "safe")[tier]
    val home = session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val available = state.vehicle != null && session.identity != null && MediaCapability.ScreenCast in session.host.capabilities
    val localTestAvailable = session.identity != null &&
        (MediaCapability.CarLife in session.host.capabilities || LocalAppHostCapabilities.current.carWithin)
    var localTestPage by remember(session) { mutableStateOf(false) }
    if (localTestPage) {
        AndroidMediaLocalScreenTestPage(state, session, modifier) { localTestPage = false }
        return
    }
    val stage = mediaCastStage(snapshot.cast)
    val active = snapshot.cast.text("sessionActive") == "true"
    val connectEnabled = available && stage.canConnect && !session.busy
    val startEnabled = available && stage.canStart && !session.busy
    LaunchedEffect(session) { if (state.vehicle != null) session.launch { read("vehicle_home") } }
    LaunchedEffect(session, home, available) {
        if (!available) return@LaunchedEffect
        val id = checkNotNull(session.identity)
        while (session.current()) {
            session.host.cast(id, "status", home)
            delay(1_000)
        }
    }
    fun projectionArgs() = buildJsonObject {
        home.forEach { (key, value) -> put(key, value) }
        put("tier", tierId)
        put("displayMode", displayModeId)
    }
    fun native(action: String) = session.launch {
        if (!available) return@launch
        if (!host.unifiedProjection(checkNotNull(identity), UnifiedProjectionTarget.Screen, action, projectionArgs())) feedback(when (action) {
            "connect" -> Res.string.media_cmc_wifi_auto_failed
            "check" -> Res.string.media_cmc_wifi_unverified
            else -> Res.string.media_host_failed
        })
    }
    fun projectNow() = session.launch("projection-now") {
        if (!available) return@launch
        val currentIdentity = identity ?: return@launch
        if (active) {
            if (!host.unifiedProjection(currentIdentity, UnifiedProjectionTarget.Screen, "stop", projectionArgs())) {
                feedback(Res.string.media_host_failed)
            }
            return@launch
        }
        if (stage != MediaCastStage.WifiReady) {
            val action = if (manualMode) "check" else "connect"
            if (!host.unifiedProjection(currentIdentity, UnifiedProjectionTarget.Screen, action, projectionArgs())) {
                feedback(if (manualMode) Res.string.media_cmc_wifi_unverified else Res.string.media_cmc_wifi_auto_failed)
                return@launch
            }
        }
        // `start` keeps Android's system MediaProjection confirmation as the explicit consent step.
        if (!host.unifiedProjection(currentIdentity, UnifiedProjectionTarget.Screen, "start", projectionArgs())) {
            feedback(Res.string.media_cm_cast_failed)
        }
    }
    CouiPage(title = stringResource(Res.string.media_cm_cast_title), modifier = modifier, onBack = onBack,
        wide = isWideWindow(),
        snackbarHostState = session.snackbar,
        overlays = { AndroidMediaSessionOverlays(session) },
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true) {
                FloatingEditToolbarItem(
                    onClick = onOpenSettings,
                    icon = COUIIcons.Settings,
                    label = stringResource(Res.string.vp_cast_settings),
                )
                FloatingEditToolbarItem(
                    onClick = ::projectNow,
                    icon = COUIIcons.ScreenMirroring,
                    label = stringResource(if (active) Res.string.media_cm_stop else Res.string.vp_project_now),
                    enabled = available && !session.busy && (active || stage.canStart),
                )
            }
        }) {
        item("cast_hero") {
            MediaHomeSurfaceCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp),
                cornerRadius = 24.dp,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            io.github.suqi8.coui.kmp.icon.COUIIcons.ScreenMirroring,
                            contentDescription = null,
                            modifier = Modifier.size(34.dp),
                            tint = COUITheme.colorScheme.primary,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(Res.string.media_cm_cast_title), style = COUITheme.textStyles.headlineS)
                            Text(
                                stringResource(when {
                                    state.vehicle == null -> Res.string.media_cmc_vehicle_required
                                    !available -> Res.string.media_host_native_unsupported
                                    else -> stage.label
                                }),
                                style = COUITheme.textStyles.bodyS,
                                color = if (stage == MediaCastStage.Failed) COUITheme.colorScheme.error else COUITheme.colorScheme.labelSecondary,
                            )
                        }
                    }
                    Text(
                        stringResource(if (active) Res.string.media_cm_status_notice else Res.string.media_cmc_start_hint),
                        style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                    if (stage == MediaCastStage.Connecting || stage == MediaCastStage.Starting || stage == MediaCastStage.Handshaking) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
        }
        item("local-test") {
            PreferenceCategory(title = stringResource(Res.string.media_cm_local_test_section))
            AndroidMediaCard {
                item {
                    BasicComponent(
                        title = stringResource(Res.string.media_cm_local_test_entry),
                        summary = stringResource(Res.string.media_cm_local_test_entry_summary),
                        enabled = localTestAvailable,
                        onClick = { localTestPage = true },
                    )
                }
            }
        }
        item("wifi") {
            PreferenceCategory(title = stringResource(Res.string.media_cmc_step_wifi))
            AndroidMediaCard {
                item {
                    BasicComponent(
                        title = stringResource(if (manualMode) Res.string.media_cmc_wifi_manual else Res.string.media_cmc_wifi_auto),
                        summary = stringResource(when {
                            stage.canStart -> Res.string.media_cmc_wifi_verified
                            stage == MediaCastStage.Failed -> Res.string.media_cmc_wifi_auto_failed
                            stage == MediaCastStage.Connecting -> Res.string.media_cm_phase_provisioning
                            else -> Res.string.media_cmc_wifi_unverified
                        }),
                    )
                }
            }
            if (!active && !stage.canStart) {
                SegmentButton(items = listOf(stringResource(Res.string.media_cmc_wifi_auto), stringResource(Res.string.media_cmc_wifi_manual)),
                    selectedIndex = if (manualMode) 1 else 0, onSelectedIndexChange = { if (!session.busy) manualMode = it == 1 },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
                if (!manualMode) {
                    AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_connect_now), { native("connect") },
                        enabled = connectEnabled, loading = stage == MediaCastStage.Connecting)
                } else {
                    AndroidMediaCard {
                        item { BasicComponent(title = stringResource(Res.string.media_cwt_ssid), summary = snapshot.cast.text("ssid").ifBlank { stringResource(Res.string.media_cmc_profile_unavailable) },
                            enabled = snapshot.cast.text("ssid").isNotBlank(), onClick = { session.launch { host.copyText(snapshot.cast.text("ssid")) } }) }
                        item { BasicComponent(title = stringResource(Res.string.media_cwt_password), summary = snapshot.cast.text("password").ifBlank { stringResource(Res.string.media_cmc_profile_unavailable) },
                            enabled = snapshot.cast.text("password").isNotBlank(), onClick = { session.launch { host.copyText(snapshot.cast.text("password")) } }) }
                    }
                    AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_settings), { native("wifi-settings") }, enabled = connectEnabled)
                    AndroidMediaAction(stringResource(Res.string.media_cwt_check), { native("check") }, enabled = connectEnabled)
                }
            }
        }
        item("start") {
            PreferenceCategory(title = stringResource(Res.string.media_cmc_step_cast))
            if (!active && session.host.usesSystemScreenCastPicker) {
                AndroidMediaNote(stringResource(Res.string.media_cm_start))
                session.host.ScreenCastPicker(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp))
            } else {
                AndroidMediaCard {
                    item {
                        CouiOverlayLifetime {
                            OverlayDropdownPreference(
                                title = stringResource(Res.string.media_cm_quality_auto),
                                items = listOf(stringResource(Res.string.media_cm_quality_auto), stringResource(Res.string.media_cm_quality_compatibility),
                                    stringResource(Res.string.media_cm_quality_performance), stringResource(Res.string.media_cm_quality_safe)),
                                selectedIndex = tier,
                                enabled = !session.busy && !active,
                                onSelectedIndexChange = { if (!session.busy) tier = it },
                            )
                        }
                    }
                    if (ws) item {
                        CouiOverlayLifetime {
                            OverlayDropdownPreference(
                                title = stringResource(Res.string.media_cm_display_original),
                                items = listOf(stringResource(Res.string.media_cm_display_original), stringResource(Res.string.media_cm_display_fullscreen)),
                                selectedIndex = displayMode,
                                enabled = !session.busy && !active,
                                onSelectedIndexChange = { if (!session.busy) displayMode = it },
                            )
                        }
                    }
                    if (active) item {
                        BasicComponent(title = stringResource(stage.label), summary = stringResource(Res.string.media_cm_status_notice))
                    } else item {
                        BasicComponent(
                            title = stringResource(if (startEnabled) Res.string.media_cmc_wifi_verified else Res.string.media_meter_wifi_required),
                            summary = stringResource(Res.string.media_cmc_start_hint),
                        )
                    }
                }
            }
        }
        item("diagnostics") {
            val logs = (snapshot.cast["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            AndroidMediaLogCard(title = stringResource(Res.string.media_cmc_log_title), lines = logs,
                emptyText = stringResource(Res.string.media_cmc_log_empty))
        }
    }
}

@Composable
private fun AndroidMediaLocalScreenTestPage(
    state: AppState,
    session: AndroidMediaSession,
    modifier: Modifier,
    onBack: () -> Unit,
) {
    val snapshot by session.host.snapshot.collectAsState()
    val status = snapshot.carLife
    val connected = status.text("connected") == "true"
    val connecting = status.text("connecting") == "true"
    val localScreenRunning = status.text("localScreenRunning") == "true"
    val sourceRunning = status.text("carLifeRunning") == "true"
    val outputRunning = status.text("outputRunning") == "true"
    val castRunning = snapshot.cast.text("sessionActive") == "true"
    val fullCarLife = session.identity != null && MediaCapability.CarLife in session.host.capabilities
    val available = fullCarLife || (session.identity != null && LocalAppHostCapabilities.current.carWithin)
    val models = (status["models"] as? JsonArray)?.mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        val id = row.text("id")
        val title = row.text("title")
        if (id.isNotBlank() && title.isNotBlank()) id to title else null
    }.orEmpty().ifEmpty {
        listOf(
            "ZEEHO" to "极核 6.2 寸（1024×480）",
            "ZEEHO_AE5I" to "极核 AE5i Pro 6.2 寸（1024×600）",
            "ZEEHO_AE4I" to "极核 AE4i Pro+ 6.2 寸（2048×968）",
            "ZEEHO_AE6" to "极核 AE6 系列 6.2 寸（2048×968）",
            "ZEEHO_AE3" to "极核 AE3 / AE3i 5 寸（1600×770）",
            "ZEEHO_SEPLUS" to "极核 SE+ 5/5.5 寸（800×480）",
            "ZEEHO_AE2" to "极核 AE2 Pro 5 寸（1024×480）",
        )
    }
    val currentModel = status.text("model").ifBlank { "ZEEHO" }
    val modelIndex = models.indexOfFirst { it.first == currentModel }.coerceAtLeast(0)
    val modelTitle = status.text("modelTitle").ifBlank { state.vehicle?.name ?: stringResource(Res.string.media_cs_vehicle) }
    fun native(action: String, args: JsonObject = mediaJson()) {
        session.launch {
            if (!available) {
                feedback(Res.string.media_host_native_unsupported)
                return@launch
            }
            check(host.carLife(checkNotNull(identity), action, args))
        }
    }
    LaunchedEffect(session, available) { if (available) native("status") }
    val captureSummary = when {
        localScreenRunning -> stringResource(Res.string.media_cm_local_test_active)
        castRunning || sourceRunning || outputRunning -> stringResource(Res.string.media_cm_local_test_blocked)
        connected -> stringResource(Res.string.media_cm_local_test_ready)
        else -> stringResource(Res.string.media_cm_local_test_waiting)
    }
    val canToggleCapture = available && !session.busy &&
        (localScreenRunning || connected && !castRunning && !sourceRunning && !outputRunning)
    CouiPage(
        title = stringResource(Res.string.media_cm_local_test_title),
        modifier = modifier,
        onBack = onBack,
        overlays = { AndroidMediaSessionOverlays(session) },
        snackbarHostState = session.snackbar,
    ) {
        item("instructions") {
            AndroidMediaNote(stringResource(Res.string.media_cm_local_test_target_hint))
        }
        item("target") {
            PreferenceCategory(title = stringResource(Res.string.media_cm_local_test_section))
            AndroidMediaCard {
                item {
                    CouiOverlayLifetime {
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.media_cl_target_model),
                            summary = modelTitle,
                            items = models.map { it.second },
                            selectedIndex = modelIndex,
                            enabled = available && !session.busy && !localScreenRunning && !outputRunning && !sourceRunning,
                            onSelectedIndexChange = { native("model", mediaJson("model" to models[it].first)) },
                        )
                    }
                }
                item {
                    BasicComponent(
                        title = stringResource(when {
                            connecting -> Res.string.media_cm_local_test_connecting
                            connected -> Res.string.media_cl_disconnect
                            else -> Res.string.media_cm_local_test_scan
                        }),
                        summary = status.text("connection").ifBlank { modelTitle },
                        enabled = available && !session.busy && !localScreenRunning && !outputRunning && !sourceRunning && !connecting,
                        onClick = { native(if (connected) "disconnect" else "scan") },
                    )
                }
                if (!connected && !connecting) androidMediaRows(status["peers"]).forEach { peer ->
                    item(key = "local-test-peer-" + peer.text("address")) {
                        BasicComponent(
                            title = peer.text("name"),
                            enabled = available && !session.busy && !localScreenRunning && !sourceRunning,
                            onClick = { native("connect", mediaJson("address" to peer.text("address"))) },
                        )
                    }
                }
            }
        }
        item("capture") {
            PreferenceCategory(title = stringResource(Res.string.media_cm_local_test_capture))
            AndroidMediaCard {
                item { BasicComponent(title = captureSummary, summary = status.text("output")) }
            }
            AndroidMediaAction(
                stringResource(if (localScreenRunning) Res.string.media_cm_local_test_stop else Res.string.media_cm_local_test_start),
                {
                    session.launch {
                        val action = if (localScreenRunning) "stop-local-screen" else "local-screen"
                        if (!host.carLife(checkNotNull(identity), action)) feedback(Res.string.media_cm_cast_failed)
                    }
                },
                enabled = canToggleCapture,
                loading = session.busy,
            )
        }
        item("logs") {
            val lines = (status["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            AndroidMediaLogCard(
                title = stringResource(Res.string.media_cl_logs_title),
                lines = lines,
                emptyText = stringResource(Res.string.media_cl_logs_empty),
                categoryTitle = stringResource(Res.string.vehicle_link_logs_category),
            )
        }
    }
}

@Composable
internal fun AndroidMediaCarLifePage(
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier,
    onOpenSettings: () -> Unit,
    settings: Boolean = false,
) {
    val session = rememberAndroidMediaSession()
    val snapshot by session.host.snapshot.collectAsState()
    val status = snapshot.carLife
    val connected = status.text("connected") == "true"
    val connecting = status.text("connecting") == "true"
    val sourceRunning = status.text("carLifeRunning") == "true"
    val localScreenRunning = status.text("localScreenRunning") == "true"
    val outputRunning = status.text("outputRunning") == "true"
    val fullCarLife = session.identity != null && MediaCapability.CarLife in session.host.capabilities
    val available = fullCarLife || (session.identity != null && LocalAppHostCapabilities.current.carWithin)
    val width = status.text("outputWidth").toIntOrNull() ?: 0
    val height = status.text("outputHeight").toIntOrNull() ?: 0
    val savedArea = MediaCarLifeArea.from(status)
    var area by remember(session, savedArea, outputRunning) { mutableStateOf(savedArea) }
    val previewColor = COUITheme.colorScheme.primary
    fun native(action: String, args: JsonObject = mediaJson()) { session.launch {
        if (!available) { feedback(Res.string.media_host_native_unsupported);return@launch }
        check(host.unifiedProjection(checkNotNull(identity), UnifiedProjectionTarget.CarLife, action, args))
    } }
    LaunchedEffect(session) { if (available) native("status") }
    val editableArea = available && !session.busy && !outputRunning && area.validFor(width, height)
    fun saveArea() { if (editableArea) native("area", area.json()) }
    fun resetArea() {
        if (!available || session.busy || outputRunning || width <= 0 || height <= 0) return
        area = MediaCarLifeArea()
        native("area", area.json())
    }
    fun projectNow() {
        val captured = session.identity ?: return
        session.launch {
            if (!available) {
                feedback(Res.string.media_host_native_unsupported)
                return@launch
            }
            // Starting the native source also asks the existing CarLife transport
            // to reconnect the selected instrument. Once a session is ready, the
            // same action starts its output; when discovery is already underway,
            // the action refreshes P2P discovery and leaves target choice visible.
            val latest = host.snapshot.value.carLife
            val action = when {
                latest.text("outputRunning") == "true" -> "stop-output"
                latest.text("localScreenRunning") == "true" -> "stop-local-screen"
                latest.text("carLifeRunning") != "true" -> "source"
                latest.text("connected") == "true" -> "output"
                else -> "scan"
            }
            check(host.unifiedProjection(captured, UnifiedProjectionTarget.CarLife, action))
        }
    }
    val stageLabel = stringResource(when {
        !available -> Res.string.media_host_native_unsupported
        outputRunning || localScreenRunning -> Res.string.media_cm_phase_casting
        connecting -> Res.string.media_cm_phase_provisioning
        connected && sourceRunning -> Res.string.media_cl_send_output
        sourceRunning -> Res.string.media_cm_phase_handshaking
        else -> Res.string.media_cl_connect
    })
    val stageDetail = when {
        outputRunning -> status.text("output").ifBlank { stringResource(Res.string.media_cm_status_notice) }
        localScreenRunning -> stringResource(Res.string.media_cm_local_test_active)
        connecting -> status.text("connection").ifBlank { stringResource(Res.string.media_cm_phase_provisioning) }
        connected -> status.text("connection").ifBlank { status.text("modelTitle") }
        sourceRunning -> status.text("output").ifBlank { stringResource(Res.string.media_cm_phase_handshaking) }
        else -> status.text("modelTitle").ifBlank { stringResource(Res.string.media_cl_target_model_summary) }
    }
    CouiPage(
        title = stringResource(if (settings) Res.string.media_cl_settings else Res.string.media_cl_title),
        modifier = modifier,
        onBack = onBack,
        floatingToolbar = {
            if (!settings) FloatingEditToolbar(visible = true, materialEffect = true) {
                FloatingEditToolbarItem(
                    onClick = onOpenSettings,
                    icon = COUIIcons.Settings,
                    label = stringResource(Res.string.media_cl_settings),
                    enabled = !session.busy,
                )
                FloatingEditToolbarItem(
                    onClick = ::projectNow,
                    icon = COUIIcons.ScreenMirroring,
                    label = stringResource(if (outputRunning || localScreenRunning) Res.string.media_cm_stop else Res.string.media_cl_send_output),
                    enabled = available && !session.busy && (outputRunning || (connected && sourceRunning)),
                )
            }
        },
        overlays = { AndroidMediaSessionOverlays(session) },
        snackbarHostState = session.snackbar,
    ) {
        item("vehicle_link_hero") {
            MediaHomeSurfaceCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp),
                cornerRadius = 24.dp,
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(COUIIcons.ScreenMirroring, contentDescription = null, modifier = Modifier.size(32.dp), tint = COUITheme.colorScheme.primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(stringResource(Res.string.media_cl_title), style = COUITheme.textStyles.headlineS)
                            Text(stageLabel, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                    Text(stageDetail, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
                    Text(stringResource(Res.string.media_cl_mode_help), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary, maxLines = 2)
                }
            }
        }
        if (session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        if (settings) {
            item("settings") {
                if (usesWsFirmware(state)) {
                    SegmentButton(items = listOf(stringResource(Res.string.media_cm_display_original), stringResource(Res.string.media_cm_display_fullscreen)),
                        selectedIndex = if (status.text("displayMode") == "fullscreen") 1 else 0,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        onSelectedIndexChange = { index ->
                            if (available && !session.busy && status.text("carLifeRunning") != "true" && status.text("outputRunning") != "true")
                                native("display-mode", mediaJson("displayMode" to if (index == 1) "fullscreen" else "original"))
                        })
                    AndroidMediaNote(stringResource(Res.string.media_cl_mode_help))
                }
                AndroidMediaCarLifeSettings(status, available && !session.busy, ::native, width, height, area,
                    { area = it }, { saveArea() }, { resetArea() })
            }
            return@CouiPage
        }
        item("connection_summary") {
            PreferenceCategory(title = stringResource(Res.string.vehicle_link_projection_category))
            AndroidMediaCard {
                item {
                    BasicComponent(
                        title = stageLabel,
                        summary = stageDetail,
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.media_cl_target_model),
                        summary = status.text("modelTitle").ifBlank { state.vehicle?.name ?: stringResource(Res.string.media_cs_vehicle) },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(if (connected || connecting) Res.string.media_cl_disconnect else Res.string.media_cl_connect),
                        summary = status.text("connection").ifBlank { stringResource(Res.string.media_cl_target_model_summary) },
                        enabled = available && !session.busy,
                        onClick = { native(if (connected || connecting) "disconnect" else "scan") },
                    )
                }
                if (!connected && !connecting) androidMediaRows(status["peers"]).forEach { peer ->
                    item(key = "peer-" + peer.text("address")) {
                        BasicComponent(title = peer.text("name"), enabled = available && !session.busy,
                            onClick = { native("connect", mediaJson("address" to peer.text("address"))) })
                    }
                }
            }
        }
        if (width > 0 && height > 0) item("preview") {
            PreferenceCategory(title = stringResource(Res.string.vehicle_link_preview_window))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BoxWithConstraints(
                    modifier = Modifier.padding(12.dp).fillMaxWidth()
                        .aspectRatio(width.toFloat() / height)
                        .clip(RoundedCornerShape(12.dp))
                        .background(COUITheme.colorScheme.backgroundWithCard),
                    contentAlignment = Alignment.Center,
                ) {
                    if (sourceRunning) {
                        val bounds = mediaCarLifePreviewRect(width, height,
                            status.text("width").toIntOrNull()?.takeIf { it > 0 } ?: width,
                            status.text("height").toIntOrNull()?.takeIf { it > 0 } ?: height, area,
                            status.text("rotation").toIntOrNull() ?: 0, status.text("scale"))
                        val unit = maxWidth / width
                        session.host.CarLifePreview(session.identity, Modifier.absoluteOffset(unit * bounds.left, unit * bounds.top)
                            .size(unit * bounds.width, unit * bounds.height))
                    } else Canvas(Modifier.fillMaxSize()) {
                        val scale = size.width / width
                        drawRect(previewColor, Offset(area.left * scale, area.top * scale),
                            Size((width - area.left - area.right) * scale, (height - area.top - area.bottom) * scale))
                    }
                }
            }
        }
        item("logs") {
            val logLines = (status["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            AndroidMediaLogCard(
                title = stringResource(Res.string.media_cl_logs_title),
                lines = logLines,
                emptyText = stringResource(Res.string.media_cl_logs_empty),
                categoryTitle = stringResource(Res.string.vehicle_link_logs_category),
            )
        }
    }
}

@Composable
private fun AndroidMediaLogCard(
    title: String,
    lines: List<String>,
    emptyText: String,
    categoryTitle: String = title,
) {
    PreferenceCategory(title = categoryTitle)
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        cornerRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = COUITheme.textStyles.bodyS.copy(fontWeight = FontWeight.Medium),
                    color = COUITheme.colorScheme.labelSecondary,
                )
                Text(
                    text = lines.size.toString(),
                    style = COUITheme.textStyles.bodyXS.copy(fontFamily = FontFamily.Monospace),
                    color = COUITheme.colorScheme.labelTertiary,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(COUITheme.colorScheme.labelTertiary.copy(alpha = 0.08f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (lines.isEmpty()) {
                    Text(
                        text = emptyText,
                        style = COUITheme.textStyles.bodyXS.copy(fontFamily = FontFamily.Monospace),
                        color = COUITheme.colorScheme.labelTertiary,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        lines.takeLast(20).forEach { line ->
                            Text(
                                text = line,
                                style = COUITheme.textStyles.bodyXS.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = COUITheme.colorScheme.labelPrimary.copy(alpha = 0.88f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AndroidMediaCarLifeSettings(
    status: JsonObject,
    enabled: Boolean,
    native: (String, JsonObject) -> Unit,
    width: Int,
    height: Int,
    area: MediaCarLifeArea,
    onAreaChange: (MediaCarLifeArea) -> Unit,
    onSaveArea: () -> Unit,
    onResetArea: () -> Unit,
) {
    val rates = listOf(20, 25, 30) + if (status.text("highRateSupported") == "true") listOf(60) else emptyList()
    AndroidMediaCard { item { CouiOverlayLifetime {
        OverlayDropdownPreference(title = stringResource(Res.string.media_cl_fps),
            summary = stringResource(Res.string.media_cl_rate_help),
            items = rates.map { stringResource(Res.string.media_cl_fps_value, it) },
            selectedIndex = rates.indexOf(status.text("fps").toIntOrNull()).coerceAtLeast(0),
            enabled = enabled && status.text("carLifeRunning") != "true" && status.text("outputRunning") != "true",
            onSelectedIndexChange = { native("fps", mediaJson("fps" to rates[it])) })
    } } }
    PreferenceCategory(title = stringResource(Res.string.media_cl_keys_group))
    AndroidMediaCard {
        item { BasicComponent(title = stringResource(Res.string.media_cl_keys_exit), summary = stringResource(Res.string.media_cl_keys_exit_fixed)) }
        val selected = status["keyActions"] as? JsonObject
        mediaCarLifeBindings.forEach { (binding, label, default) -> item {
            CouiOverlayLifetime {
                OverlayDropdownPreference(title = stringResource(label), items = mediaCarLifeActions.map { stringResource(it.second) },
                    selectedIndex = mediaCarLifeActions.indexOfFirst { it.first == (selected?.text(binding)?.takeIf { it.isNotBlank() } ?: default) }.coerceAtLeast(0),
                    enabled = enabled, onSelectedIndexChange = { native("key-action", mediaJson("binding" to binding, "action" to mediaCarLifeActions[it].first)) })
            }
        } }
    }
    if (enabled && width > 0 && height > 0 && status.text("outputRunning") != "true") {
        PreferenceCategory(title = stringResource(Res.string.media_cl_display))
        AndroidMediaCard {
            item { BasicComponent(title = stringResource(Res.string.media_cl_area_size,
                width - area.left - area.right, height - area.top - area.bottom)) }
            item { MediaCarLifeMargin(Res.string.media_cl_left, area.left, width - area.right, enabled, onSaveArea) { onAreaChange(area.copy(left = it)) } }
            item { MediaCarLifeMargin(Res.string.media_cl_right, area.right, width - area.left, enabled, onSaveArea) { onAreaChange(area.copy(right = it)) } }
            item { MediaCarLifeMargin(Res.string.media_cl_top, area.top, height - area.bottom, enabled, onSaveArea) { onAreaChange(area.copy(top = it)) } }
            item { MediaCarLifeMargin(Res.string.media_cl_bottom, area.bottom, height - area.top, enabled, onSaveArea) { onAreaChange(area.copy(bottom = it)) } }
            item { BasicComponent(title = stringResource(Res.string.media_cl_reset), enabled = enabled, onClick = onResetArea) }
        }
    }
}

@Composable
private fun MediaCarLifeMargin(title: org.jetbrains.compose.resources.StringResource, value: Int, remaining: Int,
    enabled: Boolean, onFinish: () -> Unit, onChange: (Int) -> Unit) {
    val limit = (remaining - MediaCarLifeArea.MIN_SIZE).coerceAtLeast(0)
    SliderPreference(title = stringResource(title), value = value.toFloat(),
        valueRange = 0f..limit.coerceAtLeast(1).toFloat(), enabled = enabled && limit > 0,
        valueText = stringResource(Res.string.media_cl_margin_size, value),
        onValueChange = { onChange(kotlin.math.round(it).toInt().coerceIn(0, limit)) }, onValueChangeFinished = onFinish)
}

internal data class MediaCarLifeArea(val left: Int = 0, val right: Int = 0, val top: Int = 0, val bottom: Int = 0) {
    fun validFor(width: Int, height: Int): Boolean = width > 0 && height > 0 &&
        left >= 0 && right >= 0 && top >= 0 && bottom >= 0 && left.toLong() + right <= (width - MIN_SIZE).coerceAtLeast(0) &&
        top.toLong() + bottom <= (height - MIN_SIZE).coerceAtLeast(0)
    fun json(): JsonObject = mediaJson("left" to left, "right" to right, "top" to top, "bottom" to bottom)
    companion object {
        const val MIN_SIZE = 320
        fun from(status: JsonObject) = MediaCarLifeArea(status.text("left").toIntOrNull() ?: 0,
            status.text("right").toIntOrNull() ?: 0, status.text("top").toIntOrNull() ?: 0, status.text("bottom").toIntOrNull() ?: 0)
    }
}
internal data class MediaCarLifeRect(val left: Float, val top: Float, val width: Float, val height: Float)
/** Same output-coordinate fit as StreamProfile.rect; margins stay integer pixels end to end. */
internal fun mediaCarLifePreviewRect(width: Int, height: Int, sourceWidth: Int, sourceHeight: Int,
    area: MediaCarLifeArea, rotation: Int = 0, scale: String = "FIT"): MediaCarLifeRect {
    require(area.validFor(width, height) && sourceWidth > 0 && sourceHeight > 0)
    val innerWidth = width - area.left - area.right
    val innerHeight = height - area.top - area.bottom
    if (scale == "STRETCH") return MediaCarLifeRect(area.left.toFloat(), area.top.toFloat(), innerWidth.toFloat(), innerHeight.toFloat())
    val sw = if (rotation % 180 == 0) sourceWidth else sourceHeight
    val sh = if (rotation % 180 == 0) sourceHeight else sourceWidth
    val ratio = if (scale == "CROP") maxOf(innerWidth.toFloat() / sw, innerHeight.toFloat() / sh)
        else minOf(innerWidth.toFloat() / sw, innerHeight.toFloat() / sh)
    val rw = sw * ratio;val rh = sh * ratio
    return MediaCarLifeRect(area.left + (innerWidth - rw) / 2, area.top + (innerHeight - rh) / 2, rw, rh)
}
private val mediaCarLifeBindings = listOf(
    Triple("UP", Res.string.media_cl_key_up, "UP"), Triple("DOWN", Res.string.media_cl_key_down, "DOWN"),
    Triple("SET", Res.string.media_cl_key_set, "SELECT"), Triple("BACK", Res.string.media_cl_key_back, "BACK"),
    Triple("STAR_TAP", Res.string.media_cl_key_star_tap, "HOME"), Triple("STAR_DOUBLE", Res.string.media_cl_key_star_double, "PLAY_PAUSE"),
    Triple("STAR_HOLD", Res.string.media_cl_key_star_hold, "VOICE"),
)
private val mediaCarLifeActions = listOf(
    "NONE" to Res.string.media_cl_action_none, "UP" to Res.string.media_cl_action_up, "DOWN" to Res.string.media_cl_action_down,
    "SELECT" to Res.string.media_cl_action_select, "BACK" to Res.string.media_cl_action_back, "HOME" to Res.string.media_cl_action_home,
    "PLAY_PAUSE" to Res.string.media_cl_action_play_pause, "VOICE" to Res.string.media_cl_action_voice,
    "PREVIOUS" to Res.string.media_cl_action_previous, "NEXT" to Res.string.media_cl_action_next,
)


@Composable
internal fun usesWsFirmware(state: AppState, repository: AppRepository? = LocalMediaRepository.current): Boolean {
    val key = vehicleModeKey(repository, state.selectedVin) ?: return false
    return key in LocalCouiThemePreferences.current.wsVehicles.split(',')
}
