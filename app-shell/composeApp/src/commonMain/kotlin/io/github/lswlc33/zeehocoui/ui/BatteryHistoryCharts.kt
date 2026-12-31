package io.github.lswlc33.zeehocoui.battery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.canvasMinMaxDecimate
import io.github.lswlc33.zeehoshared.BatteryHistoryPoint
import io.github.lswlc33.zeehoshared.BatteryOcvPoint
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.feedback_battery_measured_range
import io.github.lswlc33.zeehocoui.resources.feedback_battery_range_value
import io.github.lswlc33.zeehocoui.resources.bsh_soc
import io.github.lswlc33.zeehocoui.resources.bsh_voltage
import io.github.lswlc33.zeehocoui.resources.bsh_ocv_cell
import io.github.lswlc33.zeehocoui.resources.feedback_battery_selected_sample
import io.github.lswlc33.zeehocoui.resources.bsh_ocv_soc_axis
import kotlin.math.max
import kotlin.math.min

/** Tap selects; long-press tracks until release. Scroll/cancellation and blank space clear. */
private fun Modifier.batteryHistoryTouchInput(
    dataKey: Any, positions: List<Offset>, canvasSize: IntSize, radius: Float,
    onSelect: (Int?) -> Unit,
): Modifier = pointerInput(dataKey, positions, canvasSize, radius) {
    val candidates = positions.map { it.x to it.y }
    fun pick(position: Offset) {
        onSelect(batteryHistoryTouchIndex(candidates, position.x, position.y,
            canvasSize.width.toFloat(), canvasSize.height.toFloat(), radius))
    }
    awaitEachGesture {
        // Leave a short swipe available to the surrounding page's scroll/pull-refresh.
        val down = awaitFirstDown()
        var cancelled = false
        var completed = false
        try {
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                waitForUpOrCancellation().also { cancelled = it == null }
            }
            when {
                cancelled -> onSelect(null)
                up != null -> { pick(up.position); up.consume() }
                else -> {
                    val held = currentEvent.changes.firstOrNull { it.id == down.id && it.pressed && !it.isConsumed }
                    if (held == null) onSelect(null) else {
                        pick(held.position)
                        var tracking = true
                        while (tracking) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == held.id }
                            if (change == null || change.isConsumed) {
                                onSelect(null)
                                tracking = false
                            } else {
                                pick(change.position)
                                change.consume()
                                if (!change.pressed) tracking = false
                            }
                        }
                    }
                }
            }
            completed = true
        } finally {
            if (!completed) onSelect(null)
        }
    }
}

