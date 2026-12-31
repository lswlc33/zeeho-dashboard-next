package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** Synthetic calendar and reply values only; no account, vehicle, location, or response capture. */
class AndroidRideHistoryDataTest {
    @Test fun defaultDayUsesCurrentLocalCalendarInsteadOfOldTelemetry() {
        val stale = Instant.parse("2001-02-03T12:00:00Z").toEpochMilliseconds()
        val now = Instant.parse("2030-03-01T00:30:00Z").toEpochMilliseconds()
        val expected = formatHomeLocalDateTime(now, "yyyy-MM-dd")
        assertEquals(expected, androidRideToday(AppState(updatedAt = stale), now))
        assertEquals(expected, androidRideToday(AppState(updatedAt = 0), now))
    }

    @Test fun failedRefreshKeepsSuccessForItsQueryAndAllowsIndependentMonths() {
        val january = AppReply(ok = true, data = buildJsonObject { put("synthetic", 1) })
        val february = AppReply(ok = true, data = buildJsonObject { put("synthetic", 2) })
        val rejected = AppReply(code = "NETWORK_TIMEOUT")
        val result = retainAndroidRideReplies(mapOf("ride_month/2030-01" to january), mapOf(
            "ride_month/2030-01" to rejected, "ride_month/2030-02" to february, "analyse/2030-02" to rejected,
        ))
        assertSame(january, result["ride_month/2030-01"])
        assertSame(february, result["ride_month/2030-02"])
        assertFalse(result.getValue("analyse/2030-02").ok)
        assertFalse(rejected.ok)
        // This ride-only policy must not turn failed battery reads into apparently fresh telemetry.
        assertSame(rejected, retainAndroidRideReplies(mapOf("battery_info" to january), mapOf("battery_info" to rejected))["battery_info"])
    }

    @Test fun successfulEmptyRefreshReplacesOldRowsAndAuthRejectionIsNeverHidden() {
        val key = "ride_track/2030-03-01"
        val old = AppReply(ok = true, data = buildJsonArray { add(buildJsonObject { put("synthetic", true) }) })
        val empty = AppReply(ok = true, data = JsonArray(emptyList()))
        assertSame(empty, retainAndroidRideReplies(mapOf(key to old), mapOf(key to empty))[key])
        val auth = AppReply(auth = true, code = "AUTH_EXPIRED")
        assertSame(auth, retainAndroidRideReplies(mapOf(key to old), mapOf(key to auth))[key])
        assertFalse(retainAndroidRideReplies(emptyMap(), mapOf(key to AppReply(code = "NETWORK"))).getValue(key).ok)
    }

    @Test fun ridingDayFilterDoesNotInventZerosOrChangePeriodData() {
        val active = AndroidRideDay("2030-03-03", buildJsonObject { put("rideMileage", 6.5) })
        val zero = AndroidRideDay("2030-03-02", buildJsonObject { put("rideMileage", 0) })
        val missing = AndroidRideDay("2030-03-01", JsonObject(emptyMap()))
        val days = listOf(active, zero, missing)
        assertEquals(listOf(active), androidRideVisibleDays(days, false))
        assertEquals(days, androidRideVisibleDays(days, true))
        assertEquals(0.0, zero.mileage)
        assertNull(missing.mileage)
        assertEquals(3, days.size)
    }

    @Test fun calendarAndMonthBoundaryFollowRecordedDates() {
        assertEquals(0L, androidRideEpochDay("1970-01-01"))
        assertEquals(4, androidRideWeekday("1970-01-01"))
        assertEquals(0, androidRideWeekday("2023-01-01"))
        assertEquals(29, androidRideMonthLength(2024, 2))
        assertEquals("2024-02-29", androidRideShiftDay("2024-03-01", -1))
        assertEquals(13, androidRideYearMonths("2030-03-15").size)
    }

