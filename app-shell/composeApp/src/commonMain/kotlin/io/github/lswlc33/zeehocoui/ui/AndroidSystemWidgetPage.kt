package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesState
import io.github.lswlc33.zeehocoui.surfaces.WidgetPreviewState
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.io.encoding.Base64

private data class WidgetTargetTab(val id: Int, val size: String)

private data class NativePreview(val image: ImageBitmap, val sample: Boolean, val updatedAt: Long, val compactStats: Boolean)

private fun JsonObject.studioState(ready: Boolean): SystemSurfacesState {
    fun metrics(key: String) = getValue(key).jsonArray.map { WidgetStudioPolicy.canonicalField(it.jsonPrimitive.content) }
    return SystemSurfacesState(
        androidWidget = true, supported = true, loaded = true, canEditPresentation = ready,
        darkMode = systemLong("dark").toInt(), showName = systemFlag("showName"),
        showTime = systemFlag("showTime") && systemLong("timeMode") != 2L,
        statsHidden = systemFlag("statsHidden"),
        mediumStats = metrics("stats4x2"), mediumChargingStats = metrics("stats4x2Charging"),
        stats = metrics("stats4x4"), chargingStats = metrics("stats4x4Charging"),
        design = SystemSurfaceDesign(
            smallStat = metrics("stats2x2").single(), smallChargingStat = metrics("stats2x2Charging").single(),
            mediumArt = systemFlag("mediumArt"),
            largeArt = systemFlag("largeArt"),
            mediumControls = systemFlag("mediumControls"),
            largeControls = systemFlag("largeControls"),
            accent = systemText("accent"),
            tripKm = systemLong("tripKm").toInt(), reserveKm = systemLong("reserveKm").toInt(),
        ),
    )
}

/** The shared editor changes one preference at a time. The native host owns inheritance and readback. */
private fun SystemSurfacesState.writeChange(next: SystemSurfacesState, set: (String, String) -> Unit) {
    fun flag(value: Boolean) = if (value) "1" else "0"
    val changed = next.design
    when {
        darkMode != next.darkMode -> set("dark", next.darkMode.toString())
        showName != next.showName -> set("showName", flag(next.showName))
        showTime != next.showTime -> set("showTime", flag(next.showTime))
        statsHidden != next.statsHidden -> set("statsHidden", flag(next.statsHidden))
        design.mediumArt != changed.mediumArt -> set("mediumArt", flag(changed.mediumArt))
        design.largeArt != changed.largeArt -> set("largeArt", flag(changed.largeArt))
        design.mediumControls != changed.mediumControls -> set("mediumControls", flag(changed.mediumControls))
        design.largeControls != changed.largeControls -> set("largeControls", flag(changed.largeControls))
        design.accent != changed.accent -> set("accent", changed.accent)
        design.tripKm != changed.tripKm -> set("tripKm", changed.tripKm.toString())
        design.reserveKm != changed.reserveKm -> set("reserveKm", changed.reserveKm.toString())
    }
}

