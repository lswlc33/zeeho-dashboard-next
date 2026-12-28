package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.launch
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

// Automotive lamp indicator colors (green / blue / red) paired for light & dark themes.
private val GAUGE_LAMP_GREEN_LIGHT = Color(0xFF187D36)
private val GAUGE_LAMP_GREEN_DARK = Color(0xFF69D98A)
private val GAUGE_LAMP_BLUE_LIGHT = Color(0xFF005FC7)
private val GAUGE_LAMP_BLUE_DARK = Color(0xFF79B8FF)
private val GAUGE_LAMP_RED_LIGHT = Color(0xFFC62828)
private val GAUGE_LAMP_RED_DARK = Color(0xFFFF8585)

/**
 * 极核 BLE1 驾驶模式原始值解析（单字节位域：原始值 = 模式基数 + 驻车/行车状态）：
 * - 高 4 位 (raw ushr 4)：0=经济(0)、1=运动(16)、2=街道(32)、3=助力(48)
 * - 低 2 位 (raw and 0x03)：0=H 坡道驻车(+0)、2=P 驻车(+2)、3=正常行车(+3)
 * - 特例：部分车型街道行车码为 15 (0x0F)；低 2 位为 1 暂未采到实车样本，保持未知
 */
@Composable
private fun formatGaugeRideMode(raw: Int?): String {
    if (raw == null || raw !in 0..0xFF) return stringResource(Res.string.device_wiring_unknown)
    if (raw == 15) return stringResource(Res.string.device_wiring_mode_street)
    if ((raw and 0x0C) != 0) return stringResource(Res.string.device_wiring_unknown)
    val modeName = when (raw ushr 4) {
        0 -> stringResource(Res.string.device_wiring_mode_eco)
        1 -> stringResource(Res.string.device_wiring_mode_sport)
        2 -> stringResource(Res.string.device_wiring_mode_street)
        3 -> stringResource(Res.string.device_wiring_mode_assist)
        else -> return stringResource(Res.string.device_wiring_unknown)
    }
    return when (raw and 0x03) {
        0 -> "H $modeName"
        2 -> "P $modeName"
        3 -> modeName
        else -> stringResource(Res.string.device_wiring_unknown)
    }
}

private fun decodeGaugeLightMask(raw: Double?): Set<Int> {
    if (raw == null || !raw.isFinite() || raw != kotlin.math.round(raw) || raw < 1.0 || raw > 15.0) return emptySet()
    val mask = raw.toInt()
    val turn = mask and 3
    return buildSet {
        if (turn != 0) add(turn)
        if ((mask and 8) != 0) add(8)
        if ((mask and 4) != 0) add(4)
    }
}

@Composable
private fun rememberStableGaugeLights(raw: Double?): Set<Int> {
    val current = remember(raw) { decodeGaugeLightMask(raw) }
    var held by remember { mutableStateOf<Set<Int>>(emptySet()) }
    LaunchedEffect(current) {
        if (current.isNotEmpty()) {
            held = current
        } else if (held.isNotEmpty()) {
            kotlinx.coroutines.delay(2_000L)
            held = emptySet()
        }
    }
    return if (current.isNotEmpty()) current else held
}

