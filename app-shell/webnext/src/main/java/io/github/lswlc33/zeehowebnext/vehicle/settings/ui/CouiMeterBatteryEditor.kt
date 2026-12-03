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
    var voltageIndex by remember(current) { mutableIntStateOf(nominalVoltages.indexOf(current?.volts()) + 1) }
    var capacity by remember(current) { mutableStateOf(current?.takeUnless { it.oem() }?.ampHours()?.toString().orEmpty()) }
    val ampHours = capacity.toIntOrNull()
    val volts = nominalVoltages.getOrNull(voltageIndex - 1)
    val setting = if (volts != null && ampHours != null && ampHours in 1..999)
        MeterDisplayWire.batterySetting(volts, ampHours) else null
    CouiOverlayDialog(
        show = current != null,
        title = stringResource(R.string.ae5i_battery_title),
        onDismissRequest = onDismiss,
    ) {
        Column {
            OverlayDropdownPreference(
                title = stringResource(R.string.ae5i_battery_nominal),
                items = listOf(stringResource(R.string.ae5i_battery_select_voltage)) + nominalVoltages.map { "$it V" },
                selectedIndex = voltageIndex,
                onSelectedIndexChange = { voltageIndex = it },
            )
            InputView(
                value = capacity,
                onValueChange = { if (it.length <= 3 && it.all { digit -> digit in '0'..'9' }) capacity = it },
                title = stringResource(R.string.ae5i_battery_capacity),
                label = stringResource(R.string.ae5i_battery_capacity_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                maxCount = 3,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = onDismiss),
                positive = DialogButtonBarAction(stringResource(R.string.ae5i_battery_save),
                    enabled = setting != null && setting != current?.encoded(), recommended = true) {
                    setting?.let(onSave)
                },
                neutral = if (current?.oem() == false) DialogButtonBarAction(stringResource(R.string.ae5i_battery_reset)) {
                    onSave(MeterDisplayWire.OEM_BATTERY)
                } else null,
            )
        }
    }
}
