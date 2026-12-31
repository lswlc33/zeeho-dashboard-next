package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.battery.BatteryHistoryRange
import io.github.lswlc33.zeehocoui.battery.batteryHistoryRange
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import io.github.lswlc33.zeehoshared.BatteryHistoryPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class FeedbackBatteryReadoutTest {
    @Test
    fun measuredRangesExcludeMissingNonfiniteAndInvalidTimes() {
        assertEquals(BatteryHistoryRange(20.0, 40.0), batteryHistoryRange(listOf(
            BatteryHistoryPoint(0L, 999.0), BatteryHistoryPoint(1L, null),
            BatteryHistoryPoint(2L, Double.NaN), BatteryHistoryPoint(3L, 20.0),
            BatteryHistoryPoint(100_000L, 40.0, gapBefore = true),
        )))
        assertEquals(BatteryHistoryRange(null, null), batteryHistoryRange(emptyList()))
    }

    @Test
    fun chargeSelectionCannotBorrowAnotherSeriesOrBridgeMissingTime() {
        val first = listOf(AndroidRidePoint(1L, 10.0), AndroidRidePoint(2L, null), AndroidRidePoint(3L, 30.0, gapBefore = true))
        val other = listOf(AndroidRidePoint(2L, 80.0))
        assertNull(batteryChargeChartReadout(first, 2L).selected)
        assertNull(batteryChargeChartReadout(first, 100L).selected)
        assertEquals(80.0, batteryChargeChartReadout(other, 2L).selected)
        assertEquals(BatteryChargeChartReadout(10.0, 30.0, null), batteryChargeChartReadout(first, null))
        assertEquals(15.0, batteryChargeChartReadout(first, 1L, mapOf(1L to 15.0)).selected)
        assertNull(batteryChargeChartReadout(first, 2L, mapOf(2L to 99.0)).selected)
    }

    @Test
    fun chargeSegmentsKeepMissingAndExplicitHardGaps() {
        val rows = listOf(AndroidRidePoint(1L, 10.0), AndroidRidePoint(2L, null),
            AndroidRidePoint(3L, 30.0), AndroidRidePoint(4L, 40.0, gapBefore = true))
        assertEquals(listOf(listOf(1L), listOf(3L), listOf(4L)),
            batteryChargeChartSegments(rows).map { segment -> segment.map { it.timeMs } })
    }

    @Test
    fun wholeChartTapSelectsNearestHorizontalSampleAndRejectsInvalidCoordinates() {
        val positions = listOf(10f to 10f, 100f to 100f)
        assertEquals(0, batteryChartHitIndex(positions, 12f, 10f, 24f))
        assertEquals(1, batteryChartHitIndex(positions, 100f, 0f, 24f))
        assertEquals(0, batteryChartHitIndex(positions, 50f, 50f, 24f))
        assertNull(batteryChartHitIndex(positions, Float.NaN, 10f, 24f))
        assertNull(batteryChartHitIndex(emptyList(), 10f, 10f, 24f))
    }

    @Test
    fun measuredAnalysisRetainsItsSourceTimeAndNeverCrossesIdentity() {
        val identity = AppFeatureIdentity("synthetic-account", "synthetic-owner", "synthetic-vehicle", 1L, 2L)
        val analysis = BatteryAnalysis(
            capacity = buildJsonObject { put("ah", 38.2) },
            health = buildJsonObject { put("classification", "estimate"); put("percent", 95.5) },
        )
        val local = HistoryHostReadout(identity, analysis = analysis, localAnalysisAvailable = true)
        val measured = batteryMeasuredSnapshot(null, identity, 100L, local)!!
        assertSame(analysis, measured.readout.analysis)
        assertEquals(100L, measured.updatedAt)
        // A paused/read-failed frame keeps its original source snapshot, including the source timestamp.
        assertSame(measured, batteryMeasuredSnapshot(measured, identity, 200L, null))
        assertSame(measured, batteryMeasuredSnapshot(measured, identity, 200L, local.copy(error = true, analysis = BatteryAnalysis())))
        val partial = batteryMeasuredSnapshot(null, identity, 200L, local.copy(error = true))!!
        assertSame(analysis, partial.readout.analysis)
        assertEquals(200L, partial.updatedAt)
        assertNull(batteryMeasuredSnapshot(null, identity, 200L, local.copy(localAnalysisAvailable = false)))
        val changedAccount = identity.copy(accountEpoch = 3L)
        val changedVehicle = identity.copy(vehicleEpoch = 3L)
        assertNull(batteryMeasuredSnapshot(measured, changedAccount, 200L, local))
        assertNull(batteryMeasuredSnapshot(measured, changedVehicle, 200L, local))
    }
}