    @Test fun carbonRequiresEveryTripRatherThanAFieldOnTheDailyRow() {
        fun trip(value: Double?) = buildJsonObject { if (value != null) put("greenContribution", value) }
        assertEquals(1.5, androidRideCarbon(listOf(trip(0.5), trip(1.0))))
        assertNull(androidRideCarbon(listOf(trip(0.5), trip(null))))
        assertNull(androidRideCarbon(emptyList()))
    }

    @Test fun tripSummaryUsesActualDistancesAndNeverAveragesAPartialList() {
        fun trip(km: Double) = buildJsonObject { put("rideMileage", km) }
        val rows = listOf(trip(4.0), trip(10.0), trip(1.0))
        assertEquals(AndroidRideTripSummary(1, 10.0, 5.0), androidRideTripSummary(rows))
        assertNull(androidRideTripSummary(rows + JsonObject(emptyMap())))
        assertNull(androidRideTripSummary(rows + trip(-1.0)))
        assertNull(androidRideTripSummary(emptyList()))
    }

    @Test fun priorWeekRequiresSevenCoveredDatesButOnlyAveragesRidingDays() {
        fun day(date: String, km: Int) = AndroidRideDay(date, buildJsonObject { put("rideMileage", km) })
        val date = "2024-03-01"
        val week = (23..29).map { day("2024-02-$it", 0) }
        val active = listOf(day("2024-02-23", 6), day("2024-02-29", 10)) + week.subList(1, 6)
        val other = listOf(day(date, 100), day("2024-02-22", 150))
        assertEquals(8.0, androidRidePriorActiveMean(date, active + other))
        assertNull(androidRidePriorActiveMean(date, active.dropLast(1) + other))
        assertNull(androidRidePriorActiveMean(date, active.dropLast(1) + AndroidRideDay("2024-02-28", JsonObject(emptyMap()))))
        assertNull(androidRidePriorActiveMean(date, week))
    }

    @Test fun peakHourUsesSegmentMetresAndCannotSkipAnUnallocatedTrip() {
        val first = assertNotNull(androidRideWallTime("2030-03-01 08:00:00"))
        val nextHour = first + 3_600_000L
        val trip = buildJsonObject {
            put("trajectory", "x,y,12,$first,100&x,y,38,${first + 1_000L},200&x,y,7,$nextHour,700")
            put("rideMileage", 1.0)
        }
        val hours = assertNotNull(androidRideHourBuckets(listOf(trip)))
        assertFalse(hours.estimated)
        assertEquals(9, hours.peakHour)
        assertEquals(0.7, hours.values[9], 0.0001)
        assertNull(androidRideHourBuckets(listOf(trip, buildJsonObject { put("rideMileage", 2.0) })))
    }

    @Test fun hourlyFallbackSplitsJourneyAcrossEachHour() {
        val trip = buildJsonObject {
            put("startTime", "2030-03-01 08:30:00"); put("endTime", "2030-03-01 10:30:00"); put("rideMileage", 20.0)
        }
        val hours = assertNotNull(androidRideHourBuckets(listOf(trip)))
        assertTrue(hours.estimated)
        assertEquals(9, hours.peakHour)
        val values = hours.values
        assertEquals(5.0, values[8], 0.0001)
        assertEquals(10.0, values[9], 0.0001)
        assertEquals(5.0, values[10], 0.0001)
        assertEquals(20.0, values.sum(), 0.0001)
    }

    @Test fun recordedTripAverageSpeedRequiresFiniteDistanceAndPositiveDuration() {
        assertEquals(25.0, androidRideAverageSpeed(12.5, 30.0))
        assertEquals(1500.0, androidRideAverageSpeed(1500.0, 60.0))
        assertEquals(0.0, androidRideAverageSpeed(0.0, 30.0))
        assertNull(androidRideAverageSpeed(null, 30.0))
        assertNull(androidRideAverageSpeed(12.5, null))
        assertNull(androidRideAverageSpeed(12.5, 0.0))
        assertNull(androidRideAverageSpeed(12.5, -1.0))
        assertNull(androidRideAverageSpeed(Double.NaN, 30.0))
        assertNull(androidRideAverageSpeed(Double.POSITIVE_INFINITY, 30.0))
        assertNull(androidRideAverageSpeed(12.5, Double.NaN))
        assertNull(androidRideAverageSpeed(12.5, Double.POSITIVE_INFINITY))
    }

