package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.stringResource
import io.github.lswlc33.zeehocoui.ui.CouiBottomSheet
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

private val nominalVoltages = listOf(48, 60, 72)

internal fun vehicleSettingsSeatLabel(mode: CouiVehicleSettingPolicy.SeatVisibility): Int = when (mode) {
    CouiVehicleSettingPolicy.SeatVisibility.ShowAll -> VehicleSettingsText.cvs_seat_show_all
    CouiVehicleSettingPolicy.SeatVisibility.HideStatus -> VehicleSettingsText.cvs_seat_hide_status
    CouiVehicleSettingPolicy.SeatVisibility.HideOpenAction -> VehicleSettingsText.cvs_seat_hide_action
    CouiVehicleSettingPolicy.SeatVisibility.HideAll -> VehicleSettingsText.cvs_seat_hide_all
}

@Composable
internal fun vehicleSettingsBatterySummary(battery: JsonObject?): String {
    fun number(value: Double?): String = value?.let { ((it * 10).roundToInt() / 10.0).toString() } ?: "—"
    return stringResource(Res.string.vsp_live_summary,
        number(couiBatteryNativeNumber(battery, "voltage")), number(couiBatteryNativeTempC(battery)))
}

internal fun vehicleSettingsTireSummary(draft: VehicleSettingsTireDraft?, text: (Int, List<Any>) -> String): String =
    draft?.settings?.sortedBy { it.position }?.joinToString(" · ") {
        text(if (it.position == 1) VehicleSettingsText.cv_tire_band_front else VehicleSettingsText.cv_tire_band_rear, emptyList()) +
            " " + text(VehicleSettingsText.ctsp_tire_range_value, listOf(it.band.low, it.band.high))
    } ?: text(VehicleSettingsText.ctsp_tire_read_failed, emptyList())

internal fun vehicleSettingsPlatformMessage(result: VehicleSettingsPlatformResult, meter: Boolean = false): Int = when (result) {
    VehicleSettingsPlatformResult.Saved -> if (meter) VehicleSettingsText.ae5i_battery_saved else VehicleSettingsText.cv_tire_band_saved
    VehicleSettingsPlatformResult.Restored -> VehicleSettingsText.ae5i_battery_restored
    VehicleSettingsPlatformResult.Invalid -> VehicleSettingsText.ctsp_tire_invalid
    VehicleSettingsPlatformResult.Stale -> VehicleSettingsText.cv_stale
    VehicleSettingsPlatformResult.ReadOnly -> VehicleSettingsText.ctsp_tire_read_only
    VehicleSettingsPlatformResult.ReadFailed -> VehicleSettingsText.ctsp_tire_read_failed
    VehicleSettingsPlatformResult.Changed -> if (meter) VehicleSettingsText.ae5i_battery_changed else VehicleSettingsText.ctsp_tire_changed
    VehicleSettingsPlatformResult.Rejected -> VehicleSettingsText.ctsp_tire_save_failed
    VehicleSettingsPlatformResult.Unverified -> if (meter) VehicleSettingsText.ae5i_unconfirmed else VehicleSettingsText.ctsp_tire_unverified
    VehicleSettingsPlatformResult.Partial -> VehicleSettingsText.ctsp_tire_partial
}

@Composable
internal fun VehicleSettingsTireBandSheet(
    show: Boolean, draft: VehicleSettingsTireDraft?, loading: Boolean, saving: Boolean, editable: Boolean,
    error: VehicleSettingsPlatformResult?, onDismiss: () -> Unit,
    onSave: (VehicleSettingsTireDraft, Map<String, VehicleSettingsPressureBand>) -> Unit, text: (Int, List<Any>) -> String,
) {
    fun string(id: Int) = text(id, emptyList())
    var ranges by remember(show, draft) { mutableStateOf(draft?.settings?.associate {
        it.sensorId to (it.band.low.toFloat()..it.band.high.toFloat())
    }.orEmpty()) }
    val valid = draft?.settings?.takeIf { it.isNotEmpty() }?.all { setting -> ranges[setting.sensorId]?.let {
        it.start.isFinite() && it.endInclusive.isFinite() && it.start >= setting.minimum - 0.000001 &&
            it.endInclusive <= setting.maximum + 0.000001 && it.start < it.endInclusive
    } == true } == true
    CouiBottomSheet(show = show, title = string(VehicleSettingsText.cv_tire_band),
        subtitle = string(VehicleSettingsText.ctsp_tire_hint), onDismiss = { if (!saving) onDismiss() }) {
        if (loading) Text(string(VehicleSettingsText.ctsp_tire_loading), Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        draft?.settings?.sortedBy { it.position }?.forEach { setting ->
            VehicleSettingsTireBandSlider(string(if (setting.position == 1) VehicleSettingsText.cv_tire_band_front else VehicleSettingsText.cv_tire_band_rear),
                ranges[setting.sensorId], setting.minimum.toFloat()..setting.maximum.toFloat(), editable && !saving && !loading,
                { ranges = ranges + (setting.sensorId to it) }, text)
        }
        if (error != null) Text(string(vehicleSettingsPlatformMessage(error)), Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = COUITheme.colorScheme.error)
        else if (draft != null && !valid) Text(string(VehicleSettingsText.ctsp_tire_invalid), Modifier.padding(horizontal = 20.dp), color = COUITheme.colorScheme.error)
        Button(onClick = {
            val frozen = draft ?: return@Button
            if (valid && editable && !loading && !saving) onSave(frozen, frozen.settings.associate { setting ->
                val range = ranges.getValue(setting.sensorId)
                setting.sensorId to VehicleSettingsPressureBand(range.start.toDouble(), range.endInclusive.toDouble())
            })
        }, enabled = editable && valid && !loading && !saving,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), minHeight = 48.dp,
            colors = ButtonDefaults.buttonColorsPrimary()) {
            Text(string(if (saving) VehicleSettingsText.ctsp_tire_saving else VehicleSettingsText.cv_tire_band_save), style = COUITheme.textStyles.bodyL)
        }
    }
}

