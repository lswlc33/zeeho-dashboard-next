@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.*
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSUUID
import platform.Foundation.dataWithBytes
import platform.darwin.NSObject
import platform.darwin.dispatch_get_main_queue
import platform.posix.memcpy
import kotlin.coroutines.resume

internal object ZeehoBleUuids {
    const val BLE1_SERVICE = "0000B354-D6D8-C7EC-BDF0-EAB1BFC6BCBC"
    const val BLE2_SOUND_SERVICE = "0000B555-D6D8-C7EC-BDF0-EAB1BFC6BCBC"
    const val WRITE_CHAR = "0000B356-D6D8-C7EC-BDF0-EAB1BFC6BCBC"
    const val NOTIFY_CHAR = "0000B357-D6D8-C7EC-BDF0-EAB1BFC6BCBC"
    const val HID_SERVICE = "1812"
    const val OBD_SERVICE = "FFE0"
    const val OBD_WRITE_CHAR = "FFE1"
    const val OBD_NOTIFY_CHAR = "FFE2"
}

internal data class IosBleScannedDevice(
    val id: String,
    val name: String,
    val rssi: Int,
    val serviceUuids: List<String>,
    val peripheral: CBPeripheral,
    val manufacturerData: ByteArray = ByteArray(0),
)

internal data class IosBleCharacteristicInfo(
    val uuid: String,
    val serviceUuid: String,
    val writable: Boolean,
    val notifiable: Boolean,
    val characteristic: CBCharacteristic,
    val supportsWriteWithResponse: Boolean = writable,
    val supportsWriteWithoutResponse: Boolean = false,
)

/**
 * Shared CoreBluetooth central transport for iOS device pages (gauge, controller, external BMS,
 * inductive key, and BLE2 sound transfer). Starts scanning/connecting only on explicit user action.
 */
internal class IosBleTransport {
    private val delegate = CentralDelegate()
    private val peripheralDelegate = PeripheralDelegate()
    private var central: CBCentralManager? = null
    private var connectedPeripheral: CBPeripheral? = null
    private val discoveredPeripherals = LinkedHashMap<String, IosBleScannedDevice>()
    private val characteristics = LinkedHashMap<String, IosBleCharacteristicInfo>()

    private var onScanDevice: ((IosBleScannedDevice) -> Unit)? = null
    private var onNotifyData: ((String, ByteArray) -> Unit)? = null
    private var onDisconnected: ((String?) -> Unit)? = null
    private var pendingPowerOn: CancellableContinuation<Boolean>? = null
    private var pendingConnect: CancellableContinuation<Boolean>? = null
    private var pendingDiscover: CancellableContinuation<List<IosBleCharacteristicInfo>>? = null
    private var pendingWrite: CancellableContinuation<Boolean>? = null
    private var pendingNotify: CancellableContinuation<Boolean>? = null
    private var pendingServicesCount = 0
    private var pendingConnectPeripheral: CBPeripheral? = null
    private var pendingDiscoverPeripheral: CBPeripheral? = null
    private var pendingWriteCharacteristic: CBCharacteristic? = null
    private var pendingNotifyCharacteristic: CBCharacteristic? = null
    private var discoverGeneration = 0

    fun ensureCentral(): CBCentralManager {
        return central ?: CBCentralManager(delegate = delegate, queue = dispatch_get_main_queue()).also {
            central = it
        }
    }

    fun isAuthorized(): Boolean {
        // NotDetermined is not past authorization; only an explicitly allowed manager may auto-connect.
        return CBCentralManager.authorization == CBManagerAuthorizationAllowedAlways
    }

    fun authorizationStatus(): CBManagerAuthorization = CBCentralManager.authorization

    /**
     * Creating the central is what asks iOS for Bluetooth permission. Only an explicit user
     * action may do that; automatic page-entry reconnect attempts stay silent.
     */
    fun requestAuthorizationIfNeeded(explicit: Boolean) {
        if (explicit && CBCentralManager.authorization == CBManagerAuthorizationNotDetermined) {
            ensureCentral()
        }
    }

    fun isPoweredOn(): Boolean = central?.state == CBManagerStatePoweredOn

