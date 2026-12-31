package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.InputView
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference

private val nominalVoltages = listOf(48, 60, 72)

@Composable
internal fun CouiMeterBatteryEditor(
    current: MeterDisplayWire.Battery?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsMeterBatteryEditor(
        show = current != null, currentVolts = current?.volts(), currentAmpHours = current?.ampHours(), oem = current?.oem(),
        onDismiss = onDismiss, onSave = { volts, ampHours -> onSave(MeterDisplayWire.batterySetting(volts, ampHours)) },
        onReset = { onSave(MeterDisplayWire.OEM_BATTERY) },
        text = { key, args -> context.getString(vehicleSettingsAndroidResource(key), *args.toTypedArray()) })
}