@OptIn(ExperimentalResourceApi::class)
@Composable
internal fun AndroidSystemWidgetsPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("widgets", state, feedback.snackbar)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val scope = rememberCoroutineScope()
    var selectedId by remember { mutableIntStateOf(0) }
    var defaultSize by remember { mutableStateOf("4x2") }
    val widgets = session.data.systemRows("widgets")
    val targetTabs = buildList {
        listOf("1x1", "2x2", "4x2", "4x4").forEach { add(WidgetTargetTab(0, it)) }
        for (row in widgets) {
            val instanceId = row.systemLong("id").toInt()
            if (instanceId > 0) add(WidgetTargetTab(instanceId, row.systemText("size")))
        }
    }
    val id = selectedId
    val widget = widgets.firstOrNull { it.systemLong("id").toInt() == id }
    val effectiveSize = if (id == 0) defaultSize else widget?.systemText("size").orEmpty()
    val size = when (effectiveSize) {
        "4x4" -> WidgetStatSize.Large
        "4x2" -> WidgetStatSize.Medium
        else -> WidgetStatSize.Small
    }
    val ready = session.loaded && widget != null && !session.busy
    val studio = remember(widget, ready) { widget?.studioState(ready) }
    var charging by remember(id, effectiveSize) { mutableStateOf(false) }
    var reset by remember(widget, effectiveSize) { mutableStateOf(false) }
    var editingSlot by remember(widget, effectiveSize, charging) { mutableStateOf<WidgetStatSlot?>(null) }

    fun canWrite() = ready && !session.busy && selectedId == id && (id != 0 || defaultSize == effectiveSize) &&
        session.data.systemRows("widgets").any { it == widget }
    fun set(field: String, value: String) {
        if (!canWrite()) return
        session.run("widget.set", systemArgs("id" to JsonPrimitive(id), "field" to JsonPrimitive(field), "value" to JsonPrimitive(value)))
    }
    LaunchedEffect(session.loaded, id, widget) {
        if (session.loaded && id != 0 && widget == null) {
            selectedId = 0
            scope.launch { feedback.snackbar.showSnackbar(getString(Res.string.asp_cws_instance_removed)) }
        }
    }

    // Keep a good snapshot over focus changes or failed refreshes, never across configuration changes.
    val previewKey = if (charging) "$effectiveSize:charging" else "$effectiveSize:daily"
    var previewState by remember(session, widget) { mutableStateOf(WidgetPreviewState<NativePreview>()) }
    var failed by remember(session, widget, previewKey) { mutableStateOf(false) }
    var generation by remember { mutableLongStateOf(0L) }
    var refresh by remember { mutableIntStateOf(0) }
    fun refreshStudio() {
        if (session.busy) return
        session.refresh()
        refresh++
    }
    LaunchedEffect(session, windowFocused) {
        if (windowFocused && session.loaded) refreshStudio()
    }
    LaunchedEffect(session, widget, previewKey, windowFocused, ready, refresh) {
        if (!windowFocused || !ready || session.busy) return@LaunchedEffect
        val request = ++generation
        previewState = previewState.beginRead(id, previewKey)
        failed = false
        try {
            session.protect {
                val result = session.port.read(
                    "widget_preview", session.identity,
                    systemArgs(
                        "id" to JsonPrimitive(id), "size" to JsonPrimitive(effectiveSize),
                        "charging" to if (effectiveSize == "1x1") JsonNull else JsonPrimitive(charging),
                    ),
                )
                currentCoroutineContext().ensureActive()
                if (!result.systemFlag("ok") || result.systemLong("widgetId") != id.toLong() ||
                    result.systemText("size") != effectiveSize) return@protect
                val sample = when (result.systemText("source")) {
                    "sample" -> true
                    "snapshot" -> false
                    else -> return@protect
                }
                val image = withContext(Dispatchers.Default) {
                    Base64.decode(result.systemText("base64")).decodeToImageBitmap()
                }
                if (request == generation && session.identity.matches(session.port.repository?.state?.value ?: state)) {
                    previewState = previewState.acceptRead(id, previewKey, NativePreview(
                        image, sample, result.systemLong("updatedAt"), result.systemFlag("compactStats"),
                    ))
                }
            }
        } finally {
            if (request == generation) {
                failed = isActive && previewState.loadingFor(id, previewKey)
                previewState = previewState.finishRead(id, previewKey)
            }
        }
    }
    val preview = previewState.snapshotFor(id, previewKey)
    val previewLoading = previewState.loadingFor(id, previewKey)
    val (pulling, onPullRefresh) = rememberCouiPullRefresh(session.refreshing || previewLoading) {
        refreshStudio()
    }
    CouiPage(
        title = stringResource(Res.string.widget_studio_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, refreshing = pulling, onRefresh = onPullRefresh,
        overlays = {
            val slot = editingSlot
            val fields = slot?.let { studio?.widgetStats(it.size, it.charging) }.orEmpty()
            CouiBottomSheet(
                show = slot != null && ready, title = stringResource(Res.string.asp_cws_stat_pick),
                subtitle = slot?.description(), onDismiss = { editingSlot = null },
                endAction = { WidgetInfoTooltip(Res.string.asp_cws_stats_help) },
            ) {
                AndroidSystemHint(Res.string.feedback_widget_tips_unknown_summary)
                androidWidgetMetricGroups.forEach { group ->
                    AndroidSystemCard {
                        group.forEach { (metric, label) ->
                            item(key = metric) {
                                val used = fields.indexOf(metric)
                                val selected = used == slot?.index
                                RadioButtonPreference(
                                    title = stringResource(label), selected = selected, enabled = ready,
                                    summary = if (used >= 0 && !selected) stringResource(Res.string.asp_cws_swap_slot, used + 1) else null,
                                    onClick = {
                                        if (studio != null && slot != null && editingSlot == slot &&
                                            slot.charging == charging && canWrite() && !selected) {
                                            val next = slot.replace(studio, metric).widgetStats(size, charging)
                                            session.run("widget.stats", systemArgs(
                                                "id" to JsonPrimitive(id), "size" to JsonPrimitive(effectiveSize),
                                                "charging" to JsonPrimitive(charging),
                                                "fields" to JsonArray(next.map { JsonPrimitive(WidgetStudioPolicy.nativeField(it)) }),
                                            ))
                                        }
                                        editingSlot = null
                                    },
                                )
                            }
                        }
                    }
                }
            }
            CouiOverlayDialog(
                show = reset, onDismissRequest = { reset = false },
                title = stringResource(if (id == 0) Res.string.asp_cws_reset_global else Res.string.sys_panel_reset_instance),
                summary = stringResource(if (id == 0) Res.string.asp_cws_reset_global_body else Res.string.sys_reset_body),
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { reset = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) {
                        if (reset && canWrite()) session.run("widget.reset", systemArgs("id" to JsonPrimitive(id)))
                        reset = false
                    },
                )
            }
        },
    ) {
        if (!session.loaded || widget == null || studio == null) {
            item("widget_initial") { SystemInitialRead(session) { session.refresh() } }
            return@CouiPage
        }
        item("widget_target_tabs") {
            ChipTabRow(
                tabs = targetTabs.map { tab ->
                    when {
                        tab.id != 0 -> stringResource(Res.string.sys_widget_instance, tab.size.replace('x', '×'), tab.id)
                        tab.size == "1x1" -> stringResource(Res.string.asp_cws_default_1x1)
                        tab.size == "2x2" -> stringResource(Res.string.asp_cws_default_2x2)
                        tab.size == "4x2" -> stringResource(Res.string.asp_cws_default_4x2)
                        else -> stringResource(Res.string.asp_cws_default_4x4)
                    }
                },
                selectedTabIndex = targetTabs.indexOf(WidgetTargetTab(id, effectiveSize)),
                onTabSelected = { index ->
                    val tab = targetTabs[index]
                    selectedId = tab.id
                    if (tab.id == 0) defaultSize = tab.size
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (id == 0) Res.string.feedback_widget_tips_global_summary else Res.string.asp_cws_instance_hint),
                    modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                )
                WidgetInfoTooltip(Res.string.asp_cws_scope_help)
            }
        }
        item("widget_studio") {
            key(id, effectiveSize) {
                SystemSurfaceStudio(
                    state = studio, app = state, size = size, exampleCharging = charging,
                    onSizeChange = {}, onExampleChange = { charging = it == true },
                    edit = { change -> studio.writeChange(change(studio), ::set) },
                    onSlotClick = { editingSlot = it }, androidSize = effectiveSize,
                    nativePreview = { AndroidWidgetPreview(preview, effectiveSize, charging, previewLoading, failed) },
                    platformOptions = { AndroidWidgetOptions(widget, state, studio, effectiveSize, ::set) },
                    metricLabel = { stringResource(androidWidgetMetricLabels[it] ?: Res.string.asp_unknown) },
                )
            }
        }
        item("widget_reset") {
            AndroidSystemCard {
                item {
                    ArrowPreference(
                        title = stringResource(if (id == 0) Res.string.asp_cws_reset_global else Res.string.sys_panel_reset_instance),
                        enabled = ready, onClick = { reset = true },
                    )
                }
            }
        }
    }
}

