package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RideChartInteractionTest {
    private val base = 1_700_000_000_000L

    @Test
    fun dualChartSelectsByHorizontalPositionAnywhereInsideThePlot() {
        val rows = androidRideChartRows(
            listOf(AndroidRidePoint(base, 0.0), AndroidRidePoint(base + 60_000L, 100.0)),
            minimum = 0.0,
            maximum = 100.0,
        )
        val track = AndroidRideChartSelectionTrack(rows, minimum = 0.0, maximum = 100.0)
        assertEquals(base + 30_000L, androidRideChartSelectionTimeAt(
            0.5, 0.5, base, base + 60_000L, listOf(track), 0.05, 0.0,
        ))
        assertEquals(base + 30_000L, androidRideChartSelectionTimeAt(
            0.5, 0.1, base, base + 60_000L, listOf(track), 0.05, 0.0, wholePlot = true,
        ))
    }

    @Test
    fun fittedReadoutHitTestUsesExistingGapAndInterpolationPolicy() {
        val rows = androidRideChartRows(
            listOf(
                AndroidRidePoint(base, 0.0),
                AndroidRidePoint(base + 60_000L, 100.0),
                AndroidRidePoint(base + 120_000L, 80.0),
                AndroidRidePoint(base + 180_000L, 250.0),
            ),
            minimum = 0.0,
            maximum = 250.0,
        )
        val time = base + 30_000L
        val value = androidRideChartProbeAt(rows, time)!!.value
        val selected = androidRideChartSelectionTimeAt(
            1.0 / 6.0, 1.0 - value / 250.0, base, base + 180_000L,
            listOf(AndroidRideChartSelectionTrack(rows, 0.0, 250.0)), 0.01, 0.0,
        )
        assertEquals(time, selected)

        val gap = androidRideChartRows(
            listOf(AndroidRidePoint(base, 10.0), AndroidRidePoint(base + 60_000L, 20.0, gapBefore = true)),
            minimum = 0.0,
        )
        assertNull(androidRideChartProbeAt(gap, base + 30_000L))
        assertEquals(base + 30_000L, androidRideChartSelectionTimeAt(
            0.5, 0.5, base, base + 60_000L,
            listOf(AndroidRideChartSelectionTrack(gap, 0.0, 20.0)), 0.2, 0.0, wholePlot = true,
        ))
    }

    @Test
    fun straightLineReadoutDoesNotInterpolateAcrossMissingOrLongGaps() {
        val missing = androidRideChartRows(
            listOf(AndroidRidePoint(base, 10.0), AndroidRidePoint(base + 30_000L, null), AndroidRidePoint(base + 60_000L, 30.0)),
            minimum = -Double.MAX_VALUE,
        )
        assertNull(androidRideChartLinearProbeAt(missing, base + 15_000L, 900_000L))
        val long = androidRideChartRows(
            listOf(AndroidRidePoint(base, 10.0), AndroidRidePoint(base + 900_001L, 30.0)),
            minimum = -Double.MAX_VALUE,
        )
        assertNull(androidRideChartLinearProbeAt(long, base + 450_000L, 900_000L))
        assertEquals(10.0, androidRideChartLinearProbeAt(long, base, 900_000L)?.value)
    }

    @Test
    fun monthlyBarsSelectOnlyActualRectsAndBlankTapRestoresRange() {
        val bars = listOf("2030-01" to 12.0, "2030-02" to 6.0, "2030-03" to null)
        assertEquals(0, androidRideMonthBarHitIndexAt(1.0 / 6.0, 0.2, bars, 12.0))
        assertEquals(1, androidRideMonthBarHitIndexAt(0.5, 0.7, bars, 12.0))
        assertNull(androidRideMonthBarHitIndexAt(0.5, 0.2, bars, 12.0))
        assertNull(androidRideMonthBarHitIndexAt(0.01, 0.99, bars, 12.0))
        assertNull(androidRideMonthBarHitIndexAt(5.0 / 6.0, 0.99, bars, 12.0))
        assertNull(androidRideMonthBarHitIndexAt(0.5, Double.NaN, bars, 12.0))
        assertNull(androidRideMonthBarHitIndexAt(0.5, 0.99, emptyList(), 0.0))
        assertEquals(AndroidRideHeatState.Missing, androidRideHeatState("2030-03-01", "2030-03-01", null))
        assertEquals(AndroidRideHeatState.Future, androidRideHeatState("2030-03-02", "2030-03-01", null))
    }
}
