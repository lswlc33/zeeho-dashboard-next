package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RideDrivingAnalysisTest {
    @Test fun clipsToTripAndWeightsByDurationRatherThanSampleCount() {
        val rows = listOf(1L to 0.0, 101L to 20.0, 301L to 40.0, 601L to 60.0, 1001L to 60.1, 1601L to 0.0)
            .map { (time, v) -> AndroidRidePoint(time, v) }
        val times = assertNotNull(rideSpeedTimes(rows, 51L..1501L))
        assertEquals(listOf(50L, 200L, 300L, 400L, 500L), times.bandMs)
        assertEquals(1450L, times.totalMs)
        assertEquals(1400L, times.movingMs)
    }

    @Test fun missingIntervalsAreNeitherStoppedNorMoving() {
        val samples = listOf(AndroidRidePoint(1, 0.0), AndroidRidePoint(101, null), AndroidRidePoint(201, 20.0),
            AndroidRidePoint(301, 40.0, gapBefore = true), AndroidRidePoint(400_000, 0.0))
        assertNull(rideSpeedTimes(samples, 1L..401_000L))
        val stationary = samples + AndroidRidePoint(401_000, 0.0)
        val times = assertNotNull(rideSpeedTimes(stationary, 1L..401_000L))
        assertEquals(0L, times.movingMs)
        assertEquals(1000L, times.totalMs)
        assertNull(rideSpeedTimes(stationary, null))
    }

    @Test fun rateRequiresPositiveDistanceAndARealCount() {
        assertEquals(12.0, rideEventRate(3.0, 25.0))
        assertEquals(0.0, rideEventRate(0.0, 25.0))
        assertNull(rideEventRate(3.0, 0.0))
        assertNull(rideEventRate(null, 25.0))
        assertNull(rideEventRate(-1.0, 25.0))
    }

    @Test fun rangeUsesContinuousUnroundedDropAndRejectsRecharging() {
        val bounds = 100L..300L
        val start = AndroidRidePoint(100, 80.0)
        val end = AndroidRidePoint(300, 67.5)
        assertEquals(8.0, rideKmPerTen(10.0, listOf(start, end), bounds))
        for (middle in listOf(AndroidRidePoint(200, null), AndroidRidePoint(200, 81.0),
            AndroidRidePoint(200, 75.0, gapBefore = true))) {
            assertNull(rideKmPerTen(10.0, listOf(start, middle, end), bounds))
        }
        assertNull(rideKmPerTen(10.0, listOf(start, end.copy(value = 80.0)), bounds))
        assertNull(rideKmPerTen(10.0, listOf(end), bounds))
        assertNull(rideKmPerTen(0.0, listOf(start, end), bounds))
    }
}
