package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

/** The same resolved catalog, grouping and controls are rendered by Android and Apple hosts. */
@Composable
fun VehicleSettingsPage(
    model: VehicleSettingsPageModel,
    text: (Int, List<Any>) -> String,
    onOffer: (VehicleSetting, String) -> Unit,
    onEdit: (VehicleSetting) -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    loading: Boolean = false,
    writingKey: String? = null,
    stateKey: Any? = Unit,
    readOnly: Boolean = false,
    bottomBar: @Composable () -> Unit = {},
    platformRow: @Composable (ResolvedVehicleEntry) -> Boolean = { false },
    groupIcon: (VehicleGroup) -> ImageVector = { COUIIcons.Settings },
    groupHeader: (@Composable (VehicleGroup, String, Int?, Boolean, () -> Unit) -> Unit)? = null,
    before: LazyListScope.() -> Unit = {},
    pageHost: (@Composable (LazyListScope.() -> Unit) -> Unit)? = null,
) {
    // Save a primitive value on both platforms; changing the captured vehicle resets expansion.
    var expandedCsv by rememberSaveable(stateKey) { mutableStateOf("") }
    @Composable fun rowContent(row: ResolvedVehicleEntry) {
        if (readOnly) VehicleSettingsPreviewRow(row, text)
        else if (!platformRow(row)) VehicleSettingsRow(row, text, writingKey, onOffer, onEdit, onOpen)
    }
    val list: LazyListScope.() -> Unit = {
        before()
        model.groups.forEach { (group, rows) ->
            item("group-" + group.name) {
                val open = group.name in expandedCsv.split(',')
                val toggle = {
                    val names = expandedCsv.split(',').filter(String::isNotBlank).toMutableSet()
                    if (!names.add(group.name)) names.remove(group.name)
                    expandedCsv = names.joinToString(",")
                }
                Card(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                    cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                    Column {
                        val title = text(group.title, emptyList())
                        val count = rows.size.takeUnless { loading }
                        if (groupHeader != null) groupHeader(group, title, count, open, toggle)
                        else BasicComponent(title = title, onClick = toggle, startAction = {
                            Icon(groupIcon(group), null, Modifier.size(18.dp), tint = COUITheme.colorScheme.primary)
                        }, endActions = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (count != null) Text(count.toString(), color = COUITheme.colorScheme.labelSecondary)
                                Icon(COUIIcons.ExpandMore, null)
                            }
                        })
                        ExpandableGroupContent(expanded = open) {
                            CardListGroup {
                                rows.forEach { row -> item(key = row.definition.id) {
                                    rowContent(row)
                                } }
                            }
                        }
                    }
                }
            }
        }
        model.independent.forEach { row -> item(row.definition.id) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 16.dp)) {
                CardListGroup { item { rowContent(row) } }
            }
        } }
    }
    val host: @Composable (LazyListScope.() -> Unit) -> Unit = pageHost ?: { rows ->
        CouiPage(title = text(VehicleSettingsText.cv_title, emptyList()), modifier = modifier,
            onBack = onBack, bottomBar = bottomBar, content = rows)
    }
    host(list)
}

