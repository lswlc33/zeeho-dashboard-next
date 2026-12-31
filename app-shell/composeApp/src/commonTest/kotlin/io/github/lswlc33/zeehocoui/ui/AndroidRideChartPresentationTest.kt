package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pure synthetic display inputs; no account, VIN, location, or captured response. */
class AndroidRideChartPresentationTest {
    @Test fun legendBoundariesMatchNativeDistanceBands() {
        val today = "2030-03-01"
        val cases = listOf(
            0.0 to AndroidRideHeatState.Zero,
            0.001 to AndroidRideHeatState.UpTo25,
            25.0 to AndroidRideHeatState.UpTo25,
            25.001 to AndroidRideHeatState.UpTo50,
            50.0 to AndroidRideHeatState.UpTo50,
            50.001 to AndroidRideHeatState.UpTo100,
            100.0 to AndroidRideHeatState.UpTo100,
            100.001 to AndroidRideHeatState.Over100,
        )
        cases.forEach { (km, expected) -> assertEquals(expected, androidRideHeatState(today, today, km)) }
    }

    @Test fun unknownAndInvalidReadingsNeverUseMeasuredZeroColour() {
        listOf(null, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { km ->
            assertEquals(AndroidRideHeatState.Missing, androidRideHeatState("2030-02-28", "2030-03-01", km))
        }
        assertEquals(AndroidRideHeatState.Zero, androidRideHeatState("2030-02-28", "2030-03-01", 0.0))
    }

    @Test fun futureCalendarDayWinsOverAnyCachedMeasurement() {
        listOf(null, 0.0, 42.0).forEach { km ->
            assertEquals(AndroidRideHeatState.Future, androidRideHeatState("2030-03-02", "2030-03-01", km))
        }
        assertEquals(AndroidRideHeatState.Missing, androidRideHeatState("2030-03-01", "2030-03-01", null))
        assertEquals(AndroidRideHeatState.Future, androidRideHeatState("2031-01-01", "2030-12-31", 0.0))
    }

    @Test fun monthlyAxisKeepsRealCrossYearKeysAndUnknownSlots() {
        val bars = androidRideMonthBars(listOf(
            "2030-02" to 12.5, "2029-12" to 0.0, "2030-01" to null,
            "2030-03" to -1.0, "2030-04" to Double.NaN, "2030-05" to Double.POSITIVE_INFINITY,
        ))
        assertEquals(listOf("2029-12", "2030-01", "2030-02", "2030-03", "2030-04", "2030-05"), bars.map { it.first })
        assertEquals(listOf(0.0, null, 12.5, null, null, null), bars.map { it.second })
    }

    @Test fun monthAxisRejectsMalformedKeysWithoutInventingCalendarSlots() {
        val values = listOf("", "2030-00", "2030-13", "2030-1", "2030.01", "2030-01-01", "unknown")
            .map { it to 1.0 }
        assertTrue(androidRideMonthBars(values).isEmpty())
        assertEquals(listOf("2030-02" to 2.0), androidRideMonthBars(listOf("2030-02" to 2.0, "2030-02" to 9.0)))
    }

    @Test fun monthAxisCoversEveryMonthOfTheRollingLocalDateWindow() {
        val end = "2030-03-15"
        val months = androidRideYearMonths(end)
        val bars = androidRideMonthBars(months.map { it to null })
        assertEquals(13, bars.size)
        assertEquals("2029-03", bars.first().first)
        assertEquals("2030-03", bars.last().first)
        assertEquals(months, bars.map { it.first })
        assertFalse(bars.any { it.second != null })
    }

    @Test fun numericalAxisUsesNativeNiceUpperBounds() {
        assertEquals(1.0, androidRideMonthBarTop(0.0))
        assertEquals(1.0, androidRideMonthBarTop(Double.NaN))
        assertEquals(1.0, androidRideMonthBarTop(Double.POSITIVE_INFINITY))
        assertEquals(0.06, androidRideMonthBarTop(0.051), 0.000001)
        assertEquals(60.0, androidRideMonthBarTop(51.0))
        assertEquals(150.0, androidRideMonthBarTop(101.0))
        assertEquals(2000.0, androidRideMonthBarTop(1501.0))
        listOf(Double.MIN_VALUE, 0.0001, 9.0, 999.0, Double.MAX_VALUE).forEach { peak ->
            val top = androidRideMonthBarTop(peak)
            assertTrue(top.isFinite() && top >= peak)
        }
    }
}