@Composable
internal fun BatteryHistoryChart(points: List<BatteryHistoryPoint>, unit: String, fixedSoc: Boolean, formatTime: (Long) -> String,
    title: String, connectSamples: Boolean = true) {
    val colors = COUITheme.colorScheme
    val valid = remember(points) { batteryHistorySamples(points) }
    if (valid.isEmpty()) {
        io.github.suqi8.coui.kmp.basic.BasicComponent(
            title = stringResource(Res.string.feedback_battery_measured_range), summary = title + " · —",
        )
        return
    }
    val timeline = remember(points) { points.filter { it.timeMs > 0L } }
    val lowTime = timeline.minOf { it.timeMs }
    val highTime = timeline.maxOf { it.timeMs }
    val lowX = lowTime.toDouble()
    val highX = highTime.toDouble().let { if (it <= lowX) lowX + 1.0 else it }
    val actualMin = valid.minOf { it.value!! }
    val actualMax = valid.maxOf { it.value!! }
    val lowY = if (fixedSoc) 0.0 else min(0.0, actualMin)
    val highY = if (fixedSoc) 100.0 else if (actualMax == lowY) lowY + max(kotlin.math.abs(lowY) * 0.12, 1.0)
        else actualMax + (actualMax - lowY) * 0.12
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val runs = remember(points, canvasSize.width) {
        val divided = ArrayList<List<CouiCurvePoint>>()
        var segment = ArrayList<CouiCurvePoint>()
        fun flush() { if (segment.isNotEmpty()) divided += segment; segment = ArrayList() }
        points.forEach { point ->
            val value = point.value?.takeIf { it.isFinite() }
            if (point.timeMs <= 0L || value == null) { flush(); return@forEach }
            if (point.gapBefore) flush()
            segment += CouiCurvePoint(point.timeMs.toDouble(), value)
        }
        flush()
        divided.flatMap { couiShapePreservingRuns(canvasMinMaxDecimate(it, canvasSize.width)) }
    }
    var selected by remember(points, unit, fixedSoc, connectSamples) { mutableStateOf<Int?>(null) }
    val readout = remember(points, selected) { batteryHistoryReadout(points, selected) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val inset = with(density) { 6.dp.toPx() }
    val markerPositions = remember(valid, canvasSize, lowX, highX, lowY, highY, inset) {
        val left = inset.coerceAtMost(canvasSize.width / 2f)
        val top = inset.coerceAtMost(canvasSize.height / 2f)
        valid.map { point -> Offset(
            left + ((point.timeMs - lowX) / (highX - lowX)).toFloat() * (canvasSize.width - 2 * left),
            canvasSize.height - top - ((point.value!! - lowY) / (highY - lowY)).toFloat() * (canvasSize.height - 2 * top),
        ) }
    }
    val measuredRange = remember(points) { batteryHistoryRange(points) }
    io.github.suqi8.coui.kmp.basic.BasicComponent(
        title = readout.timeMs?.let(formatTime) ?: stringResource(Res.string.feedback_battery_measured_range),
        summary = title + " · " + if (readout.timeMs != null) batteryNumberText(readout.value) + " " + unit else
            stringResource(Res.string.feedback_battery_range_value, batteryNumberText(measuredRange.minimum), batteryNumberText(measuredRange.maximum), unit),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(batteryNumberText(lowY) + " " + unit, style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
        Text(batteryNumberText(highY) + " " + unit, style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
    }
    val hitRadius = with(density) { BATTERY_HISTORY_TOUCH_RADIUS_DP.dp.toPx() }
    Canvas(Modifier.fillMaxWidth().height(180.dp).onSizeChanged { canvasSize = it }
        .batteryHistoryTouchInput(listOf(points, unit, fixedSoc, connectSamples), markerPositions, canvasSize, hitRadius) { selected = it }) {
        val left = inset.coerceAtMost(size.width / 2f)
        val right = size.width - left
        val top = inset.coerceAtMost(size.height / 2f)
        val bottom = size.height - top
        fun location(point: CouiCurvePoint) = Offset(
            left + ((point.x - lowX) / (highX - lowX)).toFloat() * (right - left),
            bottom - ((point.y - lowY) / (highY - lowY)).toFloat() * (bottom - top),
        )
        for (i in 0..4) {
            val y = top + (bottom - top) * i / 4f
            drawLine(colors.divider, Offset(left, y), Offset(right, y), 1.dp.toPx())
        }
        if (connectSamples) runs.forEach { run ->
            val first = location(run.points.first())
            val path = Path().apply { moveTo(first.x, first.y) }
            run.cubics.forEach { cubic ->
                val c1 = location(cubic.control1); val c2 = location(cubic.control2); val end = location(cubic.end)
                path.cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
            }
            if (run.points.size == 1) drawCircle(colors.primary, 2.dp.toPx(), first)
            else drawPath(path, colors.primary, style = Stroke(width = 2.dp.toPx()))
        }
        if (!connectSamples) markerPositions.forEach { position -> drawCircle(colors.primary, 3.dp.toPx(), position) }
        val marker = selected?.let { markerPositions.getOrNull(it) }
        if (marker != null) {
            drawLine(colors.labelTertiary, Offset(marker.x, top), Offset(marker.x, bottom), 1.dp.toPx())
            drawCircle(colors.primary, 5.dp.toPx(), marker)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatTime(lowTime), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
        Text(formatTime(highTime), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
    }

}

@Composable
internal fun BatteryOcvChart(curve: List<BatteryOcvPoint>, series: Int) {
    val colors = COUITheme.colorScheme
    val probes = remember(curve) { batteryOcvSamples(curve) }
    if (probes.isEmpty()) return
    var size by remember { mutableStateOf(IntSize.Zero) }
    val runs = remember(curve, size.width) {
        val source = couiShapePreservingRuns(curve.map {
            if (it.soc.isFinite() && it.soc in 0.0..100.0 && it.voltage.isFinite() && it.voltage > 0.0) CouiCurvePoint(it.soc, it.voltage)
            else CouiCurvePoint(Double.NaN, Double.NaN)
        })
        source.flatMap { couiShapePreservingRuns(canvasMinMaxDecimate(it.points, size.width)) }
    }
    val minimumV = probes.minOf { it.voltage }
    val maximumV = probes.maxOf { it.voltage }
    val lowV = if (minimumV == maximumV) minimumV - 0.1 else minimumV
    val highV = if (minimumV == maximumV) maximumV + 0.1 else maximumV
    var selected by remember(curve, series) { mutableStateOf<Int?>(null) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val markerInset = with(density) { 6.dp.toPx() }
    fun locate(point: BatteryOcvPoint, width: Float, height: Float): Offset {
        val xInset = markerInset.coerceAtMost(width / 2f)
        val yInset = markerInset.coerceAtMost(height / 2f)
        return Offset(xInset + ((point.voltage-lowV)/(highV-lowV)).toFloat()*(width - 2f * xInset),
            yInset + (1.0-point.soc/100.0).toFloat()*(height - 2f * yInset))
    }
    val probePositions = remember(probes,size,markerInset,lowV,highV) { probes.map { locate(it,size.width.toFloat(),size.height.toFloat()) } }
    val point = batteryOcvReadout(curve, selected)
    io.github.suqi8.coui.kmp.basic.BasicComponent(
        title = if (point == null) stringResource(Res.string.feedback_battery_measured_range) else
            stringResource(Res.string.feedback_battery_selected_sample),
        summary = if (point == null) listOf(
            stringResource(Res.string.bsh_soc) + " " + stringResource(Res.string.feedback_battery_range_value,
                batteryNumberText(probes.minOf { it.soc }, 2), batteryNumberText(probes.maxOf { it.soc }, 2), "%"),
            stringResource(Res.string.bsh_voltage) + " " + stringResource(Res.string.feedback_battery_range_value,
                batteryNumberText(minimumV, 3), batteryNumberText(maximumV, 3), "V"),
        ).joinToString(" · ") else stringResource(Res.string.bsh_soc) + " " + batteryNumberText(point.soc, 2) + "% · " +
            stringResource(Res.string.bsh_voltage) + " " + batteryNumberText(point.voltage, 3) + " V" +
            if (series > 0) stringResource(Res.string.bsh_ocv_cell, batteryNumberText(point.voltage / series, 3)) else "",
    )
    val hitRadius = with(density) { BATTERY_HISTORY_TOUCH_RADIUS_DP.dp.toPx() }
    Canvas(Modifier.fillMaxWidth().height(180.dp).onSizeChanged { size = it }
        .batteryHistoryTouchInput(curve to series, probePositions, size, hitRadius) { selected = it }) {
        val left = markerInset.coerceAtMost(size.width / 2f); val right = size.width - left
        val top = markerInset.coerceAtMost(size.height / 2f); val bottom = size.height - top
        for(i in 0..4) { val y=top+(bottom-top)*i/4f; drawLine(colors.divider,Offset(left,y),Offset(right,y),1.dp.toPx()) }
        runs.forEach { run ->
            if (run.points.size >= 2) {
                val path=Path()
                val first=run.points.first()
                path.moveTo(left + ((first.y-lowV)/(highV-lowV)).toFloat()*(right-left), top+(1-first.x/100).toFloat()*(bottom-top))
                run.cubics.forEach { cubic ->
                    fun x(p:CouiCurvePoint)=left+((p.y-lowV)/(highV-lowV)).toFloat()*(right-left)
                    fun y(p:CouiCurvePoint)=top+(1-p.x/100).toFloat()*(bottom-top)
                    path.cubicTo(x(cubic.control1),y(cubic.control1),x(cubic.control2),y(cubic.control2),x(cubic.end),y(cubic.end))
                }
                drawPath(path,colors.primary,style=Stroke(width=2.dp.toPx()))
            }
        }
        val probe=selected?.let { probePositions.getOrNull(it) }
        if(probe!=null) drawLine(colors.labelTertiary,Offset(probe.x,top),Offset(probe.x,bottom),1.dp.toPx())
        probes.forEachIndexed { i,p ->
            val pos=probePositions.getOrNull(i) ?: return@forEachIndexed
            drawCircle(colors.primary,3.dp.toPx(),pos)
        }
        if(probe!=null) drawCircle(colors.primary,5.dp.toPx(),probe)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(batteryNumberText(lowV,3)+" V",style=COUITheme.textStyles.bodyS)
        Text(batteryNumberText(highV,3)+" V",style=COUITheme.textStyles.bodyS)
    }
    Text(stringResource(Res.string.bsh_ocv_soc_axis), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
}
