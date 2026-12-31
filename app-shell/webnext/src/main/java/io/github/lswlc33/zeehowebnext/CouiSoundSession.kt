package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier

/**
 * 音效通道（service B555 / 写特征 B356）的前台用户操作会话。
 *
 * 只做两件事：把 [CouiSoundFrame] 生成的整帧按 200 字节分包写进去，然后等车辆回执帧。
 * 回执成功也不代表云端已记账 —— 那一步由调用方在拿到 [Listener] 的 acked 之后再发 HTTP。
 *
 * identityCurrent 必须是线程安全的「当前界面仍有效」判定：demo、共享车、账号或车辆切换、
 * 以及 NativeStore 的强身份校验都要拒绝。所有 GATT 访问与扫描都发生在 actor 线程上。
 * 本类不会自己申请权限、不会自动重连、也不会在没有用户确认时发起写入。
 */
@Suppress("DEPRECATION")
internal class CouiSoundSession(
    context: Context,
    private val frame: NativeStore.Session,
    private val identityCurrent: BooleanSupplier,
    private val listener: (JSONObject) -> Unit,
) : AutoCloseable {
    companion object {
        /** 音效设置页用的服务；与控制器通道（B354）不同，写特征同为 B356。 */
        val SERVICE: UUID = UUID.fromString("0000b555-d6d8-c7ec-bdf0-eab1bfc6bcbc")
        val WRITE: UUID = UUID.fromString("0000b356-d6d8-c7ec-bdf0-eab1bfc6bcbc")
        val NOTIFY: UUID = UUID.fromString("0000b357-d6d8-c7ec-bdf0-eab1bfc6bcbc")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        /** 抓包里车辆协商到的 MTU；小于这个值时 200 字节分包会被拆成短写。 */
        const val MTU: Int = 517
        private const val MIN_MTU = 203
        private const val SCAN_MS = 12_000L
        private const val CONNECT_MS = 15_000L
        private const val DISCOVER_MS = 10_000L
        private const val PREPARE_MS = 8_000L
        private const val WRITE_MS = 6_000L
        private const val ACK_MS = 20_000L
        private const val GUARD_MS = 250L
        private const val MAX_DEVICES = 32
        /** Outer UI guard covers every phase and each packet's write deadline. */
        fun sendTimeoutMs(payloadSize: Int): Long {
            require(payloadSize in 1..CouiSoundFrame.MAX_PAYLOAD)
            val frameSize = payloadSize + CouiSoundFrame.HEADER_SIZE + CouiSoundFrame.BODY_PREFIX_SIZE + 2
            val packetCount = (frameSize + CouiSoundFrame.CHUNK_SIZE - 1) / CouiSoundFrame.CHUNK_SIZE
            return CONNECT_MS + DISCOVER_MS + PREPARE_MS + ACK_MS +
                packetCount * (WRITE_MS + CouiSoundFrame.CHUNK_INTERVAL_MS) + 2 * GUARD_MS
        }
    }

    private val app: Context = context.applicationContext
    private val thread = HandlerThread("coui-sound")
    private val actor: Handler
    private val journal = runCatching {
        AppLog.application(app, "sound-ble").withRun(UUID.randomUUID().toString())
    }.getOrNull()
    private val closed = AtomicBoolean()
    private val sendPending = AtomicBoolean()
    private val authority = Any()
    private val devices = LinkedHashMap<String, Device>()
    private val rejectedK2 = HashSet<String>()
    private var scanResults = 0
    private var scanUnsupported = 0
    private var scanK2 = 0

    private var adapter: BluetoothAdapter? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var leased = false
    private var state = "idle"
    private var reason = ""
    private var address = ""
    private var name = ""
    private var mtu = 0
    private var phaseAt = SystemClock.elapsedRealtime()
    private var deadline = Long.MAX_VALUE

    private var write: BluetoothGattCharacteristic? = null
    private var notify: BluetoothGattCharacteristic? = null
    private var target: ByteArray = ByteArray(0)
    private var audioNo = 0
    private var chunks: List<ByteArray> = emptyList()
    private var nextChunk = 0
    private var progress: CouiSoundWriteProgress? = null
    private var ackResult = -1
    private var logSequence = 0

    init {
        thread.start()
        actor = Handler(thread.looper)
        actor.post {
            if (identity()) { publish(); actor.postDelayed(watch, GUARD_MS) }
        }
    }

    /** 只扫描，不连接；连接与写入都要用户另外确认。 */
    fun scan() { if (!closed.get()) actor.post { beginScan() } }

    /** 用户确认了这个设备地址、这档音效号与这份载荷之后才调用。 */
    fun send(deviceAddress: String, soundNo: Int, payload: ByteArray, deviceName: String = "") {
        if (closed.get() || !sendPending.compareAndSet(false, true)) return
        if (!actor.post { beginSend(deviceAddress, deviceName, soundNo, payload) }) sendPending.set(false)
    }

    private fun current(): Boolean = try {
        !closed.get() && frame.accountReady() && frame.vehicleReady() && identityCurrent.asBoolean &&
            NativeStore.receiptState(frame) == 1
    } catch (_: RuntimeException) { false }

    private fun identity(): Boolean {
        if (closed.get()) return false
        if (!current()) { retire("stale_session"); return false }
        return try {
            val same = NativeStore.sameVehicle(app, frame)
            val expired = NativeStore.authFailed(app) || NativeStore.vehicleAuthFailed(app, frame)
            if (!current() || !same) { retire("stale_session"); return false }
            if (expired) { retire("auth_expired"); return false }
            true
        } catch (_: RuntimeException) { retire("identity_unavailable"); false }
    }

    private fun connectPermission(): Boolean = Build.VERSION.SDK_INT < 31 ||
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun scanPermission(): Boolean = if (Build.VERSION.SDK_INT >= 31) {
        connectPermission() && app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    } else {
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun environment(scanning: Boolean): Boolean {
        if (!identity()) return false
        return try {
            if (!connectPermission() || scanning && !scanPermission()) { fail("permission_required"); return false }
            adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null) { fail("bluetooth_unavailable"); return false }
            if (adapter?.isEnabled != true) { fail("bluetooth_disabled"); return false }
            identity()
        } catch (_: SecurityException) { fail("permission_required"); false }
        catch (_: RuntimeException) { fail("bluetooth_unavailable"); false }
    }

    private fun reserve(): Boolean {
        if (!leased) {
            if (!InductiveKeyManager.reserveUserTransport()) { fail("transport_busy"); return false }
            leased = true
        }
        if (InductiveKeyManager.transportBusy()) { fail("transport_busy"); return false }
        return identity()
    }

    private fun busy() = state == "connecting" || state == "discovering" || state == "preparing" ||
        state == "sending" || state == "ack"

    private fun phase(next: String, why: String, timeout: Long) {
        val now = SystemClock.elapsedRealtime()
        log("state", "state", next, "reason", why, "durationMs", maxOf(0L, now - phaseAt).toInt())
        state = next; reason = why; phaseAt = now
        deadline = if (timeout == 0L) Long.MAX_VALUE else now + timeout
        publish()
    }

    private fun beginScan() {
        if (!identity()) return
        if (busy() || state == "scanning") { publish(); return }
        if (!stopScan()) { fail("scan_stop_failed"); return }
        disconnect(); devices.clear(); rejectedK2.clear()
        scanResults = 0; scanUnsupported = 0; scanK2 = 0
        if (!environment(true) || !reserve()) return
        try {
            scanner = adapter?.bluetoothLeScanner
            if (scanner == null) { fail("scan_unavailable"); return }
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    actor.post { scanResult(this, result) }
                }
                override fun onBatchScanResults(results: MutableList<ScanResult>) {
                    for (result in results) actor.post { scanResult(this, result) }
                }
                override fun onScanFailed(errorCode: Int) {
                    actor.post {
                        if (scanCallback === this && !closed.get()) {
                            log("scan", "phase", "failed", "reason", "scan_failed", "status", errorCode)
                            fail("scan_failed")
                        }
                    }
                }
            }
            scanCallback = callback
            phase("scanning", "", SCAN_MS)
            if (!identity()) return
            scanner?.startScan(callback)
            log("scan", "phase", "accepted")
        } catch (_: SecurityException) { fail("permission_required") }
        catch (_: RuntimeException) { fail("scan_failed") }
    }

    private fun scanResult(source: ScanCallback, result: ScanResult) {
        if (closed.get() || source !== scanCallback || state != "scanning") return
        if (!active(true)) return
        scanResults++
        try {
            val device = result.device ?: return
            val cached = device.name
            val broadcast = result.scanRecord?.deviceName
            val mac = CouiControllerProtocol.address(device.address)
            if (mac.isEmpty()) return
            val kind = CouiControllerProtocol.deviceKind(broadcast, cached)
            if (kind == CouiControllerProtocol.DeviceKind.K2 || mac in rejectedK2) {
                scanK2++; rejectedK2.add(mac)
                if (devices.remove(mac) != null) publish()
                return
            }
            // A sound service advertisement is a discovery hint, never model/ownership proof.
            // Generic names remain UNSUPPORTED; the confirmed send still checks the exact GATT profile.
            val advertisesSound = result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE } == true
            if (kind == CouiControllerProtocol.DeviceKind.UNSUPPORTED && !advertisesSound) {
                scanUnsupported++; return
            }
            val label = if (kind == CouiControllerProtocol.DeviceKind.UNSUPPORTED)
                broadcast?.takeIf { it.isNotBlank() } ?: cached
            else if (CouiControllerProtocol.nameKind(broadcast) == kind) broadcast else cached
            devices[mac] = Device(label.orEmpty(), mac, result.rssi, kind)
            if (devices.size > MAX_DEVICES) {
                val ranked = ranked()
                devices.remove(ranked.last().address)
            }
            publish()
        } catch (_: SecurityException) { fail("permission_required") }
        catch (_: RuntimeException) { fail("scan_failed") }
    }

    private fun beginSend(raw: String, suppliedName: String, soundNo: Int, payload: ByteArray) {
        if (!identity()) { sendPending.set(false); return }
        if (busy()) { sendPending.set(false); reason = "operation_busy"; publish(); return }
        val mac = CouiControllerProtocol.address(raw)
        if (mac.isEmpty()) { sendPending.set(false); reason = "invalid_address"; publish(); return }
        val targetName = suppliedName.trim()
        if (targetName.isBlank() && devices[mac] == null) {
            sendPending.set(false); reason = "selection_unavailable"; publish(); return
        }
        if (mac in rejectedK2 || CouiControllerProtocol.nameKind(targetName) == CouiControllerProtocol.DeviceKind.K2) {
            fail("unsupported_device"); return
        }
        if (soundNo !in 1..CouiSoundFrame.MAX_AUDIO_NO) { sendPending.set(false); reason = "invalid_audio_no"; publish(); return }
        if (payload.isEmpty() || payload.size > CouiSoundFrame.MAX_PAYLOAD) {
            sendPending.set(false); reason = "invalid_payload"; publish(); return
        }
        if (!stopScan()) { sendPending.set(false); fail("scan_stop_failed"); return }
        disconnect(); write = null; notify = null; mtu = 0
        target = payload; audioNo = soundNo; chunks = emptyList(); nextChunk = 0; ackResult = -1
        address = mac; name = targetName
        if (!environment(false) || !reserve()) { sendPending.set(false); return }
        try {
            val device = adapter!!.getRemoteDevice(mac)
            val cached = device.name
            if (CouiControllerProtocol.nameKind(cached) == CouiControllerProtocol.DeviceKind.K2) {
                devices.remove(mac); rejectedK2.add(mac); fail("unsupported_device"); return
            }
            name = targetName.ifBlank { devices[mac]?.name?.takeIf { it.isNotBlank() } ?: cached.orEmpty() }
            phase("connecting", "", CONNECT_MS)
            if (!active(false)) { sendPending.set(false); return }
            gatt = device.connectGatt(app, false, callbacks, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, actor)
            log("connect", "phase", "accepted", "status", if (gatt == null) -1 else 0)
            if (gatt == null) { sendPending.set(false); fail("connect_failed"); return }
            active(false)
        } catch (_: SecurityException) { sendPending.set(false); fail("permission_required") }
        catch (_: RuntimeException) { sendPending.set(false); fail("connect_failed") }
    }

    private val callbacks = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(value: BluetoothGatt, status: Int, next: Int) {
            actor.post { connection(value, status, next) }
        }
        override fun onServicesDiscovered(value: BluetoothGatt, status: Int) {
            actor.post { discovered(value, status) }
        }
        override fun onMtuChanged(value: BluetoothGatt, value2: Int, status: Int) {
            actor.post { changedMtu(value, value2, status) }
        }
        override fun onDescriptorWrite(value: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            actor.post { notifyReady(value, descriptor, status) }
        }
        override fun onCharacteristicWrite(value: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            actor.post { written(value, characteristic, status) }
        }
        // 33 以上走带 byte[] 的重载；更低版本只有旧重载，值在 characteristic.value 里。
        @Deprecated("Legacy overload for API < 33", ReplaceWith("onCharacteristicChanged(gatt, characteristic, characteristic.value)"))
        override fun onCharacteristicChanged(value: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            val copy = characteristic.value?.copyOf() ?: ByteArray(0)
            actor.post { changed(value, characteristic, copy) }
        }
        override fun onCharacteristicChanged(value: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value2: ByteArray) {
            val copy = value2.copyOf()
            actor.post { changed(value, characteristic, copy) }
        }
    }

    private fun connection(value: BluetoothGatt, status: Int, next: Int) {
        if (closed.get() || value !== gatt) return
        log("connection", "phase", "received", "status", status, "newState", next)
        if (!active(false)) return
        if (status != BluetoothGatt.GATT_SUCCESS || next == BluetoothProfile.STATE_DISCONNECTED) { fail("disconnected"); return }
        if (next != BluetoothProfile.STATE_CONNECTED || state != "connecting") return
        try {
            phase("discovering", "", DISCOVER_MS)
            if (!active(false)) return
            if (!value.discoverServices()) fail("discover_failed")
            log("services", "phase", "accepted")
        } catch (_: SecurityException) { fail("permission_required") }
        catch (_: RuntimeException) { fail("discover_failed") }
    }

    private fun discovered(value: BluetoothGatt, status: Int) {
        if (closed.get() || value !== gatt || state != "discovering") return
        log("services", "phase", "completed", "status", status)
        if (!active(false)) return
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("discover_failed"); return }
        try {
            val service: BluetoothGattService? = value.getService(SERVICE)
            if (service == null) { fail("sound_service_missing"); return }
            val candidate = service.getCharacteristic(WRITE)
            if (candidate == null || candidate.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0) {
                fail("write_unavailable"); return
            }
            write = candidate
            // The sound profile uses B357 for ACKs. Other notifiable characteristics are unrelated.
            val notification = service.getCharacteristic(NOTIFY)
            if (notification == null || notification.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                    BluetoothGattCharacteristic.PROPERTY_INDICATE) == 0) { fail("notify_unavailable"); return }
            notify = notification
            log("services", "phase", "observed", "serviceCount", value.services.size,
                "characteristicCount", service.characteristics.size)
            phase("preparing", "", PREPARE_MS)
            if (!active(false)) return
            if (!value.requestMtu(MTU)) { fail("mtu_request_failed"); return }
        } catch (_: SecurityException) { fail("permission_required") }
        catch (_: RuntimeException) { fail("discover_failed") }
    }

    private fun changedMtu(value: BluetoothGatt, granted: Int, status: Int) {
        if (closed.get() || value !== gatt || state != "preparing") return
        log("mtu", "phase", "completed", "status", status, "mtu", granted)
        if (!active(false)) return
        if (status != BluetoothGatt.GATT_SUCCESS || granted < MIN_MTU) { fail("mtu_too_small"); return }
        mtu = granted
        val characteristic = notify ?: return fail("notify_unavailable")
        try {
            if (!value.setCharacteristicNotification(characteristic, true)) { fail("notify_failed"); return }
            val descriptor = characteristic.getDescriptor(CCCD)
                ?: return fail("notify_descriptor_missing")
            val cccdValue = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                value.writeDescriptor(descriptor, cccdValue) == 0
            } else {
                descriptor.value = cccdValue
                value.writeDescriptor(descriptor)
            }
            log("notify", "phase", "accepted")
            if (!accepted) fail("notify_failed")
        } catch (_: SecurityException) { fail("permission_required") }
        catch (_: RuntimeException) { fail("notify_failed") }
    }

    private fun notifyReady(value: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
        if (closed.get() || value !== gatt || descriptor.uuid != CCCD || state != "preparing") return
        log("notify", "phase", "completed", "status", status)
        if (!active(false)) return
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("notify_failed"); return }
        val built = try { CouiSoundFrame.build(audioNo, target) } catch (_: IllegalArgumentException) { fail("invalid_payload"); return }
        chunks = CouiSoundFrame.chunks(built)
        nextChunk = 0
        progress = CouiSoundWriteProgress(chunks.size)
        phase("sending", "", 0)
        if (!active(false)) return
        writeNext()
    }

    private fun writeNext() {
        if (closed.get() || state != "sending") return
        val characteristic = write ?: return fail("write_unavailable")
        val transport = gatt ?: return fail("disconnected")
        if (nextChunk >= chunks.size) { phase("ack", "", ACK_MS); return }
        if (!active(false)) return
        val chunk = chunks[nextChunk]
        deadline = SystemClock.elapsedRealtime() + WRITE_MS
        try {
            progress?.submit()
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                transport.writeCharacteristic(characteristic, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            } else {
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                if (!characteristic.setValue(chunk)) { fail("write_failed"); return }
                if (transport.writeCharacteristic(characteristic)) 0 else -1
            }
            log("write", "phase", "accepted", "status", accepted, "index", nextChunk + 1, "bytes", chunk.size)
            if (accepted != BluetoothGatt.GATT_SUCCESS) fail("write_failed")
        } catch (_: SecurityException) { fail("permission_required") }
        catch (_: RuntimeException) { fail("write_failed") }
    }

    private fun written(value: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
        if (closed.get() || value !== gatt || characteristic !== write || state != "sending") return
        if (!active(false)) return
        if (status != BluetoothGatt.GATT_SUCCESS) { fail("write_failed"); return }
        progress?.written()
        nextChunk++
        log("write", "phase", "completed", "index", nextChunk, "total", chunks.size)
        publish()
        deadline = SystemClock.elapsedRealtime() + WRITE_MS
        if (nextChunk >= chunks.size) {
            phase("ack", "", ACK_MS)
            progress?.result()?.let { finishAcknowledgement(it) }
            return
        }
        // 抓包实测相邻两包间隔 88–90 ms；这里保持同样的节拍，避免车机缓存溢出。
        actor.postDelayed({ writeNext() }, CouiSoundFrame.CHUNK_INTERVAL_MS)
    }

    private fun changed(value: BluetoothGatt, characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (closed.get() || value !== gatt || characteristic !== notify) return
        if (state != "ack" && state != "sending") return
        if (!CouiSoundFrame.isSendSoundAck(bytes)) {
            log("ack", "phase", "ignored", "bytes", bytes.size)
            return
        }
        if (!active(false)) return
        progress?.acknowledge(CouiSoundFrame.ackResult(bytes))
        progress?.result()?.let { finishAcknowledgement(it) }
    }

    private fun finishAcknowledgement(result: Int) {
        if (state != "ack" || nextChunk != chunks.size || !active(false)) return
        log("ack", "phase", "received", "result", result)
        ackResult = result
        sendPending.set(false)
        if (result == 0) {
            // GATT 写入成功 + 车辆回执 0 才算这台车收下了这份音效；云端记账还没做。
            phase("done", "vehicle_acked", 0)
        } else {
            fail("vehicle_rejected")
        }
    }

    private fun active(scanning: Boolean): Boolean {
        if (!identity()) return false
        return try {
            if (!connectPermission() || scanning && !scanPermission()) { fail("permission_required"); return false }
            if (adapter?.isEnabled != true) { fail("bluetooth_disabled"); return false }
            if (!leased || InductiveKeyManager.transportBusy()) { fail("transport_busy"); return false }
            if (SystemClock.elapsedRealtime() >= deadline) { expire(); return false }
            current()
        } catch (_: SecurityException) { fail("permission_required"); false }
        catch (_: RuntimeException) { fail("bluetooth_unavailable"); false }
    }

    private val watch = object : Runnable {
        override fun run() {
            if (!identity()) return
            if (leased) active(state == "scanning")
            if (!closed.get()) actor.postDelayed(this, GUARD_MS)
        }
    }

    private fun expire() {
        when (state) {
            "scanning" -> {
                if (!stopScan("scan_complete")) { fail("scan_stop_failed"); return }
                release(); phase("idle", "scan_complete", 0)
            }
            "sending" -> fail("write_timeout")
            "ack" -> fail("ack_timeout")
            else -> fail(state + "_timeout")
        }
    }

    private fun stopScan(why: String = "cancelled"): Boolean {
        val held = scanner; val callback = scanCallback
        scanner = null; scanCallback = null
        if (held == null || callback == null) return true
        val stopped = try { held.stopScan(callback); true } catch (_: RuntimeException) { false }
        // Existing metadata allowlist: count=callbacks, expected=candidates, suppressedCount=unknown, result=K2.
        log("scan", "operation", "refresh", "phase", if (why == "scan_complete" && stopped) "completed" else "cancelled",
            "reason", if (stopped) why else "scan_stop_failed", "count", scanResults, "expected", devices.size,
            "suppressedCount", scanUnsupported, "result", scanK2)
        return stopped
    }

    private fun disconnect() {
        val held = gatt; gatt = null
        if (held != null) {
            runCatching { held.disconnect() }
            runCatching { held.close() }
        }
    }

    private fun release() {
        if (leased) { leased = false; InductiveKeyManager.releaseUserTransport() }
    }

    private fun fail(why: String) {
        if (closed.get()) return
        stopScan(why); disconnect(); release(); sendPending.set(false)
        phase("error", why, 0)
    }

    private fun retire(why: String) {
        if (closed.get()) return
        phase("error", why, 0); close()
    }

    override fun close() {
        synchronized(authority) { if (!closed.compareAndSet(false, true)) return }
        actor.post {
            try {
                log("close", "state", state, "reason", "session_closed")
                actor.removeCallbacks(watch); stopScan("session_closed"); disconnect()
            }
            finally {
                release(); write = null; notify = null; target = ByteArray(0); chunks = emptyList()
                sendPending.set(false); thread.quitSafely()
            }
        }
    }

    /** 不要把地址、UUID、音频字节或异常栈写进日志；这里只记状态数字。 */
    private fun log(event: String, vararg values: Any?) {
        try {
            val raw = JSONObject()
            var index = 0
            while (index + 1 < values.size) { raw.put(values[index].toString(), values[index + 1]); index += 2 }
            val metadata = BleLogMetadata.project(raw).put("seq", ++logSequence).put("retryCount", 0)
            AppLog.event(journal, "background", "Sound BLE", event, BleLogMetadata.level(event, metadata), metadata.toString())
        } catch (_: Exception) { }
    }

    private fun publish() {
        if (closed.get()) return
        try {
            val found = JSONArray()
            for (device in ranked()) found.put(JSONObject().put("name", device.name)
                .put("address", device.address).put("rssi", device.rssi))
            val value = JSONObject().put("state", state).put("reason", reason)
                .put("devices", found).put("address", address).put("name", name)
                .put("mtu", mtu).put("chunks", chunks.size).put("sentChunks", nextChunk)
                .put("audioNo", audioNo).put("ackResult", ackResult)
                .put("service", SERVICE.toString())
                .put("characteristic", write?.uuid?.toString().orEmpty())
                .put("notify", notify?.uuid?.toString().orEmpty())
            if (!closed.get()) listener(value)
        } catch (_: Exception) { close() }
    }

    private fun ranked(): List<Device> = devices.values.sortedWith(
        compareBy<Device> { if (it.kind == CouiControllerProtocol.DeviceKind.K1) 0 else 1 }
            .thenByDescending { it.rssi }
            .thenBy { it.address },
    )

    private class Device(val name: String, val address: String, val rssi: Int,
                         val kind: CouiControllerProtocol.DeviceKind)
}