@Composable
internal fun VehicleSettingsBatteryInfoSheet(show: Boolean, battery: JsonObject?, onDismiss: () -> Unit,
    onHistory: () -> Unit, text: (Int, List<Any>) -> String) {
    fun string(id: Int) = text(id, emptyList())
    val summary = vehicleSettingsBatterySummary(battery)
    CouiBottomSheet(show = show, title = string(VehicleSettingsText.cv_battery_info), subtitle = string(VehicleSettingsText.cbt_live_hint), onDismiss = onDismiss) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { BasicComponent(title = string(VehicleSettingsText.cbt_live_title), summary = summary) }
                item { ArrowPreference(title = string(VehicleSettingsText.cbt_title), summary = string(VehicleSettingsText.cbt_hint), onClick = onHistory) }
            }
        }
    }
}

/** Android's meter battery dialog; wire encoding and persistence remain in its platform adapter. */
@Composable
fun VehicleSettingsMeterBatteryEditor(
    show: Boolean, currentVolts: Int?, currentAmpHours: Int?, oem: Boolean?,
    onDismiss: () -> Unit, onSave: (Int, Int) -> Unit, onReset: () -> Unit,
    text: (Int, List<Any>) -> String, readOnly: Boolean = false, busy: Boolean = false,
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
                selectedIndex = voltageIndex, enabled = !readOnly && !busy, onSelectedIndexChange = { voltageIndex = it })
            InputView(value = capacity,
                onValueChange = { if (!readOnly && !busy && it.length <= 3 && it.all { digit -> digit in '0'..'9' }) capacity = it },
                title = string(VehicleSettingsText.ae5i_battery_capacity), label = string(VehicleSettingsText.ae5i_battery_capacity_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), maxCount = 3,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            DialogButtonBar(negative = DialogButtonBarAction(string(VehicleSettingsText.cv_cancel), onClick = onDismiss),
                positive = DialogButtonBarAction(string(VehicleSettingsText.ae5i_battery_save),
                    enabled = !readOnly && !busy && valid && (volts != currentVolts || ampHours != currentAmpHours || oem == true), recommended = true) {
                    if (volts != null && ampHours != null) onSave(volts, ampHours)
                }, neutral = if (oem == false && !readOnly && !busy) DialogButtonBarAction(string(VehicleSettingsText.ae5i_battery_reset), onClick = onReset) else null)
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
                        enabled = show && !saving && !readOnly, onClick = { onChoose(option) })
                } }
            }
        }
        DialogButtonBar(negative = DialogButtonBarAction(string(VehicleSettingsText.cv_cancel), enabled = !saving, onClick = onDismiss),
            positive = DialogButtonBarAction(string(VehicleSettingsText.cvs_save_local),
                enabled = show && selected != null && selected != current && !saving && !readOnly, recommended = true, onClick = onSave))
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
    val readback = LocalVehicleSettingsPlatformReadback.current
    val seat = CouiVehicleSettingPolicy.SeatVisibility.entries.firstOrNull { it.key == readback.local["local-seat-visibility"] }
    val meter = readback.meterBattery
    val summary = vehicleSettingsBatterySummary(LocalVehicleSettingsBatteryReadback.current)
    when (row?.definition?.id) {
        CouiVehicleSettingCatalog.meterBatteryId -> VehicleSettingsMeterBatteryEditor(show, meter?.volts, meter?.ampHours, meter?.oem,
            onDismiss, { _, _ -> }, {}, text, readOnly = true)
        "local-seat-visibility" -> VehicleSettingsSeatVisibilitySheet(show, seat, false, seat,
            onDismiss, {}, {}, text, readOnly = true)
        else -> CouiBottomSheet(show = show, title = row?.let { string(it.definition.title) }, onDismiss = onDismiss) {
            Text(string(VehicleSettingsText.csd_read_only), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = COUITheme.colorScheme.labelSecondary)
            if (row?.setting?.spec?.bodyKind == "tire_band") {
                val settings = readback.tires?.settings.orEmpty().sortedBy { it.position }
                if (settings.isEmpty()) BasicComponent(title = string(VehicleSettingsText.ctsp_tire_read_failed))
                settings.forEach { setting ->
                    VehicleSettingsTireBandSlider(string(if (setting.position == 1) VehicleSettingsText.cv_tire_band_front else VehicleSettingsText.cv_tire_band_rear),
                        setting.band.low.toFloat()..setting.band.high.toFloat(), setting.minimum.toFloat()..setting.maximum.toFloat(), false, {}, text)
                }
            } else Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = string(VehicleSettingsText.cbt_live_title), summary = summary) }
                    item { ArrowPreference(title = string(VehicleSettingsText.cbt_title), summary = string(VehicleSettingsText.cbt_hint),
                        onClick = { onDismiss(); onOpen("battery_telemetry_history") }) }
                }
            }
        }
    }
}
