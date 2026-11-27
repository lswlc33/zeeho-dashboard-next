package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** 电池详情：电池健康、电量历史、OCV、逐次充电，顺序与旧面板一致。 */
@Composable
fun CouiBatteryPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val identity = couiBatteryIdentity(state)
    var range by remember(identity) { mutableStateOf("24h") }
    var refresh by remember(identity) { mutableIntStateOf(0) }
    val (data, loading) = rememberCouiBatteryData(repository, state, range, refresh)
    var selected by remember(identity) { mutableStateOf<String?>(null) }
    var settings by remember(identity) { mutableStateOf(false) }
    val (pulling, pull) = rememberCouiPullRefresh(loading) { refresh++ }
    CouiPage(title = stringResource(R.string.cb_title), subtitle = state.vehicle?.name.orEmpty(), modifier = modifier,
        onBack = onBack, refreshing = pulling, onRefresh = pull,
        actions = { SmallSecondaryButton(stringResource(R.string.cb_settings)) { settings = true } },
        overlays = {
            CouiChargeSessionSheet(show = selected != null, session = data.ledger.sessions.firstOrNull { it.id == selected },
                data = data, onDismiss = { selected = null })
            CouiBatterySettingsSheet(settings, repository, state, data.nominal, data.scale == 2, data.ledger, { settings = false }) { refresh++ }
        }) {
        if (loading) item("loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) }
        if (state.demo) item("demo") { BatteryNotice(stringResource(R.string.cb_demo)) }
        if (data.error) item("error") { BatteryNotice(stringResource(R.string.cb_read_error)) }
        item("health") { BatteryHealthCard(data) }
        item("history") { BatteryHistoryCard(data.history, range, loading, data.scale) { range = it } }
        item("ocv") { BatteryOcvCard(data.ocv, data.limited, data.nominal.optInt("series", 0)) }
        item("records") { CouiChargeRecords(data, loading) { selected = it.id } }
    }
}

/** “我的”摘要只在两项都有可靠结果时成对出现，不拿实时 SOC 当容量。 */
@Composable
internal fun CouiBatteryHealthPair(repository: CouiRepository, state: CouiState) {
    val (data, _) = rememberCouiBatteryData(repository, state)
    val percent = data.health?.takeIf { it.optString("reason") == "estimate" }?.let { historyNumber(it.opt("percent")) }
    val ah = data.capacity?.let { historyNumber(it.opt("ah")) }
    if (data.nominal.optString("src") == "manual" && percent != null && ah != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            BatteryStat(stringResource(R.string.cb_health), couiHistoryNumber(percent, 1), "%", Modifier.weight(1f))
            BatteryStat(stringResource(R.string.cb_capacity), couiHistoryNumber(ah, 2), "Ah", Modifier.weight(1f))
        }
    }
}

@Composable
internal fun CouiBatteryHealthSummary(repository: CouiRepository, state: CouiState, modifier: Modifier = Modifier, showUnavailable: Boolean = false) {
    val (data, _) = rememberCouiBatteryData(repository, state)
    if (showUnavailable || data.capacity != null && data.health?.optString("reason") == "estimate") {
        Column(modifier) { BatteryHealthValues(data) }
    }
}

