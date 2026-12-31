package io.github.lswlc33.zeehocoui.battery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.batteryChargeEnergy
import io.github.lswlc33.zeehocoui.ui.batteryChargeEnergySummary
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.lswlc33.zeehocoui.ui.LoadingPlaceholder
import io.github.lswlc33.zeehocoui.ui.rememberCouiPullRefresh
import io.github.lswlc33.zeehocoui.ui.RollingMetric
import io.github.lswlc33.zeehoshared.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.lswlc33.zeehocoui.ui.DashboardCardVisibility
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.round

@Composable
fun BatteryHistoryPage(port: BatteryHistoryPort, onBack: () -> Unit, modifier: Modifier = Modifier, overlays: @Composable () -> Unit = {}) {
    val state by port.state.collectAsState()
    val (pulling, pull) = rememberCouiPullRefresh(state.loading, port::refresh)
    CouiPage(title = stringResource(Res.string.bsh_title), subtitle = state.vehicleName,
        modifier = modifier, onBack = onBack, refreshing = pulling, onRefresh = pull, overlays = overlays,
        actions = {
            if (state.canOpenSettings) Button(onClick = port::openSettings, minWidth = 0.dp, minHeight = 32.dp,
                cornerRadius = 16.dp, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton,
                    contentColor = COUITheme.colorScheme.labelPrimary)) {
                Text(stringResource(Res.string.bsh_settings), style = COUITheme.textStyles.bodyS)
            }
        }) {
        item("battery_sections") {
            BatteryHistorySections(state, port::selectRange, port::openChargeSession, formatTime = port::formatTime)
        }
    }
}

/** The same health → history → OCV → charging order is used by both native hosts. */
@Composable
fun BatteryHistorySections(
    state: BatteryHistoryState,
    onRangeChange: (String) -> Unit,
    onOpenChargeSession: (String) -> Unit,
    modifier: Modifier = Modifier,
    formatTime: (Long) -> String = { it.toString() },
) {
    key(state.identity) {
        Column(modifier) {
            // The spinner replaces the sections while loading; stacking it above them pushed the
            // already visible cards down on every refresh.
            if (state.loading && !state.hasSnapshot) LoadingPlaceholder(height = 240.dp)
            else {
                if (state.readOnly) BatteryNotice(stringResource(Res.string.bsh_demo))
                if (state.error) BatteryNotice(stringResource(Res.string.bsh_read_error))
                DashboardCardVisibility(visible = true, animateInitial = true) {
                    BatteryHealthSection(state.analysis, localAnalysisAvailable = state.localAnalysisAvailable)
                    BatteryHistorySection(state.analysis, state.range, state.loading && !state.hasSnapshot, onRangeChange, formatTime,
                        localAnalysisAvailable = state.localAnalysisAvailable)
                    BatteryOcvSection(state.analysis, localAnalysisAvailable = state.localAnalysisAvailable)
                    BatteryChargeRecordsSection(state, onOpenChargeSession, formatTime = formatTime)
                }
            }
        }
    }
}

