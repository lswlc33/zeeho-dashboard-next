package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.runtime.saveable.rememberSaveable
import kotlin.time.Clock
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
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

/** The dial and Android Live Update render the same snapshot, including the BMS fallback. */
public class GaugeReadings(private val host: DeviceHostSnapshot) {
    public fun metric(key: String): Double? = (host.gauge[key] as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)
    public val speed: String? = metric("speedKph")?.let { androidDeviceNumber(it, 0) }
    public val gps: Boolean = host.gauge["gps"] == JsonPrimitive(true)
    public val soc: String = androidDeviceNumber(metric("socPercent"), 0, "%")
    public val temperature: String = androidDeviceNumber(metric("tempC"), 1, "°C")
    public val frontPressure: String = androidDeviceNumber(metric("tireKpaA")?.div(100), 2, "bar")
    public val rearPressure: String = androidDeviceNumber(metric("tireKpaB")?.div(100), 2, "bar")
    public val frontTemperature: String = androidDeviceNumber(metric("tireTempCA"), 1, "°C")
    public val rearTemperature: String = androidDeviceNumber(metric("tireTempCB"), 1, "°C")

    private val vehiclePower = metric("powerDeltaRaw")?.plus(1500)?.let { AndroidDeviceGaugeFormula.evaluate(host.powerFormula, it) }
    private val vehicleVoltage = metric("voltageV")
    private val vehicleCurrent = AndroidDeviceGaugeFormula.currentAmps(vehiclePower, vehicleVoltage)
    private val bms = host.external.takeIf { vehicleCurrent == null && it.connected && !it.stale && it.current != null }
    public val current: Double? = vehicleCurrent ?: bms?.current
    public val voltage: Double? = if (bms != null) bms.voltage else vehicleVoltage
    public val power: Double? = if (bms != null) bms.power else vehiclePower
    public val voltageText: String = androidDeviceNumber(voltage, 1, "V")
    public val currentText: String = androidDeviceNumber(current, 1, "A")
    public val powerText: String = androidDeviceNumber(power, 0, "W")

