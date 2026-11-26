package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.cast.CastP2pLink
import io.github.lswlc33.zeehowebnext.cast.CastProfile
import io.github.lswlc33.zeehowebnext.cast.CastService
import io.github.lswlc33.zeehowebnext.cast.CastTiers
import io.github.lswlc33.zeehowebnext.cast.ZeehoCastBridge
import io.github.lswlc33.zeehowebnext.cast.ZeehoCastShell
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

class CouiCastActivity : ComponentActivity() {
    private enum class WifiAction { AUTO, CHECK }

    private var feedback by mutableStateOf(0)
    private var pendingConsent by mutableStateOf(false)
    private var ownsProjection by mutableStateOf(false)
    private var deliveredAt = 0L
    private var observedProjection = false
    private var wifiAction: WifiAction? = null
    private val wifiSerial = AtomicLong()
    private var autoLink: CastP2pLink? = null
    private var autoPending by mutableStateOf(false)
    private var wifiReady by mutableStateOf(false)
    private var profile by mutableStateOf<CastProfile?>(null)
    private var profileScope: NativeStore.Session? = null
    private var pairingText by mutableStateOf("")
    private var manualOpen by mutableStateOf(false)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = wifiAction
        wifiAction = null
        if (action == null || isFinishing || isDestroyed) return@registerForActivityResult
        if (ZeehoCastShell.hasPermissions(this)) performWifiAction(action)
        else report(R.string.cm_permissions_denied, "wifi-permissions-denied")
    }
    private val wifiSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (!isFinishing && !isDestroyed) refreshWifi()
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!pendingConsent || isFinishing || isDestroyed) return@registerForActivityResult
        pendingConsent = false
        ownsProjection = refreshWifi() && result.resultCode == Activity.RESULT_OK && result.data != null &&
            CastService.deliverProjectionResult(this, result.resultCode, result.data)
        deliveredAt = SystemClock.elapsedRealtime()
        observedProjection = false
        if (ownsProjection) report(R.string.cm_projection_pending, "projection-consent-delivered")
        else report(R.string.cm_projection_denied, "projection-consent-not-delivered")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("coui_ui", MODE_PRIVATE)
        setContent {
            var mode by remember { mutableStateOf(preferences.getString("theme_mode", "system").orEmpty()) }
            var accent by remember { mutableStateOf(preferences.getString("accent", "blue").orEmpty()) }
            DisposableEffect(preferences) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == "theme_mode") mode = preferences.getString(key, "system").orEmpty()
                    if (key == "accent") accent = preferences.getString(key, "blue").orEmpty()
                }
                preferences.registerOnSharedPreferenceChangeListener(listener)
                onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            COUITheme(controller = rememberCouiThemeController(mode, accentColor(accent))) {
                val dark = COUITheme.colorScheme.isDark
                DisposableEffect(dark) {
                    val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                    onDispose { }
                }
                SideEffect { protectCredentials(manualOpen || pairingText.isNotEmpty()) }
                CompositionLocalProvider(LocalCOUIMaterialEffectEnabled provides true) { CastContent() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshWifi()
    }

    override fun onDestroy() {
        pendingConsent = false
        wifiAction = null
        releaseAutoLink()
        if (ownsProjection && !CastService.isSessionActive()) CastService.stopSession(this)
        super.onDestroy()
    }

    private fun protectCredentials(protect: Boolean) {
        if (protect) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun report(message: Int, event: String, code: String? = null) {
        feedback = message
        CastService.record(event, if (code == null) JSONObject() else JSONObject().put("code", code))
    }

    private fun setTarget(target: CastProfile?, scope: NativeStore.Session? = null) {
        releaseAutoLink()
        profile = target
        profileScope = scope
        wifiReady = false
        refreshWifi()
    }

    private fun refreshWifi(): Boolean {
        val captured = profileScope
        if (captured != null && !NativeStore.sameVehicle(this, captured)) {
            releaseAutoLink()
            profile = null
            profileScope = null
            manualOpen = false
        }
        val connected = ZeehoCastShell.hasPermissions(this) &&
            (CastP2pLink.isTargetWifiConnected(this, profile) || autoLink?.isTargetP2pConnected() == true)
        if (wifiReady && !connected && !CastService.isSessionActive()) {
            if (ownsProjection) CastService.stopSession(this)
            ownsProjection = false
            report(R.string.cmc_wifi_lost, "wifi-target-lost")
        } else if (!wifiReady && connected) {
            report(R.string.cmc_wifi_verified, "wifi-target-verified")
        }
        wifiReady = connected
        return connected
    }

    private fun releaseAutoLink(handoff: Boolean = false) {
        val previous = autoLink
        wifiSerial.incrementAndGet()
        autoLink = null
        autoPending = false
        if (handoff) previous?.detachConnectedWifi() else previous?.stop()
    }

    private fun requestWifi(action: WifiAction) {
        if (CastService.isSessionActive() || pendingConsent || ownsProjection || wifiAction != null || profile == null) return
        if (ZeehoCastShell.hasPermissions(this)) {
            performWifiAction(action)
        } else {
            wifiAction = action
            try { permissions.launch(ZeehoCastShell.missingPermissions(this)) }
            catch (_: RuntimeException) {
                wifiAction = null
                report(R.string.cm_permissions_denied, "wifi-permissions-unavailable")
            }
        }
    }

    private fun performWifiAction(action: WifiAction) {
        if (isFinishing || CastService.isSessionActive() || pendingConsent || ownsProjection) return
        if (refreshWifi()) return
        val target = profile ?: return
        if (action == WifiAction.CHECK) {
            report(R.string.cmc_wifi_unverified, "wifi-manual-route-unverified")
            return
        }
        releaseAutoLink()
        val serial = wifiSerial.get()
        val link = CastP2pLink(this, object : CastP2pLink.Callback {
            override fun onPhase(phase: String, reason: String) = runOnUiThread {
                if (wifiSerial.get() == serial && phase == CastP2pLink.PHASE_WIFI_READY) {
                    autoPending = false
                    refreshWifi()
                }
            }
            override fun onError(code: String, detail: String) = runOnUiThread {
                if (wifiSerial.get() == serial) {
                    releaseAutoLink()
                    refreshWifi()
                    report(R.string.cmc_wifi_auto_failed, "wifi-auto-failed", code)
                }
            }
            override fun onProbed(host: String, elapsedMs: Long) = Unit
            override fun onListenersReady() = Unit
            override fun onSocket(port: Int, socket: Socket) { runCatching { socket.close() } }
            override fun onLog(event: String, payload: JSONObject) {
                if (wifiSerial.get() == serial) CastService.record(event, payload)
            }
        }, wifiSerial)
        autoLink = link
        autoPending = true
        report(R.string.cmc_wifi_connecting, "wifi-auto-requested")
        link.connectWifi(target, serial)
    }

    private fun requestProjection() {
        if (!refreshWifi() || pendingConsent || CastService.isSessionActive() || CastService.isProjectionReady()) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            report(R.string.cm_projection_denied, "projection-manager-unavailable")
            return
        }
        manualOpen = false
        pairingText = ""
        protectCredentials(false)
        pendingConsent = true
        report(R.string.cmc_projection_waiting, "projection-consent-requested")
        try { projection.launch(manager.createScreenCaptureIntent()) }
        catch (_: RuntimeException) {
            pendingConsent = false
            report(R.string.cm_projection_denied, "projection-consent-unavailable")
        }
    }

    private fun beginCast(tier: String) {
        if (!refreshWifi() || !ownsProjection || !CastService.isProjectionReady() || CastService.isSessionActive()) return
        val target = profile ?: return
        val captured = profileScope ?: return
        val app = applicationContext
        val options = JSONObject().put("profile", target.toJson()).put("requireConnectedTarget", true)
            .put("captureSource", "screen").put("frameFormat", "traditional").put("tier", tier)
        val started = CastService.startSession(this, options.toString()) {
            if (captured.vehicleReady()) NativeStore.receiptState(captured) == 1
            else NativeStore.sameVehicle(app, captured)
        }
        if (started) {
            releaseAutoLink(handoff = true)
            ownsProjection = false
        }
        report(if (started) R.string.cm_cast_requested else R.string.cm_cast_failed,
            if (started) "cast-start-accepted" else "cast-start-rejected")
    }

    private fun copyCredential(label: Int, value: String) {
        if (!manualOpen || CastService.isSessionActive() || CastService.isProjectionReady()) return
        val captured = profileScope
        if (captured != null && !NativeStore.sameVehicle(this, captured)) {
            refreshWifi()
            return
        }
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(getString(label), value)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        clipboard.setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.cmc_copied, Toast.LENGTH_SHORT).show()
    }

    @Composable
    private fun CastContent() {
        var status by remember { mutableStateOf(CastService.statusSnapshot()) }
        var logText by remember { mutableStateOf("") }
        var tier by remember { mutableStateOf(CastTiers.COMPATIBILITY) }
        var confirm by remember { mutableStateOf(false) }
        var invalid by remember { mutableStateOf(false) }
        var lookup by remember { mutableStateOf<NativeStore.Session?>(null) }
        val loggedVehicle = NativeStore.snapshot(this).vehicleReady()
        LaunchedEffect(lookup) {
            val captured = lookup ?: return@LaunchedEffect
            val target = withContext(Dispatchers.IO) {
                if (!NativeStore.sameVehicle(this@CouiCastActivity, captured)) return@withContext null
                // 不给这个读取传日志 Scope：vehicle_home 原响应可能带车机 Wi-Fi 凭据。
                runCatching { ApiClient(captured.vehicleToken).vehicleHome(captured.vin) }.getOrNull()
                    ?.takeIf { it.ok && !it.auth && !it.responseTruncated && it.requestVin == captured.vin }
                    ?.let { ApiClient.obj(it) }?.takeIf { it.opt("vinNo") == captured.vin &&
                        (!it.has("vin") || it.opt("vin") == captured.vin) }
                    ?.optString("wifiAddress")?.let { CastProfile.parse(it) }?.takeIf { it.ok }?.profile
            }
            if (NativeStore.sameVehicle(this@CouiCastActivity, captured) && !CastService.isSessionActive()) {
                if (target != null) {
                    pairingText = ""
                    setTarget(target, captured)
                    invalid = false
                    report(R.string.cm_pairing_valid, "wifi-vehicle-profile-ready")
                } else report(R.string.cmc_profile_unavailable, "wifi-vehicle-profile-unavailable")
            }
            lookup = null
        }
        LaunchedEffect(Unit) {
            while (true) {
                status = CastService.statusSnapshot()
                if (!status.optBoolean("sessionActive")) refreshWifi()
                if (ownsProjection) {
                    val ready = CastService.isProjectionReady()
                    if (ready) observedProjection = true
                    else if (observedProjection || SystemClock.elapsedRealtime() - deliveredAt > 8_000) {
                        CastService.stopSession(this@CouiCastActivity)
                        ownsProjection = false
                        report(R.string.cm_projection_denied, "projection-not-ready")
                    }
                }
                logText = castLogText()
                delay(1_000)
            }
        }
        val active = status.optBoolean("sessionActive")
        val ready = status.optBoolean("projectionReady") && ownsProjection
        val locked = active || pendingConsent || ownsProjection
        val canChangeTarget = !locked && !autoPending && lookup == null
        val phase = status.optString("phase")
        CouiPage(
            title = stringResource(R.string.cm_cast_title),
            onBack = ::finish,
            overlays = {
                CouiOverlayDialog(
                    show = confirm,
                    title = stringResource(R.string.cm_cast_confirm),
                    summary = stringResource(R.string.cm_cast_privacy),
                    onDismissRequest = { confirm = false },
                ) {
                    DialogButtonBar(
                        negative = DialogButtonBarAction(stringResource(R.string.cm_cancel)) { confirm = false },
                        positive = DialogButtonBarAction(stringResource(R.string.cm_start)) { confirm = false; beginCast(tier) },
                    )
                }
            },
        ) {
            item(key = "wifi") {
                PreferenceCategory(title = stringResource(R.string.cmc_step_wifi))
                MediaCard {
                    item { BasicComponent(summary = stringResource(R.string.cmc_wifi_prepare)) }
                    if (loggedVehicle) item {
                        BasicComponent(
                            title = stringResource(R.string.cmc_load_profile),
                            enabled = canChangeTarget,
                            summary = if (lookup == null) "" else stringResource(R.string.cmc_loading_profile),
                            onClick = { lookup = NativeStore.snapshot(this@CouiCastActivity).takeIf { it.vehicleReady() } },
                        )
                    }
                    if (profile == null) item {
                        InputPreference(
                            value = pairingText,
                            onValueChange = { pairingText = it.take(CastProfile.QR_MAX_CHARS); invalid = false },
                            title = stringResource(R.string.cm_pairing_text),
                            hint = stringResource(R.string.cm_pairing_hint),
                            enabled = canChangeTarget,
                            maxCount = CastProfile.QR_MAX_CHARS,
                            errorMessage = if (invalid) stringResource(R.string.cm_pairing_invalid) else "",
                        )
                    }
                    if (profile == null && pairingText.isNotBlank()) item {
                        BasicComponent(title = stringResource(R.string.cm_pairing_validate), enabled = canChangeTarget, onClick = {
                            val parsed = CastProfile.parse(pairingText)
                            invalid = !parsed.ok
                            if (parsed.ok) {
                                setTarget(parsed.profile, NativeStore.snapshot(this@CouiCastActivity))
                                pairingText = ""
                                report(R.string.cm_pairing_valid, "wifi-qr-profile-ready")
                            }
                        })
                    }
                    item {
                        BasicComponent(
                            title = stringResource(R.string.cmc_wifi_auto),
                            summary = stringResource(if (autoPending) R.string.cmc_wifi_connecting else R.string.cmc_wifi_auto_hint),
                            enabled = canChangeTarget && profile != null && !wifiReady,
                            onClick = { manualOpen = false; requestWifi(WifiAction.AUTO) },
                        )
                    }
                    if (autoPending) item {
                        BasicComponent(title = stringResource(R.string.cm_cancel), onClick = {
                            releaseAutoLink()
                            report(R.string.cmc_wifi_cancelled, "wifi-auto-cancelled")
                        })
                    }
                    item {
                        BasicComponent(
                            title = stringResource(if (manualOpen) R.string.cmc_wifi_hide_manual else R.string.cmc_wifi_manual),
                            enabled = !locked && !autoPending,
                            onClick = { manualOpen = !manualOpen },
                        )
                    }
                    if (manualOpen && !locked) {
                        val target = profile
                        if (target == null) item { BasicComponent(summary = stringResource(R.string.cmc_wifi_manual_needs_profile)) }
                        else {
                            item { BasicComponent(title = stringResource(R.string.cmc_copy_ssid), summary = target.ssid,
                                onClick = { copyCredential(R.string.cmc_wifi_ssid, target.ssid) }) }
                            item { BasicComponent(title = stringResource(R.string.cmc_copy_password), summary = target.password,
                                onClick = { copyCredential(R.string.cmc_wifi_password, target.password) }) }
                            item { BasicComponent(title = stringResource(R.string.cmc_wifi_settings), onClick = {
                                try { wifiSettings.launch(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                                catch (_: RuntimeException) { report(R.string.cmc_wifi_settings_failed, "wifi-settings-unavailable") }
                            }) }
                            item { BasicComponent(title = stringResource(R.string.cmc_wifi_check), onClick = { requestWifi(WifiAction.CHECK) }) }
                        }
                    }
                    item { BasicComponent(summary = stringResource(if (active) R.string.cmc_wifi_in_use else if (wifiReady) R.string.cmc_wifi_verified else R.string.cmc_wifi_required)) }
                    if (profile != null && canChangeTarget) item {
                        BasicComponent(title = stringResource(R.string.cm_forget), onClick = {
                            val cleared = ZeehoCastBridge.forgetProfile(this@CouiCastActivity)
                            setTarget(null)
                            manualOpen = false
                            report(if (cleared) R.string.cm_profile_forgotten else R.string.cu_failed,
                                if (cleared) "wifi-profile-forgotten" else "wifi-profile-forget-failed")
                        })
                    }
                }
            }
            item(key = "projection") {
                PreferenceCategory(title = stringResource(R.string.cmc_step_projection))
                MediaCard {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.cm_request_projection),
                            summary = stringResource(when {
                                active || ready -> R.string.cm_projection_ready
                                pendingConsent || ownsProjection -> R.string.cmc_projection_waiting
                                else -> R.string.cm_projection_required
                            }),
                            enabled = wifiReady && !locked && lookup == null,
                            onClick = ::requestProjection,
                        )
                    }
                }
            }
            item(key = "start") {
                PreferenceCategory(title = stringResource(R.string.cmc_step_cast))
                val tiers = listOf("auto" to R.string.cm_quality_auto, CastTiers.COMPATIBILITY to R.string.cm_quality_compatibility,
                    CastTiers.PERFORMANCE to R.string.cm_quality_performance, CastTiers.DECODER_SAFE to R.string.cm_quality_safe)
                SegmentButton(
                    items = tiers.map { stringResource(it.second) },
                    selectedIndex = tiers.indexOfFirst { it.first == tier }.coerceAtLeast(0),
                    onSelectedIndexChange = { tier = tiers[it].first },
                    enabled = !active && !pendingConsent,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
                MediaCard {
                    item { BasicComponent(title = stringResource(R.string.cm_start), enabled = wifiReady && ready && !active,
                        onClick = { confirm = true }) }
                    if (active || pendingConsent || ownsProjection || status.optBoolean("projectionReady")) item {
                        BasicComponent(title = stringResource(if (active) R.string.cm_stop else R.string.cm_cancel), onClick = {
                            pendingConsent = false
                            ownsProjection = false
                            CastService.stopSession(this@CouiCastActivity)
                            report(R.string.cm_stop_requested, "cast-stop-requested")
                        })
                    }
                    item { BasicComponent(title = stringResource(R.string.cm_phase), summary = stringResource(castPhaseString(phase))) }
                    if (active) {
                        val stats = status.optJSONObject("stats") ?: JSONObject()
                        item { BasicComponent(title = stringResource(R.string.cm_sent_frames), summary = stats.optLong("sentFrames").toString()) }
                        item { BasicComponent(title = stringResource(R.string.cm_fps), summary = stats.optDouble("fps", 0.0).toString()) }
                    }
                    if (feedback != 0) item { BasicComponent(summary = stringResource(feedback)) }
                }
            }
            item(key = "diagnostics") {
                PreferenceCategory(title = stringResource(R.string.cmc_log_title))
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                        SelectionContainer {
                            Text(logText.ifBlank { stringResource(R.string.cmc_log_empty) },
                                color = COUITheme.colorScheme.labelSecondary,
                                style = COUITheme.textStyles.bodyXS.copy(fontFamily = FontFamily.Monospace))
                        }
                    }
                }
            }
        }
    }
}

private fun castPhaseString(phase: String): Int = when (phase) {
    CastService.PHASE_PROVISIONING -> R.string.cm_phase_provisioning
    CastService.PHASE_HANDSHAKING -> R.string.cm_phase_handshaking
    CastService.PHASE_READY -> R.string.cm_phase_ready
    CastService.PHASE_ADAPTING -> R.string.cm_phase_adapting
    CastService.PHASE_CASTING -> R.string.cm_phase_casting
    CastService.PHASE_STOPPING -> R.string.cm_phase_stopping
    CastService.PHASE_FAILED -> R.string.cm_phase_failed
    else -> R.string.cm_phase_idle
}

/** 最近 50 条脱敏原生诊断，新条目在顶部。 */
private fun castLogText(): String {
    val source = CastService.diagnostics(50)
    if (source.length() == 0) return ""
    val items = JSONArray()
    for (index in source.length() - 1 downTo 0) {
        source.optJSONObject(index)?.let { items.put(CastProfile.redact(it)) }
    }
    return items.toString(2)
}
