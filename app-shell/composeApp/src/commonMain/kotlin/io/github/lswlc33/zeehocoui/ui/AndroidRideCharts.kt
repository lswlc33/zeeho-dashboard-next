package io.github.lswlc33.zeehocoui.ui
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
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
internal fun AndroidRideDualChart(
    title: String, first: List<AndroidRidePoint>, second: List<AndroidRidePoint>,
    firstLabel: String, firstUnit: String, secondLabel: String, secondUnit: String,
    bounds: LongRange? = null, cursor: MutableState<Long?>? = null,
) {
    fun window(rows: List<AndroidRidePoint>, unit: String) = androidRideChartWindowRows(
        androidRideChartRows(rows, if (unit == "A") -Double.MAX_VALUE else 0.0, if (unit == "%") 100.0 else Double.MAX_VALUE),
        bounds, interpolateBoundaries = unit == "%",
    )
    val a = remember(first, firstUnit, bounds) { window(first, firstUnit) }
    val b = remember(second, secondUnit, bounds) { window(second, secondUnit) }
    var width by remember { mutableFloatStateOf(1f) }
    var height by remember { mutableFloatStateOf(1f) }
    val aSegments = remember(a, width) { androidRideChartSegments(a).map { androidRideChartDecimateSegment(it, width.toInt()) } }
    val bSegments = remember(b, width) { androidRideChartSegments(b).map { androidRideChartDecimateSegment(it, width.toInt()) } }
    val aValid = remember(a) { a.filter { it.value?.isFinite() == true } }
    val bValid = remember(b) { b.filter { it.value?.isFinite() == true } }
    val aPath = remember { Path() }
    val bPath = remember { Path() }
    val times = remember(a, b) { androidRideChartTimes(a, b) }
    val from = bounds?.first ?: times.firstOrNull(); val to = bounds?.last ?: times.lastOrNull()
    var selected by (cursor ?: remember(a, b, bounds) { mutableStateOf<Long?>(null) })
    val selectedTime = selected?.takeIf { from != null && to != null && it in from..to }
    val haptic = rememberCouiHaptic()
    val density = LocalDensity.current
    val hitTolerancePx = with(density) { 24.dp.toPx() }
    val verticalPaddingPx = with(density) { 8.dp.toPx() }
    val primary = COUITheme.colorScheme.primary; val secondary = COUITheme.colorScheme.labelSecondary; val grid = COUITheme.colorScheme.divider
    fun selectionTrack(rows: List<AndroidRidePoint>, soc: Boolean): AndroidRideChartSelectionTrack {
        val values = rows.mapNotNull { it.value?.takeIf { value -> value.isFinite() } }
        return AndroidRideChartSelectionTrack(
            rows,
            minimum = if (soc) 0.0 else minOf(0.0, values.minOrNull() ?: 0.0),
            maximum = if (soc) 100.0 else maxOf(1.0, values.maxOrNull() ?: 1.0),
        )
    }
    val tracks = remember(a, b, firstUnit, secondUnit) {
        listOf(selectionTrack(a, firstUnit == "%"), selectionTrack(b, secondUnit == "%"))
    }
    fun select(position: Offset) {
        val start = from
        val end = to
        if (start == null || end == null || times.isEmpty()) { selected = null; return }
        selected = androidRideChartSelectionTimeAt(
            position.x.toDouble() / width, (position.y.toDouble() / height).coerceIn(0.0, 1.0), start, end, tracks,
            hitToleranceFraction = (hitTolerancePx / height).toDouble(),
            verticalPaddingFraction = (verticalPaddingPx / height).toDouble(),
            wholePlot = true,
        )
    }
    fun readout(rows: List<AndroidRidePoint>, unit: String): String {
        val time = selectedTime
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
        val firstText = firstLabel + " · " + readout(a, firstUnit)
        val secondText = secondLabel + " · " + readout(b, secondUnit)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(firstText, style = COUITheme.textStyles.bodyS, color = primary, modifier = Modifier.weight(1f))
            Text(secondText, style = COUITheme.textStyles.bodyS, color = secondary, modifier = Modifier.weight(1f))
        }
        if (from == null || to == null || (aValid.isEmpty() && bValid.isEmpty())) Text(stringResource(Res.string.ride_parity_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        else {
            val clock = selectedTime?.let { formatHomeLocalDateTime(it, "HH:mm:ss") }
            val description = title + ": " + aValid.size + "; " + bValid.size
            fun DrawScope.plotY(track: AndroidRideChartSelectionTrack, value: Double): Float {
                val pad = 8.dp.toPx()
                val fraction = (value - track.minimum) / (track.maximum - track.minimum)
                return (size.height - pad - fraction * (size.height - 2 * pad)).toFloat()
            }
            Canvas(Modifier.fillMaxWidth().height(180.dp).onSizeChanged {
                width = it.width.toFloat().coerceAtLeast(1f); height = it.height.toFloat().coerceAtLeast(1f)
            }.semantics {
                contentDescription = description
                if (cursor != null && to > from) {
                    val fraction = androidRideChartTimeFraction(selectedTime ?: from, from, to)
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction.toFloat(), 0f..1f)
                    stateDescription = listOfNotNull(clock, firstText, secondText).joinToString(", ")
                    setProgress { select(Offset(it * width, height / 2f)); true }
                }
            }.pointerInput(a, b, bounds, cursor) { detectTapGestures { select(it) } }
                .pointerInput(a, b, bounds, cursor) {
                    if (cursor == null) {
                        detectDragGesturesAfterLongPress(onDragStart = ::select) { change, _ -> select(change.position); change.consume() }
                        return@pointerInput
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { select(it); haptic(CouiHapticEffect.Switch) },
                        onHorizontalDrag = { change, _ -> select(change.position); change.consume() },
                    )
                }
                // Keep the fitted paths in their own layer while only the playhead moves.
                .drawWithContent {
                    drawContent()
                    val time = selectedTime ?: return@drawWithContent
                    val x = (androidRideChartTimeFraction(time, from, to) * size.width).toFloat()
                    drawLine(primary.copy(alpha = 0.65f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                    fun marker(track: AndroidRideChartSelectionTrack, color: Color) {
                        val probe = androidRideChartProbeAt(track.rows, time) ?: return
                        drawCircle(color, 4.dp.toPx(), Offset(x, plotY(track, probe.value)))
                    }
                    marker(tracks[0], primary)
                    marker(tracks[1], secondary)
                }.graphicsLayer()) {
                val pad = 8.dp.toPx()
                fun x(timeMs: Long) = (androidRideChartTimeFraction(timeMs, from, to) * size.width).toFloat()
                fun line(
                    track: AndroidRideChartSelectionTrack,
                    segments: List<List<AndroidRidePoint>>,
                    color: Color,
                    path: Path,
                ) {
                    if (segments.isEmpty()) return
                    fun y(value: Double) = plotY(track, value)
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
                }
                repeat(3) { n -> val y = pad + (size.height - 2 * pad) * n / 2; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
                clipRect {
                    line(tracks[0], aSegments, primary, aPath)
                    line(tracks[1], bSegments, secondary, bPath)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatHomeLocalDateTime(from, "HH:mm:ss"), style = COUITheme.textStyles.bodyXS, color = secondary)
                if (clock != null) Text(clock, style = COUITheme.textStyles.bodyXS, color = primary)
                Text(formatHomeLocalDateTime(to, "HH:mm:ss"), style = COUITheme.textStyles.bodyXS, color = secondary)
            }
            if (cursor != null) Text(stringResource(Res.string.ride_cursor_hint), style = COUITheme.textStyles.bodyXS, color = secondary)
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
internal fun rememberRideReveal(durationMillis: Int, hasData: Boolean): State<Float> {
    if (!LocalResultAnimationsReady.current || !hasData) return remember { mutableFloatStateOf(1f) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, tween(durationMillis, easing = LinearEasing)) }
    return progress.asState()
}

@Composable
internal fun AndroidRideDistribution(
    values: List<Pair<String, Double?>>,
    unit: String,
    modifier: Modifier = Modifier,
) {
    val bars = remember(values) { androidRideMonthBars(values) }
    val revealProgress = key(bars) { rememberRideReveal(1100, bars.any { it.second != null }) }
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
                                            .graphicsLayer {
                                                transformOrigin = TransformOrigin(0.5f, 1f)
                                                scaleY = ((revealProgress.value * 1100f - index * 34f) / 460f).coerceIn(0f, 1f)
                                            }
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
