@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.ui.AndroidDeviceGaugeFormula
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import platform.CoreLocation.*
import platform.Foundation.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeData
import platform.darwin.NSObject
import platform.posix.memcpy
import kotlin.coroutines.resume

/**
 * Full iOS DeviceHostPort implementation:
 * - Gauge settings & GPS speed (NSUserDefaults + CoreLocation)
 * - BLE transport (CoreBluetooth) for gauge telemetry, controller tuning, external BMS, inductive key
 * - Local-network / Hotspot TCP transport (iOS equivalent for Wi-Fi Direct / P2P) for meter OTA & display controls
 * - Native document picker, URL opener, and UIPasteboard integration
 */
public class IosDeviceHostPort(
    private val repository: AppRepository,
    private val presenter: () -> UIViewController?,
) : DeviceHostPort {
    override fun open(identity: AppFeatureIdentity, route: String): DeviceHostSession =
        IosDeviceHostSession(repository, identity, route, presenter)
}

private class IosDeviceHostSession(
    private val repository: AppRepository,
    private val identity: AppFeatureIdentity,
    private val route: String,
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

    private var selectedControllerCharUuid: String? = null
    private var controllerChars: List<IosBleCharacteristicInfo> = emptyList()
    private val externalDevices = LinkedHashMap<String, DeviceExternalDevice>()

    private var discoveredMeters: List<IosMeterEndpoint> = emptyList()
    private var selectedMeterHost: String? = null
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

            DeviceHostAction.GaugeConnect -> handleGaugeConnect()
            DeviceHostAction.GaugeDisconnect -> {
                ble.disconnect()
                mutable.update { it.copy(gauge = buildJsonObject { put("state", "disconnected"); put("connected", false) }) }
                DeviceHostResult("DEVICE_SAVED", true)
            }

            DeviceHostAction.ControllerConnect -> handleControllerConnect()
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
            DeviceHostAction.MeterActualSpeed -> handleMeterDisplayCmd("ACTUAL_SPEED " + (command.params["enabled"] ?: "0"))
            DeviceHostAction.MeterCardCount -> handleMeterDisplayCmd("CARD_COUNT " + (command.params["count"] ?: "3"))
            DeviceHostAction.MeterOpacity -> handleMeterDisplayCmd("OPACITY " + (command.params["opacity"] ?: "80"))
            DeviceHostAction.MeterKey -> handleMeterDisplayCmd("KEY " + command.params.entries.joinToString(",") { it.key + "=" + it.value })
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
            mutable.update { snap ->
                val cur = snap.gauge.toMutableMap()
                cur["speedKph"] = JsonPrimitive(speedKph)
                cur["gps"] = JsonPrimitive(true)
                snap.copy(gauge = JsonObject(cur))
            }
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

    private suspend fun handleGaugeConnect(): DeviceHostResult {
        if (!ble.isAuthorized()) return DeviceHostResult("PERMISSION_REQUIRED", false)
        if (!ble.waitForPoweredOn()) return DeviceHostResult("BLUETOOTH_REQUIRED", false)
        mutable.update { it.copy(gauge = buildJsonObject { put("state", "connecting"); put("connected", false); put("busy", true) }) }
        var matched: IosBleScannedDevice? = null
        ble.startScan(listOf(ZeehoBleUuids.BLE1_SERVICE, ZeehoBleUuids.OBD_SERVICE)) { dev ->
            if (matched == null) matched = dev
        }
        delay(2_500L)
        ble.stopScan()
        val target = matched ?: run {
            mutable.update { it.copy(gauge = buildJsonObject { put("state", "disconnected"); put("connected", false); put("reason", "no_devices") }) }
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        val chars = ble.connect(
            peripheral = target.peripheral,
            onNotify = { _, bytes ->
                if (bytes.isNotEmpty()) {
                    mutable.update { snap ->
                        val cur = snap.gauge.toMutableMap()
                        cur["state"] = JsonPrimitive("connected")
                        cur["connected"] = JsonPrimitive(true)
                        cur["busy"] = JsonPrimitive(false)
                        cur["lastPacketBytes"] = JsonPrimitive(bytes.size)
                        snap.copy(gauge = JsonObject(cur))
                    }
                }
            },
            onDisconnect = {
                mutable.update { it.copy(gauge = buildJsonObject { put("state", "disconnected"); put("connected", false) }) }
            },
        )
        if (chars == null) {
            mutable.update { it.copy(gauge = buildJsonObject { put("state", "disconnected"); put("connected", false); put("reason", "connect_failed") }) }
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        ble.enableNotify(ZeehoBleUuids.NOTIFY_CHAR)
        ble.enableNotify(ZeehoBleUuids.OBD_NOTIFY_CHAR)
        if (mutable.value.gpsMode != "off") startGpsUpdates()
        mutable.update {
            it.copy(gauge = buildJsonObject {
                put("state", "connected"); put("connected", true); put("busy", false); put("deviceName", target.name)
            })
        }
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleControllerConnect(): DeviceHostResult {
        if (!ble.isAuthorized()) {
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
        val payload = byteArrayOf(0xAA.toByte(), 0x55, voltageIdx.toByte(), currentIdx.toByte())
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
        if (!ble.isAuthorized()) return DeviceHostResult("PERMISSION_REQUIRED", false)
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
        if (!ble.isAuthorized()) return DeviceHostResult("PERMISSION_REQUIRED", false)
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
        val bytes = pickedPackageBytes
        val size = file?.bytes ?: bytes?.size?.toLong() ?: return DeviceHostResult("DEVICE_PACKAGE_INVALID", false)
        val host = selectedMeterHost ?: return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        val header = (if (phoneOta) "START PHONE_OTA " else "START OTA ") + size
        val run = IosAppPlatform().randomId()
        fun trace(detail: String, failed: Boolean = false) =
            IosAppLog.event("meter-pack-push", "仪表固件推送", "run=$run $detail", failed)
        appendMeterLog("[OTA] connect phone=$phoneOta bytes=$size port=$selectedMeterPort")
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
        val reply = try {
            if (file != null) IosMeterNetworkClient.sendFirmware(host, selectedMeterPort, header, file, progress)
            else IosMeterNetworkClient.sendBinary(host, selectedMeterPort, header, checkNotNull(bytes), onProgress = progress)
        } catch (failure: Throwable) {
            trace("interrupted", true)
            throw failure
        } finally { updateMeterState(busy = false, phase = "") }
        if (!reply.ok) {
            trace("transfer-failed", true)
            appendMeterLog("[iOS LAN/P2P] Transfer failed: " + reply.error)
            updateMeterState(busy = false, error = "DEVICE_NOT_CONNECTED")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        trace("transferred replyReceived=${reply.text.isNotBlank()}")
        appendMeterLog("[OTA] transfer complete, replyReceived=${reply.text.isNotBlank()}")
        updateMeterState(busy = false, progress = 100, result = "transferred", error = "")
        return DeviceHostResult("DEVICE_SAVED", true)
    }

    private suspend fun handleMeterDisplayCmd(cmd: String): DeviceHostResult {
        val host = selectedMeterHost ?: "192.168.0.1"
        val reply = IosMeterNetworkClient.exchangeText(host, selectedMeterPort, cmd)
        if (!reply.ok) {
            appendMeterLog("[iOS LAN/P2P] Command failed: " + reply.error)
            updateMeterState(error = "DEVICE_NOT_CONNECTED")
            return DeviceHostResult("DEVICE_NOT_CONNECTED", false)
        }
        appendMeterLog("[iOS LAN/P2P] Command OK: " + reply.text.ifBlank { "OK" })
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

    private suspend fun pickBinaryFile(types: List<platform.UniformTypeIdentifiers.UTType>): Pair<String, ByteArray>? =
        withContext(Dispatchers.Main.immediate) {
            val vc = presenter() ?: return@withContext null
            val url = suspendCancellableCoroutine<NSURL?> { cont ->
                val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true).apply {
                    allowsMultipleSelection = false
                }
                val del = BinaryPickerDelegate { pickedUrl ->
                    pickerSession = null
                    if (cont.isActive) cont.resume(pickedUrl)
                }
                pickerSession = del
                picker.delegate = del
                cont.invokeOnCancellation { pickerSession = null }
                vc.presentViewController(picker, animated = true, completion = null)
            } ?: return@withContext null
            val data = NSData.dataWithContentsOfURL(url) ?: return@withContext null
            val name = url.lastPathComponent ?: "file.bin"
            val len = data.length.toInt()
            val bytes = ByteArray(len)
            if (len > 0) bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), data.bytes, data.length) }
            name to bytes
        }

    override fun close() {
        closed = true
        firmwareFile?.discard(); firmwareFile = null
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
}