package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RideReplayParityTest {
    @Test
    fun sidePanelUsesNativeLandscapeBreakpoint() {
        assertFalse(androidRideTrackSideBySide(599.dp, 400.dp))
        assertTrue(androidRideTrackSideBySide(600.dp, 500.dp))
        assertFalse(androidRideTrackSideBySide(840.dp, 840.dp))
        assertFalse(androidRideTrackSideBySide(700.dp, 800.dp))
    }

    @Test
    fun panelHeightUsesNativeFortyEightPercentAndSixteenDpCaps() {
        assertEquals(480.dp, androidRideTrackPanelMaxHeight(1000.dp, sideBySide = false))
        assertEquals(484.dp, androidRideTrackPanelMaxHeight(500.dp, sideBySide = true))
        assertEquals(0.dp, androidRideTrackPanelMaxHeight(8.dp, sideBySide = true))
    }

    @Test
    fun routeEndpointSelectionKeepsValidStartAndEnd() {
        val start = HistoryMapPoint(31.0, 121.0)
        val middle = HistoryMapPoint(31.05, 121.05)
        val end = HistoryMapPoint(31.1, 121.1)
        val invalid = HistoryMapPoint(Double.NaN, 181.0)

        assertEquals(listOf(start, end), rideTrackEndpoints(listOf(invalid, start, middle, end, invalid)))
    }

    @Test
    fun coincidentRouteEndpointsAreReturnedOnce() {
        val point = HistoryMapPoint(31.0, 121.0)

        assertEquals(listOf(point), rideTrackEndpoints(listOf(point, point)))
        assertEquals(listOf(point), rideTrackEndpoints(listOf(point)))
    }

    @Test
    fun elapsedLabelStaysWholeMinuteSecondClock() {
        assertEquals("00:00", trackElapsed(0L))
        assertEquals("01:05", trackElapsed(65_000L))
        assertEquals("00:00", trackElapsed(-5_000L))
    }
}
