package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import io.github.lswlc33.zeehocoui.battery.BatteryHistoryIdentity
import io.github.lswlc33.zeehocoui.battery.BatteryHistoryState
import io.github.lswlc33.zeehocoui.battery.BatteryHistorySections
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import io.github.lswlc33.zeehoshared.BatteryChargeSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** 电池详情：电池健康、电量历史、OCV、逐次充电，顺序与旧面板一致。 */
@Composable
fun CouiBatteryPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val identity = couiBatteryIdentity(state)
    var range by remember(identity) { mutableStateOf("24h") }
    var refresh by remember(identity) { mutableIntStateOf(0) }
    val (data, loading) = rememberCouiBatteryData(repository, state, range, refresh)
    // Reset the holder during composition, before a replacement effect can start: a new account,
    // owner, VIN, epoch, range or result must never render the previous projection for one frame.
    var analysis by remember(identity, range, data) { mutableStateOf<BatteryAnalysis?>(null) }
    var projectionError by remember(identity, range, data) { mutableStateOf(false) }
    val emptyAnalysis = remember { BatteryAnalysis() }
    LaunchedEffect(identity, range, data) {
        try {
            val next = withContext(Dispatchers.Default) { data.sharedBatteryAnalysis() }
            currentCoroutineContext().ensureActive()
            if (couiBatteryIdentity(repository.state.value) == identity) analysis = next
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (couiBatteryIdentity(repository.state.value) == identity) projectionError = true
        }
    }
    val pageLoading = loading || analysis == null && !projectionError
    var selected by remember(identity) { mutableStateOf<String?>(null) }
    var settings by remember(identity) { mutableStateOf(false) }
    val (pulling, pull) = rememberCouiPullRefresh(pageLoading) { refresh++ }
    CouiPage(title = stringResource(R.string.cb_title), subtitle = state.vehicle?.name.orEmpty(), modifier = modifier,
        onBack = onBack, refreshing = pulling, onRefresh = pull,
        actions = { SmallSecondaryButton(stringResource(R.string.cb_settings)) { settings = true } },
        overlays = {
            CouiChargeSessionSheet(show = selected != null, session = data.ledger.sessions.firstOrNull { it.id == selected },
                data = data, onDismiss = { selected = null })
            CouiBatterySettingsSheet(settings, repository, state, data.nominal, data.scale == 2, data.ledger, { settings = false }) { refresh++ }
        }) {
        item("battery_shared_sections") {
            BatteryHistorySections(
                state = BatteryHistoryState(
                    identity = BatteryHistoryIdentity(state.currentAccountId.orEmpty(), state.vehicle?.ownerAccountId.orEmpty(),
                        state.selectedVin.orEmpty(), state.accountEpoch.toLong(), state.vehicleEpoch.toLong()),
                    vehicleName = state.vehicle?.name.orEmpty(), range = range, loading = pageLoading,
                    error = data.error || projectionError, analysis = analysis ?: emptyAnalysis, readOnly = state.demo,
                ),
                onRangeChange = { range = it }, onOpenChargeSession = { selected = it },
                formatTime = { couiHistoryTime(it, short = true) },
            )
        }
    }
}

/** Bridge result adapter only. Storage/identity fences and the exact calculator remain in CouiBatteryStore. */
internal fun CouiBatteryData.sharedBatteryAnalysis(): BatteryAnalysis {
    fun JSONObject.sharedObject(): JsonObject = Json.parseToJsonElement(toString()) as JsonObject
    return BatteryAnalysis(history = history.sharedObject(), summaries = summaries.mapValues { it.value.sharedObject() },
        displaySummaries = displaySummaries.mapValues { it.value.sharedObject() }, capacity = capacity?.sharedObject(),
        health = health?.sharedObject(), ocv = ocv?.sharedObject(), nominal = nominal.sharedObject(), scale = scale, limited = limited,
        sessions = ledger.sessions.map { session -> BatteryChargeSession(session.id, session.fromMs, session.toMs, session.ended,
            session.socStart?.toDouble(), session.socEnd?.toDouble(), session.minutes, session.hidden, session.truncated) })
}

