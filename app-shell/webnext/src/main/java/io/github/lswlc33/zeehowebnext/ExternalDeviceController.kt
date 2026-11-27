package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 仅本机外设会话，不共享车辆钥匙、车控 GATT、云端车况或登录凭据。 */
data class ExternalScanDevice(
    val id: String, val name: String, val rssi: Int,
    val serviceUuids: List<String> = emptyList(), val manufacturerIds: List<Int> = emptyList(),
    val family: ExternalFamily = ExternalFamily.UNKNOWN, val seenAtMs: Long = 0,
)
data class ExternalRememberedDevice(val id: String, val name: String, val family: ExternalFamily)
enum class ExternalConnectionState { DISCONNECTED, CONNECTING, DISCOVERING, SUBSCRIBING, WAITING_DATA, CONNECTED, RECONNECTING }
enum class ExternalError { PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, SCAN_FAILED, CONNECT_FAILED,
    UNSUPPORTED_GATT, NOTIFY_FAILED, WRITE_FAILED, DATA_TIMEOUT, UNSUPPORTED_FAMILY, INVALID_SECRET, STORAGE_FAILED }
data class ExternalDevicesState(
    val devices: List<ExternalScanDevice> = emptyList(), val remembered: ExternalRememberedDevice? = null,
    val connection: ExternalConnectionState = ExternalConnectionState.DISCONNECTED,
    val activeDevice: ExternalRememberedDevice? = null, val reading: ExternalReading = ExternalReading(),
    val lastDataAtMs: Long = 0, val scanning: Boolean = false, val permissionGranted: Boolean = false,
    val bluetoothEnabled: Boolean = false, val bluetoothSupported: Boolean = true, val locationEnabled: Boolean = true,
    val error: ExternalError? = null, val stale: Boolean = false,
)

