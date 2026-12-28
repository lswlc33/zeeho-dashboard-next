@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferenceKeys
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.ui.AndroidDeviceGaugeFormula
import io.github.lswlc33.zeehoshared.SharedProtocol
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
) : DeviceHostPort {
    override fun open(identity: AppFeatureIdentity, route: String): DeviceHostSession =
        IosDeviceHostSession(repository, identity, route, meterApps, presenter)
}

private class IosDeviceHostSession(
    private val repository: AppRepository,
    private val identity: AppFeatureIdentity,
    private val route: String,
    private val meterApps: IosMeterAppsDelegate?,
    private val presenter: () -> UIViewController?,
) : DeviceHostSession {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ble = IosBleTransport()
    private var locationManager: CLLocationManager? = null
    private var locationDelegate: GpsSpeedDelegate? = null
    private var pickerSession: BinaryPickerDelegate? = null
    private var closed = false
    private var revisionCounter = 0
    private val gaugeProtocol = SharedProtocol()
    private val gaugeMetrics = LinkedHashMap<String, JsonElement>()
    private var gaugeWaitCommand: Int? = null
    private var gaugeWaitDeferred: CompletableDeferred<JsonObject>? = null
    private var gaugeConnected = false
    private var gaugeDeviceName = ""
    private var gaugeGpsSpeedKph: Double? = null

    private var selectedControllerCharUuid: String? = null
    private var controllerChars: List<IosBleCharacteristicInfo> = emptyList()
    private val externalDevices = LinkedHashMap<String, DeviceExternalDevice>()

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

    private val appObservers = if (route != "app_center" || meterApps == null) emptyList() else {
        val center = NSNotificationCenter.defaultCenter
        scope.launch {
            while (!closed) {
                val phone = meterApps.wifiAddress().orEmpty()
                if (state.value.meter.text("wifiPhone") != phone) updateAppNetwork(phone)
                delay(1_000)
            }
        }
        listOf(UIApplicationWillResignActiveNotification, UIApplicationDidBecomeActiveNotification).map { event ->
            center.addObserverForName(event, null, NSOperationQueue.mainQueue) {
                mutable.update { it.copy(foreground = event == UIApplicationDidBecomeActiveNotification) }
                updateAppNetwork(meterApps.wifiAddress().orEmpty())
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
        val formula = defaults.stringForKey(KEY_POWER_FORMULA).orEmpty()
        val maxPower = defaults.integerForKey(KEY_MAX_POWER).toInt().takeIf { it in 1000..30000 } ?: 8000
        val maxInputPower = defaults.integerForKey(KEY_MAX_INPUT_POWER).toInt().takeIf { it in 500..50000 } ?: 4000
        val boostStyle = defaults.stringForKey(KEY_BOOST_STYLE).orEmpty().ifBlank { "warp" }
        val boostThreshold = defaults.integerForKey(KEY_BOOST_THRESHOLD).toInt().takeIf { it in 1000..30000 } ?: 5000
        val gpsMode = defaults.stringForKey(KEY_GPS_MODE).orEmpty().ifBlank { "off" }
        val remembered = loadRememberedExternal()
        return DeviceHostSnapshot(
            powerFormula = formula,
            maxPowerW = maxPower,
            maxInputPowerW = maxInputPower,
            boostStyle = boostStyle,
            boostThresholdW = boostThreshold,
            useGpsAbove45 = gpsMode != "off",
            gpsMode = gpsMode,
            external = DeviceExternalSnapshot(
                remembered = remembered,
                bluetoothSupported = true,
                bluetoothEnabled = ble.isPoweredOn(),
                permissionGranted = ble.isAuthorized(),
                vehicleAvailable = identity.vin.isNotBlank(),
            ),
            foreground = true,
        )
    }

    override suspend fun perform(command: DeviceHostCommand): DeviceHostResult {
        if (closed) return DeviceHostResult("STALE", false)
        if (!repository.featureIdentityCurrent(identity)) return DeviceHostResult("STALE_RESULT", false)
        return when (command.action) {
            DeviceHostAction.GaugeFormula -> handleGaugeFormula(command.params["formula"].orEmpty())
            DeviceHostAction.GaugeMaxPower -> handleGaugeMaxPower(command.params["watts"].orEmpty())
            DeviceHostAction.GaugeMaxInputPower -> handleGaugeMaxInputPower(command.params["watts"].orEmpty())
            DeviceHostAction.GaugeBoostStyle -> handleGaugeBoostStyle(command.params["style"].orEmpty())
            DeviceHostAction.GaugeBoostThreshold -> handleGaugeBoostThreshold(command.params["watts"].orEmpty())
            DeviceHostAction.GaugeGps -> handleGaugeGps(command.params["mode"].orEmpty())

            DeviceHostAction.GaugeConnect -> handleGaugeConnect(command.params)
            DeviceHostAction.GaugeDisconnect -> {
                resetGaugeSession("disconnected", "")
                DeviceHostResult("DEVICE_SAVED", true)
            }

            DeviceHostAction.ControllerConnect -> handleControllerConnect(command.params)
            DeviceHostAction.ControllerSelect -> handleControllerSelect(command.params["uuid"].orEmpty())
            DeviceHostAction.ControllerWrite -> handleControllerWrite(command.params)

            DeviceHostAction.ExternalScan -> handleExternalScan()
            DeviceHostAction.ExternalStopScan -> handleExternalStopScan()
            DeviceHostAction.ExternalConnect -> handleExternalConnect(command.params["id"].orEmpty())
            DeviceHostAction.ExternalDisconnect -> handleExternalDisconnect()
            DeviceHostAction.ExternalRetry -> handleExternalConnect(mutable.value.external.remembered?.id.orEmpty())
            DeviceHostAction.ExternalForget -> handleExternalForget()
            DeviceHostAction.ExternalPermissionSettings -> openAppSettings()


            DeviceHostAction.InductiveRefresh -> handleInductiveRefresh()
            DeviceHostAction.InductivePair -> handleInductivePair(command.params)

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

    private fun handleGaugeMaxPower(wattsStr: String): DeviceHostResult {
        val watts = wattsStr.trim().toIntOrNull()?.takeIf { it in 1000..30000 }
            ?: return DeviceHostResult("FAILED", false)
        defaults.setInteger(watts.toLong(), forKey = KEY_MAX_POWER)
        defaults.synchronize()
        mutable.update { it.copy(maxPowerW = watts) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeMaxInputPower(wattsStr: String): DeviceHostResult {
        val watts = wattsStr.trim().toIntOrNull()?.takeIf { it in 500..50000 }
            ?: return DeviceHostResult("FAILED", false)
        defaults.setInteger(watts.toLong(), forKey = KEY_MAX_INPUT_POWER)
        defaults.synchronize()
        mutable.update { it.copy(maxInputPowerW = watts) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeBoostStyle(style: String): DeviceHostResult {
        val normalized = if (style in setOf("warp", "aurora", "sustained", "off")) style else "warp"
        defaults.setObject(normalized, forKey = KEY_BOOST_STYLE)
        defaults.synchronize()
        mutable.update { it.copy(boostStyle = normalized) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeBoostThreshold(wattsStr: String): DeviceHostResult {
        val watts = wattsStr.trim().toIntOrNull()?.takeIf { it in 1000..30000 }
            ?: return DeviceHostResult("FAILED", false)
        defaults.setInteger(watts.toLong(), forKey = KEY_BOOST_THRESHOLD)
        defaults.synchronize()
        mutable.update { it.copy(boostThresholdW = watts) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleGaugeGps(mode: String): DeviceHostResult {
        val normalized = if (mode in setOf("off", "above_45", "always")) mode else "off"
        defaults.setObject(normalized, forKey = KEY_GPS_MODE)
        defaults.synchronize()
        if (normalized == "off") {
            stopGpsUpdates()
            mutable.update { it.copy(gpsMode = "off", useGpsAbove45 = false, gpsPermissionDenied = false) }
            return DeviceHostResult("DEVICE_SAVED", true)
        }
        val started = startGpsUpdates()
        mutable.update { it.copy(gpsMode = normalized, useGpsAbove45 = true, gpsPermissionDenied = !started) }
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
        val delegate = GpsSpeedDelegate { speedKph ->
            gaugeGpsSpeedKph = speedKph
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
    }

    private fun resetGaugeSession(state: String, reason: String) {
        gaugeConnected = false
        gaugeDeviceName = ""
        gaugeMetrics.clear()
        gaugeProtocol.clearStream()
        gaugeWaitCommand = null
        gaugeWaitDeferred?.cancel()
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

    private fun publishGaugeTelemetry() {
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
    }

    private suspend fun loadGaugeBleMaterial(): Triple<String, String, String>? {
        fun extract(obj: JsonObject?): Triple<String, String, String>? {
            if (obj == null) return null
            val mac = obj.text("bluetoothAddress").trim().uppercase()
            val enc = obj["encryptInfo"] as? JsonObject ?: return null
            val key = enc.text("key").trim()
            val encryptValue = enc.text("encryptValue").trim()
            if (key.isEmpty() || encryptValue.length != 128) return null
            return Triple(mac, key, encryptValue)
        }
        extract(repository.state.value.responses["vehicle_home"]?.takeIf { it.ok }?.obj())?.let { return it }
        val fetched = runCatching { repository.callFeature(identity, "vehicle_home") }.getOrNull()?.takeIf { it.ok }?.obj()
        extract(fetched)?.let { return it }
        val setInfo = repository.state.value.responses["vehicle_set_info"]?.takeIf { it.ok }?.obj()
        return extract(setInfo)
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

    private fun matchesGaugeDevice(dev: IosBleScannedDevice, mac: String): Boolean {
        if (dev.serviceUuids.any { it.contains("B354", ignoreCase = true) }) return true
        val macBytes = macToBytes(mac)
        if (macBytes != null && dev.manufacturerData.isNotEmpty()) {
            if (containsSubarray(dev.manufacturerData, macBytes)) return true
            if (containsSubarray(dev.manufacturerData, macBytes.reversedArray())) return true
        }
        val upperName = dev.name.uppercase().replace(":", "").replace("-", "")
        val cleanMac = mac.replace(":", "").replace("-", "").uppercase()
        if (cleanMac.length == 12 && (upperName.contains(cleanMac.takeLast(6)) || upperName.contains(cleanMac.takeLast(4)))) return true
        return upperName.contains("ZEEHO") || upperName.contains("CFMOTO") || upperName.contains("TBOX")
    }

    private suspend fun discoverGaugePeripheral(mac: String): CBPeripheral? {
        // 1. Already connected to iOS (e.g. via system Bluetooth / official app) — scanning never returns these.
        ble.retrieveConnectedPeripherals(listOf(ZeehoBleUuids.BLE1_SERVICE)).firstOrNull()?.let { return it }
        // 2. Previously matched CoreBluetooth peripheral UUID for this VIN.
        val savedUuid = defaults.stringForKey(KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin).orEmpty()
        if (savedUuid.isNotBlank()) {
            ble.retrievePeripheral(savedUuid)?.let { return it }
        }
        // 3. Filtered scan for BLE1 service UUID.
        val filteredHit = CompletableDeferred<CBPeripheral>()
        ble.startScan(listOf(ZeehoBleUuids.BLE1_SERVICE)) { dev ->
            if (!filteredHit.isCompleted) filteredHit.complete(dev.peripheral)
        }
        val byService = withTimeoutOrNull(2_500L) { filteredHit.await() }
        ble.stopScan()
        if (byService != null) return byService
        // 4. Unfiltered scan matching MAC in manufacturer data or device name.
        val broadHit = CompletableDeferred<CBPeripheral>()
        ble.startScan(emptyList()) { dev ->
            if (!broadHit.isCompleted && matchesGaugeDevice(dev, mac)) broadHit.complete(dev.peripheral)
        }
        val byBroad = withTimeoutOrNull(3_500L) { broadHit.await() }
        ble.stopScan()
        return byBroad
    }

    private fun handleGaugeNotify(bytes: ByteArray) {
        if (bytes.isEmpty() || closed) return
        val nowMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong().coerceAtLeast(0L)
        val decodedText = gaugeProtocol.feedFramesJSON(bytes.toHex(), nowMs)
        val parsed = runCatching { Json.parseToJsonElement(decodedText).jsonObject }.getOrNull() ?: return
        val frames = parsed["frames"] as? JsonArray ?: return
        var telemetryUpdated = false
        for (element in frames) {
            val frame = element as? JsonObject ?: continue
            val cmd = frame["command"]?.jsonPrimitive?.intOrNull ?: continue
            val waiterCmd = gaugeWaitCommand
            val waiter = gaugeWaitDeferred
            if (waiter != null && waiterCmd != null && (cmd == waiterCmd || (waiterCmd == BLE1_DEFAULT_RESULT && cmd == BLE1_DASH_RESULT))) {
                gaugeWaitCommand = null
                gaugeWaitDeferred = null
                waiter.complete(frame)
            }
            if (cmd == BLE1_DASH_RESULT || cmd == BLE1_PERIOD_RESULT) {
                val telemetry = frame["telemetry"] as? JsonObject
                if (telemetry != null) {
                    telemetry.forEach { (k, v) -> gaugeMetrics[k] = v }
                    if (cmd == BLE1_DASH_RESULT) {
                        val rawFields = (frame["rawFields"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                        val present = rawFields.mapNotNull { it["field"]?.jsonPrimitive?.intOrNull }.toSet()
                        if (present.size == rawFields.size && (2..4).all { it in present }) {
                            if (5 !in present) gaugeMetrics["modeRaw"] = JsonPrimitive(0)
                            if (6 !in present) gaugeMetrics["lightRaw"] = JsonPrimitive(0)
                        }
                    }
                    telemetryUpdated = true
                }
            }
        }
        if (telemetryUpdated && gaugeConnected) publishGaugeTelemetry()
    }

    private suspend fun sendGaugeCommand(command: Int, payloadHex: String, expectCommand: Int, timeoutMs: Long): JsonObject? {
        val frameHex = gaugeProtocol.encodeFrameHex(command, payloadHex)
        if (frameHex.startsWith("error:")) return null
        val frameBytes = hexToBytes(frameHex) ?: return null
        val deferred = CompletableDeferred<JsonObject>()
        gaugeWaitCommand = expectCommand
        gaugeWaitDeferred = deferred
        val written = ble.write(ZeehoBleUuids.WRITE_CHAR, frameBytes, withResponse = true)
        if (!written) {
            if (gaugeWaitDeferred === deferred) { gaugeWaitCommand = null; gaugeWaitDeferred = null }
            return null
        }
        val reply = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (gaugeWaitDeferred === deferred) { gaugeWaitCommand = null; gaugeWaitDeferred = null }
        return reply
    }

    private suspend fun handleGaugeConnect(params: Map<String, String>): DeviceHostResult {
        val silent = params["silent"] == "true"
        if (!ble.isAuthorized()) {
            ble.requestAuthorizationIfNeeded(!silent)
            resetGaugeSession("error", "PERMISSION_REQUIRED")
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        if (!ble.waitForPoweredOn()) {
            resetGaugeSession("error", "BLUETOOTH_REQUIRED")
            return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        }
        updateGaugeProgress("connecting", "loading_material")
        val material = loadGaugeBleMaterial() ?: run {
            resetGaugeSession("error", "missing_bluetooth_material")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val (bleMac, aesKey, encryptValueHex) = material
        updateGaugeProgress("connecting", "scanning")
        val target = discoverGaugePeripheral(bleMac) ?: run {
            resetGaugeSession("error", "no_devices")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        updateGaugeProgress("connecting", "connecting")
        gaugeProtocol.clearStream()
        gaugeMetrics.clear()
        val chars = ble.connect(
            peripheral = target,
            onNotify = { _, bytes -> handleGaugeNotify(bytes) },
            onDisconnect = {
                resetGaugeSession("disconnected", "gatt_disconnected")
            },
        )
        if (chars == null) {
            defaults.removeObjectForKey(KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin)
            resetGaugeSession("error", "connect_failed")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val hasWrite = chars.any { it.uuid.equals(ZeehoBleUuids.WRITE_CHAR, ignoreCase = true) || it.uuid.endsWith(ZeehoBleUuids.WRITE_CHAR, ignoreCase = true) }
        val hasNotify = chars.any { it.uuid.equals(ZeehoBleUuids.NOTIFY_CHAR, ignoreCase = true) || it.uuid.endsWith(ZeehoBleUuids.NOTIFY_CHAR, ignoreCase = true) }
        if (!hasWrite || !hasNotify) {
            defaults.removeObjectForKey(KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin)
            resetGaugeSession("error", "service_missing")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        defaults.setObject(target.identifier.UUIDString, forKey = KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin)
        defaults.synchronize()
        if (!ble.enableNotifyAndWait(ZeehoBleUuids.NOTIFY_CHAR)) {
            resetGaugeSession("error", "notify_failed")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        // BLE1 3-step challenge-response authentication: 90 -> 91 -> 92 -> 93.
        updateGaugeProgress("authenticating", "authenticating")
        val authPayloadHex = "0a40" + encryptValueHex.lowercase()
        val challengeFrame = sendGaugeCommand(BLE1_AUTH, authPayloadHex, BLE1_CHALLENGE, 8_000L) ?: run {
            resetGaugeSession("error", "auth_timeout")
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
        val authResultFrame = sendGaugeCommand(BLE1_RESPONSE, responsePayloadHex, BLE1_AUTH_RESULT, 8_000L) ?: run {
            resetGaugeSession("error", "auth_timeout")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val resultRawFields = (authResultFrame["rawFields"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val authStatus = resultRawFields.firstOrNull {
            it["field"]?.jsonPrimitive?.intOrNull == 1 && it["wire"]?.jsonPrimitive?.intOrNull == 0
        }?.get("numericBits")?.jsonPrimitive?.longOrNull ?: -1L
        if (authStatus != 0L) {
            resetGaugeSession("error", "auth_failed")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        // Start Dash (114 -> F2/F3) and Periodic (124 -> FC/FD) telemetry streams.
        updateGaugeProgress("subscribing", "subscribing")
        sendGaugeCommand(BLE1_VIRTUAL, "0801", BLE1_DEFAULT_RESULT, 4_000L)
        sendGaugeCommand(BLE1_PERIOD, "0801", BLE1_PERIOD_ACK, 4_000L)
        gaugeConnected = true
        gaugeDeviceName = target.name.orEmpty()
        if (mutable.value.gpsMode != "off") startGpsUpdates()
        publishGaugeTelemetry()
        return DeviceHostResult("DEVICE_SAVED", true)
    }
    private suspend fun handleControllerConnect(params: Map<String, String>): DeviceHostResult {
        val automatic = params["automatic"] == "true"
        if (!ble.isAuthorized()) {
            ble.requestAuthorizationIfNeeded(!automatic)
            updateController("error", "permission_required")
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        if (!ble.waitForPoweredOn()) {
            updateController("error", "bluetooth_disabled")
            return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        }
        updateController("scanning", "")
        var found: IosBleScannedDevice? = null
        ble.startScan(emptyList()) { dev ->
            val n = dev.name.uppercase()
            if (found == null && (n.contains("ZEEHO") || n.contains("CFMOTO") || n.contains("CTRL") || dev.serviceUuids.any { it.contains("B354", true) || it.contains("FFE0", true) })) {
                found = dev
            }
        }
        delay(3_000L)
        ble.stopScan()
        val target = found ?: ble.scannedDevices().firstOrNull() ?: run {
            updateController("error", "no_devices")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        updateController("connecting", "", name = target.name)
        val chars = ble.connect(target.peripheral) ?: run {
            updateController("error", "connect_failed", name = target.name)
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        controllerChars = chars.filter { it.writable }
        revisionCounter += 1
        val rev = "ios-ctrl-" + revisionCounter
        if (controllerChars.size == 1) {
            selectedControllerCharUuid = controllerChars.first().uuid
            mutable.update {
                it.copy(controllerRevision = rev, controller = buildJsonObject {
                    put("state", "ready"); put("name", target.name); put("uuid", selectedControllerCharUuid.orEmpty())
                })
            }
            return DeviceHostResult("DEVICE_SAVED", true)
        }
        if (controllerChars.isEmpty()) {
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

    private fun handleControllerSelect(uuid: String): DeviceHostResult {
        if (uuid.isBlank() || controllerChars.none { it.uuid.equals(uuid, ignoreCase = true) }) return DeviceHostResult("FAILED", false)
        selectedControllerCharUuid = uuid
        revisionCounter += 1
        mutable.update { snap ->
            snap.copy(controllerRevision = "ios-ctrl-" + revisionCounter, controller = buildJsonObject {
                put("state", "ready")
                put("name", snap.controller["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                put("uuid", uuid)
            })
        }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleControllerWrite(params: Map<String, String>): DeviceHostResult {
        val uuid = selectedControllerCharUuid ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val expectedRev = params["revision"].orEmpty()
        if (expectedRev.isNotBlank() && expectedRev != mutable.value.controllerRevision) return DeviceHostResult("STALE_RESULT", false)
        val voltageIdx = params["voltage"]?.toIntOrNull()?.coerceIn(0, 2) ?: 2
        val currentIdx = params["current"]?.toIntOrNull()?.coerceIn(0, 8) ?: 8
        updateController("writing", "")
        val currentValues = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 15)
        val payload = ByteArray(13)
        byteArrayOf(0x6A, 0xA5.toByte(), 0x00, 0x70, 0x57, 0x45, 0x77, 0x76, 0x65, 0x6E).copyInto(payload)
        payload[10] = (voltageIdx + 1).toByte()
        payload[11] = currentValues[currentIdx].toByte()
        payload[12] = 0x39
        val ok = ble.write(uuid, payload, withResponse = true)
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

    private suspend fun handleExternalScan(): DeviceHostResult {
        if (!ble.isAuthorized()) {
            ble.requestAuthorizationIfNeeded(true)
            mutable.update { it.copy(external = it.external.copy(permissionGranted = false, error = "PERMISSION_REQUIRED")) }
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        if (!ble.waitForPoweredOn()) {
            mutable.update { it.copy(external = it.external.copy(bluetoothEnabled = false, error = "BLUETOOTH_REQUIRED")) }
            return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        }
        externalDevices.clear()
        mutable.update { it.copy(external = it.external.copy(scanning = true, bluetoothEnabled = true, permissionGranted = true, error = "", devices = emptyList())) }
        ble.startScan(emptyList()) { scanned ->
            val family = classifyExternalFamily(scanned.name, scanned.serviceUuids)
            externalDevices[scanned.id] = DeviceExternalDevice(scanned.id, scanned.name, family, scanned.rssi)
            mutable.update { snap -> snap.copy(external = snap.external.copy(devices = externalDevices.values.toList())) }
        }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleExternalStopScan(): DeviceHostResult {
        ble.stopScan()
        mutable.update { it.copy(external = it.external.copy(scanning = false)) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleExternalConnect(id: String): DeviceHostResult {
        if (id.isBlank()) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        if (!ble.isAuthorized()) {
            ble.requestAuthorizationIfNeeded(true)
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        if (!ble.waitForPoweredOn()) return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        ble.stopScan()
        val device = externalDevices[id] ?: mutable.value.external.remembered?.takeIf { it.id == id }
        val peripheral = ble.findPeripheral(id)
        if (device != null) saveRememberedExternal(device)
        mutable.update { it.copy(external = it.external.copy(scanning = false, busy = true, remembered = device ?: it.external.remembered, connection = "CONNECTING", error = "")) }
        if (peripheral == null) {
            mutable.update { it.copy(external = it.external.copy(busy = false, connected = false, connection = "DISCONNECTED", error = "DEVICE_NOT_CONNECTED")) }
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val chars = ble.connect(
            peripheral = peripheral,
            onNotify = { _, bytes ->
                if (bytes.isNotEmpty()) {
                    val now = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
                    mutable.update { snap -> snap.copy(external = snap.external.copy(connected = true, stale = false, lastDataAtMs = now)) }
                }
            },
            onDisconnect = { mutable.update { snap -> snap.copy(external = snap.external.copy(connected = false, busy = false, connection = "DISCONNECTED")) } },
        )
        if (chars == null) {
            mutable.update { it.copy(external = it.external.copy(busy = false, connected = false, connection = "DISCONNECTED", error = "DEVICE_NOT_CONNECTED")) }
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        chars.filter { it.notifiable }.forEach { ble.enableNotify(it.uuid) }
        mutable.update { it.copy(external = it.external.copy(busy = false, connected = true, connection = "CONNECTED", telemetryDevice = device ?: it.external.remembered, error = "")) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleExternalDisconnect(): DeviceHostResult {
        ble.disconnect()
        mutable.update { it.copy(external = it.external.copy(connected = false, busy = false, connection = "DISCONNECTED")) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun handleExternalForget(): DeviceHostResult {
        ble.disconnect()
        defaults.removeObjectForKey(KEY_EXTERNAL_REMEMBERED)
        defaults.synchronize()
        mutable.update { it.copy(external = it.external.copy(remembered = null, connected = false, telemetryDevice = null, connection = "DISCONNECTED")) }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private fun classifyExternalFamily(name: String, services: List<String>): DeviceExternalFamily {
        val upper = name.uppercase()
        return when {
            upper.contains("ANT") -> DeviceExternalFamily.ANT
            upper.contains("JBD") || upper.contains("XIAOXIANG") -> DeviceExternalFamily.JBD
            upper.contains("JK-") || upper.contains("JIKONG") -> DeviceExternalFamily.JIKONG
            upper.contains("YANYANG") || upper.contains("YY-") -> DeviceExternalFamily.YANYANG
            upper.contains("GUOXUAN") -> DeviceExternalFamily.GUOXUAN
            upper.contains("YADI") || upper.contains("YADEA") -> DeviceExternalFamily.YADI
            upper.contains("MINGTANG") -> DeviceExternalFamily.MINGTANG
            upper.contains("LANBAO") -> DeviceExternalFamily.LANBAO
            upper.contains("LUXING") -> DeviceExternalFamily.LUXING
            services.any { it.contains("FFE0", true) || it.contains("FF00", true) } -> DeviceExternalFamily.JBD
            else -> DeviceExternalFamily.UNKNOWN
        }
    }

    private fun saveRememberedExternal(device: DeviceExternalDevice) {
        defaults.setObject(device.id + "|" + device.name + "|" + device.family.name, forKey = KEY_EXTERNAL_REMEMBERED)
        defaults.synchronize()
    }

    private fun loadRememberedExternal(): DeviceExternalDevice? {
        val raw = defaults.stringForKey(KEY_EXTERNAL_REMEMBERED).orEmpty()
        val parts = raw.split("|")
        if (parts.size < 3 || parts[0].isBlank()) return null
        val family = DeviceExternalFamily.entries.firstOrNull { it.name == parts[2] } ?: DeviceExternalFamily.UNKNOWN
        return DeviceExternalDevice(parts[0], parts[1], family)
    }

    private fun openAppSettings(): DeviceHostResult {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return DeviceHostResult("FAILED", false)
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = null)
        return DeviceHostResult("DEVICE_SAVED", true)
    }


    private suspend fun handleInductiveRefresh(): DeviceHostResult {
        val authorized = ble.isAuthorized()
        if (!authorized) ble.requestAuthorizationIfNeeded(false)
        val powered = if (authorized) ble.waitForPoweredOn(1_500L) else false
        mutable.update {
            it.copy(inductive = buildJsonObject {
                put("bluetoothEnabled", powered); put("permissionGranted", authorized)
                put("canPair", authorized && powered && identity.vin.isNotBlank())
                put("state", if (authorized && powered) "ready" else "unavailable")
            })
        }
        return when {
            !authorized -> DeviceHostResult("PERMISSION_REQUIRED", false)
            !powered -> DeviceHostResult("BLUETOOTH_REQUIRED", false)
            else -> DeviceHostResult("DEVICE_SAVED", true)
        }
    }

    private suspend fun handleInductivePair(params: Map<String, String>): DeviceHostResult {
        if (!ble.isAuthorized()) {
            ble.requestAuthorizationIfNeeded(true)
            return DeviceHostResult("PERMISSION_REQUIRED", false)
        }
        if (!ble.waitForPoweredOn()) return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        val opId = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
        val runId = "ios-ind-" + opId
        mutable.update {
            it.copy(inductive = buildJsonObject {
                put("state", "pairing"); put("bluetoothEnabled", true); put("permissionGranted", true); put("operationId", opId)
                put("events", buildJsonArray {
                    add(buildJsonObject {
                        put("event", "pair_request_started"); put("runid", runId)
                        put("detail", buildJsonObject { put("operationId", opId); put("accepted", true) })
                    })
                })
            })
        }
        var found: IosBleScannedDevice? = null
        ble.startScan(listOf(ZeehoBleUuids.BLE1_SERVICE)) { dev -> if (found == null) found = dev }
        delay(3_000L)
        ble.stopScan()
        val target = found ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val chars = ble.connect(target.peripheral) ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        if (chars.isNotEmpty()) ble.enableNotify(ZeehoBleUuids.NOTIFY_CHAR)
        return DeviceHostResult("PAIR_REQUEST_STARTED", true)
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
        val endpoints = IosMeterNetworkClient.discoverMeters()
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
        val reply = IosMeterNetworkClient.exchangeText(host, selectedMeterPort, "VERSION")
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

    private fun meterOtaSendFrame(fd: Int, control: Int, command: Int, body: ByteArray, timeoutMs: Int): Boolean {
        val header = ByteArray(10)
        header[0] = 1
        header[1] = control.toByte()
        header[2] = (command and 0xFF).toByte()
        header[3] = ((command ushr 8) and 0xFF).toByte()
        header[4] = ((command ushr 16) and 0xFF).toByte()
        header[5] = ((command ushr 24) and 0xFF).toByte()
        header[6] = (body.size and 0xFF).toByte()
        header[7] = ((body.size ushr 8) and 0xFF).toByte()
        header[8] = ((body.size ushr 16) and 0xFF).toByte()
        header[9] = ((body.size ushr 24) and 0xFF).toByte()
        if (!IosMeterNetworkClient.writeAllInternal(fd, header, timeoutMs)) return false
        return body.isEmpty() || IosMeterNetworkClient.writeAllInternal(fd, body, timeoutMs)
    }

    private fun meterOtaAccept(fd: Int, expected: Int, timeoutMs: Int): JsonObject? {
        val head = IosMeterNetworkClient.readExactInternal(fd, 10, timeoutMs) ?: return null
        if ((head[0].toInt() and 0xFF) != 1 || (head[1].toInt() and 0xFF) != 2) return null
        val command = (head[2].toInt() and 0xFF) or ((head[3].toInt() and 0xFF) shl 8) or
            ((head[4].toInt() and 0xFF) shl 16) or ((head[5].toInt() and 0xFF) shl 24)
        if (command != expected) return null
        val length = (head[6].toInt() and 0xFF) or ((head[7].toInt() and 0xFF) shl 8) or
            ((head[8].toInt() and 0xFF) shl 16) or ((head[9].toInt() and 0xFF) shl 24)
        if (length <= 0 || length > 65536) return null
        val body = IosMeterNetworkClient.readExactInternal(fd, length, timeoutMs) ?: return null
        val obj = runCatching { Json.parseToJsonElement(body.decodeToString()) as? JsonObject }.getOrNull() ?: return null
        return if ((obj["code"] as? JsonPrimitive)?.contentOrNull == "1") obj else null
    }

    private suspend fun handleMeterPushOta(command: DeviceHostCommand, phoneOta: Boolean): DeviceHostResult {
        val meter = state.value.meter
        if (command.params["flash"] != "true" || command.params["packageId"] != meterPackageId.toString() ||
            command.params["revision"].orEmpty() != meter.text("revision") || repository.state.value.vehicle?.shared != false) {
            return DeviceHostResult("STALE_RESULT", false)
        }
        if (meter["busy"] == JsonPrimitive(true)) return DeviceHostResult("DEVICE_BUSY", false)
        if (meter["connected"] != JsonPrimitive(true)) return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        if (packageLocalOnly) return DeviceHostResult("DEVICE_PACKAGE_INVALID", false)
        val file = firmwareFile
        val stored = pickedPackageBytes
        val host = selectedMeterHost ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val run = IosAppPlatform().randomId()
        fun trace(detail: String, failed: Boolean = false) =
            IosAppLog.event("meter-pack-push", "仪表固件推送", "run=$run $detail", failed)
        val payload = try {
            if (file != null) withContext(Dispatchers.Default) { iosReadBounded(NSURL.fileURLWithPath(file.path), 512 * 1024 * 1024) }
            else stored?.copyOf() ?: return DeviceHostResult("DEVICE_PACKAGE_INVALID", false)
        } catch (_: Exception) {
            return DeviceHostResult("DEVICE_PACKAGE_INVALID", false)
        }
        val size = payload.size.toLong()
        if (size !in 1..(512L * 1024 * 1024)) {
            payload.fill(0)
            return DeviceHostResult("DEVICE_PACKAGE_INVALID", false)
        }
        val port = if (phoneOta) selectedMeterPort else command.params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: return DeviceHostResult("DEVICE_INVALID_DATA", false)
        appendMeterLog("[OTA] connect phone=$phoneOta bytes=$size port=$port")
        trace("started phone=$phoneOta bytes=$size")
        var milestone = -1
        updateMeterState(busy = true, phase = "data", progress = 0, result = "", error = "")
        val progress: (Int) -> Unit = { pct ->
            val step = pct / 25
            if (step > milestone) {
                milestone = step
                trace("sent=$pct%")
                scope.launch { appendMeterLog("[OTA] sent=$pct%") }
            }
            scope.launch { if (state.value.meter["busy"] == JsonPrimitive(true)) updateMeterState(progress = pct) }
        }
        var fd: Int? = null
        try {
            if (phoneOta) {
                val version = meterOtaVersion(payload)
                if (version == null) {
                    trace("package-invalid", true)
                    return DeviceHostResult("DEVICE_PACKAGE_INVALID", false)
                }
                val md5 = meterOtaMd5(payload)
                val model = meterModel()
                fd = IosMeterNetworkClient.openConnectedSocketInternal(host, selectedMeterPort, 5_000)
                    ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
                if (!meterOtaSendFrame(fd, 1, 0x10000011, ByteArray(0), 5_000)) return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                meterOtaAccept(fd, 0x80000011.toInt(), 5_000) ?: return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                val metadata = buildJsonObject {
                    put("fileName", "package.pkg")
                    put("version", version)
                    put("md5", md5)
                    put("fileSize", size)
                    put("vehicleType", model)
                }.toString().encodeToByteArray()
                if (!meterOtaSendFrame(fd, 1, 0x10000001, metadata, 15_000)) return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                meterOtaAccept(fd, 0x80000001.toInt(), 15_000) ?: return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                if (!meterOtaSendFrame(fd, 1, 0x10000002, ByteArray(0), 15_000)) return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                meterOtaAccept(fd, 0x80000002.toInt(), 15_000) ?: return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                var offset = 0
                while (offset < payload.size) {
                    val end = minOf(offset + 4096, payload.size)
                    if (!meterOtaSendFrame(fd, 0, 0x10000005, payload.copyOfRange(offset, end), 15_000)) return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                    offset = end
                    progress(offset * 100 / payload.size)
                    if (offset % (256 * 1024) == 0 && !repository.featureIdentityCurrent(identity)) return DeviceHostResult("STALE_RESULT", false)
                }
                if (!meterOtaSendFrame(fd, 1, 0x10000003, ByteArray(0), 15_000)) return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                meterOtaAccept(fd, 0x80000003.toInt(), 15_000) ?: return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                meterOtaAccept(fd, 0x80000004.toInt(), 60_000) ?: return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
                if (!meterOtaSendFrame(fd, 2, 0x80000004.toInt(), ByteArray(0), 5_000)) return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
            } else {
                val header = "START OTA " + size
                val reply = if (file != null) IosMeterNetworkClient.sendFirmware(host, port, header, file, progress)
                else IosMeterNetworkClient.sendBinary(host, port, header, payload, onProgress = progress)
                if (!reply.ok) {
                    trace("transfer-failed", true)
                    updateMeterState(error = "DEVICE_NOT_CONNECTED")
                    return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
                }
            }
            trace("transferred")
            updateMeterState(busy = false, progress = 100, result = "transferred", error = "")
            return DeviceHostResult("DEVICE_SAVED", true)
        } catch (failure: Throwable) {
            trace("interrupted", true)
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            updateMeterState(busy = false, error = "DEVICE_REQUEST_FAILED")
            return DeviceHostResult("DEVICE_REQUEST_FAILED", false)
        } finally {
            fd?.let { IosMeterNetworkClient.closeInternal(it) }
            payload.fill(0)
            updateMeterState(busy = false, phase = "")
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
        closed = true
        appObservers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        firmwareFile?.discard(); firmwareFile = null
        pickedPackageBytes?.fill(0); pickedPackageBytes = null
        pickedAudioBytes?.fill(0); pickedAudioBytes = null
        gaugeConnected = false
        gaugeWaitCommand = null
        gaugeWaitDeferred?.cancel()
        gaugeWaitDeferred = null
        gaugeProtocol.clearStream()
        stopGpsUpdates()
        ble.close()
        scope.cancel()
    }

    private companion object {
        private const val KEY_POWER_FORMULA = "zeehocoui.gauge.formula.v1"
        private const val KEY_MAX_POWER = "zeehocoui.gauge.max_power.v1"
        private const val KEY_MAX_INPUT_POWER = "zeehocoui.gauge.max_input_power.v1"
        private const val KEY_BOOST_STYLE = "zeehocoui.gauge.boost_style.v1"
        private const val KEY_BOOST_THRESHOLD = "zeehocoui.gauge.boost_threshold.v1"
        private const val KEY_GPS_MODE = "zeehocoui.gauge.gps_mode.v1"
        private const val KEY_EXTERNAL_REMEMBERED = "zeehocoui.external.remembered.v1"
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
    private val onSpeedKph: (Double) -> Unit,
) : NSObject(), CLLocationManagerDelegateProtocol {
    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        val loc = didUpdateLocations.lastOrNull() as? CLLocation ?: return
        val mps = loc.speed
        if (mps.isFinite() && mps >= 0.0) onSpeedKph(mps * 3.6)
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