    @Test fun recordedTimelineRejectsSecondsAndUsesRealMilliseconds() {
        assertNull(androidRideRecordedMillis("1893456000"))
        assertNull(androidRideRecordedMillis("1893456000000.5"))
        assertEquals(1_893_456_000_000L, androidRideRecordedMillis("1893456000000"))
        val t = 1_893_456_000_000L
        val track = RideTrackPolicy.parse("10,10,10,$t,0&10.0001,10,20," + (t + 10_000L) + ",30")
        assertTrue(track.playable)
        assertEquals(10_000L, track.durationMs)
        assertEquals(t + 5000L, RideTrackPolicy.seek(track, 0.5f))
        assertEquals(15.0, RideTrackPolicy.frame(track, t + 5000L)?.speedKmh)
        assertEquals(t + 2000L, RideTrackPolicy.advance(t, 1_000_000_000L, 2.0, track.endMs))
    }

    @Test fun replayNeverInterpolatesAcrossLongGapsOrFillsMissingDistance() {
        val t = 1_893_456_000_000L
        val track = RideTrackPolicy.parse("10,10,10,$t,0&10.0001,10,20," + (t + 900_000L) + ",30")
        assertTrue(track.playable)
        assertTrue(RideTrackPolicy.frame(track, t + 450_000L)?.missing == true)
        val missing = RideTrackPolicy.parse("10,10,10,$t,0&10.0001,10,20," + (t + 10_000L) + ",")
        assertNull(RideTrackPolicy.frame(missing, t + 10_000L)?.distanceMeters)
    }

    @Test fun dailySocDropAccumulatesRawDifferencesOnlyWithinRides() {
        val t = 1_893_456_000_000L
        val first = t..(t + 600_000L)
        val last = (t + 2_000_000L)..(t + 2_600_000L)
        val rows = listOf(AndroidRidePoint(t, 91.0), AndroidRidePoint(first.last, 90.6),
            AndroidRidePoint(t + 900_000L, null, gapBefore = true),
            AndroidRidePoint(last.first, 96.0), AndroidRidePoint(last.last, 95.6))
        assertEquals(0.8, assertNotNull(androidRideDaySocDrop(rows, listOf(last, first))), 0.0001)
        assertNull(androidRideDaySocDrop(rows, listOf(first, null)))
        assertNull(androidRideDaySocDrop(rows.dropLast(1), listOf(first, last)))
        assertNull(androidRideDaySocDrop(rows, listOf(first, (t + 100_000L)..first.last)))
        assertNull(androidRideDaySocDrop(rows, emptyList()))
    }

    @Test fun dailySocDropRejectsGapsMissingValuesChargingAndClockRollback() {
        val t = 1_893_456_000_000L
        val a = AndroidRidePoint(t, 90.0)
        val b = AndroidRidePoint(t + 300_000L, 89.0)
        val c = AndroidRidePoint(t + 600_000L, 88.0)
        val trip = listOf(t..c.timeMs)
        assertEquals(2.0, androidRideDaySocDrop(listOf(a, c), trip))
        assertEquals(1.0, androidRideDaySocDrop(listOf(a, c), listOf((t + 150_000L)..(t + 450_000L))))
        listOf(b.copy(value = null), b.copy(value = 91.0), b.copy(value = 87.0), b.copy(gapBefore = true),
            b.copy(timeMs = t - 1L), b.copy(timeMs = t)).forEach { bad ->
            assertNull(androidRideDaySocDrop(listOf(a, bad, c), trip))
        }
        val late = c.copy(timeMs = c.timeMs + 1L)
        assertNull(androidRideDaySocDrop(listOf(a, late), listOf(t..late.timeMs)))
        assertNull(androidRideDaySocDrop(listOf(a, late), trip))
        assertNull(androidRideDaySocDrop(listOf(a, b, c.copy(gapBefore = true)), listOf(t..(t + 450_000L))))
    }

