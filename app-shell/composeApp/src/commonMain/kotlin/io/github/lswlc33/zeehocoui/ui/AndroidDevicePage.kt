package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** One shared device tree, with identity-scoped cloud operations and an optional native host. */
@Composable
public fun AndroidDevicePage(
    route: String,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    state: AppState? = null,
    repository: AppRepository? = null,
) {
    val observed = repository?.state?.collectAsState()?.value ?: state
    val identity = runCatching { repository?.captureFeatureIdentity() }.getOrNull()
        ?.takeIf { androidDeviceIdentityAvailable(observed, it) }
    val port = LocalDeviceHostPort.current
    key(route, identity, observed?.accountEpoch, observed?.vehicleEpoch, observed?.currentAccountId,
        observed?.selectedVehicleAccountId, observed?.selectedVin) {
        val cloud = remember(repository, identity) { if (repository != null && identity != null) AndroidDeviceCloudHandle(repository, identity) else null }
        val host = remember(port, identity) { if (identity != null) port?.open(identity, route) else null }
        DisposableEffect(cloud, host) { onDispose { cloud?.close(); host?.close() } }
        CompositionLocalProvider(LocalAndroidDeviceCloud provides cloud, LocalDeviceHostSession provides host) {
            when (route) {
                "controller" -> AndroidDeviceControllerPage(observed, onBack, modifier)
                "external_devices" -> AndroidDeviceExternalPage(onBack, modifier)
                "inductive" -> AndroidDeviceInductivePage(observed, onBack, modifier)
                "gauge" -> AndroidDeviceGaugePage(observed, onBack, onOpen, modifier)
                "gauge_settings" -> AndroidDeviceGaugeSettingsPage(onBack, onOpen, modifier)
                "vehicle_share" -> AndroidDeviceSharePage(observed, onBack, modifier)
                "vehicle_nfc" -> AndroidDeviceNfcPage(observed, onBack, modifier)
                "ota" -> AndroidDeviceFirmwarePage(onBack, onOpen, modifier, observed)
                "ota_push" -> AndroidDeviceOtaPushPage(onBack, onOpen, modifier, observed)
                // 2026-12-09：「仅推包」设置页已下线；旧路由或旧深链统一回到推送页。
                "ota_settings" -> AndroidDeviceOtaPushPage(onBack, onOpen, modifier, observed)
                "tire" -> AndroidDeviceTirePage(observed, onBack, modifier)
                else -> error("Unsupported Android device page: $route")
            }
        }
    }
}

internal class DevicePageFeedback(
    val snackbar: SnackbarHostState,
    val notice: (String) -> Unit,
    val host: (DeviceHostAction, Map<String, String>) -> Unit,
)

internal fun deviceNotice(code: String) = when (code) {
    "DEVICE_SAVED" -> Res.string.device_wiring_saved
    "DEVICE_LEARNED" -> Res.string.device_wiring_learn_complete
    "DEVICE_NAME_FAILED" -> Res.string.device_wiring_learn_name_failed
    "DEVICE_LEARN_TIMEOUT" -> Res.string.device_wiring_learn_timeout
    "DEVICE_LEARN_FAILED" -> Res.string.device_wiring_learn_failed
    "DEVICE_EXIT_FAILED" -> Res.string.device_wiring_exit_failed
    "CANCELLED" -> Res.string.device_wiring_learn_cancelled
    "DEVICE_INVALID_PHONE" -> Res.string.device_wiring_phone_invalid
    "DEVICE_OWNER_REQUIRED", "NO_ACCOUNT", "NO_VEHICLE", "VEHICLE_OWNER_MISSING", "VEHICLE_VERIFICATION_REQUIRED" -> Res.string.device_wiring_owner_required
    "DEVICE_BUSY" -> Res.string.device_wiring_busy
    "DEVICE_MODEL_UNSUPPORTED" -> Res.string.device_wiring_model_unsupported
    "DEVICE_NOT_CONNECTED" -> Res.string.device_wiring_disconnected
    "DEVICE_PACKAGE_INVALID" -> Res.string.device_wiring_package_failed
    "DEVICE_FILE_TOO_LARGE" -> Res.string.device_wiring_file_large
    "HOST_REQUIRED" -> Res.string.device_wiring_host_required
    "PERMISSION_REQUIRED" -> Res.string.device_wiring_permission
    "BLUETOOTH_REQUIRED" -> Res.string.device_wiring_bluetooth
    "LOCATION_REQUIRED" -> Res.string.device_wiring_location
    "STALE_RESULT", "STALE" -> Res.string.device_wiring_stale
    "PAIR_REQUEST_STARTED" -> Res.string.device_wiring_pair_started
    "CONTROLLER_SENT" -> Res.string.device_wiring_controller_sent
    else -> Res.string.device_wiring_failed
}

@Composable
internal fun deviceHostSnapshot(): DeviceHostSnapshot =
    LocalDeviceHostSession.current?.state?.collectAsState()?.value ?: DeviceHostSnapshot()

@Composable
internal fun rememberDevicePageFeedback(): DevicePageFeedback {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val host = LocalDeviceHostSession.current
    return remember(snackbar, scope, host) {
        fun notice(code: String) { scope.launch { snackbar.showSnackbar(getString(deviceNotice(code))) } }
        DevicePageFeedback(snackbar, ::notice) { action, params ->
            scope.launch {
                try {
                    val result = host?.perform(DeviceHostCommand(action, params)) ?: DeviceHostResult("HOST_REQUIRED")
                    if (result.code.isNotBlank()) notice(result.code)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { notice((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED") }
            }
        }
    }
}

internal fun androidDeviceIdentityAvailable(state: AppState?, identity: AppFeatureIdentity?): Boolean {
    state ?: return false
    identity ?: return false
    val account = state.account ?: return false
    val vehicle = state.vehicle ?: return false
    val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return false
    return state.accountsLoaded && listOf(account.id, account.token, account.userid, owner.id, owner.token, owner.userid, vehicle.vin).all { it.isNotBlank() } &&
        identity.accountId == account.id && identity.ownerAccountId == owner.id && identity.vin == vehicle.vin &&
        identity.accountEpoch == state.accountEpoch && identity.vehicleEpoch == state.vehicleEpoch
}

internal fun deviceConnectionNotice(state: String, reason: String = "") = when {
    reason in setOf("permission_required", "PERMISSION") -> Res.string.device_wiring_permission
    reason in setOf("bluetooth_unavailable", "bluetooth_disabled", "BLUETOOTH_OFF") -> Res.string.device_wiring_bluetooth
    reason in setOf("LOCATION_OFF", "location_disabled") -> Res.string.device_wiring_location
    reason == "selection_required" -> Res.string.device_wiring_selection
    reason in setOf("owner_not_verified", "read_only", "owner_required") -> Res.string.device_wiring_owner_required
    state in setOf("stale_session", "STALE_RESULT") -> Res.string.device_wiring_stale
    state in setOf("ready", "done", "live", "connected") -> Res.string.device_wiring_ready
    state in setOf("error", "failed") -> Res.string.device_wiring_failed
    state in setOf("refreshing", "scanning", "connecting", "discovering", "writing", "reconnecting", "authenticating", "registering") -> Res.string.device_wiring_busy
    state in setOf("expired", "awaiting_sample", "unconfirmed") -> Res.string.device_wiring_waiting_sample
    else -> Res.string.device_wiring_disconnected
}