    suspend fun waitForPoweredOn(timeoutMs: Long = 3_500L): Boolean {
        val mgr = ensureCentral()
        if (mgr.state == CBManagerStatePoweredOn) return true
        if (mgr.state == CBManagerStateUnsupported || mgr.state == CBManagerStateUnauthorized) return false
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                pendingPowerOn = cont
                cont.invokeOnCancellation { pendingPowerOn = null }
            }
        } ?: (mgr.state == CBManagerStatePoweredOn)
    }

    fun startScan(
        serviceUuids: List<String> = emptyList(),
        onDevice: (IosBleScannedDevice) -> Unit,
    ): Boolean {
        val mgr = ensureCentral()
        if (mgr.state != CBManagerStatePoweredOn) return false
        discoveredPeripherals.clear()
        onScanDevice = onDevice
        val uuids = serviceUuids.takeIf { it.isNotEmpty() }?.map { CBUUID.UUIDWithString(it) }
        mgr.scanForPeripheralsWithServices(
            serviceUUIDs = uuids,
            options = mapOf(CBCentralManagerScanOptionAllowDuplicatesKey to false),
        )
        return true
    }

    fun stopScan() {
        central?.stopScan()
        onScanDevice = null
    }

    fun scannedDevices(): List<IosBleScannedDevice> = discoveredPeripherals.values.toList()

    fun findPeripheral(id: String): CBPeripheral? = discoveredPeripherals[id]?.peripheral

    fun retrieveConnectedPeripherals(serviceUuids: List<String>): List<CBPeripheral> {
        val mgr = ensureCentral()
        if (mgr.state != CBManagerStatePoweredOn || serviceUuids.isEmpty()) return emptyList()
        val uuids = serviceUuids.map { CBUUID.UUIDWithString(it) }
        return mgr.retrieveConnectedPeripheralsWithServices(uuids).mapNotNull { it as? CBPeripheral }
    }

    fun retrievePeripheral(id: String): CBPeripheral? {
        val mgr = ensureCentral()
        if (mgr.state != CBManagerStatePoweredOn || id.isBlank()) return null
        val nsuuid = runCatching { NSUUID(uUIDString = id) }.getOrNull() ?: return null
        return mgr.retrievePeripheralsWithIdentifiers(listOf(nsuuid)).firstOrNull() as? CBPeripheral
    }

    suspend fun connect(
        peripheral: CBPeripheral,
        timeoutMs: Long = 10_000L,
        onNotify: (String, ByteArray) -> Unit = { _, _ -> },
        onDisconnect: (String?) -> Unit = {},
    ): List<IosBleCharacteristicInfo>? {
        val mgr = ensureCentral()
        if (mgr.state != CBManagerStatePoweredOn) return null
        disconnect()
        onNotifyData = onNotify
        onDisconnected = onDisconnect
        val connected = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                pendingConnect = cont
                pendingConnectPeripheral = peripheral
                cont.invokeOnCancellation {
                    if (pendingConnect === cont) { pendingConnect = null; pendingConnectPeripheral = null }
                }
                mgr.connectPeripheral(peripheral, options = null)
            }
        } ?: false
        if (!connected) {
            mgr.cancelPeripheralConnection(peripheral)
            return null
        }
        connectedPeripheral = peripheral
        peripheral.delegate = peripheralDelegate
        characteristics.clear()
        discoverGeneration++
        pendingServicesCount = 0
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                pendingDiscover = cont
                pendingDiscoverPeripheral = peripheral
                cont.invokeOnCancellation {
                    if (pendingDiscover === cont) {
                        pendingDiscover = null
                        pendingDiscoverPeripheral = null
                        discoverGeneration++
                    }
                }
                peripheral.discoverServices(null)
            }
        }
    }

    private fun matchUuid(actual: String, expected: String): Boolean {
        val a = ExternalBmsIdentity.normalizeUuid(actual)
        val e = ExternalBmsIdentity.normalizeUuid(expected)
        return a == e || actual.equals(expected, ignoreCase = true) || actual.endsWith(expected, ignoreCase = true)
    }

    private fun findCharacteristic(characteristicUuid: String, serviceUuid: String? = null): IosBleCharacteristicInfo? {
        return characteristics.values.firstOrNull { info ->
            val svcOk = serviceUuid.isNullOrBlank() || matchUuid(info.serviceUuid, serviceUuid)
            svcOk && matchUuid(info.uuid, characteristicUuid)
        }
    }

    fun enableNotify(characteristicUuid: String, serviceUuid: String? = null): Boolean {
        val peripheral = connectedPeripheral ?: return false
        val target = findCharacteristic(characteristicUuid, serviceUuid) ?: return false
        peripheral.setNotifyValue(true, forCharacteristic = target.characteristic)
        return true
    }

    suspend fun enableNotifyAndWait(
        characteristicUuid: String,
        timeoutMs: Long = 3_000L,
        serviceUuid: String? = null,
    ): Boolean {
        val peripheral = connectedPeripheral ?: return false
        val target = findCharacteristic(characteristicUuid, serviceUuid) ?: return false
        if (target.characteristic.isNotifying) return true
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                pendingNotify = cont
                pendingNotifyCharacteristic = target.characteristic
                cont.invokeOnCancellation {
                    if (pendingNotify === cont) { pendingNotify = null; pendingNotifyCharacteristic = null }
                }
                peripheral.setNotifyValue(true, forCharacteristic = target.characteristic)
            }
        } ?: target.characteristic.isNotifying
    }

    suspend fun write(
        characteristicUuid: String,
        payload: ByteArray,
        withResponse: Boolean = true,
        timeoutMs: Long = 5_000L,
        serviceUuid: String? = null,
        maxChunkBytes: Int? = null,
    ): Boolean {
        val peripheral = connectedPeripheral ?: return false
        val target = findCharacteristic(characteristicUuid, serviceUuid) ?: return false
        val useWithResponse = when {
            withResponse && target.supportsWriteWithResponse -> true
            !withResponse && target.supportsWriteWithoutResponse -> false
            else -> target.supportsWriteWithResponse
        }
        val writeType = if (useWithResponse) CBCharacteristicWriteWithResponse else CBCharacteristicWriteWithoutResponse
        // CoreBluetooth returns 512 for WriteWithResponse (ATT Long Write), which many vehicle & BMS
        // chips reject. WriteWithoutResponse returns the actual ATT_MTU - 3 single-packet payload limit.
        val attPayloadLimit = peripheral.maximumWriteValueLengthForType(CBCharacteristicWriteWithoutResponse).toInt().coerceAtLeast(20)
        val chunkLimit = (maxChunkBytes?.coerceAtLeast(1) ?: attPayloadLimit).coerceAtMost(attPayloadLimit)
        var offset = 0
        while (offset < payload.size || (payload.isEmpty() && offset == 0)) {
            val end = (offset + chunkLimit).coerceAtMost(payload.size)
            val chunk = if (offset == 0 && end == payload.size) payload else payload.copyOfRange(offset, end)
            val nsData = chunk.toNSData()
            if (!useWithResponse) {
                peripheral.writeValue(nsData, forCharacteristic = target.characteristic, type = writeType)
            } else {
                val ok = withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine { cont ->
                        pendingWrite = cont
                        pendingWriteCharacteristic = target.characteristic
                        cont.invokeOnCancellation {
                            if (pendingWrite === cont) { pendingWrite = null; pendingWriteCharacteristic = null }
                        }
                        peripheral.writeValue(nsData, forCharacteristic = target.characteristic, type = writeType)
                    }
                } ?: false
                if (!ok) return false
            }
            if (payload.isEmpty()) break
            offset = end
        }
        return true
    }

    fun maxWriteLength(withResponse: Boolean = false): Int {
        val peripheral = connectedPeripheral ?: return 20
        val type = if (withResponse) CBCharacteristicWriteWithResponse else CBCharacteristicWriteWithoutResponse
        return peripheral.maximumWriteValueLengthForType(type).toInt().coerceAtLeast(20)
    }

    fun disconnect() {
        val mgr = central
        val p = connectedPeripheral
        connectedPeripheral = null
        characteristics.clear()
        onNotifyData = null
        onDisconnected = null
        pendingWrite?.let { if (it.isActive) it.resume(false) }; pendingWrite = null; pendingWriteCharacteristic = null
        pendingNotify?.let { if (it.isActive) it.resume(false) }; pendingNotify = null; pendingNotifyCharacteristic = null
        if (mgr != null && p != null) {
            mgr.cancelPeripheralConnection(p)
        }
    }

    fun close() {
        stopScan()
        disconnect()
        pendingPowerOn?.let { if (it.isActive) it.resume(false) }; pendingPowerOn = null
        pendingConnect?.let { if (it.isActive) it.resume(false) }; pendingConnect = null
        pendingDiscover?.let { if (it.isActive) it.resume(emptyList()) }; pendingDiscover = null
        pendingConnectPeripheral = null
        pendingDiscoverPeripheral = null
        discoverGeneration++
    }

    private inner class CentralDelegate : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            val state = central.state
            if (state == CBManagerStatePoweredOn) {
                pendingPowerOn?.let { if (it.isActive) it.resume(true) }; pendingPowerOn = null
            } else if (state == CBManagerStateUnsupported || state == CBManagerStateUnauthorized || state == CBManagerStatePoweredOff) {
                pendingPowerOn?.let { if (it.isActive) it.resume(false) }; pendingPowerOn = null
            }
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            val id = didDiscoverPeripheral.identifier.UUIDString
            val advName = (advertisementData[CBAdvertisementDataLocalNameKey] as? String).orEmpty().trim()
            val name = advName.ifBlank { didDiscoverPeripheral.name.orEmpty().trim() }.ifBlank { id.take(8) }
            val services = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? List<*>)
                ?.mapNotNull { (it as? CBUUID)?.UUIDString }
                .orEmpty()
            val mfgData = (advertisementData[CBAdvertisementDataManufacturerDataKey] as? NSData)?.toByteArray() ?: ByteArray(0)
            val device = IosBleScannedDevice(
                id = id,
                name = name,
                rssi = RSSI.intValue,
                serviceUuids = services,
                peripheral = didDiscoverPeripheral,
                manufacturerData = mfgData,
            )
            discoveredPeripherals[id] = device
            onScanDevice?.invoke(device)
        }

        override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) {
            if (pendingConnectPeripheral?.identifier?.UUIDString != didConnectPeripheral.identifier.UUIDString) return
            val cont = pendingConnect ?: return
            pendingConnect = null
            pendingConnectPeripheral = null
            if (cont.isActive) cont.resume(true)
        }

        @ObjCSignatureOverride
        override fun centralManager(
            central: CBCentralManager,
            didFailToConnectPeripheral: CBPeripheral,
            error: NSError?,
        ) {
            if (pendingConnectPeripheral?.identifier?.UUIDString != didFailToConnectPeripheral.identifier.UUIDString) return
            val cont = pendingConnect ?: return
            pendingConnect = null
            pendingConnectPeripheral = null
            if (cont.isActive) cont.resume(false)
        }

        @ObjCSignatureOverride
        override fun centralManager(
            central: CBCentralManager,
            didDisconnectPeripheral: CBPeripheral,
            error: NSError?,
        ) {
            // Ignore stale disconnect callbacks from a previously cancelled peripheral.
            val activeId = connectedPeripheral?.identifier?.UUIDString ?: return
            if (activeId != didDisconnectPeripheral.identifier.UUIDString) return
            connectedPeripheral = null
            pendingWrite?.let { if (it.isActive) it.resume(false) }; pendingWrite = null; pendingWriteCharacteristic = null
            pendingNotify?.let { if (it.isActive) it.resume(false) }; pendingNotify = null; pendingNotifyCharacteristic = null
            onDisconnected?.invoke(error?.localizedDescription)
        }
    }

    private inner class PeripheralDelegate : NSObject(), CBPeripheralDelegateProtocol {
        override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
            if (pendingDiscoverPeripheral?.identifier?.UUIDString != peripheral.identifier.UUIDString) return
            val services = peripheral.services?.mapNotNull { it as? CBService }.orEmpty()
            if (services.isEmpty() || didDiscoverServices != null) {
                val cont = pendingDiscover ?: return
                pendingDiscover = null
                pendingDiscoverPeripheral = null
                discoverGeneration++
                if (cont.isActive) cont.resume(emptyList())
                return
            }
            pendingServicesCount = services.size
            for (service in services) {
                peripheral.discoverCharacteristics(null, forService = service)
            }
        }

        override fun peripheral(
            peripheral: CBPeripheral,
            didDiscoverCharacteristicsForService: CBService,
            error: NSError?,
        ) {
            if (pendingDiscoverPeripheral?.identifier?.UUIDString != peripheral.identifier.UUIDString) return
            val svcUuid = didDiscoverCharacteristicsForService.UUID.UUIDString
            val chars = didDiscoverCharacteristicsForService.characteristics?.mapNotNull { it as? CBCharacteristic }.orEmpty()
            for (ch in chars) {
                val uuid = ch.UUID.UUIDString
                val props = ch.properties
                val withResp = (props and CBCharacteristicPropertyWrite) != 0uL
                val withoutResp = (props and CBCharacteristicPropertyWriteWithoutResponse) != 0uL
                val writable = withResp || withoutResp
                val notifiable = (props and (CBCharacteristicPropertyNotify or CBCharacteristicPropertyIndicate)) != 0uL
                characteristics["$svcUuid/$uuid"] = IosBleCharacteristicInfo(
                    uuid = uuid,
                    serviceUuid = svcUuid,
                    writable = writable,
                    notifiable = notifiable,
                    characteristic = ch,
                    supportsWriteWithResponse = withResp,
                    supportsWriteWithoutResponse = withoutResp,
                )
            }
            pendingServicesCount = (pendingServicesCount - 1).coerceAtLeast(0)
            if (pendingServicesCount == 0 && discoverGeneration > 0) {
                val cont = pendingDiscover ?: return
                pendingDiscover = null
                pendingDiscoverPeripheral = null
                if (cont.isActive) cont.resume(characteristics.values.toList())
            }
        }

        @ObjCSignatureOverride
        override fun peripheral(
            peripheral: CBPeripheral,
            didUpdateValueForCharacteristic: CBCharacteristic,
            error: NSError?,
        ) {
            if (connectedPeripheral?.identifier?.UUIDString != peripheral.identifier.UUIDString) return
            val data = didUpdateValueForCharacteristic.value ?: return
            val bytes = data.toByteArray()
            if (bytes.isNotEmpty()) {
                onNotifyData?.invoke(didUpdateValueForCharacteristic.UUID.UUIDString, bytes)
            }
        }

        @ObjCSignatureOverride
        override fun peripheral(
            peripheral: CBPeripheral,
            didUpdateNotificationStateForCharacteristic: CBCharacteristic,
            error: NSError?,
        ) {
            if (pendingNotifyCharacteristic !== didUpdateNotificationStateForCharacteristic) return
            val cont = pendingNotify ?: return
            pendingNotify = null
            pendingNotifyCharacteristic = null
            if (cont.isActive) cont.resume(error == null && didUpdateNotificationStateForCharacteristic.isNotifying)
        }

        @ObjCSignatureOverride
        override fun peripheral(
            peripheral: CBPeripheral,
            didWriteValueForCharacteristic: CBCharacteristic,
            error: NSError?,
        ) {
            if (pendingWriteCharacteristic !== didWriteValueForCharacteristic) return
            val cont = pendingWrite ?: return
            pendingWrite = null
            pendingWriteCharacteristic = null
            if (cont.isActive) cont.resume(error == null)
        }
    }
}

private fun ByteArray.toNSData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { pinned ->
        NSData.dataWithBytes(pinned.addressOf(0), size.convert())
    }
}

private fun NSData.toByteArray(): ByteArray {
    val len = length.toInt()
    if (len <= 0) return ByteArray(0)
    val result = ByteArray(len)
    result.usePinned { pinned ->
        memcpy(pinned.addressOf(0), bytes, length)
    }
    return result
}