/** 健康百分比只接受结构化 estimate；旧缓存没有 classification 时兼容 reason。 */
internal fun couiHealthClassification(row: JSONObject?): String = row?.optString("classification")
    ?.takeIf { it == "reference" || it == "estimate" }
    ?: when (row?.optString("reason")) {
        "estimate", "range" -> "estimate"
        "reference", "no-spec" -> "reference"
        else -> "no-data"
    }

internal fun couiHealthIsEstimate(row: JSONObject?): Boolean = couiHealthClassification(row) == "estimate"

internal fun couiHealthPercent(row: JSONObject?): Double? = row?.takeIf {
    couiHealthClassification(it) == "estimate" || couiHealthClassification(it) == "reference"
}?.let { historyNumber(it.opt("percent"))?.coerceIn(0.0, 100.0) }

@Composable
internal fun couiHealthExplanation(data: CouiBatteryData): String = when (data.health?.optString("reason")) {
    "no-spec" -> stringResource(R.string.cb_health_no_spec)
    else -> when (couiHealthClassification(data.health)) {
        "estimate" -> stringResource(R.string.cb_health_note)
        "reference" -> stringResource(R.string.cb_health_reference)
        else -> stringResource(R.string.cb_health_unavailable)
    }
}

/** 首页面板始终呈现 canonical 健康/容量字段；reference 与缺值保留为 — 并解释原因。 */
@Composable
internal fun CouiBatteryHealthPair(repository: CouiRepository, state: CouiState) {
    val (data, _) = rememberCouiBatteryData(repository, state)
    val percent = data.health?.let(::couiHealthPercent)
    val ah = data.capacity?.let { historyNumber(it.opt("ah")) }?.takeIf { it > 0.0 }
    val explanation = couiHealthExplanation(data)
    val capacityExplanation = if (data.health?.optString("reason") == "no-spec") stringResource(R.string.cb_health_no_spec) else stringResource(R.string.cb_health_wait)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryStat(stringResource(R.string.cb_health), percent?.let { couiHistoryNumber(it, 1) } ?: "—",
            if (percent != null) "%" else "", Modifier.weight(1f), tooltip = explanation)
        BatteryStat(stringResource(R.string.cb_capacity), ah?.let { couiHistoryNumber(it, 2) } ?: "—",
            if (ah != null) "Ah" else "", Modifier.weight(1f), tooltip = capacityExplanation)
    }
}

@Composable
internal fun CouiBatteryHealthSummary(repository: CouiRepository, state: CouiState, modifier: Modifier = Modifier, showUnavailable: Boolean = false) {
    val (data, _) = rememberCouiBatteryData(repository, state)
    if (showUnavailable || data.capacity != null && couiHealthClassification(data.health) != "no-data") {
        Column(modifier) { BatteryHealthValues(data) }
    }
}

