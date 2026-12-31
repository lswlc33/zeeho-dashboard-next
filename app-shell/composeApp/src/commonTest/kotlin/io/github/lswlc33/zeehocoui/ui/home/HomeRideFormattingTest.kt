package io.github.lswlc33.zeehocoui.ui.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Synthetic calendar dates and readings only; no account, vehicle or captured response data. */
class HomeRideFormattingTest {
    @Test fun durationUsesDecimalHoursWithAtMostTwoDigits() {
        for ((minutes, hours) in listOf(0.0 to "0", 30.0 to "0.5", 60.0 to "1", 61.0 to "1.02",
            120.0 to "2", 126.0 to "2.1", 129.0 to "2.15", 0.06 to "0")) {
            assertEquals(hours, homeRideDurationHours(minutes))
        }
        for (invalid in listOf(null, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE)) {
            assertEquals("—", homeRideDurationHours(invalid))
        }
    }

    @Test fun zeroMileageKeepsSmallVisibleBarAndPositiveValuesStayProportional() {
        assertEquals(0.08f, homeRideBarHeightFraction(0.0, 100.0))
        assertEquals(0.08f, homeRideBarHeightFraction(null, 100.0))
        assertEquals(0.08f, homeRideBarHeightFraction(1.0, 100.0))
        assertEquals(0.5f, homeRideBarHeightFraction(50.0, 100.0))
        assertEquals(1.0f, homeRideBarHeightFraction(100.0, 100.0))
        assertEquals(1.0f, homeRideBarHeightFraction(0.5, 0.5))
        assertEquals(0.5f, homeRideBarHeightFraction(0.25, 0.5))
        for (invalid in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(0.08f, homeRideBarHeightFraction(invalid, 10.0))
            assertEquals(0.08f, homeRideBarHeightFraction(5.0, invalid))
        }
    }

    @Test fun unorderedCrossMonthDatesKeepSevenConsecutiveSlots() {
        val samples = listOf(
            HomeRideDay("2032.3.3", 20.0), HomeRideDay("2032.02.29", 10.0),
            HomeRideDay("2032-3-1", 5.0), HomeRideDay("2032.2.26", 0.0),
            HomeRideDay("2032-02-29", 8.0), HomeRideDay("2032-02-29", Double.NaN),
            HomeRideDay("2032-03-02", -1.0), HomeRideDay("2032-02-30", 1000.0),
            HomeRideDay("2032-03-04", 1000.0), HomeRideDay("2032-02-25", 1000.0),
        )
        val days = homeRideDays(samples, "2032-03-03")
        assertEquals(listOf("2032-02-26", "2032-02-27", "2032-02-28", "2032-02-29", "2032-03-01", "2032-03-02", "2032-03-03"), days.map { it.label })
        assertEquals(listOf(0.0, null, null, 10.0, 5.0, null, 20.0), days.map { it.mileageKm })
        assertEquals(days, homeRideDays(samples.reversed(), "2032-03-03"), "Duplicate daily totals are deduplicated, never summed or order dependent")
        assertEquals(0.0, days.first().mileageKm, "Measured zero remains distinct from no data")
        assertEquals(null, days[1].mileageKm)
        assertEquals(listOf("2032-02", "2032-03"), homeRideRequiredMonths("2032-03-03"))
    }

    @Test fun allZeroAndMissingDaysRetainBaselinesWithoutInventingAnIncrease() {
        val missing = homeRideDays(emptyList(), "2033-10-09")
        assertEquals(7, missing.size)
        assertTrue(missing.all { it.mileageKm == null })
        val zero = homeRideDays(missing.map { it.copy(mileageKm = 0.0) }, "2033-10-09")
        assertTrue(zero.all { it.mileageKm == 0.0 })
        assertEquals(HomeRideTrend(null, null, null), homeRideTrend(missing, 0.0))
        assertEquals(HomeRideTrend(0.0, 0.0, null), homeRideTrend(zero, 0.0))
        val week = zero.mapIndexed { i, day -> day.copy(mileageKm = i.toDouble()) }
        assertEquals(HomeRideTrend(21.0, 1.0, 6.0), homeRideTrend(week, 6.0))
        assertEquals(HomeRideTrend(21.0, null, 6.0), homeRideTrend(week, 7.0))
        assertEquals(HomeRideTrend(null, 1.0, 6.0), homeRideTrend(listOf(missing.first()) + week.drop(1), 6.0))
        assertEquals(HomeRideTrend(21.0, -1.0, 6.0), homeRideTrend(week.reversed(), 0.0))
        assertEquals(List(7) { 0.08f }, zero.map { homeRideBarHeightFraction(it.mileageKm, 0.0) })
        assertEquals(List(7) { 0.08f }, missing.map { homeRideBarHeightFraction(it.mileageKm, 0.0) })
        val measured = homeRideDays(listOf(HomeRideDay("2033-10-09", 0.5), HomeRideDay("2033-10-07", 0.25)), "2033-10-09")
        val peak = measured.mapNotNull { it.mileageKm }.maxOrNull() ?: 0.0
        assertEquals(listOf(0.08f, 0.08f, 0.08f, 0.08f, 0.5f, 0.08f, 1f), measured.map { homeRideBarHeightFraction(it.mileageKm, peak) })
    }

    @Test fun illegalDatesAndReadingsDoNotShiftOrPopulateOtherDays() {
        val invalid = listOf("", "bad", "2031-02-29", "2033-00-09", "2033-13-09", "2033-10-00", "0000-10-09", "2033-10-09T01:00:00", "2033.10-09", "2033-1e1-9")
        assertTrue(homeRideDays(invalid.map { HomeRideDay(it, 999.0) }, "2033-10-09").all { it.mileageKm == null })
        for (today in invalid) {
            assertEquals(emptyList(), homeRideDays(emptyList(), today))
            assertEquals(emptyList(), homeRideRequiredMonths(today))
        }
        assertTrue(homeRideDays(listOf(HomeRideDay("2033-10-09", Double.POSITIVE_INFINITY)), "2033-10-09").all { it.mileageKm == null })
    }

    @Test fun requiredMonthsRespectYearAndMonthBoundaries() {
        assertEquals(listOf("2027-12", "2028-01"), homeRideRequiredMonths("2028-01-02"))
        assertEquals(listOf("2028-01"), homeRideRequiredMonths("2028-01-07"))
        assertEquals(listOf("2032-02", "2032-03"), homeRideRequiredMonths("2032-03-01"))
        assertEquals("ride_month:2028-01", homeRideMonthResponseKey("2028-01"))
        assertTrue(homeRideMonthResponseKey("2027-12") != homeRideMonthResponseKey("2028-01"))
    }

    @Test fun fiveRideMetricsUseTwoAboveThree() {
        assertEquals(listOf(listOf(1, 2), listOf(3, 4, 5)), homeRideMetricRows(listOf(1, 2, 3, 4, 5)))
        assertEquals(listOf(listOf(1, 2), listOf(3, 4)), homeRideMetricRows(listOf(1, 2, 3, 4)))
    }
}
