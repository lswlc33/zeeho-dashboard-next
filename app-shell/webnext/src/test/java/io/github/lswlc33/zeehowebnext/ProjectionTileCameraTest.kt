package io.github.lswlc33.zeehowebnext

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint as Point
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProjectionTileCameraTest {
    private val origin = Point(0.0, 0.0)
    private val anchor = Offset(816f, 497f)

    @Test
    fun rasterAndRouteShareTheSameAnchorAtStreetZoom() {
        val camera = ProjectionTileCamera.follow(origin, anchor, 18.2, 90.0, 1.5f)
        val tiles = camera.viewport(1280, 720, true)
        val center = tiles.single { it.request.x == 131072 && it.request.y == 131072 }
        assertEquals(anchor, Offset(center.left, center.top))
        assertTrue(tiles.all { it.request.z == 18 && it.request.dark && it.request.provider == CouiMapProvider.AMAP })
        val east = camera.pixel(Point(0.0, 360.0 / 262144))
        assertEquals(anchor.x, east.x, 0.01f)
        assertEquals(anchor.y - center.size, east.y, 0.01f)
    }

    @Test
    fun rotatedOffCenterViewportsHaveNoMissingCorners() {
        for (angle in listOf(0.0, 33.0, 90.0, 135.0, 198.0, 275.0, 359.0)) {
            val tiles = ProjectionTileCamera.follow(origin, anchor, 16.3, angle, 1f).viewport(1280, 720, false)
            val c = cos(angle * PI / 180)
            val s = sin(angle * PI / 180)
            for (x in 0..1279 step 11) for (y in 0..719 step 11) {
                val u = anchor.x + (x - anchor.x) * c - (y - anchor.y) * s
                val v = anchor.y + (x - anchor.x) * s + (y - anchor.y) * c
                assertTrue(tiles.any { u >= it.left && u <= it.left + it.size && v >= it.top && v <= it.top + it.size })
            }
        }
    }

    @Test
    fun pinchAndRotationKeepTheSelectedPointUnderTheFingers() {
        val camera = ProjectionTileCamera.follow(origin, anchor, 16.3, 310.0, 2f)
        val point = Point(0.001, -0.001)
        val focus = camera.pixel(point)
        val pan = Offset(38f, -12f)
        val next = camera.transform(focus, pan, 2f, -60f)
        assertEquals(10.0, next.heading)
        assertEquals(17.3, next.zoom, 0.00001)
        assertTrue((next.pixel(point) - focus - pan).getDistance() < 0.01f)
    }

    @Test
    fun fitBarsAreIgnoredAndPinchFocusSurvivesScaling() {
        val camera = ProjectionTileCamera.follow(origin, anchor, 18.2, 15.0, 1f)
        val view = IntSize(640, 640)
        assertNull(camera.transformPreview(view, 1280, 720, Offset(320f, 100f), Offset.Zero, 1f, 10f))
        val pin = Point(0.0003, -0.0006)
        val focus = camera.pixel(pin) * 0.5f + Offset(0f, 140f)
        val next = assertNotNull(camera.transformPreview(view, 1280, 720, focus, Offset(10f, 5f), 1.25f, 25f))
        assertEquals(350.0, next.heading)
        assertTrue((next.pixel(pin) - camera.pixel(pin) - Offset(20f, 10f)).getDistance() < 0.01f)
        assertTrue((next.pixel(assertNotNull(next.placeTarget)) - anchor).getDistance() < 0.01f)
        assertEquals(camera.placeTarget, camera.transform(anchor, Offset.Zero, 1f, 90f).placeTarget)
        assertNull(camera.copy(zoom = 13.0).placeTarget)
    }

    @Test
    fun horizontalLabelAvoidsCardsOtherLabelsAndCompass() {
        val hud = ProjectionHudLayout(1280f, 720f)
        val layout = ProjectionLabelLayout(1280f, 720f, hud.scale, hud, anchor, null, false)
        assertNull(layout.place(Offset(100f, 60f), 90f, 25f, 7f, true))
        assertNull(layout.place(anchor, 90f, 25f, 7f, true))
        val pin = Offset(680f, 130f)
        val box = assertNotNull(layout.place(pin, 100f, 25f, 7f, true))
        assertEquals(pin.y, box.center.y)
        assertNull(layout.place(box.center, 100f, 25f, 7f, true))
    }

    @Test
    fun overviewContainsTheWholeRouteAndBothMarkersWithinFreeSpace() {
        val area = Rect(600f, 100f, 1100f, 655f)
        val route = listOf(Point(-0.01, 0.02), Point(0.04, 0.03), Point(0.06, 0.01))
        val finish = Point(0.02, -0.01)
        val camera = ProjectionTileCamera.overview(origin, route, finish, area, 18.2, 1.6f)
        for (point in route + origin + finish) assertTrue(camera.pixel(point) in area.inflate(0.01f))
        assertEquals(0.0, camera.heading)
    }
}
