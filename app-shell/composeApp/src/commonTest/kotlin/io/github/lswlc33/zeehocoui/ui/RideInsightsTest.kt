package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic local calendar days, no server or device fixtures. */
class RideInsightsTest {
    private fun day(date: String, km: Int?, minutes: Int? = 10) = AndroidRideDay(date, buildJsonObject {
        put("date", date)
        if (km != null) put("rideMileage", km)
        if (minutes != null) put("ridingTimeDayUnitMinute", minutes)
    })

    private fun days(start: String, count: Int, km: Int) = List(count) { day(androidRideShiftDay(start, it), km) }

    @Test fun monthClipsToPreviousLeapFebruaryAndExcludesToday() {
        val rows = days("2024-02-01", 29, 2) + days("2024-03-01", 31, 3)
        val pair = assertNotNull(rideComparison(rows, "2024-03", "2024-03-31", false))
        assertEquals("2024-03-29", pair.current.end)
        assertEquals("2024-02-29", pair.previous.end)
        assertEquals(50.0, pair.percent)
        assertEquals(3.0, pair.current.activeMean)
        assertEquals(290.0, pair.current.minutes)
        assertNull(rideComparison(rows, "2024-03", "2024-03-01", false))
        val full = assertNotNull(rideComparison(rows, "2024-03", "2024-04-01", false))
        assertEquals(93.0, full.current.km)
        assertEquals(58.0, full.previous.km)
    }

    @Test fun weekStartsOnMondayAndUsesOnlyElapsedDaysAcrossNewYear() {
        val rows = days("2024-12-23", 7, 0) + days("2024-12-30", 7, 8)
        assertNull(rideComparison(rows, "2024-12", "2024-12-30", true))
        val pair = assertNotNull(rideComparison(rows, "2025-01", "2025-01-02", true))
        assertEquals("2024-12-30", pair.current.start)
        assertEquals("2025-01-01", pair.current.end)
        assertEquals("2024-12-25", pair.previous.end)
        assertEquals(24.0, pair.current.km)
        assertNull(pair.previous.activeMean)
        assertNull(pair.percent)
    }

    @Test fun unknownDistanceIsNotRestAndMissingMinutesDoNotEraseDistance() {
        val rows = listOf(day("2024-12-01", 0), day("2024-12-02", 2), day("2025-01-01", 5, null))
        fun compare(last: List<AndroidRideDay>) = rideComparison(rows + last, "2025-01", "2025-01-03", false)
        assertNull(compare(emptyList()))
        assertNull(compare(listOf(day("2025-01-02", null))))
        val pair = assertNotNull(compare(listOf(day("2025-01-02", 0))))
        assertEquals(5.0, pair.current.activeMean)
        assertEquals(1, pair.current.active)
        assertNull(pair.current.minutes)
    }

    @Test fun dailyRecordsAreScopedAndDeduplicatedBeforeAggregation() {
        val rows = listOf(day("2024-03-01", null), day("2024-03-01", 4), day("2024.03.01", 8),
            day("2024-03-01", 2), day("2024-02-29", 200), day("2024-03-32", 42))
        val reply = AppReply(ok = true, data = buildJsonObject { put("rideRecordList", JsonArray(rows.map { it.row })) })
        val state = AppState(accounts = listOf(AppAccount("synthetic", "", "")), currentAccountId = "synthetic",
            vehicles = listOf(AppVehicle("bike", "synthetic", "owner")), selectedVin = "bike", selectedVehicleAccountId = "owner",
            responses = mapOf("ride_month/2024-03" to reply))
        assertEquals(8.0, androidRideDays(state).single().mileage)
        assertTrue(androidRideDays(state.copy(selectedVehicleAccountId = "different")).isEmpty())
        assertTrue(androidRideDays(state.copy(responses = mapOf("ride_month/2024-03" to reply.copy(ok = false)))).isEmpty())
    }

    @Test fun rollingWindowExcludesPartialMonthsAndDatesOutsideRange() {
        val rows = days("2024-03-16", 365, 1).map {
            if (it.date == "2025-03-14") day(it.date, 100) else it
        } + day("2024-03-15", 900) + day("2025-03-16", 2000)
        val records = rideYearRecords(rows.reversed(), "2025-03-15")
        assertEquals(365, records.observed)
        assertEquals(365, records.streak)
        assertEquals("2025-03-14", records.peak?.date)
        assertEquals("2024-05" to 31.0, records.peakMonth)
        assertEquals(3650.0, records.minutes)
        assertEquals(464.0 * 7 / 365, records.weeklyKm)
    }

    @Test fun missingAndRestDaysBreakStreaksAndCannotCreateWholeYearAverages() {
        val rows = days("2025-01-30", 2, 2) + day("2025-02-01", 0) + days("2025-02-02", 3, 2) +
            day("2025-02-05", null) + days("2025-02-06", 2, 3) + day("2025-02-09", 1)
        val result = rideYearRecords(rows, "2025-03-01")
        assertEquals(3, result.streak)
        assertEquals(9, result.observed)
        assertNull(result.peakMonth)
        assertNull(result.minutes)
        assertNull(result.weeklyKm)
    }

    @Test fun heatmapRespectsColumnMajorOrderAndIgnoresLastFourEmptyCells() {
        assertEquals(0, rideHeatIndex(0f, 0f, 410, 90, 365))
        assertEquals(9, rideHeatIndex(10f, 0f, 410, 90, 365))
        assertEquals(364, rideHeatIndex(409f, 49f, 410, 90, 365))
        assertNull(rideHeatIndex(409f, 50f, 410, 90, 365))
        assertNull(rideHeatIndex(0f, 90f, 410, 90, 365))
        assertNull(rideHeatIndex(-1f, 0f, 410, 90, 365))
    }
}
