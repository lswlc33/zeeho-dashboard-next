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
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaCastPage(state:AppState,onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    var manualMode by remember { mutableStateOf(false) };var tier by remember { mutableStateOf(0) }
    val review=stringResource(Res.string.media_host_review);val startHint=stringResource(Res.string.media_cmc_start_hint)
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    LaunchedEffect(session) { if(state.vehicle!=null) session.launch { read("vehicle_home") } }
    LaunchedEffect(session,home) { val id=session.identity ?: return@LaunchedEffect
        while(true) { if(MediaCapability.ScreenCast in session.host.capabilities) session.host.cast(id,"status",home);delay(1_000) }
    }
    fun native(action:String) { session.launch {
        if(MediaCapability.ScreenCast !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
        check(host.cast(checkNotNull(identity),action,home,listOf("auto","compatibility","performance","safe")[tier]))
    } }
    CouiPage(title=stringResource(Res.string.media_cm_cast_title),modifier=modifier,onBack=onBack,overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        item("wifi") { PreferenceCategory(title=stringResource(Res.string.media_cmc_step_wifi))
            SegmentButton(items=listOf(stringResource(Res.string.media_cmc_wifi_auto),stringResource(Res.string.media_cmc_wifi_manual)),selectedIndex=if(manualMode) 1 else 0,onSelectedIndexChange={ manualMode=it==1 },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=8.dp))
            if(!manualMode) AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_connect_now),{ native("connect") },enabled=!session.busy && state.vehicle!=null)
            else { AndroidMediaCard {
                item { BasicComponent(title=stringResource(Res.string.media_cwt_ssid),summary=snapshot.cast.text("ssid").ifBlank { stringResource(Res.string.media_cmc_profile_unavailable) },onClick={ session.launch { host.copyText(snapshot.cast.text("ssid")) } }) }
                item { BasicComponent(title=stringResource(Res.string.media_cwt_password),summary=snapshot.cast.text("password").ifBlank { stringResource(Res.string.media_cmc_profile_unavailable) },onClick={ session.launch { host.copyText(snapshot.cast.text("password")) } }) }
            };AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_settings),{ native("wifi-settings") }) }
        }
        item("start") { PreferenceCategory(title=stringResource(Res.string.media_cmc_step_cast))
            SegmentButton(items=listOf(stringResource(Res.string.media_cm_quality_auto),stringResource(Res.string.media_cm_quality_compatibility),stringResource(Res.string.media_cm_quality_performance),stringResource(Res.string.media_cm_quality_safe)),selectedIndex=tier,onSelectedIndexChange={ tier=it;session.dismissReview() },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp))
            AndroidMediaCard { item { BasicComponent(summary=startHint) } }
            AndroidMediaAction(stringResource(Res.string.media_cm_start),{ session.offer(review,startHint) {
                if(MediaCapability.ScreenCast !in session.host.capabilities) { session.feedback(Res.string.media_host_native_unsupported);false }
                else session.host.cast(checkNotNull(session.identity),"start",home,listOf("auto","compatibility","performance","safe")[tier])
            } },enabled=!session.busy && state.vehicle!=null)
            if(snapshot.cast.text("sessionActive")=="true") AndroidMediaAction(stringResource(Res.string.media_host_stop),{ native("stop") })
        }
        item("diagnostics") { PreferenceCategory(title=stringResource(Res.string.media_cmc_log_title));AndroidMediaCard { item { BasicComponent(summary=snapshot.cast.text("phase","reason").ifBlank { stringResource(Res.string.media_cmc_log_empty) }) } } }
    }
}

