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

/** 所有状态在主线程串行变更；每轮 GATT/扫描都以对象身份隔离迟到回调。 */
@SuppressLint("MissingPermission")
class ExternalDeviceController internal constructor(
    context: Context, vin: String?, private var reconnectEnabled: Boolean = true,
    private val ownerCurrent: () -> Boolean,
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = ExternalDeviceStore(app, externalVehicleSlot(vin))
    private val mutableState = MutableStateFlow(ExternalDevicesState(remembered = store.read(), vehicleAvailable = externalVehicleSlot(vin) != null))
    val state: StateFlow<ExternalDevicesState> = mutableState.asStateFlow()
    private val manager = app.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager?.adapter
    private var foreground = false
    private var pageVisible = false
    private var closed = false
    private var manuallyDisconnected = false
    private var scanCallback: ScanCallback? = null
    private var scanTarget: String? = null
    private var scanStartedAt = 0L
    private var nextScanAt = 0L
    private var scanWanted = true
    private var pageScanRequested = false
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
    private var preferWriteWithResponse = true
    private var flippedWriteMode = false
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
                if (!current() || !foreground) continue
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
                if (canReconnect() && reconnectAt > 0 && now >= reconnectAt && canScan()) {
                    state.value.remembered?.let { beginConnection(it, retrying = true) }
                }
                if (scanCallback != null && now - scanStartedAt >= ExternalScanPolicy.WINDOW_MS) {
                    pageScanRequested = false; stopScanner()
                }
                if (wantsScanner() && canScan()) {
                    if (scanCallback == null && now >= nextScanAt && !handshaking()) startScanner()
                }
            }
        }
    }

    /** Only the home data/display barrier opens this gate. Never undo an explicit disconnect. */
    internal fun enableRememberedReconnect() {
        if (!current() || reconnectEnabled) return
        reconnectEnabled = true
        refreshEnvironment()
        if (canReconnect() && canScan()) state.value.remembered?.let { beginConnection(it, retrying = true) }
    }

    fun setForeground(value: Boolean) {
        if (!current() || foreground == value) return
        foreground = value
        if (!value) {
            reconnectAt = 0; pageScanRequested = false
            stopScanner()
            records.clear(); publishDevices()
            closeGatt()
            mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED,
                activeDevice = null, reading = ExternalReading(), lastDataAtMs = 0, stale = false)
        } else {
            refreshEnvironment()
            if (canReconnect() && canScan()) state.value.remembered?.let { beginConnection(it, retrying = true) }
        }
    }

    fun setPageVisible(value: Boolean) {
        if (!current()) return
        pageVisible = value
        if (!value) {
            pageScanRequested = false
            if (scanTarget == null) stopScanner()
        } else startScan()
    }

    fun refreshEnvironment() {
        if (!current()) return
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
            records.clear(); publishDevices()
            if (gatt != null) {
                closeGatt()
                mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED,
                    activeDevice = null, reading = ExternalReading(), lastDataAtMs = 0, stale = false)
            }
        }
        if (canReconnect() && canScan() && reconnectAt == 0L) reconnectAt = SystemClock.elapsedRealtime() + 500
    }

    fun startScan() {
        if (!current()) return
        if (scanTarget != null) stopScanner()
        scanWanted = true; pageScanRequested = true
        refreshEnvironment()
        when {
            !state.value.permissionGranted -> setError(ExternalError.PERMISSION)
            !state.value.bluetoothEnabled -> setError(ExternalError.BLUETOOTH_OFF)
            !state.value.locationEnabled -> setError(ExternalError.LOCATION_OFF)
            foreground && !handshaking() -> startScanner()
        }
    }
    fun stopScan() { if (!current()) return; scanWanted = false; pageScanRequested = false; stopScanner() }

    /** 用户在确认框选定家族后调用；先成功保存，才开始首次连接。 */
    fun connect(device: ExternalScanDevice, family: ExternalFamily, secret: String = "") {
        if (!current() || !state.value.vehicleAvailable) return
        if (externalFreshDiscovery(records[device.id], device.id, SystemClock.elapsedRealtime()) == null) { setError(ExternalError.CONNECT_FAILED); return }
        if (!family.supportsConnection || ExternalDeviceIdentity.excludesController(device.name)) { setError(ExternalError.UNSUPPORTED_FAMILY); return }
        val code = normalizeSecret(secret)
        if (family == ExternalFamily.LANBAO && !validSecret(code)) { setError(ExternalError.INVALID_SECRET); return }
        val remembered = ExternalRememberedDevice(device.id, device.name, family)
        if (!BluetoothAdapter.checkBluetoothAddress(device.id)) { setError(ExternalError.CONNECT_FAILED); return }
        try { store.save(remembered, code.takeIf { family == ExternalFamily.LANBAO }) }
        catch (_: Exception) { setError(ExternalError.STORAGE_FAILED); return }
        this.secret = code.takeIf { family == ExternalFamily.LANBAO }
        reconnectEnabled = true; manuallyDisconnected = false; scanWanted = true; failures = 0; profileIndex = 0
        closeGatt()
        mutableState.value = state.value.copy(remembered = remembered, error = null)
        refreshEnvironment()
        if (foreground && canConnect()) beginConnection(remembered, retrying = false)
    }

    fun disconnect() {
        if (!current()) return
        manuallyDisconnected = true; reconnectAt = 0; pageScanRequested = false
        stopScanner(); closeGatt()
        mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED, activeDevice = null,
            reading = ExternalReading(), lastDataAtMs = 0, stale = false, error = null)
    }
    fun forget() {
        if (!current()) return
        disconnect()
        if (!store.clear()) { setError(ExternalError.STORAGE_FAILED); return }
        secret = null
        mutableState.value = state.value.copy(remembered = null)
    }
    fun retry() {
        if (!current()) return
        reconnectEnabled = true; manuallyDisconnected = false; scanWanted = true; failures = 0; profileIndex = 0
        refreshEnvironment()
        if (foreground && canConnect()) state.value.remembered?.let { beginConnection(it, retrying = true) }
    }
    fun close() {
        if (closed) return
        closed = true; stopScanner(); closeGatt(); scope.cancel()
        records.clear(); secret = null
        mutableState.value = ExternalDevicesState(vehicleAvailable = false)
        runCatching { app.unregisterReceiver(receiver) }
    }

    /** 先核对同步身份再接纳回调；不能等 Compose 释放旧 controller。 */
    private fun current(): Boolean {
        if (closed) return false
        if (ownerCurrent()) return true
        close()
        return false
    }
    private fun canConnect() = current() && state.value.vehicleAvailable && foreground && state.value.permissionGranted && state.value.bluetoothEnabled
    private fun canScan() = canConnect() && state.value.locationEnabled
    private fun canReconnect() = reconnectEnabled && scanWanted && !manuallyDisconnected && gatt == null &&
        state.value.remembered?.family?.supportsConnection == true
    private fun wantsScanner() = (pageVisible && pageScanRequested && scanWanted) || canReconnect()
    private fun handshaking() = gatt != null && state.value.connection in listOf(ExternalConnectionState.CONNECTING,
        ExternalConnectionState.DISCOVERING, ExternalConnectionState.SUBSCRIBING, ExternalConnectionState.RECONNECTING)
    private fun setError(error: ExternalError) { mutableState.value = state.value.copy(error = error) }

    private fun publishDevices() {
        val remembered = state.value.remembered?.id
        val devices = externalVisibleDevices(records.values, remembered)
        if (devices != state.value.devices) mutableState.value = state.value.copy(devices = devices)
    }
    private fun startScanner() {
        if (!current() || scanCallback != null || !foreground || !wantsScanner() || !canScan() || handshaking() || SystemClock.elapsedRealtime() < nextScanAt) return
        // Only explicit discovery on the devices page can scan beyond the saved address.
        val target = if (pageVisible && pageScanRequested) null else state.value.remembered?.id ?: return
        val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) { main.post { acceptScan(this, result) } }
            override fun onBatchScanResults(results: MutableList<ScanResult>) { main.post { results.forEach { acceptScan(this, it) } } }
            override fun onScanFailed(errorCode: Int) { main.post {
                if (current() && scanCallback === this) { stopScanner(); nextScanAt = SystemClock.elapsedRealtime() + 30_000; setError(ExternalError.SCAN_FAILED) }
            } }
        }
        records.clear(); publishDevices()
        scanCallback = callback; scanTarget = target
        try {
            val filters = target?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) }
            scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), callback)
            scanStartedAt = SystemClock.elapsedRealtime()
            mutableState.value = state.value.copy(scanning = true, error = state.value.error?.takeUnless { it == ExternalError.SCAN_FAILED || it == ExternalError.LOCATION_OFF })
        } catch (_: SecurityException) { scanCallback = null; scanTarget = null; setError(ExternalError.PERMISSION) }
        catch (_: Exception) { scanCallback = null; scanTarget = null; nextScanAt = SystemClock.elapsedRealtime() + 30_000; setError(ExternalError.SCAN_FAILED) }
    }
    private fun acceptScan(callback: ScanCallback, result: ScanResult) {
        if (!current() || scanCallback !== callback || !foreground || !wantsScanner() || !state.value.permissionGranted) return
        try {
            val id = result.device.address
            if (scanTarget != null && (id != scanTarget || id != state.value.remembered?.id)) return
            val record = result.scanRecord
            val name = externalScanName(record?.deviceName, result.device.name) ?: return
            val old = records[id]
            val services = record?.serviceUuids?.map { it.uuid.toString().uppercase() }.orEmpty().ifEmpty { old?.serviceUuids.orEmpty() }
            val manufacturers = record?.manufacturerSpecificData?.let { data -> (0 until data.size()).map { data.keyAt(it) } }.orEmpty().ifEmpty { old?.manufacturerIds.orEmpty() }
            val effectiveName = name
            records[id] = ExternalScanDevice(id, effectiveName, result.rssi, services, manufacturers,
                ExternalDeviceIdentity.matchName(effectiveName), SystemClock.elapsedRealtime())
            // 持续广播很多时也限制缓存；保留最近见到的设备，不把实时RSSI写磁盘。
            if (records.size > 120) records.entries.minByOrNull { it.value.seenAtMs }?.key?.let(records::remove)
            // 列表由一秒节拍合并发布，不随每个广播重组。
        } catch (_: SecurityException) { refreshEnvironment() }
    }
    private fun stopScanner() {
        val callback = scanCallback ?: return
        scanCallback = null; scanTarget = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        nextScanAt = maxOf(nextScanAt, scanStartedAt + ExternalScanPolicy.COOLDOWN_MS)
        mutableState.value = state.value.copy(scanning = false)
    }

    private fun beginConnection(device: ExternalRememberedDevice, retrying: Boolean) {
        if (!canConnect() || !device.family.supportsConnection) return
        val discovered = externalFreshDiscovery(records[device.id], device.id, SystemClock.elapsedRealtime())
        if (discovered == null) {
            // 自动重连同样先扫描；getRemoteDevice/已保存列表不算真实发现。
            reconnectAt = SystemClock.elapsedRealtime() + 1_000
            if (canScan()) startScanner()
            return
        }
        closeGatt(); stopScanner(); reconnectAt = 0; pageScanRequested = false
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
        mutableState.value = state.value.copy(activeDevice = device.copy(name = discovered.name), discoveredDevice = discovered,
            connection = if (retrying) ExternalConnectionState.RECONNECTING else ExternalConnectionState.CONNECTING,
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
            if (!current() || g !== gatt) return@post
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                val active = state.value.activeDevice ?: return@post
                if (active.id != g.device.address || state.value.discoveredDevice?.id != active.id) return@post
                mutableState.value = state.value.copy(connectedDevice = active)
                connectionJob?.cancel()
                val token = generation
                connectionJob = scope.launch { configure(g, token) }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) fail(ExternalError.CONNECT_FAILED)
        } }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { main.post {
            if (current() && g === gatt) servicesWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) { main.post {
            if (current() && g === gatt && descriptor.characteristic === notifyTarget && descriptor.uuid == CCCD) descriptorWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) { main.post {
            if (current() && g === gatt && characteristic === writeTarget) writeWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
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
        if (!current() || g !== gatt || token != generation) return
        try {
            mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCOVERING)
            val discovered = CompletableDeferred<Boolean>(); servicesWaiter = discovered
            if (!g.discoverServices() || !withTimeout(10_000) { discovered.await() }) { fail(ExternalError.UNSUPPORTED_GATT); return }
            if (!current() || g !== gatt || token != generation) return
            val family = state.value.activeDevice?.family ?: return
            val seenPairs = linkedSetOf<Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>>()
            for (profile in ExternalDeviceIdentity.gattProfiles(family)) {
                val service = g.getService(uuid(profile.serviceUuid)) ?: continue
                if (profile.discoverByProperties) {
                    val writes = service.characteristics.filter { isWritable(it) }
                    val notifies = service.characteristics.filter { isNotifiable(it) }
                    var added = 0
                    for (w in writes) {
                        for (n in notifies) {
                            if (added >= 4) break
                            if (seenPairs.add(w to n)) added++
                        }
                        if (added >= 4) break
                    }
                } else {
                    val write = service.getCharacteristic(uuid(profile.writeUuid)) ?: continue
                    val notify = service.getCharacteristic(uuid(profile.notifyUuid)) ?: continue
                    if (isWritable(write) && isNotifiable(notify)) seenPairs.add(write to notify)
                }
            }
            val candidates = seenPairs.toList()
            if (candidates.isEmpty()) { fail(ExternalError.UNSUPPORTED_GATT); return }
            val (write, notify) = candidates[profileIndex % candidates.size]
            writeTarget = write; notifyTarget = notify
            preferWriteWithResponse = (write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
            flippedWriteMode = false
            mutableState.value = state.value.copy(connection = ExternalConnectionState.SUBSCRIBING)
            val localSubscribed = runCatching { g.setCharacteristicNotification(notify, true) }.getOrDefault(false)
            if (!localSubscribed && family != ExternalFamily.YANYANG) { fail(ExternalError.NOTIFY_FAILED); return }
            val descriptor = notify.getDescriptor(CCCD)
            if (descriptor == null && family != ExternalFamily.YANYANG) { fail(ExternalError.NOTIFY_FAILED); return }
            if (descriptor != null) {
                val bytes = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                val subscribed = CompletableDeferred<Boolean>(); descriptorWaiter = subscribed
                val accepted = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(descriptor, bytes) == BluetoothStatusCodes.SUCCESS
                    else { @Suppress("DEPRECATION") descriptor.value = bytes; @Suppress("DEPRECATION") g.writeDescriptor(descriptor) }
                if (!accepted || !withTimeout(5_000) { subscribed.await() }) { fail(ExternalError.NOTIFY_FAILED); return }
            }
            if (!current() || g !== gatt || token != generation) return
            waitingSince = SystemClock.elapsedRealtime()
            mutableState.value = state.value.copy(connection = ExternalConnectionState.WAITING_DATA)
            val decoder = protocol ?: return
            for (frame in decoder.initialFrames()) { if (!writeFrame(g, token, frame)) return; delay(100) }
            while (currentCoroutineContext().isActive && foreground && g === gatt && token == generation) {
                val now = SystemClock.elapsedRealtime()
                if (lastLiveAt == 0L && !flippedWriteMode && waitingSince > 0L && now - waitingSince >= 4_500L && supportsDualWriteModes(write)) {
                    flippedWriteMode = true
                    preferWriteWithResponse = !preferWriteWithResponse
                    val retryFrames = decoder.initialFrames().ifEmpty { decoder.nextPollFrames() }
                    for (frame in retryFrames) { if (!writeFrame(g, token, frame)) return; delay(100) }
                } else {
                    for (frame in decoder.nextPollFrames()) { if (!writeFrame(g, token, frame)) return; delay(100) }
                }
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
        val primary = resolveWriteType(target, preferWriteWithResponse)
        if (writeFrameWithType(g, token, target, frame, primary)) return true
        if (supportsDualWriteModes(target) && token == generation && g === gatt && canConnect()) {
            val alternate = if (primary == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            if (writeFrameWithType(g, token, target, frame, alternate)) {
                preferWriteWithResponse = alternate == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                return true
            }
        }
        if (g === gatt) fail(ExternalError.WRITE_FAILED)
        return false
    }

    private suspend fun writeFrameWithType(
        g: BluetoothGatt,
        token: Long,
        target: BluetoothGattCharacteristic,
        frame: ByteArray,
        type: Int,
    ): Boolean {
        // 固定 ATT 20B 分片，无并发MTU操作；每片等回执，避免厂商栈GATT_BUSY和请求交织。
        for (piece in frame.asList().chunked(20).map { it.toByteArray() }) {
            if (token != generation || g !== gatt || !canConnect()) return false
            val deferred = CompletableDeferred<Boolean>(); writeWaiter = deferred
            val accepted = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(target, piece, type) == BluetoothStatusCodes.SUCCESS
                else { @Suppress("DEPRECATION") target.writeType = type; @Suppress("DEPRECATION") target.value = piece; @Suppress("DEPRECATION") g.writeCharacteristic(target) }
            val written = accepted && (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE || withTimeoutOrNull(5_000) { deferred.await() } == true)
            writeWaiter = null
            if (!written) return false
            delay(if (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) 60 else 20)
        }
        return true
    }

    private fun isWritable(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0

    private fun isNotifiable(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0

    private fun supportsDualWriteModes(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 &&
            (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

    private fun resolveWriteType(c: BluetoothGattCharacteristic, withResponse: Boolean): Int {
        val canWithResp = (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val canNoResp = (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        return when {
            withResponse && canWithResp -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            !withResponse && canNoResp -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            canWithResp -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
    }

    private fun acceptNotification(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (!current() || g !== gatt || characteristic !== notifyTarget || !foreground || bytes.isEmpty() || bytes.size > 4096) return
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
        if (!current()) return
        // 首帧前的通道失败才切换已知GATT候选；物理断连和权限变化不改变协议。
        if (lastLiveAt == 0L && error in listOf(ExternalError.NOTIFY_FAILED, ExternalError.WRITE_FAILED, ExternalError.DATA_TIMEOUT)) profileIndex++
        closeGatt()
        failures++
        val delayMs = listOf(2_000L, 5_000L, 10_000L, 30_000L)[(failures - 1).coerceIn(0, 3)]
        reconnectAt = if (foreground && canReconnect()) SystemClock.elapsedRealtime() + delayMs else 0
        mutableState.value = state.value.copy(connection = if (reconnectAt > 0) ExternalConnectionState.RECONNECTING else ExternalConnectionState.DISCONNECTED,
            reading = ExternalReading(), lastDataAtMs = 0, error = error, stale = error == ExternalError.DATA_TIMEOUT)
    }
    private fun closeGatt() {
        generation++
        connectionJob?.cancel(); connectionJob = null
        servicesWaiter?.cancel(); servicesWaiter = null; descriptorWaiter?.cancel(); descriptorWaiter = null; writeWaiter?.cancel(); writeWaiter = null
        val old = gatt; gatt = null; writeTarget = null; notifyTarget = null
        state.value.activeDevice?.id?.let(records::remove)
        mutableState.value = state.value.withoutConnection()
        publishDevices()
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
        private fun normalizeSecret(s: String) = s.trim().replace(" ", "").replace(":", "").replace("-", "")
        private fun validSecret(s: String) = normalizeSecret(s).let { v ->
            v.length == 6 && v.all { it in '0'..'9' } || v.length == 12 && v.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
        }
    }
}

/** 匹配码以Android Keystore AES-GCM加密，MAC/名称/家族仅存应用私有偏好。 */
internal class ExternalDeviceStore(context: Context, private val slot: String?) {
    private val prefs = context.getSharedPreferences("coui_external_device_v1", Context.MODE_PRIVATE)
    private fun field(name: String) = "vehicle.$slot.$name"
    fun read(): ExternalRememberedDevice? = runCatching {
        if (slot == null) return null
        val id = prefs.getString(field("id"), null) ?: return null
        val family = ExternalFamily.valueOf(prefs.getString(field("family"), "UNKNOWN")!!)
        if (!BluetoothAdapter.checkBluetoothAddress(id) || !family.supportsConnection) return null
        ExternalRememberedDevice(id, prefs.getString(field("name"), "").orEmpty(), family)
    }.getOrNull()
    fun save(device: ExternalRememberedDevice, secret: String?) {
        check(slot != null)
        val encrypted = secret?.let {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(it.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }
        check(prefs.edit().putString(field("id"), device.id).putString(field("name"), device.name).putString(field("family"), device.family.name)
            .putString(field("secret"), encrypted).commit())
    }
    fun secret(id: String): String? {
        if (slot == null) return null
        if (prefs.getString(field("id"), null) != id) return null
        val parts = prefs.getString(field("secret"), null)?.split(':', limit = 2) ?: return null
        require(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }
    fun clear(): Boolean {
        if (slot == null) return false
        return prefs.edit().remove(field("id")).remove(field("name")).remove(field("family")).remove(field("secret")).commit()
    }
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
