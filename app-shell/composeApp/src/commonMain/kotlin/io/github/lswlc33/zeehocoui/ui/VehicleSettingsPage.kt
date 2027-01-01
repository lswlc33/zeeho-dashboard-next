package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiInfoTooltip
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.lswlc33.zeehocoui.ui.MediaHomeSurfaceCard
import io.github.lswlc33.zeehocoui.ui.dashboardCardHeight
import io.github.lswlc33.zeehocoui.ui.playSearchFocusFlash
import io.github.lswlc33.zeehocoui.ui.searchFocusFlashOverlay
import io.github.lswlc33.zeehocoui.ui.searchFocusHighlightColor
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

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
    writingKeys: Set<String> = emptySet(),
    stateKey: Any? = Unit,
    readOnly: Boolean = false,
    bottomBar: @Composable () -> Unit = {},
    platformRow: @Composable (ResolvedVehicleEntry) -> Boolean = { false },
    groupIcon: (VehicleGroup) -> ImageVector = ::vehicleSettingsGroupIcon,
    groupHeader: (@Composable (VehicleGroup, String, Int?, Boolean, () -> Unit) -> Unit)? = null,
    before: LazyListScope.() -> Unit = {},
    leadingItemCount: Int = 0,
    searchContentVisible: Boolean = true,
    searchResultsVisible: Boolean = false,
    searchFocus: String? = null,
    searchFocusNonce: Int = 0,
    onSearchFocusHandled: () -> Unit = {},
    pageHost: (@Composable (LazyListScope.() -> Unit, @Composable () -> Unit, androidx.compose.foundation.lazy.LazyListState) -> Unit)? = null,
) {
    // Save a primitive value on both platforms; changing the captured vehicle resets expansion.
    var expandedCsv by rememberSaveable(stateKey) { mutableStateOf("") }
    var browsing by remember(stateKey) { mutableStateOf<ResolvedVehicleEntry?>(null) }
    var browseOpen by remember(stateKey) { mutableStateOf(false) }
    var unavailable by remember(stateKey) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var highlightedId by remember(stateKey) { mutableStateOf<String?>(null) }
    val flashAlpha = remember(stateKey) { Animatable(0f) }
    val rowTopById = remember(stateKey) { mutableMapOf<String, Float>() }
    val windowHeightPx = LocalWindowInfo.current.containerSize.height.toFloat().coerceAtLeast(1f)
    val highlightColor = searchFocusHighlightColor()
    val latestModel by rememberUpdatedState(model)
    val latestLeadingCount by rememberUpdatedState(leadingItemCount)
    val latestContentReady by rememberUpdatedState(searchContentVisible && !searchResultsVisible)
    val latestOnHandled by rememberUpdatedState(onSearchFocusHandled)
    fun browse(row: ResolvedVehicleEntry) { browsing = row; browseOpen = true }
    @Composable fun rowContent(row: ResolvedVehicleEntry) {
        if (!platformRow(row)) VehicleSettingsRow(row, text, writingKeys,
            onOffer = { spec, value -> if (readOnly || !row.canEdit) unavailable = true else onOffer(spec, value) },
            onEdit = { spec -> if (readOnly || !row.canOpen) browse(row) else onEdit(spec) }, onOpen = onOpen,
            browseOnly = readOnly || !row.canOpen, onBrowse = { browse(row) })
    }
    val sharedOverlays: @Composable () -> Unit = {
        val row = browsing
        val spec = row?.setting?.spec
        if (row?.definition?.kind == VehicleEntryKind.LocalSetting || spec?.bodyKind == "tire_band" || spec?.bodyKind == "batteryInfo") {
            VehicleSettingsReadOnlyEntrySheet(show = browseOpen, row = row, text = text,
                onDismiss = { browseOpen = false }, onUnavailable = { unavailable = true }, onOpen = onOpen)
        } else VehicleSettingEditor(show = browseOpen, spec = spec, current = row?.setting?.raw.orEmpty(), busy = false,
            onDismiss = { browseOpen = false }, onSelect = { _, _ -> unavailable = true },
            onDismissFinished = { if (!browseOpen) browsing = null }, text = text, readOnly = true)
        CouiOverlayDialog(show = unavailable, title = text(VehicleSettingsText.csd_read_only, emptyList()),
            summary = text(VehicleSettingsText.cv_not_available, emptyList()), onDismissRequest = { unavailable = false }) {
            DialogButtonBar(negative = DialogButtonBarAction(text(VehicleSettingsText.cv_cancel, emptyList()),
                onClick = { unavailable = false }),
                positive = DialogButtonBarAction(text(VehicleSettingsText.cv_confirm, emptyList()),
                recommended = true, onClick = { unavailable = false }))
        }
    }
    LaunchedEffect(searchFocus, searchFocusNonce) {
        val target = searchFocus ?: return@LaunchedEffect
        // Wait until the search overlay finishes dismissing and the page LazyColumn is mounted.
        snapshotFlow { latestContentReady }.first { it }
        repeat(2) { withFrameNanos { } }
        val currentModel = latestModel
        val groups = currentModel.groups.entries.toList()
        val groupIndex = groups.indexOfFirst { (_, rows) -> rows.any { it.definition.id == target } }
        val independentIndex = currentModel.independent.indexOfFirst { it.definition.id == target }
        if (groupIndex < 0 && independentIndex < 0) {
            latestOnHandled()
            return@LaunchedEffect
        }
        val group = groups.getOrNull(groupIndex)?.key
        val expandedNow = expandedCsv.split(',').filter(String::isNotBlank)
        val needsExpand = group != null && group.name !in expandedNow
        if (needsExpand && group != null) {
            expandedCsv = (expandedNow + group.name).distinct().joinToString(",")
        }
        repeat(2) { withFrameNanos { } }
        val itemIndex = latestLeadingCount + if (groupIndex >= 0) groupIndex else groups.size + independentIndex
        val viewportHeight = listState.layoutInfo.viewportSize.height.takeIf { it > 0 } ?: windowHeightPx.roundToInt()
        listState.animateScrollToItem(itemIndex, -(viewportHeight * 0.20f).roundToInt())
        if (needsExpand) {
            // COUI ExpandableGroupContent expand animation is 400ms.
            delay(420)
        }
        repeat(2) { withFrameNanos { } }
        // Fine-tune scroll so the specific target row lands in the upper-middle third of the screen.
        rowTopById[target]?.let { rowTop ->
            val desiredTop = windowHeightPx * 0.30f
            val delta = rowTop - desiredTop
            if (abs(delta) > 24f) {
                listState.animateScrollBy(delta)
                withFrameNanos { }
            }
        }
        highlightedId = target
        playSearchFocusFlash(flashAlpha)
        highlightedId = null
        latestOnHandled()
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
                MediaHomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp), animateHeight = false) {
                    Column {
                        val title = text(group.title, emptyList())
                        val count = rows.size.takeUnless { loading }
                        if (groupHeader != null) groupHeader(group, title, count, open, toggle)
                        else VehicleSettingsGroupHeader(title, count, open, groupIcon(group), toggle)
                        ExpandableGroupContent(expanded = open) {
                            Column(if (open) Modifier.dashboardCardHeight() else Modifier) {
                                CardListGroup {
                                    rows.forEach { row -> item(key = row.definition.id) {
                                        Box(Modifier.fillMaxWidth()
                                            .onGloballyPositioned { coords -> rowTopById[row.definition.id] = coords.positionInRoot().y }
                                            .searchFocusFlashOverlay(if (highlightedId == row.definition.id) flashAlpha.value else 0f, highlightColor, 12.dp)) {
                                            rowContent(row)
                                        }
                                    } }
                                }
                            }
                        }
                    }
                }
            }
        }
        model.independent.forEach { row -> item(row.definition.id) {
            MediaHomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup { item { Box(Modifier.fillMaxWidth()
                    .onGloballyPositioned { coords -> rowTopById[row.definition.id] = coords.positionInRoot().y }
                    .searchFocusFlashOverlay(if (highlightedId == row.definition.id) flashAlpha.value else 0f, highlightColor, 12.dp)) {
                    rowContent(row)
                } } }
            }
        } }
    }
    val host: @Composable (LazyListScope.() -> Unit, @Composable () -> Unit, androidx.compose.foundation.lazy.LazyListState) -> Unit = pageHost ?: { rows, overlays, state ->
        CouiPage(title = text(VehicleSettingsText.cv_title, emptyList()), modifier = modifier,
            onBack = onBack, bottomBar = bottomBar, overlays = overlays, listState = state, content = rows)
    }
    host(list, sharedOverlays, listState)
}
internal fun optionalVehicleSettingsSummary(summary: String?): String? =
    summary?.takeIf(String::isNotBlank)

