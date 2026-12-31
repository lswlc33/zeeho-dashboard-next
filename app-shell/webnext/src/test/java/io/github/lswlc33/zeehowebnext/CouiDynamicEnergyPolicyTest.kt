package io.github.lswlc33.zeehowebnext

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CouiDynamicEnergyPolicyTest {
    private fun trip(
        hours: Long,
        km: Double,
        dSoc: Double,
        mass: Double = 1.0,
        start: Long = 1_000L,
    ) = CouiDischargeTrip(start, start + hours * 3_600_000L, km, dSoc, mass)

    private fun reading(soc: Double) = CouiRangeReading(soc, false, null, null, null)

    @Test
    fun strictThresholdRejectsExactlyTwoSocPoints() {
        val result = CouiRangePolicy.efficiency(listOf(trip(1, 20.0, 2.0)))

        assertNull(result.kmPerDSoc)
        assertEquals("insufficient", result.reason)
    }

    @Test
    fun dynamicEstimateUsesSocOnlyForRemainingDistance() {
        val history = listOf(trip(2, 40.0, 10.0), trip(2, 42.0, 10.0))
        val high = CouiRangePolicy.estimateDynamic(history, reading(80.0), 20_000_000L)
        val low = CouiRangePolicy.estimateDynamic(history, reading(40.0), 20_000_000L)

        assertEquals(high.fullKm, low.fullKm)
        assertEquals(410.0, high.fullKm)
        assertEquals(307.5, high.remainingKm)
        assertEquals(143.5, low.remainingKm)
    }

    @Test
    fun durationDominatesAndSingleOutlierIsBounded() {
        val stable = listOf(
            trip(4, 80.0, 10.0),
            trip(4, 84.0, 10.0, start = 20_000_000L),
            trip(4, 76.0, 10.0, start = 40_000_000L),
        )
        val withOutlier = stable + trip(1, 1_000.0, 10.0, start = 60_000_000L)
        val baseline = CouiRangePolicy.efficiency(stable).kmPerDSoc!!
        val robust = CouiRangePolicy.efficiency(withOutlier).kmPerDSoc!!

        assertTrue(baseline in 7.9..8.1)
        assertTrue(robust in 4.0..12.0)
        assertTrue(robust < 20.0)
    }

    @Test
    fun rideInputAppliesRawStrictThresholdAndKeepsUnknown() {
        val epoch = 1_700_000_000_000L
        fun sample(time: Long, soc: Double?, gap: Boolean = false) =
            CouiHistoryPoint(time, soc, gapBefore = gap)
        val exact = CouiRideEnergyPolicy.dischargeTrip(
            listOf(sample(epoch, 90.0), sample(epoch + 60_000L, 88.0)),
            epoch..(epoch + 60_000L),
            10.0,
        )
        val accepted = CouiRideEnergyPolicy.dischargeTrip(
            listOf(sample(epoch, 90.0), sample(epoch + 60_000L, 87.99)),
            epoch..(epoch + 60_000L),
            10.0,
        )
        val unknown = CouiRideEnergyPolicy.dischargeTrip(
            listOf(sample(epoch, 90.0), sample(epoch + 60_000L, 88.0, gap = true)),
            epoch..(epoch + 60_000L),
            10.0,
        )

        assertEquals("insufficient", exact.reason)
        assertNull(exact.trip)
        assertEquals("", accepted.reason)
        assertTrue(accepted.dSoc!! > 2.0)
        assertEquals("unknown", unknown.reason)
        assertNull(unknown.trip)
    }

    @Test
    fun emptyAndInvalidInputsRetainReasonsAndNullValues() {
        val empty = CouiRangePolicy.estimateDynamic(emptyList(), reading(70.0), 2_000L)
        val invalid = CouiRangePolicy.estimateDynamic(listOf(trip(1, 10.0, 1.9)), reading(70.0), 2_000L)
        val unknownSoc = CouiRangePolicy.estimateDynamic(listOf(trip(1, 10.0, 5.0)), reading(Double.NaN), 2_000L)

        assertEquals("no-history", empty.reason)
        assertNull(empty.remainingKm)
        assertEquals("insufficient", invalid.reason)
        assertNull(invalid.fullKm)
        assertEquals("no-reading", unknownSoc.reason)
        assertNull(unknownSoc.remainingKm)
    }

    @Test
    fun whPerKmRequiresTrustedFullEnergyAndValidRideEvidence() {
        assertEquals(180.0, CouiRideEnergyPolicy.whPerKm(18_000.0, 10.0, 10.0))
        assertNull(CouiRideEnergyPolicy.whPerKm(null, 10.0, 10.0))
        assertNull(CouiRideEnergyPolicy.whPerKm(18_000.0, null, 10.0))
        assertNull(CouiRideEnergyPolicy.whPerKm(18_000.0, 10.0, 0.0))
        assertNull(CouiRideEnergyPolicy.whPerKm(Double.NaN, 10.0, 10.0))
        assertNull(CouiRideEnergyPolicy.whPerKm(18_000.0, 101.0, 10.0))
    }

    @Test
    fun compatibilityEstimateIgnoresLiveChargeAnchor() {
        val cycle = CouiRangeCycle(
            startAt = 1_000L,
            endAt = 7_201_000L,
            odo0 = 100_000.0,
            odo0Soc = 90.0,
            odo1 = 140_000.0,
            odo1Soc = 80.0,
        )
        val reading = CouiRangeReading(50.0, false, 160.0, 10_000_000L, 10_000_000L)
        val withoutCurrent = CouiRangePolicy.estimate(listOf(cycle), reading, 10_000_000L)
        val withCurrent = CouiRangePolicy.estimate(listOf(cycle), reading, 10_000_000L, cycle.copy(odo1 = 900_000.0, odo1Soc = 99.0))

        assertEquals(withoutCurrent, withCurrent)
        assertEquals("current", withCurrent.basis)
    }
}
