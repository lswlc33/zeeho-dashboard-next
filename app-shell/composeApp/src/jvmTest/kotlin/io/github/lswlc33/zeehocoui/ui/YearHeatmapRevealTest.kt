package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class)
class YearHeatmapRevealTest {
    @Test
    fun successfulMonthsRevealIndependentRandomizedCells() {
        val cellMonths = listOf("2026-01", "2026-01", "2026-01", "2026-02", "2026-02")
        val nonzero = listOf(true, true, true, true, true)
        val successful = mutableStateOf(emptyList<String>())
        val today = mutableStateOf("2026-02-28")
        val scene = ImageComposeScene(width = 100, height = 20) {
            val reveal = rememberAndroidRideYearCellReveal(today.value, cellMonths, nonzero, successful.value)
            Canvas(Modifier) {
                reveal.forEachIndexed { index, progress ->
                    drawRect(Color.Red.copy(alpha = progress), topLeft = androidx.compose.ui.geometry.Offset(index * 20f, 0f), size = androidx.compose.ui.geometry.Size(16f, 16f))
                }
            }
        }
        var frame = 0L
        fun alphas(): List<Int> {
            val image = scene.render(nanoTime = frame++ * 16_000_000L)
            val bitmap = Bitmap().apply { allocN32Pixels(100, 20) }
            return try {
                assertTrue(image.readPixels(bitmap))
                (0 until 5).map { bitmap.getColor(it * 20 + 8, 8).ushr(24) and 0xff }
            } finally { bitmap.close(); image.close() }
        }
        try {
            assertEquals(List(5) { 0 }, alphas(), "All year cells start gray/zero")
            successful.value = listOf("2026-01")
            assertEquals(List(5) { 0 }, alphas(), "The first request frame remains the baseline")
            repeat(8) { alphas() }
            val mid = alphas()
            assertTrue(mid.take(3).any { it in 1..254 }, "January cells animate rather than appearing together")
            assertEquals(List(2) { 0 }, mid.drop(3), "February remains gray while its request is pending")
            repeat(30) { alphas() }
            val settledJanuary = alphas()
            assertTrue(settledJanuary.take(3).all { it >= 254 }, "January settles fully: $settledJanuary")
            assertEquals(List(2) { 0 }, alphas().drop(3))
            successful.value = listOf("2026-01", "2026-02")
            assertEquals(List(2) { 0 }, alphas().drop(3), "A later month begins from baseline")
            repeat(30) { alphas() }
            assertTrue(alphas().all { it >= 254 }, "Both months settle fully")
            today.value = "2026-03-01"
            successful.value = emptyList()
            assertEquals(List(5) { 0 }, alphas(), "A new year window resets all cell animation")
            val order = androidRideHeatRevealOrder("2026-01", "2026-02-28", listOf(0, 1, 2, 3, 4))
            assertEquals(5, order.distinct().size)
            assertTrue(order != listOf(0, 1, 2, 3, 4) && order != listOf(4, 3, 2, 1, 0), "Reveal order is shuffled")
            assertEquals(order, androidRideHeatRevealOrder("2026-01", "2026-02-28", listOf(0, 1, 2, 3, 4)), "Order stays stable across recompositions")
        } finally { scene.close() }
    }
}