/** 所有状态在主线程串行变更；每轮 GATT/扫描都以对象身份隔离迟到回调。 */
@SuppressLint("MissingPermission")
class ExternalDeviceController(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = ExternalDeviceStore(app)
    private val mutableState = MutableStateFlow(ExternalDevicesState(remembered = store.read()))
    val state: StateFlow<ExternalDevicesState> = mutableState.asStateFlow()
    private val manager = app.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager?.adapter
    private var foreground = false
    private var pageVisible = false
    private var closed = false
    private var manuallyDisconnected = false
    private var scanCallback: ScanCallback? = null
    private var scanStartedAt = 0L
    private var nextScanAt = 0L
    private var scanWanted = true
    private var gatt: BluetoothGatt? = null
    private var generation = 0L
    private var connectionJob: Job? = null
    private var reconnectAt = 0L
    private var failures = 0
    private var profileIndex = 0
    private var writeWaiter: CompletableDeferred<Boolean>? = null
    private var servicesWaiter: CompletableDeferred<Boolean>? = null
    private var descriptorWaiter: CompletableDeferred<Boolean>? = null
    private var writeTarget: BluetoothGattCharacteristic? = null
    private var notifyTarget: BluetoothGattCharacteristic? = null
    private var protocol: ExternalDeviceProtocol? = null
    private var lastLiveAt = 0L
    private var waitingSince = 0L
    private val metricTimes = LongArray(6)
    private val records = linkedMapOf<String, ExternalScanDevice>()
    private var secret: String? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { refreshEnvironment() }
    }

    init {
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(LocationManager.MODE_CHANGED_ACTION) }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") app.registerReceiver(receiver, filter)
        refreshEnvironment()
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (!foreground || closed) continue
                refreshEnvironment()
                val now = SystemClock.elapsedRealtime()
                records.entries.removeAll { now - it.value.seenAtMs > 30_000 }
                publishDevices()
                expireMetrics(now)
                val s = state.value
                if (s.connection == ExternalConnectionState.CONNECTED && now - lastLiveAt > 15_000) {
                    fail(ExternalError.DATA_TIMEOUT)
                } else if (s.connection == ExternalConnectionState.WAITING_DATA && now - waitingSince > 15_000) {
                    fail(ExternalError.DATA_TIMEOUT)
                }
                if (gatt == null && !manuallyDisconnected && reconnectAt > 0 && now >= reconnectAt && canConnect()) {
                    state.value.remembered?.let { beginConnection(it, retrying = true) }
                }
                if (scanCallback != null && now - scanStartedAt >= 12_000) stopScanner()
                if (pageVisible && scanWanted && canScan()) {
                    if (scanCallback == null && now >= nextScanAt && !handshaking()) startScanner()
                }
            }
        }
    }

    fun setForeground(value: Boolean) {
        if (closed || foreground == value) return
        foreground = value
        if (!value) {
            stopScanner()
            closeGatt()
            mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED,
                activeDevice = null, reading = ExternalReading(), lastDataAtMs = 0, stale = false)
        } else {
            refreshEnvironment()
            if (!manuallyDisconnected && canConnect()) state.value.remembered?.let { beginConnection(it, retrying = true) }
            if (pageVisible && scanWanted && canScan()) startScanner()
        }
    }

    fun setPageVisible(value: Boolean) {
        pageVisible = value
        if (!value) stopScanner()
        else { scanWanted = true; refreshEnvironment(); if (foreground && canScan() && !handshaking()) startScanner() }
    }

    fun refreshEnvironment() {
        if (closed) return
        val permission = missingPermissions(app).isEmpty()
        val supported = adapter != null && app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val enabled = permission && supported && runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        val location = Build.VERSION.SDK_INT >= 31 || runCatching {
            val lm = app.getSystemService(LocationManager::class.java)
            if (Build.VERSION.SDK_INT >= 28) lm?.isLocationEnabled == true
            else lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true || lm?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        }.getOrDefault(false)
        val before = state.value
        val environmentError = when { !permission -> ExternalError.PERMISSION; !enabled && supported -> ExternalError.BLUETOOTH_OFF; else -> null }
        mutableState.value = before.copy(permissionGranted = permission, bluetoothEnabled = enabled,
            bluetoothSupported = supported, locationEnabled = location,
            error = environmentError ?: before.error?.takeUnless { it in listOf(ExternalError.PERMISSION, ExternalError.BLUETOOTH_OFF, ExternalError.LOCATION_OFF) })
        if (!permission || !enabled || !location) stopScanner()
        if (!permission || !enabled) {
            if (gatt != null) {
                closeGatt()
                mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED,
                    activeDevice = null, reading = ExternalReading(), lastDataAtMs = 0, stale = false)
            }
        }
        if (foreground && !manuallyDisconnected && gatt == null && state.value.remembered != null && canConnect() && reconnectAt == 0L) reconnectAt = SystemClock.elapsedRealtime() + 500
    }

    fun startScan() {
        scanWanted = true
        refreshEnvironment()
        when {
            !state.value.permissionGranted -> setError(ExternalError.PERMISSION)
            !state.value.bluetoothEnabled -> setError(ExternalError.BLUETOOTH_OFF)
            !state.value.locationEnabled -> setError(ExternalError.LOCATION_OFF)
            foreground && !handshaking() -> startScanner()
        }
    }
    fun stopScan() { scanWanted = false; stopScanner() }

    /** 用户在确认框选定家族后调用；先成功保存，才开始首次连接。 */
    fun connect(device: ExternalScanDevice, family: ExternalFamily, secret: String = "") {
        if (!family.supportsConnection || ExternalDeviceIdentity.excludesController(device.name)) { setError(ExternalError.UNSUPPORTED_FAMILY); return }
        val code = secret.trim().replace(" ", "")
        if (family == ExternalFamily.LANBAO && !validSecret(code)) { setError(ExternalError.INVALID_SECRET); return }
        val remembered = ExternalRememberedDevice(device.id, device.name, family)
        if (!BluetoothAdapter.checkBluetoothAddress(device.id)) { setError(ExternalError.CONNECT_FAILED); return }
        try { store.save(remembered, code.takeIf { family == ExternalFamily.LANBAO }) }
        catch (_: Exception) { setError(ExternalError.STORAGE_FAILED); return }
        this.secret = code.takeIf { family == ExternalFamily.LANBAO }
        manuallyDisconnected = false; failures = 0; profileIndex = 0
        mutableState.value = state.value.copy(remembered = remembered, error = null)
        refreshEnvironment()
        if (foreground && canConnect()) beginConnection(remembered, retrying = false)
    }

    fun disconnect() {
        manuallyDisconnected = true; reconnectAt = 0
        closeGatt()
        mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED, activeDevice = null,
            reading = ExternalReading(), lastDataAtMs = 0, stale = false, error = null)
    }
    fun forget() {
        disconnect()
        if (!store.clear()) { setError(ExternalError.STORAGE_FAILED); return }
        secret = null
        mutableState.value = state.value.copy(remembered = null)
    }
    fun retry() {
        manuallyDisconnected = false; failures = 0; profileIndex = 0
        refreshEnvironment()
        if (foreground && canConnect()) state.value.remembered?.let { beginConnection(it, retrying = true) }
    }
    fun close() {
        if (closed) return
        closed = true; stopScanner(); closeGatt(); scope.cancel()
        runCatching { app.unregisterReceiver(receiver) }
    }

    private fun canConnect() = foreground && !closed && state.value.permissionGranted && state.value.bluetoothEnabled
    private fun canScan() = canConnect() && state.value.locationEnabled
    private fun handshaking() = gatt != null && state.value.connection in listOf(ExternalConnectionState.CONNECTING,
        ExternalConnectionState.DISCOVERING, ExternalConnectionState.SUBSCRIBING, ExternalConnectionState.RECONNECTING)
    private fun setError(error: ExternalError) { mutableState.value = state.value.copy(error = error) }

    private fun publishDevices() {
        val remembered = state.value.remembered?.id
        val devices = records.values.sortedWith(compareByDescending<ExternalScanDevice> { it.id == remembered }
            .thenByDescending { it.family.supportsConnection }.thenByDescending { it.rssi }).take(80)
        if (devices != state.value.devices) mutableState.value = state.value.copy(devices = devices)
    }
    private fun startScanner() {
        if (closed || scanCallback != null || !foreground || !pageVisible || !scanWanted || !canScan() || handshaking() || SystemClock.elapsedRealtime() < nextScanAt) return
        val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) { main.post { acceptScan(this, result) } }
            override fun onBatchScanResults(results: MutableList<ScanResult>) { main.post { results.forEach { acceptScan(this, it) } } }
            override fun onScanFailed(errorCode: Int) { main.post {
                if (scanCallback === this) { stopScanner(); nextScanAt = SystemClock.elapsedRealtime() + 30_000; setError(ExternalError.SCAN_FAILED) }
            } }
        }
        scanCallback = callback
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            scanStartedAt = SystemClock.elapsedRealtime()
            mutableState.value = state.value.copy(scanning = true, error = state.value.error?.takeUnless { it == ExternalError.SCAN_FAILED || it == ExternalError.LOCATION_OFF })
        } catch (_: SecurityException) { scanCallback = null; setError(ExternalError.PERMISSION) }
        catch (_: Exception) { scanCallback = null; nextScanAt = SystemClock.elapsedRealtime() + 30_000; setError(ExternalError.SCAN_FAILED) }
    }
    private fun acceptScan(callback: ScanCallback, result: ScanResult) {
        if (scanCallback !== callback || !foreground || !pageVisible || !state.value.permissionGranted) return
        try {
            val record = result.scanRecord
            val name = record?.deviceName?.takeIf { it.isNotBlank() } ?: result.device.name.orEmpty()
            if (ExternalDeviceIdentity.excludesController(name)) return
            val id = result.device.address
            val old = records[id]
            val services = record?.serviceUuids?.map { it.uuid.toString().uppercase() }.orEmpty().ifEmpty { old?.serviceUuids.orEmpty() }
            val manufacturers = record?.manufacturerSpecificData?.let { data -> (0 until data.size()).map { data.keyAt(it) } }.orEmpty().ifEmpty { old?.manufacturerIds.orEmpty() }
            val effectiveName = name.ifBlank { old?.name.orEmpty() }
            records[id] = ExternalScanDevice(id, effectiveName, result.rssi, services, manufacturers,
                ExternalDeviceIdentity.matchName(effectiveName), SystemClock.elapsedRealtime())
            // 持续广播很多时也限制缓存；保留最近见到的设备，不把实时RSSI写磁盘。
            if (records.size > 120) records.entries.minByOrNull { it.value.seenAtMs }?.key?.let(records::remove)
            publishDevices()
        } catch (_: SecurityException) { refreshEnvironment() }
    }
    private fun stopScanner() {
        val callback = scanCallback ?: return
        scanCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        nextScanAt = maxOf(nextScanAt, SystemClock.elapsedRealtime() + 2_000)
        mutableState.value = state.value.copy(scanning = false)
    }

    private fun beginConnection(device: ExternalRememberedDevice, retrying: Boolean) {
        if (!canConnect() || !device.family.supportsConnection) return
        closeGatt(); stopScanner(); reconnectAt = 0
        val token = generation
        val loadedSecret = try { if (device.family == ExternalFamily.LANBAO) secret ?: store.secret(device.id) else null }
            catch (_: Exception) { manuallyDisconnected = true; setError(ExternalError.STORAGE_FAILED); return }
        if (device.family == ExternalFamily.LANBAO && !validSecret(loadedSecret.orEmpty())) {
            manuallyDisconnected = true; setError(ExternalError.INVALID_SECRET); return
        }
        val decoder = ExternalDeviceProtocol.forFamily(device.family, loadedSecret)
        if (decoder == null) { setError(ExternalError.UNSUPPORTED_FAMILY); return }
        protocol = decoder
        lastLiveAt = 0; waitingSince = 0; metricTimes.fill(0)
        mutableState.value = state.value.copy(activeDevice = device, connection = if (retrying) ExternalConnectionState.RECONNECTING else ExternalConnectionState.CONNECTING,
            reading = ExternalReading(), lastDataAtMs = 0, error = null, stale = false)
        try {
            val remote = adapter?.getRemoteDevice(device.id) ?: throw IllegalStateException()
            gatt = remote.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) throw IllegalStateException()
            connectionJob = scope.launch { delay(15_000); if (generation == token && handshaking()) fail(ExternalError.CONNECT_FAILED) }
        } catch (_: SecurityException) { fail(ExternalError.PERMISSION) }
        catch (_: Exception) { fail(ExternalError.CONNECT_FAILED) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) { main.post {
            if (g !== gatt) return@post
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                connectionJob?.cancel()
                val token = generation
                connectionJob = scope.launch { configure(g, token) }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) fail(ExternalError.CONNECT_FAILED)
        } }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { main.post {
            if (g === gatt) servicesWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) { main.post {
            if (g === gatt && descriptor.characteristic === notifyTarget && descriptor.uuid == CCCD) descriptorWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) { main.post {
            if (g === gatt && characteristic === writeTarget) writeWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf(); main.post { acceptNotification(g, characteristic, copy) }
        }
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                val copy = characteristic.value?.copyOf() ?: return
                main.post { acceptNotification(g, characteristic, copy) }
            }
        }
    }

    private suspend fun configure(g: BluetoothGatt, token: Long) {
        try {
            mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCOVERING)
            val discovered = CompletableDeferred<Boolean>(); servicesWaiter = discovered
            if (!g.discoverServices() || !withTimeout(10_000) { discovered.await() }) { fail(ExternalError.UNSUPPORTED_GATT); return }
            if (g !== gatt || token != generation) return
            val family = state.value.activeDevice?.family ?: return
            val candidates = ExternalDeviceIdentity.gattProfiles(family).mapNotNull { profile ->
                val service = g.getService(uuid(profile.serviceUuid)) ?: return@mapNotNull null
                val write = service.getCharacteristic(uuid(profile.writeUuid)) ?: return@mapNotNull null
                val notify = service.getCharacteristic(uuid(profile.notifyUuid)) ?: return@mapNotNull null
                if (write.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) == 0 ||
                    notify.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) == 0) null else write to notify
            }
            if (candidates.isEmpty()) { fail(ExternalError.UNSUPPORTED_GATT); return }
            val (write, notify) = candidates[profileIndex % candidates.size]
            writeTarget = write; notifyTarget = notify
            mutableState.value = state.value.copy(connection = ExternalConnectionState.SUBSCRIBING)
            if (!g.setCharacteristicNotification(notify, true)) { fail(ExternalError.NOTIFY_FAILED); return }
            val descriptor = notify.getDescriptor(CCCD) ?: run { fail(ExternalError.NOTIFY_FAILED); return }
            val bytes = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val subscribed = CompletableDeferred<Boolean>(); descriptorWaiter = subscribed
            val accepted = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(descriptor, bytes) == BluetoothStatusCodes.SUCCESS
                else { @Suppress("DEPRECATION") descriptor.value = bytes; @Suppress("DEPRECATION") g.writeDescriptor(descriptor) }
            if (!accepted || !withTimeout(5_000) { subscribed.await() }) { fail(ExternalError.NOTIFY_FAILED); return }
            if (g !== gatt || token != generation) return
            waitingSince = SystemClock.elapsedRealtime()
            mutableState.value = state.value.copy(connection = ExternalConnectionState.WAITING_DATA)
            val decoder = protocol ?: return
            for (frame in decoder.initialFrames()) { if (!writeFrame(g, token, frame)) return; delay(100) }
            while (currentCoroutineContext().isActive && foreground && g === gatt && token == generation) {
                for (frame in decoder.nextPollFrames()) { if (!writeFrame(g, token, frame)) return; delay(100) }
                delay(1_000)
            }
        } catch (_: TimeoutCancellationException) {
            if (g === gatt) fail(if (state.value.connection == ExternalConnectionState.SUBSCRIBING) ExternalError.NOTIFY_FAILED else ExternalError.CONNECT_FAILED)
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: SecurityException) { if (g === gatt) fail(ExternalError.PERMISSION) }
        catch (_: Exception) { if (g === gatt) fail(ExternalError.CONNECT_FAILED) }
    }

    private suspend fun writeFrame(g: BluetoothGatt, token: Long, frame: ByteArray): Boolean {
        val target = writeTarget ?: return false
        // 固定 ATT 20B 分片，无并发MTU操作；每片等回执，避免厂商栈GATT_BUSY和请求交织。
        val type = if (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        for (piece in frame.asList().chunked(20).map { it.toByteArray() }) {
            if (token != generation || g !== gatt || !canConnect()) return false
            val deferred = CompletableDeferred<Boolean>(); writeWaiter = deferred
            val accepted = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(target, piece, type) == BluetoothStatusCodes.SUCCESS
                else { @Suppress("DEPRECATION") target.writeType = type; @Suppress("DEPRECATION") target.value = piece; @Suppress("DEPRECATION") g.writeCharacteristic(target) }
            val written = accepted && (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE || withTimeoutOrNull(5_000) { deferred.await() } == true)
            writeWaiter = null
            if (!written) { if (g === gatt) fail(ExternalError.WRITE_FAILED); return false }
            delay(if (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) 60 else 20)
        }
        return true
    }

    private fun acceptNotification(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (g !== gatt || characteristic !== notifyTarget || !foreground || bytes.isEmpty() || bytes.size > 4096) return
        val readings = runCatching { protocol?.onNotification(bytes).orEmpty() }.getOrDefault(emptyList())
        val now = SystemClock.elapsedRealtime()
        for (r in readings) {
            val old = state.value.reading
            fun value(index: Int, incoming: Double?, previous: Double?, valid: (Double) -> Boolean): Double? {
                return if (incoming != null && incoming.isFinite() && valid(incoming)) { metricTimes[index] = now; incoming } else previous
            }
            val voltage = value(0, r.voltage, old.voltage) { it in 0.0..1000.0 }
            val current = value(1, r.current, old.current) { kotlin.math.abs(it) <= 10000 }
            val power = value(2, r.power, old.power) { kotlin.math.abs(it) <= 10000000 }
            val delta = value(3, r.deltaVoltage, old.deltaVoltage) { it in 0.0..10.0 }
            val temperature = value(4, r.temperature, old.temperature) { it in -100.0..250.0 }
            val charge = r.chargeState?.also { metricTimes[5] = now } ?: old.chargeState
            val hasLive = metricTimes[0] == now || metricTimes[1] == now || metricTimes[2] == now
            if (hasLive) { lastLiveAt = now; failures = 0; reconnectAt = 0 }
            mutableState.value = state.value.copy(reading = ExternalReading(voltage, current, power, delta, temperature, charge),
                lastDataAtMs = if (hasLive) System.currentTimeMillis() else state.value.lastDataAtMs,
                connection = if (hasLive) ExternalConnectionState.CONNECTED else state.value.connection,
                stale = false, error = if (hasLive) null else state.value.error)
        }
    }
    private fun expireMetrics(now: Long) {
        if (lastLiveAt == 0L) return
        val r = state.value.reading
        fun fresh(i: Int) = metricTimes[i] > 0 && now - metricTimes[i] <= 15_000
        mutableState.value = state.value.copy(reading = ExternalReading(r.voltage.takeIf { fresh(0) }, r.current.takeIf { fresh(1) },
            r.power.takeIf { fresh(2) }, r.deltaVoltage.takeIf { fresh(3) }, r.temperature.takeIf { fresh(4) }, r.chargeState.takeIf { fresh(5) }),
            stale = now - lastLiveAt > 15_000)
    }
    private fun fail(error: ExternalError) {
        // 首帧前的通道失败才切换已知GATT候选；物理断连和权限变化不改变协议。
        if (lastLiveAt == 0L && error in listOf(ExternalError.NOTIFY_FAILED, ExternalError.WRITE_FAILED, ExternalError.DATA_TIMEOUT)) profileIndex++
        closeGatt()
        failures++
        val delayMs = listOf(2_000L, 5_000L, 10_000L, 30_000L)[(failures - 1).coerceIn(0, 3)]
        reconnectAt = if (foreground && !manuallyDisconnected && state.value.remembered != null) SystemClock.elapsedRealtime() + delayMs else 0
        mutableState.value = state.value.copy(connection = if (reconnectAt > 0) ExternalConnectionState.RECONNECTING else ExternalConnectionState.DISCONNECTED,
            reading = ExternalReading(), lastDataAtMs = 0, error = error, stale = error == ExternalError.DATA_TIMEOUT)
    }
    private fun closeGatt() {
        generation++
        connectionJob?.cancel(); connectionJob = null
        servicesWaiter?.cancel(); servicesWaiter = null; descriptorWaiter?.cancel(); descriptorWaiter = null; writeWaiter?.cancel(); writeWaiter = null
        val old = gatt; gatt = null; writeTarget = null; notifyTarget = null
        protocol?.reset(); protocol = null
        lastLiveAt = 0; waitingSince = 0; metricTimes.fill(0)
        runCatching { old?.disconnect() }; runCatching { old?.close() }
    }
    companion object {
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private fun uuid(s: String) = UUID.fromString(if (s.length == 4) "0000" + s + "-0000-1000-8000-00805f9b34fb" else s)
        fun missingPermissions(context: Context): Array<String> = couiNearbyMissingPermissions(Build.VERSION.SDK_INT) {
            context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
        private fun validSecret(s: String) = s.length == 6 && s.all { it in '0'..'9' } || s.length == 12 && s.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
    }
}

/** 匹配码以Android Keystore AES-GCM加密，MAC/名称/家族仅存应用私有偏好。 */
private class ExternalDeviceStore(context: Context) {
    private val prefs = context.getSharedPreferences("coui_external_device_v1", Context.MODE_PRIVATE)
    fun read(): ExternalRememberedDevice? = runCatching {
        val id = prefs.getString("id", null) ?: return null
        val family = ExternalFamily.valueOf(prefs.getString("family", "UNKNOWN")!!)
        if (!BluetoothAdapter.checkBluetoothAddress(id) || !family.supportsConnection) return null
        ExternalRememberedDevice(id, prefs.getString("name", "").orEmpty(), family)
    }.getOrNull()
    fun save(device: ExternalRememberedDevice, secret: String?) {
        val encrypted = secret?.let {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(it.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }
        check(prefs.edit().putString("id", device.id).putString("name", device.name).putString("family", device.family.name)
            .putString("secret", encrypted).commit())
    }
    fun secret(id: String): String? {
        if (prefs.getString("id", null) != id) return null
        val parts = prefs.getString("secret", null)?.split(':', limit = 2) ?: return null
        require(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }
    fun clear() = prefs.edit().clear().commit()
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    companion object { private const val KEY_ALIAS = "coui.external-device.match-code.v1" }
}
