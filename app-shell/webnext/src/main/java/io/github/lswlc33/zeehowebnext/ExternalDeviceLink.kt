package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.os.Build
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** One main-thread transport per account/owner/vehicle generation, independent of navigation. */
internal class ExternalDeviceLink(
    private val app: Context,
    private val repository: AppRepository,
    val identity: AppFeatureIdentity,
    private var foreground: Boolean,
    private val onClosed: (ExternalDeviceLink) -> Unit,
) {
    private val account = repository.state.value.account
    private val owner = repository.state.value.accounts.firstOrNull { it.id == identity.ownerAccountId }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(DeviceExternalSnapshot())
    val state = mutable.asStateFlow()
    private var controller: ExternalDeviceController? = null
    private var closed = false

    init {
        scope.launch { repository.state.collect { if (!current()) close() } }
    }

    fun current(): Boolean {
        val now = repository.state.value
        val vehicle = now.vehicle ?: return false
        val active = now.account ?: return false
        val selected = now.accounts.firstOrNull { it.id == identity.ownerAccountId } ?: return false
        return !closed && repository.featureIdentityCurrent(identity) && !vehicle.retained && !vehicle.stale &&
            identity.accountId !in now.failedAccountIds && identity.ownerAccountId !in now.failedAccountIds &&
            active.token.isNotBlank() && active.userid.isNotBlank() && active.token == account?.token && active.userid == account?.userid &&
            selected.token.isNotBlank() && selected.userid.isNotBlank() && selected.token == owner?.token && selected.userid == owner?.userid
    }

    fun fromHome() {
        if (!current() || !foreground) return
        // No Bluetooth listener or polling loop for a garage without a remembered accessory.
        if (controller == null && ExternalDeviceStore(app, externalVehicleSlot(identity.vin)).read() == null) return
        transport().enableRememberedReconnect()
    }

    fun transport(): ExternalDeviceController {
        if (!current()) throw AppFailure("STALE_RESULT")
        controller?.let { return it }
        val held = ExternalDeviceController(app, identity.vin, reconnectEnabled = false, ownerCurrent = ::current)
        controller = held
        scope.launch {
            held.state.collect { value ->
                if (current()) mutable.value = project(value)
            }
        }
        held.setForeground(foreground)
        return held
    }

    fun endDiscovery() { controller?.setPageVisible(false) }

    fun foreground(value: Boolean) {
        foreground = value
        controller?.setForeground(value)
    }

    fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        controller?.close()
        controller = null
        mutable.value = DeviceExternalSnapshot()
        onClosed(this)
    }

    private fun project(value: ExternalDevicesState): DeviceExternalSnapshot {
        val valid = value.telemetryDevice != null && foreground
        val reading = value.reading.takeIf { valid }
        return DeviceExternalSnapshot(
            devices = value.devices.map { DeviceExternalDevice(it.id, it.name, DeviceExternalFamily.valueOf(it.family.name), it.rssi) },
            remembered = value.remembered?.let { DeviceExternalDevice(it.id, it.name, DeviceExternalFamily.valueOf(it.family.name)) },
            connected = valid, scanning = value.scanning,
            busy = value.connection in setOf(ExternalConnectionState.CONNECTING, ExternalConnectionState.DISCOVERING, ExternalConnectionState.SUBSCRIBING),
            permissionGranted = value.permissionGranted, bluetoothEnabled = value.bluetoothEnabled, locationEnabled = value.locationEnabled,
            voltage = reading?.voltage, current = reading?.current, power = reading?.power,
            deltaVoltage = reading?.deltaVoltage, temperature = reading?.temperature, chargeState = reading?.chargeState?.name.orEmpty(),
            error = value.error?.name.orEmpty(),
            telemetryDevice = value.telemetryDevice?.takeIf { valid }?.let { DeviceExternalDevice(it.id, it.name, DeviceExternalFamily.valueOf(it.family.name)) },
            connection = value.connection.name, vehicleAvailable = value.vehicleAvailable, bluetoothSupported = value.bluetoothSupported,
            locationRequired = Build.VERSION.SDK_INT < 31, stale = value.stale,
            lastDataAtMs = value.lastDataAtMs, lastDataLabel = if (value.lastDataAtMs > 0) java.text.SimpleDateFormat(
                "HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(value.lastDataAtMs)) else "")
    }
}
