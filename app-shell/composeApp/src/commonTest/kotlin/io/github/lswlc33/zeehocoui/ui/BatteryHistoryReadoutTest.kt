package io.github.lswlc33.zeehocoui.battery

import io.github.lswlc33.zeehoshared.BatteryHistoryPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BatteryHistoryReadoutTest {
    @Test
    fun averageExcludesMissingAndNonfiniteSamples() {
        val points = listOf(
            BatteryHistoryPoint(1L, null), BatteryHistoryPoint(2L, Double.NaN),
            BatteryHistoryPoint(3L, Double.POSITIVE_INFINITY), BatteryHistoryPoint(4L, Double.NEGATIVE_INFINITY),
            BatteryHistoryPoint(5L, 70.0), BatteryHistoryPoint(6L, 74.0, gapBefore = true),
        )
        assertEquals(BatteryHistoryReadout(72.0), batteryHistoryReadout(points))
    }

    @Test
    fun gapsAndIrregularTimesDoNotInventOrWeightSamples() {
        val points = listOf(BatteryHistoryPoint(1L, 10.0), BatteryHistoryPoint(2L, 20.0),
            BatteryHistoryPoint(1_000_000L, null), BatteryHistoryPoint(2_000_000L, 60.0, gapBefore = true))
        assertEquals(BatteryHistoryReadout(30.0), batteryHistoryReadout(points))
    }

    @Test
    fun probeUsesTheRealFiniteSampleValueAndTimestamp() {
        val points = listOf(BatteryHistoryPoint(1L, null), BatteryHistoryPoint(2L, Double.NaN),
            BatteryHistoryPoint(500L, 74.1), BatteryHistoryPoint(1000L, -5.0, gapBefore = true))
        assertEquals(BatteryHistoryReadout(74.1, 500L), batteryHistoryReadout(points, 0))
        assertEquals(BatteryHistoryReadout(-5.0, 1000L), batteryHistoryReadout(points, 1))
    }

    @Test
    fun emptyOrMissingSeriesRemainUnknown() {
        assertNull(batteryHistoryReadout(emptyList()).value)
        val missing = listOf(BatteryHistoryPoint(1L, null), BatteryHistoryPoint(2L, Double.NaN))
        assertEquals(BatteryHistoryReadout(null), batteryHistoryReadout(missing, 0))
    }

    @Test
    fun releasingOrInvalidatingTheProbeRestoresTheMean() {
        val points = listOf(BatteryHistoryPoint(1L, 10.0), BatteryHistoryPoint(2L, 20.0))
        assertEquals(BatteryHistoryReadout(10.0, 1L), batteryHistoryReadout(points, 0))
        assertEquals(BatteryHistoryReadout(15.0), batteryHistoryReadout(points, null))
        assertEquals(BatteryHistoryReadout(15.0), batteryHistoryReadout(points, -1))
        assertEquals(BatteryHistoryReadout(15.0), batteryHistoryReadout(points, 9))
    }
}