@Composable
internal fun AndroidDeviceGaugePage(state: AppState?, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val unknown = stringResource(Res.string.device_parity_cg_unknown)
    val host = deviceHostSnapshot()
    val live = host.gauge
    fun metric(key: String): Double? = (live[key] as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)
    val linked = live["connected"] == JsonPrimitive(true)
    val busy = live["busy"] == JsonPrimitive(true)
    val connState = live.text("state")
    val connReason = live.text("reason")
    val activeLights = rememberStableGaugeLights(metric("lightRaw"))
    val isGen3Meter = remember(state?.vehicle?.raw) { meterInductiveGeneration(null, state?.vehicle?.raw) == 3 }
    var showGen3UnsupportedDialog by remember(isGen3Meter) { mutableStateOf(isGen3Meter) }
    // Seamless auto-connect on entry and quiet exponential auto-reconnect; only surface a
    // top-bar Reconnect action after prolonged connection failure (or manual recovery needed).
    var reconnectAttempts by remember { mutableStateOf(0) }
    var showReconnect by remember { mutableStateOf(false) }
    var manualTrigger by remember { mutableStateOf(0) }
    var lastResultCode by remember { mutableStateOf("") }
    val hostSession = LocalDeviceHostSession.current
    DisposableEffect(hostSession) {
        hostSession?.setScreenAwake(true)
        onDispose { hostSession?.setScreenAwake(false) }
    }
    LaunchedEffect(hostSession, linked, busy, connState, manualTrigger, isGen3Meter) {
        if (isGen3Meter) return@LaunchedEffect
        if (linked) {
            reconnectAttempts = 0
            showReconnect = false
            return@LaunchedEffect
        }
        if (busy || hostSession == null) return@LaunchedEffect
        val waitMs = when (reconnectAttempts) {
            0 -> 0L
            1 -> 2_500L
            2 -> 4_500L
            else -> 8_000L
        }
        if (waitMs > 0L) kotlinx.coroutines.delay(waitMs)
        val silent = manualTrigger == 0
        val result = runCatching {
            hostSession.perform(DeviceHostCommand(DeviceHostAction.GaugeConnect, if (silent) mapOf("silent" to "true") else emptyMap()))
        }.getOrNull()
        lastResultCode = result?.code.orEmpty()
        reconnectAttempts += 1
        val needsManual = result?.code in setOf("PERMISSION_REQUIRED", "BLUETOOTH_REQUIRED", "LOCATION_REQUIRED") ||
            connReason in setOf("PERMISSION_REQUIRED", "BLUETOOTH_REQUIRED", "authorization_expired")
        if (needsManual || reconnectAttempts >= 3) {
            showReconnect = true
        }
    }
    LaunchedEffect(linked) {
        if (linked) return@LaunchedEffect
        kotlinx.coroutines.delay(18_000L)
        if (!linked) showReconnect = true
    }
    val power = metric("powerDeltaRaw")?.plus(1500)?.let { AndroidDeviceGaugeFormula.evaluate(host.powerFormula, it) }
    val current = AndroidDeviceGaugeFormula.currentAmps(power, metric("voltageV"))
    val maxPowerW = host.maxPowerW.coerceIn(500, 50_000).toDouble()
    val maxInputPowerW = host.maxInputPowerW.coerceIn(500, 50_000).toDouble()
    val boostThresholdW = host.boostThresholdW.coerceIn(500, 50_000).toDouble()
    val boostStyle = host.boostStyle
    // Effective discharge power for the power arc & Boost detector (vehicle formula preferred; fallback external BMS positive discharge).
    val effectivePowerW = power ?: host.external.power?.takeIf { it.isFinite() }
    val boostState = rememberDeviceGaugeBoostState(effectivePowerW, boostThresholdW, boostStyle)
    val values = listOf(androidDeviceNumber(metric("socPercent"), 0, "%"), androidDeviceNumber(metric("tempC"), 1, "°C"),
        formatGaugeRideMode(metric("modeRaw")?.toInt()), androidDeviceNumber(metric("voltageV"), 1, "V"), androidDeviceNumber(current, 1, "A"), androidDeviceNumber(power, 0, "W"))
    val currentMediaHost = LocalCurrentMediaHostPort.current
    val currentMediaSnapshot by currentMediaHost.snapshot.collectAsState()
    val themePreferences = LocalCouiThemePreferences.current
    val musicCardVisible = themePreferences.musicCardVisible
    var mediaAccessRequired by remember { mutableStateOf(currentMediaHost.accessRequired) }
    var showCurrentMediaAccessDialog by remember { mutableStateOf(false) }
    var currentMediaAccessPrompted by remember { mutableStateOf(false) }
    val mediaPulseTransition = rememberInfiniteTransition(label = "current_media_page_beat")
    val mediaPulse by mediaPulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "current_media_page_pulse",
    )
    val spectrumEnergy = currentMediaSnapshot?.spectrum
        ?.takeIf { it.isNotEmpty() }
        ?.maxOfOrNull { it.coerceIn(0f, 1f) }
    val mediaPulseAmount = if (currentMediaSnapshot?.playing == true) {
        spectrumEnergy ?: (0.18f + mediaPulse * 0.22f)
    } else 0f
    LaunchedEffect(currentMediaHost) {
        while (true) {
            currentMediaHost.refresh()
            mediaAccessRequired = currentMediaHost.accessRequired
            kotlinx.coroutines.delay(900L)
        }
    }
    LaunchedEffect(mediaAccessRequired, musicCardVisible, showGen3UnsupportedDialog) {
        if (currentMediaHost.supported && musicCardVisible && mediaAccessRequired &&
            !currentMediaAccessPrompted && !showGen3UnsupportedDialog
        ) {
            currentMediaAccessPrompted = true
            showCurrentMediaAccessDialog = true
        }
    }
    CurrentMediaArtworkBackgroundHost(
        enabled = themePreferences.currentMediaArtworkBackgroundEnabled,
        artwork = currentMediaSnapshot?.artwork,
        playing = currentMediaSnapshot?.playing == true,
    ) {
        Box(modifier.fillMaxSize().background(if (LocalMediaRootWallpaper.current) Color.Transparent else COUITheme.colorScheme.background)) {
    CouiPage(title = stringResource(Res.string.device_parity_cg_title), onBack = onBack,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            val scale = 1f + mediaPulseAmount * 0.004f
            scaleX = scale
            scaleY = scale
        },
        transparentBackground = LocalMediaRootWallpaper.current,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(
                show = showCurrentMediaAccessDialog,
                title = stringResource(Res.string.current_media_access_prompt_title),
                summary = stringResource(Res.string.current_media_access_prompt_body),
                onDismissRequest = { showCurrentMediaAccessDialog = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.current_media_access_prompt_later)) {
                        showCurrentMediaAccessDialog = false
                    },
                    positive = DialogButtonBarAction(stringResource(Res.string.current_media_open_settings), recommended = true) {
                        showCurrentMediaAccessDialog = false
                        currentMediaHost.openAccessSettings()
                    },
                )
            }

            CouiOverlayDialog(
                show = showGen3UnsupportedDialog,
                title = stringResource(Res.string.device_parity_cg_gen3_unsupported_title),
                summary = stringResource(Res.string.device_parity_cg_gen3_unsupported_body),
                onDismissRequest = { showGen3UnsupportedDialog = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cg_gen3_unsupported_exit)) {
                        showGen3UnsupportedDialog = false
                        onBack()
                    },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cg_gen3_unsupported_ok), recommended = true) {
                        showGen3UnsupportedDialog = false
                    },
                )
            }
        },
        actions = {
            if (showReconnect && !linked) {
                Button(
                    onClick = {
                        showReconnect = false
                        reconnectAttempts = 0
                        manualTrigger += 1
                    },
                    minWidth = 0.dp,
                    minHeight = 32.dp,
                    cornerRadius = 16.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(
                        color = COUITheme.colorScheme.primary,
                        contentColor = COUITheme.colorScheme.onPrimary,
                    ),
                ) {
                    Text(
                        text = stringResource(Res.string.device_parity_cg_reconnect),
                        style = COUITheme.textStyles.bodyS.copy(fontWeight = FontWeight.Medium),
                    )
                }
            }
            IconButton(onClick = { onOpen("gauge_settings") }) {
                Icon(CouiMaterialSymbols.Settings, stringResource(Res.string.device_parity_cg_settings), Modifier.size(22.dp))
            }
        }) {
        item("lights") {
            DeviceGaugeLightBar(
                activeLights = activeLights,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 2.dp, bottom = 12.dp),
            )
        }
        item("speed") {
            val vehicleName = state?.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.device_parity_cg_vehicle)
            val isGps = live["gps"] == JsonPrimitive(true)
            val speedSource = stringResource(if (isGps) Res.string.device_wiring_gps_speed else Res.string.device_parity_cg_speed_vehicle)
            MediaHomeSurfaceCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = GAUGE_CARD_BOTTOM_SPACING), cornerRadius = 18.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = vehicleName,
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (isGps) {
                                Text(
                                    text = stringResource(Res.string.device_acceptance_gps_badge),
                                    style = COUITheme.textStyles.bodyXS.copy(fontWeight = FontWeight.Medium),
                                    color = COUITheme.colorScheme.primary,
                                )
                            }
                            Text(
                                text = speedSource,
                                style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelTertiary,
                            )
                        }
                    }
                    if (!linked) {
                        val effectiveReason = connReason.ifBlank { lastResultCode }
                        val inProgress = busy || connState in setOf("connecting", "reconnecting", "authenticating", "subscribing")
                        val statusText = when {
                            inProgress -> when {
                                connState == "reconnecting" -> stringResource(Res.string.device_wiring_gauge_reconnecting)
                                effectiveReason == "scanning" -> stringResource(Res.string.device_wiring_gauge_scanning)
                                connState == "authenticating" || effectiveReason == "authenticating" -> stringResource(Res.string.device_wiring_gauge_authenticating)
                                connState == "subscribing" || effectiveReason == "subscribing" -> stringResource(Res.string.device_wiring_gauge_subscribing)
                                else -> stringResource(Res.string.device_wiring_gauge_connecting)
                            }
                            effectiveReason in setOf("PERMISSION_REQUIRED", "permission_denied") -> stringResource(Res.string.device_wiring_gauge_permission)
                            effectiveReason in setOf("BLUETOOTH_REQUIRED", "bluetooth_disabled") -> stringResource(Res.string.device_wiring_gauge_bluetooth)
                            effectiveReason == "no_devices" -> stringResource(Res.string.device_wiring_gauge_no_devices)
                            effectiveReason in setOf("missing_bluetooth_material", "missing_bluetooth_address", "material_encoding") -> stringResource(Res.string.device_wiring_gauge_material_missing)
                            effectiveReason == "owner_not_verified" -> stringResource(Res.string.device_wiring_gauge_owner_required)
                            effectiveReason in setOf("auth_failed", "auth_timeout", "challenge_invalid") || effectiveReason.startsWith("ble_auth_rejected") -> stringResource(Res.string.device_wiring_gauge_auth_failed)
                            effectiveReason in setOf("connect_failed", "connect_timeout", "gatt_error", "service_missing", "notify_failed", "write_failed", "encode_failed") -> stringResource(Res.string.device_wiring_gauge_connect_failed)
                            else -> stringResource(Res.string.device_wiring_gauge_disconnected)
                        }
                        val displayStatus = if (!inProgress && effectiveReason.isNotBlank() && effectiveReason != "disconnected" && effectiveReason != "idle") "$statusText ($effectiveReason)" else statusText
                        Text(
                            text = displayStatus,
                            style = COUITheme.textStyles.bodyXS,
                            color = if (inProgress) COUITheme.colorScheme.labelSecondary else COUITheme.colorScheme.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                    DeviceGaugeSpeedDial(
                        value = metric("speedKph")?.let { androidDeviceNumber(it, 0) } ?: unknown,
                        hasSpeed = metric("speedKph") != null,
                        powerW = effectivePowerW,
                        maxPowerW = maxPowerW,
                        maxInputPowerW = maxInputPowerW,
                        boosting = boostState.active,
                    )
                }
            }
        }
        val hasCurrentMediaTrack = currentMediaSnapshot?.let {
            it.title.isNotBlank() ||
                it.artist.isNotBlank() ||
                it.album.isNotBlank() ||
                it.artworkUrl.isNotBlank() ||
                it.artwork != null
        } == true
        if ((hasCurrentMediaTrack || mediaAccessRequired) && musicCardVisible) item("music") {
            CurrentMediaCard(
                host = currentMediaHost,
                accessRequired = mediaAccessRequired,
                snapshot = currentMediaSnapshot,
                modifier = Modifier.fillMaxWidth().padding(bottom = GAUGE_CARD_BOTTOM_SPACING),
            )
        }
        item("metrics") {
            val modeRawText = metric("modeRaw")?.let { androidDeviceNumber(it, 0) } ?: unknown
            val labels = listOf(stringResource(Res.string.device_parity_cg_soc), stringResource(Res.string.device_parity_cg_temperature),
                stringResource(Res.string.device_parity_cg_mode), stringResource(Res.string.device_parity_cg_voltage),
                stringResource(Res.string.device_parity_cg_current_calculated), stringResource(Res.string.device_parity_cg_power_calculated))
            val rawValues = listOf<String?>(null, null, modeRawText, null, null, null)
            val rows = labels.indices.map { i -> Triple(labels[i], values[i], rawValues[i]) }.chunked(3)
            MediaHomeSurfaceCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = GAUGE_CARD_BOTTOM_SPACING), cornerRadius = 18.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    rows.forEachIndexed { idx, row ->
                        Row(Modifier.fillMaxWidth()) {
                            row.forEach { (label, value, raw) ->
                                DeviceGaugeTile(label, value, Modifier.weight(1f), rawValue = raw)
                            }
                        }
                        if (idx < rows.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 6.dp),
                                color = COUITheme.colorScheme.labelTertiary.copy(alpha = 0.12f),
                            )
                        }
                    }
                }
            }
        }
        item("tires") {
            MediaHomeSurfaceCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = GAUGE_CARD_BOTTOM_SPACING), cornerRadius = 18.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DeviceGaugeTireSlot(
                        label = stringResource(Res.string.device_parity_cg_tire_front),
                        pressure = androidDeviceNumber(metric("tireKpaA")?.div(100), 2, "bar"),
                        temperature = androidDeviceNumber(metric("tireTempCA"), 1, "°C"),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier.width(1.dp).height(40.dp)
                            .background(COUITheme.colorScheme.labelTertiary.copy(alpha = 0.16f)),
                    )
                    DeviceGaugeTireSlot(
                        label = stringResource(Res.string.device_parity_cg_tire_rear),
                        pressure = androidDeviceNumber(metric("tireKpaB")?.div(100), 2, "bar"),
                        temperature = androidDeviceNumber(metric("tireTempCB"), 1, "°C"),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        if (host.external.telemetryDevice != null) item("external") { AndroidDeviceExternalTelemetry(host.external) }
    }
    if (boostState.active && boostStyle != "off") {
        DeviceGaugeBoostOverlay(
            style = boostStyle,
            triggerId = boostState.triggerId,
            metrics = BoostHudMetrics(
                speedKph = metric("speedKph"),
                isGps = live["gps"] == JsonPrimitive(true),
                powerW = effectivePowerW ?: boostState.peakPowerW,
                maxPowerW = maxPowerW,
                socText = values[0],
                voltageText = values[3],
                currentText = values[4],
                preview = false,
            ),
            holding = boostState.holding,
            onFinished = boostState.onFinished,
        )
    }
    }
    }
}

