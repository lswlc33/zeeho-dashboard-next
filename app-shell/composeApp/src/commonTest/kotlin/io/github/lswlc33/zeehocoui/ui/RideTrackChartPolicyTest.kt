package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RideTrackChartPolicyTest {
    private val base = 1_700_000_000_000L

    @Test
    fun cursorKeepsMeasuredValuesDistinctFromBoundedPreview() {
        val rows = androidRideChartRows(
            listOf(AndroidRidePoint(base, 10.0), AndroidRidePoint(base + 60_000L, 50.0)),
            minimum = 0.0,
        )

        assertEquals(AndroidRideChartProbe(10.0, interpolated = false), androidRideChartProbeAt(rows, base))
        assertEquals(AndroidRideChartProbe(30.0, interpolated = true), androidRideChartProbeAt(rows, base + 30_000L))
        assertEquals(2, rows.size)
    }

    @Test
    fun cursorPreviewUsesTheSameFittedBezierAsTheChartPath() {
        val rows = androidRideChartRows(
            listOf(
                AndroidRidePoint(base, 0.0),
                AndroidRidePoint(base + 60_000L, 100.0),
                AndroidRidePoint(base + 120_000L, 80.0),
                AndroidRidePoint(base + 180_000L, 250.0),
            ),
            minimum = 0.0,
            maximum = 250.0,
        )

        assertEquals(AndroidRideChartProbe(100.0, interpolated = false), androidRideChartProbeAt(rows, base + 60_000L))
        val preview = androidRideChartProbeAt(rows, base + 30_000L)
        assertTrue(preview?.interpolated == true)
        assertEquals(57.5, preview?.value ?: Double.NaN, 0.000001)
    }

    @Test
    fun cursorNeverBridgesUnknownSamplesKnownGapsOrLongIntervals() {
        val missing = androidRideChartRows(
            listOf(
                AndroidRidePoint(base, 10.0),
                AndroidRidePoint(base + 60_000L, null),
                AndroidRidePoint(base + 120_000L, 30.0),
            ),
            minimum = 0.0,
        )
        assertNull(androidRideChartProbeAt(missing, base + 90_000L))
        assertNull(androidRideChartProbeAt(missing, base + 60_000L))

        val broken = androidRideChartRows(
            listOf(AndroidRidePoint(base, 10.0), AndroidRidePoint(base + 120_000L, 30.0, gapBefore = true)),
            minimum = 0.0,
        )
        assertNull(androidRideChartProbeAt(broken, base + 60_000L))

        val long = androidRideChartRows(
            listOf(AndroidRidePoint(base, 10.0), AndroidRidePoint(base + ANDROID_RIDE_CHART_MAX_GAP_MS + 1L, 30.0)),
            minimum = 0.0,
        )
        assertNull(androidRideChartProbeAt(long, base + ANDROID_RIDE_CHART_MAX_GAP_MS / 2L))
    }

    @Test
    fun socBoundaryRequiresTwoAdjacentValidReadings() {
        val single = androidRideChartRows(listOf(AndroidRidePoint(base, 80.0)), minimum = 0.0, maximum = 100.0)
        assertNull(androidRideChartSocAt(single, base + 30_000L))

        val missing = androidRideChartRows(
            listOf(
                AndroidRidePoint(base, 80.0),
                AndroidRidePoint(base + 60_000L, null),
                AndroidRidePoint(base + 120_000L, 70.0),
            ),
            minimum = 0.0,
            maximum = 100.0,
        )
        assertNull(androidRideChartSocAt(missing, base + 90_000L))
    }

    @Test
    fun fittedCurveControlsStayWithinTheirAdjacentSampleBounds() {
        val points = androidRideChartRows(
            listOf(
                AndroidRidePoint(base, 0.0),
                AndroidRidePoint(base + 60_000L, 100.0),
                AndroidRidePoint(base + 120_000L, 80.0),
                AndroidRidePoint(base + 180_000L, 250.0),
            ),
            minimum = 0.0,
            maximum = 250.0,
        )
        val segment = androidRideChartSegments(points).single()
        val start = segment[1]
        val end = segment[2]
        val first = androidRideChartFitControlValue(segment[0], start, end, segment[3], controlAtStart = true)
        val second = androidRideChartFitControlValue(segment[0], start, end, segment[3], controlAtStart = false)

        assertTrue(first in 80.0..100.0)
        assertTrue(second in 80.0..100.0)
    }

    @Test
    fun rideAddressShowsOnlyHumanNameOrAddressAndUsesUnknownFallback() {
        assertEquals("Home", androidRideTripPlaceLabel("""{"name":"Home","address":"12 Main St"}"""))
        assertEquals("12 Main St", androidRideTripPlaceLabel("""{"name":" ","address":"12 Main St"}"""))
        assertEquals("—", androidRideTripPlaceLabel("""{"latitude":31.2,"longitude":121.4}"""))
        assertEquals("—", androidRideTripPlaceLabel("""{"name":"{"latitude":31.2}"}"""))
        assertEquals("—", androidRideTripPlaceLabel("{not-json"))
    }
}
