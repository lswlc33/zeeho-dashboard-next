package io.github.lswlc33.zeehowebnext

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.abs
import kotlin.math.max

/** Shared millisecond X axis, speed on the left, unchanged recorded SOC on a fixed 0..100% right axis. */
@Composable
internal fun CouiRideHistoryChart(
    speed: List<CouiHistoryPoint>,
    soc: List<CouiHistoryPoint>,
    modifier: Modifier = Modifier,
) {
    val speedRows = remember(speed) { rideChartRows(speed, 0.0) }
    val socRows = remember(soc) { rideChartRows(soc, 0.0, 100.0) }
    val speedSegments = remember(speedRows) { rideChartSegments(speedRows) }
    val socSegments = remember(socRows) { rideChartSegments(socRows) }
    val times = remember(speedRows, socRows) { rideChartTimes(speedRows, socRows) }
    val speedValues = remember(speedRows) { speedRows.mapNotNull { it.value } }
    val socValues = remember(socRows) { socRows.mapNotNull { it.value } }
    var selectedTime by remember(speedRows, socRows) { mutableStateOf<Long?>(null) }
    val colors = COUITheme.colorScheme
    val speedColor = colors.primary
    val socColor = colors.labelSecondary
    val speedLabel = stringResource(R.string.rd_speed_chart)
    val socLabel = stringResource(R.string.rd_soc_chart)
    val speedUnit = stringResource(R.string.ch_kmh)
    val socUnit = stringResource(R.string.ch_percent)
    val title = stringResource(R.string.rdv_speed_soc_chart)
    val noValue = stringResource(R.string.ch_no_value)
    val description = stringResource(R.string.ch_chart_accessibility, title, speedValues.size + socValues.size)
    Column(modifier) {
        BasicComponent(title = title)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            RideChartLegend(speedLabel, speedUnit, speedColor)
            RideChartLegend(socLabel, socUnit, socColor, dashed = true)
        }
        if (speedValues.isEmpty() && socValues.isEmpty()) {
            BasicComponent(summary = stringResource(R.string.ch_no_samples))
        } else {
            val from = times.first()
            val to = times.last()
            val span = (to - from).coerceAtLeast(1L).toDouble()
            val speedHigh = max(1.0, (speedValues.maxOrNull() ?: 0.0) * 1.12)
            val speedTicks = (0..4).map { couiHistoryNumber(speedHigh * it / 4.0, 1) }
            val socTicks = (0..4).map { (it * 25).toString() }
            val density = LocalDensity.current
            val labelStyle = androidx.compose.ui.text.TextStyle(fontSize = COUITheme.textStyles.bodyXS.fontSize)
            val measurer = rememberTextMeasurer()
            val leftPad = speedTicks.maxOf { measurer.measure(it, labelStyle).size.width }.toFloat() + with(density) { 10.dp.toPx() }
            val rightPad = socTicks.maxOf { measurer.measure(it, labelStyle).size.width }.toFloat() + with(density) { 10.dp.toPx() }
            var canvasSize by remember { mutableStateOf(IntSize.Zero) }
            val budget = max(8, canvasSize.width)
            // Split first: a downsampling bucket must never erase null/gap boundaries.
            val plottedSpeed = remember(speedSegments, budget) { speedSegments.map { downsample(it, budget) } }
            val plottedSoc = remember(socSegments, budget) { socSegments.map { downsample(it, budget) } }
            Canvas(Modifier.fillMaxWidth().height(230.dp).padding(horizontal = 12.dp)
                .onSizeChanged { canvasSize = it }
                .semantics { contentDescription = description }
                .pointerInput(times, canvasSize, leftPad, rightPad) {
                    fun pick(x: Float) {
                        val right = max(leftPad + 1f, canvasSize.width - rightPad)
                        val fraction = ((x - leftPad) / (right - leftPad)).coerceIn(0f, 1f)
                        val target = from + fraction * span
                        selectedTime = times.minByOrNull { abs(it - target) }
                    }
                    detectDragGesturesAfterLongPress(
                        onDragStart = { pick(it.x) },
                        onDrag = { change, _ -> pick(change.position.x); change.consume() },
                        onDragEnd = { selectedTime = null },
                        onDragCancel = { selectedTime = null },
                    )
                }) {
                val left = leftPad
                val right = max(left + 1f, size.width - rightPad)
                val top = 12.dp.toPx()
                val bottom = size.height - 30.dp.toPx()
                fun x(time: Long) = if (from == to) (left + right) / 2f else
                    (left + rideChartTimeFraction(time, from, to) * (right - left)).toFloat()
                fun y(value: Double, high: Double) = (bottom - value / high * (bottom - top)).toFloat()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = labelStyle.fontSize.toPx() }
                for (step in 0..4) {
                    val py = y(step * 25.0, 100.0)
                    drawLine(colors.divider, Offset(left, py), Offset(right, py), strokeWidth = 1.dp.toPx())
                    paint.textAlign = Paint.Align.RIGHT
                    paint.color = speedColor.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(speedTicks[step], left - 6.dp.toPx(), py + 4.dp.toPx(), paint)
                    paint.textAlign = Paint.Align.LEFT
                    paint.color = socColor.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(socTicks[step], right + 6.dp.toPx(), py + 4.dp.toPx(), paint)
                }
                fun drawSeries(segments: List<List<CouiHistoryPoint>>, color: Color, high: Double, dashed: Boolean) {
                    val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 3.dp.toPx())) else null
                    segments.forEach { segment ->
                        if (segment.size == 1) {
                            val point = segment.single()
                            drawCircle(color, 2.5.dp.toPx(), Offset(x(point.timeMs), y(point.value!!, high)))
                        }
                        segment.zipWithNext().forEach { (before, point) ->
                            drawLine(color, Offset(x(before.timeMs), y(before.value!!, high)),
                                Offset(x(point.timeMs), y(point.value!!, high)),
                                strokeWidth = 2.dp.toPx(), pathEffect = dash)
                        }
                    }
                }
                drawSeries(plottedSpeed, speedColor, speedHigh, dashed = false)
                drawSeries(plottedSoc, socColor, 100.0, dashed = true)
                selectedTime?.let { time ->
                    val px = x(time)
                    drawLine(colors.labelSecondary.copy(alpha = 0.6f), Offset(px, top), Offset(px, bottom), strokeWidth = 1.dp.toPx())
                    listOf(Triple(rideChartValueAt(speedRows, time), speedHigh, speedColor),
                        Triple(rideChartValueAt(socRows, time), 100.0, socColor)).forEach { (value, high, color) ->
                        if (value != null) {
                            val center = Offset(px, y(value, high))
                            drawCircle(colors.backgroundWithCard, 5.dp.toPx(), center)
                            drawCircle(color, 3.dp.toPx(), center)
                        }
                    }
                }
                paint.color = colors.labelSecondary.toArgb()
                paint.textAlign = Paint.Align.LEFT
                drawContext.canvas.nativeCanvas.drawText(couiHistoryTime(from, short = true), left, size.height - 8.dp.toPx(), paint)
                if (to != from) {
                    paint.textAlign = Paint.Align.RIGHT
                    drawContext.canvas.nativeCanvas.drawText(couiHistoryTime(to, short = true), right, size.height - 8.dp.toPx(), paint)
                }
            }
            val time = selectedTime
            // At a probe time show only readings recorded at that exact millisecond, never a nearby SOC as simultaneous.
            val speedValue = if (time == null) speedValues.takeIf { it.isNotEmpty() }?.average() else rideChartValueAt(speedRows, time)
            val socValue = if (time == null) socValues.takeIf { it.isNotEmpty() }?.average() else rideChartValueAt(socRows, time)
            BasicComponent(title = time?.let { couiHistoryTime(it) } ?: stringResource(R.string.ch_chart_average),
                summary = "$speedLabel " + (speedValue?.let { couiHistoryNumber(it, 1) } ?: noValue) + " $speedUnit · $socLabel " +
                    (socValue?.let { couiHistoryNumber(it, 1) } ?: noValue) + " $socUnit")
            BasicComponent(summary = stringResource(R.string.rdv_chart_hint))
        }
    }
}