@Composable
private fun AndroidWidgetPreview(
    preview: NativePreview?, size: String, charging: Boolean, loading: Boolean, failed: Boolean,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val image = preview?.image
            when {
                image != null -> Image(bitmap = image, contentDescription = stringResource(Res.string.asp_cws_preview),
                    modifier = Modifier.widthIn(max = when (size) { "1x1" -> 68.dp; "2x2" -> 140.dp; else -> 280.dp })
                        .fillMaxWidth().aspectRatio(image.width.toFloat() / image.height).heightIn(max = 400.dp))
                loading -> LoadingPlaceholder(height = 200.dp)
                else -> Text(stringResource(Res.string.asp_widget_preview_unavailable), style = COUITheme.textStyles.bodyM,
                    color = COUITheme.colorScheme.labelSecondary)
            }
            if (preview != null) {
                val source = if (preview.sample) stringResource(Res.string.sys_panel_preview_sample)
                    else stringResource(Res.string.asp_cws_snapshot_at, systemTime(preview.updatedAt))
                Text(when {
                    size == "1x1" -> source
                    charging -> stringResource(Res.string.asp_cws_preview_charging, source)
                    else -> stringResource(Res.string.asp_cws_preview_daily, source)
                }, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                if (preview.compactStats) Text(stringResource(Res.string.widget_studio_compact_stats),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                if (loading) CircularProgressIndicator(size = 22.dp)
                if (failed) Text(stringResource(Res.string.asp_cws_preview_stale), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.error)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.feedback_widget_tips_preview_summary), modifier = Modifier.weight(1f),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                WidgetInfoTooltip(Res.string.feedback_widget_tips_preview_help)
            }
        }
    }
}

