package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import org.jetbrains.compose.resources.stringResource
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** One real millisecond axis for both traces and a timestamp-synchronized touch readout. */
@Composable
internal fun AndroidRideDualChart(title: String, first: List<AndroidRidePoint>, second: List<AndroidRidePoint>,
    firstLabel: String, firstUnit: String, secondLabel: String, secondUnit: String, bounds: LongRange? = null) {
    val a = androidRideChartWindowRows(androidRideChartRows(first, if (firstUnit == "A") -Double.MAX_VALUE else 0.0,
        if (firstUnit == "%") 100.0 else Double.MAX_VALUE), bounds, interpolateBoundaries = firstUnit == "%")
    val b = androidRideChartWindowRows(androidRideChartRows(second, if (secondUnit == "A") -Double.MAX_VALUE else 0.0,
        if (secondUnit == "%") 100.0 else Double.MAX_VALUE), bounds, interpolateBoundaries = secondUnit == "%")
    val aSegments = remember(a) { androidRideChartSegments(a) }
    val bSegments = remember(b) { androidRideChartSegments(b) }
    val aValid = remember(a) { a.filter { it.value?.isFinite() == true } }
    val bValid = remember(b) { b.filter { it.value?.isFinite() == true } }
    val aPath = remember { Path() }
    val bPath = remember { Path() }
    val times = androidRideChartTimes(a, b).filter { bounds == null || it in bounds }
    val from = bounds?.first ?: times.firstOrNull(); val to = bounds?.last ?: times.lastOrNull()
    var selected by remember(a, b, bounds) { mutableStateOf<Long?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    var height by remember { mutableFloatStateOf(1f) }
    val density = LocalDensity.current
    val hitTolerancePx = with(density) { 24.dp.toPx() }
    val verticalPaddingPx = with(density) { 8.dp.toPx() }
    val primary = COUITheme.colorScheme.primary; val secondary = COUITheme.colorScheme.labelSecondary; val grid = COUITheme.colorScheme.divider
    fun selectionTrack(rows: List<AndroidRidePoint>, percent: Boolean): AndroidRideChartSelectionTrack {
        val values = rows.mapNotNull { it.value?.takeIf { value -> value.isFinite() } }
        return AndroidRideChartSelectionTrack(
            rows,
            minimum = if (percent) 0.0 else minOf(0.0, values.minOrNull() ?: 0.0),
            maximum = if (percent) 100.0 else maxOf(1.0, values.maxOrNull() ?: 1.0),
        )
    }
    fun select(position: Offset) {
        val start = from
        val end = to
        if (start == null || end == null || times.isEmpty()) { selected = null; return }
        selected = androidRideChartSelectionTimeAt(
            position.x.toDouble() / width, position.y.toDouble() / height, start, end,
            listOf(selectionTrack(a, firstUnit == "%"), selectionTrack(b, secondUnit == "%")),
            hitToleranceFraction = (hitTolerancePx / height).toDouble(),
            verticalPaddingFraction = (verticalPaddingPx / height).toDouble(),
            wholePlot = true,
        )
    }
    fun readout(rows: List<AndroidRidePoint>, unit: String): String {
        val time = selected
        if (time != null) {
            val probe = androidRideChartProbeAt(rows, time)
            val value = probe?.let { (if (it.interpolated) "~" else "") + androidRideNumber(it.value) } ?: "—"
            return "$value $unit"
        }
        val values = rows.mapNotNull { it.value?.takeIf { value -> value.isFinite() } }
        return if (values.isEmpty()) "—"
            else if (unit == "%") androidRideNumber(values.max()) + "–" + androidRideNumber(values.min()) + " " + unit
            else androidRideNumber(values.min()) + "–" + androidRideNumber(values.max()) + " " + unit
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = COUITheme.textStyles.headlineXS)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(firstLabel + " · " + readout(a, firstUnit), style = COUITheme.textStyles.bodyS, color = primary, modifier = Modifier.weight(1f))
            Text(secondLabel + " · " + readout(b, secondUnit), style = COUITheme.textStyles.bodyS, color = secondary, modifier = Modifier.weight(1f))
        }
        if (from == null || to == null || (a + b).none { it.value != null }) Text(stringResource(Res.string.ride_parity_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        else {
            val description = title + ": " + a.count { it.value != null } + "; " + b.count { it.value != null }
            Canvas(Modifier.fillMaxWidth().height(180.dp).onSizeChanged {
                width = it.width.toFloat().coerceAtLeast(1f); height = it.height.toFloat().coerceAtLeast(1f)
            }.semantics { contentDescription = description }
                .pointerInput(a, b, bounds) { detectTapGestures { select(it) } }
                .pointerInput(a, b, bounds) { detectDragGesturesAfterLongPress(onDragStart = ::select) { change, _ -> select(change.position); change.consume() } }) {
                val span = (to - from).coerceAtLeast(1L).toDouble(); val pad = 8.dp.toPx()
                fun line(
                    rows: List<AndroidRidePoint>,
                    segments: List<List<AndroidRidePoint>>,
                    valid: List<AndroidRidePoint>,
                    color: Color,
                    soc: Boolean,
                    path: Path,
                ) {
                    if (valid.isEmpty()) return
                    val minimum = if (soc) 0.0 else minOf(0.0, valid.minOf { it.value!! })
                    val maximum = if (soc) 100.0 else valid.maxOf { it.value!! }.coerceAtLeast(1.0)
                    fun x(timeMs: Long) = ((timeMs - from) / span * size.width).toFloat()
                    fun y(value: Double) = (size.height - pad - (value - minimum) / (maximum - minimum).coerceAtLeast(1.0) * (size.height - 2 * pad)).toFloat()
                    fun at(timeMs: Long, value: Double) = Offset(x(timeMs), y(value))
                    path.rewind()
                    for (segmentIndex in segments.indices) {
                        val segment = segments[segmentIndex]
                        if (segment.isEmpty()) continue
                        val firstValue = segment[0].value ?: continue
                        path.moveTo(x(segment[0].timeMs), y(firstValue))
                        for (index in 0 until segment.lastIndex) {
                            val start = segment[index]
                            val end = segment[index + 1]
                            val startValue = start.value ?: continue
                            val endValue = end.value ?: continue
                            val controlStart = androidRideChartFitControlValue(
                                segment.getOrNull(index - 1), start, end, segment.getOrNull(index + 2), controlAtStart = true,
                            )
                            val controlEnd = androidRideChartFitControlValue(
                                segment.getOrNull(index - 1), start, end, segment.getOrNull(index + 2), controlAtStart = false,
                            )
                            val leftX = x(start.timeMs)
                            val rightX = x(end.timeMs)
                            val third = (rightX - leftX) / 3f
                            path.cubicTo(leftX + third, y(controlStart), rightX - third, y(controlEnd), rightX, y(endValue))
                        }
                        for (index in segment.indices) {
                            val point = segment[index]
                            if (point.timeMs in from..to) drawCircle(color, 2.dp.toPx(), at(point.timeMs, point.value!!))
                        }
                    }
                    drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                    selected?.let { time ->
                        androidRideChartProbeAt(rows, time)?.let { probe ->
                            drawCircle(color, 4.dp.toPx(), at(time, probe.value))
                        }
                    }
                }
                repeat(3) { n -> val y = pad + (size.height - 2 * pad) * n / 2; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
                clipRect {
                    line(a, aSegments, aValid, primary, firstUnit == "%", aPath)
                    line(b, bSegments, bValid, secondary, secondUnit == "%", bPath)
                }
                selected?.let { t -> val x = ((t - from) / span * size.width).toFloat(); drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx()) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatHomeLocalDateTime(from, "HH:mm:ss"), style = COUITheme.textStyles.bodyXS, color = secondary)
                if (selected != null) Text(formatHomeLocalDateTime(selected!!, "HH:mm:ss"), style = COUITheme.textStyles.bodyXS, color = primary)
                Text(formatHomeLocalDateTime(to, "HH:mm:ss"), style = COUITheme.textStyles.bodyXS, color = secondary)
            }
        }
    }
}

/** Calendar labels are keys, never positions or timestamps in a guessed time zone. */
internal fun androidRideMonthBars(values: List<Pair<String, Double?>>): List<Pair<String, Double?>> =
    values.filter { (month, _) -> month.length == 7 && androidRideDate(month + "-01") == month + "-01" }
        .distinctBy { it.first }.sortedBy { it.first }
        .map { (month, value) -> month to value?.takeIf { it.isFinite() && it >= 0.0 } }

/** Native CouiHistoryPage's 1/2/5/10 step selection, with finite UI bounds. */
internal fun androidRideMonthBarTop(peak: Double): Double {
    if (!peak.isFinite() || peak <= 0.0) return 1.0
    val rough = peak / 3.0
    if (rough <= 0.0) return peak
    val power = 10.0.pow(floor(log10(rough)))
    val step = listOf(1.0, 2.0, 5.0, 10.0).firstOrNull { it * power >= rough }?.times(power)
        ?.takeIf { it.isFinite() && it > 0.0 } ?: return peak
    return (ceil(peak / step) * step).takeIf { it.isFinite() && it >= peak } ?: peak
}

@Composable
internal fun AndroidRideDistribution(
    values: List<Pair<String, Double?>>,
    unit: String,
    modifier: Modifier = Modifier,
    onOpenMonth: (String) -> Unit,
) {
    val bars = remember(values) { androidRideMonthBars(values) }
    var selectedMonth by remember(values) { mutableStateOf<String?>(null) }
    val primary = COUITheme.colorScheme.primary
    val secondary = COUITheme.colorScheme.labelSecondary
    val grid = COUITheme.colorScheme.divider
    val noReport = stringResource(Res.string.ride_chart_not_reported)
    val showValue = stringResource(Res.string.ride_chart_show_value)
    val top = androidRideMonthBarTop(bars.mapNotNull { it.second }.maxOrNull() ?: 0.0)
    var plotWidth by remember(bars) { mutableFloatStateOf(1f) }
    var plotHeight by remember(bars) { mutableFloatStateOf(140f) }
    val haptic = rememberCouiHaptic()
    fun selectAt(position: Offset): Boolean {
        val index = androidRideMonthBarHitIndexAt(
            (position.x / plotWidth).toDouble(), (position.y / plotHeight).toDouble(), bars, top,
        )
        selectedMonth = index?.let { bars[it].first }
        return index != null
    }
    val ticks = listOf(top, top * (2.0 / 3.0), top / 3.0, 0.0)
    val monthLabels = bars.map { (month, _) ->
        stringResource(Res.string.android_ride_month_label, month.take(4).toInt(), month.takeLast(2).toInt())
    }
    val readings = bars.mapIndexed { index, (_, value) ->
        stringResource(Res.string.ride_chart_month_readout, monthLabels[index],
            value?.let { androidRideNumber(it) + " " + unit } ?: noReport)
    }
    val selectedIndex = selectedMonth?.let { selected -> bars.indexOfFirst { it.first == selected }.takeIf { it >= 0 } }
    val observed = bars.mapNotNull { it.second?.takeIf(Double::isFinite) }
    val rangeReadout = if (observed.isEmpty()) "—" else androidRideNumber(observed.min()) + "–" + androidRideNumber(observed.max()) + " " + unit
    val selectedReadout = selectedIndex?.let { readings[it] } ?: rangeReadout
    val years = bars.groupBy { it.first.take(4) }
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (bars.isEmpty()) {
            Text(stringResource(Res.string.ride_parity_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        } else {
            Text(selectedReadout, style = COUITheme.textStyles.headlineXS, color = primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            selectedIndex?.let { index ->
                Chip(selected = false, label = stringResource(Res.string.ride_insight_to_month, monthLabels[index]),
                    onClick = { onOpenMonth(bars[index].first) })
            }
            Text(stringResource(Res.string.ride_chart_distance_axis, unit),
                style = COUITheme.textStyles.bodyXS, color = secondary)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AndroidRideMonthValueAxis(ticks, Modifier.height(140.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth().height(140.dp)
                        .onSizeChanged { plotWidth = it.width.toFloat().coerceAtLeast(1f); plotHeight = it.height.toFloat().coerceAtLeast(1f) }
                        .pointerInput(bars, top, plotHeight) { detectTapGestures { selectAt(it) } }
                        .pointerInput(bars, top, plotHeight) { detectDragGesturesAfterLongPress(
                            onDragStart = { if (selectAt(it)) haptic(CouiHapticEffect.Switch) },
                            onDrag = { change, _ -> selectAt(change.position); change.consume() },
                        ) }) {
                        Canvas(Modifier.matchParentSize()) {
                            ticks.indices.forEach { index ->
                                val y = size.height * index / ticks.lastIndex
                                drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                            }
                        }
                        Row(Modifier.fillMaxSize()) {
                            bars.forEachIndexed { index, (month, value) ->
                                val active = selectedMonth == month
                                Box(
                                    Modifier.weight(1f).fillMaxHeight()
                                        .semantics {
                                            contentDescription = readings[index]
                                            selected = active
                                            role = Role.Button
                                            onClick(label = showValue) { selectedMonth = month; true }
                                        },
                                    contentAlignment = Alignment.BottomCenter,
                                ) {
                                    if (value == null) {
                                        Text("—", style = COUITheme.textStyles.bodyXS, color = secondary,
                                            modifier = Modifier.clearAndSetSemantics { })
                                    } else {
                                        val fraction = (value / top).toFloat().coerceIn(0f, 1f)
                                            .coerceAtLeast(if (value > 0.0) 0.02f else 0f)
                                        val barHeight = if (value == 0.0) Modifier.height(2.dp) else Modifier.fillMaxHeight(fraction)
                                        Box(Modifier.fillMaxWidth(0.74f).then(barHeight)
                                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                            .background(primary.copy(alpha = if (active) 1f else 0.68f)))
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        bars.forEachIndexed { index, (month, _) ->
                            Text(month.takeLast(2).toInt().toString(), Modifier.weight(1f).clearAndSetSemantics { },
                                style = COUITheme.textStyles.bodyXS, textAlign = TextAlign.Center,
                                color = if (index == selectedIndex) primary else secondary, maxLines = 1)
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        years.forEach { (year, entries) ->
                            Text(year, Modifier.weight(entries.size.toFloat()), style = COUITheme.textStyles.bodyXS,
                                color = secondary, textAlign = TextAlign.Center, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** Tick centres share the plot's exact y positions, independently of font scale. */
@Composable
private fun AndroidRideMonthValueAxis(ticks: List<Double>, modifier: Modifier = Modifier) {
    Layout(content = {
        ticks.forEach { tick ->
            Text(androidRideNumber(tick), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary, maxLines = 1, softWrap = false)
        }
    }, modifier = modifier) { children, constraints ->
        val labels = children.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val width = labels.maxOfOrNull { it.width } ?: 0
        val height = constraints.maxHeight
        layout(width, height) {
            labels.forEachIndexed { index, label ->
                val y = (height * index.toFloat() / ticks.lastIndex.coerceAtLeast(1)).toInt()
                label.placeRelative(width - label.width, y - label.height / 2)
            }
        }
    }
}
