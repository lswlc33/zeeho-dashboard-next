package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.ExpandableGroupContent
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme

/** 只挂载正式页相同的分组折叠结构；设置行没有编辑器、确认和写入回调。 */
@Composable
internal fun CouiReadOnlyVehicleSettings(
    state: CouiState,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onAddAccount: () -> Unit,
) {
    val sample = state.previewMode != CouiPreviewMode.None
    val snapshot = VehicleSettingsSnapshot(
        values = state.responses["vehicle_set_info"]?.takeIf { it.ok }?.obj(),
        battery = state.responses["battery_info"]?.takeIf { it.ok }?.obj(),
    )
    val context = LocalContext.current
    var expandedCsv by rememberSaveable(state.previewMode) { mutableStateOf("") }
    fun expanded(group: VehicleGroup) = expandedCsv.split(',').any { it == group.name }
    fun toggle(group: VehicleGroup) {
        val set = expandedCsv.split(',').filter { it.isNotBlank() }.toMutableSet()
        if (!set.add(group.name)) set.remove(group.name)
        expandedCsv = set.joinToString(",")
    }
    val entries = CouiVehicleSettingCatalog.visibleEntries
    val groupTitles = CouiVehicleSettingCatalog.orderedGroups.associateWith { context.getString(it.title) }
    CouiPage(title = stringResource(R.string.cv_title), modifier = modifier, onBack = onBack,
        actions = { if (state.previewMode == CouiPreviewMode.FirstRun) CouiPreviewAccountAction(onAddAccount) }) {
        item("preview_notice") { CouiPreviewNotice(state.previewMode) }
        CouiVehicleSettingCatalog.orderedGroups.forEach { group ->
            val rows = entries.filter { it.group == group }
            item("group-${group.name}") {
                val open = expanded(group)
                Card(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                    cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                    Column {
                        GroupHeaderRow(
                            title = groupTitles[group].orEmpty(), count = rows.size, expanded = open,
                            icon = groupIcon(group), onClick = { toggle(group) },
                        )
                        ExpandableGroupContent(expanded = open) {
                            CardListGroup {
                                rows.forEach { row ->
                                    item(key = row.id) {
                                        PreviewSettingRow(row, snapshot, sample)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewSettingRow(row: VehicleEntryDefinition, snapshot: VehicleSettingsSnapshot, sample: Boolean) {
    val context = LocalContext.current
    val value = row.setting?.let { spec ->
        if (sample && spec.bodyKind == "chargePower") "700 W"
        else if (sample && spec.fromBattery) if (spec.key == "voltage") "71.6 V" else "9.8 A"
        else if (sample && spec.bodyKind == "tire_band") "1.9–2.8 bar"
        else if (sample && spec.bodyKind == "ck_mode") stringResource(R.string.cv_ck_mode_independent)
        else if (sample && spec.noState) stringResource(R.string.cv_switch_on)
        else if (row.kind == VehicleEntryKind.Navigation) null
        else {
            val raw = if (sample) sampleSettingValue(spec) else CouiVehicleSettingResolver.valueOf(spec, snapshot)
            raw.takeIf(String::isNotBlank)?.let { settingValueLabel(spec, it, context) }
        }
    }
    BasicComponent(title = stringResource(row.title), endActions = {
        if (value != null) Text(value, style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
    })
}

private fun sampleSettingValue(spec: VehicleSetting): String = when {
    spec.control == VehicleControl.Switch -> "1"
    spec.control == VehicleControl.Slider -> (spec.range.start +
        (spec.range.endInclusive - spec.range.start) * 0.7f).toInt().toString()
    spec.bodyKind.startsWith("speed:") -> "45"
    spec.options.isNotEmpty() -> spec.options.last().first
    spec.control == VehicleControl.Palette -> "4"
    spec.control == VehicleControl.Value && spec.unit == "W" -> "702"
    else -> "1"
}