    @Test fun socConsumptionUsesEndpointsAndChargingDiscontinuities() {
        val t = 1_893_456_000_000L
        val points = listOf(AndroidRidePoint(t, 90.0), AndroidRidePoint(t + 300_000L, 88.0),
            AndroidRidePoint(t + 3_000_000L, 80.0), AndroidRidePoint(t + 3_300_000L, 78.0))
        // A long gap in the middle does not fabricate values at either endpoint.
        assertEquals(10.0, androidRideUsed(points, (t + 150_000L)..(t + 3_150_000L)))
        assertNull(androidRideUsed(points.map { if (it.timeMs == t + 3_000_000L) it.copy(gapBefore = true) else it },
            (t + 150_000L)..(t + 3_150_000L)))
        assertNull(androidRideUsed(listOf(AndroidRidePoint(t, 80.0), AndroidRidePoint(t + 1_200_000L, 70.0)),
            (t + 600_000L)..(t + 1_200_000L)))
    }

    @Test fun yesterdayTripDoesNotUseTodaysLiveSocInLegendOrCurve() {
        val start = 1_893_456_000_000L
        val trip = start..(start + 3_600_000L)
        val today = listOf(AndroidRidePoint(start + 86_400_000L, 99.0))
        val edges = androidRideChartEdgeSamples(today, trip)
        assertTrue(edges.isEmpty())
        assertTrue(androidRideChartWindowRows(today, trip, interpolateBoundaries = true).isEmpty())
        assertNull(androidRideUsed(edges, trip))
        // A single nearby observation outside the ride is also not a displayed measurement.
        val nearbyOutside = listOf(AndroidRidePoint(trip.last + 60_000L, 99.0))
        assertTrue(androidRideChartWindowRows(nearbyOutside, trip, interpolateBoundaries = true).isEmpty())
    }

    @Test fun tripSocDisplaysOnlyInWindowSamplesAndValidBracketedEndpoints() {
        val start = 1_893_456_000_000L
        val trip = start..(start + 600_000L)
        val samples = listOf(AndroidRidePoint(start - 60_000L, 92.0), AndroidRidePoint(start + 60_000L, 90.0),
            AndroidRidePoint(trip.last - 60_000L, 82.0), AndroidRidePoint(trip.last + 60_000L, 80.0),
            AndroidRidePoint(start + 86_400_000L, 99.0))
        val edges = androidRideChartEdgeSamples(samples, trip)
        assertEquals(4, edges.size)
        val displayed = androidRideChartWindowRows(edges, trip, interpolateBoundaries = true)
        assertEquals(listOf(91.0, 90.0, 82.0, 81.0), displayed.map { it.value })
        assertTrue(displayed.all { it.timeMs in trip })
        assertEquals(10.0, androidRideUsed(edges, trip))
        assertEquals(listOf(90.0, 82.0), androidRideChartWindowRows(samples, trip).map { it.value })
    }

    @Test fun tripSocCannotInterpolateAcrossMissingSamplesChargingOrWideBrackets() {
        val start = 1_893_456_000_000L
        val trip = start..(start + 600_000L)
        val left = AndroidRidePoint(start - 60_000L, 92.0)
        val right = AndroidRidePoint(start + 60_000L, 90.0)
        listOf(
            listOf(left, right.copy(gapBefore = true)),
            listOf(left, AndroidRidePoint(start - 30_000L, null), right),
            listOf(left.copy(timeMs = start - 600_000L), right),
        ).forEach { rows ->
            assertNull(androidRideChartWindowRows(rows, trip, interpolateBoundaries = true).firstOrNull { it.timeMs == start })
        }
        val farEdges = listOf(AndroidRidePoint(start - 600_001L, 98.0), AndroidRidePoint(trip.last + 600_001L, 99.0))
        assertTrue(androidRideChartEdgeSamples(farEdges, trip).isEmpty())
    }
}
