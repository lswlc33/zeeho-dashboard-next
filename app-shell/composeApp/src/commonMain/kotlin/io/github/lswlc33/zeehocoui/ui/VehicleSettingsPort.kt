package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Independent account and vehicle identities. Credentials remain opaque platform receipts. */
data class VehicleSettingsIdentity(
    val accountId: String = "",
    val ownerId: String = "",
    val vin: String = "",
    val accountEpoch: Long = 0,
    val vehicleEpoch: Long = 0,
    val accountRevision: String = "",
    val ownerRevision: String = "",
)

data class VehicleSettingsState(
    val identity: VehicleSettingsIdentity = VehicleSettingsIdentity(),
    val model: String = "",
    val shared: Boolean = false,
    val demo: Boolean = false,
    val accountsLoaded: Boolean = false,
    val preview: Boolean = false,
    val noVehicleConfirmed: Boolean = false,
    val battery: JsonObject? = null,
    val local: Map<String, String> = emptyMap(),
    val platform: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot = io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot(),
)

data class VehicleSettingsReply(
    val ok: Boolean,
    val data: JsonElement? = null,
    val message: String = "",
    val auth: Boolean = false,
)

/** A receipt is captured before confirmation and validated again before every send. */
interface VehicleSettingsReceipt

interface VehicleSettingsPort {
    val state: StateFlow<VehicleSettingsState>
    /** Last successful read for this exact identity; may be shown while an expired read refreshes. */
    fun cachedRead(identity: VehicleSettingsIdentity): VehicleSettingsRead? = null
    fun cachedPlatformReadback(identity: VehicleSettingsIdentity): io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot = state.value.platform.currentFor(identity)
    fun cachePlatformReadback(snapshot: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot) {}
    suspend fun read(identity: VehicleSettingsIdentity, force: Boolean = false): VehicleSettingsRead =
        CouiVehicleSettingsLoader.load { action, values -> call(action, identity, null, values) }
    fun attachPlatform(session: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSession) {}
    fun detachPlatform(session: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSession) {}
    suspend fun captureReceipt(identity: VehicleSettingsIdentity): VehicleSettingsReceipt?
    fun validReceipt(identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt): Boolean
    suspend fun call(
        action: String,
        identity: VehicleSettingsIdentity,
        receipt: VehicleSettingsReceipt?,
        values: Map<String, String> = emptyMap(),
        body: JsonObject? = null,
        isCurrent: () -> Boolean = { state.value.identity == identity },
    ): VehicleSettingsReply
    fun open(destination: String, focus: String? = null)
    suspend fun setLocal(key: String, value: String, identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt): Boolean
    /** Native-only editors (instrument socket, local permissions) remain explicit platform actions. */
    fun openPlatformEntry(id: String): Boolean = false
}


