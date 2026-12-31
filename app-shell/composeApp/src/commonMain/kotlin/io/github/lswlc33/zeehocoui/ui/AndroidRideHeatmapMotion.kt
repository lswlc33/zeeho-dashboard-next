package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember

private data class AndroidRideMonthReveal(
    val month: String,
    val cells: List<Int>,
    val order: List<Int>,
    val duration: Int,
    val progress: Animatable<Float, AnimationVector1D>,
)

@Composable
internal fun rememberAndroidRideYearCellReveal(
    today: String,
    cellMonths: List<String>,
    nonzero: List<Boolean>,
    successfulMonths: List<String>,
): List<Float> {
    val months = successfulMonths.map { month ->
        val cells = cellMonths.indices.filter { cellMonths[it] == month && nonzero[it] }
        val progress = remember(today, month) { Animatable(0f) }
        val order = androidRideHeatRevealOrder(month, today, cells)
        val duration = order.lastIndex.coerceAtLeast(0) * 18 + 220
        LaunchedEffect(cells) { progress.animateTo(1f, tween(duration, easing = LinearEasing)) }
        AndroidRideMonthReveal(month, cells, order, duration, progress)
    }
    return cellMonths.indices.map { index ->
        val reveal = months.firstOrNull { it.month == cellMonths[index] && index in it.cells } ?: return@map 0f
        val rank = reveal.order.indexOf(index)
        ((reveal.progress.value * reveal.duration - rank * 18f) / 220f).coerceIn(0f, 1f)
    }
}

internal fun androidRideHeatRevealOrder(month: String, today: String, cells: List<Int>): List<Int> =
    cells.shuffled(kotlin.random.Random(month.hashCode() * 31 + today.hashCode()))
