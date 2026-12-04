package io.github.lswlc33.zeehocoui.battery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import io.github.lswlc33.zeehoshared.BatteryHistoryPoint
import io.github.lswlc33.zeehoshared.BatteryOcvPoint
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.bsh_ocv_cell
import io.github.lswlc33.zeehocoui.resources.bsh_ocv_probe
import io.github.lswlc33.zeehocoui.resources.bsh_ocv_soc_axis
import io.github.lswlc33.zeehocoui.resources.bsh_chart_average
import io.github.lswlc33.zeehocoui.resources.bsh_observation_average
import kotlin.math.max
import kotlin.math.min

@Composable
internal fun BatteryHistoryChart(points: List<BatteryHistoryPoint>, unit: String, fixedSoc: Boolean, formatTime: (Long) -> String,
    title: String, connectSamples: Boolean = true) {
    val colors = COUITheme.colorScheme
    val valid = remember(points) { points.filter { it.value?.isFinite() == true } }
    if (valid.isEmpty()) return
    val lowX = points.first().timeMs.toDouble()
    val highX = points.last().timeMs.toDouble().let { if (it == lowX) it + 1.0 else it }
    val actualMin = valid.minOf { it.value!! }
    val actualMax = valid.maxOf { it.value!! }
    val lowY = if (fixedSoc) 0.0 else min(0.0, actualMin)
    val highY = if (fixedSoc) 100.0 else if (actualMax == lowY) lowY + max(kotlin.math.abs(lowY) * 0.12, 1.0)
        else actualMax + (actualMax - lowY) * 0.12
    val runs = remember(points) {
        val divided = ArrayList<List<CouiCurvePoint>>()
        var segment = ArrayList<CouiCurvePoint>()
        fun flush() { if (segment.isNotEmpty()) divided += segment; segment = ArrayList() }
        points.forEach { point ->
            val value = point.value?.takeIf { it.isFinite() }
            if (value == null) { flush(); return@forEach }
            if (point.gapBefore) flush()
            segment += CouiCurvePoint(point.timeMs.toDouble(), value)
        }
        flush()
        divided.flatMap(::couiShapePreservingRuns)
    }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var selected by remember(points) { mutableStateOf<Int?>(null) }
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
    io.github.suqi8.coui.kmp.basic.BasicComponent(title = title, summary = unit)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(batteryNumberText(lowY) + " " + unit, style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
        Text(batteryNumberText(highY) + " " + unit, style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
    }
    Canvas(Modifier.fillMaxWidth().height(180.dp).onSizeChanged { canvasSize = it }.pointerInput(markerPositions) {
        fun pick(position: Offset) {
            selected = markerPositions.indices.minByOrNull { kotlin.math.abs(markerPositions[it].x - position.x) }
        }
        detectDragGesturesAfterLongPress(onDragStart = ::pick,
            onDrag = { change, _ -> pick(change.position) },
            onDragEnd = { selected = null }, onDragCancel = { selected = null })
    }) {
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
        Text(formatTime(points.first().timeMs), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
        Text(formatTime(points.last().timeMs), style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
    }
    io.github.suqi8.coui.kmp.basic.BasicComponent(
        title = readout.timeMs?.let(formatTime) ?: stringResource(
            if (connectSamples) Res.string.bsh_chart_average else Res.string.bsh_observation_average),
        summary = title + " " + batteryNumberText(readout.value) + " " + unit,
    )
}

@Composable
internal fun BatteryOcvChart(curve: List<BatteryOcvPoint>, series: Int) {
    val colors = COUITheme.colorScheme
    val runs = remember(curve) { couiShapePreservingRuns(curve.map { CouiCurvePoint(it.soc, it.voltage) }) }
    val integerPoints = remember(runs) { buildList {
        runs.forEach { run -> run.points.zipWithNext().forEach { (a,b) ->
            val low = kotlin.math.ceil(min(a.x,b.x)).toInt()
            val high = kotlin.math.floor(max(a.x,b.x)).toInt()
            for (soc in low..high) if (soc.toDouble() > min(a.x,b.x) && soc.toDouble() < max(a.x,b.x))
                run.valueAt(soc.toDouble())?.takeIf { it.isFinite() }?.let { add(BatteryOcvPoint(soc.toDouble(),it)) }
        } }
    } }
    val probes = remember(curve, integerPoints) { curve + integerPoints }
    val minimumV = curve.minOf { it.voltage }
    val maximumV = curve.maxOf { it.voltage }
    val lowV = if (minimumV == maximumV) minimumV - 0.1 else minimumV
    val highV = if (minimumV == maximumV) maximumV + 0.1 else maximumV
    var size by remember { mutableStateOf(IntSize.Zero) }
    var selected by remember(curve) { mutableStateOf<Int?>(null) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val markerInset = with(density) { 6.dp.toPx() }
    fun locate(point: BatteryOcvPoint, width: Float, height: Float): Offset {
        val xInset = markerInset.coerceAtMost(width / 2f)
        val yInset = markerInset.coerceAtMost(height / 2f)
        return Offset(xInset + ((point.voltage-lowV)/(highV-lowV)).toFloat()*(width - 2f * xInset),
            yInset + (1.0-point.soc/100.0).toFloat()*(height - 2f * yInset))
    }
    val probePositions = remember(probes,size,markerInset) { probes.map { locate(it,size.width.toFloat(),size.height.toFloat()) } }
    Canvas(Modifier.fillMaxWidth().height(180.dp).onSizeChanged { size = it }.pointerInput(probePositions) {
        detectDragGesturesAfterLongPress(onDragStart = { p -> selected = probePositions.indices.minByOrNull { (probePositions[it]-p).getDistanceSquared() } },
            onDrag = { change,_ -> selected = probePositions.indices.minByOrNull { (probePositions[it]-change.position).getDistanceSquared() } },
            onDragEnd = { selected = null }, onDragCancel = { selected = null })
    }) {
        val inset = 6.dp.toPx()
        val left = inset; val right = size.width-inset; val top = inset; val bottom=size.height-inset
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
            drawCircle(colors.primary,if(i<curve.size) 3.dp.toPx() else 1.2.dp.toPx(),pos)
        }
        if(probe!=null) drawCircle(colors.primary,5.dp.toPx(),probe)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(batteryNumberText(lowV,1)+" V",style=COUITheme.textStyles.bodyS)
        Text(batteryNumberText(highV,1)+" V",style=COUITheme.textStyles.bodyS)
    }
    val point=selected?.let { probes.getOrNull(it) }
    val caption=if(point==null) stringResource(Res.string.bsh_ocv_soc_axis) else
        stringResource(Res.string.bsh_ocv_probe,batteryNumberText(point.soc,0),batteryNumberText(point.voltage,1))+
            if(series>0) stringResource(Res.string.bsh_ocv_cell,batteryNumberText(point.voltage/series,3)) else ""
    Text(caption,style=COUITheme.textStyles.bodyS,color=if(point==null) colors.labelSecondary else colors.primary)
}
