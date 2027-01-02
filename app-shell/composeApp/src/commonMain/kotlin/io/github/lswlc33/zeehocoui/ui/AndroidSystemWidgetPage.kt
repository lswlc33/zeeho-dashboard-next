package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesState
import io.github.lswlc33.zeehocoui.surfaces.WidgetPreviewState
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy
import io.github.suqi8.coui.kmp.basic.*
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

private data class NativePreview(val image: ImageBitmap, val sample: Boolean, val updatedAt: Long, val compactStats: Boolean)

private fun JsonObject.studioState(ready: Boolean): SystemSurfacesState {
    fun metrics(key: String) = getValue(key).jsonArray.map { WidgetStudioPolicy.canonicalField(it.jsonPrimitive.content) }
    return SystemSurfacesState(
        androidWidget = true, supported = true, loaded = true, canEditPresentation = ready,
        darkMode = systemLong("dark").toInt(),
        mediumStats = metrics("stats4x2"), mediumChargingStats = metrics("stats4x2Charging"),
        stats = metrics("stats4x4"), chargingStats = metrics("stats4x4Charging"),
        design = SystemSurfaceDesign(
            smallStat = metrics("stats2x2").single(), smallChargingStat = metrics("stats2x2Charging").single(),
            mediumArt = systemFlag("mediumArt"),
            largeArt = systemFlag("largeArt"),
            mediumControls = systemFlag("mediumControls"),
            largeControls = systemFlag("largeControls"),
            accent = systemText("accent"),
        ),
    )
}

/** The shared editor changes one preference at a time. The native host owns inheritance and readback. */
private fun SystemSurfacesState.writeChange(next: SystemSurfacesState, set: (String, String) -> Unit) {
    fun flag(value: Boolean) = if (value) "1" else "0"
    val changed = next.design
    when {
        darkMode != next.darkMode -> set("dark", next.darkMode.toString())
        design.mediumArt != changed.mediumArt -> set("mediumArt", flag(changed.mediumArt))
        design.largeArt != changed.largeArt -> set("largeArt", flag(changed.largeArt))
        design.mediumControls != changed.mediumControls -> set("mediumControls", flag(changed.mediumControls))
        design.largeControls != changed.largeControls -> set("largeControls", flag(changed.largeControls))
        design.accent != changed.accent -> set("accent", changed.accent)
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
    val instances = widgets.filter { it.systemLong("id") > 0 }.map {
        WidgetEditTarget(it.systemText("size"), instanceId = it.systemLong("id").toInt())
    }
    val id = selectedId
    val widget = widgets.firstOrNull { it.systemLong("id").toInt() == id }
    val effectiveSize = if (id == 0) defaultSize else widget?.systemText("size").orEmpty()
    val size = WidgetStatSize.entries.firstOrNull { it.dimension == effectiveSize } ?: WidgetStatSize.Small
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
            ) {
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
        item("widget_target") {
            WidgetTargetPicker(WidgetEditTarget(effectiveSize, id.takeIf { it > 0 }), instances, ready) { target ->
                editingSlot = null
                selectedId = target.instanceId ?: 0
                if (!target.added) defaultSize = target.dimension
            }
        }
        item("widget_studio") {
            key(id, effectiveSize) {
                SystemSurfaceStudio(
                    state = studio, app = state, size = size, charging = charging, onChargingChange = { charging = it },
                    edit = { change -> studio.writeChange(change(studio), ::set) },
                    onSlotClick = { editingSlot = it }, androidSize = effectiveSize,
                    nativePreview = { AndroidWidgetPreview(preview, effectiveSize, charging, previewLoading, failed) },
                    platformOptions = { AndroidWidgetOptions(widget, state, studio, ::set) },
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
    StudioPreviewFrame {
        val image = preview?.image
        when {
            image != null -> Image(bitmap = image, contentDescription = stringResource(Res.string.asp_cws_preview),
                modifier = Modifier.widthIn(max = when (size) { "1x1" -> 68.dp; "2x2" -> 170.dp; else -> 320.dp })
                    .fillMaxWidth().aspectRatio(image.width.toFloat() / image.height).heightIn(max = 400.dp))
            loading -> LoadingPlaceholder(height = 200.dp)
            else -> Text(stringResource(Res.string.asp_widget_preview_unavailable), style = COUITheme.textStyles.bodyM,
                color = COUITheme.colorScheme.labelSecondary)
        }
        if (preview != null) {
            val source = if (preview.sample) stringResource(Res.string.sys_panel_preview_sample)
                else stringResource(Res.string.asp_cws_snapshot_at, systemTime(preview.updatedAt))
            StudioPreviewCaption(source, if (size == "1x1") null else charging)
            if (preview.compactStats) Text(stringResource(Res.string.widget_studio_compact_stats),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            if (loading) CircularProgressIndicator(size = 22.dp)
            if (failed) Text(stringResource(Res.string.asp_cws_preview_stale), style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.error)
        }
    }
}

@Composable
private fun AndroidWidgetOptions(
    widget: JsonObject, state: AppState, studio: SystemSurfacesState, set: (String, String) -> Unit,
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
        item {
            AndroidSystemDropdown(Res.string.asp_cws_tap,
                listOf(stringResource(Res.string.asp_cws_tap_open), stringResource(Res.string.asp_cws_tap_refresh)),
                widget.systemLong("tap").toInt(), { set("tap", it.toString()) }, ready)
        }
        item {
            AndroidSystemDropdown(Res.string.asp_cs_widget_vehicle, labels, choices.indexOf(vin),
                { if (!missing || it != choices.lastIndex) set("vin", choices[it]) }, ready)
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
