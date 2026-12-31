package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow

/** Reflection exists only in isolated sources; no fake transport or protocol connection is used. */
object ExternalDeviceUiFixtures {
    private const val PREFS = "coui_external_device_v1"
    private fun field(name: String) = ExternalDeviceController::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun onMain() = check(Looper.myLooper() == Looper.getMainLooper())

    fun requireIsolated(context: Context) {
        check(BuildConfig.DEBUG && context.packageName.endsWith(".externalprobe"))
        check(ExternalDeviceController.missingPermissions(context).isNotEmpty()) {
            "Probe refuses to run with BLE/location permissions; use the isolated manifest"
        }
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.isEmpty()) {
            "Probe requires an empty isolated external-device store; no data is deleted automatically"
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(controller: ExternalDeviceController) = field("mutableState").get(controller) as MutableStateFlow<ExternalDevicesState>

    fun previewState() = ExternalDevicesState(
        connection = ExternalConnectionState.CONNECTED,
        // Explicit synthetic display proof only; no controller/transport connection is created.
        activeDevice = ExternalRememberedDevice("synthetic://external-ui/preview", "Synthetic preview", ExternalFamily.ANT),
        connectedDevice = ExternalRememberedDevice("synthetic://external-ui/preview", "Synthetic preview", ExternalFamily.ANT),
        discoveredDevice = ExternalScanDevice("synthetic://external-ui/preview", "Synthetic preview", -50),
        permissionGranted = true, bluetoothEnabled = true,
        reading = ExternalReading(voltage = 76.8, current = 4.2, power = 322.56,
            deltaVoltage = 0.018, temperature = 29.5, chargeState = ExternalChargeState.DISCHARGING),
        lastDataAtMs = 1_800_000_000_000L,
    )

    fun injectList(controller: ExternalDeviceController, context: Context) {
        onMain()
        check(!field("foreground").getBoolean(controller))
        assertNoRadio(controller)
        // Invalid Bluetooth addresses add another barrier against accidental connection.
        state(controller).value = ExternalDevicesState(
            devices = listOf(
                ExternalScanDevice("synthetic://external-ui/one", context.getString(R.string.external_probe_device_name), -48),
                ExternalScanDevice("synthetic://external-ui/two", context.getString(R.string.external_probe_device_other), -72,
                    family = ExternalFamily.YADI),
            ),
            permissionGranted = false, bluetoothEnabled = false, bluetoothSupported = true,
        )
        check(!field("foreground").getBoolean(controller))
    }

    fun assertNoRadio(controller: ExternalDeviceController) {
        onMain()
        check(field("gatt").get(controller) == null) { "Unexpected GATT instance" }
        check(field("scanCallback").get(controller) == null) { "Unexpected scanner" }
        check(field("connectionJob").get(controller) == null) { "Unexpected connection job" }
        check(!controller.state.value.scanning)
    }

    /** Main-thread contract checks against the real controller, without any connection call. */
    fun controllerChecks(context: Context): List<String> {
        onMain()
        requireIsolated(context)
        val checks = mutableListOf<String>()
        val controller = ExternalDeviceController(context, "SYNTHETIC-EXTERNAL-UI-VIN") { true }
        try {
            check(controller.state.value.remembered == null && controller.state.value.reading == ExternalReading())
            checks += "initial_empty_store_and_reading"
            val now = SystemClock.elapsedRealtime().coerceAtLeast(20_000L)
            state(controller).value = previewState()
            field("lastLiveAt").setLong(controller, now - 16_001L)
            val times = field("metricTimes").get(controller) as LongArray
            times.fill(now - 16_001L)
            times[3] = now
            times[4] = now
            val expire = ExternalDeviceController::class.java.getDeclaredMethod("expireMetrics", java.lang.Long.TYPE)
                .apply { isAccessible = true }
            expire.invoke(controller, now)
            val expired = controller.state.value
            check(expired.reading.voltage == null && expired.reading.current == null && expired.reading.power == null)
            check(expired.reading.chargeState == null && expired.reading.deltaVoltage == 0.018 && expired.reading.temperature == 29.5)
            check(expired.stale)
            checks += "selective_expiry_keeps_fresh_delta_temperature_and_marks_stale"
            state(controller).value = previewState().copy(stale = true,
                activeDevice = ExternalRememberedDevice("synthetic://external-ui/reset", "Synthetic reset fixture", ExternalFamily.ANT))
            field("lastLiveAt").setLong(controller, now)
            field("waitingSince").setLong(controller, now)
            (field("metricTimes").get(controller) as LongArray).fill(now)
            controller.disconnect()
            val cleared = controller.state.value
            check(cleared.connection == ExternalConnectionState.DISCONNECTED)
            check(cleared.reading == ExternalReading() && cleared.activeDevice == null)
            check(cleared.lastDataAtMs == 0L && !cleared.stale && cleared.error == null)
            check(field("lastLiveAt").getLong(controller) == 0L && field("waitingSince").getLong(controller) == 0L)
            check((field("metricTimes").get(controller) as LongArray).all { it == 0L })
            checks += "disconnect_clears_all_six_metrics_timestamps_and_stale"
            ExternalDeviceController::class.java.getDeclaredMethod("expireMetrics", java.lang.Long.TYPE)
                .apply { isAccessible = true }.invoke(controller, now + 16_001L)
            check(controller.state.value.reading == ExternalReading() && !controller.state.value.stale)
            checks += "expiry_after_disconnect_does_not_restore_stale"
            // A remembered candidate lives in memory only; manual disconnect must stay disconnected.
            state(controller).value = controller.state.value.copy(remembered =
                ExternalRememberedDevice("synthetic://external-ui/manual", "Synthetic manual fixture", ExternalFamily.ANT))
            controller.refreshEnvironment()
            controller.setForeground(true)
            check(controller.state.value.connection == ExternalConnectionState.DISCONNECTED)
            check(field("manuallyDisconnected").getBoolean(controller) && field("reconnectAt").getLong(controller) == 0L)
            assertNoRadio(controller)
            controller.setForeground(false)
            checks += "manual_disconnect_refresh_foreground_no_reconnect_without_permissions"
            controller.close()
            controller.close()
            check(field("closed").getBoolean(controller))
            assertNoRadio(controller)
            checks += "close_is_idempotent"
            requireIsolated(context)
            return checks
        } finally {
            controller.close()
        }
    }
}
