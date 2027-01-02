@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferenceKeys
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.ui.AndroidDeviceGaugeFormula
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.lswlc33.zeehoshared.SharedProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Buffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.CBPeripheral
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlinx.serialization.json.contentOrNull
import platform.CoreLocation.*
import platform.Foundation.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject
import platform.posix.memcpy
import kotlin.coroutines.resume

public interface IosMeterAppsDelegate {
    public fun wifiAddress(): String?
    public fun sign(seed: NSData, challenge: NSData): NSData?
}

/**
 * Full iOS DeviceHostPort implementation:
 * - Gauge settings & GPS speed (NSUserDefaults + CoreLocation)
 * - BLE transport (CoreBluetooth) for gauge telemetry, controller tuning, external BMS, inductive key
 * - Local-network / Hotspot TCP transport (iOS equivalent for Wi-Fi Direct / P2P) for meter OTA & display controls
 * - Native document picker, URL opener, and UIPasteboard integration
 */
public class IosDeviceHostPort(
    private val repository: AppRepository,
    private val meterApps: IosMeterAppsDelegate?,
    private val presenter: () -> UIViewController?,
    private val surfaces: SystemSurfacesController?,
) : DeviceHostPort {
    private var externalIdentity: AppFeatureIdentity? = null
    private var externalSession: IosDeviceHostSession? = null
    private var externalHomeActive = false
    private var externalPageLeases = 0

    private fun ensureExternalSession(identity: AppFeatureIdentity): IosDeviceHostSession {
        if (identity != externalIdentity) {
            externalSession?.close()
            externalIdentity = identity
            externalSession = IosDeviceHostSession(repository, identity, "external_devices", meterApps, presenter, surfaces)
            externalHomeActive = false
            externalPageLeases = 0
        }
        return requireNotNull(externalSession)
    }

    override fun open(identity: AppFeatureIdentity, route: String): DeviceHostSession {
        if (route != "external_devices" && route != "gauge") {
            return IosDeviceHostSession(repository, identity, route, meterApps, presenter, surfaces)
        }
        val session = ensureExternalSession(identity)
        val page = if (route == "gauge") {
            IosDeviceHostSession(repository, identity, route, meterApps, presenter, surfaces, session.externalFeed)
        } else session
        externalPageLeases += 1
        return IosDeviceHostLease(page) {
            if (page !== session) page.close()
            if (externalSession === session) {
                externalPageLeases = (externalPageLeases - 1).coerceAtLeast(0)
                if (!externalHomeActive && externalPageLeases == 0) {
                    session.close()
                    externalSession = null
                    externalIdentity = null
                }
            }
        }
    }

    override fun homeExternal(identity: AppFeatureIdentity): StateFlow<DeviceExternalSnapshot>? {
        if (identity.vin.isBlank()) {
            externalSession?.close()
            externalSession = null
            externalIdentity = null
            externalHomeActive = false
            externalPageLeases = 0
            return null
        }
        val session = ensureExternalSession(identity)
        externalHomeActive = true
        return session.externalFeed
    }
}

private class IosDeviceHostLease(
    private val delegate: IosDeviceHostSession,
    private val release: () -> Unit,
) : DeviceHostSession {
    private var released = false

    override val state: StateFlow<DeviceHostSnapshot> = delegate.state
    override val defaultFlashPort: Int get() = delegate.defaultFlashPort
    override val supportsBluetoothOta: Boolean get() = delegate.supportsBluetoothOta
    override suspend fun pickMeterAppFile(key: Boolean): ByteArray? = delegate.pickMeterAppFile(key)
    override fun openMeterApps(revision: String): MeterAppConnection = delegate.openMeterApps(revision)
    override fun setScreenAwake(enabled: Boolean) { delegate.setScreenAwake(enabled) }
    override fun gaugeNotificationVisible(): Boolean = delegate.gaugeNotificationVisible()
    override fun keepGaugeNotification() { delegate.keepGaugeNotification() }
    override fun stopGauge() { delegate.stopGauge() }
    override suspend fun perform(command: DeviceHostCommand): DeviceHostResult = delegate.perform(command)
    override suspend fun loadFirmware(file: FirmwareFile, localOnly: Boolean): Boolean = delegate.loadFirmware(file, localOnly)
    override fun close() {
        if (released) return
        released = true
        release()
    }
}

