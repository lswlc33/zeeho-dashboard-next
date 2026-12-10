package io.github.lswlc33.zeehocoui.battery

import io.github.lswlc33.zeehoshared.BatteryHistoryPoint
import io.github.lswlc33.zeehoshared.BatteryOcvPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class BatteryChartTouchFeedbackTest {
    private fun hit(positions: List<Pair<Float, Float>>, x: Float, y: Float, radius: Float = BATTERY_HISTORY_TOUCH_RADIUS_DP): Int? =
        batteryHistoryTouchIndex(positions, x, y, 240f, 180f, radius)

    @Test
    fun enlargedRadiusAcceptsAnOffCenterFingerButStillHasABoundary() {
        val positions = listOf(100f to 80f)
        assertEquals(0, hit(positions, 128f, 80f))
        assertEquals(0, hit(positions, 132f, 80f))
        assertNull(hit(positions, 132.1f, 80f))
    }

    @Test
    fun closestDrawnSampleUsesBothScreenAxes() {
        val positions = listOf(100f to 20f, 110f to 100f, 125f to 110f)
        assertEquals(1, hit(positions, 100f, 100f))
        assertEquals(2, hit(positions, 124f, 109f))
        assertEquals(0, hit(positions, 100f, 20f))
    }

    @Test
    fun overlappingTargetsUseNearestDistanceAndStableSourceOrderForTies() {
        val positions = listOf(80f to 80f, 120f to 80f, 120f to 80f)
        assertEquals(1, hit(positions, 112f, 80f))
        assertEquals(0, hit(positions, 100f, 80f))
        assertEquals(1, hit(positions, 120f, 80f))
    }

    @Test
    fun missingOrGapSpaceNeverInventsAnIntermediateReading() {
        val positions = listOf(20f to 80f, 220f to 80f)
        assertEquals(0, hit(positions, 20f, 80f))
        assertNull(hit(positions, 120f, 80f))
        assertNull(hit(positions, 120f, 10f))
        assertEquals(1, hit(positions, 220f, 80f))
        assertNull(hit(positions, 120f, 80f)) // A miss does not retain the last hit.
    }

    @Test
    fun positionsOutsideCanvasAndUnmeasuredCanvasClearSelection() {
        val positions = listOf(0f to 80f, 240f to 80f)
        assertEquals(0, hit(positions, 0f, 80f))
        assertEquals(1, hit(positions, 240f, 80f))
        assertNull(hit(positions, -1f, 80f))
        assertNull(hit(positions, 241f, 80f))
        assertNull(hit(positions, 0f, -1f))
        assertNull(hit(positions, 0f, 181f))
        assertNull(batteryHistoryTouchIndex(positions, 0f, 0f, 0f, 180f, 32f))
        assertNull(batteryHistoryTouchIndex(positions, 0f, 0f, 240f, 0f, 32f))
    }

    @Test
    fun invalidCoordinatesCannotMaskAnotherRealCandidateOrChangeItsIndex() {
        val positions = listOf(Float.NaN to 80f, -1f to 80f, 100f to 80f, Float.POSITIVE_INFINITY to 0f)
        assertEquals(2, hit(positions, 100f, 80f))
        assertNull(hit(emptyList(), 100f, 80f))
        assertNull(hit(positions, Float.NaN, 80f))
        assertNull(hit(positions, 100f, Float.POSITIVE_INFINITY))
        assertNull(hit(positions, 100f, 80f, 0f))
        assertNull(hit(positions, 100f, 80f, Float.NaN))
    }

    @Test
    fun scalingCanvasCoordinatesAndDpRadiusKeepsTheSameFingerTarget() {
        for (density in listOf(0.75f, 1f, 1.5f, 2f, 3f)) {
            val positions = listOf(30f * density to 40f * density, 150f * density to 100f * density)
            fun scaledHit(x: Float, y: Float) = batteryHistoryTouchIndex(positions,
                x * density, y * density, 240f * density, 180f * density, BATTERY_HISTORY_TOUCH_RADIUS_DP * density)
            assertEquals(1, scaledHit(178f, 100f))
            assertNull(scaledHit(183f, 100f))
            assertNull(scaledHit(90f, 70f))
        }
    }

    @Test
    fun historyCandidatesAndReadoutsKeepExactTimesAndValuesAroundMissingData() {
        val first = BatteryHistoryPoint(1_000L, 74.1)
        val second = BatteryHistoryPoint(9_000L, 20.5, gapBefore = true)
        val points = listOf(BatteryHistoryPoint(0L, 99.0), BatteryHistoryPoint(100L, null),
            first, BatteryHistoryPoint(2_000L, Double.NaN), second)
        assertEquals(listOf(first, second), batteryHistorySamples(points))
        assertSame(first, batteryHistorySamples(points)[0])
        assertEquals(BatteryHistoryReadout(74.1, 1_000L), batteryHistoryReadout(points, 0))
        assertEquals(BatteryHistoryReadout(20.5, 9_000L), batteryHistoryReadout(points, 1))
        assertEquals(BatteryHistoryRange(20.5, 74.1), batteryHistoryRange(points))
    }

    @Test
    fun ocvSelectionKeepsTheActualFractionalSocAndVoltage() {
        val first = BatteryOcvPoint(20.5, 67.125)
        val second = BatteryOcvPoint(72.25, 78.625)
        val curve = listOf(BatteryOcvPoint(Double.NaN, 66.0), first,
            BatteryOcvPoint(50.0, Double.NaN), BatteryOcvPoint(101.0, 80.0),
            BatteryOcvPoint(60.0, 0.0), second)
        assertEquals(listOf(first, second), batteryOcvSamples(curve))
        assertSame(first, batteryOcvReadout(curve, 0))
        assertSame(second, batteryOcvReadout(curve, 1))
        assertNull(batteryOcvReadout(curve, null))
        assertNull(batteryOcvReadout(curve, -1))
        assertNull(batteryOcvReadout(curve, 2))
        assertNull(batteryOcvReadout(emptyList(), 0))
    }
}
