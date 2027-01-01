package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.SnackbarDuration
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.*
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
    searchFocus: String? = null,
) {
    val observed = repository?.state?.collectAsState()?.value ?: state
    val identity = runCatching { repository?.captureFeatureIdentity() }.getOrNull()
        ?.takeIf { androidDeviceIdentityAvailable(observed, it) }
    if (route == "app_center" && (observed == null || identity == null ||
            !LocalAppHostCapabilities.current.allowsRoute(route) || !usesWsFirmware(observed, repository))) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val port = LocalDeviceHostPort.current
    key(route, identity, observed?.accountEpoch, observed?.vehicleEpoch, observed?.currentAccountId,
        observed?.selectedVehicleAccountId, observed?.selectedVin) {
        val cloud = remember(repository, identity) { if (repository != null && identity != null) AndroidDeviceCloudHandle(repository, identity) else null }
        val host = remember(port, identity) { if (identity != null && route !in setOf("ota", "ota_settings")) port?.open(identity, route) else null }
        DisposableEffect(cloud, host) { onDispose { cloud?.close(); host?.close() } }
        CompositionLocalProvider(LocalAndroidDeviceCloud provides cloud, LocalDeviceHostSession provides host) {
            when (route) {
                "controller" -> AndroidDeviceControllerPage(observed, onBack, modifier, searchFocus)
                "external_devices" -> AndroidDeviceExternalPage(onBack, modifier, searchFocus)
                "inductive" -> AndroidDeviceInductivePage(observed, onBack, modifier, searchFocus in setOf("inductive-unlock", "inductive-pair"))
                "inductive3" -> AndroidDeviceInductive3Page(observed, onBack, modifier, searchFocus in setOf("inductive-unlock-3", "inductive3-pair"))
                "gauge" -> AndroidDeviceGaugePage(observed, onBack, onOpen, modifier)
                "gauge_settings" -> AndroidDeviceGaugeSettingsPage(onBack, onOpen, modifier)
                "vehicle_share" -> AndroidDeviceSharePage(observed, onBack, modifier)
                "vehicle_nfc" -> AndroidDeviceNfcPage(observed, onBack, modifier)
                "app_center" -> MeterAppCenterPage(checkNotNull(repository), onBack, modifier)
                "ota" -> AndroidDeviceFirmwarePage(onBack, onOpen, modifier, observed, searchFocus)
                "ota_push" -> AndroidDeviceOtaPushPage(onBack, modifier, observed, identity,
                    wsFirmware = observed != null && usesWsFirmware(observed, repository))
                "ota_settings" -> AndroidDeviceFirmwareSourcesPage(onBack, modifier, observed)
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
    "DEVICE_WIFI_VERSION_FAILED" -> Res.string.device_wiring_wifi_failed
    "DEVICE_WIFI_OPTIONAL_VERSION_FAILED" -> Res.string.device_wiring_wifi_optional_failed
    "DEVICE_SPP_UNAVAILABLE" -> Res.string.ota_spp_unavailable
    "DEVICE_SPP_PACKAGE" -> Res.string.ota_spp_package
    "DEVICE_SPP_UNKNOWN" -> Res.string.ota_spp_unknown
    "DEVICE_SPP_FAILED" -> Res.string.ota_spp_failed
    "DEVICE_PACKAGE_INVALID" -> Res.string.device_wiring_package_failed
    "DEVICE_FILE_TOO_LARGE" -> Res.string.device_wiring_file_large
    "HOST_REQUIRED" -> Res.string.device_wiring_host_required
    "PERMISSION_REQUIRED" -> Res.string.device_wiring_permission
    "BLUETOOTH_REQUIRED" -> Res.string.device_wiring_bluetooth
    "LOCATION_REQUIRED" -> Res.string.device_wiring_location
    "STALE_RESULT", "STALE" -> Res.string.device_wiring_stale
    "PAIR_REQUEST_STARTED" -> Res.string.device_wiring_pair_started
    "EXTERNAL_CONNECTED" -> Res.string.device_acceptance_cext_connected
    "INDUCTIVE_SUBSCRIBED" -> Res.string.device_wiring_inductive_subscribed
    "INDUCTIVE_TARGET_MISSING" -> Res.string.device_wiring_inductive_missing
    "DEVICE_AUDIO_QUEUED" -> Res.string.device_wiring_audio_queued
    "CONTROLLER_SENT" -> Res.string.device_wiring_controller_sent
    else -> Res.string.device_wiring_failed
}

@Composable
internal fun deviceHostSnapshot(): DeviceHostSnapshot =
    LocalDeviceHostSession.current?.state?.collectAsState()?.value ?: DeviceHostSnapshot()

internal data class DevicePairRequestEvent(val runId: String, val operationId: Long)

// 只消费本轮真实的发起事件；系统 bond、写入 ACK、云登记和粘滞标志均不能替代它。
internal fun devicePairRequestEvent(data: JsonObject): DevicePairRequestEvent? {
    val operation = (data["operationId"] as? JsonPrimitive)?.longOrNull ?: return null
    return (data["events"] as? JsonArray).orEmpty().asReversed().firstNotNullOfOrNull { value ->
        val event = value as? JsonObject ?: return@firstNotNullOfOrNull null
        val detail = event["detail"] as? JsonObject ?: return@firstNotNullOfOrNull null
        val run = event.text("runid")
        if (event.text("event") == "pair_request_started" && run.isNotBlank() && operation >= 0 &&
            (detail["operationId"] as? JsonPrimitive)?.longOrNull == operation && detail["accepted"] == JsonPrimitive(true)) {
            DevicePairRequestEvent(run, operation)
        } else null
    }
}

internal class DevicePairRequestFeedback(initial: DevicePairRequestEvent? = null) {
    private val consumed = mutableMapOf<String, Long>().apply { initial?.let { put(it.runId, it.operationId) } }

    fun consume(event: DevicePairRequestEvent?, active: Boolean = true): String? {
        event ?: return null
        if (event.operationId <= (consumed[event.runId] ?: -1)) return null
        consumed[event.runId] = event.operationId
        return if (active) "PAIR_REQUEST_STARTED" else null
    }
}

internal suspend fun devicePageHostCommand(
    host: DeviceHostSession?, command: DeviceHostCommand, active: () -> Boolean, notice: (String) -> Unit,
) {
    try {
        val result = host?.perform(command) ?: DeviceHostResult("HOST_REQUIRED")
        currentCoroutineContext().ensureActive()
        if (active() && result.code.isNotBlank()) notice(result.code)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        if (active()) notice((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED")
    }
}

@Composable
internal fun rememberDevicePageFeedback(): DevicePageFeedback {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val host = LocalDeviceHostSession.current
    val cloud = LocalAndroidDeviceCloud.current
    val feedback = remember(snackbar, scope, host, cloud) {
        fun active() = cloud?.active() != false && host?.state?.value?.foreground != false
        fun notice(code: String) {
            scope.launch {
                val message = getString(deviceNotice(code))
                currentCoroutineContext().ensureActive()
                if (active()) snackbar.showSnackbar(message, duration = SnackbarDuration.Short)
            }
        }
        DevicePageFeedback(snackbar, ::notice) { action, params ->
            scope.launch { devicePageHostCommand(host, DeviceHostCommand(action, params), ::active, ::notice) }
        }
    }
    val requests = remember(host) {
        DevicePairRequestFeedback(host?.state?.value?.inductive?.let(::devicePairRequestEvent))
    }
    LaunchedEffect(host, feedback) {
        val session = host ?: return@LaunchedEffect
        session.state.map { devicePairRequestEvent(it.inductive) to it.foreground }.distinctUntilChanged().collect { (event, foreground) ->
            requests.consume(event, foreground && cloud?.active() != false)?.let(feedback.notice)
        }
    }
    return feedback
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
    state == "inductive_subscribed" -> Res.string.device_wiring_inductive_subscribed
    reason == "inductive_target_missing" -> Res.string.device_wiring_inductive_missing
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