@Composable
private fun BatteryHealthCard(data: CouiBatteryData) {
    BatteryCard {
        val note = when (couiHealthClassification(data.health)) {
            "estimate" -> stringResource(R.string.cb_health_note)
            "reference" -> stringResource(R.string.cb_health_reference)
            else -> stringResource(R.string.cb_health_unavailable)
        }
        BatteryHeading(stringResource(R.string.cb_health_title), note)
        BatteryHealthValues(data)
        if (data.capacity == null) Text(stringResource(R.string.cb_health_wait), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
internal fun BatteryHealthValues(data: CouiBatteryData) {
    val percent = data.health?.let(::couiHealthPercent)
    val ah = data.capacity?.let { historyNumber(it.opt("ah")) }?.takeIf { it > 0 }
    val explanation = couiHealthExplanation(data)
    val capacityExplanation = when {
        data.health?.optString("reason") == "no-spec" -> stringResource(R.string.cb_health_no_spec)
        ah == null -> stringResource(R.string.cb_health_wait)
        else -> stringResource(R.string.cb_health_reference)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryStat(stringResource(R.string.cb_health), percent?.let { couiHistoryNumber(it, 1) } ?: "—", if (percent != null) "%" else "", Modifier.weight(1f), tooltip = explanation)
        BatteryStat(stringResource(R.string.cb_capacity), ah?.let { couiHistoryNumber(it, 2) } ?: "—", if (ah != null) "Ah" else "", Modifier.weight(1f), tooltip = capacityExplanation)
    }
}

@Composable
internal fun BatteryCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun BatteryHeading(title: String, subtitle: String = "") {
    Text(title, style = COUITheme.textStyles.headlineS)
    if (subtitle.isNotBlank()) Text(subtitle, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun BatteryStat(label: String, value: String, unit: String = "", modifier: Modifier = Modifier, tooltip: String? = null) {
    if (tooltip == null) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = COUITheme.textStyles.headlineS, modifier = Modifier.weight(1f, false))
                if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(start = 3.dp, bottom = 2.dp))
            }
        }
    } else {
        val tooltipState = rememberTooltipState()
        val scope = rememberCoroutineScope()
        TooltipBox(state = tooltipState, tooltip = { Tooltip(text = tooltip, mode = TooltipMode.Info) }, enableUserInput = true) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Icon(COUIIcons.Info, tooltip, Modifier.size(16.dp).clickable { scope.launch { tooltipState.show() } }, tint = COUITheme.colorScheme.labelTertiary)
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(value, style = COUITheme.textStyles.headlineS, modifier = Modifier.weight(1f, false))
                    if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(start = 3.dp, bottom = 2.dp))
                }
            }
        }
    }
}

@Composable
private fun BatteryNotice(message: String) {
    BatteryCard { Text(message, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary) }
}

private data class BatteryMetric(val key: String, val title: Int, val unit: String)
private val batteryMetrics = listOf(
    BatteryMetric("soc", R.string.cb_soc, "%"), BatteryMetric("v", R.string.cb_voltage, "V"),
    BatteryMetric("a", R.string.cb_current, "A"), BatteryMetric("w", R.string.cb_power, "W"),
)

@Composable
private fun BatteryHistoryCard(report: JSONObject, range: String, loading: Boolean, scale: Int, onRange: (String) -> Unit) {
    var metric by remember { mutableStateOf("soc") }
    val selectedMetric = batteryMetrics.first { it.key == metric }
    BatteryCard {
        BatteryHeading(stringResource(R.string.cb_history))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("24h" to R.string.cb_24h, "3d" to R.string.cb_3d, "7d" to R.string.cb_7d, "30d" to R.string.cb_30d).forEach { (id, title) ->
                Chip(selected = range == id, onClick = { onRange(id) }, label = stringResource(title))
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            batteryMetrics.forEach { item -> Chip(selected = item.key == metric, onClick = { metric = item.key }, label = stringResource(item.title)) }
        }
        val points = remember(report, metric, scale) { couiBatteryPoints(report.optJSONArray("points"), metric, true, scale) }
        if (!loading && points.none { it.value != null }) Text(stringResource(R.string.cb_no_history), style = COUITheme.textStyles.bodyS)
        else CouiHistoryChart(title = stringResource(selectedMetric.title), unit = selectedMetric.unit, points = points,
            maxGapMs = null, fixedMin = if (metric == "soc") 0.0 else null, fixedMax = if (metric == "soc") 100.0 else null)
        val summary = report.optJSONObject("summary")
        if (summary != null && summary.optInt("sampleCount") > 0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BatteryStat(stringResource(R.string.cb_soc_max), summary.batteryValue("socMax"), "%", Modifier.weight(1f))
                BatteryStat(stringResource(R.string.cb_soc_min), summary.batteryValue("socMin"), "%", Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BatteryStat(stringResource(R.string.cb_energy), historyNumber(summary.opt("chargeKwh"))?.let { couiHistoryNumber(it * scale, 2) } ?: "—", "kWh", Modifier.weight(1f))
                BatteryStat(stringResource(R.string.cb_duration), historyNumber(summary.opt("chargeMin"))?.let { homeDuration(it) } ?: "—", modifier = Modifier.weight(1f))
            }
        }
        if (report.optString("degraded").isNotBlank()) Text(stringResource(R.string.cb_limited), style = COUITheme.textStyles.bodyS)
    }
}

