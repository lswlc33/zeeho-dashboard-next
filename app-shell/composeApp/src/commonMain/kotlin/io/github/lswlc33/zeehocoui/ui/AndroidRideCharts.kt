package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

/** Android's paired speed/SOC and charge curves share the real sample-time axis. */
@Composable
internal fun AndroidRideDualChart(
    title: String,
    first: List<AndroidRidePoint>,
    second: List<AndroidRidePoint>,
    firstLabel: String,
    firstUnit: String,
    secondLabel: String,
    secondUnit: String,
) {
    val left = first.filter { it.value?.isFinite() == true }
    val right = second.filter { it.value?.isFinite() == true }
    val primary = COUITheme.colorScheme.primary
    val secondary = COUITheme.colorScheme.labelSecondary
    val grid = COUITheme.colorScheme.divider
    val all = (first + second).sortedBy { it.timeMs }
    val description = title + ": " + firstLabel + " " + left.size + "; " + secondLabel + " " + right.size
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = COUITheme.textStyles.headlineXS)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(firstLabel + " · " + androidRideRange(left, firstUnit), style = COUITheme.textStyles.bodyS, color = primary, modifier = Modifier.weight(1f))
            Text(secondLabel + " · " + androidRideRange(right, secondUnit), style = COUITheme.textStyles.bodyS, color = secondary, modifier = Modifier.weight(1f))
        }
        if (left.isEmpty() && right.isEmpty()) Text(stringResource(Res.string.ride_parity_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        else {
            Canvas(Modifier.fillMaxWidth().height(180.dp).semantics { contentDescription = description }) {
                val start = all.first().timeMs
                val span = (all.last().timeMs - start).coerceAtLeast(1L).toDouble()
                val pad = 8.dp.toPx()
                fun line(points: List<AndroidRidePoint>, color: Color, fixedSoc: Boolean) {
                    val valid = points.filter { it.value?.isFinite() == true }
                    if (valid.isEmpty()) return
                    val min = if (fixedSoc) 0.0 else valid.minOf { it.value!! }
                    val max = if (fixedSoc) 100.0 else valid.maxOf { it.value!! }
                    val range = (max - min).takeIf { it > 0 } ?: 1.0
                    fun at(p: AndroidRidePoint) = Offset(((p.timeMs - start) / span * size.width).toFloat(),
                        (size.height - pad - (p.value!! - min) / range * (size.height - 2 * pad)).toFloat())
                    points.zipWithNext().forEach { (a, b) ->
                        if (a.value?.isFinite() == true && b.value?.isFinite() == true && b.timeMs - a.timeMs in 1..900_000L)
                            drawLine(color, at(a), at(b), 2.dp.toPx(), StrokeCap.Round)
                    }
                    valid.forEach { drawCircle(color, 2.dp.toPx(), at(it)) }
                }
                repeat(3) { n -> val y = pad + (size.height - 2 * pad) * n / 2; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
                line(first, primary, firstUnit == "%")
                line(second, secondary, secondUnit == "%")
            }
            Text(androidRideTime(all.first().timeMs) + " – " + androidRideTime(all.last().timeMs), style = COUITheme.textStyles.bodyXS, color = secondary)
        }
    }
}

private fun androidRideRange(points: List<AndroidRidePoint>, unit: String): String =
    if (points.isEmpty()) "—" else androidRideNumber(points.minOf { it.value!! }) + "–" + androidRideNumber(points.maxOf { it.value!! }) + " " + unit

/** Null observations stay absent, including in the accessibility summary. */
@Composable
internal fun AndroidRideDistribution(values: List<Pair<String, Double?>>, unit: String) {
    val color = COUITheme.colorScheme.primary
    val outline = COUITheme.colorScheme.divider
    val secondary = COUITheme.colorScheme.labelSecondary
    val finite = values.mapNotNull { it.second?.takeIf(Double::isFinite) }
    val description = values.joinToString("; ") { it.first + ": " + androidRideNumber(it.second) + " " + unit }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (finite.isEmpty()) Text(stringResource(Res.string.ride_parity_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        else {
            Text(androidRideNumber(finite.max()) + " " + unit, style = COUITheme.textStyles.bodyS, color = secondary)
            Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = description }) {
                val maximum = finite.max().coerceAtLeast(1.0)
                val step = size.width / values.size.coerceAtLeast(1)
                drawLine(outline, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                values.forEachIndexed { index, (_, value) ->
                    if (value?.isFinite() == true && value >= 0) {
                        val height = (value / maximum * (size.height - 4.dp.toPx())).toFloat()
                        val x = (index + 0.5f) * step
                        if (value > 0) drawLine(color, Offset(x, size.height), Offset(x, size.height - height), (step * 0.6f).coerceAtLeast(1f), StrokeCap.Round)
                        else drawCircle(color, 1.5.dp.toPx(), Offset(x, size.height - 1.5.dp.toPx()))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(values.firstOrNull()?.first.orEmpty(), style = COUITheme.textStyles.bodyXS, color = secondary)
                Text(values.lastOrNull()?.first.orEmpty(), style = COUITheme.textStyles.bodyXS, color = secondary)
            }
        }
    }
}
