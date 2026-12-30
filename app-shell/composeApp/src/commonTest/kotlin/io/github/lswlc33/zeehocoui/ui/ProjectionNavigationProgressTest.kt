package io.github.lswlc33.zeehocoui.ui

import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProjectionNavigationProgressTest {
    // Synthetic local grid at the equator.
    private fun point(x: Int, y: Int) = HistoryMapPoint(y * 180.0 / (PI * 6_371_000.0), x * 180.0 / (PI * 6_371_000.0))
    private fun fix(x: Int, y: Int, accuracy: Double = 5.0) =
        ProjectionNavFix(point(x, y), accuracy, elapsedMs = 10_000L, speedKph = null)

    private val plan = ProjectionNavRoute(
        points = listOf(point(0, 0), point(100, 0), point(100, 100)),
        distanceMeters = 200, durationSeconds = 100,
        steps = listOf(
            ProjectionNavStep("left", 100, "Left", "A", 1),
            ProjectionNavStep("arrive", 100, "Arrive", "B", 2),
        ),
    )

    @Test
    fun noSpeedStillAdvancesDistanceTurnAndArrival() {
        val progress = ProjectionRouteProgress(plan)
        val first = assertNotNull(progress.remaining(fix(50, 0)))
        assertEquals(150L, first.distanceMeters)
        assertEquals(75L, first.durationSeconds)
        assertEquals(50L, first.steps.single().distanceMeters)
        assertEquals("Left", first.steps.single().action)
        val afterTurn = assertNotNull(progress.remaining(fix(103, 25)))
        assertEquals(listOf(point(100, 25), plan.points.last()), afterTurn.points)
        assertEquals(75L, afterTurn.steps.single().distanceMeters)
        assertEquals("B", afterTurn.steps.single().road)
        assertEquals(1, afterTurn.steps.single().endPointIndex)
        assertEquals(0L, assertNotNull(progress.remaining(fix(100, 98))).distanceMeters)
    }

    @Test
    fun firstOffRouteFixIsDetectedWithoutAdvancingTheOldRoute() {
        val progress = ProjectionRouteProgress(plan)
        assertNotNull(progress.remaining(fix(40, 11)))
        assertNull(progress.remaining(fix(60, 13)))
        assertEquals(155L, assertNotNull(progress.remaining(fix(45, 0))).distanceMeters)
        assertEquals(155L, assertNotNull(progress.remaining(fix(42, 0))).distanceMeters)
        assertNotNull(progress.remaining(fix(50, 13, accuracy = 10.0)))
        assertNull(progress.remaining(fix(50, 16, accuracy = 10.0)))
        assertNull(progress.remaining(fix(25, 0)))
    }

    @Test
    fun repeatedIntersectionDoesNotSkipTheLoopOrReturnToTheFirstStep() {
        val loop = ProjectionRouteProgress(plan.copy(
            points = listOf(point(0, 0), point(100, 0), point(100, 100), point(0, 100),
                point(0, 0), point(-100, 0)),
            distanceMeters = 500,
            steps = listOf(ProjectionNavStep("loop", 400, "Left", "C", 4),
                ProjectionNavStep("exit", 100, "Straight", "D", 5)),
        ))
        assertEquals(500L, assertNotNull(loop.remaining(fix(-1, 0))).distanceMeters)
        assertEquals(350L, assertNotNull(loop.remaining(fix(100, 50))).distanceMeters)
        assertEquals(150L, assertNotNull(loop.remaining(fix(0, 50))).distanceMeters)
        assertEquals("D", assertNotNull(loop.remaining(fix(-5, 0))).steps.single().road)
    }

    @Test
    fun trackingAndReroutingProgressWithoutRecomposingThePhone() {
        val track = ProjectionNavigationTrack()
        track.setPlan(plan)
        track.advance(fix(50, 0))
        assertEquals(150L, track.remaining?.distanceMeters)
        track.advance(fix(100, 50, accuracy = 36.0))
        assertEquals(150L, track.remaining?.distanceMeters)
        track.advance(fix(60, 30))
        assertEquals(point(60, 30), track.replanStart)
        track.completeReplan(null)
        assertEquals(true, track.replanFailed)
        track.advance(fix(65, 30).copy(elapsedMs = 17_999L))
        assertNull(track.replanStart)
        track.advance(fix(70, 30).copy(elapsedMs = 18_000L))
        assertEquals(point(70, 30), track.replanStart)
        track.advance(fix(75, 0).copy(elapsedMs = 19_000L))
        assertNull(track.replanStart)
        assertEquals(125L, track.remaining?.distanceMeters)
        track.advance(fix(80, 30).copy(elapsedMs = 20_000L))
        val replacement = plan.copy(points = listOf(point(80, 30), point(100, 30), point(100, 100)), distanceMeters = 90)
        track.completeReplan(replacement)
        track.advance(fix(100, 65).copy(elapsedMs = 21_000L))
        assertEquals(35L, track.remaining?.distanceMeters)
        assertEquals("B", track.remaining?.steps?.single()?.road)
        track.setPlan(null)
        track.advance(fix(100, 80))
        assertNull(track.remaining)
        assertNull(track.replanStart)
    }
}
