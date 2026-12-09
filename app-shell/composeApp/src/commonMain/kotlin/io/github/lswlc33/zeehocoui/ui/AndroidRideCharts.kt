package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs

/** One real millisecond axis for both traces and a timestamp-synchronized touch readout. */
@Composable
internal fun AndroidRideDualChart(title: String, first: List<AndroidRidePoint>, second: List<AndroidRidePoint>,
    firstLabel: String, firstUnit: String, secondLabel: String, secondUnit: String, bounds: LongRange? = null) {
    val a = androidRideChartWindowRows(androidRideChartRows(first, if (firstUnit == "A") -Double.MAX_VALUE else 0.0,
        if (firstUnit == "%") 100.0 else Double.MAX_VALUE), bounds, interpolateBoundaries = firstUnit == "%")
    val b = androidRideChartWindowRows(androidRideChartRows(second, if (secondUnit == "A") -Double.MAX_VALUE else 0.0,
        if (secondUnit == "%") 100.0 else Double.MAX_VALUE), bounds, interpolateBoundaries = secondUnit == "%")
    val times = androidRideChartTimes(a, b).filter { bounds == null || it in bounds }
    val from = bounds?.first ?: times.firstOrNull(); val to = bounds?.last ?: times.lastOrNull()
    var selected by remember(a, b, bounds) { mutableStateOf<Long?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    val primary = COUITheme.colorScheme.primary; val secondary = COUITheme.colorScheme.labelSecondary; val grid = COUITheme.colorScheme.divider
    fun select(x: Float) {
        if (from == null || to == null || times.isEmpty()) return
        val target = from + ((x / width).coerceIn(0f, 1f) * (to - from)).toLong()
        selected = times.minByOrNull { abs(it - target) }
    }
    fun readout(rows: List<AndroidRidePoint>, unit: String): String = selected?.let { androidRideNumber(androidRideChartValueAt(rows, it)) + " " + unit }
        ?: rows.mapNotNull { it.value }.let { values -> if (values.isEmpty()) "—" else androidRideNumber(values.min()) + "–" + androidRideNumber(values.max()) + " " + unit }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = COUITheme.textStyles.headlineXS)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(firstLabel + " · " + readout(a, firstUnit), style = COUITheme.textStyles.bodyS, color = primary, modifier = Modifier.weight(1f))
            Text(secondLabel + " · " + readout(b, secondUnit), style = COUITheme.textStyles.bodyS, color = secondary, modifier = Modifier.weight(1f))
        }
        if (from == null || to == null || (a + b).none { it.value != null }) Text(stringResource(Res.string.ride_parity_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        else {
            val description = title + ": " + a.count { it.value != null } + "; " + b.count { it.value != null }
            Canvas(Modifier.fillMaxWidth().height(180.dp).onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                .semantics { contentDescription = description }
                .pointerInput(a, b, bounds) { detectTapGestures { select(it.x) } }
                .pointerInput(a, b, bounds) { detectDragGestures(onDragStart = { select(it.x) }) { change, _ -> select(change.position.x); change.consume() } }) {
                val span = (to - from).coerceAtLeast(1L).toDouble(); val pad = 8.dp.toPx()
                fun line(rows: List<AndroidRidePoint>, color: Color, soc: Boolean) {
                    val valid = rows.filter { it.value != null }; if (valid.isEmpty()) return
                    val minimum = if (soc) 0.0 else minOf(0.0, valid.minOf { it.value!! })
                    val maximum = if (soc) 100.0 else valid.maxOf { it.value!! }.coerceAtLeast(1.0)
                    fun at(p: AndroidRidePoint) = Offset(((p.timeMs - from) / span * size.width).toFloat(),
                        (size.height - pad - (p.value!! - minimum) / (maximum - minimum).coerceAtLeast(1.0) * (size.height - 2 * pad)).toFloat())
                    androidRideChartSegments(rows).forEach { segment ->
                        segment.zipWithNext().forEach { (a, b) -> drawLine(color, at(a), at(b), 2.dp.toPx(), StrokeCap.Round) }
                        segment.forEach { if (it.timeMs in from..to) drawCircle(color, 2.dp.toPx(), at(it)) }
                    }
                    selected?.let { t -> rows.firstOrNull { it.timeMs == t && it.value != null }?.let { drawCircle(color, 4.dp.toPx(), at(it)) } }
                }
                repeat(3) { n -> val y = pad + (size.height - 2 * pad) * n / 2; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
                clipRect { line(a, primary, firstUnit == "%"); line(b, secondary, secondUnit == "%") }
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

@Composable
internal fun AndroidRideDistribution(values: List<Pair<String, Double?>>, unit: String, onPick: ((String) -> Unit)? = null) {
    val primary = COUITheme.colorScheme.primary; val secondary = COUITheme.colorScheme.labelSecondary; val grid = COUITheme.colorScheme.divider
    var width by remember { mutableFloatStateOf(1f) }
    val finite = values.mapNotNull { it.second?.takeIf(Double::isFinite) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (finite.isEmpty()) Text(stringResource(Res.string.ride_parity_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        else {
            Text(androidRideNumber(finite.max()) + " " + unit, style = COUITheme.textStyles.bodyS, color = secondary)
            Canvas(Modifier.fillMaxWidth().height(140.dp).onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                .semantics { contentDescription = values.joinToString("; ") { it.first + ": " + androidRideNumber(it.second) + " " + unit } }
                .pointerInput(values, onPick) { detectTapGestures { offset ->
                    if (onPick != null && values.isNotEmpty()) values.getOrNull((offset.x / width * values.size).toInt().coerceIn(0, values.lastIndex))?.let { onPick(it.first) }
                } }) {
                val max = finite.max().coerceAtLeast(1.0); val step = size.width / values.size.coerceAtLeast(1)
                repeat(3) { index -> val y = size.height * index / 2; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
                values.forEachIndexed { index, (_, value) -> if (value?.isFinite() == true && value >= 0) {
                    val height = (value / max * (size.height - 4.dp.toPx())).toFloat(); val x = (index + 0.5f) * step
                    if (value > 0) drawLine(primary, Offset(x, size.height), Offset(x, size.height - height), (step * 0.6f).coerceAtLeast(1f), StrokeCap.Round)
                    else drawCircle(primary, 1.5.dp.toPx(), Offset(x, size.height - 1.5.dp.toPx()))
                } }
            }
            Row(Modifier.fillMaxWidth()) { values.forEach { (label, _) -> Text(label.takeLast(2), Modifier.weight(1f), style = COUITheme.textStyles.bodyXS, color = secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center) } }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(values.firstOrNull()?.first?.take(4).orEmpty(), style = COUITheme.textStyles.bodyXS, color = secondary)
                Text(values.lastOrNull()?.first?.take(4).orEmpty(), style = COUITheme.textStyles.bodyXS, color = secondary)
            }
        }
    }
}