/** The synthetic preview remains a value-only view with no interactive controls. */
@Composable
fun VehicleSettingsPreviewRow(row: ResolvedVehicleEntry, text: (Int, List<Any>) -> String) {
    fun string(key: Int, vararg args: Any) = text(key, args.toList())
    val value = if (row.definition.id == "local-seat-visibility") string(VehicleSettingsText.cv_switch_off)
    else row.setting?.let { setting ->
        val spec = setting.spec
        when {
            spec.bodyKind == "tire_band" -> "${setting.raw} bar"
            spec.bodyKind == "ck_mode" -> string(VehicleSettingsText.cv_ck_mode_independent)
            spec.key == "mediaBluetoothMusicChannel" -> string(VehicleSettingsText.coui_preview_setting_channel, setting.raw)
            row.definition.kind == VehicleEntryKind.Navigation -> null
            else -> setting.raw.takeIf(String::isNotBlank)?.let { settingValueLabel(spec, it, text) }
        }
    }
    BasicComponent(title = string(row.definition.title), enabled = false, endActions = {
        if (value != null) Text(value, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    })
}

@Composable
fun VehicleSettingsRow(
    row: ResolvedVehicleEntry,
    text: (Int, List<Any>) -> String,
    writingKey: String?,
    onOffer: (VehicleSetting, String) -> Unit,
    onEdit: (VehicleSetting) -> Unit,
    onOpen: (String) -> Unit,
) {
    fun string(id: Int, vararg args: Any) = text(id, args.toList())
    val setting = row.setting
    val title = string(row.definition.title)
    if (setting == null) {
        ArrowPreference(title = title, enabled = row.canOpen, onClick = { row.definition.destination?.let(onOpen) })
        return
    }
    val spec = setting.spec
    val raw = setting.raw
    val summary = settingDescriptor(spec, raw, setting.issue, setting.explanation, text)
    when {
        row.definition.destination != null -> ArrowPreference(title = title, summary = summary,
            enabled = row.canOpen, onClick = { row.definition.destination?.let(onOpen) })
        spec.noState || spec.bodyKind.startsWith("speed:") || spec.control == VehicleControl.Palette || spec.bodyKind == "button_test" ->
            ArrowPreference(title = title, summary = summary, enabled = row.canOpen, onClick = { onEdit(spec) })
        spec.noWrite || spec.control == VehicleControl.Value -> BasicComponent(title = title, summary = summary, enabled = setting.supported)
        spec.control == VehicleControl.Switch -> SwitchLoadingPreference(checked = raw == "1",
            title = title, summary = summary, enabled = row.canEdit, isLoading = writingKey == spec.rowKey,
            onCheckedChange = { onOffer(spec, if (it) "1" else "0") })
        spec.control == VehicleControl.Choice -> {
            val known = spec.options.indexOfFirst { it.first == raw }
            val offset = if (known < 0) 1 else 0
            val options = (if (offset == 1) listOf(string(VehicleSettingsText.cvp_choose_value)) else emptyList()) +
                spec.options.map { optionLabel(spec, it.first, text) }
            OverlayDropdownPreference(items = options, selectedIndex = if (known < 0) 0 else known,
                title = title, summary = summary, enabled = row.canOpen,
                onSelectedIndexChange = { spec.options.getOrNull(it - offset)?.let { option -> onOffer(spec, option.first) } })
        }
        spec.control == VehicleControl.Slider -> {
            val power = spec.bodyKind == "chargePower"
            val current = if (power) spec.options.indexOfFirst { it.first == raw }.takeIf { it >= 0 }?.toFloat() else raw.toFloatOrNull()
            var draft by remember(spec.rowKey, raw, spec.options) { mutableStateOf(current ?: spec.range.start) }
            if (current == null || current !in spec.range) BasicComponent(title = title, summary = summary, enabled = false)
            else SliderPreference(value = draft, onValueChange = { draft = it }, title = title, summary = summary,
                valueText = if (power) spec.options.getOrNull(draft.roundToInt())?.first?.let { settingValueLabel(spec,it,text) }.orEmpty() else "${draft.roundToInt()}%",
                enabled = row.canOpen, valueRange = spec.range, steps = spec.steps, onValueChangeFinished = {
                    val value = if (power) CouiVehicleSettingPolicy.chargePowerWriteValue(draft.roundToInt(),spec.options.mapNotNull { it.first.toIntOrNull() })
                        else { val step = if (spec.key == "soundEffectSetting.soundSize") 10 else 5; ((draft/step).roundToInt()*step).toString() }
                    if (value != null && value != raw) onOffer(spec,value)
                    draft = current
                })
        }
    }
}
