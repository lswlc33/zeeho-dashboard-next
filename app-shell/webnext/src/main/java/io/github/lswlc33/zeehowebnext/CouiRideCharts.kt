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
    summary: @Composable () -> Unit,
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
            RideChartLegend(socLabel, socUnit, socColor)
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
            val leftPad = speedTicks.maxOf { measurer.measure(it, labelStyle).size.width }.toFloat() + with(density) { 6.dp.toPx() }
            val rightPad = socTicks.maxOf { measurer.measure(it, labelStyle).size.width }.toFloat() + with(density) { 6.dp.toPx() }
            var canvasSize by remember { mutableStateOf(IntSize.Zero) }
            val plotRight = max(leftPad + 1f, canvasSize.width - rightPad)
            val plotTop = with(density) { 12.dp.toPx() }
            val plotBottom = canvasSize.height - with(density) { 30.dp.toPx() }
            val budget = max(8, (plotRight - leftPad).toInt())
            // Split first; neither downsampling nor fitting can erase missing-data boundaries.
            val speedFit = remember(speedSegments, from, to, budget) {
                prepareHistoryChartFit(speedSegments, from, to, budget)
            }
            val socFit = remember(socSegments, from, to, budget) {
                prepareHistoryChartFit(socSegments, from, to, budget)
            }
            val speedPath = remember(speedFit, leftPad, plotRight, plotTop, plotBottom, speedHigh) {
                prepareChartPath(speedFit) { point ->
                    Offset((leftPad + point.x * (plotRight - leftPad)).toFloat(),
                        (plotBottom - point.y / speedHigh * (plotBottom - plotTop)).toFloat())
                }
            }
            val socPath = remember(socFit, leftPad, plotRight, plotTop, plotBottom) {
                prepareChartPath(socFit) { point ->
                    Offset((leftPad + point.x * (plotRight - leftPad)).toFloat(),
                        (plotBottom - point.y / 100.0 * (plotBottom - plotTop)).toFloat())
                }
            }
            Canvas(Modifier.fillMaxWidth().height(230.dp)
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
                val right = plotRight
                val top = plotTop
                val bottom = plotBottom
                fun x(time: Long) = if (from == to) (left + right) / 2f else
                    (left + rideChartTimeFraction(time, from, to) * (right - left)).toFloat()
                fun y(value: Double, high: Double) = (bottom - value / high * (bottom - top)).toFloat()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = labelStyle.fontSize.toPx() }
                for (step in 0..4) {
                    val py = y(step * 25.0, 100.0)
                    drawLine(colors.divider, Offset(left, py), Offset(right, py), strokeWidth = 1.dp.toPx())
                    paint.textAlign = Paint.Align.RIGHT
                    paint.color = speedColor.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(speedTicks[step], left - 3.dp.toPx(), py + 4.dp.toPx(), paint)
                    paint.textAlign = Paint.Align.LEFT
                    paint.color = socColor.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(socTicks[step], right + 3.dp.toPx(), py + 4.dp.toPx(), paint)
                }
                drawChartFit(speedPath, speedColor)
                drawChartFit(socPath, socColor)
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
                drawChartTimes(paint, from, to, left, right)
            }
        }
        val time = selectedTime
        if (time == null) summary() else {
            // Probe readouts are original observations at the selected timestamp.
            val speedValue = rideChartValueAt(speedRows, time)
            val socValue = rideChartValueAt(socRows, time)
            BasicComponent(title = couiHistoryTime(time),
                summary = "$speedLabel " + (speedValue?.let { couiHistoryNumber(it, 1) } ?: noValue) + " $speedUnit · $socLabel " +
                    (socValue?.let { couiHistoryNumber(it, 1) } ?: noValue) + " $socUnit")
        }
    }
}

@Composable
private fun RideChartLegend(label: String, unit: String, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Canvas(Modifier.width(18.dp).height(12.dp)) {
            drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2.dp.toPx())
        }
        Text("$label ($unit)", style = COUITheme.textStyles.bodyXS, color = color)
    }
}

/** Pure projection: no geometry, SOC combination, interpolation, zero fill, or extrapolation. */
internal fun rideChartRows(points: List<CouiHistoryPoint>, minimum: Double, maximum: Double = Double.MAX_VALUE): List<CouiHistoryPoint> =
    points.filter { it.timeMs > 0 }.map { point ->
        point.copy(value = point.value?.takeIf { it.isFinite() && it in minimum..maximum })
    }.groupBy { it.timeMs }.map { (_, rows) ->
        rows.last().copy(
            gapBefore = rows.any { it.gapBefore } || rows.dropLast(1).any { it.value == null },
            hardGapBefore = rows.any { it.gapBefore && it.hardGapBefore } || rows.dropLast(1).any { it.value == null },
        )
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

internal fun rideChartEdgeSamples(rows: List<CouiHistoryPoint>, trip: LongRange): List<CouiHistoryPoint> {
    val before = rows.asReversed().filter { it.timeMs < trip.first && it.value?.isFinite() == true }.take(2)
    val after = rows.filter { it.timeMs > trip.last && it.value?.isFinite() == true }.take(2)
    // Keep missing rows *between* selected samples so the plot cannot bridge a known gap.
    val from = before.lastOrNull()?.timeMs ?: trip.first
    val to = after.lastOrNull()?.timeMs ?: trip.last
    return rows.filter { it.timeMs in from..to }
}

/** 端点两侧最近的采样最多相隔 10 分钟，超过就不再认为这段补间可信。 */
internal const val RIDE_CHART_BOUNDARY_MS = 10 * 60_000L

/**
 * 某个瞬时时刻的电量：优先取同一毫秒的原始采样，否则由两侧最近的采样线性补间。
 * 采样本身是分钟级的，行程端点几乎不会正好落在采样上；中间断了多久不影响端点值。
 */
internal fun rideChartSocAt(
    rows: List<CouiHistoryPoint>,
    timeMs: Long,
    bracketMs: Long = RIDE_CHART_BOUNDARY_MS,
): Double? {
    var before: CouiHistoryPoint? = null
    var after: CouiHistoryPoint? = null
    for (row in rows) {
        val value = row.value?.takeIf { it.isFinite() } ?: continue
        if (row.timeMs == timeMs) return value
        if (row.timeMs < timeMs) before = row else { after = row; break }
    }
    val left = before
    val right = after
    if (left != null && right != null) {
        val span = right.timeMs - left.timeMs
        // 跨过已知断点（充电、时间缺失）时不能用直线补间，那是编出来的电量。
        val broken = rows.any { it.gapBefore && it.timeMs > left.timeMs && it.timeMs <= right.timeMs }
        if (span <= 0L || span > bracketMs || broken) return null
        val ratio = (timeMs - left.timeMs).toDouble() / span.toDouble()
        return left.value!! + (right.value!! - left.value!!) * ratio
    }
    val single = left ?: right ?: return null
    return single.value!!.takeIf { kotlin.math.abs(timeMs - single.timeMs) <= bracketMs }
}

/** 行程消耗的百分比只取决于首尾两个瞬时电量；中间采样断档不影响，结果取整。 */
internal fun rideChartEnergyUsed(rows: List<CouiHistoryPoint>, trip: LongRange): Double? {
    if (trip.last <= trip.first) return null
    val start = rideChartSocAt(rows, trip.first) ?: return null
    val end = rideChartSocAt(rows, trip.last) ?: return null
    val used = start - end
    // 电量百分比给整数（四舍五入）；回涨说明中间充过电，保持未知。
    if (used < 0.0) return null
    return kotlin.math.floor(used + 0.5)
}