    public enum class Mode { Eco, Sport, Street, Assist }
    private val raw = metric("modeRaw")?.toInt()?.takeIf {
        it == 15 || (it in 0..0x33 && it and 0x0C == 0 && it and 3 != 1)
    }
    public val gear: String? = when (raw?.and(3)) {
        0 -> "H"
        2 -> "P"
        else -> null
    }
    public val mode: Mode? = raw?.let { if (it == 15) Mode.Street else Mode.entries[it ushr 4] }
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
    val unknown = stringResource(Res.string.device_parity_unknown)
    val host = deviceHostSnapshot()
    val live = host.gauge
    val readings = GaugeReadings(host)
    fun metric(key: String) = readings.metric(key)
    val linked = live["connected"] == JsonPrimitive(true)
    val busy = live["busy"] == JsonPrimitive(true)
    val connState = live.text("state")
    val connReason = live.text("reason")
    val connecting = !linked && (busy || connState in setOf("connecting", "reconnecting", "authenticating", "subscribing"))
    val activeLights = rememberStableGaugeLights(metric("lightRaw"))
    val isGen3Meter = remember(state?.vehicle?.raw) { meterInductiveGeneration(null, state?.vehicle?.raw) == 3 }
    var showGen3UnsupportedDialog by remember(isGen3Meter) { mutableStateOf(isGen3Meter) }
    // Seamless auto-connect on entry and quiet exponential auto-reconnect; only surface a
    // top-bar Reconnect action after prolonged connection failure (or manual recovery needed).
    var reconnectAttempts by remember { mutableStateOf(0) }
    var showReconnect by remember { mutableStateOf(false) }
    var manualTrigger by remember { mutableStateOf(0) }
    var lastResultCode by remember { mutableStateOf("") }
    val gaugeReason = connReason.ifBlank { lastResultCode }
    val bluetoothOff = gaugeReason in setOf("BLUETOOTH_REQUIRED", "bluetooth_disabled")
    val permissionMissing = gaugeReason in setOf("PERMISSION_REQUIRED", "permission_denied")
    val locationOff = gaugeReason in setOf("LOCATION_REQUIRED", "location_disabled")
    val gaugeTitle = when {
        connecting -> Res.string.device_parity_cg_connecting
        bluetoothOff -> Res.string.device_parity_cg_bluetooth_off
        permissionMissing -> Res.string.device_parity_cg_permission_missing
        locationOff -> Res.string.device_parity_cg_location_off
        else -> Res.string.device_parity_cg_title
    }
    val reconnectLabel = when {
        permissionMissing -> Res.string.device_parity_cg_action_grant
        bluetoothOff || locationOff -> Res.string.device_parity_cg_action_enable
        else -> Res.string.device_parity_cg_reconnect
    }
    val hostSession = LocalDeviceHostSession.current
    val iosGauge = LocalAppHostCapabilities.current.platform == AppHostPlatform.Ios
    val androidGauge = LocalAppHostCapabilities.current.androidSystem && !isGen3Meter && hostSession != null
    val visit = LocalGaugeVisit.current
    var showExit by remember(linked, visit) { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    fun leave() {
        leaving = true
        showExit = false
        hostSession?.close()
        onBack()
    }
    fun back() {
        if (!androidGauge) { onBack(); return }
        if (leaving) return
        if (!linked || !hostSession.gaugeNotificationVisible()) { leave(); return }
        showExit = !showExit
    }
    LaunchedEffect(host.foreground) {
        if (host.foreground && showExit && hostSession?.gaugeNotificationVisible() != true) showExit = false
    }
    val registerBack = LocalRideBackHandler.current
    val latestBack by rememberUpdatedState { back() }
    DisposableEffect(hostSession, androidGauge, registerBack) {
        if (androidGauge) registerBack { latestBack() }
        onDispose { if (androidGauge) registerBack(null) }
    }
    var handledTrigger by remember { mutableIntStateOf(0) }
    // iOS suspends through authorization and GATT setup. Progress and permission-sheet
    // focus changes must not cancel the command that produced them.
    val progressKey = if (iosGauge) null else Triple(busy, connState, host.foreground)
    LaunchedEffect(hostSession, linked, progressKey, manualTrigger, isGen3Meter, leaving) {
        if (isGen3Meter || leaving || hostSession == null) return@LaunchedEffect
        if (iosGauge) hostSession.state.first { it.foreground } else if (!host.foreground) return@LaunchedEffect
        if (linked) {
            reconnectAttempts = 0
            showReconnect = false
            return@LaunchedEffect
        }
        if (busy) return@LaunchedEffect
        // The Android runtime keeps both retry tiers alive without a composed page.
        if (androidGauge && live.isNotEmpty() && handledTrigger == manualTrigger) {
            if (live["needsUser"] == JsonPrimitive(true) || bluetoothOff || locationOff) showReconnect = true
            return@LaunchedEffect
        }
        val waitMs = when (reconnectAttempts) {
            0 -> 0L
            1 -> 2_500L
            2 -> 4_500L
            else -> 8_000L
        }
        if (waitMs > 0L) kotlinx.coroutines.delay(waitMs)
        val silent = manualTrigger == handledTrigger
        handledTrigger = manualTrigger
        val result = runCatching {
            hostSession.perform(DeviceHostCommand(DeviceHostAction.GaugeConnect, if (silent) mapOf("silent" to "true") else emptyMap()))
        }.getOrNull()
        currentCoroutineContext().ensureActive()
        lastResultCode = result?.code.orEmpty()
        if (iosGauge) {
            showReconnect = result?.acknowledged != true
            return@LaunchedEffect
        }
        reconnectAttempts += 1
        val needsManual = result?.code in setOf("PERMISSION_REQUIRED", "BLUETOOTH_REQUIRED", "LOCATION_REQUIRED") ||
            connReason in setOf("PERMISSION_REQUIRED", "BLUETOOTH_REQUIRED", "authorization_expired")
        if (needsManual || reconnectAttempts >= 3) {
            showReconnect = true
        }
    }
    LaunchedEffect(linked, isGen3Meter) {
        if (iosGauge || linked || isGen3Meter) return@LaunchedEffect
        kotlinx.coroutines.delay(18_000L)
        if (!linked) showReconnect = true
    }
    val modeName = stringResource(when (readings.mode) {
        GaugeReadings.Mode.Eco -> Res.string.device_wiring_mode_eco
        GaugeReadings.Mode.Sport -> Res.string.device_wiring_mode_sport
        GaugeReadings.Mode.Street -> Res.string.device_wiring_mode_street
        GaugeReadings.Mode.Assist -> Res.string.device_wiring_mode_assist
        null -> Res.string.device_parity_unknown
    })
    val current = readings.current
    val voltage = readings.voltage
    val power = readings.power
    val showEffect = host.boostStyle != AndroidDeviceGaugeFormula.BOOST_STYLE_OFF
    val nitroActive = host.foreground && readings.gear == null && (showEffect || host.nitroTimerEnabled) &&
        rememberDeviceGaugeBoostActive(current, host.boostThresholdA)
    val boosting = nitroActive && showEffect
    val haptic = rememberCouiHaptic()
    LaunchedEffect(boosting) { if (boosting) haptic(CouiHapticEffect.Switch) }
    var cooldownUntilMs by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(nitroActive, host.nitroTimerEnabled) {
        if (!host.nitroTimerEnabled) {
            cooldownUntilMs = 0L
            return@LaunchedEffect
        }
        if (!nitroActive) return@LaunchedEffect
        val now = Clock.System.now().toEpochMilliseconds()
        if (now >= cooldownUntilMs) cooldownUntilMs = now + host.nitroCooldownSeconds * 1000L
    }
    val values = listOf(readings.soc, readings.temperature, modeName, readings.voltageText, readings.currentText, readings.powerText)
    val currentMediaHost = LocalCurrentMediaHostPort.current
    val currentMediaSnapshot by currentMediaHost.snapshot.collectAsState()
    val themePreferences = LocalCouiThemePreferences.current
    val musicCardVisible = themePreferences.musicCardVisible
    var mediaAccessRequired by remember { mutableStateOf(currentMediaHost.accessRequired) }
    var showCurrentMediaAccessDialog by remember(visit) { mutableStateOf(false) }
    var currentMediaAccessPrompted by remember(visit) { mutableStateOf(visit != null) }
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
    CouiPage(title = stringResource(gaugeTitle),
        onBack = ::back, topBarStyle = CouiTopBarStyle.Small,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            val scale = 1f + mediaPulseAmount * 0.004f
            scaleX = scale
            scaleY = scale
        },
        transparentBackground = LocalMediaRootWallpaper.current,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(
                show = showExit,
                title = stringResource(Res.string.device_gauge_exit_title),
                summary = stringResource(Res.string.device_gauge_exit_body),
                onDismissRequest = { showExit = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_gauge_keep)) {
                        hostSession?.keepGaugeNotification()
                        leave()
                    },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_gauge_exit_confirm), recommended = true) {
                        hostSession?.stopGauge()
                        leave()
                    },
                )
            }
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
            if (showReconnect && !linked && !isGen3Meter && (!iosGauge || host.foreground && !busy)) {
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
                        text = stringResource(reconnectLabel),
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
                    Box(Modifier.fillMaxWidth()) {
                        DeviceGaugeSpeedDial(
                            value = readings.speed ?: unknown,
                            hasSpeed = readings.speed != null,
                            gear = readings.gear,
                            currentA = current,
                            voltageV = voltage,
                            powerW = power,
                            maxOutputCurrentA = host.maxOutputCurrentA,
                            maxRegenCurrentA = host.maxRegenCurrentA,
                            boosting = boosting,
                        )
                        if (host.nitroTimerEnabled && host.foreground && !boosting) {
                            GaugeNitroTimer(cooldownUntilMs, Modifier.align(Alignment.BottomEnd))
                        }
                    }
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
                                DeviceGaugeTile(label, value, Modifier.weight(1f), rollOnesDigit = idx == 0, rawValue = raw)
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
                        pressure = readings.frontPressure,
                        temperature = readings.frontTemperature,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier.width(1.dp).height(40.dp)
                            .background(COUITheme.colorScheme.labelTertiary.copy(alpha = 0.16f)),
                    )
                    DeviceGaugeTireSlot(
                        label = stringResource(Res.string.device_parity_cg_tire_rear),
                        pressure = readings.rearPressure,
                        temperature = readings.rearTemperature,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        if (host.external.telemetryDevice != null) item("external") { AndroidDeviceExternalTelemetry(host.external) }
    }
    if (boosting) {
        DeviceGaugeBoostOverlay(
            style = host.boostStyle,
            metrics = BoostHudMetrics(
                speedKph = metric("speedKph"),
                isGps = live["gps"] == JsonPrimitive(true),
                powerW = power,
                currentA = current,
                maxOutputCurrentA = host.maxOutputCurrentA,
                voltageV = voltage,
                socText = values[0],
            ),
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

@Composable
private fun rememberDeviceGaugeBoostActive(currentA: Double?, thresholdA: Int): Boolean {
    if (currentA == null || currentA <= 0.0) return false
    var active by remember(thresholdA) { mutableStateOf(false) }
    val target = currentA >= if (active) (thresholdA - 3).coerceAtLeast(1) else thresholdA
    // Key the timer by the threshold crossing, not by individual samples.
    LaunchedEffect(target, thresholdA) {
        if (target == active) return@LaunchedEffect
        kotlinx.coroutines.delay(if (target) 150L else 120L)
        active = target
    }
    return active
}

@Composable
private fun GaugeNitroTimer(untilMs: Long, modifier: Modifier = Modifier) {
    fun remaining() = (untilMs - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0L)
    var remainingMs by remember(untilMs) { mutableLongStateOf(remaining()) }
    LaunchedEffect(untilMs) {
        while (remainingMs > 0L) withFrameMillis { remainingMs = remaining() }
    }
    val hundredths = (remainingMs + 9) / 10
    val label = if (hundredths == 0L) stringResource(Res.string.device_parity_cgs_nitro_ready)
        else stringResource(Res.string.device_parity_cgs_nitro_cooling,
            (hundredths / 100).toString(), (hundredths % 100).toString().padStart(2, '0'))
    val tint = if (hundredths == 0L) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary
    Text(label, style = COUITheme.textStyles.bodyS.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
        color = tint, maxLines = 1, modifier = modifier.clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
private fun DeviceGaugeSpeedDial(
    value: String,
    hasSpeed: Boolean,
    gear: String?,
    currentA: Double?,
    voltageV: Double?,
    powerW: Double?,
    maxOutputCurrentA: Int,
    maxRegenCurrentA: Int,
    boosting: Boolean,
) {
    val track = COUITheme.colorScheme.labelTertiary.copy(alpha = 0.18f)
    val primary = COUITheme.colorScheme.primary
    val regenColor = if (COUITheme.colorScheme.isDark) GAUGE_LAMP_GREEN_DARK else GAUGE_LAMP_GREEN_LIGHT
    val isRegen = currentA != null && currentA < 0.0
    val limitA = if (isRegen) maxRegenCurrentA else maxOutputCurrentA
    val targetFraction = currentA?.let { (abs(it) / limitA).coerceAtMost(1.0).toFloat() } ?: 0f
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
    val powerLabel = powerW?.let {
        val kw = androidDeviceNumber(it / 1000.0, 1)
        if (voltageV != null && voltageV > 0.0) {
            val maxKw = androidDeviceNumber(voltageV * limitA / 1000.0, 1)
            "$kw / $maxKw kW"
        } else "$kw kW"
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
            val dialStyle = COUITheme.textStyles.bodyM.copy(
                fontSize = 58.sp, lineHeight = 64.sp, fontWeight = FontWeight.SemiBold,
            )
            val gearState = remember { MutableTransitionState<String?>(null) }
            gearState.targetState = gear
            val gearTransition = rememberTransition(gearState, label = "gauge_gear")
            val parked by gearTransition.animateFloat(transitionSpec = { tween(280) }, label = "parked") {
                if (it == null) 0f else 1f
            }
            val speedColor = when {
                !hasSpeed -> COUITheme.colorScheme.labelSecondary
                boosting -> Color(0xFFFF5E3A)
                else -> primary
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RollingMetric(
                    text = value,
                    rollOnesDigit = false,
                    style = dialStyle,
                    color = lerp(speedColor, COUITheme.colorScheme.labelTertiary, parked),
                    modifier = Modifier.layout { measurable, constraints ->
                        val speed = measurable.measure(constraints)
                        val normalSize = if (hasSpeed) 58f else 34f
                        val scale = (normalSize + (24f - normalSize) * parked) / 58f
                        // Anchor near the glyph baseline while the gear slides into place.
                        layout((speed.width * scale).roundToInt(), speed.height) {
                            speed.placeWithLayer(0, 0) {
                                transformOrigin = TransformOrigin(0f, 0.8f)
                                scaleX = scale
                                scaleY = scale
                            }
                        }
                    },
                )
                gearTransition.AnimatedContent(
                    contentAlignment = Alignment.CenterStart,
                    transitionSpec = {
                        val enter = fadeIn(tween(190, delayMillis = 60)) +
                            scaleIn(tween(240, delayMillis = 40), initialScale = 0.78f) +
                            slideInHorizontally(tween(240, delayMillis = 40)) { it / 4 }
                        val exit = fadeOut(tween(140)) + scaleOut(tween(180), targetScale = 0.78f)
                        (enter togetherWith exit).using(SizeTransform(clip = false) { _, _ -> tween(280) })
                    },
                ) { letter ->
                    if (letter != null) {
                        Text(
                            text = letter,
                            style = dialStyle,
                            color = primary,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
            Text(
                text = stringResource(Res.string.device_parity_cg_speed_unit),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.padding(top = 1.dp),
            )
            if (powerLabel != null) {
                RollingMetric(
                    text = powerLabel,
                    rollOnesDigit = false,
                    style = COUITheme.textStyles.bodyXS.copy(fontWeight = FontWeight.Medium),
                    color = if (isRegen) regenColor else COUITheme.colorScheme.labelTertiary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun DeviceGaugeTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    rollOnesDigit: Boolean,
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
        val style = COUITheme.textStyles.bodyM.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        if (rawValue != null) {
            Text(if (rawHeld) rawValue else value, style = style, color = COUITheme.colorScheme.labelPrimary,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            RollingMetric(value, style = style, color = COUITheme.colorScheme.labelPrimary,
                textAlign = TextAlign.Center, rollOnesDigit = rollOnesDigit)
        }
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
            RollingMetric(
                text = temperature,
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelTertiary,
            )
        }
        RollingMetric(
            text = pressure,
            style = COUITheme.textStyles.bodyM.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
            color = COUITheme.colorScheme.labelPrimary,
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
    var maxOutputCurrentShown by remember { mutableStateOf(false) }
    var maxOutputCurrentInput by remember { mutableStateOf(host.maxOutputCurrentA.toString()) }
    val validMaxOutputCurrent = remember(maxOutputCurrentInput) { maxOutputCurrentInput.trim().toIntOrNull()?.let { it in AndroidDeviceGaugeFormula.CURRENT_RANGE_A } == true }
    var maxRegenCurrentShown by remember { mutableStateOf(false) }
    var maxRegenCurrentInput by remember { mutableStateOf(host.maxRegenCurrentA.toString()) }
    val validMaxRegenCurrent = remember(maxRegenCurrentInput) { maxRegenCurrentInput.trim().toIntOrNull()?.let { it in AndroidDeviceGaugeFormula.CURRENT_RANGE_A } == true }
    var boostThresholdShown by remember { mutableStateOf(false) }
    var boostThresholdInput by remember { mutableStateOf(host.boostThresholdA.toString()) }
    val validBoostThreshold = remember(boostThresholdInput) { boostThresholdInput.trim().toIntOrNull()?.let { it in AndroidDeviceGaugeFormula.CURRENT_RANGE_A } == true }
    var nitroCooldownShown by remember { mutableStateOf(false) }
    var nitroCooldownInput by remember { mutableStateOf(host.nitroCooldownSeconds.toString()) }
    val validNitroCooldown = remember(nitroCooldownInput) { nitroCooldownInput.trim().toIntOrNull()?.let { it in AndroidDeviceGaugeFormula.NITRO_COOLDOWN_RANGE_SECONDS } == true }
    var previewBoostActive by remember { mutableStateOf(false) }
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
            CouiOverlayDialog(show = maxOutputCurrentShown, title = stringResource(Res.string.device_parity_cgs_max_current),
                summary = (if (validMaxOutputCurrent) "" else stringResource(Res.string.device_parity_cgs_max_current_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_max_current_summary),
                onDismissRequest = { maxOutputCurrentShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(
                            value = maxOutputCurrentInput,
                            onValueChange = { maxOutputCurrentInput = it.filter(Char::isDigit).take(5) },
                            title = stringResource(Res.string.device_parity_cgs_max_current),
                            hint = AndroidDeviceGaugeFormula.DEFAULT_MAX_OUTPUT_CURRENT_A.toString(),
                            maxCount = 5,
                        )
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { maxOutputCurrentShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validMaxOutputCurrent, recommended = true) {
                        maxOutputCurrentShown = false
                        feedback.host(DeviceHostAction.GaugeMaxOutputCurrent, mapOf("amps" to maxOutputCurrentInput.trim()))
                    })
            }
            CouiOverlayDialog(show = maxRegenCurrentShown, title = stringResource(Res.string.device_parity_cgs_regen_current),
                summary = (if (validMaxRegenCurrent) "" else stringResource(Res.string.device_parity_cgs_max_current_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_regen_current_summary),
                onDismissRequest = { maxRegenCurrentShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(
                            value = maxRegenCurrentInput,
                            onValueChange = { maxRegenCurrentInput = it.filter(Char::isDigit).take(5) },
                            title = stringResource(Res.string.device_parity_cgs_regen_current),
                            hint = AndroidDeviceGaugeFormula.DEFAULT_MAX_REGEN_CURRENT_A.toString(),
                            maxCount = 5,
                        )
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { maxRegenCurrentShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validMaxRegenCurrent, recommended = true) {
                        maxRegenCurrentShown = false
                        feedback.host(DeviceHostAction.GaugeMaxRegenCurrent, mapOf("amps" to maxRegenCurrentInput.trim()))
                    })
            }
            CouiOverlayDialog(show = nitroCooldownShown, title = stringResource(Res.string.device_parity_cgs_nitro_cooldown),
                summary = (if (validNitroCooldown) "" else stringResource(Res.string.device_parity_cgs_nitro_cooldown_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_nitro_cooldown_summary),
                onDismissRequest = { nitroCooldownShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(value = nitroCooldownInput,
                            onValueChange = { nitroCooldownInput = it.filter(Char::isDigit).take(3) },
                            title = stringResource(Res.string.device_parity_cgs_nitro_cooldown),
                            hint = AndroidDeviceGaugeFormula.DEFAULT_NITRO_COOLDOWN_SECONDS.toString(), maxCount = 3)
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { nitroCooldownShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validNitroCooldown, recommended = true) {
                        nitroCooldownShown = false
                        feedback.host(DeviceHostAction.GaugeNitroCooldown, mapOf("seconds" to nitroCooldownInput.trim()))
                    })
            }
            CouiOverlayDialog(show = boostThresholdShown, title = stringResource(Res.string.device_parity_cgs_boost_threshold),
                summary = (if (validBoostThreshold) "" else stringResource(Res.string.device_parity_cgs_max_current_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_boost_threshold_summary),
                onDismissRequest = { boostThresholdShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(
                            value = boostThresholdInput,
                            onValueChange = { boostThresholdInput = it.filter(Char::isDigit).take(5) },
                            title = stringResource(Res.string.device_parity_cgs_boost_threshold),
                            hint = AndroidDeviceGaugeFormula.DEFAULT_BOOST_THRESHOLD_A.toString(),
                            maxCount = 5,
                        )
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { boostThresholdShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validBoostThreshold, recommended = true) {
                        boostThresholdShown = false
                        feedback.host(DeviceHostAction.GaugeBoostThreshold, mapOf("amps" to boostThresholdInput.trim()))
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
                            title = stringResource(Res.string.device_parity_cgs_max_current),
                            summary = host.maxOutputCurrentA.toString() + " A",
                            onClick = { maxOutputCurrentInput = host.maxOutputCurrentA.toString(); maxOutputCurrentShown = true },
                        )
                    }
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.device_parity_cgs_regen_current),
                            summary = host.maxRegenCurrentA.toString() + " A",
                            onClick = { maxRegenCurrentInput = host.maxRegenCurrentA.toString(); maxRegenCurrentShown = true },
                        )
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
        item("nitro") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cgs_nitro_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.device_parity_cgs_boost_threshold),
                            summary = host.boostThresholdA.toString() + " A",
                            onClick = { boostThresholdInput = host.boostThresholdA.toString(); boostThresholdShown = true },
                        )
                    }
                    item {
                        SwitchPreference(
                            title = stringResource(Res.string.device_parity_cgs_nitro_timer),
                            summary = stringResource(Res.string.device_parity_cgs_nitro_timer_summary),
                            checked = host.nitroTimerEnabled,
                            onCheckedChange = { enabled ->
                                feedback.host(DeviceHostAction.GaugeNitroTimer, mapOf("enabled" to enabled.toString()))
                            },
                        )
                    }
                    item {
                        ArrowPreference(
                            title = stringResource(Res.string.device_parity_cgs_nitro_cooldown),
                            summary = host.nitroCooldownSeconds.toString() + " s",
                            onClick = { nitroCooldownInput = host.nitroCooldownSeconds.toString(); nitroCooldownShown = true },
                        )
                    }
                    item {
                        val boostStyles = listOf("sustained", "aurora", "warp", "off")
                        val boostLabels = listOf(
                            stringResource(Res.string.device_parity_cgs_boost_sustained),
                            stringResource(Res.string.device_parity_cgs_boost_aurora),
                            stringResource(Res.string.device_parity_cgs_boost_warp),
                            stringResource(Res.string.device_parity_cgs_boost_off),
                        )
                        val selectedStyle = boostStyles.indexOf(host.boostStyle).takeIf { it >= 0 } ?: 0
                        OverlayDropdownPreference(
                            title = stringResource(Res.string.device_parity_cgs_boost_style),
                            summary = stringResource(Res.string.device_parity_cgs_boost_style_summary),
                            items = boostLabels,
                            selectedIndex = selectedStyle,
                            onSelectedIndexChange = { idx ->
                                feedback.host(DeviceHostAction.GaugeBoostStyle, mapOf("style" to boostStyles[idx]))
                            },
                        )
                    }
                    if (host.boostStyle != "off") {
                        item {
                            ArrowPreference(
                                title = stringResource(Res.string.device_parity_cgs_boost_preview),
                                onClick = { previewBoostActive = true },
                            )
                        }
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
            metrics = BoostHudMetrics(
                currentA = host.boostThresholdA.toDouble(),
                maxOutputCurrentA = host.maxOutputCurrentA,
                voltageV = 82.4,
            ),
            onPreviewFinished = { previewBoostActive = false },
        )
    }
    }
}