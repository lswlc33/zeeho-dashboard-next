package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.*
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.os.*
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.lswlc33.zeehocoui.platform.FirmwareFile
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferenceKeys
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Platform launchers only; the screens and confirmations remain in commonMain. */
@Composable
public fun rememberAndroidDeviceHostPort(repository: AppRepository): DeviceHostPort {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    val host = remember(context, repository, view) { AndroidDeviceHostPort(context, repository, view) }
    var documentWait by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        documentWait?.complete(uri); documentWait = null
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { host.permissionResult() }
    val activity = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    SideEffect {
        host.permissions = { permissions.launch(it) }
        host.activity = { activity.launch(it) }
        host.document = { type ->
            check(documentWait == null) { "DEVICE_BUSY" }
            val wait = CompletableDeferred<Uri?>(); documentWait = wait
            // Keep this launcher occupied until its own callback arrives, even when its page is cancelled.
            try { picker.launch(type) } catch (failure: Exception) { if (documentWait === wait) documentWait = null; throw failure }
            wait.await()
        }
    }
    DisposableEffect(lifecycle, host) {
        val observer = LifecycleEventObserver { _, _ -> host.updateForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
        host.updateForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); documentWait?.cancel(); documentWait = null; host.close() }
    }
    return host
}

private class AndroidDeviceHostPort(val context: Context, val repository: AppRepository, val view: android.view.View) : DeviceHostPort {
    val app: Context = context.applicationContext
    var permissions: (Array<String>) -> Unit = { error("HOST_REQUIRED") }
    var activity: (Intent) -> Unit = { error("HOST_REQUIRED") }
    var document: suspend (String) -> Uri? = { error("HOST_REQUIRED") }
    @Volatile var foreground = false
        private set
    private val sessions = mutableSetOf<AndroidDeviceHostSession>()
    private val screenAwakeLock = Any()
    private val screenAwakeOwners = mutableSetOf<Any>()
    private var screenAwakePrevious: Boolean? = null
    override fun open(identity: AppFeatureIdentity, route: String): DeviceHostSession =
        AndroidDeviceHostSession(this, identity, route).also { sessions.add(it) }

    fun acquireScreenAwake(owner: Any) {
        synchronized(screenAwakeLock) {
            if (screenAwakeOwners.add(owner) && screenAwakeOwners.size == 1) {
                screenAwakePrevious = view.keepScreenOn
                view.keepScreenOn = true
            }
        }
    }

    fun releaseScreenAwake(owner: Any) {
        synchronized(screenAwakeLock) {
            if (screenAwakeOwners.remove(owner) && screenAwakeOwners.isEmpty()) {
                screenAwakePrevious?.let { view.keepScreenOn = it }
                screenAwakePrevious = null
            }
        }
    }

    private var externalLink: ExternalDeviceLink? = null
    private var discoveryOwner: AndroidDeviceHostSession? = null

    fun external(identity: AppFeatureIdentity): ExternalDeviceLink? {
        if (!repository.featureIdentityCurrent(identity) || identity.accountId.isBlank() ||
            identity.ownerAccountId.isBlank() || identity.vin.isBlank()) return null
        externalLink?.let { previous ->
            if (previous.identity == identity && previous.current()) return previous
            previous.close()
            discoveryOwner = null
        }
        val link = ExternalDeviceLink(app, repository, identity, foreground) { retired ->
            if (externalLink === retired) {
                externalLink = null
                discoveryOwner = null
            }
        }
        if (!link.current()) { link.close(); return null }
        externalLink = link
        return link
    }

    override fun homeExternal(identity: AppFeatureIdentity): StateFlow<DeviceExternalSnapshot>? {
        val now = repository.state.value
        if (!foreground || now.busy || now.vehicleListRefreshing) return null
        val link = external(identity) ?: return null
        link.fromHome()
        return link.state
    }

    fun discover(session: AndroidDeviceHostSession, held: ExternalDeviceController) {
        discoveryOwner = session
        held.setPageVisible(true)
    }

    fun updateForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        externalLink?.foreground(value)
        sessions.toList().forEach { it.foreground(value) }
    }
    private var gpsPermissionOwner: AndroidDeviceHostSession? = null
    fun requestGpsPermission(session: AndroidDeviceHostSession): Boolean {
        if (gpsPermissionOwner != null) return false
        gpsPermissionOwner = session
        try { permissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
        catch (failure: Exception) { gpsPermissionOwner = null; throw failure }
        return true
    }
    fun permissionResult() {
        val owner = gpsPermissionOwner; gpsPermissionOwner = null
        owner?.gpsPermissionResult()
    }
    fun remove(session: AndroidDeviceHostSession) {
        sessions.remove(session)
        if (gpsPermissionOwner === session) gpsPermissionOwner = null
        if (discoveryOwner === session) {
            discoveryOwner = null
            externalLink?.endDiscovery()
        }
    }
    fun close() {
        sessions.toList().forEach { it.close() }
        sessions.clear()
        externalLink?.close()
        externalLink = null
    }
}

