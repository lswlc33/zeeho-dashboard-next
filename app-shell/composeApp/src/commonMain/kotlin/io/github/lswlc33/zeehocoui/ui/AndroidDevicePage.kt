package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * The Android device page trees, without a hardware or cloud command port.
 * Opening a page only composes UI. A command always reports unavailable, and never
 * manufactures a device, saved setting, successful write, or list response.
 */
@Composable
public fun AndroidDevicePage(
    route: String,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    state: AppState? = null,
) {
    // Dispose draft forms and overlays when either account or vehicle identity changes.
    key(route, state?.accountEpoch, state?.vehicleEpoch, state?.currentAccountId,
        state?.selectedVehicleAccountId, state?.selectedVin) {
        when (route) {
            "controller" -> AndroidDeviceControllerPage(state, onBack, modifier)
            "external_devices" -> AndroidDeviceExternalPage(onBack, modifier)
            "inductive" -> AndroidDeviceInductivePage(state, onBack, modifier)
            "gauge" -> AndroidDeviceGaugePage(state, onBack, onOpen, modifier)
            "gauge_settings" -> AndroidDeviceGaugeSettingsPage(onBack, onOpen, modifier)
            "vehicle_share" -> AndroidDeviceSharePage(state, onBack, modifier)
            "vehicle_nfc" -> AndroidDeviceNfcPage(state, onBack, modifier)
            "ota" -> AndroidDeviceFirmwarePage(onBack, onOpen, modifier)
            "ota_push" -> AndroidDeviceOtaPushPage(onBack, onOpen, modifier, state)
            "ota_settings" -> AndroidDeviceOtaSettingsPage(onBack, modifier)
            "tire" -> AndroidDeviceTirePage(state, onBack, modifier)
            else -> error("Unsupported Android device page: $route")
        }
    }
}

internal class DevicePageFeedback(
    val snackbar: SnackbarHostState,
    val unavailable: () -> Unit,
)

@Composable
internal fun rememberDevicePageFeedback(): DevicePageFeedback {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val message = stringResource(Res.string.device_parity_unavailable)
    return remember(snackbar, scope, message) {
        DevicePageFeedback(snackbar) { scope.launch { snackbar.showSnackbar(message) } }
    }
}
