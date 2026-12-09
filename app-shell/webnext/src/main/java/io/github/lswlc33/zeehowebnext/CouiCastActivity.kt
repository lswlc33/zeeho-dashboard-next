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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.cast.CastP2pLink
import io.github.lswlc33.zeehowebnext.cast.CastProfile
import io.github.lswlc33.zeehowebnext.cast.CastService
import io.github.lswlc33.zeehowebnext.cast.CastTiers
import io.github.lswlc33.zeehowebnext.cast.ZeehoCastShell
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Copy
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

class CouiCastActivity : ComponentActivity() {
    private enum class WifiAction { AUTO, START }
    private data class WifiRequest(val action: WifiAction, val owner: NativeStore.Session, val tier: String? = null)
    private data class Feedback(val message: Int)

    private var feedback by mutableStateOf<Feedback?>(null, referentialEqualityPolicy())
    private var startStage by mutableStateOf(CouiCastStartFlow.Stage.IDLE)
    private val startFlow = CouiCastStartFlow<NativeStore.Session>(
        ownerCurrent = { !isFinishing && !isDestroyed && NativeStore.sameVehicle(this, it) },
        onStageChanged = { startStage = it },
    )
    private var consentRequest: CouiCastStartFlow.Request<NativeStore.Session>? = null
    private var pendingConsent by mutableStateOf(false)
    private var ownsProjection by mutableStateOf(false)
    private var projectionOwner: NativeStore.Session? = null
    private var projectionReceipt = 0L
    private var deliveredAt = 0L
    private var observedProjection = false
    private var wifiRequest: WifiRequest? = null
    private val wifiSerial = AtomicLong()
    private var autoLink: CastP2pLink? = null
    private var autoPending by mutableStateOf(false)
    private var wifiReady = false
    private var profile by mutableStateOf<CastProfile?>(null)
    private var vehicleScope by mutableStateOf<NativeStore.Session?>(null)
    private var profileLoading by mutableStateOf(false)
    private var profileAttempt by mutableStateOf(0)
    private var autoAfterLookup: NativeStore.Session? by mutableStateOf(null)
    private var manualMode by mutableStateOf(false)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val request = wifiRequest ?: return@registerForActivityResult
        wifiRequest = null
        if (isFinishing || isDestroyed) return@registerForActivityResult
        syncVehicle()
        if (request.owner !== vehicleScope || (request.action == WifiAction.AUTO && manualMode)) return@registerForActivityResult
        if (ZeehoCastShell.hasPermissions(this)) {
            if (request.action == WifiAction.AUTO) connectWifi() else request.tier?.let(::requestStart)
        } else report(R.string.cm_permissions_denied, "wifi-permissions-denied")
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = consentRequest
        consentRequest = null
        if (!pendingConsent || isFinishing || isDestroyed) return@registerForActivityResult
        pendingConsent = false
        syncVehicle()
        if (request == null || !startFlow.isCurrent(request)) return@registerForActivityResult
        val receipt = if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            CastService.deliverProjectionResultWithReceipt(this, result.resultCode, result.data)
        } else 0L
        if (receipt == 0L) {
            cancelStart(request)
            report(R.string.cm_projection_denied, "projection-consent-not-delivered")
            return@registerForActivityResult
        }
        if (!startFlow.delivered(request)) {
            CastService.stopSession(this)
            return@registerForActivityResult
        }
        ownsProjection = true
        projectionReceipt = receipt
        projectionOwner = request.owner
        deliveredAt = SystemClock.elapsedRealtime()
        observedProjection = false
        CastService.record("projection-consent-delivered", JSONObject())
        continueStart()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val preferences = getSharedPreferences("coui_ui", MODE_PRIVATE)
        setContent {
            var mode by remember { mutableStateOf(preferences.getString("theme_mode", "system").orEmpty()) }
            var accent by remember { mutableStateOf(preferences.getString("accent", DEFAULT_COUI_ACCENT).orEmpty()) }
            var monetEnabled by remember { mutableStateOf(preferences.getBoolean("monet_enabled", false)) }
            DisposableEffect(preferences) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == "theme_mode") mode = preferences.getString(key, "system").orEmpty()
                    if (key == "accent") accent = preferences.getString(key, DEFAULT_COUI_ACCENT).orEmpty()
                    if (key == "monet_enabled") monetEnabled = preferences.getBoolean(key, false)
                }
                preferences.registerOnSharedPreferenceChangeListener(listener)
                onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            COUITheme(controller = rememberCouiThemeController(mode, accent, monetEnabled)) {
                val dark = COUITheme.colorScheme.isDark
                DisposableEffect(dark) {
                    val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                    onDispose { }
                }
                CompositionLocalProvider(LocalCOUIMaterialEffectEnabled provides true) { CastContent() }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 独立投屏页恢复前台时也要读取新的系统配色。
        CouiSystemPaletteStore.invalidate()
    }

    override fun onResume() {
        super.onResume()
        syncVehicle()
        if (!CastService.isSessionActive()) refreshWifi()
    }

    override fun onDestroy() {
        startFlow.cancel()
        consentRequest = null
        pendingConsent = false
        wifiRequest = null
        releaseAutoLink()
        if (ownsProjection && !CastService.isSessionActive()) CastService.stopSession(this)
        super.onDestroy()
    }

    private fun protectCredentials(protect: Boolean) {
        if (protect) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun report(message: Int, event: String, code: String? = null) {
        feedback = Feedback(message)
        CastService.record(event, if (code == null) JSONObject() else JSONObject().put("code", code))
    }

    private fun syncVehicle() {
        val previous = vehicleScope
        if (previous != null && NativeStore.sameVehicle(this, previous)) return
        val current = NativeStore.snapshot(this)
        if (previous != null) {
            releaseAutoLink()
            profile = null
            wifiReady = false
            autoAfterLookup = null
            val hadPendingStart = startFlow.busy || pendingConsent
            startFlow.cancel()
            feedback = null
            if (ownsProjection) {
                CastService.stopSession(this)
                ownsProjection = false
                projectionOwner = null
            }
            if (hadPendingStart) report(R.string.cmc_vehicle_changed, "projection-owner-changed")
        }
        profileLoading = current.vehicleReady()
        vehicleScope = current
    }

    private fun refreshWifi(): Boolean {
        val connected = ZeehoCastShell.hasPermissions(this) &&
            (CastP2pLink.isTargetWifiConnected(this, profile) || autoLink?.isTargetP2pConnected() == true)
        if (wifiReady && !connected) CastService.record("wifi-target-lost", JSONObject())
        else if (!wifiReady && connected) CastService.record("wifi-target-verified", JSONObject())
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

    private fun requestWifiPermissions(action: WifiAction, tier: String? = null) {
        val owner = vehicleScope ?: return
        if (wifiRequest != null) return
        wifiRequest = WifiRequest(action, owner, tier)
        try { permissions.launch(ZeehoCastShell.missingPermissions(this)) }
        catch (_: RuntimeException) {
            wifiRequest = null
            report(R.string.cm_permissions_denied, "wifi-permissions-unavailable")
        }
    }

    private fun currentProfile(): CastProfile? {
        syncVehicle()
        profile?.let { return it }
        when {
            vehicleScope?.vehicleReady() != true -> report(R.string.cmc_vehicle_required, "wifi-vehicle-required")
            profileLoading -> report(R.string.cmc_loading_profile, "wifi-profile-pending")
            else -> {
                report(R.string.cmc_profile_unavailable, "wifi-profile-unavailable")
                retryProfile()
            }
        }
        return null
    }

    private fun retryProfile() {
        if (profile == null && !profileLoading && vehicleScope?.vehicleReady() == true) {
            profileLoading = true
            profileAttempt++
        }
    }

    private fun connectWifi() {
        if (isFinishing || CastService.isSessionActive() || startFlow.busy || pendingConsent || autoPending || manualMode) return
        syncVehicle()
        val owner = vehicleScope ?: return
        val target = profile ?: run {
            if (!owner.vehicleReady()) report(R.string.cmc_vehicle_required, "wifi-vehicle-required")
            else {
                autoAfterLookup = owner
                retryProfile()
            }
            return
        }
        if (!ZeehoCastShell.hasPermissions(this)) {
            requestWifiPermissions(WifiAction.AUTO)
            return
        }
        if (refreshWifi()) {
            report(R.string.cmc_wifi_verified, "wifi-already-connected")
            return
        }
        releaseAutoLink()
        val serial = wifiSerial.get()
        val discoveryScope = AppLog.application(applicationContext, "cast").withRun("cast-discovery-" + java.util.UUID.randomUUID())
        val discoveryEpoch = CastService.appLogDiagnosticsEpoch()
        fun discoveryReport(message: Int, event: String, code: String? = null) {
            feedback = Feedback(message)
            CastService.record(discoveryScope, discoveryEpoch, event,
                if (code == null) JSONObject() else JSONObject().put("code", code))
        }
        val link = CastP2pLink(this, object : CastP2pLink.Callback {
            override fun onPhase(phase: String, reason: String) = runOnUiThread {
                if (wifiSerial.get() == serial && phase == CastP2pLink.PHASE_WIFI_READY) {
                    syncVehicle()
                    if (wifiSerial.get() != serial) return@runOnUiThread
                    autoPending = false
                    if (refreshWifi()) discoveryReport(R.string.cmc_wifi_verified, "wifi-auto-verified")
                    else discoveryReport(R.string.cmc_wifi_unverified, "wifi-auto-unverified")
                }
            }
            override fun onError(code: String, detail: String) = runOnUiThread {
                if (wifiSerial.get() == serial) {
                    releaseAutoLink()
                    refreshWifi()
                    discoveryReport(R.string.cmc_wifi_auto_failed, "wifi-auto-failed", code)
                }
            }
            override fun onProbed(host: String, elapsedMs: Long) = Unit
            override fun onListenersReady() = Unit
            override fun onSocket(port: Int, socket: Socket) { runCatching { socket.close() } }
            override fun onLog(event: String, payload: JSONObject) {
                if (wifiSerial.get() == serial) CastService.record(discoveryScope, discoveryEpoch, event, payload)
            }
        }, wifiSerial)
        autoLink = link
        autoPending = true
        CastService.record(discoveryScope, discoveryEpoch, "wifi-auto-requested", JSONObject())
        link.connectWifi(target, serial)
    }

    private fun requestProjection(request: CouiCastStartFlow.Request<NativeStore.Session>) {
        if (pendingConsent || !startFlow.isCurrent(request)) return
        if (ownsProjection && NativeStore.sameVehicle(this, projectionOwner) && CastService.isProjectionReady(projectionReceipt)) {
            continueStart()
            return
        }
        if (ownsProjection) {
            CastService.stopSession(this)
            ownsProjection = false
            projectionOwner = null
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            cancelStart(request)
            report(R.string.cm_projection_denied, "projection-manager-unavailable")
            return
        }
        if (!startFlow.awaitConsent(request)) return
        consentRequest = request
        pendingConsent = true
        CastService.record("projection-consent-requested", JSONObject())
        try { projection.launch(manager.createScreenCaptureIntent()) }
        catch (_: RuntimeException) {
            pendingConsent = false
            consentRequest = null
            cancelStart(request)
            report(R.string.cm_projection_denied, "projection-consent-unavailable")
        }
    }

    private fun checkStart(requestPermissions: Boolean, tier: String? = null): CastProfile? {
        if (CastService.isSessionActive()) return null
        val target = currentProfile() ?: return null
        if (!ZeehoCastShell.hasPermissions(this)) {
            if (requestPermissions) requestWifiPermissions(WifiAction.START, tier)
            else report(R.string.cm_permissions_denied, "cast-wifi-permissions-missing")
            return null
        }
        if (!refreshWifi()) {
            report(R.string.cmc_wifi_unverified, "cast-target-wifi-required")
            return null
        }
        return target
    }

    private fun requestStart(tier: String) {
        if (startFlow.busy || pendingConsent || wifiRequest != null || autoPending || autoAfterLookup != null) return
        if (checkStart(requestPermissions = true, tier = tier) == null) return
        vehicleScope?.let { startFlow.begin(it, tier) }
    }

    private fun confirmStart(request: CouiCastStartFlow.Request<NativeStore.Session>) {
        if (!startFlow.confirm(request)) return
        if (checkStart(requestPermissions = false) == null) {
            cancelStart(request)
            return
        }
        requestProjection(request)
    }

    private fun continueStart() {
        val request = startFlow.takeStart(ownsProjection && CastService.isProjectionReady(projectionReceipt)) ?: return
        beginCast(request)
    }

    private fun cancelStart(request: CouiCastStartFlow.Request<NativeStore.Session>? = startFlow.request) {
        if (!startFlow.cancel(request)) return
        if (ownsProjection && !CastService.isSessionActive()) CastService.stopSession(this)
        ownsProjection = false
        projectionOwner = null
        // Keep an outstanding system result occupied until its callback drains; never reuse it for a newer request.
    }

    private fun beginCast(request: CouiCastStartFlow.Request<NativeStore.Session>) {
        val captured = request.owner
        if (!startFlow.isCurrent(request)) {
            syncVehicle()
            report(R.string.cmc_vehicle_changed, "cast-owner-changed")
            return
        }
        val target = checkStart(requestPermissions = false)
        if (target == null) {
            cancelStart(request)
            return
        }
        val options = JSONObject().put("profile", target.toJson()).put("requireConnectedTarget", true)
            .put("captureSource", "screen").put("frameFormat", "traditional").put("tier", request.tier)
        val started = CastService.startSession(this, options.toString()) {
            NativeStore.receiptState(captured) == 1
        }
        if (started) {
            releaseAutoLink(handoff = true)
            ownsProjection = false
            projectionOwner = null
            startFlow.cancel(request)
            CastService.record("cast-start-accepted", JSONObject())
        } else {
            cancelStart(request)
            report(R.string.cm_cast_failed, "cast-start-rejected")
        }
    }

    private fun copyCredential(target: CastProfile, label: Int, value: String) {
        syncVehicle()
        if (!manualMode || CastService.isSessionActive() || profile !== target) return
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
        val listState = remember { LazyListState() }
        val snackbar = remember { SnackbarHostState() }
        val notice = feedback
        LaunchedEffect(notice) {
            if (notice != null) {
                snackbar.showSnackbar(getString(notice.message))
                if (feedback === notice) feedback = null
            }
        }
        val owner = vehicleScope
        LaunchedEffect(owner, profileAttempt) {
            val captured = owner?.takeIf { it.vehicleReady() } ?: return@LaunchedEffect
            val target = withContext(Dispatchers.IO) {
                if (!NativeStore.sameVehicle(this@CouiCastActivity, captured)) return@withContext null
                // 不给这个读取传日志 Scope：vehicle_home 原响应可能带车机 Wi-Fi 凭据。
                runCatching { ApiClient(captured.vehicleToken).vehicleHome(captured.vin) }.getOrNull()
                    ?.takeIf { it.ok && !it.auth && !it.responseTruncated && it.requestVin == captured.vin }
                    ?.let { ApiClient.obj(it) }?.takeIf { it.opt("vinNo") == captured.vin &&
                        (!it.has("vin") || it.opt("vin") == captured.vin) }
                    ?.optString("wifiAddress")?.let { CastProfile.parse(it) }?.takeIf { it.ok }?.profile
            }
            syncVehicle()
            if (captured === vehicleScope) {
                profile = target
                profileLoading = false
                if (!CastService.isSessionActive()) refreshWifi()
                CastService.record(if (target != null) "wifi-vehicle-profile-ready" else "wifi-vehicle-profile-unavailable", JSONObject())
                if (autoAfterLookup === captured) {
                    autoAfterLookup = null
                    if (target != null) connectWifi()
                    else report(R.string.cmc_profile_unavailable, "wifi-auto-profile-unavailable")
                }
            }
        }
        CouiPagePolling(1_000) {
            syncVehicle()
            status = CastService.statusSnapshot()
            if (!status.optBoolean("sessionActive")) refreshWifi()
            if (ownsProjection) {
                val ready = CastService.isProjectionReady(projectionReceipt)
                if (ready) {
                    observedProjection = true
                    continueStart()
                }
                else if (observedProjection || SystemClock.elapsedRealtime() - deliveredAt > 8_000) {
                    cancelStart()
                    report(R.string.cm_projection_denied, "projection-not-ready")
                }
            }
            logText = castLogText()
        }
        val active = status.optBoolean("sessionActive")
        val startBusy = startStage != CouiCastStartFlow.Stage.IDLE
        val controlsEnabled = !active && !startBusy && !pendingConsent
        val confirmation = startFlow.request?.takeIf { startStage == CouiCastStartFlow.Stage.CONFIRMING }
        val phase = status.optString("phase")
        SideEffect { protectCredentials(manualMode && profile != null) }
        CouiPage(
            title = stringResource(R.string.cm_cast_title),
            listState = listState,
            onBack = ::finish,
            snackbarHostState = snackbar,
            overlays = {
                CouiOverlayDialog(
                    show = confirmation != null,
                    title = stringResource(R.string.cm_cast_confirm),
                    summary = stringResource(R.string.cm_cast_privacy),
                    onDismissRequest = { confirmation?.let(::cancelStart) },
                ) {
                    DialogButtonBar(
                        negative = DialogButtonBarAction(stringResource(R.string.cm_cancel)) { confirmation?.let(::cancelStart) },
                        positive = DialogButtonBarAction(stringResource(R.string.cm_start), recommended = true) {
                            confirmation?.let(::confirmStart)
                        },
                    )
                }
            },
        ) {
            item(key = "wifi") {
                PreferenceCategory(title = stringResource(R.string.cmc_step_wifi))
                SegmentButton(
                    items = listOf(stringResource(R.string.cmc_wifi_auto), stringResource(R.string.cmc_wifi_manual)),
                    selectedIndex = if (manualMode) 1 else 0,
                    onSelectedIndexChange = {
                        manualMode = it == 1
                        if (manualMode && !CastService.isSessionActive()) {
                            autoAfterLookup = null
                            if (profile != null) protectCredentials(true)
                            if (autoPending) releaseAutoLink()
                            retryProfile()
                        }
                    },
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
                )
                if (!manualMode) {
                    LoadingButton(
                        text = stringResource(R.string.cmc_wifi_connect_now),
                        onClick = ::connectWifi,
                        enabled = controlsEnabled,
                        isLoading = autoPending || autoAfterLookup != null,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = castButtonModifier(),
                    )
                } else {
                    val target = profile
                    if (!active) {
                        MediaCard {
                            if (target != null) {
                                item { WifiCredentialRow(R.string.cmc_wifi_ssid, R.string.cmc_copy_ssid, target.ssid) {
                                    copyCredential(target, R.string.cmc_wifi_ssid, target.ssid)
                                } }
                                item { WifiCredentialRow(R.string.cmc_wifi_password, R.string.cmc_copy_password, target.password) {
                                    copyCredential(target, R.string.cmc_wifi_password, target.password)
                                } }
                            } else item {
                                val message = when {
                                    profileLoading -> R.string.cmc_loading_profile
                                    owner?.vehicleReady() != true -> R.string.cmc_vehicle_required
                                    else -> R.string.cmc_profile_unavailable
                                }
                                BasicComponent(summary = stringResource(message))
                            }
                        }
                    }
                    CastButton(R.string.cmc_wifi_settings, enabled = controlsEnabled) {
                        try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                        catch (_: RuntimeException) { report(R.string.cmc_wifi_settings_failed, "wifi-settings-unavailable") }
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
                    enabled = controlsEnabled,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
                if (active) CastButton(R.string.cm_stop) {
                    CastService.stopSession(this@CouiCastActivity)
                    report(R.string.cm_stop_requested, "cast-stop-requested")
                } else {
                    MediaCard { item { BasicComponent(summary = stringResource(R.string.cmc_start_hint)) } }
                    Row(castButtonModifier(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (startBusy && confirmation == null) Button(
                            onClick = {
                                cancelStart()
                                CastService.record("cast-start-cancelled", JSONObject())
                            },
                            modifier = Modifier.weight(1f),
                            minWidth = 0.dp,
                            colors = ButtonDefaults.buttonColors(),
                            materialBackdrop = false,
                        ) { Text(stringResource(R.string.cm_cancel), style = COUITheme.textStyles.buttonM) }
                        LoadingButton(
                            text = stringResource(when {
                                pendingConsent -> R.string.cmc_projection_waiting
                                startBusy -> R.string.cmc_cast_starting
                                else -> R.string.cm_start
                            }),
                            onClick = { requestStart(tier) },
                            enabled = controlsEnabled && !autoPending && autoAfterLookup == null,
                            isLoading = startBusy || pendingConsent,
                            modifier = Modifier.weight(1f),
                            minWidth = 0.dp,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                }
                if (active || phase == CastService.PHASE_FAILED) MediaCard {
                    item { BasicComponent(title = stringResource(R.string.cm_phase), summary = stringResource(castPhaseString(phase))) }
                    if (active) {
                        val stats = status.optJSONObject("stats") ?: JSONObject()
                        item { BasicComponent(title = stringResource(R.string.cm_sent_frames), summary = stats.optLong("sentFrames").toString()) }
                        item { BasicComponent(title = stringResource(R.string.cm_fps), summary = stats.optDouble("fps", 0.0).toString()) }
                    }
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

private fun castButtonModifier() = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)

@Composable
private fun CastButton(label: Int, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    if (primary) {
        Button(onClick = onClick, enabled = enabled, modifier = castButtonModifier(),
            colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
            Text(stringResource(label), style = COUITheme.textStyles.buttonM)
        }
    } else {
        Button(onClick = onClick, enabled = enabled, modifier = castButtonModifier(), materialBackdrop = false) {
            Text(stringResource(label), style = COUITheme.textStyles.buttonM)
        }
    }
}

@Composable
private fun WifiCredentialRow(label: Int, copyLabel: Int, value: String, copy: () -> Unit) {
    BasicComponent(
        title = stringResource(label),
        summary = value,
        endActions = {
            IconButton(onClick = copy) {
                Icon(COUIIcons.Copy, stringResource(copyLabel), Modifier.size(18.dp))
            }
        },
    )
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