private class IosDeviceHostSession(
    private val repository: AppRepository,
    private val identity: AppFeatureIdentity,
    private val route: String,
    private val meterApps: IosMeterAppsDelegate?,
    private val presenter: () -> UIViewController?,
    private val surfaces: SystemSurfacesController?,
    externalSource: StateFlow<DeviceExternalSnapshot>? = null,
) : DeviceHostSession {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ble = IosBleTransport()
    private var locationManager: CLLocationManager? = null
    private var locationDelegate: GpsSpeedDelegate? = null
    private var pickerSession: BinaryPickerDelegate? = null
    private var closed = false
    private var screenAwakeRequested = false
    private var screenAwakePrevious: Boolean? = null
    private var revisionCounter = 0
    private val gaugeProtocol = SharedProtocol()
    private val gaugeMetrics = LinkedHashMap<String, JsonElement>()
    private val gaugeTimes = mutableMapOf<String, Long>()
    private var gaugeWatch: Job? = null
    private var dashRequested = false
    private var periodRequested = false
    private var gaugeWaitCommand: Int? = null
    private var gaugeWaitDeferred: CompletableDeferred<JsonObject?>? = null
    private var gaugeConnected = false
    private var gaugeDeviceName = ""
    private var gaugeGpsSpeedKph: Double? = null
    private var gaugeBleUpdatedAtMs = 0L
    private var gaugeGpsUpdatedAtMs = 0L
    private val gaugeSurfaceSession = IosAppPlatform().randomId()
    private var gaugeSurfaceJob: Job? = null
    private var gaugeSurfaceActive = false
    private var gaugeSurfaceLastRequestAtMs = 0L
    private var gaugeSurfaceLastUpdatedAtMs = 0L
    private var gaugeSurfaceLastSpeedKph: Double? = null
    private var gaugeSurfaceLastSource = ""

    private var bleSessionId = 0L
    private var controllerPeripheralId: String? = null
    private var selectedControllerChar: IosBleCharacteristicInfo? = null
    private var controllerChars: List<IosBleCharacteristicInfo> = emptyList()
    private val externalDevices = LinkedHashMap<String, DeviceExternalDevice>()
    private var externalProtocol: ExternalBmsProtocol? = null
    private var externalPollJob: Job? = null
    private var externalScanId = 0L
    private var externalLookup: CompletableDeferred<CBPeripheral?>? = null
    private val externalKey = identity.vin.trim().takeIf { route == "external_devices" && it.isNotEmpty() }?.let {
        KEY_EXTERNAL_PREFIX + repository.featureSha256(it.encodeToByteArray())
    }
    private var externalReadings = IosBmsReadings()
    private var externalWriteWithResponse: Boolean = true
    private var externalWriteServiceUuid: String = ""
    private var externalWriteCharUuid: String = ""
    private var externalNotifyCharUuid: String = ""
    private var externalActiveSecret: String? = null

    private var discoveredMeters: List<IosMeterEndpoint> = emptyList()
    private var selectedMeterHost: String? = null
    override val defaultFlashPort: Int get() = 10086
    private var selectedMeterPort: Int = IosMeterNetworkClient.DEFAULT_OTA_PORT
    private var selectedMeterName: String = ""
    private var meterRevision = 0
    private var pickedPackageName: String = ""
    private var pickedPackageBytes: ByteArray? = null
    private var firmwareFile: FirmwareFile? = null
    private var packageLocalOnly = false
    private var meterPackageId = 0
    private var pickedAudioName: String = ""
    private var pickedAudioBytes: ByteArray? = null
    private val meterLogs = mutableListOf<String>()

    private val mutable = MutableStateFlow(initialSnapshot())
    override val state: StateFlow<DeviceHostSnapshot> = mutable.asStateFlow()
    internal val externalFeed: StateFlow<DeviceExternalSnapshot> = state
        .map { it.external }
        .stateIn(scope, SharingStarted.Eagerly, state.value.external)

    init {
        if (route == "external_devices" || route == "gauge") scope.launch(Dispatchers.Main) {
            repository.state.collect {
                if (!closed && !repository.featureIdentityCurrent(identity)) close()
            }
        }
        if (externalSource != null) scope.launch {
            externalSource.collect { reading ->
                if (repository.featureIdentityCurrent(identity)) mutable.update { it.copy(external = reading) }
            }
        }
        if (route == "external_devices" && externalKey != null && ble.isAuthorized()) {
            scope.launch {
                val sessionId = bleSessionId
                val on = ble.waitForPoweredOn(1_500L)
                if (!activeBleSession(sessionId)) return@launch
                mutable.update { snap -> snap.copy(external = snap.external.copy(permissionGranted = ble.isAuthorized(), bluetoothEnabled = on)) }
                val remembered = state.value.external.remembered
                if (on && remembered != null && activeBleSession(sessionId)) {
                    delay(250L)
                    val current = state.value.external
                    if (activeBleSession(sessionId) && !current.connected && !current.busy && !current.scanning &&
                        current.remembered?.family != DeviceExternalFamily.LANBAO) handleExternalRetry(remembered.id)
                }
            }
        }
    }

    private val appObservers = if (route != "gauge" && route != "ota_push" && (route != "app_center" || meterApps == null)) emptyList() else {
        val center = NSNotificationCenter.defaultCenter
        if (route == "app_center" && meterApps != null) {
            scope.launch {
                while (!closed) {
                    val phone = meterApps.wifiAddress().orEmpty()
                    if (state.value.meter.text("wifiPhone") != phone) updateAppNetwork(phone)
                    delay(1_000)
                }
            }
        }
        listOf(UIApplicationWillResignActiveNotification, UIApplicationDidBecomeActiveNotification).map { event ->
            center.addObserverForName(event, null, NSOperationQueue.mainQueue) {
                val foreground = event == UIApplicationDidBecomeActiveNotification
                mutable.update { it.copy(foreground = foreground) }
                if (route == "gauge") applyScreenAwake()
                if (route == "ota_push" && !foreground) {
                    discoveredMeters = emptyList()
                    // An in-flight push disconnects in its finally block after recording any partial write.
                    if (state.value.meter.text("phase") != "data") handleMeterStop()
                }
                if (route == "app_center" && meterApps != null) updateAppNetwork(meterApps.wifiAddress().orEmpty())
            }
        }
    }

    private fun updateAppNetwork(phone: String) {
        val address = when (phone.substringBeforeLast('.')) {
            "192.168.0", "192.168.49" -> phone.substringBeforeLast('.') + ".1"
            else -> ""
        }
        val revision = (++meterRevision).toString()
        mutable.update { it.copy(meter = buildJsonObject {
            put("revision", revision)
            put("wifiPhone", phone)
            put("wifiAddress", address.takeIf { it != phone }.orEmpty())
        }) }
    }

    private suspend fun ensureBluetoothAuthorized(explicit: Boolean): Boolean {
        if (ble.isAuthorized()) return true
        if (!explicit) return false
        ble.requestAuthorizationIfNeeded(true)
        return ble.awaitAuthorization()
    }

    private fun requireWsVehicle() {
        val modes = NSUserDefaults(suiteName = CouiThemePreferenceKeys.STORE)
            .stringForKey(CouiThemePreferenceKeys.WS_VEHICLES).orEmpty().split(',')
        if (closed || route != "app_center" || !state.value.foreground || !repository.featureIdentityCurrent(identity) ||
            identity.vin.isBlank() || repository.featureSha256(identity.vin.encodeToByteArray()) !in modes)
            throw AppFailure("STALE_RESULT")
    }

    override suspend fun pickMeterAppFile(key: Boolean): ByteArray? {
        requireWsVehicle()
        return pickBinaryFile(listOf(UTTypeData), if (key) HK_KEY_LIMIT else HKP_LIMIT)?.second
    }

    override fun openMeterApps(revision: String): MeterAppConnection {
        val delegate = checkNotNull(meterApps)
        val meter = state.value.meter
        val phone = meter.text("wifiPhone")
        val address = meter.text("wifiAddress")
        fun validate() {
            requireWsVehicle()
            if (address.isBlank() || revision != state.value.meter.text("revision") ||
                meter != state.value.meter || delegate.wifiAddress() != phone) throw AppFailure("STALE_RESULT")
        }
        validate()
        return IosMeterNetworkClient.openMeterApps(address, phone, delegate, ::validate)
    }

    private fun initialSnapshot(): DeviceHostSnapshot {
        val policy = AndroidDeviceGaugeFormula
        fun current(key: String, default: Int) = defaults.integerForKey(key).toInt()
            .takeIf { it in policy.CURRENT_RANGE_A } ?: default
        val gpsMode = defaults.stringForKey(KEY_GPS_MODE).orEmpty().ifBlank { "off" }
        val remembered = loadRememberedExternal()
        return DeviceHostSnapshot(
            powerFormula = defaults.stringForKey(KEY_POWER_FORMULA) ?: policy.DEFAULT_POWER_FORMULA,
            maxOutputCurrentA = current(KEY_MAX_OUTPUT_CURRENT_A, policy.DEFAULT_MAX_OUTPUT_CURRENT_A),
            maxRegenCurrentA = current(KEY_MAX_REGEN_CURRENT_A, policy.DEFAULT_MAX_REGEN_CURRENT_A),
            boostStyle = policy.normalizeBoostStyle(defaults.stringForKey(KEY_BOOST_STYLE)),
            boostThresholdA = current(KEY_BOOST_THRESHOLD_A, policy.DEFAULT_BOOST_THRESHOLD_A),
            nitroTimerEnabled = defaults.boolForKey(KEY_NITRO_TIMER_ENABLED),
            nitroCooldownSeconds = defaults.integerForKey(KEY_NITRO_COOLDOWN_SECONDS).toInt()
                .takeIf { it in policy.NITRO_COOLDOWN_RANGE_SECONDS } ?: policy.DEFAULT_NITRO_COOLDOWN_SECONDS,
            useGpsAbove45 = gpsMode != "off",
            gpsMode = gpsMode,
            external = DeviceExternalSnapshot(
                remembered = remembered,
                needsMatchingCode = remembered?.family == DeviceExternalFamily.LANBAO,
                bluetoothSupported = true,
                bluetoothEnabled = ble.isPoweredOn(),
                permissionGranted = ble.isAuthorized(),
                vehicleAvailable = identity.vin.isNotBlank(),
            ),
            foreground = (route != "gauge" && route != "ota_push") ||
                UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive,
        )
    }

    override fun setScreenAwake(enabled: Boolean) {
        screenAwakeRequested = enabled
        applyScreenAwake()
    }

    private fun applyScreenAwake() {
        val app = UIApplication.sharedApplication
        val shouldHold = route == "gauge" && screenAwakeRequested && state.value.foreground && !closed
        if (shouldHold) {
            if (screenAwakePrevious == null) {
                screenAwakePrevious = app.idleTimerDisabled
                app.idleTimerDisabled = true
            }
        } else {
            screenAwakePrevious?.let { app.idleTimerDisabled = it }
            screenAwakePrevious = null
        }
    }

    override suspend fun perform(command: DeviceHostCommand): DeviceHostResult {
        if (closed) return DeviceHostResult("STALE", false)
        if (!repository.featureIdentityCurrent(identity)) return DeviceHostResult("STALE_RESULT", false)
        if (route == "ota_push" && !state.value.foreground) return DeviceHostResult("STALE_RESULT", false)
        return when (command.action) {
            DeviceHostAction.GaugeFormula -> handleGaugeFormula(command.params["formula"].orEmpty())
            DeviceHostAction.GaugeMaxOutputCurrent -> handleGaugeMaxOutputCurrent(command.params["amps"].orEmpty())
            DeviceHostAction.GaugeMaxRegenCurrent -> handleGaugeMaxRegenCurrent(command.params["amps"].orEmpty())
            DeviceHostAction.GaugeBoostStyle -> handleGaugeBoostStyle(command.params["style"].orEmpty())
            DeviceHostAction.GaugeBoostThreshold -> handleGaugeBoostThreshold(command.params["amps"].orEmpty())
            DeviceHostAction.GaugeNitroTimer -> {
                val enabled = command.params["enabled"]?.toBooleanStrictOrNull() ?: return DeviceHostResult("FAILED", false)
                defaults.setBool(enabled, forKey = KEY_NITRO_TIMER_ENABLED)
                mutable.update { it.copy(nitroTimerEnabled = enabled) }
                DeviceHostResult("DEVICE_SAVED", true)
            }
            DeviceHostAction.GaugeNitroCooldown -> {
                val seconds = command.params["seconds"]?.toIntOrNull()
                    ?.takeIf { it in AndroidDeviceGaugeFormula.NITRO_COOLDOWN_RANGE_SECONDS } ?: return DeviceHostResult("FAILED", false)
                defaults.setInteger(seconds.toLong(), forKey = KEY_NITRO_COOLDOWN_SECONDS)
                mutable.update { it.copy(nitroCooldownSeconds = seconds) }
                DeviceHostResult("DEVICE_SAVED", true)
            }
            DeviceHostAction.GaugeGps -> handleGaugeGps(command.params["mode"].orEmpty())

            DeviceHostAction.GaugeConnect -> {
                if (gaugeConnected) return DeviceHostResult("DEVICE_SAVED", true)
                if (state.value.gauge["busy"] == JsonPrimitive(true)) return DeviceHostResult("STALE_RESULT", false)
                val sessionId = ++bleSessionId
                updateGaugeProgress("connecting")
                try {
                    handleGaugeConnect(sessionId, command.params)
                } finally {
                    if (activeBleSession(sessionId) && !gaugeConnected) resetGaugeSession("disconnected", "cancelled")
                }
            }
            DeviceHostAction.GaugeDisconnect -> {
                resetGaugeSession("disconnected", "")
                DeviceHostResult("DEVICE_SAVED", true)
            }

            DeviceHostAction.ControllerConnect -> handleControllerConnect(command.params)
            DeviceHostAction.ControllerSelect -> handleControllerSelect(command.params)
            DeviceHostAction.ControllerWrite -> handleControllerWrite(command.params)

            DeviceHostAction.ExternalScan -> handleExternalScan()
            DeviceHostAction.ExternalStopScan -> handleExternalStopScan()
            DeviceHostAction.ExternalConnect -> handleExternalConnect(command.params)
            DeviceHostAction.ExternalDisconnect -> handleExternalDisconnect()
            DeviceHostAction.ExternalRetry -> handleExternalRetry(command.params["id"], command.params["secret"])
            DeviceHostAction.ExternalForget -> handleExternalForget(command.params["id"])
            DeviceHostAction.ExternalPermissionSettings -> openAppSettings()


            DeviceHostAction.InductiveRefresh -> handleInductive(explicit = command.params["explicit"] == "true")
            DeviceHostAction.InductivePair -> handleInductive(explicit = true, pair = true)

            DeviceHostAction.MeterScan -> handleMeterScan()
            DeviceHostAction.MeterStop -> handleMeterStop()
            DeviceHostAction.MeterConnect -> handleMeterConnect(command.params["id"].orEmpty())
            DeviceHostAction.MeterDetect -> handleMeterDetect()
            DeviceHostAction.MeterPickPackage -> handleMeterPickPackage()
            DeviceHostAction.MeterBluetoothPeers, DeviceHostAction.MeterBluetoothPush -> DeviceHostResult("DEVICE_SPP_UNAVAILABLE")
            DeviceHostAction.MeterFlash -> handleMeterPushOta(command, phoneOta = false)
            DeviceHostAction.MeterPhoneOta -> handleMeterPushOta(command, phoneOta = true)
            DeviceHostAction.MeterActualSpeed -> handleMeterActualSpeed(command.params)
            DeviceHostAction.MeterCardCount -> handleMeterCard(command.params, cardCount = true)
            DeviceHostAction.MeterOpacity -> handleMeterCard(command.params, cardCount = false)
            DeviceHostAction.MeterKey -> handleMeterKey(command.params)
            DeviceHostAction.MeterPickAudio -> handleMeterPickAudio()
            DeviceHostAction.MeterAudio -> handleMeterSendAudio(command.params["slot"].orEmpty())
            DeviceHostAction.MeterCopyLog -> handleMeterCopyLog()
        }
    }

    private fun handleGaugeFormula(raw: String): DeviceHostResult {
        val trimmed = raw.trim().take(AndroidDeviceGaugeFormula.MAX_FORMULA_LENGTH)
        defaults.setObject(trimmed, forKey = KEY_POWER_FORMULA)
        defaults.synchronize()
        mutable.update { it.copy(powerFormula = trimmed) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeMaxOutputCurrent(ampsStr: String): DeviceHostResult {
        val amps = ampsStr.trim().toIntOrNull()?.takeIf { it in AndroidDeviceGaugeFormula.CURRENT_RANGE_A }
            ?: return DeviceHostResult("FAILED", false)
        defaults.setInteger(amps.toLong(), forKey = KEY_MAX_OUTPUT_CURRENT_A)
        defaults.synchronize()
        mutable.update { it.copy(maxOutputCurrentA = amps) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeMaxRegenCurrent(ampsStr: String): DeviceHostResult {
        val amps = ampsStr.trim().toIntOrNull()?.takeIf { it in AndroidDeviceGaugeFormula.CURRENT_RANGE_A }
            ?: return DeviceHostResult("FAILED", false)
        defaults.setInteger(amps.toLong(), forKey = KEY_MAX_REGEN_CURRENT_A)
        defaults.synchronize()
        mutable.update { it.copy(maxRegenCurrentA = amps) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeBoostStyle(style: String): DeviceHostResult {
        val normalized = AndroidDeviceGaugeFormula.normalizeBoostStyle(style)
        defaults.setObject(normalized, forKey = KEY_BOOST_STYLE)
        defaults.synchronize()
        mutable.update { it.copy(boostStyle = normalized) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeBoostThreshold(ampsStr: String): DeviceHostResult {
        val amps = ampsStr.trim().toIntOrNull()?.takeIf { it in AndroidDeviceGaugeFormula.CURRENT_RANGE_A }
            ?: return DeviceHostResult("FAILED", false)
        defaults.setInteger(amps.toLong(), forKey = KEY_BOOST_THRESHOLD_A)
        defaults.synchronize()
        mutable.update { it.copy(boostThresholdA = amps) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeGps(mode: String): DeviceHostResult {
        val normalized = if (mode in setOf("off", "above_45", "always")) mode else "off"
        defaults.setObject(normalized, forKey = KEY_GPS_MODE)
        defaults.synchronize()
        if (normalized == "off") {
            stopGpsUpdates()
            mutable.update { it.copy(gpsMode = "off", useGpsAbove45 = false, gpsPermissionDenied = false) }
            if (gaugeConnected) publishGaugeTelemetry() else stopGaugeSurface()
            return DeviceHostResult("DEVICE_SAVED", true)
        }
        val started = startGpsUpdates()
        mutable.update { it.copy(gpsMode = normalized, useGpsAbove45 = true, gpsPermissionDenied = !started) }
        if (gaugeConnected || normalized == "always") publishGaugeTelemetry() else stopGaugeSurface()
        return if (started) DeviceHostResult("DEVICE_SAVED", true) else DeviceHostResult("PERMISSION_REQUIRED", false)
    }

    private fun startGpsUpdates(): Boolean {
        if (!CLLocationManager.locationServicesEnabled()) return false
        val mgr = locationManager ?: CLLocationManager().also {
            it.desiredAccuracy = kCLLocationAccuracyBestForNavigation
            locationManager = it
        }
        val status = mgr.authorizationStatus
        if (status == kCLAuthorizationStatusDenied || status == kCLAuthorizationStatusRestricted) return false
        val delegate = GpsSpeedDelegate { speedKph, sampledAt ->
            gaugeGpsSpeedKph = speedKph
            gaugeGpsUpdatedAtMs = sampledAt
            if (gaugeConnected || mutable.value.gpsMode == "always") publishGaugeTelemetry()
        }
        locationDelegate = delegate
        mgr.delegate = delegate
        if (status == kCLAuthorizationStatusNotDetermined) mgr.requestWhenInUseAuthorization() else mgr.startUpdatingLocation()
        return true
    }

    private fun stopGpsUpdates() {
        locationManager?.stopUpdatingLocation()
        locationManager?.delegate = null
        locationDelegate = null
        gaugeGpsSpeedKph = null
        gaugeGpsUpdatedAtMs = 0L
    }

    private fun resetGaugeSession(state: String, reason: String) {
        bleSessionId++
        ble.stopScan()
        gaugeWatch?.cancel()
        gaugeWatch = null
        dashRequested = false
        periodRequested = false
        gaugeConnected = false
        gaugeDeviceName = ""
        stopGaugeSurface()
        gaugeBleUpdatedAtMs = 0L
        stopGpsUpdates()
        clearGaugeMetrics()
        gaugeProtocol.clearStream()
        gaugeWaitCommand = null
        val pending = gaugeWaitDeferred
        gaugeWaitDeferred = null
        ble.disconnect()
        mutable.update {
            it.copy(gauge = buildJsonObject {
                put("state", state)
                put("connected", false)
                put("busy", false)
                if (reason.isNotEmpty()) put("reason", reason)
            })
        }
        pending?.complete(null)
    }

    private fun updateGaugeProgress(state: String, reason: String = "") {
        mutable.update {
            it.copy(gauge = buildJsonObject {
                put("state", state)
                put("connected", false)
                put("busy", true)
                if (reason.isNotEmpty()) put("reason", reason)
            })
        }
    }

    private fun clearGaugeMetrics() {
        gaugeTimes.clear()
        gaugeMetrics.clear()
    }

    // Lock state and raw odometer fields alone leave the instrument panel blank.
    private fun hasGaugeReadings() = gaugeTimes.keys.any {
        it == "speedKph" || it == "powerDeltaRaw" || it == "voltageV" || it == "socPercent" || it == "tempC"
    }

    private fun expireGaugeMetrics(now: Long) {
        val gpsExpired = gaugeGpsSpeedKph != null && now - gaugeGpsUpdatedAtMs !in 0L until 5_000L
        if (gpsExpired) gaugeGpsSpeedKph = null
        val expired = gaugeTimes.filter { (key, at) ->
            now < at || now - at >= when (key) {
                "speedKph", "modeRaw", "lightRaw", "voltageV", "powerDeltaRaw", "powerRaw" -> 5_000L
                else -> 15_000L
            }
        }.keys
        if (expired.isEmpty() && !gpsExpired) return
        expired.forEach { gaugeTimes.remove(it); gaugeMetrics.remove(it) }
        if ("speedKph" in expired) gaugeBleUpdatedAtMs = 0L
        if (gaugeConnected) publishGaugeTelemetry()
    }

    private fun stopGaugeSurface(closeAfter: Boolean = false) {
        if (!gaugeSurfaceActive) {
            if (closeAfter) {
                val stopping = gaugeSurfaceJob
                scope.launch { stopping?.join(); scope.cancel() }
            }
            return
        }
        gaugeSurfaceJob?.cancel()
        gaugeSurfaceActive = false
        gaugeSurfaceLastRequestAtMs = 0L
        gaugeSurfaceLastUpdatedAtMs = 0L
        gaugeSurfaceLastSpeedKph = null
        gaugeSurfaceLastSource = ""
        gaugeSurfaceJob = scope.launch {
            surfaces?.stopGauge(identity, gaugeSurfaceSession)
            if (closeAfter) scope.cancel()
        }
    }

    private fun publishGaugeSurface(speedKph: Double, source: String, updatedAt: Long) {
        if (surfaces == null || !surfaces.state.value.design.liveGauge || updatedAt <= 0L || speedKph !in 0.0..400.0) return
        val now = IosAppPlatform().nowMillis()
        if (updatedAt == gaugeSurfaceLastUpdatedAtMs && speedKph == gaugeSurfaceLastSpeedKph && source == gaugeSurfaceLastSource) return
        if (now - gaugeSurfaceLastRequestAtMs < 500L || gaugeSurfaceJob?.isActive == true) return
        gaugeSurfaceActive = true
        gaugeSurfaceLastRequestAtMs = now
        gaugeSurfaceLastUpdatedAtMs = updatedAt
        gaugeSurfaceLastSpeedKph = speedKph
        gaugeSurfaceLastSource = source
        gaugeSurfaceJob = scope.launch {
            surfaces.publishGauge(identity, gaugeSurfaceSession, source, speedKph, updatedAt)
        }
    }

    private fun publishGaugeTelemetry() {
        if (!gaugeConnected && mutable.value.gauge["busy"] == JsonPrimitive(true)) return
        val vehicleSpeed = (gaugeMetrics["speedKph"] as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)
        val gpsSpeed = when (mutable.value.gpsMode) {
            "always" -> gaugeGpsSpeedKph
            "above_45" -> gaugeGpsSpeedKph?.takeIf { vehicleSpeed != null && vehicleSpeed >= 45.0 }
            else -> null
        }
        val output = buildJsonObject {
            put("state", if (gaugeConnected) "connected" else "disconnected")
            put("connected", gaugeConnected)
            put("busy", false)
            if (gaugeDeviceName.isNotEmpty()) put("deviceName", gaugeDeviceName)
            gaugeMetrics.forEach { (k, v) -> put(k, v) }
            (gpsSpeed ?: vehicleSpeed)?.let { put("speedKph", it) }
            put("gps", gpsSpeed != null)
        }
        mutable.update { it.copy(gauge = output) }
        val speed = (gpsSpeed ?: vehicleSpeed)?.takeIf(Double::isFinite)
        val updatedAt = if (gpsSpeed != null) gaugeGpsUpdatedAtMs else gaugeBleUpdatedAtMs
        if (speed == null || updatedAt <= 0L) return stopGaugeSurface()
        publishGaugeSurface(speed, if (gpsSpeed != null) "gps" else "ble", updatedAt)
    }

    private suspend fun loadGaugeBleMaterial(): Triple<String, String, String>? {
        val snapshot = repository.state.value
        val vehicle = snapshot.vehicle ?: return null
        if (vehicle.stale || vehicle.retained || vehicle.shared || vehicle.vin != identity.vin) return null
        suspend fun fetch(endpoint: String): JsonObject? = try {
            repository.callFeature(identity, endpoint).takeIf { it.live }?.obj()
        } catch (_: AppFailure) {
            null
        }
        fun matches(obj: JsonObject): Boolean = obj.text("sharedFlag") !in setOf("1", "true") &&
            listOf("vinNo", "vin").all { key -> obj.text(key).let { it.isBlank() || it == identity.vin } }
        fun material(obj: JsonObject?): Pair<String, String>? {
            val enc = obj?.get("encryptInfo") as? JsonObject ?: return null
            val key = enc.text("key").trim()
            val value = enc.text("encryptValue").trim()
            if (key.isEmpty() || value.length != 128 || value.any { it.digitToIntOrNull(16) == null }) return null
            return key to value
        }
        val cachedHome = snapshot.responses["vehicle_home"]?.takeIf { it.live }?.obj()
        val cachedSettings = snapshot.responses["vehicle_set_info"]?.takeIf { it.live }?.obj()
        val home = cachedHome?.takeIf { matches(it) && (material(it) != null || material(cachedSettings) != null) }
            ?: fetch("vehicle_home") ?: cachedHome ?: return null
        if (!matches(home) || listOf("vinNo", "vin").none { home.text(it) == identity.vin }) return null
        val homeMac = home.text("bluetoothAddress").trim()
        val settings = if (material(home) == null || homeMac.isBlank()) {
            cachedSettings?.takeIf { matches(it) && (material(it) != null || material(home) != null) } ?: fetch("vehicle_set_info")
        } else null
        if (settings != null && !matches(settings)) return null
        val (key, value) = material(home) ?: material(settings) ?: return null
        return Triple(homeMac.ifBlank { settings?.text("bluetoothAddress").orEmpty().trim() }, key, value)
    }

    private fun macToBytes(mac: String): ByteArray? {
        val clean = mac.replace(":", "").replace("-", "").trim()
        if (clean.length != 12) return null
        return hexToBytes(clean)
    }

    private fun containsSubarray(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        for (i in 0..(haystack.size - needle.size)) {
            var ok = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) { ok = false; break }
            }
            if (ok) return true
        }
        return false
    }

    private fun gaugeMatchScore(dev: IosBleScannedDevice, mac: String): Int {
        var score = 0
        if (dev.serviceUuids.any { it.contains("B354", ignoreCase = true) }) score += 100
        val macBytes = macToBytes(mac)
        if (macBytes != null && dev.manufacturerData.isNotEmpty()) {
            if (containsSubarray(dev.manufacturerData, macBytes) || containsSubarray(dev.manufacturerData, macBytes.reversedArray())) {
                score += 80
            }
        }
        val upperName = dev.name.uppercase().replace(":", "").replace("-", "")
        val cleanMac = mac.replace(":", "").replace("-", "").uppercase()
        if (cleanMac.length == 12 && (upperName.contains(cleanMac.takeLast(6)) || upperName.contains(cleanMac.takeLast(4)))) {
            score += 60
        }
        if (upperName.contains("ZEEHO") || upperName.contains("CFMOTO") || upperName.contains("TBOX")) {
            score += 40
        }
        return score
    }

    private fun discoverKnownGaugeCandidates(mac: String): List<CBPeripheral> {
        val ordered = LinkedHashMap<String, CBPeripheral>()
        fun add(p: CBPeripheral) { val key = p.identifier.UUIDString; if (!ordered.containsKey(key)) ordered[key] = p }
        val cleanMac = mac.replace(":", "").replace("-", "").uppercase()
        // Prefer the peripheral previously verified for this vehicle over nearby peers.
        val savedUuid = defaults.stringForKey(KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin).orEmpty()
        if (savedUuid.isNotBlank()) {
            ble.retrievePeripheral(savedUuid)?.let(::add)
        }
        ble.retrieveConnectedPeripherals(listOf(ZeehoBleUuids.BLE1_SERVICE)).forEach(::add)
        // System-bonded HID peripherals whose name explicitly matches this vehicle.
        ble.retrieveConnectedPeripherals(listOf(ZeehoBleUuids.HID_SERVICE)).forEach { p ->
            val n = p.name.orEmpty().uppercase().replace(":", "").replace("-", "")
            val macMatch = cleanMac.length == 12 && (n.contains(cleanMac.takeLast(6)) || n.contains(cleanMac.takeLast(4)))
            if (macMatch || n.contains("ZEEHO") || n.contains("CFMOTO") || n.contains("TBOX")) add(p)
        }
        return ordered.values.toList()
    }

    private suspend fun scanGaugeCandidates(sessionId: Long, mac: String, excludeIds: Set<String>): List<CBPeripheral> {
        val ordered = LinkedHashMap<String, CBPeripheral>()
        fun add(p: CBPeripheral) {
            val key = p.identifier.UUIDString
            if (key !in excludeIds && !ordered.containsKey(key)) ordered[key] = p
        }
        // 1. Filtered scan for BLE1 service UUID.
        val serviceHits = LinkedHashMap<String, IosBleScannedDevice>()
        val firstHit = CompletableDeferred<Unit>()
        ble.startScan(listOf(ZeehoBleUuids.BLE1_SERVICE)) { dev ->
            if (dev.id !in excludeIds) {
                serviceHits[dev.id] = dev
                if (!firstHit.isCompleted) firstHit.complete(Unit)
            }
        }
        withTimeoutOrNull(2_500L) { firstHit.await() }
        if (serviceHits.isNotEmpty()) delay(400L)
        if (!activeBleSession(sessionId)) return emptyList()
        ble.stopScan()
        serviceHits.values.sortedByDescending { gaugeMatchScore(it, mac) * 1000 + it.rssi }.forEach { add(it.peripheral) }
        if (ordered.isNotEmpty()) return ordered.values.toList()
        // 2. Unfiltered scan matching MAC in manufacturer data or vehicle name.
        val broadHits = LinkedHashMap<String, IosBleScannedDevice>()
        val broadStrong = CompletableDeferred<Unit>()
        ble.startScan(emptyList()) { dev ->
            if (dev.id in excludeIds) return@startScan
            val score = gaugeMatchScore(dev, mac)
            if (score > 0) {
                broadHits[dev.id] = dev
                if (score >= 80 && !broadStrong.isCompleted) broadStrong.complete(Unit)
            }
        }
        withTimeoutOrNull(4_500L) { broadStrong.await() }
        if (!activeBleSession(sessionId)) return emptyList()
        ble.stopScan()
        broadHits.values.sortedByDescending { gaugeMatchScore(it, mac) * 1000 + it.rssi }.forEach { add(it.peripheral) }
        return ordered.values.toList()
    }

    private suspend fun tryConnectGaugeCandidates(sessionId: Long, candidates: List<CBPeripheral>): Pair<CBPeripheral?, String> {
        var lastError = "connect_failed"
        for (candidate in candidates.take(4)) {
            if (!activeBleSession(sessionId)) return null to "cancelled"
            gaugeProtocol.clearStream()
            clearGaugeMetrics()
            val chars = ble.connect(
                peripheral = candidate,
                serviceUuids = setOf(ZeehoBleUuids.BLE1_SERVICE),
                onNotify = { _, bytes -> if (activeBleSession(sessionId)) handleGaugeNotify(bytes) },
                onDisconnect = {
                    if (activeBleSession(sessionId) && (gaugeConnected || dashRequested || gaugeWaitDeferred != null)) {
                        resetGaugeSession("disconnected", "gatt_disconnected")
                    }
                },
            )
            if (chars == null) {
                lastError = "connect_failed"
                continue
            }
            val hasBle1Write = chars.any {
                ExternalBmsIdentity.normalizeUuid(it.serviceUuid) == ZeehoBleUuids.BLE1_SERVICE &&
                    it.writable && ExternalBmsIdentity.normalizeUuid(it.uuid) == ZeehoBleUuids.WRITE_CHAR
            }
            val hasBle1Notify = chars.any {
                ExternalBmsIdentity.normalizeUuid(it.serviceUuid) == ZeehoBleUuids.BLE1_SERVICE &&
                    it.notifiable && ExternalBmsIdentity.normalizeUuid(it.uuid) == ZeehoBleUuids.NOTIFY_CHAR
            }
            if (hasBle1Write && hasBle1Notify) return candidate to ""
            lastError = "service_missing"
            ble.disconnect()
        }
        return null to lastError
    }
    private fun handleGaugeNotify(bytes: ByteArray) {
        if (bytes.isEmpty() || closed) return
        val nowMs = IosAppPlatform().nowMillis()
        val decodedText = gaugeProtocol.feedFramesJSON(bytes.toHex(), nowMs)
        val parsed = runCatching { Json.parseToJsonElement(decodedText).jsonObject }.getOrNull() ?: return
        val frames = parsed["frames"] as? JsonArray ?: return
        var telemetryUpdated = false
        for (element in frames) {
            val frame = element as? JsonObject ?: continue
            val cmd = frame["command"]?.jsonPrimitive?.intOrNull ?: continue
            val fields = frame["fields"] as? JsonObject ?: continue
            if ("error" in fields || fields["ambiguous"] == JsonPrimitive(true)) continue
            val data = cmd == BLE1_DASH_RESULT || cmd == BLE1_PERIOD_RESULT
            if (data) {
                if (cmd == BLE1_DASH_RESULT && !dashRequested || cmd == BLE1_PERIOD_RESULT && !periodRequested) continue
                val telemetry = frame["telemetry"] as? JsonObject ?: continue
                if (telemetry.isEmpty()) continue
                if ("speedKph" in telemetry) gaugeBleUpdatedAtMs = nowMs
                telemetry.forEach { (k, v) -> gaugeMetrics[k] = v; gaugeTimes[k] = nowMs }
                telemetryUpdated = true
            }
            val expected = gaugeWaitCommand ?: continue
            val streamReply = expected == BLE1_DEFAULT_RESULT && cmd == BLE1_DASH_RESULT ||
                expected == BLE1_PERIOD_ACK && cmd == BLE1_PERIOD_RESULT
            if (cmd != expected && !streamReply) continue
            val waiter = gaugeWaitDeferred
            gaugeWaitCommand = null
            gaugeWaitDeferred = null
            waiter?.complete(frame)
        }
        if (telemetryUpdated && gaugeConnected) publishGaugeTelemetry()
    }

    private suspend fun sendGaugeCommand(command: Int, payloadHex: String, expectCommand: Int, timeoutMs: Long): Pair<JsonObject?, String> {
        val frameHex = gaugeProtocol.encodeFrameHex(command, payloadHex)
        if (frameHex.startsWith("error:")) return null to "encode_failed"
        val frameBytes = hexToBytes(frameHex) ?: return null to "encode_failed"
        val deferred = CompletableDeferred<JsonObject?>()
        gaugeWaitCommand = expectCommand
        gaugeWaitDeferred = deferred
        val written = ble.write(
            characteristicUuid = ZeehoBleUuids.WRITE_CHAR,
            payload = frameBytes,
            withResponse = true,
            serviceUuid = ZeehoBleUuids.BLE1_SERVICE,
        )
        if (!written) {
            if (gaugeWaitDeferred === deferred) { gaugeWaitCommand = null; gaugeWaitDeferred = null }
            return null to "write_failed"
        }
        val reply = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (gaugeWaitDeferred === deferred) { gaugeWaitCommand = null; gaugeWaitDeferred = null }
        return if (reply != null) reply to "" else null to "auth_timeout"
    }

    private suspend fun handleGaugeConnect(sessionId: Long, params: Map<String, String>): DeviceHostResult {
        val silent = params["silent"] == "true"
        val authorized = ensureBluetoothAuthorized(!silent)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (!authorized) {
            resetGaugeSession("error", "PERMISSION_REQUIRED")
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        val powered = ble.waitForPoweredOn()
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (!powered) {
            resetGaugeSession("error", "BLUETOOTH_REQUIRED")
            return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        }
        updateGaugeProgress("connecting", "loading_material")
        val material = loadGaugeBleMaterial()
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (material == null) {
            resetGaugeSession("error", "missing_bluetooth_material")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val (bleMac, aesKey, encryptValueHex) = material
        updateGaugeProgress("connecting", "scanning")
        val known = discoverKnownGaugeCandidates(bleMac)
        var target: CBPeripheral? = null
        var lastConnectError = "no_devices"
        if (known.isNotEmpty()) {
            updateGaugeProgress("connecting", "connecting")
            val (hit, err) = tryConnectGaugeCandidates(sessionId, known)
            if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
            target = hit
            if (hit == null) lastConnectError = err
        }
        if (target == null) {
            updateGaugeProgress("connecting", "scanning")
            val tried = known.take(4).map { it.identifier.UUIDString }.toSet()
            val scanned = scanGaugeCandidates(sessionId, bleMac, tried)
            if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
            if (scanned.isNotEmpty()) {
                updateGaugeProgress("connecting", "connecting")
                val (hit, err) = tryConnectGaugeCandidates(sessionId, scanned)
                if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
                target = hit
                if (hit == null) lastConnectError = err
            }
        }
        val matched = target ?: run {
            defaults.removeObjectForKey(KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin)
            resetGaugeSession("error", lastConnectError)
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val notified = ble.enableNotifyAndWait(ZeehoBleUuids.NOTIFY_CHAR, serviceUuid = ZeehoBleUuids.BLE1_SERVICE)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (!notified) {
            resetGaugeSession("error", "notify_failed")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        // BLE1 3-step challenge-response authentication: 90 -> 91 -> 92 -> 93.
        updateGaugeProgress("authenticating", "authenticating")
        val authPayloadHex = "0a40" + encryptValueHex.lowercase()
        val (challengeFrame, challengeErr) = sendGaugeCommand(BLE1_AUTH, authPayloadHex, BLE1_CHALLENGE, 10_000L)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (challengeFrame == null) {
            resetGaugeSession("error", challengeErr.ifBlank { "auth_timeout" })
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val challengeRawFields = (challengeFrame["rawFields"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val challengeBytesHex = challengeRawFields.firstOrNull {
            it["field"]?.jsonPrimitive?.intOrNull == 1 && it["wire"]?.jsonPrimitive?.intOrNull == 2
        }?.get("bytesHex")?.jsonPrimitive?.contentOrNull.orEmpty()
        val challengeCipherText = hexToBytes(challengeBytesHex)?.decodeToString().orEmpty()
        val responsePayloadHex = if (challengeCipherText.isNotEmpty()) gaugeProtocol.challengeResponseHex(challengeCipherText, aesKey) else "error:challenge_invalid"
        if (responsePayloadHex.startsWith("error:")) {
            resetGaugeSession("error", "challenge_invalid")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val (authResultFrame, authErr) = sendGaugeCommand(BLE1_RESPONSE, responsePayloadHex, BLE1_AUTH_RESULT, 10_000L)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (authResultFrame == null) {
            resetGaugeSession("error", authErr.ifBlank { "auth_timeout" })
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val resultRawFields = (authResultFrame["rawFields"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val authStatus = resultRawFields.firstOrNull {
            it["field"]?.jsonPrimitive?.intOrNull == 1 && it["wire"]?.jsonPrimitive?.intOrNull == 0
        }?.get("numericBits")?.jsonPrimitive?.longOrNull ?: -1L
        if (authStatus != 0L) {
            resetGaugeSession("error", "ble_auth_rejected_status_$authStatus")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        // Start Dash (114 -> F2/F3) and Periodic (124 -> FC/FD) telemetry streams.
        updateGaugeProgress("subscribing", "subscribing")
        dashRequested = true
        val (dash, dashError) = sendGaugeCommand(BLE1_VIRTUAL, "0801", BLE1_DEFAULT_RESULT, 4_000L)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        periodRequested = true
        val (period, periodError) = sendGaugeCommand(BLE1_PERIOD, "0801", BLE1_PERIOD_ACK, 4_000L)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        // An ACK is not telemetry. Some cars stream F3/FD without a separate ACK.
        val dashAck = dash?.let { frame ->
            val result = (frame["rawFields"] as? JsonArray)?.filterIsInstance<JsonObject>()
                ?.singleOrNull { it["field"]?.jsonPrimitive?.intOrNull == 1 && it["wire"]?.jsonPrimitive?.intOrNull == 0 }
            frame["command"]?.jsonPrimitive?.intOrNull == BLE1_DASH_RESULT ||
                frame.text("payloadHex").isEmpty() || result?.get("numericBits")?.jsonPrimitive?.intOrNull?.let { it == 0 || it == 1 } == true
        }
        val invalidAck = dashAck == false || period?.get("command")?.jsonPrimitive?.intOrNull == BLE1_PERIOD_ACK &&
            period.text("payloadHex").isNotEmpty()
        val failedWrites = dashError == "write_failed" && periodError == "write_failed"
        expireGaugeMetrics(IosAppPlatform().nowMillis())
        if (!failedWrites) withTimeoutOrNull(6_000L) {
            while (activeBleSession(sessionId) && !hasGaugeReadings()) delay(100L)
        }
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        expireGaugeMetrics(IosAppPlatform().nowMillis())
        if (failedWrites || !hasGaugeReadings()) {
            val reason = when {
                failedWrites -> "write_failed"
                invalidAck -> "subscription_ack_invalid"
                else -> "telemetry_timeout"
            }
            resetGaugeSession("error", reason)
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        defaults.setObject(matched.identifier.UUIDString, forKey = KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin)
        gaugeConnected = true
        gaugeWatch = scope.launch {
            while (activeBleSession(sessionId)) {
                delay(500L)
                if (!activeBleSession(sessionId)) break
                expireGaugeMetrics(IosAppPlatform().nowMillis())
                if (!hasGaugeReadings()) {
                    resetGaugeSession("disconnected", "telemetry_timeout")
                    break
                }
            }
        }
        gaugeDeviceName = matched.name.orEmpty()
        if (mutable.value.gpsMode != "off") startGpsUpdates()
        publishGaugeTelemetry()
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun activeBleSession(sessionId: Long): Boolean =
        !closed && sessionId == bleSessionId && repository.featureIdentityCurrent(identity)

    private fun resetController(reconnecting: Boolean = false) {
        bleSessionId++
        selectedControllerChar = null
        controllerChars = emptyList()
        ble.stopScan()
        ble.disconnect()
        val revision = "ios-ctrl-" + ++revisionCounter
        mutable.update { snap ->
            snap.copy(controllerRevision = revision, controller = buildJsonObject {
                put("state", if (reconnecting) "connecting" else "error")
                if (!reconnecting) put("reason", "disconnected")
            })
        }
    }

    private suspend fun handleControllerConnect(params: Map<String, String>): DeviceHostResult {
        resetController(reconnecting = true)
        val sessionId = bleSessionId
        return try {
            connectController(sessionId, params)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (activeBleSession(sessionId)) resetController()
            throw cancelled
        }
    }

    private fun controllerCandidate(advertised: String, cached: String?): Boolean {
        val names = listOfNotNull(advertised, cached).map { it.filterNot(Char::isWhitespace).uppercase() }
        fun String.matchesModel(model: String) = this == model || startsWith("$model-") || startsWith("${model}_")
        if (names.any { it.matchesModel("K2") || it.startsWith("ZEEHOK2") }) return false
        return names.any { it.matchesModel("K1") || it.matchesModel("ZEEHOK1") || it.startsWith("CFMOTO") }
    }

    private suspend fun connectController(sessionId: Long, params: Map<String, String>): DeviceHostResult {
        val automatic = params["automatic"] == "true"
        if (!ensureBluetoothAuthorized(!automatic)) {
            updateController("error", "permission_required")
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        val powered = ble.waitForPoweredOn()
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (!powered) {
            updateController("error", "bluetooth_disabled")
            return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        }
        updateController("scanning", "")
        var found: IosBleScannedDevice? = null
        ble.startScan(onInterrupted = {
            if (activeBleSession(sessionId)) resetController()
        }) { dev ->
            if (found != null || !activeBleSession(sessionId)) return@startScan
            if (automatic && controllerPeripheralId != null && dev.id != controllerPeripheralId) return@startScan
            if (controllerCandidate(dev.name, dev.peripheral.name)) found = dev
        }
        delay(3_000L)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        ble.stopScan()
        val target = found ?: run {
            updateController("error", "no_devices")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        controllerPeripheralId = target.id
        updateController("connecting", "", name = target.name)
        val chars = ble.connect(target.peripheral, onDisconnect = {
            if (activeBleSession(sessionId)) resetController()
        })
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (chars == null) {
            updateController("error", "connect_failed", name = target.name)
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        controllerChars = chars.filter { it.writable }
        revisionCounter += 1
        val rev = "ios-ctrl-" + revisionCounter
        if (controllerChars.size == 1) {
            selectedControllerChar = controllerChars.first()
            mutable.update {
                it.copy(controllerRevision = rev, controller = buildJsonObject {
                    put("state", "ready"); put("name", target.name); put("uuid", selectedControllerChar?.uuid.orEmpty())
                })
            }
            return DeviceHostResult("DEVICE_SAVED", true)
        }
        if (controllerChars.isEmpty()) {
            ble.disconnect()
            updateController("error", "discover_failed", name = target.name)
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        mutable.update {
            it.copy(controllerRevision = rev, controller = buildJsonObject {
                put("state", "error"); put("reason", "selection_required"); put("name", target.name)
                put("characteristics", buildJsonArray {
                    controllerChars.forEach { ch -> add(buildJsonObject { put("uuid", ch.uuid); put("service", ch.serviceUuid) }) }
                })
            })
        }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleControllerSelect(params: Map<String, String>): DeviceHostResult {
        val selected = controllerChars.singleOrNull { it.uuid == params["uuid"] && it.serviceUuid == params["service"] }
            ?: return DeviceHostResult("FAILED", false)
        selectedControllerChar = selected
        revisionCounter += 1
        mutable.update { snap ->
            snap.copy(controllerRevision = "ios-ctrl-" + revisionCounter, controller = buildJsonObject {
                put("state", "ready")
                put("name", snap.controller["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                put("uuid", selected.uuid)
            })
        }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleControllerWrite(params: Map<String, String>): DeviceHostResult {
        val sessionId = bleSessionId
        val selected = selectedControllerChar ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val expectedRev = params["revision"].orEmpty()
        if (expectedRev != mutable.value.controllerRevision) return DeviceHostResult("STALE_RESULT", false)
        val voltageIdx = params["voltage"]?.toIntOrNull()?.coerceIn(0, 2) ?: 2
        val currentIdx = params["current"]?.toIntOrNull()?.coerceIn(0, 8) ?: 8
        updateController("writing", "")
        val currentValues = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 15)
        val payload = ByteArray(13)
        byteArrayOf(0x6A, 0xA5.toByte(), 0x00, 0x70, 0x57, 0x45, 0x77, 0x76, 0x65, 0x6E).copyInto(payload)
        payload[10] = (voltageIdx + 1).toByte()
        payload[11] = currentValues[currentIdx].toByte()
        payload[12] = 0x39
        val ok = try {
            ble.write(selected.uuid, payload, withResponse = true, serviceUuid = selected.serviceUuid)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (activeBleSession(sessionId)) resetController()
            throw cancelled
        }
        if (!activeBleSession(sessionId) || expectedRev != mutable.value.controllerRevision) return DeviceHostResult("STALE_RESULT", false)
        if (!ok) {
            updateController("error", "write_failed")
            return DeviceHostResult("FAILED", false)
        }
        updateController("done", "")
        return DeviceHostResult("CONTROLLER_SENT", true)
    }

    private fun updateController(stateName: String, reason: String, name: String? = null) {
        mutable.update { snap ->
            val prevName = name ?: snap.controller["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            snap.copy(controller = buildJsonObject {
                put("state", stateName)
                if (reason.isNotBlank()) put("reason", reason)
                if (prevName.isNotBlank()) put("name", prevName)
            })
        }
    }

    private fun resetExternal(error: String = "") {
        bleSessionId++
        externalScanId++
        externalPollJob?.cancel()
        externalPollJob = null
        externalProtocol?.reset()
        externalProtocol = null
        externalNotifyCharUuid = ""
        externalReadings = IosBmsReadings()
        ble.stopScan()
        ble.disconnect()
        externalLookup?.complete(null)
        externalLookup = null
        mutable.update { snap ->
            snap.copy(external = DeviceExternalSnapshot(
                devices = snap.external.devices, remembered = snap.external.remembered,
                needsMatchingCode = snap.external.remembered?.family == DeviceExternalFamily.LANBAO && externalActiveSecret == null,
                vehicleAvailable = externalKey != null, bluetoothSupported = true,
                permissionGranted = ble.isAuthorized(), bluetoothEnabled = ble.isPoweredOn(), error = error,
            ))
        }
    }

    private fun parseManufacturerIds(data: ByteArray): List<Int> {
        if (data.size < 2) return emptyList()
        val id = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
        return listOf(id)
    }

    private fun classifyExternalFamily(name: String, services: List<String>, manufacturerData: ByteArray = ByteArray(0)): DeviceExternalFamily {
        val byName = ExternalBmsIdentity.matchName(name)
        if (byName != DeviceExternalFamily.UNKNOWN) return byName
        val hints = ExternalBmsIdentity.serviceHints(services, parseManufacturerIds(manufacturerData))
        return hints.singleOrNull() ?: DeviceExternalFamily.UNKNOWN
    }

    private fun externalChannels(family: DeviceExternalFamily, chars: List<IosBleCharacteristicInfo>) =
        buildList<Pair<IosBleCharacteristicInfo, IosBleCharacteristicInfo>> {
            for (profile in ExternalBmsIdentity.gattProfiles(family)) {
                val service = chars.filter { ExternalBmsIdentity.normalizeUuid(it.serviceUuid) == profile.serviceUuid }
                val writes = service.filter { it.writable && (profile.discoverByProperties || ExternalBmsIdentity.normalizeUuid(it.uuid) == profile.writeUuid) }
                val notifications = service.filter { it.notifiable && (profile.discoverByProperties || ExternalBmsIdentity.normalizeUuid(it.uuid) == profile.notifyUuid) }
                for (write in writes) for (notify in notifications) {
                    val pair = write to notify
                    if (pair !in this) add(pair)
                    if (size == 4) return@buildList
                }
            }
        }

    private suspend fun sendExternalFrames(sessionId: Long, frames: List<ByteArray>): Boolean {
        for (frame in frames) {
            if (!activeBleSession(sessionId)) return false
            if (frame.isEmpty()) continue
            val ok = ble.write(
                characteristicUuid = externalWriteCharUuid,
                payload = frame,
                withResponse = externalWriteWithResponse,
                timeoutMs = 3_500L,
                serviceUuid = externalWriteServiceUuid,
                maxChunkBytes = 20,
            )
            if (!ok || !activeBleSession(sessionId)) return false
        }
        return true
    }

    private fun handleExternalNotify(sessionId: Long, characteristicUuid: String, bytes: ByteArray) {
        if (!activeBleSession(sessionId) || bytes.isEmpty()) return
        if (externalNotifyCharUuid.isNotBlank() && ExternalBmsIdentity.normalizeUuid(characteristicUuid) != externalNotifyCharUuid) return
        val protocol = externalProtocol ?: return
        val readings = runCatching { protocol.onNotification(bytes) }.getOrElse {
            mutable.update { it.copy(external = it.external.copy(error = "INVALID_FRAME")) }
            return
        }
        if (readings.isEmpty()) return
        val now = IosAppPlatform().nowMillis()
        readings.forEach { externalReadings.accept(it, now) }
        if (state.value.external.connection != "CONNECTED") return
        if (now - externalReadings.lastPrimaryAt !in 0L until IosBmsReadings.TIMEOUT_MS) {
            resetExternal("DATA_TIMEOUT")
            return
        }
        publishExternal(now)
    }

    private fun publishExternal(now: Long) {
        val sample = externalReadings.fresh(now)
        mutable.update { snap ->
            snap.copy(external = snap.external.copy(
                connected = true, busy = false, connection = "CONNECTED", stale = false,
                voltage = sample.voltage, current = sample.current, power = sample.power,
                deltaVoltage = sample.deltaVoltage, temperature = sample.temperature,
                chargeState = sample.chargeState?.name.orEmpty(),
                lastDataAtMs = externalReadings.lastPrimaryAt, error = "",
            ))
        }
    }

    private suspend fun handleExternalScan(): DeviceHostResult {
        if (externalKey == null || mutable.value.external.busy) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val sessionId = bleSessionId
        val scanId = ++externalScanId
        val authorized = ensureBluetoothAuthorized(true)
        if (!activeBleSession(sessionId) || scanId != externalScanId) return DeviceHostResult("STALE_RESULT", false)
        if (!authorized) {
            mutable.update { it.copy(external = it.external.copy(permissionGranted = false, error = "PERMISSION")) }
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        val powered = ble.waitForPoweredOn()
        if (!activeBleSession(sessionId) || scanId != externalScanId) return DeviceHostResult("STALE_RESULT", false)
        if (!powered) {
            mutable.update { it.copy(external = it.external.copy(bluetoothEnabled = false, error = "BLUETOOTH_OFF")) }
            return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        }
        externalDevices.clear()
        mutable.update { it.copy(external = it.external.copy(scanning = true, bluetoothEnabled = true, permissionGranted = true, error = "", devices = emptyList())) }
        val started = ble.startScan(onInterrupted = {
            if (activeBleSession(sessionId) && scanId == externalScanId) resetExternal("BLUETOOTH_OFF")
        }) { scanned ->
            if (!activeBleSession(sessionId) || scanId != externalScanId || ExternalBmsIdentity.excludesController(scanned.name)) return@startScan
            val family = classifyExternalFamily(scanned.name, scanned.serviceUuids, scanned.manufacturerData)
            externalDevices[scanned.id] = DeviceExternalDevice(scanned.id, scanned.name, family, scanned.rssi)
            mutable.update { snap -> snap.copy(external = snap.external.copy(devices = externalDevices.values.toList())) }
        }
        if (!started) {
            mutable.update { it.copy(external = it.external.copy(scanning = false, error = "SCAN_FAILED")) }
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleExternalStopScan(): DeviceHostResult {
        externalScanId++
        if (externalLookup == null) ble.stopScan()
        mutable.update { it.copy(external = it.external.copy(scanning = false)) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleExternalRetry(id: String?, secret: String? = null): DeviceHostResult {
        val remembered = mutable.value.external.remembered ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        if (id != remembered.id) return DeviceHostResult("STALE_RESULT", false)
        val params = buildMap {
            put("id", remembered.id)
            put("family", remembered.family.name)
            if (remembered.family == DeviceExternalFamily.LANBAO) {
                (secret ?: externalActiveSecret)?.let { put("secret", it) }
            }
        }
        return handleExternalConnect(params)
    }

    private suspend fun handleExternalConnect(params: Map<String, String>): DeviceHostResult {
        val key = externalKey ?: return DeviceHostResult("NO_VEHICLE", false)
        val id = params["id"].orEmpty()
        if (id.isBlank()) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        resetExternal()
        val sessionId = bleSessionId
        return try {
            connectExternal(sessionId, key, id, params)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (activeBleSession(sessionId)) resetExternal()
            throw cancelled
        }
    }

    private suspend fun connectExternal(sessionId: Long, key: String, id: String, params: Map<String, String>): DeviceHostResult {
        val authorized = ensureBluetoothAuthorized(true)
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (!authorized) {
            resetExternal("PERMISSION")
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        mutable.update { it.copy(external = it.external.copy(busy = true, connection = "CONNECTING")) }
        val powered = ble.waitForPoweredOn()
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        if (!powered) {
            resetExternal("BLUETOOTH_OFF")
            return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        }
        val scanned = externalDevices[id]
        val prevRemembered = mutable.value.external.remembered?.takeIf { it.id == id }
        val explicitFamily = params["family"]?.let { name -> DeviceExternalFamily.entries.firstOrNull { it.name == name } }
        val family = explicitFamily ?: scanned?.family ?: prevRemembered?.family ?: DeviceExternalFamily.UNKNOWN
        val secret = params["secret"]?.takeIf { it.isNotBlank() }
        if (family == DeviceExternalFamily.LANBAO && secret == null) {
            resetExternal("INVALID_SECRET")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val protocol = ExternalBmsProtocol.forFamily(family, secret) ?: run {
            resetExternal("UNSUPPORTED_FAMILY")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val device = DeviceExternalDevice(id, scanned?.name ?: prevRemembered?.name ?: id.take(8), family, scanned?.rssi)
        externalActiveSecret = null
        defaults.setObject("${device.id}|${device.family.name}|${device.name}", forKey = key)
        mutable.update {
            it.copy(external = it.external.copy(permissionGranted = true, bluetoothEnabled = true, remembered = device, needsMatchingCode = false))
        }
        var peripheral = ble.findPeripheral(id) ?: ble.retrievePeripheral(id)
        if (peripheral == null) {
            val hit = CompletableDeferred<CBPeripheral?>()
            externalLookup = hit
            ble.startScan(onInterrupted = {
                if (activeBleSession(sessionId)) resetExternal("BLUETOOTH_OFF")
            }) { dev ->
                if (activeBleSession(sessionId) && dev.id == id) hit.complete(dev.peripheral)
            }
            peripheral = withTimeoutOrNull(4_000L) { hit.await() }
            if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
            externalLookup = null
            ble.stopScan()
        }
        if (peripheral == null) {
            resetExternal("CONNECT_FAILED")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        externalProtocol = protocol
        val services = ExternalBmsIdentity.gattProfiles(family).map { it.serviceUuid }.toSet()
        val tried = mutableSetOf<Triple<String, String, String>>()
        var failure = "UNSUPPORTED_GATT"
        while (activeBleSession(sessionId)) {
            val chars = ble.connect(
                peripheral = peripheral,
                serviceUuids = services,
                onNotify = { charUuid, bytes -> handleExternalNotify(sessionId, charUuid, bytes) },
                onDisconnect = {
                    if (activeBleSession(sessionId)) resetExternal("CONNECT_FAILED")
                },
            )
            if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
            if (chars == null) {
                failure = "CONNECT_FAILED"
                break
            }
            val channels = externalChannels(family, chars).associateBy { (write, notify) ->
                Triple(write.serviceUuid, write.uuid, notify.uuid)
            }
            val channel = channels.entries.firstOrNull { it.key !in tried } ?: break
            tried += channel.key
            val (writeChar, notifyChar) = channel.value
            failure = startExternalChannel(sessionId, device, protocol, writeChar, notifyChar)
            if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
            if (failure.isEmpty()) {
                externalActiveSecret = secret
                externalPollJob = scope.launch {
                    while (activeBleSession(sessionId)) {
                        delay(1_000L)
                        if (!activeBleSession(sessionId)) break
                        val now = IosAppPlatform().nowMillis()
                        if (now - externalReadings.lastPrimaryAt !in 0L until IosBmsReadings.TIMEOUT_MS) {
                            resetExternal("DATA_TIMEOUT")
                            break
                        }
                        publishExternal(now)
                        if (!sendExternalFrames(sessionId, protocol.nextPollFrames())) {
                            if (activeBleSession(sessionId)) resetExternal("WRITE_FAILED")
                            break
                        }
                    }
                }
                return DeviceHostResult("EXTERNAL_CONNECTED", true)
            }
            if (externalReadings.lastPrimaryAt != 0L || tried.size >= 4 || channels.keys.all { it in tried }) break
            ble.disconnect()
            protocol.reset()
            externalReadings = IosBmsReadings()
            mutable.update { it.copy(external = it.external.copy(connected = false, connection = "CONNECTING")) }
        }
        if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)
        resetExternal(failure)
        return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
    }

    private suspend fun startExternalChannel(
        sessionId: Long, device: DeviceExternalDevice, protocol: ExternalBmsProtocol,
        writeChar: IosBleCharacteristicInfo, notifyChar: IosBleCharacteristicInfo,
    ): String {
        externalWriteServiceUuid = ExternalBmsIdentity.normalizeUuid(writeChar.serviceUuid)
        externalWriteCharUuid = ExternalBmsIdentity.normalizeUuid(writeChar.uuid)
        externalNotifyCharUuid = ExternalBmsIdentity.normalizeUuid(notifyChar.uuid)
        externalWriteWithResponse = writeChar.supportsWriteWithResponse
        val dualMode = writeChar.supportsWriteWithResponse && writeChar.supportsWriteWithoutResponse
        mutable.update { it.copy(external = it.external.copy(connection = "SUBSCRIBING")) }
        val notifyOk = ble.enableNotifyAndWait(notifyChar.uuid, timeoutMs = 4_000L, serviceUuid = notifyChar.serviceUuid)
        if (!activeBleSession(sessionId)) return "STALE_RESULT"
        if (!notifyOk && device.family != DeviceExternalFamily.YANYANG) return "NOTIFY_FAILED"
        delay(120L)
        if (!activeBleSession(sessionId)) return "STALE_RESULT"
        mutable.update {
            it.copy(external = it.external.copy(connected = false, busy = true, connection = "WAITING_DATA", telemetryDevice = device))
        }
        val started = IosAppPlatform().nowMillis()
        var flipped = false
        var frames = protocol.initialFrames()
        while (activeBleSession(sessionId)) {
            val written = sendExternalFrames(sessionId, frames)
            if (!activeBleSession(sessionId)) return "STALE_RESULT"
            if (!written && (!dualMode || flipped)) return "WRITE_FAILED"
            if (written && externalReadings.lastPrimaryAt == 0L) delay(1_000L)
            if (!activeBleSession(sessionId)) return "STALE_RESULT"
            val now = IosAppPlatform().nowMillis()
            if (written && externalReadings.lastPrimaryAt > 0L) {
                if (now - externalReadings.lastPrimaryAt !in 0L until IosBmsReadings.TIMEOUT_MS) return "DATA_TIMEOUT"
                publishExternal(now)
                return ""
            }
            val elapsed = now - started
            if (elapsed !in 0L until IosBmsReadings.TIMEOUT_MS) return "DATA_TIMEOUT"
            if (dualMode && !flipped && (!written || elapsed >= 4_500L)) {
                externalWriteWithResponse = !externalWriteWithResponse
                flipped = true
                frames = protocol.initialFrames().ifEmpty { protocol.nextPollFrames() }
                continue
            }
            frames = protocol.nextPollFrames()
        }
        return "STALE_RESULT"
    }

    private fun handleExternalDisconnect(): DeviceHostResult {
        resetExternal()
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleExternalForget(id: String?): DeviceHostResult {
        val key = externalKey ?: return DeviceHostResult("NO_VEHICLE", false)
        if (id == null || id != mutable.value.external.remembered?.id) return DeviceHostResult("STALE_RESULT", false)
        resetExternal()
        externalActiveSecret = null
        defaults.removeObjectForKey(key)
        mutable.update { it.copy(external = it.external.copy(remembered = null, needsMatchingCode = false)) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun loadRememberedExternal(): DeviceExternalDevice? {
        val key = externalKey ?: return null
        val parts = defaults.stringForKey(key)?.split("|", limit = 3) ?: return null
        if (parts.size != 3 || parts[0].isBlank()) return null
        val family = DeviceExternalFamily.entries.firstOrNull { it.name == parts[1] } ?: return null
        return DeviceExternalDevice(parts[0], parts[2], family)
    }

    private fun openAppSettings(): DeviceHostResult {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return DeviceHostResult("FAILED", false)
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = null)
        return DeviceHostResult("DEVICE_SAVED", true)
    }


    private fun inductiveOwnerCurrent(): Boolean = repository.state.value.vehicle?.let {
        it.vin == identity.vin && it.vin.isNotBlank() && !it.shared && !it.stale && !it.retained
    } == true

    private fun publishInductive(phase: String, busy: Boolean = false, reason: String = "") {
        val authorized = ble.isAuthorized()
        val powered = ble.isPoweredOn()
        mutable.update { snap ->
            snap.copy(inductive = buildJsonObject {
                put("state", phase); put("busy", busy); put("reason", reason)
                put("bluetoothEnabled", powered); put("permissionGranted", authorized)
                put("canPair", !busy && authorized && powered && inductiveOwnerCurrent())
            })
        }
    }

    private suspend fun handleInductive(explicit: Boolean, pair: Boolean = false): DeviceHostResult {
        if (!inductiveOwnerCurrent()) return DeviceHostResult("DEVICE_OWNER_REQUIRED", false)
        if (state.value.inductive["busy"] == JsonPrimitive(true)) return DeviceHostResult("DEVICE_BUSY", false)
        val sessionId = ++bleSessionId
        publishInductive("refreshing", busy = true)
        var subscribed = false
        try {
            val authorized = ensureBluetoothAuthorized(explicit)
            if (!activeBleSession(sessionId) || !inductiveOwnerCurrent()) return DeviceHostResult("STALE_RESULT", false)
            if (!authorized) {
                publishInductive("unavailable", reason = "permission_required")
                return DeviceHostResult("PERMISSION_REQUIRED", false)
            }
            val powered = ble.waitForPoweredOn()
            if (!activeBleSession(sessionId) || !inductiveOwnerCurrent()) return DeviceHostResult("STALE_RESULT", false)
            if (!powered) {
                publishInductive("unavailable", reason = "bluetooth_disabled")
                return DeviceHostResult("BLUETOOTH_REQUIRED", false)
            }
            if (!pair) {
                publishInductive("ready")
                return DeviceHostResult(acknowledged = true)
            }
            val result = handleInductivePair(sessionId)
            subscribed = result.acknowledged
            return result
        } finally {
            if (sessionId == bleSessionId && !closed) {
                if (pair && !subscribed) {
                    ble.stopScan()
                    ble.disconnect()
                }
                if (activeBleSession(sessionId) && state.value.inductive["busy"] == JsonPrimitive(true)) publishInductive("disconnected")
            }
        }
    }

    private suspend fun handleInductivePair(sessionId: Long): DeviceHostResult {
        fun current() = activeBleSession(sessionId) && inductiveOwnerCurrent()
        fun address(data: JsonObject): ByteArray? {
            if (data.text("sharedFlag") in setOf("1", "true") || data.text("shared") == "true") return null
            if (listOf("vinNo", "vin").any { data.text(it).let { vin -> vin.isNotBlank() && vin != identity.vin } }) return null
            return macToBytes(data.text("bluetoothAddress", "bleMac"))?.takeUnless { bytes ->
                bytes.all { it == 0.toByte() } || bytes.all { it == (-1).toByte() }
            }
        }
        val snapshot = repository.state.value
        val verifiedId = defaults.stringForKey(KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin).orEmpty()
        val mac = listOf("vehicle_home", "vehicle_set_info").firstNotNullOfOrNull { endpoint ->
            snapshot.responses[endpoint]?.takeIf { it.live }?.obj()?.takeIf { it.text("vinNo", "vin") == identity.vin }?.let(::address)
        } ?: snapshot.vehicle?.raw?.let(::address)
        if (mac == null && verifiedId.isBlank()) {
            publishInductive("unavailable", reason = "inductive_target_missing")
            return DeviceHostResult("INDUCTIVE_TARGET_MISSING", false)
        }

        // A shared service, brand name or short address suffix cannot identify the selected vehicle.
        publishInductive("scanning", busy = true)
        val hit = CompletableDeferred<CBPeripheral?>()
        val started = ble.startScan(listOf(ZeehoBleUuids.BLE1_SERVICE), onInterrupted = { hit.complete(null) }) { dev ->
            if (current() && matchesInductiveTarget(verifiedId, mac, dev.id, dev.manufacturerData)) hit.complete(dev.peripheral)
        }
        if (!started) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val target = withTimeoutOrNull(3_000L) { hit.await() }
        if (!current()) return DeviceHostResult("STALE_RESULT", false)
        ble.stopScan()
        if (target == null) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        publishInductive("connecting", busy = true)
        val chars = ble.connect(target, onDisconnect = {
            if (current()) publishInductive("disconnected")
        })
        if (!current()) return DeviceHostResult("STALE_RESULT", false)
        if (chars.isNullOrEmpty()) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val subscribed = ble.enableNotifyAndWait(ZeehoBleUuids.NOTIFY_CHAR, serviceUuid = ZeehoBleUuids.BLE1_SERVICE)
        if (!current()) return DeviceHostResult("STALE_RESULT", false)
        if (!subscribed) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        // CoreBluetooth reports a notification subscription, not a system pairing request or bond.
        publishInductive("inductive_subscribed")
        return DeviceHostResult("INDUCTIVE_SUBSCRIBED", true)
    }

    private fun matchesInductiveTarget(verifiedId: String, mac: ByteArray?, id: String, manufacturer: ByteArray): Boolean {
        if (verifiedId.isNotBlank() && id == verifiedId) return true
        return mac != null && (containsSubarray(manufacturer, mac) || containsSubarray(manufacturer, mac.reversedArray()))
    }

    private fun appendMeterLog(line: String) {
        meterLogs.add(line)
        if (meterLogs.size > 200) meterLogs.removeAt(0)
    }

    private fun updateMeterState(
        scanning: Boolean? = null, connected: Boolean? = null, connecting: Boolean? = null,
        busy: Boolean? = null, phase: String? = null, progress: Int? = null,
        result: String? = null, error: String? = null, installedVersion: String? = null,
    ) {
        mutable.update { snap ->
            val cur = snap.meter.toMutableMap()
            cur["revision"] = JsonPrimitive(meterRevision.toString())
            scanning?.let { cur["scanning"] = JsonPrimitive(it) }
            connected?.let { cur["connected"] = JsonPrimitive(it) }
            connecting?.let { cur["connecting"] = JsonPrimitive(it) }
            busy?.let { cur["busy"] = JsonPrimitive(it) }
            phase?.let { cur["phase"] = JsonPrimitive(it) }
            progress?.let { cur["progress"] = JsonPrimitive(it) }
            result?.let { cur["result"] = JsonPrimitive(it) }
            error?.let { cur["error"] = JsonPrimitive(it) }
            installedVersion?.let { cur["installedVersion"] = JsonPrimitive(it) }
            selectedMeterHost?.let { cur["groupOwner"] = JsonPrimitive(it); cur["peerName"] = JsonPrimitive(selectedMeterName) }
            if (pickedPackageName.isNotBlank()) {
                cur["packageName"] = JsonPrimitive(pickedPackageName)
                cur["packageBytes"] = JsonPrimitive((firmwareFile?.bytes ?: pickedPackageBytes?.size?.toLong() ?: 0L).toString())
                cur["localOnly"] = JsonPrimitive(packageLocalOnly)
                cur["packageReady"] = JsonPrimitive(!packageLocalOnly && (firmwareFile != null || pickedPackageBytes?.isNotEmpty() == true))
                cur["packageId"] = JsonPrimitive(meterPackageId.toString())
            }
            if (pickedAudioName.isNotBlank()) cur["audioName"] = JsonPrimitive(pickedAudioName)
            cur["peers"] = buildJsonArray {
                discoveredMeters.forEach { ep ->
                    add(buildJsonObject {
                        put("id", ep.id); put("name", ep.name)
                        put("connected", selectedMeterHost == ep.host && (cur["connected"] == JsonPrimitive(true)))
                        put("connecting", false); put("selected", selectedMeterHost == ep.host); put("preferred", true)
                    })
                }
            }
            cur["log"] = buildJsonArray { meterLogs.forEach { add(JsonPrimitive(it)) } }
            snap.copy(meter = JsonObject(cur))
        }
    }

    private suspend fun handleMeterScan(): DeviceHostResult {
        appendMeterLog("[iOS LAN/P2P] Scanning instrument endpoints (192.168.0.1 / 192.168.49.1)...")
        updateMeterState(scanning = true, error = "")
        val revision = meterRevision
        val endpoints = IosMeterNetworkClient.discoverMeters()
        if (closed || revision != meterRevision || !repository.featureIdentityCurrent(identity)) return DeviceHostResult("STALE_RESULT", false)
        discoveredMeters = endpoints
        appendMeterLog("[iOS LAN/P2P] Found " + endpoints.size + " reachable instrument(s).")
        updateMeterState(scanning = false)
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleMeterStop(): DeviceHostResult {
        meterRevision++
        selectedMeterHost = null
        appendMeterLog("[iOS LAN/P2P] Disconnected.")
        updateMeterState(scanning = false, connected = false, connecting = false, busy = false)
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterConnect(id: String): DeviceHostResult {
        val ep = discoveredMeters.firstOrNull { it.id == id } ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val revision = ++meterRevision
        selectedMeterHost = ep.host; selectedMeterPort = ep.port; selectedMeterName = ep.name
        updateMeterState(connecting = true, connected = false, error = "")
        val reply = IosMeterNetworkClient.exchangeText(ep.host, ep.port, "VERSION")
        if (closed || revision != meterRevision || !repository.featureIdentityCurrent(identity)) return DeviceHostResult("STALE_RESULT", false)
        if (!reply.ok) {
            appendMeterLog("[iOS LAN/P2P] Connect failed: " + reply.error)
            updateMeterState(connecting = false, connected = false, error = "DEVICE_NOT_CONNECTED")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        appendMeterLog("[iOS LAN/P2P] Connected: " + reply.text.ifBlank { "OK" })
        updateMeterState(connecting = false, connected = true, installedVersion = reply.text.ifBlank { null })
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterDetect(): DeviceHostResult {
        val host = selectedMeterHost ?: "192.168.0.1"
        val revision = meterRevision
        val reply = IosMeterNetworkClient.exchangeText(host, selectedMeterPort, "VERSION")
        if (closed || revision != meterRevision || !repository.featureIdentityCurrent(identity)) return DeviceHostResult("STALE_RESULT", false)
        if (!reply.ok) {
            appendMeterLog("[iOS LAN/P2P] Detect failed on " + host + ": " + reply.error)
            updateMeterState(error = "DEVICE_NOT_CONNECTED")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        selectedMeterHost = host
        appendMeterLog("[iOS LAN/P2P] Instrument version: " + reply.text)
        updateMeterState(connected = true, installedVersion = reply.text.ifBlank { "connected" }, error = "")
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterPickPackage(): DeviceHostResult {
        val picked = pickBinaryFile(listOf(UTTypeData)) ?: return DeviceHostResult("CANCELLED", false)
        if (picked.second.size > 64 * 1024 * 1024) return DeviceHostResult("DEVICE_FILE_TOO_LARGE", false)
        if (closed || !repository.featureIdentityCurrent(identity)) return DeviceHostResult("STALE_RESULT", false)
        firmwareFile?.discard(); firmwareFile = null
        packageLocalOnly = false
        pickedPackageName = picked.first; pickedPackageBytes = picked.second
        meterPackageId++
        appendMeterLog("[iOS] Selected package: " + pickedPackageName + " (" + picked.second.size + " B)")
        updateMeterState(error = "")
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterPickAudio(): DeviceHostResult {
        val picked = pickBinaryFile(listOf(UTTypeAudio, UTTypeData)) ?: return DeviceHostResult("CANCELLED", false)
        if (picked.second.size > 8 * 1024 * 1024) return DeviceHostResult("DEVICE_FILE_TOO_LARGE", false)
        pickedAudioName = picked.first; pickedAudioBytes = picked.second
        appendMeterLog("[iOS] Selected audio: " + pickedAudioName + " (" + picked.second.size + " B)")
        updateMeterState(error = "")
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    override suspend fun loadFirmware(file: FirmwareFile, localOnly: Boolean): Boolean {
        if (closed || !repository.featureIdentityCurrent(identity) || repository.state.value.vehicle?.shared != false) return false
        if (file.bytes !in 1..512L * 1024 * 1024 || state.value.meter["busy"] == JsonPrimitive(true)) return false
        firmwareFile?.discard()
        firmwareFile = file
        packageLocalOnly = localOnly
        pickedPackageBytes = null
        pickedPackageName = file.name
        meterPackageId++
        appendMeterLog("[OTA] Verified download ready: bytes=${file.bytes}")
        IosAppLog.event("meter-pack-push", "仪表固件推送", "downloadVerified bytes=${file.bytes}")
        updateMeterState(error = "")
        return true
    }

    private fun meterOtaVersion(bytes: ByteArray): String? {
        if (bytes.size < 0x80) return null
        val magic = bytes.copyOfRange(0, 6).decodeToString()
        if (magic != "GEMINI") return null
        val versionEnd = (0x40 until minOf(0x80, bytes.size)).firstOrNull { bytes[it] == 0.toByte() } ?: minOf(0x80, bytes.size)
        val version = bytes.copyOfRange(0x40, versionEnd).decodeToString()
        return version.takeIf { Regex("[A-Za-z0-9._-]{1,64}").matches(it) }
    }

    private fun meterOtaMd5(data: ByteArray): String =
        IosAppPlatform().digest("MD5", data).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    // MeterOtaWire (10950): network byte order; VERIFY is a request from the meter, not its ACK.
    private suspend fun sendPhoneOta(host: String, port: Int, payload: ByteArray, ota: IosMeterOtaTransfer) {
        val version = meterOtaVersion(payload) ?: throw AppFailure("DEVICE_PACKAGE_INVALID")
        val md5 = meterOtaMd5(payload)
        val model = meterModel()
        val fd = IosMeterNetworkClient.openConnectedSocketInternal(host, port, 5_000, ota)
            ?: throw AppFailure("DEVICE_NOT_CONNECTED")
        try {
            fun send(control: Int, command: Int, body: ByteArray = ByteArray(0), timeoutMs: Int = 15_000) {
                val frame = Buffer().writeByte(1).writeByte(control).writeInt(command).writeInt(body.size).write(body)
                if (!IosMeterNetworkClient.writeAllInternal(fd, frame.readByteArray(), timeoutMs, ota, startsTransfer = command == 0x10000001))
                    throw AppFailure("DEVICE_REQUEST_FAILED")
            }
            fun accept(expected: Int, timeoutMs: Int = 15_000): JsonObject {
                fun read(size: Int) = IosMeterNetworkClient.readExactInternal(fd, size, timeoutMs, ota)
                    ?: throw AppFailure("DEVICE_REQUEST_FAILED")
                val head = Buffer().write(read(10))
                check(head.readShort().toInt() == 0x0102 && head.readInt() == expected)
                val length = head.readInt()
                check(length in 1..65536)
                val reply = Json.parseToJsonElement(read(length).decodeToString(throwOnInvalidSequence = true)).jsonObject
                val code = reply.getValue("code").jsonPrimitive
                check(code.isString && code.content.matches(Regex("[0-9]{1,8}")))
                if (code.content != "1") {
                    ota.result = "" // Explicit rejection, unlike an absent or malformed receipt.
                    throw AppFailure("DEVICE_REQUEST_FAILED")
                }
                return reply
            }
            send(1, 0x10000011, timeoutMs = 5_000)
            val installed = accept(0x80000011.toInt(), 5_000).getValue("versionCode").jsonPrimitive
            check(installed.isString && installed.content.isNotBlank() && installed.content.length <= 2048 &&
                installed.content.none(Char::isISOControl))
            send(1, 0x10000001, buildJsonObject {
                put("fileName", "GEMINI_PACK.BIN")
                put("version", version)
                put("md5", md5)
                put("fileSize", payload.size)
                put("vehicleType", model)
            }.toString().encodeToByteArray())
            accept(0x80000001.toInt())
            send(1, 0x10000002)
            accept(0x80000002.toInt())
            var offset = 0
            while (offset < payload.size) {
                val end = minOf(offset + 4096, payload.size)
                send(0, 0x10000005, payload.copyOfRange(offset, end))
                offset = end
                ota.progress(offset.toLong(), payload.size.toLong())
            }
            send(1, 0x10000003)
            accept(0x80000003.toInt())
            accept(0x10000004, 60_000)
            send(2, 0x80000004.toInt(), timeoutMs = 5_000)
            // The instrument clears its confirmation flag on disconnect; allow its timer to observe it.
            delay(2_500)
        } finally {
            IosMeterNetworkClient.closeInternal(fd)
        }
    }

    private suspend fun handleMeterPushOta(command: DeviceHostCommand, phoneOta: Boolean): DeviceHostResult =
        withContext(Dispatchers.Main.immediate) main@{
            val meter = state.value.meter
            val revision = meter.text("revision")
            val packageId = meterPackageId.toString()
            fun stale() = closed || !repository.featureIdentityCurrent(identity) || repository.state.value.vehicle?.shared != false ||
                state.value.meter.let { it.text("revision") != revision || it.text("packageId") != packageId }
            if (command.params["flash"] != "true" || command.params["packageId"] != packageId ||
                command.params["revision"] != revision || stale() ||
                UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateActive) {
                return@main DeviceHostResult("STALE_RESULT")
            }
            if (meter["busy"] == JsonPrimitive(true)) return@main DeviceHostResult("DEVICE_BUSY")
            if (meter["connected"] != JsonPrimitive(true)) return@main DeviceHostResult("DEVICE_NOT_CONNECTED")
            if (packageLocalOnly) return@main DeviceHostResult("DEVICE_PACKAGE_INVALID")
            val file = firmwareFile
            val stored = pickedPackageBytes
            val size = file?.bytes ?: stored?.size?.toLong() ?: 0L
            if (size !in 1..512L * 1024 * 1024) return@main DeviceHostResult("DEVICE_PACKAGE_INVALID")
            val host = selectedMeterHost ?: return@main DeviceHostResult("DEVICE_NOT_CONNECTED")
            val port = if (phoneOta) selectedMeterPort else command.params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: return@main DeviceHostResult("DEVICE_INVALID_DATA")
            val run = IosAppPlatform().randomId()
            fun trace(detail: String, failed: Boolean = false) =
                IosAppLog.event("meter-pack-push", "仪表固件推送", "run=$run $detail", failed)
            val request = currentCoroutineContext()
            fun checkCurrent() {
                request.ensureActive()
                if (stale()) throw AppFailure("STALE_RESULT")
            }
            var milestone = 0
            val ota = IosMeterOtaTransfer(::checkCurrent) { percent ->
                withContext(Dispatchers.Main.immediate) {
                    checkCurrent()
                    if (percent / 25 > milestone) {
                        milestone = percent / 25
                        trace("sent=$percent%")
                        appendMeterLog("[OTA] sent=$percent%")
                    }
                    updateMeterState(progress = percent)
                }
            }
            appendMeterLog("[OTA] connect phone=$phoneOta bytes=$size port=$port")
            trace("started phone=$phoneOta bytes=$size")
            updateMeterState(busy = true, phase = "data", progress = 0, result = "", error = "")
            var error = ""
            val center = NSNotificationCenter.defaultCenter
            var interrupted = false
            val inactive = center.addObserverForName(UIApplicationWillResignActiveNotification, null, NSOperationQueue.mainQueue) {
                interrupted = true
                request.cancel()
            }
            try {
                withContext(Dispatchers.IO) {
                    checkCurrent()
                    if (phoneOta) {
                        val payload = if (file == null) checkNotNull(stored).copyOf() else try {
                            iosReadBounded(NSURL.fileURLWithPath(file.path), size.toInt())
                        } catch (_: AppFailure) { throw AppFailure("DEVICE_PACKAGE_INVALID") }
                        try {
                            checkCurrent()
                            if (payload.size.toLong() != size) throw AppFailure("DEVICE_PACKAGE_INVALID")
                            sendPhoneOta(host, port, payload, ota)
                        } finally { payload.fill(0) }
                    } else {
                        val header = "START OTA $size"
                        val reply = if (file != null) IosMeterNetworkClient.sendFirmware(host, port, header, file, ota)
                        else IosMeterNetworkClient.sendBinary(host, port, header, checkNotNull(stored), ota = ota)
                        if (!reply.ok) throw AppFailure(when (reply.error) {
                            "CONNECT_FAILED" -> "DEVICE_NOT_CONNECTED"
                            "FILE_READ_FAILED" -> "DEVICE_PACKAGE_INVALID"
                            else -> "DEVICE_REQUEST_FAILED"
                        })
                    }
                }
                checkCurrent()
                ota.result = "transferred"
                trace("transferred")
                DeviceHostResult("DEVICE_SAVED", true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (stale()) return@main DeviceHostResult("STALE_RESULT")
                if (ota.result.isEmpty()) error = (failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED"
                trace(ota.result.ifEmpty { error }, true)
                DeviceHostResult(error)
            } finally {
                center.removeObserver(inactive)
                if (!stale()) {
                    if (interrupted) handleMeterStop()
                    updateMeterState(busy = false, phase = "", result = ota.result, error = error)
                }
            }
        }

    private suspend fun meterDisplayExchange(host: String, path: String, body: ByteArray = ByteArray(0), timeoutMs: Int = 3_000): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val fd = IosMeterNetworkClient.openConnectedSocketInternal(host, 10086, timeoutMs)
                ?: return@withContext false to "CONNECT_FAILED"
            try {
                val headers = ("POST /zeehomb-display/" + path + " HTTP/1.1\r\n" +
                    "Host: " + host + ":10086\r\n" +
                    "Origin: https://lswlc33.github.io\r\n" +
                    "X-Zeehomb-Meter: 1\r\nConnection: close\r\n" +
                    "Content-Length: " + body.size + "\r\n\r\n").encodeToByteArray()
                if (!IosMeterNetworkClient.writeAllInternal(fd, headers, timeoutMs)) return@withContext false to "WRITE_FAILED"
                if (body.isNotEmpty() && !IosMeterNetworkClient.writeAllInternal(fd, body, timeoutMs)) return@withContext false to "WRITE_FAILED"
                val raw = IosMeterNetworkClient.readHttpBodyInternal(fd, timeoutMs, max = 1024)
                    ?: return@withContext false to "INVALID_REPLY"
                true to raw
            } finally {
                IosMeterNetworkClient.closeInternal(fd)
            }
        }

    private suspend fun meterModel(): String {
        val state = repository.state.value
        val home = state.responses["vehicle_home"]?.obj()
        val raw = if (home?.text("vinNo") == identity.vin) home?.text("vehicleType").orEmpty() else ""
        return raw.ifBlank { state.vehicle?.raw?.text("vehicleType").orEmpty() }.filterNot(Char::isWhitespace).uppercase()
    }

    private suspend fun handleMeterActualSpeed(params: Map<String, String>): DeviceHostResult {
        val version = params["version"].orEmpty()
        val model = meterModel()
        val host = selectedMeterHost ?: "192.168.0.1"
        val requested = params["enabled"] == "true"
        val (ok, reply) = meterDisplayExchange(host, "display", ("ZHSPD1" + (if (requested) "1" else "0")).encodeToByteArray())
        if (!ok) {
            updateMeterState(error = "DEVICE_REQUEST_FAILED")
            return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
        }
        val match = Regex(Regex.escape(model) + " (WS\\.[0-9]+\\.[0-9]+) ([01])\n").matchEntire(reply)
        if (match == null || match.groupValues[1] != version || (match.groupValues[2] == "1") != requested) {
            updateMeterState(error = "DEVICE_REQUEST_FAILED")
            return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
        }
        updateMeterState(connected = true, error = "")
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterCard(params: Map<String, String>, cardCount: Boolean): DeviceHostResult {
        val version = params["version"].orEmpty()
        val model = meterModel()
        val host = selectedMeterHost ?: "192.168.0.1"
        val value = if (cardCount) params["count"]?.toIntOrNull() else params["opacity"]?.toIntOrNull()
        val action = if (cardCount) 'C' else 'O'
        if (value == null || (cardCount && value !in 1..2) || (!cardCount && value !in 0..100)) {
            return DeviceHostResult("DEVICE_INVALID_DATA", false)
        }
        val command = "ZHCAR1" + action + value.toString().padStart(3, '0')
        val (ok, reply) = meterDisplayExchange(host, "display", command.encodeToByteArray())
        if (!ok) {
            updateMeterState(error = "DEVICE_REQUEST_FAILED")
            return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
        }
        val prefix = "$model $version CARD "
        val tail = reply.removeSuffix("\n").takeIf { it.startsWith(prefix) }?.substring(prefix.length)
        val match = tail?.let { Regex("([0-9]{3}) ([12])").matchEntire(it) }
        val opacity = match?.groupValues?.get(1)?.toIntOrNull()
        val count = match?.groupValues?.get(2)?.toIntOrNull()
        if (opacity == null || count == null || (cardCount && count != value) || (!cardCount && opacity != value)) {
            updateMeterState(error = "DEVICE_REQUEST_FAILED")
            return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
        }
        updateMeterState(connected = true, error = "")
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterKey(params: Map<String, String>): DeviceHostResult {
        val version = params["version"].orEmpty()
        val model = meterModel()
        val host = selectedMeterHost ?: "192.168.0.1"
        val enabled = params["enabled"] == "true"
        val single = params["single"]?.toIntOrNull() ?: return DeviceHostResult("DEVICE_INVALID_DATA", false)
        val twice = params["twice"]?.toIntOrNull() ?: return DeviceHostResult("DEVICE_INVALID_DATA", false)
        val hold = params["hold"]?.toIntOrNull() ?: return DeviceHostResult("DEVICE_INVALID_DATA", false)
        val gapMs = params["gapMs"]?.toIntOrNull() ?: return DeviceHostResult("DEVICE_INVALID_DATA", false)
        val holdMs = params["holdMs"]?.toIntOrNull() ?: return DeviceHostResult("DEVICE_INVALID_DATA", false)
        if (single !in 0..6 || twice !in 0..6 || hold !in 0..6 || gapMs !in 150..700 || holdMs !in 400..4000) {
            return DeviceHostResult("DEVICE_INVALID_DATA", false)
        }
        val settings = (if (enabled) "1" else "0") + single.toString() + twice.toString() + hold.toString() +
            gapMs.toString().padStart(4, '0') + holdMs.toString().padStart(4, '0')
        val (ok, reply) = meterDisplayExchange(host, "display", ("ZHKEY1" + settings).encodeToByteArray())
        if (!ok) {
            updateMeterState(error = "DEVICE_REQUEST_FAILED")
            return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
        }
        val prefix = "$model $version KEY "
        val value = reply.removeSuffix("\n").takeIf { it.startsWith(prefix) }?.substring(prefix.length)
        if (value != settings) {
            updateMeterState(error = "DEVICE_REQUEST_FAILED")
            return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
        }
        updateMeterState(connected = true, error = "")
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterSendAudio(slot: String): DeviceHostResult {
        val bytes = pickedAudioBytes ?: return DeviceHostResult("DEVICE_PACKAGE_INVALID", false)
        val host = selectedMeterHost ?: "192.168.0.1"
        val reply = IosMeterNetworkClient.sendBinary(host, selectedMeterPort, "AUDIO " + slot + " " + bytes.size, bytes)
        if (!reply.ok) {
            appendMeterLog("[iOS LAN/P2P] Audio push failed: " + reply.error)
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        appendMeterLog("[iOS LAN/P2P] Audio queued to slot " + slot)
        return DeviceHostResult("DEVICE_AUDIO_QUEUED", true)
    }

    private fun handleMeterCopyLog(): DeviceHostResult {
        UIPasteboard.generalPasteboard.string = meterLogs.joinToString("\n").ifBlank { "—" }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun pickBinaryFile(types: List<platform.UniformTypeIdentifiers.UTType>, limit: Int? = null): Pair<String, ByteArray>? =
        withContext(Dispatchers.Main.immediate) {
            val vc = presenter() ?: return@withContext null
            val url = suspendCancellableCoroutine<NSURL?> { cont ->
                val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = limit == null).apply {
                    allowsMultipleSelection = false
                }
                val del = BinaryPickerDelegate { pickedUrl ->
                    pickerSession = null
                    if (cont.isActive) cont.resume(pickedUrl)
                }
                pickerSession = del
                picker.delegate = del
                cont.invokeOnCancellation {
                    pickerSession = null
                    vc.dismissViewControllerAnimated(true, completion = null)
                }
                vc.presentViewController(picker, animated = true, completion = null)
            } ?: return@withContext null
            val scoped = runCatching { url.startAccessingSecurityScopedResource() }.getOrDefault(false)
            try {
                val name = (url.lastPathComponent ?: "file.bin").take(200)
                val maxBytes = limit ?: 64 * 1024 * 1024
                val bytes = withContext(Dispatchers.Default) {
                    runCatching { iosReadBounded(url, maxBytes) }.getOrNull()
                } ?: return@withContext null
                if (bytes.isEmpty()) return@withContext null
                name to bytes
            } finally {
                if (scoped) runCatching { url.stopAccessingSecurityScopedResource() }
            }
        }

    override fun close() {
        if (closed) return
        closed = true
        applyScreenAwake()
        appObservers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        firmwareFile?.discard(); firmwareFile = null
        pickedPackageBytes?.fill(0); pickedPackageBytes = null
        pickedAudioBytes?.fill(0); pickedAudioBytes = null
        gaugeConnected = false
        if (route == "gauge") stopGaugeSurface(closeAfter = true)
        gaugeWaitCommand = null
        gaugeWaitDeferred?.cancel()
        gaugeWaitDeferred = null
        gaugeProtocol.clearStream()
        if (route == "external_devices") {
            externalActiveSecret = null
            resetExternal()
        }
        if (route == "controller") resetController()
        stopGpsUpdates()
        ble.close()
        if (route != "gauge") scope.cancel()
    }

    private companion object {
        private const val KEY_POWER_FORMULA = "zeehocoui.gauge.formula.v1"
        private const val KEY_MAX_OUTPUT_CURRENT_A = "zeehocoui.gauge.max_output_current_a.v1"
        private const val KEY_MAX_REGEN_CURRENT_A = "zeehocoui.gauge.max_regen_current_a.v1"
        private const val KEY_BOOST_STYLE = "zeehocoui.gauge.boost_style.v1"
        private const val KEY_BOOST_THRESHOLD_A = "zeehocoui.gauge.boost_threshold_a.v1"
        private const val KEY_NITRO_TIMER_ENABLED = "zeehocoui.gauge.nitro_timer_enabled.v1"
        private const val KEY_NITRO_COOLDOWN_SECONDS = "zeehocoui.gauge.nitro_cooldown_seconds.v1"
        private const val KEY_GPS_MODE = "zeehocoui.gauge.gps_mode.v1"
        private const val KEY_EXTERNAL_PREFIX = "zeehocoui.external.remembered.v2."
        private const val KEY_GAUGE_PERIPHERAL_PREFIX = "zeehocoui.gauge.peripheral.v1."
        private const val BLE1_AUTH = 90
        private const val BLE1_CHALLENGE = 91
        private const val BLE1_RESPONSE = 92
        private const val BLE1_AUTH_RESULT = 93
        private const val BLE1_VIRTUAL = 114
        private const val BLE1_PERIOD = 124
        private const val BLE1_DEFAULT_RESULT = 0xf2
        private const val BLE1_DASH_RESULT = 0xf3
        private const val BLE1_PERIOD_ACK = 0xfc
        private const val BLE1_PERIOD_RESULT = 0xfd
    }
}

private class GpsSpeedDelegate(
    private val onSpeedKph: (Double, Long) -> Unit,
) : NSObject(), CLLocationManagerDelegateProtocol {
    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        val loc = didUpdateLocations.lastOrNull() as? CLLocation ?: return
        val mps = loc.speed
        if (mps.isFinite() && mps >= 0.0) onSpeedKph(mps * 3.6, (loc.timestamp.timeIntervalSince1970 * 1000).toLong())
    }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        if (manager.authorizationStatus == kCLAuthorizationStatusAuthorizedAlways ||
            manager.authorizationStatus == kCLAuthorizationStatusAuthorizedWhenInUse
        ) manager.startUpdatingLocation()
    }
}

private class BinaryPickerDelegate(
    private val onDone: (NSURL?) -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        onDone(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
    }
    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        onDone(null)
    }
}private fun ByteArray.toHex(): String = joinToString("") { b -> val v = b.toInt() and 0xff; "0123456789abcdef"[v ushr 4].toString() + "0123456789abcdef"[v and 0x0f] }
private fun hexToBytes(hex: String): ByteArray? {
    val clean = hex.trim()
    if (clean.length % 2 != 0) return null
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        val hi = clean[i * 2].digitToIntOrNull(16) ?: return null
        val lo = clean[i * 2 + 1].digitToIntOrNull(16) ?: return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}
