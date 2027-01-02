@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private var peripheralDelegate: PeripheralDelegate? = null
    private var central: CBCentralManager? = null
    private var connectedPeripheral: CBPeripheral? = null
    private val discoveredPeripherals = LinkedHashMap<String, IosBleScannedDevice>()
    private val characteristics = LinkedHashMap<String, IosBleCharacteristicInfo>()

    private var onScanDevice: ((IosBleScannedDevice) -> Unit)? = null
    private var onScanInterrupted: (() -> Unit)? = null
    private var onNotifyData: ((String, ByteArray) -> Unit)? = null
    private var onDisconnected: ((String?) -> Unit)? = null
    private var pendingPowerOn: CompletableDeferred<Boolean>? = null
    private var pendingConnect: CancellableContinuation<Boolean>? = null
    private var pendingDiscover: CancellableContinuation<List<IosBleCharacteristicInfo>>? = null
    private var pendingWrite: CancellableContinuation<Boolean>? = null
    private var pendingNotify: CancellableContinuation<Boolean>? = null
    private var pendingServicesCount = 0
    private var pendingConnectPeripheral: CBPeripheral? = null
    private var pendingDiscoverPeripheral: CBPeripheral? = null
    private var pendingWriteCharacteristic: CBCharacteristic? = null
    private var pendingNotifyCharacteristic: CBCharacteristic? = null
    private var notifyTarget: CBCharacteristic? = null
    private val writeMutex = Mutex()
    private var generation = 0L
    // Central callbacks carry no attempt ID. Drain cancellation before reusing the same UUID.
    private val disconnecting = mutableMapOf<String, CompletableDeferred<Unit>>()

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
        if (explicit) ensureCentral()
    }

    suspend fun awaitAuthorization(timeoutMs: Long = 60_000L): Boolean {
        if (isAuthorized()) return true
        val mgr = ensureCentral()
        if (mgr.state == CBManagerStateUnsupported || mgr.state == CBManagerStateUnauthorized) return false
        return withTimeoutOrNull(timeoutMs) {
            while (!isAuthorized() && mgr.state != CBManagerStateUnsupported && mgr.state != CBManagerStateUnauthorized) {
                delay(100L)
            }
            isAuthorized()
        } ?: isAuthorized()
    }

    fun isPoweredOn(): Boolean = central?.state == CBManagerStatePoweredOn

    suspend fun waitForPoweredOn(timeoutMs: Long = 3_500L): Boolean {
        val mgr = ensureCentral()
        if (mgr.state == CBManagerStatePoweredOn) return true
        if (mgr.state == CBManagerStateUnsupported || mgr.state == CBManagerStateUnauthorized) return false
        val power = pendingPowerOn ?: CompletableDeferred<Boolean>().also { pendingPowerOn = it }
        return withTimeoutOrNull(timeoutMs) { power.await() } ?: (mgr.state == CBManagerStatePoweredOn)
    }

    fun startScan(
        serviceUuids: List<String> = emptyList(),
        onInterrupted: () -> Unit = {},
        onDevice: (IosBleScannedDevice) -> Unit,
    ): Boolean {
        val mgr = ensureCentral()
        if (mgr.state != CBManagerStatePoweredOn) return false
        stopScan()
        discoveredPeripherals.clear()
        onScanDevice = onDevice
        onScanInterrupted = onInterrupted
        val uuids = serviceUuids.takeIf { it.isNotEmpty() }?.map { CBUUID.UUIDWithString(it) }
        mgr.scanForPeripheralsWithServices(
            serviceUUIDs = uuids,
            options = mapOf(CBCentralManagerScanOptionAllowDuplicatesKey to false),
        )
        return true
    }

    fun stopScan() {
        if (onScanDevice != null && isPoweredOn()) central?.stopScan()
        onScanDevice = null
        onScanInterrupted = null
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
        serviceUuids: Set<String>? = null,
        onNotify: (String, ByteArray) -> Unit = { _, _ -> },
        onDisconnect: (String?) -> Unit = {},
    ): List<IosBleCharacteristicInfo>? {
        val mgr = ensureCentral()
        if (mgr.state != CBManagerStatePoweredOn) return null
        currentCoroutineContext().ensureActive()
        stopScan()
        disconnect()
        val attempt = generation
        var ready = false
        try {
            val draining = disconnecting[peripheral.identifier.UUIDString]
            if (draining != null && withTimeoutOrNull(timeoutMs) { draining.await() } == null) return null
            if (attempt != generation || !isPoweredOn()) return null
            onNotifyData = onNotify
            onDisconnected = onDisconnect
            val connected = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    if (!cont.isActive) return@suspendCancellableCoroutine
                    pendingConnect = cont
                    pendingConnectPeripheral = peripheral
                    mgr.connectPeripheral(peripheral, options = null)
                }
            }
            if (attempt != generation || connected != true) return null
            val active = connectedPeripheral ?: return null
            peripheralDelegate = PeripheralDelegate(attempt, serviceUuids)
            active.delegate = peripheralDelegate
            val found = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<List<IosBleCharacteristicInfo>> { cont ->
                    if (!cont.isActive) return@suspendCancellableCoroutine
                    pendingDiscover = cont
                    pendingDiscoverPeripheral = active
                    active.discoverServices(serviceUuids?.map { CBUUID.UUIDWithString(it) })
                }
            }
            if (attempt != generation || found.isNullOrEmpty()) return null
            ready = true
            return found
        } finally {
            if (!ready && attempt == generation) disconnect()
        }
    }

    private fun matchUuid(actual: String, expected: String): Boolean {
        return ExternalBmsIdentity.normalizeUuid(actual) == ExternalBmsIdentity.normalizeUuid(expected)
    }

    // Kotlin/Native wrappers need not be identical across CoreBluetooth callbacks.
    private fun CBPeripheral.matches(expected: CBPeripheral?): Boolean =
        identifier.UUIDString == expected?.identifier?.UUIDString

    private fun CBCharacteristic.matches(expected: CBCharacteristic?): Boolean {
        val expectedService = expected?.service?.UUID?.UUIDString ?: return false
        val actualService = service?.UUID?.UUIDString ?: return false
        return matchUuid(actualService, expectedService) && matchUuid(UUID.UUIDString, expected.UUID.UUIDString)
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
        if (!target.notifiable || pendingNotifyCharacteristic != null) return false
        notifyTarget = target.characteristic
        if (target.characteristic.isNotifying) return true
        pendingNotifyCharacteristic = target.characteristic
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
        if (!target.notifiable || pendingNotifyCharacteristic != null) return false
        currentCoroutineContext().ensureActive()
        val attempt = generation
        notifyTarget = target.characteristic
        if (target.characteristic.isNotifying) return true
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                if (!cont.isActive) return@suspendCancellableCoroutine
                pendingNotify = cont
                pendingNotifyCharacteristic = target.characteristic
                peripheral.setNotifyValue(true, forCharacteristic = target.characteristic)
            }
        } ?: (attempt == generation && target.characteristic.isNotifying)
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
        val attempt = generation
        if (!target.writable) return false
        val useWithResponse = when {
            withResponse && target.supportsWriteWithResponse -> true
            !withResponse && target.supportsWriteWithoutResponse -> false
            else -> target.supportsWriteWithResponse
        }
        val writeType = if (useWithResponse) CBCharacteristicWriteWithResponse else CBCharacteristicWriteWithoutResponse
        // Ordinary vehicle/BMS writes stay at 20 bytes. B555 sound writes explicitly opt
        // into larger acknowledged packets, bounded by the negotiated CoreBluetooth limit.
        val chunkLimit = if (maxChunkBytes != null && maxChunkBytes > 20 && useWithResponse) {
            minOf(maxChunkBytes, maxWriteLength(withResponse = true))
        } else (maxChunkBytes ?: 20).coerceIn(1, 20)
        return writeMutex.withLock {
            // A timeout cancels the waiter, not the ATT operation. Keep its slot until the
            // callback or disconnect, so a late response cannot acknowledge a later write.
            if (useWithResponse && pendingWrite != null) return false
            var offset = 0
            do {
                currentCoroutineContext().ensureActive()
                if (attempt != generation) return false
                val end = (offset + chunkLimit).coerceAtMost(payload.size)
                val chunk = if (offset == 0 && end == payload.size) payload else payload.copyOfRange(offset, end)
                val nsData = chunk.toNSData()
                if (useWithResponse) {
                    val ok = withTimeoutOrNull(timeoutMs) {
                        suspendCancellableCoroutine<Boolean> { cont ->
                            if (!cont.isActive) return@suspendCancellableCoroutine
                            pendingWrite = cont
                            pendingWriteCharacteristic = target.characteristic
                            peripheral.writeValue(nsData, forCharacteristic = target.characteristic, type = writeType)
                        }
                    }
                    if (ok != true || attempt != generation) return false
                } else {
                    if (!peripheral.canSendWriteWithoutResponse) {
                        withTimeoutOrNull(timeoutMs) {
                            while (attempt == generation && !peripheral.canSendWriteWithoutResponse) delay(10L)
                        } ?: return false
                        if (attempt != generation) return false
                    }
                    peripheral.writeValue(nsData, forCharacteristic = target.characteristic, type = writeType)
                }
                if (payload.isEmpty()) break
                offset = end
                delay(if (useWithResponse) 20L else 60L)
            } while (offset < payload.size)
            attempt == generation
        }
    }

    fun maxWriteLength(withResponse: Boolean = false): Int {
        val peripheral = connectedPeripheral ?: return 20
        val type = if (withResponse) CBCharacteristicWriteWithResponse else CBCharacteristicWriteWithoutResponse
        return peripheral.maximumWriteValueLengthForType(type).toInt().coerceAtLeast(20)
    }

    fun disconnect() = finishConnection(cancelPeripheral = true)

    private fun finishConnection(cancelPeripheral: Boolean, reason: String? = null) {
        generation++
        val peripheral = connectedPeripheral ?: pendingConnectPeripheral
        val disconnected = onDisconnected
        val connect = pendingConnect
        val discover = pendingDiscover
        val write = pendingWrite
        val notify = pendingNotify
        peripheral?.delegate = null
        peripheralDelegate = null
        connectedPeripheral = null
        characteristics.clear()
        notifyTarget = null
        onNotifyData = null
        onDisconnected = null
        pendingConnect = null
        pendingConnectPeripheral = null
        pendingDiscover = null
        pendingDiscoverPeripheral = null
        pendingServicesCount = 0
        pendingWrite = null
        pendingWriteCharacteristic = null
        pendingNotify = null
        pendingNotifyCharacteristic = null
        if (cancelPeripheral && peripheral != null && isPoweredOn()) {
            disconnecting[peripheral.identifier.UUIDString] = CompletableDeferred()
            central?.cancelPeripheralConnection(peripheral)
        }
        // Main.immediate can re-enter the host as soon as a waiter resumes.
        if (!cancelPeripheral) disconnected?.invoke(reason)
        if (connect?.isActive == true) connect.resume(false)
        if (discover?.isActive == true) discover.resume(emptyList())
        if (write?.isActive == true) write.resume(false)
        if (notify?.isActive == true) notify.resume(false)
    }

    fun close() {
        stopScan()
        disconnect()
        discoveredPeripherals.clear()
        val power = pendingPowerOn
        pendingPowerOn = null
        power?.complete(false)
        disconnecting.values.toList().forEach { it.complete(Unit) }
        disconnecting.clear()
    }

    private inner class CentralDelegate : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            val state = central.state
            if (state == CBManagerStateUnknown) return
            val power = pendingPowerOn
            pendingPowerOn = null
            if (state != CBManagerStatePoweredOn) {
                val interrupted = onScanInterrupted
                stopScan()
                discoveredPeripherals.clear()
                finishConnection(cancelPeripheral = false)
                interrupted?.invoke()
                disconnecting.values.toList().forEach { it.complete(Unit) }
                disconnecting.clear()
            }
            power?.complete(state == CBManagerStatePoweredOn)
        }

        override fun centralManager(
            central: CBCentralManager,
            didDiscoverPeripheral: CBPeripheral,
            advertisementData: Map<Any?, *>,
            RSSI: NSNumber,
        ) {
            if (onScanDevice == null) return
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
            if (!didConnectPeripheral.matches(pendingConnectPeripheral)) return
            val cont = pendingConnect ?: return
            pendingConnect = null
            pendingConnectPeripheral = null
            connectedPeripheral = didConnectPeripheral
            if (cont.isActive) cont.resume(true)
        }

        @ObjCSignatureOverride
        override fun centralManager(
            central: CBCentralManager,
            didFailToConnectPeripheral: CBPeripheral,
            error: NSError?,
        ) {
            disconnecting.remove(didFailToConnectPeripheral.identifier.UUIDString)?.let { it.complete(Unit); return }
            if (!didFailToConnectPeripheral.matches(pendingConnectPeripheral)) return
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
            disconnecting.remove(didDisconnectPeripheral.identifier.UUIDString)?.let { it.complete(Unit); return }
            if (!didDisconnectPeripheral.matches(connectedPeripheral ?: pendingConnectPeripheral)) return
            finishConnection(cancelPeripheral = false, reason = error?.localizedDescription)
        }
    }

    private inner class PeripheralDelegate(
        private val attempt: Long,
        private val serviceUuids: Set<String>?,
    ) : NSObject(), CBPeripheralDelegateProtocol {
        override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
            if (attempt != generation || !peripheral.matches(pendingDiscoverPeripheral)) return
            val services = peripheral.services.orEmpty().filterIsInstance<CBService>().filter { service ->
                serviceUuids == null || serviceUuids.any { matchUuid(service.UUID.UUIDString, it) }
            }
            if (services.isEmpty() || didDiscoverServices != null) {
                val cont = pendingDiscover ?: return
                pendingDiscover = null
                pendingDiscoverPeripheral = null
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
            if (attempt != generation || !peripheral.matches(pendingDiscoverPeripheral)) return
            if (error != null && serviceUuids == null) {
                characteristics.clear()
                pendingServicesCount = 0
                val cont = pendingDiscover ?: return
                pendingDiscover = null
                pendingDiscoverPeripheral = null
                if (cont.isActive) cont.resume(emptyList())
                return
            }
            val svcUuid = didDiscoverCharacteristicsForService.UUID.UUIDString
            // Only scoped discovery may keep a successful alternative when another service fails.
            val chars = didDiscoverCharacteristicsForService.takeIf { error == null }
                ?.characteristics.orEmpty().filterIsInstance<CBCharacteristic>()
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
            if (pendingServicesCount == 0) {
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
            if (attempt != generation || !peripheral.matches(connectedPeripheral) || error != null) return
            if (!didUpdateValueForCharacteristic.matches(notifyTarget)) return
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
            if (attempt != generation || !peripheral.matches(connectedPeripheral)) return
            if (!didUpdateNotificationStateForCharacteristic.matches(pendingNotifyCharacteristic)) return
            val enabled = error == null && didUpdateNotificationStateForCharacteristic.isNotifying
            val cont = pendingNotify
            pendingNotify = null
            pendingNotifyCharacteristic = null
            if (cont?.isActive == true) cont.resume(enabled)
        }

        @ObjCSignatureOverride
        override fun peripheral(
            peripheral: CBPeripheral,
            didWriteValueForCharacteristic: CBCharacteristic,
            error: NSError?,
        ) {
            if (attempt != generation || !peripheral.matches(connectedPeripheral)) return
            if (!didWriteValueForCharacteristic.matches(pendingWriteCharacteristic)) return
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