@Composable
internal fun AndroidMediaCarLifePage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val session = rememberAndroidMediaSession()
    val snapshot by session.host.snapshot.collectAsState()
    val status = snapshot.carLife
    val connected = status.text("connected") == "true"
    val connecting = status.text("connecting") == "true"
    val sourceRunning = status.text("carLifeRunning") == "true"
    val outputRunning = status.text("outputRunning") == "true"
    val available = session.identity != null && MediaCapability.CarLife in session.host.capabilities
    var settingsOpen by remember(session) { mutableStateOf(false) }
    val width = status.text("outputWidth").toIntOrNull() ?: 0
    val height = status.text("outputHeight").toIntOrNull() ?: 0
    val savedArea = MediaCarLifeArea.from(status)
    var area by remember(session, savedArea, outputRunning) { mutableStateOf(savedArea) }
    val previewColor = COUITheme.colorScheme.primary
    val review = stringResource(Res.string.media_host_review)
    val writeHint = stringResource(Res.string.media_host_write_note)
    fun native(action: String, args: JsonObject = mediaJson()) { session.launch {
        if (!available) { feedback(Res.string.media_host_native_unsupported);return@launch }
        check(host.carLife(checkNotNull(identity), action, args))
    } }
    LaunchedEffect(session) { if (available) native("status") }
    val registerBack = LocalRideBackHandler.current
    DisposableEffect(settingsOpen, registerBack) {
        val registered = settingsOpen
        if (registered) registerBack { settingsOpen = false }
        onDispose { if (registered) registerBack(null) }
    }
    val editableArea = available && !session.busy && !outputRunning && area.validFor(width, height)
    fun saveArea() { if (editableArea) native("area", area.json()) }
    CouiPage(
        title = stringResource(if (settingsOpen) Res.string.media_cl_settings else Res.string.media_cl_title),
        modifier = modifier, onBack = { if (settingsOpen) settingsOpen = false else onBack() },
        actions = { if (!settingsOpen) IconButton(onClick = { settingsOpen = true }, enabled = available) {
            Icon(io.github.suqi8.coui.kmp.icon.COUIIcons.Settings, stringResource(Res.string.media_cl_settings))
        } },
        overlays = { AndroidMediaSessionOverlays(session) },
        snackbarHostState = session.snackbar,
    ) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        if (settingsOpen) {
            item("settings") { AndroidMediaCarLifeSettings(status, available && !session.busy, ::native) }
            return@CouiPage
        }
        item("connection") {
            PreferenceCategory(title = stringResource(Res.string.media_cl_instrument))
            AndroidMediaCard {
                item { BasicComponent(title = status.text("modelTitle").ifBlank { state.vehicle?.name ?: stringResource(Res.string.media_cs_vehicle) },
                    summary = status.text("connection").ifBlank { stringResource(Res.string.media_connection_unknown) }) }
                item { BasicComponent(title = stringResource(if (connected || connecting) Res.string.media_cl_disconnect else Res.string.media_cl_connect),
                    enabled = available && !session.busy, onClick = { native(if (connected || connecting) "disconnect" else "scan") }) }
                if (!connected && !connecting) androidMediaRows(status["peers"]).forEach { peer ->
                    item(key = peer.text("address")) { BasicComponent(title = peer.text("name"), enabled = available && !session.busy,
                        onClick = { native("connect", mediaJson("address" to peer.text("address"))) }) }
                }
            }
        }
        item("source") { AndroidMediaCard {
            item { BasicComponent(title = stringResource(if (sourceRunning) Res.string.media_cl_stop_source else Res.string.media_cl_start_source),
                summary = status.text("source"), enabled = available && !session.busy,
                onClick = { native(if (sourceRunning) "stop-source" else "source") }) }
            item { BasicComponent(title = stringResource(if (outputRunning) Res.string.media_cl_stop_output else Res.string.media_cl_send_output),
                summary = status.text("output"), enabled = available && !session.busy && (outputRunning || connected && sourceRunning),
                onClick = {
                    if (outputRunning) native("stop-output") else session.offer(review, writeHint) {
                        session.host.carLife(checkNotNull(session.identity), "output")
                    }
                }) }
            item { BasicComponent(title = stringResource(Res.string.media_cl_test_pattern),
                enabled = available && !session.busy && connected && !outputRunning,
                onClick = { session.offer(review, writeHint) { session.host.carLife(checkNotNull(session.identity), "test") } }) }
        } }
        if (width > 0 && height > 0) item("display-area") {
            PreferenceCategory(title = stringResource(Res.string.media_cl_display))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BoxWithConstraints(Modifier.padding(16.dp).fillMaxWidth().aspectRatio(width.toFloat() / height)
                    .clip(RoundedCornerShape(12.dp)).background(COUITheme.colorScheme.backgroundWithCard)) {
                    if (sourceRunning) {
                        val bounds = mediaCarLifePreviewRect(width, height, status.text("width").toIntOrNull()?.takeIf { it > 0 } ?: width,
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
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.media_cl_area_size,
                        width - area.left - area.right, height - area.top - area.bottom)) }
                    item { MediaCarLifeMargin(Res.string.media_cl_left, area.left, width - area.right, editableArea, ::saveArea) { area = area.copy(left = it) } }
                    item { MediaCarLifeMargin(Res.string.media_cl_right, area.right, width - area.left, editableArea, ::saveArea) { area = area.copy(right = it) } }
                    item { MediaCarLifeMargin(Res.string.media_cl_top, area.top, height - area.bottom, editableArea, ::saveArea) { area = area.copy(top = it) } }
                    item { MediaCarLifeMargin(Res.string.media_cl_bottom, area.bottom, height - area.top, editableArea, ::saveArea) { area = area.copy(bottom = it) } }
                    item { BasicComponent(title = stringResource(Res.string.media_cl_reset), enabled = editableArea,
                        onClick = { area = MediaCarLifeArea();saveArea() }) }
                }
            }
        }
        item("logs") { AndroidMediaNote((status["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.joinToString("\n").orEmpty()) }
    }
}

@Composable
private fun AndroidMediaCarLifeSettings(status: JsonObject, enabled: Boolean, native: (String, JsonObject) -> Unit) {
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
