package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppState

/** In-memory host event only. Never serialize this object into an Intent, saved state, or storage. */
public enum class AppHostRequestKind { OpenRoute, MonitorVehicle, MonitorMessage, ShortcutControl }

/** Independent account and vehicle generations; contains no credentials or notification proof. */
public data class AppHostRequestIdentity(
    val accountId: String,
    val ownerAccountId: String,
    val vin: String,
    val accountEpoch: Long,
    val vehicleEpoch: Long,
) {
    public fun matches(state: AppState): Boolean = state.accountsLoaded &&
        accountId == state.currentAccountId && ownerAccountId == state.selectedVehicleAccountId &&
        vin == state.selectedVin && accountEpoch == state.accountEpoch && vehicleEpoch == state.vehicleEpoch
    override fun toString(): String = "AppHostRequestIdentity(redacted)"
}

/** A request to navigate or show explicit confirmation, never authority to dispatch a vehicle write.
 * id refers to the Android bridge's one-use, process-local proof/credential binding.
 * The host must dismiss it on pause and recheck the bridge immediately before accepting an action. */
public data class PendingHostRequest(
    val id: String,
    val kind: AppHostRequestKind,
    val route: String = "",
    val command: String = "",
    val identity: AppHostRequestIdentity? = null,
    val openLiveCharge: Boolean = false,
    val title: String = "",
    val body: String = "",
) {
    override fun toString(): String = "PendingHostRequest(kind=$kind,redacted)"
}
