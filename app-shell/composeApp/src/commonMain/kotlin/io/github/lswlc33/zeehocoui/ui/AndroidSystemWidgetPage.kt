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

/** Real bound instances and global defaults use the same shared form. */
@OptIn(ExperimentalResourceApi::class)
@Composable
internal fun AndroidSystemWidgetsPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("widgets", state, feedback.snackbar)
    val scope = rememberCoroutineScope()
    var selectedTarget by remember { mutableIntStateOf(0) }
    var selectedSection by remember { mutableIntStateOf(0) }
    var size by remember { mutableIntStateOf(3) }
    var slot by remember { mutableIntStateOf(-1) }
    var reset by remember { mutableStateOf(false) }
    var previewState by remember { mutableStateOf(WidgetPreviewState<JsonObject>()) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val sizes = listOf("1x1", "2x2", "4x2", "4x4")
    val sizeLabels = listOf("1×1", "2×2", "4×2", "4×4")
    val widgets = session.data.systemRows("widgets")
    val widget = widgets.firstOrNull { it.systemLong("id").toInt() == selectedTarget } ?: widgets.firstOrNull()
    val id = widget?.systemLong("id")?.toInt() ?: 0
    val effectiveSize = widget?.systemText("size")?.takeIf { it in sizes } ?: sizes[size]
    val fieldsKey = if (effectiveSize == "4x4") "stats4x4" else "stats4x2"
    val fields = if (effectiveSize == "4x4" || effectiveSize == "4x2")
        (widget?.get(fieldsKey) as? JsonArray).orEmpty().map { it.jsonPrimitive.content } else emptyList()
    val ready = widget != null && session.loaded && !session.busy
    fun set(field: String, value: String) { session.run("widget.set", systemArgs("id" to JsonPrimitive(id), "field" to JsonPrimitive(field), "value" to JsonPrimitive(value))) }
    suspend fun reloadPreview() {
        val target = id
        val requested = effectiveSize
        previewState = previewState.beginRead(target, requested)
        try {
            session.protect {
                val result = session.port.read("widget_preview", session.identity, systemArgs("id" to JsonPrimitive(target), "size" to JsonPrimitive(requested)))
                if (session.identity.matches(session.port.repository?.state?.value ?: state) && target == id && requested == effectiveSize) {
                    previewState = previewState.acceptRead(target, requested, result)
                }
            }
        } finally {
            previewState = previewState.finishRead(target, requested)
        }
    }
    fun requestPreview() {
        if (!windowFocused || widget == null) return
        previewJob?.cancel()
        previewJob = scope.launch { reloadPreview() }
    }
    LaunchedEffect(widget, effectiveSize, windowFocused) {
        if (windowFocused) requestPreview() else previewJob?.cancel()
    }
    val preview = previewState.snapshotFor(id, effectiveSize)
    val previewLoading = previewState.loadingFor(id, effectiveSize)
    val image = remember(preview) {
        preview?.takeIf { it.systemFlag("ok") }?.systemText("base64")
            ?.takeIf(String::isNotBlank)?.let { runCatching { Base64.decode(it).decodeToImageBitmap() }.getOrNull() }
    }
    val samplePreview = preview?.systemText("source") == "sample"
    val previewTime = preview?.systemLong("updatedAt")?.takeIf { it > 0 }
    CouiPage(title = stringResource(Res.string.asp_coui_widgets), onBack = onBack, modifier = modifier, snackbarHostState = feedback.snackbar,
        onRefresh = { session.refresh(); requestPreview() }, overlays = {
            CouiOverlayDialog(show = reset, title = stringResource(if (id == 0) Res.string.asp_cws_reset_global else Res.string.sys_panel_reset_instance), summary = stringResource(Res.string.sys_reset_body), onDismissRequest = { reset = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { reset = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) { reset = false; session.run("widget.reset", systemArgs("id" to JsonPrimitive(id))) })
            }
            CouiBottomSheet(show = slot >= 0, title = stringResource(Res.string.asp_cws_stat_pick), onDismiss = { slot = -1 }) {
                Text(stringResource(Res.string.asp_cws_stat_swap), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(16.dp))
                AndroidSystemCard { androidWidgetMetrics.forEach { metric -> item(key = metric.first) {
                    val used = fields.indexOf(metric.first)
                    RadioButtonPreference(title = stringResource(metric.second), selected = used == slot,
                        summary = if (used >= 0 && used != slot) stringResource(Res.string.asp_cws_swap_slot, used + 1) else "",
                        onClick = {
                            if (slot in fields.indices && ready) {
                                val next = fields.toMutableList()
                                if (used >= 0) next[used] = next[slot]
                                next[slot] = metric.first
                                session.run("widget.stats", systemArgs("id" to JsonPrimitive(id), "size" to JsonPrimitive(effectiveSize), "fields" to JsonArray(next.map(::JsonPrimitive))))
                            }
                            slot = -1
                        })
                } } }
            }
        }) {
        item("widget_target") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_target))
            AndroidSystemCard {
                item { AndroidSystemDropdown(Res.string.asp_cws_target, widgets.map { row ->
                    if (row.systemLong("id") == 0L) stringResource(Res.string.asp_cws_global) else stringResource(Res.string.sys_widget_instance, row.systemText("size"), row.systemLong("id").toInt())
                }, widgets.indexOfFirst { it.systemLong("id").toInt() == id }.coerceAtLeast(0), { selectedTarget = widgets[it].systemLong("id").toInt(); selectedSection = 0; slot = -1 }, ready) }
                item { BasicComponent(
                    title = stringResource(Res.string.feedback_widget_tips_global_title),
                    summary = stringResource(Res.string.feedback_widget_tips_global_summary),
                    endActions = { WidgetInfoTooltip(Res.string.feedback_widget_tips_global_help) },
                ) }
                item { AndroidSystemDropdown(Res.string.asp_cws_preview_size, sizeLabels, sizes.indexOf(effectiveSize).coerceAtLeast(0), { size = it; slot = -1 }, ready && id == 0) }
            }
        }
        item("widget_preview") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_preview))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (image != null) Image(bitmap = image, contentDescription = stringResource(Res.string.asp_cws_preview), modifier = Modifier.widthIn(max = when (effectiveSize) { "1x1" -> 68.dp; "2x2" -> 140.dp; else -> 280.dp }).fillMaxWidth().aspectRatio(image.width.toFloat() / image.height).heightIn(max = 400.dp))
                    else if (!previewLoading) Text(stringResource(Res.string.asp_widget_preview_unavailable), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    if (image != null) Text(stringResource(if (samplePreview) Res.string.sys_panel_preview_sample else Res.string.sys_panel_preview_snapshot), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    if (!samplePreview && previewTime != null) Text(stringResource(Res.string.sys_panel_preview_at, systemTime(previewTime)), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(Res.string.feedback_widget_tips_preview_summary), modifier = Modifier.weight(1f), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        if (previewLoading) CircularProgressIndicator(size = 22.dp)
                        WidgetInfoTooltip(Res.string.feedback_widget_tips_preview_help)
                    }
                    BasicComponent(title = stringResource(Res.string.asp_cws_reload), enabled = ready, onClick = { session.run("widget.refresh"); requestPreview() })
                }
            }
        }
        item("widget_step") {
            AndroidSystemCard {
                item {
                    AndroidSystemDropdown(
                        Res.string.asp_cws_target,
                        listOf(
                            Res.string.asp_cws_appearance,
                            Res.string.asp_cws_stats,
                            Res.string.asp_cws_wallpaper,
                            Res.string.asp_cws_add,
                        ).map { stringResource(it) },
                        selectedSection.coerceIn(0, 3),
                        { selectedSection = it },
                        ready,
                    )
                }
            }
        }
        if (selectedSection == 0) item("widget_appearance") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_appearance))
            AndroidSystemCard {
                item { AndroidSystemDropdown(Res.string.asp_cs_widget_theme,
                    listOf(Res.string.asp_cs_widget_dark_system, Res.string.asp_cs_widget_dark_light, Res.string.asp_cs_widget_dark_dark, Res.string.asp_cws_theme_white, Res.string.asp_cws_theme_black).map { stringResource(it) },
                    ((widget?.systemLong("dark") ?: -1) + 1).toInt(), { set("dark", (it - 1).toString()) }, ready) }
                item { SwitchPreference(title = stringResource(Res.string.asp_cs_widget_name), checked = widget?.systemFlag("showName") == true, enabled = ready, onCheckedChange = { set("showName", if (it) "1" else "0") }) }
                item { SwitchPreference(title = stringResource(Res.string.asp_cs_widget_time), checked = widget?.systemFlag("showTime") == true, enabled = ready, onCheckedChange = { set("showTime", if (it) "1" else "0") }) }
                item { AndroidSystemDropdown(Res.string.asp_cws_time_mode, listOf(stringResource(Res.string.asp_cws_time_relative), stringResource(Res.string.asp_cws_time_absolute)),
                    widget?.systemLong("timeMode")?.toInt() ?: 0, { set("timeMode", it.toString()) }, ready && widget?.systemFlag("showTime") == true) }
                item { AndroidSystemDropdown(Res.string.asp_cws_tap, listOf(stringResource(Res.string.asp_cws_tap_open), stringResource(Res.string.asp_cws_tap_refresh)),
                    widget?.systemLong("tap")?.toInt() ?: 0, { set("tap", it.toString()) }, ready) }
            }
        }
        if (selectedSection == 1) item("widget_vehicle") {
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
        if (selectedSection == 1) item("widget_stats") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_stats))
            AndroidSystemCard {
                if (fields.isEmpty()) item { BasicComponent(title = stringResource(Res.string.asp_cws_no_stats)) }
                else {
                    item { BasicComponent(
                        title = stringResource(if (effectiveSize == "4x2") Res.string.asp_cws_stats_order_two else Res.string.asp_cws_stats_order_six),
                        summary = stringResource(Res.string.feedback_widget_tips_unknown_summary),
                        endActions = { WidgetInfoTooltip(Res.string.feedback_widget_tips_stats_help) },
                    ) }
                    fields.forEachIndexed { index, metric -> item(key = index) {
                        ArrowPreference(title = stringResource(Res.string.asp_cws_slot, index + 1), summary = androidWidgetMetrics.firstOrNull { it.first == metric }?.let { stringResource(it.second) }.orEmpty(),
                            enabled = ready, onClick = { slot = index })
                    } }
                }
            }
        }
        if (selectedSection == 2) item("widget_wallpaper") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_wallpaper))
            AndroidSystemCard {
                item { BasicComponent(
                    title = stringResource(Res.string.feedback_widget_tips_wallpaper_title),
                    summary = stringResource(Res.string.feedback_widget_tips_wallpaper_summary),
                    endActions = { WidgetInfoTooltip(Res.string.feedback_widget_tips_wallpaper_help) },
                ) }
                item { ArrowPreference(title = stringResource(Res.string.asp_cws_system_wallpaper), onClick = { session.run("settings.wallpaper") }) }
            }
        }
        if (selectedSection == 3) item("widget_reset") { AndroidSystemCard { item { ArrowPreference(title = stringResource(if (id == 0) Res.string.asp_cws_reset_global else Res.string.sys_panel_reset_instance), enabled = ready, onClick = { reset = true }) } } }
        if (selectedSection == 3) item("widget_pin") {
            PreferenceCategory(title = stringResource(Res.string.asp_cws_add))
            AndroidSystemCard { sizes.forEachIndexed { index, pinSize -> item(key = pinSize) {
                BasicComponent(title = stringResource(Res.string.asp_cws_add_size, sizeLabels[index]), summary = stringResource(Res.string.asp_cws_pin_hint), enabled = session.data.systemFlag("pinSupported") && ready,
                    onClick = { session.run("widget.pin", systemArgs("size" to JsonPrimitive(pinSize))) })
            } } }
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

private val androidWidgetMetrics: List<Pair<String, StringResource>> = listOf(
    "today" to Res.string.asp_widget_today_ride, "last" to Res.string.asp_widget_last_ride, "duration" to Res.string.asp_widget_duration_label,
    "tireFront" to Res.string.asp_widget_front_tire_label, "tireRear" to Res.string.asp_widget_rear_tire_label, "tirePair" to Res.string.asp_widget_tire_today,
    "integral" to Res.string.asp_widget_integral, "total" to Res.string.asp_widget_total_mile_label, "voltage" to Res.string.asp_widget_voltage_label,
    "power" to Res.string.asp_widget_power_label, "soc" to Res.string.asp_widget_soc_label, "current" to Res.string.asp_widget_current_label,
    "chargeState" to Res.string.asp_widget_charge_state_label, "fullAt" to Res.string.asp_widget_full_at_label, "charged" to Res.string.asp_widget_charged_label,
    "unread" to Res.string.asp_widget_unread_label, "tireTempFront" to Res.string.asp_widget_tire_temp_front_label, "tireTempRear" to Res.string.asp_widget_tire_temp_rear_label,
    "range" to Res.string.asp_widget_range_label, "batteryTemp" to Res.string.asp_widget_battery_temp_label, "soh" to Res.string.asp_widget_battery_soh_label,
    "chargeCount" to Res.string.asp_widget_charge_count_label, "chargeDays" to Res.string.asp_widget_charge_days_label, "chargeKm" to Res.string.asp_widget_charge_km_label,
    "chargeUsed" to Res.string.asp_widget_charge_used_label, "per10" to Res.string.asp_widget_per_10_label, "remaining" to Res.string.asp_widget_remaining_label, "perAh" to Res.string.asp_widget_per_ah_label,
)
