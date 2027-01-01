package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RidePreviewNavigationTest {
    @Test
    fun syntheticTrailingJumpDoesNotBecomeTheNavigationDestination() {
        val points = RideTrackPolicy.parse(
            "10,10,20,1700000000000&10.0001,10,20,1700000001000&10.0101,10,20,1700000002000",
        ).ridePreviewPoints()

        assertEquals(2, points.size)
        assertEquals(10.0, points.firstOrNull()?.longitude)
        assertEquals(10.0001, points.lastOrNull()?.longitude)
    }

    @Test
    fun pendingAndInvalidRoutesHaveNoNavigationTargets() {
        for (track in listOf(null, RideTrackPolicy.parse("invalid&181,90,10,1700000000000"))) {
            val points = track.ridePreviewPoints()
            assertNull(points.firstOrNull())
            assertNull(points.lastOrNull())
        }
    }
}