@Composable
private fun AndroidWidgetOptions(
    widget: JsonObject, state: AppState, studio: SystemSurfacesState, size: String, set: (String, String) -> Unit,
) {
    val ready = studio.canEditPresentation
    val vin = widget.systemText("vin")
    val vehicles = state.vehicles.distinctBy { it.ownerAccountId to it.vin }
    val missing = vin.isNotBlank() && vehicles.none { it.vin == vin }
    val choices = listOf("") + vehicles.map { it.vin } + if (missing) listOf(vin) else emptyList()
    val labels = listOf(stringResource(Res.string.asp_cs_widget_follow)) + vehicles.map {
        it.name.ifBlank { stringResource(Res.string.asp_cws_unnamed_vehicle) }
    } + if (missing) listOf(stringResource(Res.string.sys_panel_unavailable_vehicle, vin.takeLast(4))) else emptyList()
    PreferenceCategory(title = stringResource(Res.string.asp_cws_appearance))
    AndroidSystemCard {
        if (size != "1x1" && studio.showTime) item {
            AndroidSystemDropdown(Res.string.asp_cws_time_mode,
                listOf(stringResource(Res.string.asp_cws_time_relative), stringResource(Res.string.asp_cws_time_absolute)),
                widget.systemLong("timeMode").toInt(), { set("timeMode", it.toString()) }, ready)
        }
        item {
            AndroidSystemDropdown(Res.string.asp_cws_tap,
                listOf(stringResource(Res.string.asp_cws_tap_open), stringResource(Res.string.asp_cws_tap_refresh)),
                widget.systemLong("tap").toInt(), { set("tap", it.toString()) }, ready)
        }
        item {
            AndroidSystemDropdown(Res.string.asp_cs_widget_vehicle, labels, choices.indexOf(vin),
                { if (!missing || it != choices.lastIndex) set("vin", choices[it]) }, ready)
        }
        item {
            BasicComponent(title = stringResource(Res.string.asp_cws_effective_vehicle),
                summary = widget.systemText("vehicle").ifBlank { stringResource(Res.string.asp_cws_no_vehicle) },
                endActions = { WidgetInfoTooltip(Res.string.asp_cws_vehicle_help) })
        }
    }
}

