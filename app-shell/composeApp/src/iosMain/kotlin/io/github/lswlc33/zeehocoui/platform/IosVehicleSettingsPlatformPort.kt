package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import platform.Foundation.NSUserDefaults

/**
 * Pure local preference store for iOS vehicle settings (seat visibility & CK key mode).
 * Backed by NSUserDefaults keyed by normalized VIN so local-only settings never depend
 * on vehicle network replies or get disabled on iOS.
 */
public class IosVehicleSettingsPlatformPort : VehicleSettingsPlatformPort {
    override fun open(
        identity: VehicleSettingsIdentity,
        model: String,
        isCurrent: () -> Boolean,
    ): VehicleSettingsPlatformSession = IosVehicleSettingsPlatformSession(identity, isCurrent)
}

private class IosVehicleSettingsPlatformSession(
    override val identity: VehicleSettingsIdentity,
    private val isCurrent: () -> Boolean,
) : VehicleSettingsPlatformSession {
    private val defaults = NSUserDefaults.standardUserDefaults
    private var closed = false

    private val mutable = MutableStateFlow(
        VehicleSettingsPlatformSnapshot(
            identity = identity,
            local = readLocalValues(),
            localPreferencesSupported = true,
            localReadFailed = false,
            seatEditable = true,
        )
    )
    override val state: StateFlow<VehicleSettingsPlatformSnapshot> = mutable.asStateFlow()

    private fun normalizedVin(): String = identity.vin.trim().uppercase()

    private fun seatKey(): String = "zeehocoui.local.seat_visibility.v1." + normalizedVin()

    private fun ckModeKey(): String = "zeehocoui.local.ck_mode.v1." + normalizedVin()

    private fun readSeatVisibility(): String {
        if (normalizedVin().isEmpty()) return CouiVehicleSettingPolicy.SeatVisibility.ShowAll.key
        val raw = defaults.stringForKey(seatKey()).orEmpty()
        return CouiVehicleSettingPolicy.SeatVisibility.entries
            .firstOrNull { it.key == raw }?.key
            ?: CouiVehicleSettingPolicy.SeatVisibility.ShowAll.key
    }

    private fun readCkMode(): String {
        if (normalizedVin().isEmpty()) return CouiVehicleSettingPolicy.CkMode.Independent.key
        val raw = defaults.stringForKey(ckModeKey()).orEmpty()
        return CouiVehicleSettingPolicy.CkMode.entries
            .firstOrNull { it.key == raw }?.key
            ?: CouiVehicleSettingPolicy.CkMode.Independent.key
    }

    private fun readLocalValues(): Map<String, String> = mapOf(
        "local-seat-visibility" to readSeatVisibility(),
        "ck_mode" to readCkMode(),
    )

    override suspend fun refresh() {
        if (closed || !isCurrent()) return
        val values = readLocalValues()
        if (closed || !isCurrent()) return
        mutable.update {
            it.copy(
                identity = identity,
                local = values,
                localPreferencesSupported = true,
                localReadFailed = false,
                seatEditable = true,
            )
        }
    }

    override suspend fun refreshMeterBattery() {
        if (closed || !isCurrent()) return
        val reply = IosMeterNetworkClient.exchangeText("192.168.0.1", IosMeterNetworkClient.DEFAULT_OTA_PORT, "BATTERY_GET")
        if (!reply.ok || closed || !isCurrent()) return
        val parts = reply.text.split(",", " ").mapNotNull { it.trim().toIntOrNull() }
        if (parts.size >= 2) {
            mutable.update { snap ->
                snap.copy(
                    meterBattery = VehicleSettingsMeterBattery(
                        version = "ios-lan",
                        encoded = reply.text.take(64),
                        volts = parts[0],
                        ampHours = parts[1],
                        oem = false,
                        connectionRevision = "ios-lan-1",
                    ),
                )
            }
        }
    }

    override suspend fun setLocal(key: String, value: String, isCurrent: () -> Boolean): Boolean {
        if (closed || !this.isCurrent() || !isCurrent() || normalizedVin().isEmpty()) return false
        val valid = when (key) {
            "local-seat-visibility" -> CouiVehicleSettingPolicy.SeatVisibility.entries.any { it.key == value }
            "ck_mode" -> CouiVehicleSettingPolicy.CkMode.entries.any { it.key == value }
            else -> false
        }
        if (!valid) return false
        val prefKey = if (key == "local-seat-visibility") seatKey() else ckModeKey()
        defaults.setObject(value, forKey = prefKey)
        defaults.synchronize()
        val values = readLocalValues()
        if (closed || !this.isCurrent() || !isCurrent()) return false
        mutable.update {
            it.copy(
                identity = identity,
                local = values,
                localPreferencesSupported = true,
                localReadFailed = false,
                seatEditable = true,
            )
        }
        return values[key] == value
    }

    override suspend fun saveTireBands(
        expected: VehicleSettingsTireDraft,
        bands: Map<String, VehicleSettingsPressureBand>,
    ): VehicleSettingsPlatformResult = VehicleSettingsPlatformResult.ReadOnly

    override suspend fun saveMeterBattery(
        expected: VehicleSettingsMeterBattery,
        volts: Int?,
        ampHours: Int?,
        restoreOem: Boolean,
    ): VehicleSettingsPlatformResult {
        if (closed || !isCurrent()) return VehicleSettingsPlatformResult.Stale
        val cmd = if (restoreOem) "BATTERY_RESTORE" else "BATTERY_SET " + (volts ?: expected.volts) + " " + (ampHours ?: expected.ampHours)
        val reply = IosMeterNetworkClient.exchangeText("192.168.0.1", IosMeterNetworkClient.DEFAULT_OTA_PORT, cmd)
        return when {
            !reply.ok -> VehicleSettingsPlatformResult.ReadFailed
            restoreOem -> VehicleSettingsPlatformResult.Restored
            else -> VehicleSettingsPlatformResult.Saved
        }
    }

    override fun close() {
        closed = true
    }
}