@Composable
fun BatteryHealthSection(analysis: BatteryAnalysis, modifier: Modifier = Modifier, localAnalysisAvailable: Boolean = true) {
    val shown = if (localAnalysisAvailable) analysis else BatteryAnalysis()
    val explanation = batteryHealthExplanation(shown)
    val subtitle = when {
        !localAnalysisAvailable -> ""
        shown.healthClassification == BatteryHealthClassification.ESTIMATE -> stringResource(Res.string.bsh_health_note)
        shown.healthClassification == BatteryHealthClassification.REFERENCE -> explanation
        shown.capacityAh != null -> explanation
        else -> ""
    }
    BatteryCard(modifier) {
        BatteryHeading(stringResource(Res.string.bsh_health_title), subtitle)
        BatteryHealthValues(shown)
        if (!localAnalysisAvailable) Text(stringResource(Res.string.bsh_health_platform), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
        else if (shown.capacityAh == null) Text(stringResource(Res.string.bsh_health_wait), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
private fun batteryHealthExplanation(analysis: BatteryAnalysis): String = when (analysis.health?.batteryText("reason")) {
    "no-spec" -> stringResource(Res.string.bsh_health_no_spec)
    else -> when (analysis.healthClassification) {
        BatteryHealthClassification.ESTIMATE -> stringResource(Res.string.bsh_health_note)
        BatteryHealthClassification.REFERENCE -> stringResource(Res.string.bsh_health_reference)
        BatteryHealthClassification.NO_DATA -> stringResource(Res.string.bsh_health_unavailable)
    }
}

@Composable
fun BatteryHealthValues(analysis: BatteryAnalysis, modifier: Modifier = Modifier) {
    val explanation = batteryHealthExplanation(analysis)
    val capacityHint = when {
        analysis.health?.batteryText("reason") == "no-spec" -> stringResource(Res.string.bsh_health_no_spec)
        analysis.capacityAh == null -> stringResource(Res.string.bsh_health_wait)
        else -> stringResource(Res.string.bsh_health_reference)
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryStat(stringResource(Res.string.bsh_health), batteryNumberText(analysis.healthPercent, 1),
            if (analysis.healthPercent != null) "%" else "", Modifier.weight(1f), tooltip = explanation)
        BatteryStat(stringResource(Res.string.bsh_capacity), batteryNumberText(analysis.capacityAh, 2),
            if (analysis.capacityAh != null) "Ah" else "", Modifier.weight(1f), tooltip = capacityHint)
    }
}

private data class BatteryMetric(val key: String, val title: StringResource, val unit: String)
private val batteryMetrics = listOf(
    BatteryMetric("soc", Res.string.bsh_soc, "%"), BatteryMetric("v", Res.string.bsh_voltage, "V"),
    BatteryMetric("a", Res.string.bsh_current, "A"), BatteryMetric("w", Res.string.bsh_power, "W"),
)

@Composable
fun BatteryHistorySection(analysis: BatteryAnalysis, range: String, loading: Boolean, onRangeChange: (String) -> Unit,
    formatTime: (Long) -> String = { it.toString() }, modifier: Modifier = Modifier, localAnalysisAvailable: Boolean = true) {
    var metric by remember { mutableStateOf("soc") }
    val selected = batteryMetrics.first { it.key == metric }
    BatteryCard(modifier) {
        BatteryHeading(stringResource(Res.string.bsh_history))
        if (!localAnalysisAvailable) Text(stringResource(Res.string.ios_observation_hint),
            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("24h" to Res.string.bsh_24h, "3d" to Res.string.bsh_3d, "7d" to Res.string.bsh_7d, "30d" to Res.string.bsh_30d).forEach { (id, title) ->
                Chip(selected = range == id, onClick = { onRangeChange(id) }, label = stringResource(title))
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            batteryMetrics.forEach { item -> Chip(selected = item.key == metric, onClick = { metric = item.key }, label = stringResource(item.title)) }
        }
        val points = remember(analysis, metric) { analysis.historyPoints(metric) }
        if (!loading && points.none { it.value != null }) Text(stringResource(Res.string.bsh_no_history), style = COUITheme.textStyles.bodyS)
        BatteryHistoryChart(points, selected.unit, metric == "soc", formatTime, stringResource(selected.title),
            connectSamples = localAnalysisAvailable)
        val summary = analysis.historySummary
        if (summary != null && (summary.batteryNumber("sampleCount") ?: 0.0) > 0.0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BatteryStat(stringResource(Res.string.bsh_soc_max), batteryNumberText(summary.batteryNumber("socMax")), "%", Modifier.weight(1f))
                BatteryStat(stringResource(Res.string.bsh_soc_min), batteryNumberText(summary.batteryNumber("socMin")), "%", Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BatteryStat(stringResource(Res.string.bsh_energy), batteryNumberText(summary.batteryNumber("chargeKwh")?.times(analysis.scale), 2), "kWh", Modifier.weight(1f))
                BatteryStat(stringResource(Res.string.bsh_duration), batteryDuration(summary.batteryNumber("chargeMin")), modifier = Modifier.weight(1f))
            }
        }
        if (analysis.history.batteryText("degraded").isNotBlank()) Text(stringResource(Res.string.bsh_limited), style = COUITheme.textStyles.bodyS)
    }
}

@Composable
fun BatteryOcvSection(analysis: BatteryAnalysis, modifier: Modifier = Modifier, localAnalysisAvailable: Boolean = true) {
    BatteryCard(modifier) {
        BatteryHeading(stringResource(Res.string.bsh_ocv),
            if (localAnalysisAvailable) stringResource(Res.string.bsh_ocv_sub) else "")
        val curve = remember(analysis.ocv) { analysis.ocvCurve }
        if (!localAnalysisAvailable) Text(stringResource(Res.string.bsh_ocv_unavailable), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary)
        else if (curve.isEmpty()) Text(stringResource(Res.string.bsh_ocv_wait), style = COUITheme.textStyles.bodyS)
        else {
            BatteryOcvChart(curve, analysis.series)
            val status = when (analysis.ocv?.batteryText("confidence")) {
                "high" -> Res.string.bsh_ocv_high; "medium" -> Res.string.bsh_ocv_medium
                "low" -> Res.string.bsh_ocv_low; else -> Res.string.bsh_ocv_wait
            }
            Text(stringResource(status), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            Text(stringResource(Res.string.bsh_ocv_samples, analysis.ocv?.batteryNumber("staticPoints")?.toInt() ?: 0,
                analysis.ocv?.batteryNumber("dynamicPoints")?.toInt() ?: 0), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
        if (localAnalysisAvailable && analysis.limited) Text(stringResource(Res.string.bsh_limited), style = COUITheme.textStyles.bodyS)
        if (localAnalysisAvailable && analysis.series == 0) Text(stringResource(Res.string.bsh_ocv_series), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
fun BatteryChargeRecordsSection(state: BatteryHistoryState, onOpen: (String) -> Unit, modifier: Modifier = Modifier,
    formatTime: (Long) -> String = { it.toString() }) {
    val visible = if (state.localAnalysisAvailable) state.analysis.sessions.filterNot { it.hidden } else emptyList()
    Column(modifier) {
        Text(stringResource(Res.string.bsh_records), style = COUITheme.textStyles.headlineS, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                if (visible.isEmpty()) item { BasicComponent(summary = stringResource(
                    if (!state.localAnalysisAvailable) Res.string.bsh_records_unavailable
                    else if (state.loading) Res.string.bsh_loading else if (state.error) Res.string.bsh_read_error else Res.string.bsh_no_records)) }
                visible.forEach { session -> item(key = session.id) {
                    val summary = state.analysis.displaySummaries[session.id]
                    val energy = batteryChargeEnergy(summary, truncated = session.truncated)
                    val duration = summary?.batteryNumber("durMin") ?: session.minutes
                    val soc = if (session.socStart != null && session.socEnd != null)
                        batteryNumberText(session.socStart, 0) + "–" + batteryNumberText(session.socEnd, 0) + "%" else ""
                    Row(Modifier.fillMaxWidth().clickable { onOpen(session.id) }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(formatTime(session.fromMs), style = COUITheme.textStyles.bodyM)
                            Text(listOfNotNull(if (!session.ended) stringResource(Res.string.bsh_active) else null,
                                soc.takeIf { it.isNotBlank() }, batteryChargeEnergySummary(energy)).joinToString(" · "),
                                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                        if (duration != null) {
                            val time = batteryDuration(duration)
                            if (session.ended) Text(time, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                            else RollingMetric(time, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                } }
            }
        }
    }
}

@Composable
internal fun BatteryCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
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
    // Keep the caller's weight on the direct child of its row, including when a value is missing.
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.weight(1f, false), maxLines = 1, softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (tooltip != null && value.isNotBlank() && value != "—") {
                val info = rememberTooltipState()
                val scope = rememberCoroutineScope()
                TooltipBox(state = info, tooltip = { Tooltip(text = tooltip, mode = TooltipMode.Info) }, dismissOnTouchOutside = true, enableUserInput = false) {
                    Icon(COUIIcons.Info, tooltip, Modifier.size(16.dp).clickable { scope.launch { info.show() } },
                        tint = COUITheme.colorScheme.labelTertiary)
                }
            }
        }
        if (value.isBlank() || value == "—") {
            io.github.lswlc33.zeehocoui.ui.MissingValueTooltip(
                reason = tooltip ?: stringResource(Res.string.bsh_value_unavailable),
                textStyle = COUITheme.textStyles.headlineS,
            )
        } else Row(verticalAlignment = Alignment.Bottom) {
            RollingMetric(value, style = COUITheme.textStyles.headlineS, color = LocalContentColor.current,
                modifier = Modifier.weight(1f, false))
            if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary, maxLines = 1, softWrap = false,
                modifier = Modifier.padding(start = 3.dp, bottom = 2.dp))
        }
    }
}

@Composable
private fun BatteryNotice(message: String) { BatteryCard { Text(message, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary) } }
internal fun batteryNumberText(value: Double?, digits: Int = 1): String {
    if (value == null || !value.isFinite()) return "—"
    var factor = 1.0
    repeat(digits) { factor *= 10.0 }
    return (round(value * factor) / factor).toString().let { if (it.endsWith(".0")) it.dropLast(2) else it }
}
@Composable
internal fun batteryDuration(minutes: Double?): String {
    val total = minutes?.takeIf { it.isFinite() && it >= 0.0 }?.toInt() ?: return "—"
    return when {
        total < 60 -> stringResource(Res.string.bsh_duration_minutes, total)
        total % 60 == 0 -> stringResource(Res.string.bsh_duration_hours, total / 60)
        else -> stringResource(Res.string.bsh_duration_hours_minutes, total / 60, total % 60)
    }
}