@Composable
private fun RideChartLegend(label: String, unit: String, color: Color, modifier: Modifier = Modifier, dashed: Boolean = false) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Canvas(Modifier.width(18.dp).height(12.dp)) {
            drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2.dp.toPx(),
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 3.dp.toPx())) else null)
        }
        Text("$label ($unit)", style = COUITheme.textStyles.bodyXS, color = color)
    }
}

/** Pure projection: no geometry, SOC combination, interpolation, zero fill, or extrapolation. */
internal fun rideChartRows(points: List<CouiHistoryPoint>, minimum: Double, maximum: Double = Double.MAX_VALUE): List<CouiHistoryPoint> =
    points.filter { it.timeMs > 0 }.map { point ->
        point.copy(value = point.value?.takeIf { it.isFinite() && it in minimum..maximum })
    }.groupBy { it.timeMs }.map { (_, rows) ->
        rows.last().copy(gapBefore = rows.any { it.gapBefore } || rows.dropLast(1).any { it.value == null })
    }.sortedBy { it.timeMs }

/** Break before drawing/downsampling so even a one-point gap cannot be hidden in a dense bucket. */
internal fun rideChartSegments(rows: List<CouiHistoryPoint>, maxGapMs: Long = 10 * 60_000L): List<List<CouiHistoryPoint>> {
    val segments = mutableListOf<List<CouiHistoryPoint>>()
    var current = mutableListOf<CouiHistoryPoint>()
    rows.forEach { point ->
        if (point.value?.isFinite() != true) {
            if (current.isNotEmpty()) segments += current
            current = mutableListOf()
        } else {
            if (point.gapBefore || (current.lastOrNull()?.let { point.timeMs - it.timeMs > maxGapMs } == true)) {
                if (current.isNotEmpty()) segments += current
                current = mutableListOf()
            }
            current += point
        }
    }
    if (current.isNotEmpty()) segments += current
    return segments
}

/** Both traces use this union and the same timestamp fraction, including SOC-only or speed-only histories. */
internal fun rideChartTimes(speed: List<CouiHistoryPoint>, soc: List<CouiHistoryPoint>): List<Long> =
    (speed + soc).map { it.timeMs }.distinct().sorted()

internal fun rideChartTimeFraction(timeMs: Long, from: Long, to: Long): Double =
    if (from == to) 0.5 else (timeMs - from).toDouble() / (to - from).toDouble()

/** Exact timestamp lookup: missing observations remain unknown in synchronized probe readouts. */
internal fun rideChartValueAt(rows: List<CouiHistoryPoint>, timeMs: Long): Double? =
    rows.firstOrNull { it.timeMs == timeMs }?.value?.takeIf { it.isFinite() }