private class AndroidDeviceHostSession(
    private val host: AndroidDeviceHostPort, private val identity: AppFeatureIdentity, private val route: String,
) : DeviceHostSession {
    private val app = host.app
    private val repository = host.repository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val closed = AtomicBoolean()
    private var screenAwakeRequested = false
    private var screenAwakeHeld = false
    private val generation = AtomicLong()
    private val main = Handler(Looper.getMainLooper())
    private val capturedAccount = repository.state.value.account
    private val capturedOwner = repository.state.value.accounts.firstOrNull { it.id == identity.ownerAccountId }
    private val prefs = app.getSharedPreferences(CouiGaugePowerPolicy.PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(readGaugePreferences(prefs).let { settings ->
        DeviceHostSnapshot(
            powerFormula = settings.powerFormula, maxOutputCurrentA = settings.maxOutputCurrentA,
            maxRegenCurrentA = settings.maxRegenCurrentA, boostStyle = settings.boostStyle,
            boostThresholdA = settings.boostThresholdA,
            nitroTimerEnabled = settings.nitroTimerEnabled, nitroCooldownSeconds = settings.nitroCooldownSeconds, useGpsAbove45 = settings.useGpsAbove45,
            gpsMode = settings.gpsMode, foreground = host.foreground,
        )
    })
    override val state: StateFlow<DeviceHostSnapshot> = mutable.asStateFlow()
    private var controller: CouiControllerSession? = null
    private var controllerRevision = 0L
    private var controllerTarget = ""
    @Volatile private var gaugeAttempt = 0L
    @Volatile private var pairingAttempt = 0L
    private var gauge: CouiGaugeSession? = null
    private var rawGauge: JSONObject? = null
    private var awaitingGpsPermission = false
    private var pendingGpsMode = CouiGaugePowerPolicy.GPS_MODE_OFF
    private var pairing: DevicePairingActor? = null
    private var external: ExternalDeviceLink? = null
    private var externalJob: Job? = null
    private var gpsManager: LocationManager? = null
    private var gpsListener: LocationListener? = null
    private var gps: Pair<Double, Long>? = null
    private val gpsFusion = CouiGaugeImuGpsFusion(app) { if (current() && route == "gauge") publishGauge() }
    private var p2p: MeterCarP2p? = null
    private var peers = emptyList<WifiP2pDevice>()
    @Volatile private var groupOwner = ""
    @Volatile private var groupInterface = ""
    private var peerName = ""
    private var connectedPeer = ""
    private var targetPeer = ""
    private var meterRouteKey = ""
    private val otaPage = route == "ota_push"
    private val appCenter = route == "app_center"
    private val meterPage = otaPage || appCenter
    override val supportsBluetoothOta: Boolean = otaPage && app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
    private val wsKey by lazy { repository.featureSha256(identity.vin.encodeToByteArray()) }
    private var pairedMeters = emptyMap<String, BluetoothDevice>()
    @Volatile private var meterWifi: MeterWifi? = null
    @Volatile private var meterRevision = 0L
    private var packageFile: File? = null
    private var packageId = ""
    private var audio: ByteArray? = null
    private var audioId = ""
    private val meterLock = Mutex()
    private val sockets = java.util.Collections.synchronizedSet(mutableSetOf<java.io.Closeable>())
    private var meterTask: Job? = null
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.post {
            if (!identityCurrent()) return@post
            val value = readGaugePreferences(prefs)
            mutable.update { it.copy(
                powerFormula = value.powerFormula, maxOutputCurrentA = value.maxOutputCurrentA,
                maxRegenCurrentA = value.maxRegenCurrentA, boostStyle = value.boostStyle,
                boostThresholdA = value.boostThresholdA, nitroTimerEnabled = value.nitroTimerEnabled,
                nitroCooldownSeconds = value.nitroCooldownSeconds, useGpsAbove45 = value.useGpsAbove45,
                gpsMode = value.gpsMode,
            ) }
            updateGps()
        }
    }

    init {
        migrateLegacyGaugeGpsPreferences(prefs, app.getSharedPreferences("coui_ui", Context.MODE_PRIVATE))
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        scope.launch {
            repository.state.collect { if (!identityCurrent()) close() }
        }
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (!identityCurrent()) { close(); break }
                if (host.foreground) { publishGauge(); if (meterPage) publishMeterLink() }
            }
        }
        if (meterPage) publishMeterLink()
        if (route in setOf("external_devices", "gauge") && identityCurrent()) {
            host.external(identity)?.let { observeExternal(it) }
        }
    }

    private fun identityCurrent(): Boolean = !closed.get() && identity.accountId.isNotBlank() && identity.ownerAccountId.isNotBlank() && identity.vin.isNotBlank() &&
        repository.featureIdentityCurrent(identity) && repository.state.value.account == capturedAccount &&
        repository.state.value.accounts.firstOrNull { it.id == identity.ownerAccountId } == capturedOwner &&
        capturedAccount?.token?.isNotBlank() == true && capturedAccount.userid.isNotBlank() &&
        capturedOwner?.token?.isNotBlank() == true && capturedOwner.userid.isNotBlank()
    private fun current(): Boolean = host.foreground && identityCurrent()
    private fun requireCurrent(owned: Boolean = false) {
        if (!current()) throw AppFailure("STALE_RESULT")
        if (owned && repository.state.value.vehicle?.shared != false) throw AppFailure("DEVICE_OWNER_REQUIRED")
    }
    private fun nativeMatches(frame: NativeStore.Session): Boolean = current() && frame.vehicleReady() &&
        capturedAccount != null && capturedOwner != null && frame.accountId == capturedAccount.id && frame.token == capturedAccount.token && frame.uid == capturedAccount.userid &&
        frame.vehicleAccountId == capturedOwner.id && frame.vehicleToken == capturedOwner.token && frame.vehicleUid == capturedOwner.userid && frame.vin == identity.vin
    private suspend fun native(owned: Boolean = true): NativeStore.Session {
        requireCurrent(owned = owned)
        val frame = withContext(Dispatchers.IO) { NativeStore.snapshot(app) }
        requireCurrent(owned = owned)
        if (!nativeMatches(frame) || NativeStore.receiptState(frame) != 1 || !NativeStore.sameVehicle(app, frame)) throw AppFailure("STALE_RESULT")
        return frame
    }
    private fun guarded(serial: Long, frame: NativeStore.Session? = null): Boolean = current() && generation.get() == serial &&
        (frame == null || nativeMatches(frame) && NativeStore.receiptState(frame) == 1)
    private fun json(value: JSONObject): JsonObject = Json.parseToJsonElement(value.toString()).jsonObject
    private fun meter(vararg values: Pair<String, JsonElement>) { if (identityCurrent()) mutable.update { it.copy(meter = JsonObject(it.meter + values)) } }
    private fun log(code: String) {
        main.post { if (identityCurrent()) {
            val previous = (state.value.meter["log"] as? JsonArray).orEmpty().takeLast(199)
            meter("log" to JsonArray(previous + JsonPrimitive(code)))
        } }
    }
    private fun permission(names: Array<String>): Boolean {
        val missing = names.filter { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()
        if (missing.isEmpty()) return true
        requireCurrent(); host.permissions(missing); return false
    }
    private fun bluetooth(scan: Boolean, prompt: Boolean = true): String? {
        requireCurrent()
        val names = if (scan) ExternalDeviceController.missingPermissions(app) else
            if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()
        if (prompt) {
            if (!permission(names)) return "PERMISSION_REQUIRED"
        } else if (names.any { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) return "PERMISSION_REQUIRED"
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter?.isEnabled != true) { if (prompt) host.activity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); return "BLUETOOTH_REQUIRED" }
        if (scan && Build.VERSION.SDK_INT < 31) {
            val manager = app.getSystemService(LocationManager::class.java)
            val enabled = if (Build.VERSION.SDK_INT >= 28) manager?.isLocationEnabled == true else
                manager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true || manager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
            if (!enabled) { if (prompt) host.activity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); return "LOCATION_REQUIRED" }
        }
        return null
    }

    override fun setScreenAwake(enabled: Boolean) {
        screenAwakeRequested = enabled
        applyScreenAwake()
    }

    private fun applyScreenAwake() {
        val shouldHold = route == "gauge" && screenAwakeRequested && host.foreground && !closed.get()
        if (shouldHold && !screenAwakeHeld) {
            host.acquireScreenAwake(this)
            screenAwakeHeld = true
        } else if (!shouldHold && screenAwakeHeld) {
            host.releaseScreenAwake(this)
            screenAwakeHeld = false
        }
    }

    override suspend fun perform(command: DeviceHostCommand): DeviceHostResult {
        requireCurrent()
        val p = command.params
        when (command.action) {
            DeviceHostAction.ControllerConnect -> {
                requireCurrent()
                bluetooth(true, prompt = p["automatic"] != "true")?.let { code ->
                    controller?.close(); controller = null
                    val reason = when (code) {
                        "PERMISSION_REQUIRED" -> "permission_required"
                        "BLUETOOTH_REQUIRED" -> "bluetooth_disabled"
                        else -> "location_disabled"
                    }
                    mutable.update { it.copy(controller = buildJsonObject { put("state", "error"); put("reason", reason) },
                        controllerRevision = (++controllerRevision).toString()) }
                    return DeviceHostResult(code)
                }
                if (state.value.controller.text("state") == "stale_session" || state.value.controller.text("reason") in setOf("stale_session", "auth_expired", "identity_unavailable")) { controller?.close(); controller = null }
                if (controller == null) {
                    val frame = native(owned = false); val serial = generation.get()
                    controller = CouiControllerSession(app, frame, { guarded(serial, frame) }, { value ->
                        main.post { if (guarded(serial, frame)) {
                            val target = listOf(value.optString("address"), value.optString("service"), value.optString("characteristic"), value.optString("writeMode")).joinToString("|")
                            if (controllerTarget != target || value.optString("state") !in setOf("ready", "done")) { controllerRevision++; controllerTarget = target }
                            mutable.update { it.copy(controller = json(value), controllerRevision = controllerRevision.toString()) }
                        } }
                    })
                }
                controller?.connectAutomatically()
            }
            DeviceHostAction.ControllerSelect -> { requireCurrent(); controller?.select(p["service"].orEmpty(), p["uuid"].orEmpty()) ?: throw AppFailure("DEVICE_NOT_CONNECTED") }
            DeviceHostAction.ControllerWrite -> {
                requireCurrent()
                val projected = state.value.controller
                if (p["revision"] != state.value.controllerRevision || projected.text("state") !in setOf("ready", "done") ||
                    projected.text("service").isBlank() || projected.text("characteristic").isBlank()) throw AppFailure("STALE_RESULT")
                val voltage = p["voltage"]?.toIntOrNull()?.takeIf { it in 0..2 } ?: throw AppFailure("DEVICE_INVALID_DATA")
                val current = p["current"]?.toIntOrNull()?.takeIf { it in 0..8 } ?: throw AppFailure("DEVICE_INVALID_DATA")
                val held = controller ?: throw AppFailure("DEVICE_NOT_CONNECTED")
                controllerRevision++; mutable.update { it.copy(controllerRevision = controllerRevision.toString()) }
                held.send(voltage, current)
            }
            DeviceHostAction.ExternalScan, DeviceHostAction.ExternalConnect, DeviceHostAction.ExternalRetry -> {
                bluetooth(true)?.let { return DeviceHostResult(it) }
                val held = ensureExternal()
                when (command.action) {
                    DeviceHostAction.ExternalScan -> host.discover(this, held)
                    DeviceHostAction.ExternalRetry -> held.retry()
                    else -> {
                        val found = held.state.value.devices.firstOrNull { it.id == p["id"] } ?: throw AppFailure("STALE_RESULT")
                        val family = ExternalFamily.entries.firstOrNull { it.name == p["family"] && it.supportsConnection } ?: throw AppFailure("DEVICE_INVALID_DATA")
                        held.connect(found, family, p["secret"].orEmpty())
                    }
                }
            }
            DeviceHostAction.ExternalPermissionSettings -> host.activity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")))
            DeviceHostAction.ExternalStopScan -> ensureExternal().stopScan()
            DeviceHostAction.ExternalDisconnect -> ensureExternal().disconnect()
            DeviceHostAction.ExternalForget -> {
                val held = ensureExternal()
                if (p["id"] != held.state.value.remembered?.id) throw AppFailure("STALE_RESULT")
                held.forget()
                if (held.state.value.remembered != null) throw AppFailure("DEVICE_REQUEST_FAILED")
            }
            DeviceHostAction.GaugeConnect -> {
                val silent = p["silent"] == "true"
                requireCurrent(true); bluetooth(false, prompt = !silent)?.let { return DeviceHostResult(it) }
                val frame = native(); val serial = generation.get(); val attempt = ++gaugeAttempt
                gauge?.close(); rawGauge = null
                gauge = CouiGaugeSession(app, frame, { guarded(serial, frame) && gaugeAttempt == attempt }, { value -> main.post {
                    if (guarded(serial, frame) && gaugeAttempt == attempt) { rawGauge = value; publishGauge(); updateGps() }
                } }).also { it.start() }
            }
            DeviceHostAction.GaugeDisconnect -> { gaugeAttempt++; gauge?.close(); gauge = null; rawGauge = null; stopGps(); publishGauge() }
            DeviceHostAction.GaugeFormula -> {
                val formula = p["formula"].orEmpty()
                if (!CouiGaugePowerPolicy.isValidFormula(formula)) throw AppFailure("DEVICE_INVALID_DATA")
                if (!prefs.edit().putString(CouiGaugePowerPolicy.KEY_POWER_FORMULA, formula).commit()) throw AppFailure("STORAGE_WRITE")
                mutable.update { it.copy(powerFormula = readGaugePreferences(prefs).powerFormula) }
            }
            DeviceHostAction.GaugeMaxOutputCurrent -> {
                val amps = p["amps"]?.toIntOrNull()
                if (amps == null || amps !in CouiGaugePowerPolicy.CURRENT_RANGE_A) {
                    throw AppFailure("DEVICE_INVALID_DATA")
                }
                if (!prefs.edit().putInt(CouiGaugePowerPolicy.KEY_MAX_OUTPUT_CURRENT_A, amps).commit()) throw AppFailure("STORAGE_WRITE")
                mutable.update { it.copy(maxOutputCurrentA = readGaugePreferences(prefs).maxOutputCurrentA) }
            }
            DeviceHostAction.GaugeMaxRegenCurrent -> {
                val amps = p["amps"]?.toIntOrNull()
                if (amps == null || amps !in CouiGaugePowerPolicy.CURRENT_RANGE_A) {
                    throw AppFailure("DEVICE_INVALID_DATA")
                }
                if (!prefs.edit().putInt(CouiGaugePowerPolicy.KEY_MAX_REGEN_CURRENT_A, amps).commit()) throw AppFailure("STORAGE_WRITE")
                mutable.update { it.copy(maxRegenCurrentA = readGaugePreferences(prefs).maxRegenCurrentA) }
            }
            DeviceHostAction.GaugeBoostStyle -> {
                val style = CouiGaugePowerPolicy.normalizeBoostStyle(p["style"])
                if (!prefs.edit().putString(CouiGaugePowerPolicy.KEY_BOOST_STYLE, style).commit()) throw AppFailure("STORAGE_WRITE")
                mutable.update { it.copy(boostStyle = readGaugePreferences(prefs).boostStyle) }
            }
            DeviceHostAction.GaugeNitroTimer -> {
                val enabled = p["enabled"]?.toBooleanStrictOrNull() ?: throw AppFailure("DEVICE_INVALID_DATA")
                if (!prefs.edit().putBoolean(CouiGaugePowerPolicy.KEY_NITRO_TIMER_ENABLED, enabled).commit()) throw AppFailure("STORAGE_WRITE")
                mutable.update { it.copy(nitroTimerEnabled = enabled) }
            }
            DeviceHostAction.GaugeNitroCooldown -> {
                val seconds = p["seconds"]?.toIntOrNull()?.takeIf { it in CouiGaugePowerPolicy.NITRO_COOLDOWN_RANGE_SECONDS } ?: throw AppFailure("DEVICE_INVALID_DATA")
                if (!prefs.edit().putInt(CouiGaugePowerPolicy.KEY_NITRO_COOLDOWN_SECONDS, seconds).commit()) throw AppFailure("STORAGE_WRITE")
                mutable.update { it.copy(nitroCooldownSeconds = seconds) }
            }
            DeviceHostAction.GaugeBoostThreshold -> {
                val amps = p["amps"]?.toIntOrNull()
                if (amps == null || amps !in CouiGaugePowerPolicy.CURRENT_RANGE_A) {
                    throw AppFailure("DEVICE_INVALID_DATA")
                }
                if (!prefs.edit().putInt(CouiGaugePowerPolicy.KEY_BOOST_THRESHOLD_A, amps).commit()) throw AppFailure("STORAGE_WRITE")
                mutable.update { it.copy(boostThresholdA = readGaugePreferences(prefs).boostThresholdA) }
            }
            DeviceHostAction.GaugeGps -> {
                val mode = p["mode"]?.let(CouiGaugePowerPolicy::normalizeGpsMode)
                    ?: if (p["enabled"] == "true") CouiGaugePowerPolicy.GPS_MODE_ABOVE_45 else CouiGaugePowerPolicy.GPS_MODE_OFF
                val needsLocation = mode != CouiGaugePowerPolicy.GPS_MODE_OFF
                mutable.update { it.copy(gpsPermissionDenied = false) }
                if (needsLocation && app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    pendingGpsMode = mode
                    awaitingGpsPermission = true
                    if (!host.requestGpsPermission(this)) { awaitingGpsPermission = false; throw AppFailure("DEVICE_BUSY") }
                    return DeviceHostResult()
                }
                awaitingGpsPermission = false
                val saved = prefs.edit()
                    .putString(CouiGaugePowerPolicy.KEY_GPS_MODE, mode)
                    .putBoolean(CouiGaugePowerPolicy.KEY_GPS_ABOVE_45, mode == CouiGaugePowerPolicy.GPS_MODE_ABOVE_45)
                    .commit()
                if (!saved) throw AppFailure("STORAGE_WRITE")
                val latest = readGaugePreferences(prefs)
                mutable.update { it.copy(useGpsAbove45 = latest.useGpsAbove45, gpsMode = latest.gpsMode) }
                updateGps(); publishGauge()
            }
            DeviceHostAction.InductiveRefresh -> {
                val frame = native(); val serial = generation.get(); val attempt = ++pairingAttempt
                pairing?.close()
                pairing = DevicePairingActor(app, repository, identity, frame, { guarded(serial, frame) && pairingAttempt == attempt }, { value -> main.post {
                    if (guarded(serial, frame) && pairingAttempt == attempt) mutable.update { it.copy(inductive = json(value)) }
                } }).also { it.start() }
            }
            DeviceHostAction.InductivePair -> {
                requireCurrent(true); bluetooth(false)?.let { return DeviceHostResult(it) }
                val held = pairing ?: throw AppFailure("DEVICE_NOT_CONNECTED")
                val accepted = held.pair()
                currentCoroutineContext().ensureActive(); requireCurrent(true)
                return DeviceHostResult(if (accepted) "" else "DEVICE_REQUEST_FAILED", acknowledged = accepted)
            }
            else -> return performMeter(command)
        }
        return DeviceHostResult(acknowledged = true)
    }

    fun gpsPermissionResult() {
        if (!awaitingGpsPermission || !identityCurrent() || route != "gauge_settings") return
        awaitingGpsPermission = false
        val granted = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val targetMode = if (granted) pendingGpsMode else CouiGaugePowerPolicy.GPS_MODE_OFF
        val saved = prefs.edit()
            .putString(CouiGaugePowerPolicy.KEY_GPS_MODE, targetMode)
            .putBoolean(CouiGaugePowerPolicy.KEY_GPS_ABOVE_45, targetMode == CouiGaugePowerPolicy.GPS_MODE_ABOVE_45)
            .commit()
        val latest = readGaugePreferences(prefs)
        mutable.update { it.copy(useGpsAbove45 = latest.useGpsAbove45, gpsMode = latest.gpsMode, gpsPermissionDenied = !granted || !saved) }
        updateGps(); publishGauge()
    }

    private fun observeExternal(link: ExternalDeviceLink) {
        if (external === link) return
        externalJob?.cancel()
        external = link
        // The detail page needs permission and remembered-device state before any user action.
        if (route == "external_devices") link.transport()
        externalJob = scope.launch {
            link.state.collect { snapshot ->
                if (identityCurrent()) mutable.update { it.copy(external = snapshot) }
            }
        }
    }

    private fun ensureExternal(): ExternalDeviceController {
        if (!identityCurrent() || route != "external_devices") throw AppFailure("STALE_RESULT")
        val link = host.external(identity) ?: throw AppFailure("STALE_RESULT")
        observeExternal(link)
        return link.transport()
    }

    private fun publishGauge() {
        if (!identityCurrent()) return
        val raw = rawGauge.takeIf { host.foreground }
        val now = System.currentTimeMillis()
        val output = buildJsonObject {
            put("state", CouiGaugePolicy.status(raw, now)); put("connected", CouiGaugePolicy.linked(raw))
            put("busy", raw?.optBoolean("busy") == true); put("reason", raw?.optString("reason").orEmpty())
            val speed = CouiGaugePolicy.metric(raw, "speedKph", now)
            val nowElapsed = SystemClock.elapsedRealtime()
            val fusedMps = gpsFusion.currentSpeedMps(nowElapsed)
            val anchor = gpsFusion.lastGpsAnchor() ?: gps
            val gpsSpeed = when (state.value.gpsMode) {
                CouiGaugePowerPolicy.GPS_MODE_ALWAYS -> fusedMps?.let { it * 3.6 }
                    ?: anchor?.let { (mps, at) ->
                        val age = nowElapsed - at
                        if (mps.isFinite() && mps >= 0 && mps * 3.6 <= 300.0 && at > 0 && age in 0..5000) mps * 3.6 else null
                    }
                CouiGaugePowerPolicy.GPS_MODE_ABOVE_45 -> {
                    val mps = fusedMps ?: anchor?.first
                    val at = anchor?.second ?: 0L
                    if (mps != null) CouiGaugePolicy.gpsSpeed(true, speed, mps, at, nowElapsed) else null
                }
                else -> null
            }
            (gpsSpeed ?: speed)?.let { put("speedKph", it) }; put("gps", gpsSpeed != null)
            listOf("socPercent", "voltageV", "tempC", "modeRaw", "lightRaw", "powerDeltaRaw", "tireKpaA", "tireKpaB", "tireTempCA", "tireTempCB").forEach { key ->
                CouiGaugePolicy.metric(raw, key, now)?.let { put(key, it) }
            }
        }
        mutable.update { it.copy(gauge = output) }
    }
    private fun updateGps() {
        val permitted = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val gpsMode = state.value.gpsMode
        val wantsGps = when (gpsMode) {
            CouiGaugePowerPolicy.GPS_MODE_ALWAYS -> true
            CouiGaugePowerPolicy.GPS_MODE_ABOVE_45 -> CouiGaugePolicy.linked(rawGauge)
            else -> false
        }
        if (!current() || route != "gauge" || !wantsGps || !permitted) { stopGps(); return }
        if (gpsListener != null) return
        val manager = app.getSystemService(LocationManager::class.java) ?: return
        val listener = object : LocationListener {
            override fun onLocationChanged(value: Location) {
                if (!current() || state.value.gpsMode == CouiGaugePowerPolicy.GPS_MODE_OFF || app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
                val at = value.elapsedRealtimeNanos / 1_000_000L
                val nowElapsed = SystemClock.elapsedRealtime()
                val age = nowElapsed - at
                if (value.provider == LocationManager.GPS_PROVIDER && value.hasSpeed() && value.speed.isFinite() && value.speed >= 0 && age in 0..5000) {
                    val mps = value.speed.toDouble()
                    val bearing = if (value.hasBearing() && value.bearing.isFinite()) value.bearing.toDouble() else null
                    val speedAcc = if (Build.VERSION.SDK_INT >= 26 && value.hasSpeedAccuracy() && value.speedAccuracyMetersPerSecond.isFinite()) {
                        value.speedAccuracyMetersPerSecond.toDouble()
                    } else null
                    gps = mps to at
                    gpsFusion.onGpsSample(mps, at, bearing, speedAcc, nowElapsed)
                } else {
                    gps = null
                    gpsFusion.clearGps()
                    publishGauge()
                }
            }
            override fun onProviderDisabled(provider: String) { gps = null; gpsFusion.clearGps(); publishGauge() }
            override fun onProviderEnabled(provider: String) = Unit
            @Deprecated("Android compatibility") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        try {
            gpsFusion.start()
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, listener, Looper.getMainLooper())
            gpsManager = manager; gpsListener = listener
        } catch (_: RuntimeException) { stopGps() }
    }
    private fun stopGps() {
        gpsFusion.stop()
        gpsListener?.let { runCatching { gpsManager?.removeUpdates(it) } }
        gpsListener = null; gpsManager = null; gps = null
    }

    fun foreground(value: Boolean) {
        if (closed.get()) return
        mutable.update { it.copy(foreground = value) }
        applyScreenAwake()
        if (!value) {
            generation.incrementAndGet(); controller?.close(); controller = null; gauge?.close(); gauge = null
            pairing?.close(); pairing = null; rawGauge = null; stopGps(); meterTask?.cancel()
            synchronized(sockets) { sockets.toList().forEach { runCatching { it.close() } } }; sockets.clear()
            p2p?.close(); p2p = null; peers = emptyList(); groupOwner = ""; groupInterface = ""; connectedPeer = ""; targetPeer = ""; peerName = ""
            mutable.update { it.copy(controller = JsonObject(emptyMap()), controllerRevision = (++controllerRevision).toString(), gauge = JsonObject(emptyMap()), inductive = JsonObject(emptyMap())) }
            meterWifi = null
            meter("peers" to JsonArray(emptyList()), "connected" to JsonPrimitive(false), "scanning" to JsonPrimitive(false), "connecting" to JsonPrimitive(false), "busy" to JsonPrimitive(false),
                "wifiAddress" to JsonNull, "wifiName" to JsonNull, "wifiPhone" to JsonNull, "wifiVersion" to JsonNull, "wifiNeedsCheck" to JsonPrimitive(false))
        } else if (meterPage) publishMeterLink()
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        applyScreenAwake()
        generation.incrementAndGet(); controller?.close(); gauge?.close(); pairing?.close(); externalJob?.cancel()
        stopGps(); meterTask?.cancel(); p2p?.close()
        synchronized(sockets) { sockets.toList().forEach { runCatching { it.close() } } }; sockets.clear()
        packageFile?.delete(); packageFile = null; audio?.fill(0); audio = null
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        scope.cancel(); host.remove(this)
    }

    // Instrument operations are defined below; each socket validates this session and captured route.
    private suspend fun performMeter(command: DeviceHostCommand): DeviceHostResult = meterCommand(command)

    private suspend fun meterCommand(command: DeviceHostCommand): DeviceHostResult {
        requireCurrent()
        publishMeterLink()
        if (meterLock.isLocked && command.action != DeviceHostAction.MeterCopyLog) throw AppFailure("DEVICE_BUSY")
        val p = command.params
        if (command.action in setOf(DeviceHostAction.MeterActualSpeed, DeviceHostAction.MeterCardCount, DeviceHostAction.MeterOpacity, DeviceHostAction.MeterKey, DeviceHostAction.MeterAudio, DeviceHostAction.MeterFlash, DeviceHostAction.MeterPhoneOta, DeviceHostAction.MeterBluetoothPush) &&
            p["revision"] != state.value.meter.text("revision")) throw AppFailure("STALE_RESULT")
        when (command.action) {
            DeviceHostAction.MeterCopyLog -> {
                val lines = (state.value.meter["log"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
                app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Instrument", lines))
            }
            DeviceHostAction.MeterScan, DeviceHostAction.MeterConnect -> {
                if (appCenter) requireWsVehicle() else requireCurrent(owned = true)
                if (!permission(arrayOf(VehicleP2pConnection.permission(app)))) return DeviceHostResult("PERMISSION_REQUIRED")
                val connection = ensureP2p()
                if (command.action == DeviceHostAction.MeterScan) { if (connection.isScanning) connection.stopScan() else connection.scan() }
                else {
                    val peer = peers.firstOrNull { it.deviceAddress == p["id"] } ?: throw AppFailure("STALE_RESULT")
                    targetPeer = peer.deviceAddress.orEmpty()
                    connection.connect(peer)
                }
                publishMeterLink()
            }
            DeviceHostAction.MeterStop -> { p2p?.stopScan(); if (p2p?.isConnecting == true) p2p?.stopConnect() else p2p?.disconnect(); publishMeterLink() }
            DeviceHostAction.MeterPickPackage -> pickPackage()
            DeviceHostAction.MeterPickAudio -> pickAudio()
            DeviceHostAction.MeterDetect -> meterOperation {
                if (p["wifiOta"] == "true") checkMeterWifi(p["revision"]) else detectMeter()
            }
            DeviceHostAction.MeterActualSpeed, DeviceHostAction.MeterCardCount, DeviceHostAction.MeterOpacity, DeviceHostAction.MeterKey -> meterOperation { changeMeter(command) }
            DeviceHostAction.MeterAudio -> {
                meterOperation { sendAudio(p) }
                currentCoroutineContext().ensureActive(); requireCurrent(true)
                return DeviceHostResult("DEVICE_AUDIO_QUEUED", acknowledged = true)
            }
            DeviceHostAction.MeterBluetoothPeers -> return listPairedMeters()
            DeviceHostAction.MeterFlash, DeviceHostAction.MeterBluetoothPush -> {
                meterOperation {
                    val screenAwakeOwner = Any()
                    host.acquireScreenAwake(screenAwakeOwner)
                    try { pushPackage(command) } finally { host.releaseScreenAwake(screenAwakeOwner) }
                }
                return DeviceHostResult(acknowledged = false)
            }
            DeviceHostAction.MeterPhoneOta -> meterOperation { pushPackage(command) }
            else -> throw AppFailure("DEVICE_INVALID_ACTION")
        }
        return DeviceHostResult(acknowledged = true)
    }

    private fun ensureP2p(): MeterCarP2p {
        p2p?.let { return it }
        val serial = generation.get()
        return MeterCarP2p(app, main, object : MeterCarP2p.Listener {
            override fun onLine(line: String) { if (guarded(serial)) { log(line); publishMeterLink() } }
            override fun onPeers(values: MutableList<WifiP2pDevice>) { if (guarded(serial)) { peers = values.toList(); publishMeterLink() } }
            override fun onGroup(info: WifiP2pInfo, group: WifiP2pGroup?) {
                if (!guarded(serial)) return
                groupOwner = if (group != null) info.groupOwnerAddress?.hostAddress.orEmpty() else ""
                groupInterface = group?.`interface`.orEmpty(); peerName = group?.owner?.deviceName.orEmpty()
                connectedPeer = group?.owner?.deviceAddress.orEmpty(); publishMeterLink()
            }
        }).also { p2p = it; it.refreshGroup() }
    }
    private fun publishMeterLink() {
        if (!current()) return
        val wifi = if (meterPage && groupOwner.isEmpty() && groupInterface.isEmpty())
            runCatching { findMeterWifi(app, allowCandidate = true)?.keepIdentity(meterWifi) }.getOrNull() else null
        val hotspot = if (meterPage) wifi?.route?.network else runCatching { meterHotspot(app, meterHost()) }.getOrNull()
        val target = groupOwner + "|" + groupInterface + "|" + hotspot?.toString().orEmpty() + "|" + generation.get()
        if (meterRouteKey != target || meterWifi != wifi) {
            meterRouteKey = target; meterWifi = wifi; meterRevision++
            if (otaPage) {
                val status = when {
                    groupOwner.isNotBlank() -> "p2p"
                    wifi == null -> "no_unique_wifi"
                    wifi.route == null -> "no_local_route"
                    wifi.needsCheck -> "version_required"
                    else -> "instrument_wifi"
                }
                AppLog.event(AppLog.application(app, "meter-pack-push"), "network", "仪表固件推送", "route", if (status.startsWith("no_")) "warn" else "info",
                    "status=$status;ssidKnown=${wifi?.ssid != null}")
            }
            meter("revision" to JsonPrimitive(meterRevision.toString()), "version" to JsonNull, "actualSpeed" to JsonNull, "cardCount" to JsonNull, "opacity" to JsonNull, "key" to JsonNull, "audioVersion" to JsonNull,
                "wifiAddress" to JsonPrimitive(wifi?.route?.address?.hostAddress), "wifiPhone" to JsonPrimitive(wifi?.phone?.hostAddress),
                "wifiName" to JsonPrimitive(wifi?.ssid), "wifiNeedsCheck" to JsonPrimitive(wifi?.needsCheck == true),
                "wifiOnline" to JsonPrimitive(wifi?.online == true),
                "wifiVersion" to JsonNull, "installedVersion" to JsonNull)
            if (state.value.meter.text("error") in setOf("DEVICE_WIFI_VERSION_FAILED", "DEVICE_WIFI_OPTIONAL_VERSION_FAILED")) meter("error" to JsonNull)
        }
        val wifiReady = hotspot != null && (wifi?.needsCheck != true || state.value.meter.text("wifiVersion").isNotBlank())
        meter("peers" to JsonArray(peers.map { peer -> buildJsonObject {
            put("id", peer.deviceAddress); put("name", peer.deviceName.orEmpty())
            put("connected", groupOwner.isNotBlank() && peer.deviceAddress.equals(connectedPeer, ignoreCase = true))
            put("connecting", p2p?.isConnecting == true && peer.deviceAddress.equals(targetPeer, ignoreCase = true))
            put("selected", peer.deviceAddress.equals(targetPeer, ignoreCase = true))
            put("preferred", MeterCarP2p.isCarName(peer.deviceName))
        } }),
            "scanning" to JsonPrimitive(p2p?.isScanning == true), "connecting" to JsonPrimitive(p2p?.isConnecting == true),
            "connected" to JsonPrimitive(groupOwner.isNotBlank() || wifiReady),
            "groupOwner" to JsonPrimitive(groupOwner), "peerName" to JsonPrimitive(peerName))
    }
    private fun model(): String = repository.state.value.let { state ->
        val home = state.responses["vehicle_home"]?.obj()
        (home?.takeIf { it.text("vinNo") == identity.vin }?.text("vehicleType")?.takeIf { it.isNotBlank() }
            ?: state.vehicle?.raw?.text("vehicleType").orEmpty()).filterNot(Char::isWhitespace).uppercase()
    }
    private fun meterHost() = MeterDisplayWire.audioHost(model())
    private suspend fun meterOperation(block: suspend () -> Unit) {
        requireCurrent(true)
        if (!meterLock.tryLock()) throw AppFailure("DEVICE_BUSY")
        meterTask = currentCoroutineContext()[Job]
        meter("busy" to JsonPrimitive(true), "error" to JsonPrimitive(""))
        try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { meter("error" to JsonPrimitive((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED")); throw failure }
        finally { meter("busy" to JsonPrimitive(false)); meterTask = null; meterLock.unlock() }
    }
    private suspend fun <T> exchange(hostAddress: String = meterHost(), port: Int = 10086, block: (Socket) -> T): T {
        requireCurrent(true)
        val serial = generation.get(); val owner = groupOwner; val networkInterface = groupInterface
        val hotspot = meterHotspot(app, hostAddress)
        return runInterruptible(Dispatchers.IO) {
            if (!guarded(serial) || owner != groupOwner || networkInterface != groupInterface) throw AppFailure("STALE_RESULT")
            openMeterSocket(app, owner, networkInterface, port, hotspot, hostAddress).use { socket ->
                sockets.add(socket)
                try {
                    if (!guarded(serial) || owner != groupOwner || networkInterface != groupInterface || owner.isEmpty() && hotspot != meterHotspot(app, hostAddress)) throw AppFailure("STALE_RESULT")
                    block(socket).also { if (!guarded(serial) || owner != groupOwner || networkInterface != groupInterface || owner.isEmpty() && hotspot != meterHotspot(app, hostAddress)) throw AppFailure("STALE_RESULT") }
                } finally { sockets.remove(socket) }
            }
        }
    }
    private fun requireMeterWifi(wifi: MeterWifi, serial: Long, revision: Long) {
        requireCurrent(true)
        if (generation.get() != serial || meterRevision != revision || groupOwner.isNotEmpty() || groupInterface.isNotEmpty() ||
            findMeterWifi(app, allowCandidate = true)?.keepIdentity(wifi) != wifi) throw AppFailure("STALE_RESULT")
    }

    private fun <T> withOtaVersion(target: MeterRoute, valid: () -> Unit, block: (MeterOtaWire, String) -> T): T {
        valid()
        return target.connect(MeterOtaWire.PORT).use { socket ->
            sockets.add(socket)
            try { MeterOtaWire(socket).use { wire ->
                valid()
                val installed = wire.version()
                valid()
                block(wire, installed)
            } } finally { sockets.remove(socket) }
        }
    }

    private suspend fun checkMeterWifi(expectedRevision: String?) {
        val wifi = meterWifi ?: throw AppFailure("DEVICE_NOT_CONNECTED")
        val target = wifi.route ?: throw AppFailure("DEVICE_NOT_CONNECTED")
        val serial = generation.get(); val revision = meterRevision
        if (expectedRevision != revision.toString()) throw AppFailure("STALE_RESULT")
        meter("wifiVersion" to JsonNull, "connected" to JsonPrimitive(!wifi.needsCheck), "phase" to JsonPrimitive("wifi_check"))
        fun valid() = requireMeterWifi(wifi, serial, revision)
        try {
            val version = runInterruptible(Dispatchers.IO) { withOtaVersion(target, ::valid) { _, installed -> installed } }
            valid()
            meter("wifiVersion" to JsonPrimitive(version), "connected" to JsonPrimitive(true))
            log("OTA Wi-Fi: OK")
        } catch (failure: IOException) {
            valid()
            val code = InstrumentSocketDiagnostics.errorCode(failure)
            log("OTA Wi-Fi: $code")
            AppLog.event(AppLog.application(app, "meter-pack-push"), "network", "仪表固件推送", "version", "warn", "port=10950;required=${wifi.needsCheck};error=$code")
            throw AppFailure(if (wifi.needsCheck) "DEVICE_WIFI_VERSION_FAILED" else "DEVICE_WIFI_OPTIONAL_VERSION_FAILED")
        } finally { meter("phase" to JsonPrimitive("")) }
    }

    private suspend fun detectMeter() {
        val revision = state.value.meter.text("revision")
        meter("version" to JsonNull, "actualSpeed" to JsonNull, "cardCount" to JsonNull, "opacity" to JsonNull, "key" to JsonNull, "audioVersion" to JsonNull)
        val vehicleModel = model()
        if (!MeterDisplayWire.supportsModel(vehicleModel)) throw AppFailure("DEVICE_MODEL_UNSUPPORTED")
        val speed = try { exchange { MeterDisplayWire.exchange(it, vehicleModel, null) } } catch (cancelled: CancellationException) { throw cancelled } catch (_: IOException) { null }
        val audioVersion = try { exchange { MeterDisplayWire.probeAudio(it, vehicleModel) } } catch (cancelled: CancellationException) { throw cancelled } catch (_: IOException) { null }
        val version = speed?.version() ?: audioVersion ?: throw AppFailure("DEVICE_REQUEST_FAILED")
        val card = if (speed != null && MeterDisplayWire.supportsCards(version) && !MeterDisplayWire.isAe3Model(vehicleModel)) {
            try { exchange { MeterDisplayWire.exchangeCard(it, vehicleModel, version, MeterDisplayWire.CardRequest('?', 0)) } }
            catch (_: IOException) { null }
        } else null
        val key = if (MeterDisplayWire.supportsKey(version)) {
            try { exchange { MeterDisplayWire.exchangeKey(it, vehicleModel, version, null) } }
            catch (_: IOException) { null }
        } else null
        val confirmedAudio = audioVersion?.takeIf { speed == null || it == version }
        requireCurrent(true)
        publishMeterLink()
        if (revision != state.value.meter.text("revision")) throw AppFailure("STALE_RESULT")
        meter("version" to JsonPrimitive(version), "actualSpeed" to (speed?.actual()?.let(::JsonPrimitive) ?: JsonNull),
            "audioVersion" to (confirmedAudio?.let(::JsonPrimitive) ?: JsonNull), "cardCount" to (card?.count()?.let(::JsonPrimitive) ?: JsonNull),
            "opacity" to (card?.opacity()?.let(::JsonPrimitive) ?: JsonNull), "key" to (key?.let { buildJsonObject {
                put("enabled", it.enabled()); put("single", it.single()); put("twice", it.twice()); put("hold", it.hold()); put("gapMs", it.gapMs()); put("holdMs", it.holdMs())
            } } ?: JsonNull))
    }
    private suspend fun changeMeter(command: DeviceHostCommand) {
        val p = command.params; val version = state.value.meter.text("version"); val vehicleModel = model()
        if (version.isBlank() || version != p["version"]) throw AppFailure("STALE_RESULT")
        val fresh = exchange { MeterDisplayWire.exchange(it, vehicleModel, null) }
        if (fresh.version() != version) throw AppFailure("STALE_RESULT")
        when (command.action) {
            DeviceHostAction.MeterActualSpeed -> {
                if (!MeterDisplayWire.supportsSpeed(version)) throw AppFailure("DEVICE_REQUEST_FAILED")
                exchange { MeterDisplayWire.exchange(it, vehicleModel, p["enabled"] == "true") }
            }
            DeviceHostAction.MeterCardCount -> exchange { MeterDisplayWire.exchangeCard(it, vehicleModel, version, MeterDisplayWire.CardRequest('C', p["count"]?.toIntOrNull() ?: -1)) }
            DeviceHostAction.MeterOpacity -> exchange { MeterDisplayWire.exchangeCard(it, vehicleModel, version, MeterDisplayWire.CardRequest('O', p["opacity"]?.toIntOrNull() ?: -1)) }
            DeviceHostAction.MeterKey -> exchange { MeterDisplayWire.exchangeKey(it, vehicleModel, version, MeterDisplayWire.KeySettings(
                p["enabled"] == "true", p["single"]?.toIntOrNull() ?: -1, p["twice"]?.toIntOrNull() ?: -1, p["hold"]?.toIntOrNull() ?: -1,
                p["gapMs"]?.toIntOrNull() ?: -1, p["holdMs"]?.toIntOrNull() ?: -1)) }
            else -> throw AppFailure("DEVICE_INVALID_ACTION")
        }
        detectMeter() // ACK and readback remain separate observations.
    }
    private suspend fun copySelected(uri: Uri, limit: Long, suffix: String): Pair<String, File> = withContext(Dispatchers.IO) {
        if (!identityCurrent()) throw AppFailure("STALE_RESULT")
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().take(200)
        val file = File.createTempFile("device-", suffix, app.cacheDir)
        try {
            app.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024); var total = 0L
                while (true) { ensureActive(); if (!identityCurrent()) throw AppFailure("STALE_RESULT")
                    val size = input.read(buffer); if (size < 0) break; total += size
                    if (total > limit) throw AppFailure("DEVICE_FILE_TOO_LARGE"); output.write(buffer, 0, size)
                }
                if (total == 0L) throw AppFailure("DEVICE_INVALID_DATA")
            } } ?: throw AppFailure("DEVICE_INVALID_DATA")
            name to file
        } catch (failure: Throwable) { file.delete(); throw failure }
    }
    private suspend fun pickPackage() {
        val uri = host.document("*/*") ?: return
        loadMeterPackage { copySelected(uri, MeterOtaWire.MAX_FILE, ".pkg") }
    }

    override suspend fun loadFirmware(file: FirmwareFile, localOnly: Boolean): Boolean {
        requireCurrent(true)
        val source = File(file.path)
        if (!source.isFile || source.length() != file.bytes || file.bytes !in 1..MeterOtaWire.MAX_FILE) {
            throw AppFailure("DEVICE_PACKAGE_INVALID")
        }
        return loadMeterPackage(localOnly) {
            val copy = runInterruptible(Dispatchers.IO) {
                val target = File.createTempFile("ota-load-", ".pkg", host.app.cacheDir)
                try { source.copyTo(target, overwrite = true); target }
                catch (failure: Throwable) { target.delete(); throw failure }
            }
            file.name to copy
        }
    }

    private suspend fun loadMeterPackage(verificationOnly: Boolean = false, source: suspend () -> Pair<String, File>): Boolean {
        requireCurrent(true)
        if (!meterLock.tryLock()) throw AppFailure("DEVICE_BUSY")
        meter("busy" to JsonPrimitive(true), "phase" to JsonPrimitive("verify"), "result" to JsonNull)
        var pending: File? = null
        try {
            val (name, file) = source()
            pending = file
            val (verified, localOnly) = runInterruptible(Dispatchers.IO) {
                if (!MeterPackVerify.isRawPack(file) && Ae3MeterPackage.hasManifest(file)) {
                    Ae3MeterPackage.verify(file)
                    true to true
                } else MeterPackVerify.verifyAny(file) { }.allOk() to verificationOnly
            }
            currentCoroutineContext().ensureActive(); requireCurrent(true)
            packageFile?.delete(); packageFile = file; packageId = UUID.randomUUID().toString()
            meter("packageName" to JsonPrimitive(name), "packageBytes" to JsonPrimitive(file.length()), "localOnly" to JsonPrimitive(localOnly), "packageReady" to JsonPrimitive(verified && !localOnly), "packageId" to JsonPrimitive(packageId), "progress" to JsonPrimitive(0), "error" to JsonPrimitive(if (verified) "" else "DEVICE_PACKAGE_INVALID"))
            return verified
        } catch (failure: Throwable) { pending?.delete(); meter("localOnly" to JsonNull, "packageReady" to JsonPrimitive(false), "error" to JsonPrimitive("DEVICE_PACKAGE_INVALID")); throw failure }
        finally { meter("busy" to JsonPrimitive(false), "phase" to JsonPrimitive("")); meterLock.unlock() }
    }
    private suspend fun pickAudio() {
        val uri = host.document("audio/*") ?: return
        if (meterLock.isLocked) throw AppFailure("DEVICE_BUSY")
        val (name, file) = copySelected(uri, MeterDisplayWire.AUDIO_LIMIT.toLong(), ".audio")
        val bytes = try { withContext(Dispatchers.IO) { file.readBytes() } } finally { file.delete() }
        if (!identityCurrent() || !CouiAudioClip.looksLikeAudio(bytes)) { bytes.fill(0); throw AppFailure("DEVICE_INVALID_DATA") }
        audio?.fill(0); audio = bytes; audioId = UUID.randomUUID().toString()
        meter("audioName" to JsonPrimitive(name), "audioId" to JsonPrimitive(audioId))
    }
    private suspend fun sendAudio(p: Map<String, String>) {
        if (p["audioId"] != audioId || p["version"] != state.value.meter.text("audioVersion")) throw AppFailure("STALE_RESULT")
        val bytes = audio ?: throw AppFailure("DEVICE_INVALID_DATA"); val version = state.value.meter.text("audioVersion")
        val vehicleModel = model()
        if (exchange { MeterDisplayWire.probeAudio(it, vehicleModel) } != version) throw AppFailure("STALE_RESULT")
        if (!exchange { MeterDisplayWire.sendAudio(it, vehicleModel, version, p["slot"]?.toIntOrNull() ?: -1, bytes) }) throw AppFailure("DEVICE_REQUEST_FAILED")
        meter("audioQueued" to JsonPrimitive(true)); audio?.fill(0); audio = null; audioId = ""; meter("audioId" to JsonPrimitive(""))
    }
    private fun requireWsVehicle() {
        requireCurrent(owned = !appCenter)
        val modes = app.getSharedPreferences(CouiThemePreferenceKeys.STORE, Context.MODE_PRIVATE)
            .getString(CouiThemePreferenceKeys.WS_VEHICLES, "").orEmpty()
        if (wsKey !in modes.split(',')) throw AppFailure("STALE_RESULT")
    }

    private fun requireBluetoothOta() {
        requireWsVehicle()
        if (!otaPage || !supportsBluetoothOta) throw AppFailure("DEVICE_SPP_UNAVAILABLE")
    }

    override suspend fun pickMeterAppFile(key: Boolean): ByteArray? {
        check(appCenter)
        requireWsVehicle()
        val uri = host.document("*/*") ?: return null
        return withContext(Dispatchers.IO) {
            if (!identityCurrent()) throw AppFailure("STALE_RESULT")
            val limit = if (key) HK_KEY_LIMIT else HKP_LIMIT
            val buffer = ByteArray(limit + 1)
            try {
                checkNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                    var count = 0
                    while (true) {
                        ensureActive()
                        val size = input.read(buffer, count, buffer.size - count)
                        if (size < 0) break
                        count += size
                        if (count > limit) throw AppFailure("DEVICE_FILE_TOO_LARGE")
                    }
                    require(count > 0 && identityCurrent())
                    buffer.copyOf(count)
                }
            } finally { if (key) buffer.fill(0) }
        }
    }

    override fun openMeterApps(revision: String): MeterAppConnection {
        check(appCenter)
        requireWsVehicle()
        val owner = groupOwner
        val networkInterface = groupInterface
        val target = meterRoute(app, owner, networkInterface)
        fun validate() {
            requireWsVehicle()
            if (revision != meterRevision.toString() || owner != groupOwner || networkInterface != groupInterface ||
                (owner.isEmpty() && target != meterWifi?.route) || target != meterRoute(app, owner, networkInterface))
                throw AppFailure("STALE_RESULT")
        }
        validate()
        val socket = target.connect(HKTP_PORT)
        sockets.add(socket)
        // Socket read timeouts alone cannot interrupt a blocked upload.
        val timeout = scope.launch { delay(45_000); socket.close() }
        try {
            validate()
            socket.soTimeout = 10_000
            val input = java.io.DataInputStream(socket.getInputStream())
            return object : MeterAppConnection {
                override fun readExactly(count: Int) = ByteArray(count).also { input.readFully(it) }
                override fun write(frame: ByteArray) {
                    validate()
                    socket.getOutputStream().write(frame)
                }
                override fun sign(seed: ByteArray, challenge: ByteArray) = ByteArray(64).also {
                    org.bouncycastle.math.ec.rfc8032.Ed25519.sign(seed, 0, challenge, 0, challenge.size, it, 0)
                }
                override fun close() {
                    timeout.cancel()
                    sockets.remove(socket)
                    socket.close()
                }
            }
        } catch (failure: Throwable) {
            timeout.cancel()
            sockets.remove(socket)
            socket.close()
            throw failure
        }
    }

    private fun listPairedMeters(): DeviceHostResult {
        requireBluetoothOta()
        bluetooth(false)?.let { return DeviceHostResult(it) }
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: throw AppFailure("DEVICE_SPP_UNAVAILABLE")
        val peers = adapter.bondedDevices.filter { it.type != BluetoothDevice.DEVICE_TYPE_LE }
            .associateBy { UUID.randomUUID().toString() }
        pairedMeters = peers
        meter("pairedMeters" to JsonArray(peers.map { (id, device) ->
            buildJsonObject {
                put("id", id)
                val name = device.name.orEmpty().filterNot(Char::isISOControl).take(48)
                put("name", listOf(name, device.address.takeLast(5)).filter(String::isNotEmpty).joinToString(" · "))
            }
        }))
        return DeviceHostResult(acknowledged = true)
    }

    private suspend fun pushBluetooth(source: File, confirmation: Map<String, String>) {
        requireBluetoothOta()
        bluetooth(false)?.let { throw AppFailure(it) }
        if (confirmation["flash"] != "true") throw AppFailure("STALE_RESULT")
        val device = pairedMeters[confirmation["id"]] ?: throw AppFailure("STALE_RESULT")
        val serial = generation.get()
        val task = currentCoroutineContext().job
        fun valid() {
            task.ensureActive()
            requireCurrent(true)
            if (generation.get() != serial) throw AppFailure("STALE_RESULT")
        }
        meter("phase" to JsonPrimitive("spp_verify"), "progress" to JsonPrimitive(0), "result" to JsonNull, "sppHash" to JsonNull)
        log("WSOTA1: verify")
        try {
            val hash = runInterruptible(Dispatchers.IO) {
                val pack = MeterPackVerify.extractInnerPack(source)
                try {
                    if (!MeterBluetoothOtaWire.compatible(pack) || !MeterPackVerify.verifyAny(pack) { valid() }.allOk())
                        throw AppFailure("DEVICE_SPP_PACKAGE")
                    valid()
                    requireBluetoothOta()
                    meter("phase" to JsonPrimitive("connect"))
                    device.createRfcommSocketToServiceRecord(MeterBluetoothOtaWire.SPP).use { socket ->
                        sockets.add(socket)
                        // BluetoothSocket has no read timeout. Closing also interrupts connect and blocked writes.
                        val timeout = Runnable { runCatching { socket.close() } }
                        val callback = object : MeterBluetoothOtaWire.Callback {
                            var last = -1
                            override fun checkCurrent() = valid()
                            override fun deadline(milliseconds: Int) {
                                valid()
                                requireBluetoothOta()
                                main.removeCallbacks(timeout)
                                main.postDelayed(timeout, milliseconds.toLong())
                            }
                            override fun beforeInstall() {
                                requireBluetoothOta()
                                if (confirmation["packageId"] != packageId || pairedMeters[confirmation["id"]] != device ||
                                    !socket.isConnected) throw AppFailure("STALE_RESULT")
                                valid()
                                // A lost connection after this point cannot tell us whether the command arrived.
                                meter("phase" to JsonPrimitive("spp_install"), "result" to JsonPrimitive("spp_unknown"))
                                log("WSOTA1: INSTALL")
                            }
                            override fun progress(percent: Int) {
                                if (percent == last) return
                                last = percent
                                if (percent % 25 == 0) log("WSOTA1: $percent%")
                                if (guarded(serial)) meter("phase" to JsonPrimitive("data"), "progress" to JsonPrimitive(percent))
                            }
                        }
                        try {
                            callback.deadline(15000)
                            socket.connect()
                            valid()
                            MeterBluetoothOtaWire.push(pack, socket.inputStream, socket.outputStream, callback)
                        } finally {
                            main.removeCallbacks(timeout)
                            sockets.remove(socket)
                        }
                    }
                } finally { if (pack != source) pack.delete() }
            }
            valid()
            requireBluetoothOta()
            log("WSOTA1: INSTALLING")
            meter("result" to JsonPrimitive("spp_installing"), "sppHash" to JsonPrimitive(hash), "progress" to JsonPrimitive(100))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            log("WSOTA1: failed")
            if (state.value.meter.text("result") == "spp_unknown") throw AppFailure("DEVICE_SPP_UNKNOWN")
            if (failure is AppFailure) throw failure
            throw AppFailure("DEVICE_SPP_FAILED")
        } finally {
            meter("phase" to JsonNull)
        }
    }

    private suspend fun pushPackage(command: DeviceHostCommand) {
        val source = packageFile ?: throw AppFailure("DEVICE_INVALID_DATA")
        if (command.params["packageId"] != packageId || state.value.meter["packageReady"] != JsonPrimitive(true)) throw AppFailure("STALE_RESULT")
        if (command.action == DeviceHostAction.MeterBluetoothPush) return pushBluetooth(source, command.params)
        val port = (command.params["port"] ?: MeterPackPusher.PORT.toString()).toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw AppFailure("DEVICE_INVALID_DATA")
        val flash = command.params["flash"] == "true"
        // 固定传完刷写：刷写标志必须为真，仅推包的旧命令视为过期。
        if (command.action == DeviceHostAction.MeterFlash && !flash) throw AppFailure("STALE_RESULT")
        val serial = generation.get(); val owner = groupOwner; val networkInterface = groupInterface
        val wifi = meterWifi; val revision = meterRevision
        if (wifi?.route == null && owner.isEmpty()) throw AppFailure("DEVICE_NOT_CONNECTED")
        val checkedVersion = if (wifi?.needsCheck == true) state.value.meter.text("wifiVersion").ifBlank {
            throw AppFailure("DEVICE_WIFI_VERSION_FAILED")
        } else null
        val journal = AppLog.application(app, "meter-pack-push").withRun("meter-pack-" + UUID.randomUUID())
        val started = System.nanoTime()
        fun trace(stage: String, detail: String, warn: Boolean = false) {
            val line = "+${(System.nanoTime() - started) / 1_000_000}ms $detail"
            log("OTA: $line")
            AppLog.event(journal, "network", "仪表固件推送", stage, if (warn) "warn" else "info", line)
        }
        val mode = when {
            wifi == null -> "p2p"
            wifi.needsCheck -> "wifi_checked"
            else -> "wifi"
        }
        val phoneOta = command.action == DeviceHostAction.MeterPhoneOta
        val start = if (phoneOta) "phone OTA begin" else "offline push begin"
        trace("start", "$start; runId=${journal.runId}; flash=$flash; route=$mode")
        fun activeRoute() = guarded(serial) && revision == meterRevision
        var lastPercent = -1
        fun progress(sent: Long, total: Long) {
            val percent = (sent * 100 / total.coerceAtLeast(1)).toInt()
            if (percent == lastPercent) return
            if (lastPercent < 0 || percent / 25 > lastPercent / 25) {
                trace("progress", "sent=$sent; total=$total")
            }
            lastPercent = percent
            main.post { if (activeRoute()) meter("progress" to JsonPrimitive(percent)) }
        }
        fun checkVersion(installed: String) {
            if (checkedVersion != null && installed != checkedVersion) throw AppFailure("DEVICE_WIFI_VERSION_FAILED")
        }
        meter("progress" to JsonPrimitive(0), "phase" to JsonPrimitive("connect"), "result" to JsonPrimitive(""))
        var transferStarted = false
        var offlinePhase = "route"
        var result = "transferred"
        try {
            val target = wifi?.route ?: withContext(Dispatchers.IO) { meterRoute(app, owner, networkInterface) }
            fun valid() {
                if (wifi != null) return requireMeterWifi(wifi, serial, revision)
                requireCurrent(true)
                if (!activeRoute() || owner != groupOwner || networkInterface != groupInterface || meterRoute(app, owner, networkInterface) != target) throw AppFailure("STALE_RESULT")
            }
            runInterruptible(Dispatchers.IO) {
                valid()
                offlinePhase = "verify"
                trace("verify", "package verify begin")
                val verified = MeterPackVerify.verifyAny(source) { }
                if (!verified.allOk() || MeterPackVerify.profileForSize(verified.packSize) == null)
                    throw AppFailure("DEVICE_PACKAGE_INVALID")
                valid()
                trace("verify", "package verify ok; bytes=${verified.packSize}")
                offlinePhase = "extract"
                val pack = MeterPackVerify.extractInnerPack(source)
                try {
                    trace("extract", "inner pack ready; bytes=${pack.length()}")
                    if (phoneOta) {
                        offlinePhase = "version"
                        trace("version", "phone OTA handshake begin")
                        val version = MeterOtaWire.packageVersion(pack); val digest = MeterOtaWire.md5(pack)
                        withOtaVersion(target, ::valid) { wire, installed ->
                            checkVersion(installed)
                            offlinePhase = "data"
                            trace("data", "phone OTA handshake complete")
                            main.post { if (activeRoute()) meter("phase" to JsonPrimitive("data"),
                                "installedVersion" to JsonPrimitive(installed), "targetVersion" to JsonPrimitive(version)) }
                            try { wire.push(pack, MeterPackPusher.REMOTE_NAME, version, digest, model()) { sent, total ->
                                valid(); progress(sent, total)
                            } } finally { transferStarted = wire.started }
                        }
                    } else {
                        // 离线整包协议没有版本握手，非标准热点必须在发送前再次核对。
                        if (checkedVersion != null) {
                            offlinePhase = "version"
                            trace("version", "recheck Wi-Fi version")
                            withOtaVersion(target, ::valid) { _, installed -> checkVersion(installed) }
                        }
                        offlinePhase = "pack_check"
                        val outcome = MeterPackPusher.push(target.address, port, { valid(); target.socket().also { sockets.add(it) } }, pack, flash, object : MeterPackPusher.Callback {
                            override fun checkCurrent() = valid()
                            override fun onSocketClosed(socket: Socket) { sockets.remove(socket) }
                            override fun onLog(line: String) = trace(offlinePhase, line)
                            override fun onProgressLog(line: String) = log(line)
                            override fun onConnectAttempt(attempt: Int, local: java.net.InetAddress?, error: Exception?, elapsedMs: Long) {
                                val line = "tcp attempt=$attempt; elapsedMs=$elapsedMs; result=${InstrumentSocketDiagnostics.errorCode(error)}"
                                if (attempt == 1 || error == null) trace("tcp", line) else log("OTA: $line")
                            }
                            override fun onProgress(sent: Long, total: Long) { progress(sent, total) }
                            override fun onPhase(phase: String) {
                                offlinePhase = phase
                                if (phase == "data") transferStarted = true
                                trace(phase, "phase=$phase")
                                main.post { if (activeRoute()) meter("phase" to JsonPrimitive(phase)) }
                            }
                            override fun onFailure(error: Exception) {
                                if (error is AppFailure) trace("guard", "check failed; code=${error.code}", warn = true)
                            }
                        })
                        result = when (outcome) {
                            MeterPackPusher.Result.FLASH_NO_REPLY -> "flash_no_reply"
                            MeterPackPusher.Result.FLASH_DISCONNECTED -> "flash_disconnected"
                            MeterPackPusher.Result.FLASH_REPLY -> "flash_reply"
                            else -> throw AppFailure("DEVICE_REQUEST_FAILED")
                        }
                    }
                    valid()
                } finally { if (pack != source) pack.delete() }
            }
            if (!activeRoute()) throw AppFailure("STALE_RESULT")
        } catch (failure: Exception) {
            val code = (failure as? AppFailure)?.code ?: InstrumentSocketDiagnostics.errorCode(failure)
            trace("failed", "interrupted at $offlinePhase; code=$code", warn = true)
            if (transferStarted) {
                val interrupted = if (phoneOta) "outcome_unknown" else when (offlinePhase) {
                    "data", "drain" -> "flash_not_sent"
                    "wait" -> "flash_unconfirmed"
                    else -> "outcome_unknown"
                }
                meter("result" to JsonPrimitive(interrupted), "phase" to JsonNull)
            } else if (checkedVersion != null && revision == meterRevision) meter("wifiVersion" to JsonNull, "connected" to JsonPrimitive(false))
            throw failure
        }
        requireCurrent(true)
        trace("result", if (phoneOta) "phone OTA result=$result" else "offline push result=$result")
        meter("result" to JsonPrimitive(result), "phase" to JsonPrimitive(""), "progress" to JsonPrimitive(100))
    }
}

/** Existing pairing actor, bound to both shared epochs and native credentials/receipt. */
private class DevicePairingActor(
    private val app: Context, private val repository: AppRepository, private val identity: AppFeatureIdentity,
    private val frame: NativeStore.Session, private val guard: () -> Boolean, private val emit: (JSONObject) -> Unit,
) {
    private val closed = AtomicBoolean()
    private val thread = HandlerThread("shared-device-pairing").apply { start() }
    private val actor = Handler(thread.looper)
    @Volatile private var manager: InductiveKeyManager? = null
    private var leased = false
    private fun current() = !closed.get() && guard() && NativeStore.receiptState(frame) == 1
    private val watch = object : Runnable {
        override fun run() { if (!current()) { close(); return }; manager?.checkSession(); actor.postDelayed(this, 1000) }
    }
    fun start() { actor.post {
        if (!current()) return@post
        if (!InductiveKeyManager.reserveUserTransport()) { emit(InductiveKeyManager.json("state", "error", "reason", "transport_busy")); return@post }
        leased = true
        val next = InductiveKeyManager(app, frame, actor) { value -> if (current()) emit(value) }
        manager = next
        next.configureUserEntry(false) { _ ->
            if (!current()) null else runBlocking(Dispatchers.IO) {
                val reply = repository.callFeature(identity, "vehicle_set_items")
                if (current() && reply.ok && reply.data is JsonArray) JSONArray(reply.data.toString()) else null
            }
        }
        if (current()) { next.refresh(); actor.postDelayed(watch, 1000) } else close()
    } }
    suspend fun pair(): Boolean {
        // 等待 actor 的预检结果；真正发起仍以 Manager 的请求事件为准。
        val result = CompletableDeferred<Boolean>()
        if (!actor.post {
            if (!result.isActive) return@post
            try {
                val held = manager ?: throw AppFailure("DEVICE_NOT_CONNECTED")
                if (!current()) throw AppFailure("STALE_RESULT")
                val value = held.snapshot()
                if (value.optBoolean("busy") || !value.optBoolean("supported2") || value.optInt("generation", -1) == 3 ||
                    !value.optBoolean("ownerVerified") || !value.optBoolean("authorizationFresh") || !value.optBoolean("materialReady") ||
                    value.opt("cloudEnabled") != true || !value.optBoolean("canPair") || value.optBoolean("connected") && value.optInt("bond1", -1) == BluetoothDevice.BOND_BONDED) {
                    emit(value.put("requestRejected", true)); result.complete(false)
                } else {
                    if (!current() || !result.isActive) throw AppFailure("STALE_RESULT")
                    held.requestPairOnly(2); result.complete(true)
                }
            } catch (failure: Exception) { result.completeExceptionally(failure) }
        }) throw AppFailure("STALE_RESULT")
        return try { result.await() } finally { result.cancel() }
    }
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        manager?.setForeground(false)
        actor.post { try { actor.removeCallbacks(watch); manager?.close(); manager = null; if (leased) { leased = false; InductiveKeyManager.releaseUserTransport() } } finally { thread.quitSafely() } }
    }
}
