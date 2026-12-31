package io.github.lswlc33.zeehowebnext

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CouiChargeCurveDisplayTest {
    @Test
    fun gapsAtNineAndTenMinutesStayInOneSolidSegment() {
        assertEquals(1, segments(1, 10).size)
        assertEquals(1, segments(1, 11).size)
    }

    @Test
    fun stableLongGapBridgesWithoutCreatingPoints() {
        val rows = listOf(
            point(1, 1.0), point(2, 2.0), point(3, 3.0),
            point(16, 16.0), point(17, 17.0), point(18, 18.0),
        )
        val result = chargeChartSegments(rows)
        assertEquals(1, result.size)
        assertEquals(rows.map { it.timeMs }, result.single().map { it.timeMs })
    }

    @Test
    fun changedSlopeLeavesDashedGap() {
        val rows = listOf(
            point(1, 1.0), point(2, 2.0), point(3, 3.0),
            point(16, 16.0), point(17, 18.0), point(18, 20.0),
        )
        val result = chargeChartSegments(rows)
        assertEquals(2, result.size)
        assertEquals(listOf(1L, 2L, 3L), result[0].map { it.timeMs / 60_000L })
        assertEquals(listOf(16L, 17L, 18L), result[1].map { it.timeMs / 60_000L })
    }

    @Test
    fun shortSampleGapIsSoftButUnknownStateIsHard() {
        val soft = listOf(point(1, 1.0), point(6, 6.0, gapBefore = true, hardGapBefore = false), point(7, 7.0))
        val hard = listOf(point(1, 1.0), point(6, 6.0, gapBefore = true, hardGapBefore = true), point(7, 7.0))
        assertEquals(1, chargeChartSegments(soft).size)
        assertEquals(2, chargeChartSegments(hard).size)
    }

    @Test
    fun invalidSampleHardStopsBothSides() {
        val rows = listOf(
            point(1, 1.0),
            point(2, 2.0),
            point(3, 3.0),
            point(4, null),
            point(5, 5.0),
            point(6, 6.0),
            point(7, 7.0),
        )
        val result = chargeChartSegments(rows)
        assertEquals(2, result.size)
        assertEquals(listOf(1L, 2L, 3L), result[0].map { it.timeMs / 60_000L })
        assertEquals(listOf(5L, 6L, 7L), result[1].map { it.timeMs / 60_000L })
    }

    @Test
    fun oneSideWithFewerThanThreeSamplesDoesNotBridge() {
        val rows = listOf(
            point(1, 1.0), point(2, 2.0),
            point(16, 16.0), point(17, 17.0), point(18, 18.0),
        )
        assertEquals(2, chargeChartSegments(rows).size)
    }

    @Test
    fun rejectedBridgeStillRetainsEveryFiniteEndpoint() {
        val rows = listOf(
            point(1, 1.0), point(2, 2.0), point(3, 3.0),
            point(16, 16.0), point(17, 18.0), point(18, 20.0),
        )
        val result = chargeChartSegments(rows).flatten()
        assertEquals(rows.map { it.timeMs }.toSet(), result.map { it.timeMs }.toSet())
        assertTrue(result.all { it.value?.isFinite() == true })
        assertFalse(result.any { it.timeMs == 10L * 60_000L })
    }

    private fun segments(firstMinute: Long, secondMinute: Long) =
        chargeChartSegments(listOf(point(firstMinute, 1.0), point(secondMinute, 2.0)))

    private fun point(
        minute: Long,
        value: Double?,
        gapBefore: Boolean = false,
        hardGapBefore: Boolean = true,
    ) = CouiHistoryPoint(
        timeMs = minute * 60_000L,
        value = value,
        gapBefore = gapBefore,
        hardGapBefore = hardGapBefore,
    )
}
