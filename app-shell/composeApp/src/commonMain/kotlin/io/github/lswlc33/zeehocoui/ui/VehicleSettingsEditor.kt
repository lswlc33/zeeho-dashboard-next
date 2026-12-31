package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiBottomSheet
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme

private val LIGHT_PALETTE_HEX = listOf(
    0xFFFFFFFF, 0xFFEA3323, 0xFFF7D246, 0xFF7EDF42, 0xFF52B5F9, 0xFF7616F6,
    0xFFD09748, 0xFFF1DDA8, 0xFFFCF350, 0xFFD7F150, 0xFFE4782F, 0xFFDC7882,
    0xFFEA3386, 0xFFEC5BF8, 0xFFD2F8E9, 0xFFC0E2E3, 0xFF75FBC8, 0xFFBDEBFB,
    0xFF6BD6FA, 0xFF334BF3, 0xFF1A2167, 0xFFCEABA9, 0xFFAC9DF8, 0xFF6E79ED,
)


@Composable
fun VehicleSettingEditor(
    show: Boolean,
    spec: VehicleSetting?,
    current: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSelect: (VehicleSetting, String) -> Unit,
    onDismissFinished: () -> Unit,
    text: (Int, List<Any>) -> String,
    readOnly: Boolean = false,
) {
    fun string(id: Int, vararg args: Any) = text(id, args.toList())
    val speed = spec?.bodyKind?.startsWith("speed:") == true
    val palette = spec?.control == VehicleControl.Palette
    // ColorSwatchPicker 要求色表跨重组保持同一实例，按 6×4 切成官方 App 的四行。
    val paletteRows = remember(spec?.rowKey) { LIGHT_PALETTE_HEX.chunked(6).map { row -> row.map { Color(it) } } }
    var tab by remember(spec?.rowKey, show) { mutableStateOf(0) }
    var custom by remember(spec?.rowKey, show) { mutableStateOf(if (speed) current else "") }
    val parsed = CouiVehicleSettingPolicy.customValue(custom, speed)
    CouiBottomSheet(
        show = show,
        title = spec?.let { string(it.title) },
        onDismiss = onDismiss,
        onDismissFinished = onDismissFinished,
    ) {
        val subtitle = when {
            palette -> string(VehicleSettingsText.cvp_light_palette_hint)
            spec?.noState == true -> string(VehicleSettingsText.cvp_phone_unknown)
            speed -> string(VehicleSettingsText.cvp_speed_custom_hint)
            else -> string(VehicleSettingsText.cvp_button_test_warning)
        }
        if (readOnly) Text(string(VehicleSettingsText.csd_read_only), modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = COUITheme.colorScheme.labelSecondary)
        Text(subtitle, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = COUITheme.colorScheme.labelSecondary)
        if (spec != null) {
            if (palette) {
                val currentId = current.toIntOrNull()
                val currentLabel = if (currentId != null && currentId in 1..LIGHT_PALETTE_HEX.size)
                    string(VehicleSettingsText.cv_color_id, currentId)
                else string(VehicleSettingsText.cv_not_available)
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = string(VehicleSettingsText.cvp_light_palette_current, currentLabel),
                            style = COUITheme.textStyles.bodyM,
                        )
                        paletteRows.forEachIndexed { rowIndex, row ->
                            ColorSwatchPicker(
                                colors = row,
                                selectedIndex = currentId?.minus(1)?.takeIf { it / 6 == rowIndex }?.rem(6) ?: -1,
                                // 选色只落到待确认写入，确认与回读仍由调用方统一处理。
                                onSwatchSelected = { index -> onSelect(spec, (rowIndex * 6 + index + 1).toString()) },
                                enabled = !busy,
                            )
                        }
                    }
                }
            } else {
                if (speed) io.github.suqi8.coui.kmp.basic.SegmentButton(
                    items = listOf(string(VehicleSettingsText.cvp_preset), string(VehicleSettingsText.cvp_custom)),
                    selectedIndex = tab,
                    onSelectedIndexChange = { tab = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        if (spec.noState) {
                            // 不把未知状态伪装成关；提供明确的开启和关闭动作。
                            item { BasicComponent(title = string(VehicleSettingsText.cv_switch_on), enabled = !busy,
                                onClick = { onSelect(spec, "1") }) }
                            item { BasicComponent(title = string(VehicleSettingsText.cv_switch_off), enabled = !busy,
                                onClick = { onSelect(spec, "0") }) }
                        } else if (speed && tab == 0) {
                            item {
                                val labels = listOf(string(VehicleSettingsText.cvp_choose_preset)) + spec.options.map { optionLabel(spec, it.first, text) }
                                val selected = spec.options.indexOfFirst { it.first == current } + 1
                                OverlayDropdownPreference(items = labels, selectedIndex = selected,
                                    title = string(VehicleSettingsText.cvp_preset),
                                    summary = if (selected == 0 && current.isNotBlank()) string(VehicleSettingsText.csd_speed_outside) else null,
                                    enabled = !busy,
                                    onSelectedIndexChange = { index -> spec.options.getOrNull(index - 1)?.let { onSelect(spec, it.first) } })
                            }
                        } else {
                            item { InputPreference(value = custom, onValueChange = { custom = it },
                                title = string(if (speed) VehicleSettingsText.cvp_custom_speed else VehicleSettingsText.cvp_test_value),
                                hint = string(if (speed) VehicleSettingsText.cvp_speed_input_hint else VehicleSettingsText.cvp_button_input_hint),
                                enabled = !busy, maxCount = if (speed) 3 else 4,
                                errorMessage = if (custom.isNotBlank() && parsed == null) string(if (speed) VehicleSettingsText.cvp_speed_invalid else VehicleSettingsText.cvp_button_invalid) else "") }
                            item {
                                Button(
                                    onClick = { parsed?.let { onSelect(spec, it) } },
                                    enabled = !busy && parsed != null,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                    colors = ButtonDefaults.buttonColorsPrimary(),
                                ) { Text(string(VehicleSettingsText.cv_apply)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

