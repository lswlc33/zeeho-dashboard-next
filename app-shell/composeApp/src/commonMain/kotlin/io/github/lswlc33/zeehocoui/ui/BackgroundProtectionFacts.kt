package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Independent readback facts. Neither permission nor a live supervisor proves a successful sync. */
internal data class BackgroundProtectionFacts(
    val enabled: Boolean? = null,
    val running: Boolean? = null,
    val foreground: Boolean? = null,
    val configured: Boolean? = null,
    val scheduled: Boolean? = null,
    val scheduledReadError: Boolean = false,
    val batteryIgnoring: Boolean? = null,
    val notificationsAllowed: Boolean? = null,
    val serviceNotificationsAllowed: Boolean? = null,
    val overlayEnabled: Boolean? = null,
    val overlayGranted: Boolean? = null,
    val overlayAttached: Boolean? = null,
    val overlayState: String = "",
    val rootReadError: Boolean = false,
    val rootGranted: Boolean? = null,
    val supervisorConnected: Boolean? = null,
    val rootWatching: Boolean? = null,
    val rootCoolingDown: Boolean? = null,
    val rootState: String = "",
    val rootReason: String = "",
    val heartbeat: Long? = null,
    val lastSuccess: Long? = null,
    val observedAt: Long? = null,
    val retrying: Long? = null,
    val authenticationRequired: Long? = null,
) {
    val syncState: BackgroundSyncState
        get() = when {
            enabled == null || running == null -> BackgroundSyncState.Unknown
            !enabled && running -> BackgroundSyncState.DisabledServiceRunning
            !enabled -> BackgroundSyncState.Disabled
            configured == false -> BackgroundSyncState.NeedsAccount
            running -> BackgroundSyncState.EnabledServiceRunning
            else -> BackgroundSyncState.EnabledServiceStopped
        }

    // Already selected optional features remain manageable after daily sync is switched off.
    val showOverlay: Boolean get() = overlayEnabled == true || enabled == true && configured == true && running == false
    val showBattery: Boolean get() = enabled == true && batteryIgnoring != true
    val showNotifications: Boolean get() = enabled == true &&
        (notificationsAllowed != true || serviceNotificationsAllowed != true)
    val showSystemHelp: Boolean get() = enabled == true && configured == true &&
        (running == false || scheduled == false)
    val showSystemItems: Boolean get() = showOverlay || showBattery || showNotifications || showSystemHelp
    val canRetryService: Boolean get() = enabled == true && configured == true &&
        (running == false || foreground == false || scheduled == false)
    val needsAccount: Boolean get() = enabled == true && configured == false || (authenticationRequired ?: 0) > 0

    val rootSummary: BackgroundRootState
        get() = when {
            rootReadError -> BackgroundRootState.ReadError
            rootState == "checking" -> BackgroundRootState.Checking
            rootGranted == null -> BackgroundRootState.Unknown
            !rootGranted -> BackgroundRootState.NotGranted
            supervisorConnected != true -> BackgroundRootState.Disconnected
            rootCoolingDown == true -> BackgroundRootState.CoolingDown
            rootWatching == true -> BackgroundRootState.Watching
            rootWatching == false -> BackgroundRootState.Paused
            else -> BackgroundRootState.Unknown
        }
}

internal enum class BackgroundSyncState {
    Unknown, Disabled, DisabledServiceRunning, NeedsAccount, EnabledServiceRunning, EnabledServiceStopped,
}

internal enum class BackgroundRootState { Unknown, ReadError, Checking, NotGranted, Disconnected, CoolingDown, Watching, Paused }

internal fun backgroundProtectionFacts(data: JsonObject): BackgroundProtectionFacts {
    val root = data["root"] as? JsonObject ?: JsonObject(emptyMap())
    return BackgroundProtectionFacts(
        enabled = data.factFlag("background"), running = data.factFlag("running"),
        foreground = data.factFlag("foreground"), configured = data.factFlag("configured"),
        scheduled = data.factFlag("scheduled"), scheduledReadError = data.factFlag("scheduleReadError") == true,
        batteryIgnoring = data.factFlag("batteryIgnoring"),
        notificationsAllowed = data.factFlag("notificationsAllowed"),
        serviceNotificationsAllowed = data.factFlag("serviceNotificationsAllowed"),
        overlayEnabled = data.factFlag("overlay"), overlayGranted = data.factFlag("overlayGranted"),
        overlayAttached = data.factFlag("overlayAttached"), overlayState = data.factText("overlayState"),
        rootReadError = data.factFlag("rootReadError") == true,
        rootGranted = root.factFlag("rootGranted"), supervisorConnected = root.factFlag("running"),
        rootWatching = root.factFlag("active"), rootCoolingDown = root.factFlag("coolingDown"),
        rootState = root.factText("state"), rootReason = root.factText("reason"),
        heartbeat = data.factLong("heartbeat"), lastSuccess = data.factLong("lastSuccess"),
        observedAt = data.factLong("observedAt"), retrying = data.factLong("retrying"),
        authenticationRequired = data.factLong("auth"),
    )
}

private fun JsonObject.factFlag(key: String): Boolean? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
private fun JsonObject.factLong(key: String): Long? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }
private fun JsonObject.factText(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