internal fun couiBatteryPoints(array: JSONArray?, key: String, bucketed: Boolean = false, scale: Int = 1): List<CouiHistoryPoint> {
    var previousBucket: Double? = null
    var skipped = false
    return (0 until minOf(array?.length() ?: 0, 10000)).mapNotNull { index ->
        val row = array?.optJSONObject(index) ?: return@mapNotNull null.also { skipped = true }
        val time = historyNumber(row.opt("t"))?.toLong()?.takeIf { it > 0 } ?: return@mapNotNull null.also { skipped = true }
        val bucket = historyNumber(row.opt("b"))
        val gap = skipped || row.optBoolean("gap") || row.optBoolean("healthGap") ||
            bucketed && bucket != null && previousBucket != null && bucket > previousBucket!! + 1
        val value = historyNumber(row.opt(key))?.takeUnless { key == "soc" && it !in 0.0..100.0 }
            ?.let { batteryDisplayValue(it, key, scale) }
        val softSampleGap = value != null && row.optString("gapReason") == "sample-gap"
        val hardGap = value == null || (gap && !softSampleGap)
        skipped = false
        if (bucket != null) previousBucket = bucket
        CouiHistoryPoint(time, value, gapBefore = gap, hardGapBefore = hardGap)
    }
}

@Composable
private fun BatteryOcvCard(result: JSONObject?, limited: Boolean, series: Int) {
    BatteryCard {
        BatteryHeading(stringResource(R.string.cb_ocv), stringResource(R.string.cb_ocv_sub))
        val curve = remember(result) {
            result?.optJSONArray("curve")?.couiObjects().orEmpty().mapNotNull { row ->
                val voltage = historyNumber(row.opt("fitV")) ?: historyNumber(row.opt("v")) ?: return@mapNotNull null
                val soc = historyNumber(row.opt("soc"))?.takeIf { it in 0.0..100.0 } ?: return@mapNotNull null
                BatteryOcvPoint(soc, voltage)
            }
        }
        if (curve.isEmpty()) Text(stringResource(R.string.cb_ocv_wait), style = COUITheme.textStyles.bodyS)
        else {
            BatteryOcvChart(curve, series)
            val status = when (result?.optString("confidence")) {
                "high" -> R.string.cb_ocv_high; "medium" -> R.string.cb_ocv_medium
                "low" -> R.string.cb_ocv_low; else -> R.string.cb_ocv_wait
            }
            Text(stringResource(status), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            Text(stringResource(R.string.cb_ocv_samples, result?.optInt("staticPoints") ?: 0, result?.optInt("dynamicPoints") ?: 0),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
        if (limited) Text(stringResource(R.string.cb_limited), style = COUITheme.textStyles.bodyS)
        if (series == 0) Text(stringResource(R.string.cb_ocv_series), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
}

private data class BatteryOcvPoint(val soc: Double, val voltage: Double)

private fun batteryOcvRuns(curve: List<BatteryOcvPoint>): List<CouiCurveRun> =
    couiShapePreservingRuns(curve.map { CouiCurvePoint(it.soc, it.voltage) })

private fun batteryOcvIntegerPoints(curve: List<BatteryOcvPoint>): List<BatteryOcvPoint> = buildList {
    batteryOcvRuns(curve).forEach { run ->
        run.points.zipWithNext().forEach { (a, b) ->
            val low = kotlin.math.ceil(minOf(a.x, b.x)).toInt()
            val high = kotlin.math.floor(maxOf(a.x, b.x)).toInt()
            for (soc in low..high) {
                if (soc.toDouble() <= minOf(a.x, b.x) || soc.toDouble() >= maxOf(a.x, b.x)) continue
                run.valueAt(soc.toDouble())?.takeIf { it.isFinite() }?.let { voltage ->
                    add(BatteryOcvPoint(soc.toDouble(), voltage))
                }
            }
        }
    }
}

@Composable
private fun BatteryOcvPoint.label(): String = stringResource(
    R.string.cb_ocv_probe, couiHistoryNumber(soc, 0), couiHistoryNumber(voltage, 1),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.BatteryOcvChart(curve: List<BatteryOcvPoint>, series: Int) {
    val colors = COUITheme.colorScheme
    val haptic by rememberUpdatedState(rememberCouiHaptic())
    var selected by remember(curve) { mutableStateOf<Int?>(null) }
    val low = curve.minOf { it.voltage }
    val high = curve.maxOf { it.voltage }
    // 仅在电压全相同时扩展量程，让点居中并避免零宽量程。
    val lo = if (low == high) low - 0.1 else low
    val hi = if (low == high) high + 0.1 else high
    val markerInset = 6.dp
    val density = LocalDensity.current
    val markerInsetPx = with(density) { markerInset.toPx() }
    val integerPoints = remember(curve) { batteryOcvIntegerPoints(curve) }
    val probePoints = remember(curve, integerPoints) { curve + integerPoints }
    val ocvRuns = remember(curve) { batteryOcvRuns(curve) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    fun positions(values: List<BatteryOcvPoint>, width: Float, height: Float, inset: Float): List<Offset> {
        val xInset = inset.coerceAtMost(width / 2f)
        val yInset = inset.coerceAtMost(height / 2f)
        return values.map { point ->
            Offset(
                xInset + ((point.voltage - lo) / (hi - lo)).toFloat() * (width - 2f * xInset),
                yInset + (1 - point.soc / 100).toFloat() * (height - 2f * yInset),
            )
        }
    }

    val points = remember(curve, canvasSize, lo, hi, markerInsetPx) {
        positions(curve, canvasSize.width.toFloat(), canvasSize.height.toFloat(), markerInsetPx)
    }
    val integerMarks = remember(integerPoints, canvasSize, lo, hi, markerInsetPx) {
        positions(integerPoints, canvasSize.width.toFloat(), canvasSize.height.toFloat(), markerInsetPx)
    }
    val probePositions = remember(points, integerMarks) { points + integerMarks }
    val ocvPath = remember(ocvRuns, canvasSize, lo, hi, markerInsetPx) {
        val inset = markerInsetPx
        prepareChartPath(ocvRuns) { point ->
            val xInset = inset.coerceAtMost(canvasSize.width / 2f)
            val yInset = inset.coerceAtMost(canvasSize.height / 2f)
            Offset(
                xInset + ((point.y - lo) / (hi - lo)).toFloat() * (canvasSize.width - 2f * xInset),
                yInset + (1.0 - point.x / 100.0).toFloat() * (canvasSize.height - 2f * yInset),
            )
        }
    }

    Canvas(
        Modifier.fillMaxWidth().height(180.dp).onSizeChanged { canvasSize = it }.pointerInput(probePoints, probePositions) {
            fun pick(position: Offset) {
                // 单调拟合可能让多个 SOC 桶共用同一电压，按二维距离选择。
                selected = probePositions.indices.minByOrNull { (probePositions[it] - position).getDistanceSquared() }
            }
            detectDragGesturesAfterLongPress(
                onDragStart = { position ->
                    pick(position)
                    haptic(CouiHapticEffect.Switch)
                },
                onDrag = { change, _ -> pick(change.position) },
                onDragEnd = { selected = null },
                onDragCancel = { selected = null },
            )
        },
    ) {
        val inset = markerInset.toPx()
        val left = inset.coerceAtMost(size.width / 2f)
        val right = size.width - left
        val top = inset.coerceAtMost(size.height / 2f)
        val bottom = size.height - top
        for (i in 0..4) {
            val y = top + (bottom - top) * i / 4f
            drawLine(colors.divider, Offset(left, y), Offset(right, y), 1.dp.toPx())
        }
        drawChartFit(ocvPath, colors.primary)
        val probe = selected?.let { probePositions.getOrNull(it) }
        if (probe != null) drawLine(colors.labelTertiary, Offset(probe.x, top), Offset(probe.x, bottom), 1.dp.toPx())
        integerMarks.forEach { point -> drawCircle(colors.primary, radius = 1.25.dp.toPx(), center = point) }
        points.forEach { point ->
            drawCircle(colors.primary, radius = 3.5.dp.toPx(), center = point)
            drawCircle(colors.surface, radius = 2.dp.toPx(), center = point)
        }
        if (probe != null) drawCircle(colors.primary, radius = 5.dp.toPx(), center = probe)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(couiHistoryNumber(lo, 1) + " V", style = COUITheme.textStyles.bodyS)
        Text(couiHistoryNumber(hi, 1) + " V", style = COUITheme.textStyles.bodyS)
    }
    // 探针读数在画布下方，避免手势开始时改变图表位置。
    val probe = selected?.let { probePoints.getOrNull(it) }
    val caption = if (probe == null) stringResource(R.string.cb_ocv_soc_axis) else {
        probe.label() + if (series > 0) stringResource(R.string.cb_ocv_cell, couiHistoryNumber(probe.voltage / series, 3)) else ""
    }
    Text(caption, style = COUITheme.textStyles.bodyS, color = if (probe == null) colors.labelSecondary else colors.primary)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        curve.filter { point -> point.soc == 10.0 || point.soc % 10.0 == 0.0 && point.soc >= 10.0 }.forEach { point ->
            val index = curve.indexOf(point)
            Text(point.label(), style = COUITheme.textStyles.bodyS,
                color = if (index == selected) colors.primary else colors.labelSecondary)
        }
    }
}

internal fun JSONObject.batteryValue(key: String, digits: Int = 1): String = historyNumber(opt(key))?.let { couiHistoryNumber(it, digits) } ?: "—"

@Composable
internal fun CouiChargeHistorySheet(repository: CouiRepository, show: Boolean, onDismiss: () -> Unit) {
    val state by repository.state.collectAsState()
    val identity = couiBatteryIdentity(state)
    val loaded = if (show) rememberCouiBatteryData(repository, state) else CouiBatteryData() to false
    key(identity) { CouiChargeHistoryPanel(loaded.first, loaded.second, show, onDismiss) }
}

@Composable
internal fun CouiChargeHistoryPanel(data: CouiBatteryData, loading: Boolean, show: Boolean, onDismiss: () -> Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(show) { if (!show) selected = null }
    val session = data.ledger.sessions.firstOrNull { it.id == selected }
    val recordsScroll = rememberScrollState()
    val detailScroll = key(session?.id) { rememberScrollState() }
    val backAction: (@Composable () -> Unit)? = session?.let {
        {
            IconButton(onClick = { selected = null }) {
                Icon(COUIIcons.Back, stringResource(R.string.cb_back_records))
            }
        }
    }
    CouiBottomSheet(
        show = show,
        title = stringResource(if (session == null) R.string.cb_records else R.string.cb_session),
        onDismiss = { if (session == null) onDismiss() else selected = null },
        startAction = backAction,
        scrollState = if (session == null) recordsScroll else detailScroll,
    ) {
        androidx.compose.runtime.key(session?.id) {
            if (session == null) CouiChargeRecords(data, loading, showHeading = false) { selected = it.id }
            else CouiChargeSessionContent(session, data)
        }
    }
}

@Composable
internal fun CouiChargeRecords(data: CouiBatteryData, loading: Boolean, showHeading: Boolean = true, onOpen: (ChargeSession) -> Unit) {
    val visibleSessions = data.ledger.sessions.filterNot { it.hidden }
    Column {
        if (showHeading) Text(stringResource(R.string.cb_records), style = COUITheme.textStyles.headlineS, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup {
                if (visibleSessions.isEmpty()) item { BasicComponent(summary = stringResource(
                    if (loading) R.string.cb_loading else if (data.error) R.string.cb_read_error else R.string.cb_no_records)) }
                visibleSessions.forEach { session -> item(key = session.id) {
                    val summary = data.displaySummaries[session.id]
                    val duration = historyNumber(summary?.opt("durMin")) ?: session.minutes
                    val soc = if (session.socStart != null && session.socEnd != null) "${session.socStart}-${session.socEnd}%" else ""
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onOpen(session) }.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(couiHistoryTime(session.fromMs).substringBeforeLast(":"), style = COUITheme.textStyles.bodyM)
                            Text(listOfNotNull(
                                if (!session.ended) stringResource(R.string.cb_active) else null,
                                soc.takeIf { it.isNotBlank() },
                                (historyNumber(summary?.optJSONObject("energy")?.opt("totalKwh")) ?: historyNumber(summary?.opt("kwh")))?.let { couiHistoryNumber(it, 2) + "kWh" },
                            ).joinToString(" · "), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                        duration?.let { Text(homeDuration(it), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary) }
                    }
                } }
            }
        }
    }
}

@Composable
private fun CouiChargeSessionSheet(show: Boolean, session: ChargeSession?, data: CouiBatteryData, onDismiss: () -> Unit) {
    CouiBottomSheet(show = show, title = stringResource(R.string.cb_session), onDismiss = onDismiss) {
        if (session != null) CouiChargeSessionContent(session, data)
    }
}

@Composable
internal fun CouiChargeSessionContent(session: ChargeSession, data: CouiBatteryData) {
    val summary = data.displaySummaries[session.id]
    val energy = summary?.optJSONObject("energy")
    val repaired = (historyNumber(energy?.opt("estimatedMin")) ?: 0.0) > 0
    BatteryCard {
        BatteryHeading(couiHistoryTime(session.fromMs), couiHistoryTime(session.toMs))
        if (!session.ended) Text(stringResource(R.string.cb_active), style = COUITheme.textStyles.bodyS)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val kwh = historyNumber(energy?.opt("totalKwh")) ?: historyNumber(summary?.opt("kwh"))
            BatteryStat(stringResource(if (repaired) R.string.cb_energy_estimated else R.string.cb_energy_measured),
                kwh?.let { couiHistoryNumber(it, 3) } ?: "—", if (kwh != null) "kWh" else "", Modifier.weight(1f))
            val duration = historyNumber(summary?.opt("durMin")) ?: session.minutes
            BatteryStat(stringResource(R.string.cb_duration), duration?.let { homeDuration(it) } ?: "—", modifier = Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            BatteryStat(stringResource(R.string.cb_soc_start), session.socStart?.toString() ?: "—", if (session.socStart != null) "%" else "", Modifier.weight(1f))
            BatteryStat(stringResource(R.string.cb_soc_end), session.socEnd?.toString() ?: "—", if (session.socEnd != null) "%" else "", Modifier.weight(1f))
        }
        if (repaired) Text(stringResource(R.string.cb_repaired), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        val covered = historyNumber(energy?.opt("observedMin"))
        if (covered != null) Text(stringResource(R.string.cb_coverage, homeDuration(covered), homeDuration(historyNumber(energy?.opt("missingMin")) ?: 0.0)),
            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
    BatteryCard {
        BatteryHeading(stringResource(R.string.cb_curve))
        var visible by remember(session.id) { mutableStateOf(setOf("soc", "w")) }
        val available = batteryMetrics.filter { metric -> session.points.any { historyNumber(it.opt(metric.key)) != null } }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            available.forEach { metric -> Chip(selected = metric.key in visible, label = stringResource(metric.title), onClick = {
                visible = if (metric.key in visible && visible.size > 1) visible - metric.key else visible + metric.key
            }) }
        }
        val curves = available.filter { it.key in visible }.mapIndexed { index, metric -> CouiChartSeries(stringResource(metric.title), metric.unit,
            couiBatteryPoints(JSONArray(session.points), metric.key, scale = data.scale), index) }
        if (curves.isEmpty()) Text(stringResource(R.string.cb_no_history), style = COUITheme.textStyles.bodyS)
        else CouiMultiSeriesChart(curves)
        Text(stringResource(R.string.cb_samples, session.points.size), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun CouiBatterySettingsSheet(show: Boolean, repository: CouiRepository, state: CouiState, nominal: JSONObject, dual: Boolean, ledger: ChargeLedger,
    onDismiss: () -> Unit, onSaved: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var voltage by remember(show, state.selectedVin) { mutableStateOf(historyNumber(nominal.opt("v"))?.toString().orEmpty()) }
    var ah by remember(show, state.selectedVin) { mutableStateOf(historyNumber(nominal.opt("ah"))?.toString().orEmpty()) }
    var series by remember(show, state.selectedVin) { mutableStateOf(nominal.optInt("series", 0).takeIf { it > 0 }?.toString().orEmpty()) }
    var double by remember(show, state.selectedVin) { mutableStateOf(dual) }
    var busy by remember(show) { mutableStateOf(false) }
    var failed by remember(show) { mutableStateOf(false) }
    val v = voltage.toDoubleOrNull()?.takeIf { it.isFinite() && it in 1.0..160.0 }
    val a = ah.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.1..5000.0 }
    val n = series.toIntOrNull()?.takeIf { it in 1..40 }
    val valid = (voltage.isBlank() && ah.isBlank() || v != null && a != null) && (series.isBlank() || n != null)
    val range = rememberCouiRangeSnapshot(state, ledger)
    CouiBottomSheet(show, stringResource(R.string.cb_settings), onDismiss = onDismiss) {
        CouiRangeSourceCard(repository, state, range)
        Text(stringResource(R.string.cb_spec_note), modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        InputView(value = voltage, onValueChange = { voltage = it }, title = stringResource(R.string.cb_rated_voltage),
            enabled = !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        InputView(value = ah, onValueChange = { ah = it }, title = stringResource(R.string.cb_rated_capacity),
            enabled = !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        InputView(value = series, onValueChange = { series = it }, title = stringResource(R.string.cb_series),
            enabled = !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup { item { io.github.suqi8.coui.kmp.preference.SwitchPreference(
                title = stringResource(R.string.cb_dual), summary = stringResource(R.string.cb_dual_note), checked = double,
                enabled = !busy, onCheckedChange = { double = it }) } }
        }
        if (!valid || failed) Text(stringResource(if (failed) R.string.cb_save_failed else R.string.cb_invalid),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = COUITheme.textStyles.bodyS)
        LoadingButton(text = stringResource(R.string.cb_save), isLoading = busy, enabled = valid && !state.demo,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), onClick = {
                busy = true
                scope.launch {
                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val captured = NativeStore.snapshot(context)
                        captured.vin == state.selectedVin && captured.accountId == state.currentAccountId &&
                            captured.vehicleAccountId == state.vehicle?.ownerAccountId && NativeStore.receiptState(captured) == 1 &&
                            CouiBatteryStore.saveNominal(context, state.selectedVin, v, a, n, double)
                    }
                    busy = false; failed = !ok
                    if (ok) { onSaved(); onDismiss() }
                }
            })
    }
}