private val GAUGE_CARD_BOTTOM_SPACING = 12.dp

private const val CURRENT_MEDIA_PAGE_COUNT = 100_001
private const val CURRENT_MEDIA_INITIAL_PAGE = 50_000

private fun currentMediaTrackKey(snapshot: CurrentMediaSnapshot?): String? = snapshot?.let {
    listOf(it.title, it.artist, it.album, it.artworkUrl, it.durationMs.toString()).joinToString("\u0000")
}

@Composable
private fun CurrentMediaCard(
    host: CurrentMediaHostPort,
    accessRequired: Boolean,
    snapshot: CurrentMediaSnapshot?,
    modifier: Modifier = Modifier,
) {
    val haptic = rememberCouiHaptic()
    val pagerState = rememberPagerState(initialPage = CURRENT_MEDIA_INITIAL_PAGE) { CURRENT_MEDIA_PAGE_COUNT }
    val latestSnapshot by rememberUpdatedState(snapshot)
    var activePage by remember { mutableIntStateOf(CURRENT_MEDIA_INITIAL_PAGE) }
    var loadingPage by remember { mutableStateOf<Int?>(null) }
    var requestedTrackKey by remember { mutableStateOf<String?>(null) }
    var seeking by remember(snapshot?.title, snapshot?.durationMs) { mutableStateOf(false) }
    val currentActivePage by rememberUpdatedState(activePage)
    val currentLoadingPage by rememberUpdatedState(loadingPage)

    LaunchedEffect(pagerState, host, accessRequired) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            if (page == currentActivePage || currentLoadingPage != null || !host.supported || accessRequired) return@collect
            val action = if (page < currentActivePage) CurrentMediaAction.Previous else CurrentMediaAction.Next
            activePage = page
            loadingPage = page
            requestedTrackKey = currentMediaTrackKey(latestSnapshot)
            haptic(CouiHapticEffect.Switch)
            host.control(action)
            host.refresh()
        }
    }

    LaunchedEffect(host, loadingPage, requestedTrackKey) {
        if (loadingPage == null) return@LaunchedEffect
        while (true) {
            val next = host.refresh()
            if (currentMediaTrackKey(next) != requestedTrackKey) {
                loadingPage = null
                return@LaunchedEffect
            }
            kotlinx.coroutines.delay(180L)
        }
    }

    HorizontalPager(
        state = pagerState,
        modifier = modifier.height(108.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        pageSpacing = 12.dp,
        beyondViewportPageCount = 1,
        userScrollEnabled = host.supported && !accessRequired && !seeking && loadingPage == null,
        key = { it },
    ) { page ->
        val pageOffset = pagerState.currentPage - page + pagerState.currentPageOffsetFraction
        val distance = abs(pageOffset).coerceIn(0f, 1f)
        val isActivePage = page == activePage
        val pageSnapshot = snapshot.takeIf { isActivePage && loadingPage == null }
        CurrentMediaSurface(
            host = host,
            accessRequired = accessRequired,
            snapshot = pageSnapshot,
            showContent = isActivePage && loadingPage == null,
            interactive = isActivePage && loadingPage == null && pageSnapshot != null,
            modifier = Modifier.fillMaxWidth().graphicsLayer {
                val scale = 1f - distance * 0.08f
                scaleX = scale
                scaleY = scale
                alpha = 1f - distance * 0.30f
            },
            onSeekingChanged = { seeking = it },
            haptic = haptic,
        )
    }
}

