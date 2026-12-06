package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiBottomSheet
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

private val nominalVoltages = listOf(48, 60, 72)

/** Android's meter battery dialog; wire encoding and persistence remain in its platform adapter. */
@Composable
fun VehicleSettingsMeterBatteryEditor(
    show: Boolean, currentVolts: Int?, currentAmpHours: Int?, oem: Boolean?,
    onDismiss: () -> Unit, onSave: (Int, Int) -> Unit, onReset: () -> Unit,
    text: (Int, List<Any>) -> String, readOnly: Boolean = false,
) {
    fun string(id: Int) = text(id, emptyList())
    var voltageIndex by remember(show, currentVolts) { mutableIntStateOf(nominalVoltages.indexOf(currentVolts) + 1) }
    var capacity by remember(show, currentAmpHours, oem) { mutableStateOf(currentAmpHours?.takeUnless { oem == true }?.toString().orEmpty()) }
    val ampHours = capacity.toIntOrNull()
    val volts = nominalVoltages.getOrNull(voltageIndex - 1)
    val valid = volts != null && ampHours != null && ampHours in 1..999
    CouiOverlayDialog(show = show, title = string(VehicleSettingsText.ae5i_battery_title), onDismissRequest = onDismiss) {
        Column {
            if (readOnly) Text(string(VehicleSettingsText.csd_read_only), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = COUITheme.colorScheme.labelSecondary)
            OverlayDropdownPreference(title = string(VehicleSettingsText.ae5i_battery_nominal),
                items = listOf(string(VehicleSettingsText.ae5i_battery_select_voltage)) + nominalVoltages.map { "$it V" },
                selectedIndex = voltageIndex, onSelectedIndexChange = { voltageIndex = it })
            InputView(value = capacity,
                onValueChange = { if (it.length <= 3 && it.all { digit -> digit in '0'..'9' }) capacity = it },
                title = string(VehicleSettingsText.ae5i_battery_capacity), label = string(VehicleSettingsText.ae5i_battery_capacity_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), maxCount = 3,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            DialogButtonBar(negative = DialogButtonBarAction(string(VehicleSettingsText.cv_cancel), onClick = onDismiss),
                positive = DialogButtonBarAction(string(VehicleSettingsText.ae5i_battery_save),
                    enabled = valid && (readOnly || volts != currentVolts || ampHours != currentAmpHours), recommended = true) {
                    if (volts != null && ampHours != null) onSave(volts, ampHours)
                }, neutral = if (oem == false) DialogButtonBarAction(string(VehicleSettingsText.ae5i_battery_reset), onClick = onReset) else null)
        }
    }
}

/** Native seat editor body shared by the Android adapter and unsupported-platform browse sheet. */
@Composable
fun VehicleSettingsSeatVisibilitySheet(
    show: Boolean, selected: CouiVehicleSettingPolicy.SeatVisibility?, saving: Boolean,
    current: CouiVehicleSettingPolicy.SeatVisibility?, onDismiss: () -> Unit,
    onChoose: (CouiVehicleSettingPolicy.SeatVisibility) -> Unit, onSave: () -> Unit,
    text: (Int, List<Any>) -> String, readOnly: Boolean = false,
) {
    fun string(id: Int) = text(id, emptyList())
    CouiBottomSheet(show = show, title = string(VehicleSettingsText.cvs_seat_title), onDismiss = onDismiss) {
        Text(string(if (readOnly) VehicleSettingsText.csd_read_only else VehicleSettingsText.cvs_seat_hint),
            Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = COUITheme.colorScheme.labelSecondary)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                CouiVehicleSettingPolicy.SeatVisibility.entries.forEach { option -> item(key = option.key) {
                    val label = when(option) {
                        CouiVehicleSettingPolicy.SeatVisibility.ShowAll -> VehicleSettingsText.cvs_seat_show_all
                        CouiVehicleSettingPolicy.SeatVisibility.HideStatus -> VehicleSettingsText.cvs_seat_hide_status
                        CouiVehicleSettingPolicy.SeatVisibility.HideOpenAction -> VehicleSettingsText.cvs_seat_hide_action
                        CouiVehicleSettingPolicy.SeatVisibility.HideAll -> VehicleSettingsText.cvs_seat_hide_all
                    }
                    RadioButtonPreference(title = string(label), selected = option == selected,
                        enabled = show && !saving, onClick = { onChoose(option) })
                } }
            }
        }
        DialogButtonBar(negative = DialogButtonBarAction(string(VehicleSettingsText.cv_cancel), enabled = !saving, onClick = onDismiss),
            positive = DialogButtonBarAction(string(VehicleSettingsText.cvs_save_local),
                enabled = show && selected != null && (readOnly || selected != current) && !saving, recommended = true, onClick = onSave))
    }
}

