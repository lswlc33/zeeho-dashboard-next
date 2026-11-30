package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import kotlinx.coroutines.CancellationException

internal enum class FirmwareCheckStatus { Idle, Checking, Available, Current, Unknown, Failed }

/** checkVersion returns a boolean, not firmware metadata or an installation result. */
internal fun firmwareCheckStatus(data: Any?): FirmwareCheckStatus = when (data) {
    true -> FirmwareCheckStatus.Available
    false -> FirmwareCheckStatus.Current
    else -> FirmwareCheckStatus.Unknown
}

private fun firmwareCheckIdentity(state: CouiState) = listOf(
    state.accountEpoch, state.vehicleEpoch, state.currentAccountId, state.account?.token,
    state.selectedVin, state.vehicle?.ownerAccountId,
    state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }?.token,
)

@Composable
internal fun CouiFirmwareCheckPage(
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (String) -> Unit = {},
) {
    val state by repository.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val identity = firmwareCheckIdentity(state)
    val logScope = remember(identity) {
        AppLog.account(context, state.vehicle?.ownerAccountId.orEmpty(), "", "firmware-check")
    }
    val hasVehicle = state.account != null && state.vehicle != null
    var request by remember(identity) { mutableIntStateOf(0) }
    var status by remember(identity) { mutableStateOf(FirmwareCheckStatus.Idle) }

    // No automatic request on entry. Leaving the page or changing identity cancels the read.
    LaunchedEffect(identity, request) {
        if (request == 0) return@LaunchedEffect
        if (!hasVehicle) {
            AppLog.networkAction(logScope, "firmware_check", "skipped")
            return@LaunchedEffect
        }
        AppLog.networkAction(logScope, "firmware_check", "started")
        try {
            val reply = repository.call("ota_check_version", isCurrent = {
                firmwareCheckIdentity(repository.state.value) == identity
            })
            if (firmwareCheckIdentity(repository.state.value) != identity) {
                AppLog.networkAction(logScope, "firmware_check", "discarded")
                return@LaunchedEffect
            }
            status = if (reply.ok) firmwareCheckStatus(reply.data) else FirmwareCheckStatus.Failed
            AppLog.networkAction(logScope, "firmware_check", when (status) {
                FirmwareCheckStatus.Available -> "available"
                FirmwareCheckStatus.Current -> "current"
                FirmwareCheckStatus.Unknown -> "unknown"
                else -> "failed"
            })
        } catch (cancelled: CancellationException) {
            AppLog.networkAction(logScope, "firmware_check", "cancelled")
            throw cancelled
        } catch (_: Exception) {
            AppLog.networkAction(logScope, "firmware_check", "failed")
            if (firmwareCheckIdentity(repository.state.value) == identity) status = FirmwareCheckStatus.Failed
        }
    }

    CouiFirmwareCheckScreen(
        hasVehicle = hasVehicle, status = status,
        onCheck = {
            AppLog.networkAction(logScope, "firmware_check", "clicked")
            if (hasVehicle && status != FirmwareCheckStatus.Checking) {
                status = FirmwareCheckStatus.Checking
                request++
            } else {
                AppLog.networkAction(logScope, "firmware_check", "skipped")
            }
        },
        onBack = onBack, modifier = modifier, onOpen = onOpen,
    )
}

@Composable
internal fun CouiFirmwareCheckScreen(
    hasVehicle: Boolean,
    status: FirmwareCheckStatus,
    onCheck: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (String) -> Unit = {},
) {
    val message = when {
        !hasVehicle -> R.string.fwc_no_vehicle
        status == FirmwareCheckStatus.Checking -> R.string.fwc_checking
        status == FirmwareCheckStatus.Available -> R.string.fwc_available
        status == FirmwareCheckStatus.Current -> R.string.fwc_current
        status == FirmwareCheckStatus.Unknown -> R.string.fwc_unknown
        status == FirmwareCheckStatus.Failed -> R.string.fwc_failed
        else -> R.string.fwc_hint
    }
    CouiPage(
        title = stringResource(R.string.cv_tool_firmware), onBack = onBack, modifier = modifier,
        actions = {
            IconButton(onClick = { onOpen("ota_push") }) {
                Icon(CouiMaterialSymbols.Settings, stringResource(R.string.fwc_advanced))
            }
        },
    ) {
        item(key = "firmware_check_result") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(R.string.fwc_check), summary = stringResource(message))
            }
        }
        item(key = "firmware_check_action") {
            Button(
                onClick = onCheck,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                enabled = hasVehicle && status != FirmwareCheckStatus.Checking,
                colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false,
            ) { Text(stringResource(if (status == FirmwareCheckStatus.Checking) R.string.fwc_checking else R.string.fwc_check)) }
        }
    }
}