@Composable
private fun CurrentMediaSurface(
    host: CurrentMediaHostPort,
    accessRequired: Boolean,
    snapshot: CurrentMediaSnapshot?,
    showContent: Boolean,
    interactive: Boolean,
    modifier: Modifier,
    onSeekingChanged: (Boolean) -> Unit,
    haptic: (CouiHapticEffect) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val artwork = snapshot?.artwork
    val durationMs = snapshot?.durationMs?.coerceAtLeast(0L) ?: 0L
    var seekPositionMs by remember(snapshot?.title, durationMs) {
        mutableStateOf(snapshot?.positionMs?.coerceIn(0L, durationMs) ?: 0L)
    }
    var seeking by remember(snapshot?.title, durationMs) { mutableStateOf(false) }
    LaunchedEffect(snapshot?.positionMs, durationMs) {
        if (!seeking) {
            seekPositionMs = snapshot?.positionMs?.coerceIn(0L, durationMs) ?: 0L
        }
    }
    val progressFraction = if (durationMs > 0L) {
        (seekPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val cardShape = RoundedCornerShape(20.dp)
    val mediaWallpaperActive = LocalMediaRootWallpaper.current
    val surfaceModifier = (if (mediaWallpaperActive) modifier.mediaHomeSurfaceBackground(cardShape) else modifier.clip(cardShape))
        .combinedClickable(
            enabled = interactive && host.supported && !accessRequired,
            onClick = {
                scope.launch {
                    host.control(CurrentMediaAction.TogglePlayPause)
                    host.refresh()
                }
            },
        )
        .pointerInput(durationMs, snapshot?.title, interactive) {
            var activeSeek = false
            var lastHapticStep = -1
            fun updateSeek(x: Float, width: Float) {
                val fraction = (x / width.coerceAtLeast(1f)).coerceIn(0f, 1f)
                seekPositionMs = (fraction * durationMs).toLong()
                val step = (fraction * 20f).toInt()
                if (step != lastHapticStep) {
                    lastHapticStep = step
                    haptic(CouiHapticEffect.SteppingShort)
                }
            }
            fun finishSeek() {
                if (!activeSeek) return
                activeSeek = false
                seeking = false
                onSeekingChanged(false)
                haptic(CouiHapticEffect.Switch)
                val position = seekPositionMs.coerceIn(0L, durationMs)
                scope.launch {
                    host.control(CurrentMediaAction.Seek, position)
                    host.refresh()
                }
            }
            if (interactive) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { position ->
                        if (durationMs > 0L) {
                            activeSeek = true
                            seeking = true
                            onSeekingChanged(true)
                            haptic(CouiHapticEffect.Switch)
                            updateSeek(position.x, size.width.toFloat())
                        }
                    },
                    onDrag = { change, _ ->
                        if (activeSeek) {
                            change.consume()
                            updateSeek(change.position.x, size.width.toFloat())
                        }
                    },
                    onDragEnd = { finishSeek() },
                    onDragCancel = { finishSeek() },
                )
            }
        }
    Card(
        surfaceModifier,
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors().let { defaults ->
            if (mediaWallpaperActive) defaults.copy(color = Color.Transparent) else defaults
        },
    ) {
        Box(
            Modifier.fillMaxWidth().height(108.dp).clip(cardShape),
        ) {

            if (snapshot != null && durationMs > 0L) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progressFraction)
                        .align(Alignment.CenterStart)
                        .background(
                            COUITheme.colorScheme.primary.copy(alpha = if (seeking) 0.28f else 0.16f),
                        ),
                )
            }
            if (showContent) {
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (accessRequired) {
                        CurrentMediaAccessPlaceholder(onOpenSettings = { host.openAccessSettings() })
                    } else if (!host.supported) {
                        Text(
                            text = stringResource(Res.string.current_media_unavailable),
                            style = COUITheme.textStyles.bodyM,
                            color = COUITheme.colorScheme.labelSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                Modifier.size(76.dp).clip(RoundedCornerShape(14.dp))
                                    .background(COUITheme.colorScheme.labelTertiary.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (artwork != null) {
                                    Image(
                                        bitmap = artwork,
                                        contentDescription = null,
                                        modifier = Modifier.matchParentSize(),
                                        contentScale = ContentScale.Crop,
                                    )
                                } else {
                                    Text(
                                        text = "♪",
                                        style = COUITheme.textStyles.displayS,
                                        color = COUITheme.colorScheme.primary,
                                    )
                                }
                            }
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = snapshot?.title?.takeIf { it.isNotBlank() }
                                        ?: stringResource(Res.string.current_media_no_track),
                                    style = COUITheme.textStyles.headlineXS.copy(fontWeight = FontWeight.SemiBold),
                                    color = COUITheme.colorScheme.labelPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = snapshot?.artist?.takeIf { it.isNotBlank() }
                                        ?: stringResource(Res.string.current_media_unknown_artist),
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.labelSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentMediaAccessPlaceholder(onOpenSettings: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(Res.string.current_media_access_required),
            style = COUITheme.textStyles.bodyM,
            color = COUITheme.colorScheme.labelPrimary,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onOpenSettings,
            minWidth = 0.dp,
            minHeight = 34.dp,
            cornerRadius = 17.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
            colors = ButtonDefaults.buttonColors(
                color = COUITheme.colorScheme.primary.copy(alpha = 0.12f),
                contentColor = COUITheme.colorScheme.primary,
            ),
        ) {
            Text(stringResource(Res.string.current_media_open_settings), style = COUITheme.textStyles.bodyS)
        }
    }
}

@Composable
private fun DeviceGaugeLightBar(
    activeLights: Set<Int>,
    modifier: Modifier = Modifier,
) {
    val dark = COUITheme.colorScheme.isDark
    val green = if (dark) GAUGE_LAMP_GREEN_DARK else GAUGE_LAMP_GREEN_LIGHT
    val blue = if (dark) GAUGE_LAMP_BLUE_DARK else GAUGE_LAMP_BLUE_LIGHT
    val red = if (dark) GAUGE_LAMP_RED_DARK else GAUGE_LAMP_RED_LIGHT
    val lamps = listOf(
        Triple(1, stringResource(Res.string.device_parity_cg_light_left), green),
        Triple(8, stringResource(Res.string.device_parity_cg_light_low), green),
        Triple(4, stringResource(Res.string.device_parity_cg_light_high), blue),
        Triple(3, stringResource(Res.string.device_parity_cg_light_hazard), red),
        Triple(2, stringResource(Res.string.device_parity_cg_light_right), green),
    )
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lamps.forEach { (code, label, accent) ->
            val on = code in activeLights
            val bg = if (on) accent.copy(alpha = if (dark) 0.26f else 0.16f)
                else COUITheme.colorScheme.labelTertiary.copy(alpha = 0.10f)
            val fg = if (on) accent else COUITheme.colorScheme.labelTertiary.copy(alpha = 0.60f)
            Box(
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(bg)
                    .padding(vertical = 6.dp, horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = COUITheme.textStyles.bodyXS.copy(
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

private class BoostState(
    val active: Boolean,
    val holding: Boolean,
    val triggerId: Int,
    val peakPowerW: Double,
    val onFinished: () -> Unit,
)

/**
 * Detects rapid power ramp-up sustained above boostThresholdW (default 5000 W / 5 kW)
 * and triggers the selected fullscreen Boost animation with cooldown to avoid flicker.
 */
@Composable
private fun rememberDeviceGaugeBoostState(
    powerW: Double?,
    boostThresholdW: Double,
    boostStyle: String,
): BoostState {
    val haptic = rememberCouiHaptic()
    var active by remember { mutableStateOf(false) }
    var holding by remember { mutableStateOf(false) }
    var triggerId by remember { mutableStateOf(0) }
    var peakPowerW by remember { mutableStateOf(0.0) }
    val history = remember { ArrayDeque<Pair<Long, Double>>() }
    var highSinceMs by remember { mutableStateOf(0L) }
    var lastTriggeredMs by remember { mutableStateOf(0L) }
    var sampleClock by remember { mutableStateOf(0L) }

    LaunchedEffect(powerW, boostThresholdW, boostStyle) {
        if (boostStyle == "off") {
            active = false
            holding = false
            highSinceMs = 0L
            return@LaunchedEffect
        }
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        sampleClock = now
        val p = powerW?.takeIf { it.isFinite() } ?: run {
            highSinceMs = 0L
            holding = false
            return@LaunchedEffect
        }
        history.addLast(now to p)
        while (history.isNotEmpty() && now - history.first().first > 1_400L) {
            history.removeFirst()
        }
        if (active && p > peakPowerW) peakPowerW = p

        val releaseThreshold = boostThresholdW * 0.85
        val minRampW = maxOf(800.0, boostThresholdW * 0.20)
        if (p >= boostThresholdW) {
            if (highSinceMs == 0L) highSinceMs = now
            val sustainedMs = now - highSinceMs
            val minRecent = history.minOfOrNull { it.second } ?: p
            val rampW = p - minRecent
            val cooledDown = now - lastTriggeredMs >= 6_000L
            if (!active && cooledDown && sustainedMs >= 450L && rampW >= minRampW) {
                active = true
                holding = boostStyle == "sustained"
                triggerId += 1
                peakPowerW = p
                lastTriggeredMs = now
                haptic(CouiHapticEffect.Switch)
            } else if (active && boostStyle == "sustained") {
                holding = true
            }
        } else if (p < releaseThreshold) {
            highSinceMs = 0L
            holding = false
        }
    }
    @Suppress("UNUSED_VARIABLE") val ignored = sampleClock
    return BoostState(active, holding, triggerId, peakPowerW) {
        active = false
        holding = false
    }
}

@Composable
private fun DeviceGaugeSpeedDial(
    value: String,
    hasSpeed: Boolean,
    powerW: Double?,
    maxPowerW: Double,
    maxInputPowerW: Double,
    boosting: Boolean,
) {
    val track = COUITheme.colorScheme.labelTertiary.copy(alpha = 0.18f)
    val primary = COUITheme.colorScheme.primary
    val regenColor = if (COUITheme.colorScheme.isDark) GAUGE_LAMP_GREEN_DARK else GAUGE_LAMP_GREEN_LIGHT
    val isRegen = powerW != null && powerW < -50.0
    val targetFraction = when {
        powerW == null || !powerW.isFinite() -> 0f
        isRegen -> (abs(powerW) / maxInputPowerW).coerceIn(0.0, 1.0).toFloat()
        else -> (powerW / maxPowerW).coerceIn(0.0, 1.0).toFloat()
    }
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "power_arc",
    )
    val arcColor = when {
        isRegen -> regenColor
        boosting || animatedFraction >= 0.85f -> Color(0xFFFF3B30)
        animatedFraction >= 0.60f -> Color(0xFFFF9500)
        else -> primary
    }
    val powerLabel = powerW?.takeIf { it.isFinite() }?.let {
        val kw = androidDeviceNumber(it / 1000.0, 1)
        val maxKw = androidDeviceNumber((if (isRegen) maxInputPowerW else maxPowerW) / 1000.0, 1)
        "$kw / $maxKw kW"
    }
    // 240-deg power arc spanning 150..390 deg drawn inside a strict square so it stays a true circle.
    Box(Modifier.fillMaxWidth().height(178.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 7.5.dp.toPx()
            val diameter = minOf(size.width - stroke * 2f, 192.dp.toPx())
            val left = (size.width - diameter) / 2f
            val top = ((size.height - diameter * 0.78f) / 2f).coerceAtLeast(stroke / 2f)
            val arc = Size(diameter, diameter)
            drawArc(track, 150f, 240f, false, Offset(left, top), arc, style = Stroke(stroke, cap = StrokeCap.Round))
            if (animatedFraction > 0.004f) {
                val sweep = 240f * animatedFraction
                if (isRegen) {
                    drawArc(regenColor, 390f, -sweep, false, Offset(left, top), arc, style = Stroke(stroke, cap = StrokeCap.Round))
                } else {
                    val brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF00D2FF), arcColor, if (animatedFraction >= 0.72f) Color(0xFFFF2D55) else arcColor),
                        start = Offset(left, top + diameter),
                        end = Offset(left + diameter, top),
                    )
                    drawArc(brush, 150f, sweep, false, Offset(left, top), arc, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.offset(y = 14.dp)) {
            Text(
                text = value,
                style = COUITheme.textStyles.bodyM.copy(
                    fontSize = if (hasSpeed) 58.sp else 34.sp,
                    lineHeight = if (hasSpeed) 64.sp else 40.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (boosting) Color(0xFFFF5E3A) else if (hasSpeed) primary else COUITheme.colorScheme.labelSecondary,
            )
            Text(
                text = stringResource(Res.string.device_parity_cg_speed_unit),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.padding(top = 1.dp),
            )
            if (powerLabel != null) {
                Text(
                    text = powerLabel,
                    style = COUITheme.textStyles.bodyXS.copy(fontWeight = FontWeight.Medium),
                    color = if (isRegen) regenColor else COUITheme.colorScheme.labelTertiary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * Fullscreen EV Boost overlay (inspired by Xiaomi SU7 Boost / Zeekr FR launch mode):
 * - Radial warp speed lines accelerating outward from center
 * - Four-edge pulsing plasma glow border
 * - Initial anamorphic horizontal lens flare burst
 * - Floating translucent BOOST energy badge + live peak kW
 * Non-interactive (pass-through) so the rider is never blocked.
 */
@Composable

private fun DeviceGaugeTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    rawValue: String? = null,
) {
    var rawHeld by remember(label) { mutableStateOf(false) }
    val gesture = if (rawValue == null) Modifier else Modifier.pointerInput(label) {
        detectTapGestures(
            onLongPress = { rawHeld = true },
            onPress = {
                try { tryAwaitRelease() } finally { rawHeld = false }
            },
        )
    }
    Column(
        modifier = modifier.then(gesture).padding(horizontal = 4.dp, vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = if (rawHeld) stringResource(Res.string.device_parity_cg_raw_value) else label,
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = if (rawHeld) rawValue ?: value else value,
            style = COUITheme.textStyles.bodyM.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
            color = COUITheme.colorScheme.labelPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DeviceGaugeTireSlot(
    label: String,
    pressure: String,
    temperature: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = label,
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
            )
            Text(
                text = temperature,
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelTertiary,
            )
        }
        Text(
            text = pressure,
            style = COUITheme.textStyles.bodyM.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
            color = COUITheme.colorScheme.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun AndroidDeviceGaugeSettingsPage(onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    val themePreferences = LocalCouiThemePreferences.current
    val updateThemePreferences = LocalCouiThemePreferencesUpdater.current
    var formulaShown by remember { mutableStateOf(false) }
    var formula by remember { mutableStateOf(AndroidDeviceGaugeFormula.DEFAULT_POWER_FORMULA) }
    val validFormula = remember(formula) { AndroidDeviceGaugeFormula.isValidFormula(formula) }
    var maxPowerShown by remember { mutableStateOf(false) }
    var maxPowerInput by remember { mutableStateOf(host.maxPowerW.toString()) }
    val validMaxPower = remember(maxPowerInput) { maxPowerInput.trim().toIntOrNull()?.let { it in 500..50_000 } == true }
    var maxInputPowerShown by remember { mutableStateOf(false) }
    var maxInputPowerInput by remember { mutableStateOf(host.maxInputPowerW.toString()) }
    val validMaxInputPower = remember(maxInputPowerInput) { maxInputPowerInput.trim().toIntOrNull()?.let { it in 500..50_000 } == true }
    var boostThresholdShown by remember { mutableStateOf(false) }
    var boostThresholdInput by remember { mutableStateOf(host.boostThresholdW.toString()) }
    val validBoostThreshold = remember(boostThresholdInput) { boostThresholdInput.trim().toIntOrNull()?.let { it in 500..50_000 } == true }
    var previewBoostActive by remember { mutableStateOf(false) }
    var previewBoostId by remember { mutableStateOf(0) }
    Box(modifier.fillMaxSize()) {
    CouiPage(title = stringResource(Res.string.device_parity_cgs_title), onBack = onBack, modifier = Modifier.fillMaxSize(),
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(show = formulaShown, title = stringResource(Res.string.device_parity_cgs_power_formula),
                summary = (if (validFormula) "" else stringResource(Res.string.device_parity_cgs_formula_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_formula_summary) + "\n" + stringResource(Res.string.device_parity_cgs_current_summary),
                onDismissRequest = { formulaShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(value = formula, onValueChange = { formula = it.take(AndroidDeviceGaugeFormula.MAX_FORMULA_LENGTH) },
                            title = stringResource(Res.string.device_parity_cgs_power_formula), hint = AndroidDeviceGaugeFormula.DEFAULT_POWER_FORMULA, maxCount = AndroidDeviceGaugeFormula.MAX_FORMULA_LENGTH)
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { formulaShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validFormula, recommended = true) {
                        formulaShown = false; feedback.host(DeviceHostAction.GaugeFormula, mapOf("formula" to formula))
                    })
            }
            CouiOverlayDialog(show = maxPowerShown, title = stringResource(Res.string.device_parity_cgs_max_power),
                summary = (if (validMaxPower) "" else stringResource(Res.string.device_parity_cgs_max_power_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_max_power_summary),
                onDismissRequest = { maxPowerShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(
                            value = maxPowerInput,
                            onValueChange = { maxPowerInput = it.filter(Char::isDigit).take(5) },
                            title = stringResource(Res.string.device_parity_cgs_max_power),
                            hint = "8000",
                            maxCount = 5,
                        )
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { maxPowerShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validMaxPower, recommended = true) {
                        maxPowerShown = false
                        feedback.host(DeviceHostAction.GaugeMaxPower, mapOf("watts" to maxPowerInput.trim()))
                    })
            }
            CouiOverlayDialog(show = maxInputPowerShown, title = stringResource(Res.string.device_parity_cgs_input_power),
                summary = (if (validMaxInputPower) "" else stringResource(Res.string.device_parity_cgs_max_power_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_input_power_summary),
                onDismissRequest = { maxInputPowerShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(
                            value = maxInputPowerInput,
                            onValueChange = { maxInputPowerInput = it.filter(Char::isDigit).take(5) },
                            title = stringResource(Res.string.device_parity_cgs_input_power),
                            hint = "4000",
                            maxCount = 5,
                        )
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { maxInputPowerShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validMaxInputPower, recommended = true) {
                        maxInputPowerShown = false
                        feedback.host(DeviceHostAction.GaugeMaxInputPower, mapOf("watts" to maxInputPowerInput.trim()))
                    })
            }
            CouiOverlayDialog(show = boostThresholdShown, title = stringResource(Res.string.device_parity_cgs_boost_threshold),
                summary = (if (validBoostThreshold) "" else stringResource(Res.string.device_parity_cgs_max_power_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_boost_threshold_summary),
                onDismissRequest = { boostThresholdShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(
                            value = boostThresholdInput,
                            onValueChange = { boostThresholdInput = it.filter(Char::isDigit).take(5) },
                            title = stringResource(Res.string.device_parity_cgs_boost_threshold),
                            hint = "5000",
                            maxCount = 5,
                        )
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { boostThresholdShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validBoostThreshold, recommended = true) {
                        boostThresholdShown = false
                        feedback.host(DeviceHostAction.GaugeBoostThreshold, mapOf("watts" to boostThresholdInput.trim()))
                    })
            }
        }) {
        item("speed") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cgs_speed_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        val gpsModes = listOf("off", "above_45", "always")
                        val gpsLabels = listOf(
                            stringResource(Res.string.device_parity_cgs_gps_mode_off),
                            stringResource(Res.string.device_parity_cgs_gps_mode_above_45),
                            stringResource(Res.string.device_parity_cgs_gps_mode_always),
                        )
                        val selectedIdx = gpsModes.indexOf(host.gpsMode).takeIf { it >= 0 } ?: 0
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.device_parity_cgs_gps_above_45),
                            summary = stringResource(Res.string.device_parity_cgs_gps_summary),
                            items = gpsLabels,
                            selectedIndex = selectedIdx,
                            onSelectedIndexChange = { index ->
                                val mode = gpsModes.getOrElse(index) { "off" }
                                feedback.host(DeviceHostAction.GaugeGps, mapOf("mode" to mode))
                            },
                        )
                    }
                    if (host.gpsPermissionDenied) item { BasicComponent(summary = stringResource(Res.string.device_acceptance_cgs_gps_permission_denied)) }
                }
            }
        }
        item("power") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cgs_power_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.device_parity_cgs_max_power),
                            summary = host.maxPowerW.toString() + " W",
                            onClick = { maxPowerInput = host.maxPowerW.toString(); maxPowerShown = true },
                        )
                    }
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.device_parity_cgs_input_power),
                            summary = host.maxInputPowerW.toString() + " W",
                            onClick = { maxInputPowerInput = host.maxInputPowerW.toString(); maxInputPowerShown = true },
                        )
                    }
                    item {
                        val boostStyles = listOf("warp", "aurora", "sustained", "off")
                        val boostLabels = listOf(
                            stringResource(Res.string.device_parity_cgs_boost_warp),
                            stringResource(Res.string.device_parity_cgs_boost_aurora),
                            stringResource(Res.string.device_parity_cgs_boost_sustained),
                            stringResource(Res.string.device_parity_cgs_boost_off),
                        )
                        val selectedStyle = boostStyles.indexOf(host.boostStyle).takeIf { it >= 0 } ?: 0
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.device_parity_cgs_boost_style),
                            summary = stringResource(Res.string.device_parity_cgs_boost_style_summary),
                            items = boostLabels,
                            selectedIndex = selectedStyle,
                            onSelectedIndexChange = { idx ->
                                feedback.host(DeviceHostAction.GaugeBoostStyle, mapOf("style" to boostStyles.getOrElse(idx) { "warp" }))
                            },
                        )
                    }
                    item {
                        val kwText = androidDeviceNumber(host.boostThresholdW / 1000.0, 1, "kW")
                        ArrowPreference(
                            title = stringResource(Res.string.device_parity_cgs_boost_threshold),
                            summary = host.boostThresholdW.toString() + " W (" + kwText + ")",
                            onClick = { boostThresholdInput = host.boostThresholdW.toString(); boostThresholdShown = true },
                        )
                    }
                    if (host.boostStyle != "off") {
                        item {
                            ArrowPreference(
                                title = stringResource(Res.string.device_parity_cgs_boost_preview),
                                onClick = {
                                    previewBoostId += 1
                                    previewBoostActive = true
                                },
                            )
                        }
                    }
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.device_parity_cgs_power_formula),
                            onClick = { formula = host.powerFormula.ifBlank { AndroidDeviceGaugeFormula.DEFAULT_POWER_FORMULA }; formulaShown = true },
                        )
                    }
                }
            }
        }
        item("music") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cgs_music_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        SwitchPreference(
                            title = stringResource(Res.string.device_parity_cgs_music_card_visible),
                            summary = stringResource(Res.string.device_parity_cgs_music_card_visible_summary),
                            checked = themePreferences.musicCardVisible,
                            onCheckedChange = { checked ->
                                updateThemePreferences(themePreferences.copy(musicCardVisible = checked))
                            },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = stringResource(Res.string.device_parity_cgs_media_artwork_background),
                            summary = stringResource(Res.string.device_parity_cgs_media_artwork_background_summary),
                            checked = themePreferences.currentMediaArtworkBackgroundEnabled,
                            onCheckedChange = { checked ->
                                updateThemePreferences(themePreferences.copy(currentMediaArtworkBackgroundEnabled = checked))
                            },
                        )
                    }
                }
            }
        }
        item("external") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { ArrowPreference(title = stringResource(Res.string.device_parity_cgs_external_devices),
                    summary = stringResource(Res.string.device_parity_cgs_external_summary), onClick = { onOpen("external_devices") }) } }
            }
        }
    }
    if (previewBoostActive && host.boostStyle != "off") {
        DeviceGaugeBoostOverlay(
            style = host.boostStyle,
            triggerId = previewBoostId,
            metrics = BoostHudMetrics(
                powerW = host.boostThresholdW.toDouble(),
                maxPowerW = host.maxPowerW.coerceIn(500, 50_000).toDouble(),
                preview = true,
            ),
            holding = false,
            onFinished = { previewBoostActive = false },
        )
    }
    }
}