@Composable
fun VehicleSettingsRow(
    row: ResolvedVehicleEntry,
    text: (Int, List<Any>) -> String,
    writingKeys: Set<String>,
    onOffer: (VehicleSetting, String) -> Unit,
    onEdit: (VehicleSetting) -> Unit,
    onOpen: (String) -> Unit,
    browseOnly: Boolean = false,
    onBrowse: () -> Unit = {},
) {
    fun string(id: Int, vararg args: Any) = text(id, args.toList())
    val setting = row.setting
    val title = string(row.definition.title)
    if (setting == null) {
        if (row.definition.kind == VehicleEntryKind.LocalSetting) {
            ArrowPreference(title = title, onClick = onBrowse)
            return
        }
        val hint = optionalVehicleSettingsSummary(vehicleEntryHint(row.definition.id)?.let { string(it) })
        val open = { if (row.canOpen) row.definition.destination?.let(onOpen) ?: onBrowse() }
        if (row.definition.id in vehicleEntryBetaIds) {
            VehicleBetaEntry(title, null, row.enabled, text, open, infoHint = hint)
        } else if (hint != null) {
            BasicComponent(
                content = {
                    Column(modifier = Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, style = COUITheme.textStyles.bodyL, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Spacer(Modifier.width(6.dp))
                            CouiInfoTooltip(title, hint)
                        }
                    }
                },
                endIcon = { Icon(io.github.suqi8.coui.kmp.icon.COUIIcons.ChevronForward, null, Modifier.size(18.dp)) },
                enabled = true,
                onClick = open,
            )
        } else ArrowPreference(title = title, enabled = true, onClick = open)
        return
    }
    val spec = setting.spec
    val writing = spec.rowKey in writingKeys
    val progress: (@Composable () -> Unit)? = if (writing) ({ CircularProgressIndicator(size = 18.dp) }) else null
    val raw = setting.raw
    val summary = settingDescriptor(spec, raw, setting.issue, setting.explanation, text)
    when {
        row.definition.destination != null -> ArrowPreference(title = title, summary = summary,
            enabled = row.canOpen, onClick = { if (row.canOpen) row.definition.destination?.let(onOpen) })
        row.definition.kind == VehicleEntryKind.LocalSetting || spec.bodyKind == "tire_band" || spec.bodyKind == "batteryInfo" ->
            ArrowPreference(title = title, summary = summary, enabled = row.canOpen, onClick = { if (row.canOpen) onBrowse() })
        spec.noState || spec.bodyKind.startsWith("speed:") || spec.control == VehicleControl.Palette || spec.bodyKind == "button_test" ->
            ArrowPreference(title = title, summary = summary, startAction = progress, enabled = !writing, onClick = { onEdit(spec) })
        spec.noWrite || spec.control == VehicleControl.Value -> BasicComponent(title = title, summary = summary, enabled = setting.supported)
        spec.control == VehicleControl.Switch -> SwitchLoadingPreference(checked = raw == "1",
            title = title, summary = summary, enabled = !writing && (row.canEdit || browseOnly), isLoading = writing,
            onCheckedChange = { onOffer(spec, if (it) "1" else "0") })
        spec.control == VehicleControl.Choice -> {
            val known = spec.options.indexOfFirst { it.first == raw }
            val offset = if (known < 0) 1 else 0
            val options = (if (offset == 1) listOf(string(VehicleSettingsText.cvp_choose_value)) else emptyList()) +
                spec.options.map { optionLabel(spec, it.first, text) }
            OverlayDropdownPreference(items = options, selectedIndex = if (known < 0) 0 else known,
                title = title, summary = summary, startAction = progress, enabled = !writing && (row.canOpen || browseOnly),
                onSelectedIndexChange = { spec.options.getOrNull(it - offset)?.let { option -> onOffer(spec, option.first) } })
        }
        spec.control == VehicleControl.Slider -> {
            val power = spec.bodyKind == "chargePower"
            val current = if (power) spec.options.indexOfFirst { it.first == raw }.takeIf { it >= 0 }?.toFloat() else raw.toFloatOrNull()
            var editing by remember(spec.rowKey) { mutableStateOf(false) }
            var draft by remember(spec.rowKey) { mutableStateOf(current ?: spec.range.start) }
            LaunchedEffect(current, spec.options, editing) { if (!editing) draft = current ?: spec.range.start }
            if (current == null || current !in spec.range) BasicComponent(title = title, summary = summary, enabled = false)
            else SliderPreference(value = draft, onValueChange = { editing = true; draft = it }, title = title, summary = summary, startAction = progress,
                valueText = if (power) spec.options.getOrNull(draft.roundToInt())?.first?.let { settingValueLabel(spec,it,text) }.orEmpty() else "${draft.roundToInt()}%",
                enabled = !writing && (row.canOpen || browseOnly), valueRange = spec.range, steps = spec.steps, onValueChangeFinished = {
                    val value = if (power) CouiVehicleSettingPolicy.chargePowerWriteValue(draft.roundToInt(),spec.options.mapNotNull { it.first.toIntOrNull() })
                        else { val step = if (spec.key == "soundEffectSetting.soundSize") 10 else 5; ((draft/step).roundToInt()*step).toString() }
                    if (value != null && value != raw) onOffer(spec,value)
                    editing = false
                    draft = current
                })
        }
    }
}
