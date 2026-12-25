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
import kotlinx.coroutines.withTimeoutOrNull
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
    // Connection, display mode and quality are configured on the shared projection
    // settings page.  This page only starts or stops the screen source.
    val projectionSettings = session.host.castSettings()
    val tierId = projectionSettings["quality"] ?: "auto"
    val displayModeId = projectionSettings["displayMode"] ?: "original"
    val fps = projectionSettings["fps"]?.toIntOrNull() ?: 60
    val home = session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val available = state.vehicle != null && session.identity != null && MediaCapability.ScreenCast in session.host.capabilities
    val stage = mediaCastStage(snapshot.cast)
    val active = snapshot.cast.text("sessionActive") == "true"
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
        put("fps", fps)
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
            if (!host.unifiedProjection(currentIdentity, UnifiedProjectionTarget.Screen, "connect", projectionArgs())) {
                feedback(Res.string.media_cmc_wifi_auto_failed)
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
                    // Keep the shared toolbar copy identical across cast, CarLife
                    // and navigation. The same action toggles an active session.
                    label = stringResource(Res.string.vp_project_now),
                    enabled = available && !session.busy,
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
        item("permission") {
            PreferenceCategory(title = stringResource(Res.string.media_cmc_step_cast))
            AndroidMediaCard {
                item {
                    BasicComponent(
                        title = stringResource(if (active) stage.label else Res.string.media_cm_start),
                        summary = stringResource(if (active) Res.string.media_cm_status_notice else Res.string.media_cmc_start_hint),
                    )
                }
                if (!active && session.host.usesSystemScreenCastPicker) item {
                    session.host.ScreenCastPicker(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp))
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
internal fun AndroidMediaCarLifePage(
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier,
    onOpenSettings: () -> Unit,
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
    // Display bounds and frame rate are shared projection settings.  The page only
    // reads the current bounds to render a passive preview.
    val area = MediaCarLifeArea.from(status)
    val previewColor = COUITheme.colorScheme.primary
    fun native(action: String, args: JsonObject = mediaJson()) { session.launch {
        if (!available) { feedback(Res.string.media_host_native_unsupported);return@launch }
        check(host.unifiedProjection(checkNotNull(identity), UnifiedProjectionTarget.CarLife, action, args))
    } }
    LaunchedEffect(session) { if (available) native("status") }
    fun projectNow() {
        val captured = session.identity ?: return
        session.launch {
            if (!available) {
                feedback(Res.string.media_host_native_unsupported)
                return@launch
            }
            // One tap owns the complete CarLife preparation. Starting the source
            // also asks the existing transport to reconnect the selected instrument;
            // after it reports ready, output starts automatically.
            val latest = host.snapshot.value.carLife
            val action = when {
                latest.text("outputRunning") == "true" -> "stop-output"
                latest.text("localScreenRunning") == "true" -> "stop-local-screen"
                else -> null
            }
            if (action != null) {
                check(host.unifiedProjection(captured, UnifiedProjectionTarget.CarLife, action))
                return@launch
            }
            if (latest.text("carLifeRunning") != "true") {
                if (!host.unifiedProjection(captured, UnifiedProjectionTarget.CarLife, "source")) return@launch
            }
            val ready = withTimeoutOrNull(20_000) {
                while (session.current()) {
                    val next = host.snapshot.value.carLife
                    if (next.text("connected") == "true" && next.text("carLifeRunning") == "true") return@withTimeoutOrNull true
                    delay(250)
                }
                false
            } ?: false
            if (ready && session.current()) {
                check(host.unifiedProjection(captured, UnifiedProjectionTarget.CarLife, "output"))
            }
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
        title = stringResource(Res.string.media_cl_title),
        modifier = modifier,
        onBack = onBack,
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true) {
                FloatingEditToolbarItem(
                    onClick = onOpenSettings,
                    icon = COUIIcons.Settings,
                    label = stringResource(Res.string.vp_cast_settings),
                    enabled = !session.busy,
                )
                FloatingEditToolbarItem(
                    onClick = ::projectNow,
                    icon = COUIIcons.ScreenMirroring,
                    label = stringResource(Res.string.vp_project_now),
                    // The action can initiate discovery and source startup; it is
                    // intentionally available before an instrument is connected.
                    enabled = available && !session.busy,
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
                }
            }
        }
        if (session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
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
@Composable
internal fun usesWsFirmware(state: AppState, repository: AppRepository? = LocalMediaRepository.current): Boolean {
    val key = vehicleModeKey(repository, state.selectedVin) ?: return false
    return key in LocalCouiThemePreferences.current.wsVehicles.split(',')
}
