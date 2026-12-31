package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.battery.CouiCurvePoint
import io.github.lswlc33.zeehocoui.battery.couiShapePreservingRuns
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import org.jetbrains.compose.resources.stringResource
import kotlin.math.max
import kotlin.math.min

internal data class BatteryChargeSeries(val label: String, val unit: String, val points: List<AndroidRidePoint>,
    val fixedMin: Double? = null, val fixedMax: Double? = null, val displayedValues: Map<Long, Double> = emptyMap())

/** Original native scale: each metric has its own zero baseline and 12% headroom; tire pressure is fixed 0–3 bar. */
@Composable
internal fun BatteryChargePlot(series: List<BatteryChargeSeries>, modifier: Modifier = Modifier, charge: Boolean = true) {
    val prepared = remember(series) { series.mapNotNull { item ->
        val rows = androidRideChartRows(item.points, -Double.MAX_VALUE)
        if (rows.none { it.value != null }) null else item to rows
    } }
    val colors = COUITheme.colorScheme
    if (prepared.isEmpty()) {
        BasicComponent(title = stringResource(Res.string.feedback_battery_measured_range),
            summary = "— · " + stringResource(Res.string.ride_parity_no_samples))
        return
    }
    val palette = listOf(colors.primary, colors.primary.copy(alpha = 0.62f), colors.primary.copy(alpha = 0.42f), colors.primary.copy(alpha = 0.85f))
    val times = prepared.flatMap { (_, rows) -> rows.filter { it.value != null }.map { it.timeMs } }.distinct().sorted()
    val from = times.first(); val to = times.last(); val span = (to - from).coerceAtLeast(1L).toDouble()
    var selected by remember(prepared) { mutableStateOf<Long?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val ranges = prepared.map { (item, rows) ->
        val values = rows.mapNotNull { it.value }
        val low = item.fixedMin ?: min(0.0, values.min())
        val peak = values.max()
        val high = item.fixedMax ?: if (peak == low) low + 1.0 else peak + (peak - low) * 0.12
        low to (high - low).takeIf { it > 0 }!!.coerceAtLeast(0.0001)
    }
    val labelStyle = TextStyle(fontSize = COUITheme.textStyles.bodyS.fontSize, color = colors.labelSecondary, fontFamily = COUITheme.fontFamily)
    val measurer = rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    fun ticks(index: Int): List<String> = ranges.getOrNull(index)?.let { (low, delta) ->
        (0..4).map { androidRideNumber(low + delta * it / 4.0, 1) }
    }.orEmpty()
    val leftLabels = ticks(0); val rightLabels = if (prepared.size > 1) ticks(1) else emptyList()
    val left = (leftLabels.maxOfOrNull { measurer.measure(it, labelStyle).size.width } ?: 0).toFloat() + with(density) { 7.dp.toPx() }
    val rightPad = (rightLabels.maxOfOrNull { measurer.measure(it, labelStyle).size.width } ?: 0).toFloat() + with(density) { 7.dp.toPx() }
    val top = with(density) { 14.dp.toPx() }; val bottomPad = with(density) { 34.dp.toPx() }
    val runs = remember(prepared, charge, size.width) { prepared.map { (_, rows) ->
        val segments = if (charge) batteryChargeChartSegments(rows) else androidRideChartSegments(rows, 15 * 60_000L)
        segments.flatMap { segment -> couiShapePreservingRuns(canvasMinMaxDecimate(segment.map { CouiCurvePoint((it.timeMs - from).toDouble(), it.value!!) }, size.width)) }
    } }
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicComponent(title = selected?.let(::androidRideTime) ?: stringResource(Res.string.feedback_battery_measured_range))
        prepared.chunked(2).forEachIndexed { rowIndex, pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEachIndexed { column, (item, rows) ->
                    val readout = batteryChargeChartReadout(rows, selected, item.displayedValues)
                    val text = if (selected != null) androidRideNumber(readout.selected) + " " + item.unit else
                        stringResource(Res.string.feedback_battery_range_value, androidRideNumber(readout.minimum), androidRideNumber(readout.maximum), item.unit)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.label, style = COUITheme.textStyles.bodyS, color = palette[(rowIndex * 2 + column) % palette.size])
                        if (selected == null) Text(text, style = COUITheme.textStyles.bodyM)
                        else RollingMetric(text, style = COUITheme.textStyles.bodyM, color = LocalContentColor.current,
                            rollOnesDigit = !charge || item.unit == "%")
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        val description = prepared.joinToString("; ") { (item, rows) -> item.label + ": " + rows.count { it.value != null } + " " + item.unit }
        val hitRadius = with(density) { 24.dp.toPx() }
        val markers = prepared.flatMapIndexed { index, (_, rows) ->
            rows.mapNotNull { point -> point.value?.takeIf { it.isFinite() }?.let { value ->
                val right = max(left + 1f, size.width - rightPad)
                val bottom = max(top + 1f, size.height - bottomPad)
                val (low, delta) = ranges[index]
                point.timeMs to Pair(left + ((point.timeMs - from) / span * (right - left)).toFloat(),
                    bottom - ((value - low) / delta * (bottom - top)).toFloat())
            } }
        }
        fun pick(position: Offset) {
            selected = batteryChartHitIndex(markers.map { it.second }, position.x, position.y, hitRadius)?.let { markers[it].first }
        }
        Canvas(Modifier.fillMaxWidth().height(230.dp).onSizeChanged { size = it }.semantics { contentDescription = description }
            .pointerInput(markers, hitRadius) { detectTapGestures(onTap = ::pick) }
            .pointerInput(markers, hitRadius) {
                detectDragGesturesAfterLongPress(onDragStart = ::pick,
                    onDrag = { change, _ -> pick(change.position); change.consume() })
            }) {
            val right = max(left + 1f, size.width - rightPad)
            val bottom = max(top + 1f, size.height - bottomPad)
            fun x(time: Double) = left + (time / span * (right - left)).toFloat()
            fun y(value: Double, index: Int): Float {
                val (low, delta) = ranges[index]
                return bottom - ((value - low) / delta * (bottom - top)).toFloat()
            }
            repeat(5) { tick ->
                val rowY = bottom - (bottom - top) * tick / 4
                drawLine(colors.divider, Offset(left, rowY), Offset(right, rowY), 1.dp.toPx())
                val leftText = leftLabels[tick]; val leftSize = measurer.measure(leftText, labelStyle).size
                drawText(measurer, leftText, Offset(left - leftSize.width - 6.dp.toPx(), rowY - leftSize.height / 2f),
                    style = labelStyle.copy(color = palette[0]))
                rightLabels.getOrNull(tick)?.let { text ->
                    val h = measurer.measure(text, labelStyle).size.height
                    drawText(measurer, text, Offset(right + 6.dp.toPx(), rowY - h / 2f), style = labelStyle.copy(color = palette[1]))
                }
            }
            clipRect(left, top, right, bottom) {
                runs.forEachIndexed { index, seriesRuns -> seriesRuns.forEach { run ->
                    val first = run.points.first()
                    val path = Path().apply {
                        moveTo(x(first.x), y(first.y, index))
                        run.cubics.forEach { c -> cubicTo(x(c.control1.x), y(c.control1.y, index), x(c.control2.x), y(c.control2.y, index), x(c.end.x), y(c.end.y, index)) }
                    }
                    if (run.points.size == 1) drawCircle(palette[index % palette.size], 2.dp.toPx(), Offset(x(first.x), y(first.y, index)))
                    else drawPath(path, palette[index % palette.size], style = Stroke(2.dp.toPx()))
                } }
                selected?.let { at ->
                    val px = x((at - from).toDouble())
                    drawLine(colors.labelTertiary, Offset(px, top), Offset(px, bottom), 1.dp.toPx())
                    prepared.forEachIndexed { index, (_, rows) -> rows.firstOrNull { it.timeMs == at }?.value?.let { value ->
                        drawCircle(palette[index % palette.size], 4.dp.toPx(), Offset(px, y(value, index)))
                    } }
                }
            }
            val begin = formatHomeLocalDateTime(from, "MM/dd HH:mm")
            val end = formatHomeLocalDateTime(to, "MM/dd HH:mm")
            drawText(measurer, begin, Offset(left, bottom + 8.dp.toPx()), style = labelStyle)
            val endWidth = measurer.measure(end, labelStyle).size.width
            drawText(measurer, end, Offset(max(left, right - endWidth), bottom + 8.dp.toPx()), style = labelStyle)
        }

    }
}
