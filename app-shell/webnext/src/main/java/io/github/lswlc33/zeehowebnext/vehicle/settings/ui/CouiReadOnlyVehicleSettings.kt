package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.lswlc33.zeehowebnext.LocalRootWallpaper
import io.github.lswlc33.zeehowebnext.HomeSurfaceCard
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
    val context = LocalContext.current
    var expandedCsv by rememberSaveable(state.previewMode) { mutableStateOf("") }
    fun expanded(group: VehicleGroup) = expandedCsv.split(',').any { it == group.name }
    fun toggle(group: VehicleGroup) {
        val set = expandedCsv.split(',').filter { it.isNotBlank() }.toMutableSet()
        if (!set.add(group.name)) set.remove(group.name)
        expandedCsv = set.joinToString(",")
    }
    val configuration = LocalConfiguration.current
    val pageModel = remember(context, configuration) {
        CouiVehicleSettingPreview.resolve { id, args -> context.getString(id, *args.toTypedArray()) }
    }
    val groupTitles = remember(context, configuration) {
        CouiVehicleSettingCatalog.orderedGroups.associateWith { context.getString(it.title) }
    }
    CouiPage(title = stringResource(R.string.cv_title), modifier = modifier, onBack = onBack,
        transparentBackground = onBack == null && LocalRootWallpaper.current,
        actions = { if (state.previewMode == CouiPreviewMode.FirstRun) CouiPreviewAccountAction(onAddAccount) }) {
        item("preview_notice") { CouiPreviewNotice(state.previewMode) }
        pageModel.groups.forEach { (group, rows) ->
            item("group-${group.name}") {
                val open = expanded(group)
                HomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                    cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                    Column {
                        GroupHeaderRow(
                            title = groupTitles[group].orEmpty(), count = rows.size, expanded = open,
                            icon = groupIcon(group), onClick = { toggle(group) },
                        )
                        ExpandableGroupContent(expanded = open) {
                            CardListGroup {
                                rows.forEach { row ->
                                    item(key = row.definition.id) {
                                        PreviewSettingRow(row)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        pageModel.independent.forEach { row ->
            item(row.definition.id) {
                HomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
                    cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                    PreviewSettingRow(row)
                }
            }
        }
    }
}

@Composable
private fun PreviewSettingRow(row: ResolvedVehicleEntry) {
    val context = LocalContext.current
    val definition = row.definition
    val value = if (definition.id == "local-seat-visibility") stringResource(R.string.cv_switch_off)
    else row.setting?.let { setting ->
        val spec = setting.spec
        when {
            spec.bodyKind == "tire_band" -> "${setting.raw} bar"
            spec.bodyKind == "ck_mode" -> stringResource(R.string.cv_ck_mode_independent)
            spec.key == "mediaBluetoothMusicChannel" -> stringResource(R.string.coui_preview_setting_channel, setting.raw)
            definition.kind == VehicleEntryKind.Navigation -> null
            else -> setting.raw.takeIf(String::isNotBlank)?.let { settingValueLabel(spec, it, context) }
        }
    }
    BasicComponent(title = stringResource(definition.title), enabled = row.enabled, endActions = {
        if (value != null) Text(value, style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
    })
}