@Composable
private fun WidgetInfoTooltip(help: StringResource) {
    val state = rememberTooltipState()
    val scope = rememberCoroutineScope()
    val description = stringResource(Res.string.feedback_widget_tips_info_label)
    TooltipBox(
        state = state,
        tooltip = { Tooltip(text = stringResource(help), mode = TooltipMode.Info) },
        dismissOnTouchOutside = true,
        enableUserInput = true,
    ) {
        IconButton(onClick = { scope.launch { state.show() } }, modifier = Modifier.semantics { contentDescription = description }) {
            Icon(COUIIcons.Info, null, Modifier.size(20.dp), tint = COUITheme.colorScheme.labelSecondary)
        }
    }
}

/** Group the Android catalogue in the slot picker; IDs here are shared editor IDs. */
private val androidWidgetMetricGroups: List<List<Pair<String, StringResource>>> = listOf(
    listOf(
        "power" to Res.string.asp_widget_power_label,
        "current" to Res.string.asp_widget_current_label,
        "charged" to Res.string.asp_widget_charged_label,
        "fullAt" to Res.string.asp_widget_full_at_label,
        "fullMin" to Res.string.asp_widget_full_min_label,
        "chargeState" to Res.string.asp_widget_charge_state_label,
    ),
    listOf(
        "soc" to Res.string.asp_widget_soc_label,
        "voltage" to Res.string.asp_widget_voltage_label,
        "batteryTemp" to Res.string.asp_widget_battery_temp_label,
        "chargeCount" to Res.string.asp_widget_charge_count_label,
    ),
    listOf(
        "today" to Res.string.asp_widget_today_ride,
        "last" to Res.string.asp_widget_last_ride,
        "duration" to Res.string.asp_widget_duration_label,
        "total" to Res.string.asp_widget_total_mile_label,
        "monthMile" to Res.string.asp_widget_month_mile_label,
        "monthDays" to Res.string.asp_widget_month_days_label,
        "monthDuration" to Res.string.asp_widget_month_duration_label,
        "maxSpeed" to Res.string.asp_widget_max_speed_label,
        "avgSpeed" to Res.string.asp_widget_avg_speed_label,
    ),
    listOf(
        "range" to Res.string.asp_widget_remaining_label,
        "chargeDays" to Res.string.asp_widget_charge_days_label,
        "chargeKm" to Res.string.asp_widget_charge_km_label,
        "chargeUsed" to Res.string.asp_widget_charge_used_label,
        "per10" to Res.string.asp_widget_per_10_label,
        "perAh" to Res.string.asp_widget_per_ah_label,
    ),
    listOf(
        "tirePair" to Res.string.asp_widget_tire_today,
        "tireFront" to Res.string.asp_widget_front_tire_label,
        "tireRear" to Res.string.asp_widget_rear_tire_label,
        "tireTempPair" to Res.string.asp_widget_tire_temp_pair_label,
        "tireTempFront" to Res.string.asp_widget_tire_temp_front_label,
        "tireTempRear" to Res.string.asp_widget_tire_temp_rear_label,
    ),
    listOf(
        "integral" to Res.string.asp_widget_integral,
        "fans" to Res.string.asp_widget_fans_label,
        "follows" to Res.string.asp_widget_follows_label,
        "carbon" to Res.string.asp_widget_carbon_label,
        "posts" to Res.string.asp_widget_posts_label,
    ),
)

private val androidWidgetMetricLabels: Map<String, StringResource> =
    androidWidgetMetricGroups.flatten().toMap()
