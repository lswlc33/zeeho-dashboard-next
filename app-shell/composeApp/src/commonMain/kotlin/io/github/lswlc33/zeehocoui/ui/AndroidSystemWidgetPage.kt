package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.WidgetPreviewState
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
import org.jetbrains.compose.resources.stringResource
import kotlin.io.encoding.Base64

private data class WidgetTargetTab(val id: Int, val size: String)

/** Real bound instances and global defaults use the same shared form. */
@OptIn(ExperimentalResourceApi::class)
@Composable
internal fun AndroidSystemWidgetsPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("widgets", state, feedback.snackbar)
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(1) }
    var statsMode by remember { mutableIntStateOf(0) }
    var reset by remember { mutableStateOf(false) }
    var previewState by remember { mutableStateOf(WidgetPreviewState<JsonObject>()) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val sizes = listOf("1x1", "2x2", "4x2", "4x4")
    val widgets = session.data.systemRows("widgets")
    val instances = widgets.filter { it.systemLong("id") > 0L }
    val targetTabs = buildList {
        add(WidgetTargetTab(0, "4x2"))
        add(WidgetTargetTab(0, "4x4"))
        instances.forEach { row ->
            add(WidgetTargetTab(row.systemLong("id").toInt(), row.systemText("size")))
        }
    }
    val safeTab = selectedTab.coerceIn(0, targetTabs.lastIndex)
    val currentTab = targetTabs[safeTab]
    val id = currentTab.id
    val widget = widgets.firstOrNull { it.systemLong("id").toInt() == id } ?: widgets.firstOrNull()
    val effectiveSize = currentTab.size.takeIf { it in sizes } ?: "4x4"
    val charging = statsMode == 1
    val fieldsKey = when {
        effectiveSize == "4x4" && charging -> "stats4x4Charging"
        effectiveSize == "4x4" -> "stats4x4"
        effectiveSize == "4x2" && charging -> "stats4x2Charging"
        else -> "stats4x2"
    }
    val fields = if (effectiveSize == "4x4" || effectiveSize == "4x2")
        (widget?.get(fieldsKey) as? JsonArray).orEmpty().map { it.jsonPrimitive.content } else emptyList()
    val ready = widget != null && session.loaded && !session.busy
    fun set(field: String, value: String) {
        session.run("widget.set", systemArgs("id" to JsonPrimitive(id), "field" to JsonPrimitive(field), "value" to JsonPrimitive(value)))
    }
    val previewSizeKey = if (charging) "$effectiveSize:charging" else "$effectiveSize:daily"
    suspend fun reloadPreview() {
        val target = id
        val requested = effectiveSize
        val requestedCharging = charging
        val key = if (requestedCharging) "$requested:charging" else "$requested:daily"
        previewState = previewState.beginRead(target, key)
        try {
            session.protect {
                val result = session.port.read(
                    "widget_preview",
                    session.identity,
                    systemArgs(
                        "id" to JsonPrimitive(target),
                        "size" to JsonPrimitive(requested),
                        "charging" to JsonPrimitive(requestedCharging),
                    ),
                )
                if (session.identity.matches(session.port.repository?.state?.value ?: state) && target == id && key == previewSizeKey) {
                    previewState = previewState.acceptRead(target, key, result)
                }
            }
        } finally {
            previewState = previewState.finishRead(target, key)
        }
    }
    fun requestPreview() {
        if (!windowFocused || widget == null) return
        previewJob?.cancel()
        previewJob = scope.launch { reloadPreview() }
    }
    LaunchedEffect(widget, effectiveSize, charging, windowFocused) {
        if (windowFocused) requestPreview() else previewJob?.cancel()
    }
    val preview = previewState.snapshotFor(id, previewSizeKey)
    val previewLoading = previewState.loadingFor(id, previewSizeKey)
    val image = remember(preview) {
        preview?.takeIf { it.systemFlag("ok") }?.systemText("base64")
            ?.takeIf(String::isNotBlank)?.let { runCatching { Base64.decode(it).decodeToImageBitmap() }.getOrNull() }
    }
    val samplePreview = preview?.systemText("source") == "sample"
    val (pulling, onPullRefresh) = rememberCouiPullRefresh(session.refreshing || previewLoading) {
        session.refresh()
        requestPreview()
    }
    CouiPage(title = stringResource(Res.string.asp_coui_widgets), onBack = onBack, modifier = modifier, snackbarHostState = feedback.snackbar,
        refreshing = pulling, onRefresh = onPullRefresh, overlays = {
            CouiOverlayDialog(show = reset, title = stringResource(if (id == 0) Res.string.asp_cws_reset_global else Res.string.sys_panel_reset_instance), summary = stringResource(Res.string.sys_reset_body), onDismissRequest = { reset = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { reset = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) { reset = false; session.run("widget.reset", systemArgs("id" to JsonPrimitive(id))) })
            }
        }) {
        if (!session.loaded) {
            item("widget_initial") { SystemInitialRead(session) { session.refresh() } }
            return@CouiPage
        }
        item("widget_target_tabs") {
            val tabLabels = targetTabs.map { tab ->
                when {
                    tab.id == 0 && tab.size == "4x2" -> stringResource(Res.string.asp_cws_default_4x2)
                    tab.id == 0 -> stringResource(Res.string.asp_cws_default_4x4)
                    else -> stringResource(Res.string.sys_widget_instance, tab.size.replace('x', '×'), tab.id)
                }
            }
            ChipTabRow(
                tabs = tabLabels,
                selectedTabIndex = safeTab,
                onTabSelected = { selectedTab = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
        item("widget_preview") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_preview))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (image != null) Image(bitmap = image, contentDescription = stringResource(Res.string.asp_cws_preview), modifier = Modifier.widthIn(max = when (effectiveSize) { "1x1" -> 68.dp; "2x2" -> 140.dp; else -> 280.dp }).fillMaxWidth().aspectRatio(image.width.toFloat() / image.height).heightIn(max = 400.dp))
                    else if (previewLoading) LoadingPlaceholder(height = 200.dp)
                    else Text(stringResource(Res.string.asp_widget_preview_unavailable), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    if (image != null) Text(stringResource(if (samplePreview) Res.string.sys_panel_preview_sample else Res.string.sys_panel_preview_snapshot), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
        item("widget_appearance") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_appearance))
            AndroidSystemCard {
                item { AndroidSystemDropdown(Res.string.asp_cs_widget_theme,
                    listOf(Res.string.asp_cs_widget_dark_system, Res.string.asp_cs_widget_dark_light, Res.string.asp_cs_widget_dark_dark, Res.string.asp_cws_theme_white, Res.string.asp_cws_theme_black).map { stringResource(it) },
                    ((widget?.systemLong("dark") ?: -1) + 1).toInt(), { set("dark", (it - 1).toString()) }, ready) }
                item { AndroidSystemDropdown(Res.string.asp_cws_time_mode, listOf(stringResource(Res.string.asp_cws_time_relative), stringResource(Res.string.asp_cws_time_absolute)),
                    widget?.systemLong("timeMode")?.toInt() ?: 0, { set("timeMode", it.toString()) }, ready && widget?.systemFlag("showTime") == true) }
                item { AndroidSystemDropdown(Res.string.asp_cws_tap, listOf(stringResource(Res.string.asp_cws_tap_open), stringResource(Res.string.asp_cws_tap_refresh)),
                    widget?.systemLong("tap")?.toInt() ?: 0, { set("tap", it.toString()) }, ready) }
            }
        }
        item("widget_vehicle") {
            PreferenceCategory(title = stringResource(Res.string.asp_cs_widget_vehicle))
            val vin = widget?.systemText("vin").orEmpty()
            val vehicles = state.vehicles.distinctBy { it.ownerAccountId to it.vin }
            val missing = vin.isNotBlank() && vehicles.none { it.vin == vin }
            val choices = listOf("") + vehicles.map { it.vin } + if (missing) listOf(vin) else emptyList()
            val labels = listOf(stringResource(Res.string.asp_cs_widget_follow)) + vehicles.map { it.name.ifBlank { stringResource(Res.string.asp_cws_unnamed_vehicle) } } + if (missing) listOf(stringResource(Res.string.sys_panel_unavailable_vehicle, vin.takeLast(4))) else emptyList()
            AndroidSystemCard {
                item { AndroidSystemDropdown(Res.string.asp_cs_widget_vehicle,
                    labels, choices.indexOf(vin).coerceAtLeast(0),
                    { if (!missing || it != choices.lastIndex) set("vin", choices.getOrNull(it).orEmpty()) }, ready) }
                item { BasicComponent(title = stringResource(Res.string.asp_cws_effective_vehicle), summary = widget?.systemText("vehicle")?.takeIf(String::isNotBlank) ?: stringResource(Res.string.asp_cws_no_vehicle)) }
            }
        }
        item("widget_stats") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_stats))
            if (fields.isEmpty()) {
                AndroidSystemCard {
                    item { BasicComponent(title = stringResource(Res.string.asp_cws_no_stats)) }
                }
            } else {
                SegmentButton(
                    items = listOf(
                        stringResource(Res.string.asp_cws_state_daily),
                        stringResource(Res.string.asp_cws_state_charging),
                    ),
                    selectedIndex = statsMode,
                    onSelectedIndexChange = { statsMode = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
                val slotTitles = if (effectiveSize == "4x2") listOf(
                    Res.string.asp_cws_pos_top,
                    Res.string.asp_cws_pos_bottom,
                ) else listOf(
                    Res.string.asp_cws_pos_top_left,
                    Res.string.asp_cws_pos_top_center,
                    Res.string.asp_cws_pos_top_right,
                    Res.string.asp_cws_pos_bottom_left,
                    Res.string.asp_cws_pos_bottom_center,
                    Res.string.asp_cws_pos_bottom_right,
                )
                AndroidSystemCard {
                    fields.forEachIndexed { index, currentMetric ->
                        item(key = "${effectiveSize}_${statsMode}_$index") {
                            val currentLabel = androidWidgetMetricLabels[currentMetric]?.let { stringResource(it) }.orEmpty()
                            val entries = androidWidgetMetricGroups.map { group ->
                                DropdownEntry(
                                    items = group.map { (metricId, labelRes) ->
                                        val used = fields.indexOf(metricId)
                                        DropdownItem(
                                            text = stringResource(labelRes),
                                            selected = metricId == currentMetric,
                                            onClick = {
                                                if (index in fields.indices && ready && metricId != currentMetric) {
                                                    val next = fields.toMutableList()
                                                    if (used >= 0) next[used] = next[index]
                                                    next[index] = metricId
                                                    session.run(
                                                        "widget.stats",
                                                        systemArgs(
                                                            "id" to JsonPrimitive(id),
                                                            "size" to JsonPrimitive(effectiveSize),
                                                            "charging" to JsonPrimitive(charging),
                                                            "fields" to JsonArray(next.map(::JsonPrimitive)),
                                                        ),
                                                    )
                                                }
                                            },
                                        )
                                    },
                                )
                            }
                            CouiOverlayLifetime {
                                OverlayDropdownPreference(
                                    entries = entries,
                                    title = stringResource(slotTitles.getOrElse(index) { Res.string.asp_cws_slot }),
                                    summary = currentLabel,
                                    enabled = ready,
                                )
                            }
                        }
                    }
                }
            }
        }

        item("widget_reset") {
            AndroidSystemCard {
                item {
                    ArrowPreference(
                        title = stringResource(if (id == 0) Res.string.asp_cws_reset_global else Res.string.sys_panel_reset_instance),
                        enabled = ready,
                        onClick = { reset = true },
                    )
                }
            }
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

/** 下拉菜单按业务维度分组，COUI 自动在各 DropdownEntry 之间以横线分割且不展示分组标题。 */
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
        "remaining" to Res.string.asp_widget_remaining_label,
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