/** Native wheel category/card/slider. Missing cloud bounds stay unknown, never fabricated. */
@Composable
fun VehicleSettingsTireBandSlider(
    title: String, range: ClosedFloatingPointRange<Float>?, allowedRange: ClosedFloatingPointRange<Float>?,
    enabled: Boolean, onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit, text: (Int, List<Any>) -> String,
) {
    Column {
        PreferenceCategory(title = title)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup { item {
                if (range == null || allowedRange == null) BasicComponent(title = text(VehicleSettingsText.ctsp_tire_warning_range, emptyList()),
                    summary = text(VehicleSettingsText.cv_not_available, emptyList()))
                else RangeSliderPreference(value = range, onValueChange = onRangeChange,
                    title = text(VehicleSettingsText.ctsp_tire_warning_range, emptyList()),
                    summary = text(VehicleSettingsText.ctsp_tire_bounds_hint, listOf(allowedRange.start, allowedRange.endInclusive)),
                    valueText = text(VehicleSettingsText.ctsp_tire_range_value, listOf(range.start, range.endInclusive)),
                    enabled = enabled, valueRange = allowedRange,
                    steps = ((allowedRange.endInclusive - allowedRange.start) * 10).roundToInt().minus(1).coerceAtLeast(0))
            } }
        }
    }
}

/** Browsing uses the real editor bodies but has no persistence or vehicle-service callback. */
@Composable
internal fun VehicleSettingsReadOnlyEntrySheet(
    show: Boolean, row: ResolvedVehicleEntry?, text: (Int, List<Any>) -> String,
    onDismiss: () -> Unit, onUnavailable: () -> Unit, onOpen: (String) -> Unit = {},
) {
    fun string(id: Int) = text(id, emptyList())
    var selectedSeat by remember(row?.definition?.id, show) { mutableStateOf<CouiVehicleSettingPolicy.SeatVisibility?>(null) }
    when (row?.definition?.id) {
        CouiVehicleSettingCatalog.meterBatteryId -> VehicleSettingsMeterBatteryEditor(show, null, null, null,
            onDismiss, { _, _ -> onUnavailable() }, onUnavailable, text, readOnly = true)
        "local-seat-visibility" -> VehicleSettingsSeatVisibilitySheet(show, selectedSeat, false, null,
            onDismiss, { selectedSeat = it }, onUnavailable, text, readOnly = true)
        else -> CouiBottomSheet(show = show, title = row?.let { string(it.definition.title) }, onDismiss = onDismiss) {
            Text(string(VehicleSettingsText.csd_read_only), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = COUITheme.colorScheme.labelSecondary)
            if (row?.setting?.spec?.bodyKind == "tire_band") {
                VehicleSettingsTireBandSlider(string(VehicleSettingsText.cv_tire_band_front), null, null, false, {}, text)
                VehicleSettingsTireBandSlider(string(VehicleSettingsText.cv_tire_band_rear), null, null, false, {}, text)
                Button(onClick = onUnavailable, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), minHeight = 48.dp,
                    colors = ButtonDefaults.buttonColorsPrimary()) { Text(string(VehicleSettingsText.cv_tire_band_save), style = COUITheme.textStyles.bodyL) }
            } else Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = string(VehicleSettingsText.cbt_live_title), summary = string(VehicleSettingsText.cv_not_available)) }
                    item { ArrowPreference(title = string(VehicleSettingsText.cbt_title), summary = string(VehicleSettingsText.cbt_hint),
                        onClick = { onDismiss(); onOpen("battery_telemetry_history") }) }
                }
            }
        }
    }
}
