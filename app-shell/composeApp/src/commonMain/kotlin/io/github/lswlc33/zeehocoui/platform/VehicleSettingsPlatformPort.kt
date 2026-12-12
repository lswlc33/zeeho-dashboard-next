package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsIdentity
import kotlinx.coroutines.flow.StateFlow

/** Platform services only. The settings rows, editors and confirmations stay in commonMain. */
public interface VehicleSettingsPlatformPort {
    /** Opening a session has no permission, network or vehicle-write effects. */
    public fun open(identity: VehicleSettingsIdentity, model: String, isCurrent: () -> Boolean): VehicleSettingsPlatformSession
}

public val LocalVehicleSettingsPlatformPort = staticCompositionLocalOf<VehicleSettingsPlatformPort?> { null }
public val LocalVehicleSettingsPlatformReadback = staticCompositionLocalOf { VehicleSettingsPlatformSnapshot() }
public val LocalVehicleSettingsBatteryReadback = staticCompositionLocalOf<kotlinx.serialization.json.JsonObject?> { null }

public interface VehicleSettingsPlatformSession {
    public val identity: VehicleSettingsIdentity
    public val state: StateFlow<VehicleSettingsPlatformSnapshot>
    /** Called by the visible page's coroutine; cancellation is never converted to success. */
    public suspend fun refresh()
    public suspend fun refreshMeterBattery()
    public suspend fun setLocal(key: String, value: String, isCurrent: () -> Boolean): Boolean
    public suspend fun saveTireBands(expected: VehicleSettingsTireDraft, bands: Map<String, VehicleSettingsPressureBand>): VehicleSettingsPlatformResult
    public suspend fun saveMeterBattery(expected: VehicleSettingsMeterBattery, volts: Int?, ampHours: Int?, restoreOem: Boolean = false): VehicleSettingsPlatformResult
    /** Revoke late publications and close any socket immediately. */
    public fun close()
}

public data class VehicleSettingsPressureBand(val low: Double, val high: Double)
public data class VehicleSettingsTireSetting(
    val sensorId: String, val position: Int, val band: VehicleSettingsPressureBand,
    val minimum: Double, val maximum: Double,
)

/** The revision identifies a native service draft; callers cannot manufacture a usable native draft. */
public data class VehicleSettingsTireDraft(
    val identity: VehicleSettingsIdentity, val revision: String, val settings: List<VehicleSettingsTireSetting>,
)

/** Instrument reply and connection evidence, never a local default or an inferred battery capacity. */
public data class VehicleSettingsMeterBattery(
    val version: String, val encoded: String, val volts: Int, val ampHours: Int,
    val oem: Boolean, val connectionRevision: String,
)

public enum class VehicleSettingsPlatformResult {
    Saved, Restored, Invalid, Stale, ReadOnly, ReadFailed, Changed, Rejected, Unverified, Partial,
}

public data class VehicleSettingsPlatformSnapshot(
    val identity: VehicleSettingsIdentity = VehicleSettingsIdentity(),
    val local: Map<String, String> = emptyMap(),
    val localPreferencesSupported: Boolean = false,
    /** Local read may retain the last value for display, but it is not writable until a fresh read succeeds. */
    val localReadFailed: Boolean = false,
    val seatEditable: Boolean = false,
    val tires: VehicleSettingsTireDraft? = null,
    val tireLoading: Boolean = false,
    val tireResult: VehicleSettingsPlatformResult? = null,
    val meterBattery: VehicleSettingsMeterBattery? = null,
    val saving: Boolean = false,
) {
    public fun currentFor(identity: VehicleSettingsIdentity): VehicleSettingsPlatformSnapshot =
        if (this.identity == identity) this else VehicleSettingsPlatformSnapshot(identity = identity)
}