@Composable
private fun BatteryHealthCard(data: CouiBatteryData) {
    BatteryCard {
        BatteryHeading(stringResource(R.string.cb_health_title), stringResource(R.string.cb_health_note))
        BatteryHealthValues(data)
        if (data.capacity == null) Text(stringResource(R.string.cb_health_wait), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
internal fun BatteryHealthValues(data: CouiBatteryData) {
    val percent = data.health?.takeIf { it.optString("reason") == "estimate" }?.let { historyNumber(it.opt("percent")) }
    val ah = data.capacity?.let { historyNumber(it.opt("ah")) }?.takeIf { it > 0 }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryStat(stringResource(R.string.cb_health), percent?.let { couiHistoryNumber(it, 1) } ?: "—", if (percent != null) "%" else "", Modifier.weight(1f))
        BatteryStat(stringResource(R.string.cb_capacity), ah?.let { couiHistoryNumber(it, 2) } ?: "—", if (ah != null) "Ah" else "", Modifier.weight(1f))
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
internal fun BatteryStat(label: String, value: String, unit: String = "", modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = COUITheme.textStyles.headlineS, modifier = Modifier.weight(1f, false))
            if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(start = 3.dp, bottom = 2.dp))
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
            ?.let { if (key == "a" || key == "w") it * scale else it }
        skipped = false
        if (bucket != null) previousBucket = bucket
        CouiHistoryPoint(time, value, gapBefore = gap)
    }
}

@Composable
private fun BatteryOcvCard(result: JSONObject?, limited: Boolean, series: Int) {
    BatteryCard {
        BatteryHeading(stringResource(R.string.cb_ocv), stringResource(R.string.cb_ocv_sub))
        val curve = result?.optJSONArray("curve")?.couiObjects().orEmpty()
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

@Composable
private fun BatteryOcvChart(curve: List<JSONObject>, series: Int) {
    // 与原版 OCV 图一致：横轴整包电压、纵轴 SOC，优先显示单调拟合值。
    val valid = curve.mapNotNull { row ->
        val v = historyNumber(row.opt("fitV")) ?: historyNumber(row.opt("v")) ?: return@mapNotNull null
        val soc = historyNumber(row.opt("soc"))?.takeIf { it in 0.0..100.0 } ?: return@mapNotNull null
        JSONObject(row.toString()).put("v", v).put("soc", soc)
    }
    if (valid.isEmpty()) return
    val colors = COUITheme.colorScheme
    var selected by remember(curve) { mutableStateOf<Int?>(null) }
    val values = valid.map { it.optDouble("v") }
    val low = values.minOrNull() ?: 0.0
    val high = values.maxOrNull() ?: low
    val pad = maxOf(0.5, (high - low) * 0.12)
    val lo = low - pad
    val hi = high + pad
    val point = selected?.let { valid.getOrNull(it) }
    if (point != null) Text(
        stringResource(R.string.cb_ocv_probe, point.batteryValue("soc", 0), point.batteryValue("v", 1)) +
            if (series > 0) stringResource(R.string.cb_ocv_cell, couiHistoryNumber(point.optDouble("v") / series, 3)) else "",
        style = COUITheme.textStyles.bodyS,
        color = colors.labelSecondary,
    )
    Canvas(Modifier.fillMaxWidth().height(180.dp)
        .pointerInput(valid) { detectTapGestures(onPress = { pos ->
            selected = valid.indices.minByOrNull { abs((valid[it].optDouble("v") - lo) / (hi - lo) * size.width - pos.x) }
            tryAwaitRelease(); selected = null
        }) }
        .pointerInput(valid) { detectDragGestures(onDragStart = { pos ->
            selected = valid.indices.minByOrNull { abs((valid[it].optDouble("v") - lo) / (hi - lo) * size.width - pos.x) }
        }, onDragEnd = { selected = null }, onDragCancel = { selected = null }) { change, _ ->
            selected = valid.indices.minByOrNull { abs((valid[it].optDouble("v") - lo) / (hi - lo) * size.width - change.position.x) }
        } }) {
        for (i in 0..4) {
            val y = size.height * i / 4
            drawLine(colors.divider, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        val positions = valid.map { Offset(((it.optDouble("v") - lo) / (hi - lo) * size.width).toFloat(),
            (size.height * (1 - it.optDouble("soc") / 100)).toFloat()) }
        val line = Path().apply {
            moveTo(positions.first().x, positions.first().y)
            positions.zipWithNext().forEach { (a, b) ->
                val middle = (a.x + b.x) / 2
                cubicTo(middle, a.y, middle, b.y, b.x, b.y)
            }
        }
        drawPath(line, colors.primary, style = Stroke(2.dp.toPx()))
        // 每个真实拟合点都保留可见标记，便于读取现有 5% SOC 桶的具体值。
        positions.forEach { p -> drawCircle(colors.primary.copy(alpha = 0.72f), 2.5.dp.toPx(), p) }
        selected?.let { positions.getOrNull(it) }?.let { p ->
            drawLine(colors.labelTertiary, Offset(p.x, 0f), Offset(p.x, size.height), 1.dp.toPx())
            drawCircle(colors.primary, 4.dp.toPx(), p)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(couiHistoryNumber(lo, 1) + " V", style = COUITheme.textStyles.bodyS)
        Text(couiHistoryNumber(hi, 1) + " V", style = COUITheme.textStyles.bodyS)
    }
    Text(stringResource(R.string.cb_ocv_soc_axis), style = COUITheme.textStyles.bodyS,
        color = colors.labelSecondary)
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
                    val summary = data.summaries[session.id]
                    val duration = historyNumber(summary?.opt("durMin")) ?: session.minutes
                    val soc = if (session.socStart != null && session.socEnd != null) "${session.socStart}% → ${session.socEnd}%" else ""
                    ArrowPreference(title = couiHistoryTime(session.fromMs), summary = listOfNotNull(
                        if (!session.ended) stringResource(R.string.cb_active) else null,
                        soc.takeIf { it.isNotBlank() }, duration?.let { homeDuration(it) },
                        (historyNumber(summary?.optJSONObject("energy")?.opt("totalKwh")) ?: historyNumber(summary?.opt("kwh")))?.let { couiHistoryNumber(it * data.scale, 3) + " kWh" },
                    ).joinToString(" · "), onClick = { onOpen(session) })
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
    val summary = data.summaries[session.id]
    val energy = summary?.optJSONObject("energy")
    val repaired = (historyNumber(energy?.opt("estimatedMin")) ?: 0.0) > 0
    BatteryCard {
        BatteryHeading(couiHistoryTime(session.fromMs), couiHistoryTime(session.toMs))
        if (!session.ended) Text(stringResource(R.string.cb_active), style = COUITheme.textStyles.bodyS)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val kwh = historyNumber(energy?.opt("totalKwh")) ?: historyNumber(summary?.opt("kwh"))
            BatteryStat(stringResource(if (repaired) R.string.cb_energy_estimated else R.string.cb_energy_measured),
                kwh?.let { couiHistoryNumber(it * data.scale, 3) } ?: "—", if (kwh != null) "kWh" else "", Modifier.weight(1f))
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
