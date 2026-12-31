package io.github.lswlc33.zeehowebnext

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout
import io.github.lswlc33.zeehocoui.ui.ProjectionPlaceKind as Kind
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
        assertEquals(pin.y - PIN_HEIGHT * hud.scale / 2, box.center.y)
        assertTrue(box.left > pin.x + PIN_HALF_WIDTH * hud.scale)
        assertNull(layout.place(pin + Offset(-8f, 0f), 40f, 25f, 3f, true))
        assertNull(layout.place(Offset(640f, 30f), 40f, 25f, 3f, true))
        assertNull(layout.place(Offset(250f, hud.inset + hud.guidanceHeight + 8f), 40f, 25f, 3f, true))
        assertNull(layout.place(box.center, 100f, 25f, 7f, true))
    }

    @Test
    fun categoriesUseProviderMetadataAndKeepUnknownPointsGeneric() {
        val examples = mapOf(
            "011100" to Kind.Charging, "150904" to Kind.Parking, "090101" to Kind.Hospital,
            "141201" to Kind.School, "120302" to Kind.Residential, "120201" to Kind.Building,
            "050100" to Kind.Food, "060100" to Kind.Shop, "" to Kind.Other,
        )
        for ((code, kind) in examples) assertEquals(kind, projectionPlaceKind(code, ""))
        assertEquals(Kind.Charging, projectionPlaceKind("", "汽车服务;充电站"))
        assertEquals(Kind.Other, projectionPlaceKind("990000", "未分类"))
        assertTrue(Kind.Parking.priority > Kind.Building.priority && Kind.Building.priority > Kind.Shop.priority)
    }

    @Test
    fun nightStreetsStandOutAndKeepAlpha() {
        val street = projectionNightColor(0x7FFFFFFF)
        val block = projectionNightColor(0x7FF0F0F0)
        assertEquals(0x7F, street ushr 24)
        assertTrue((street and 255) > (block and 255) + 20)
        assertTrue((block and 255) > (block ushr 16 and 255))
        assertTrue(projectionNightColor(0x7FC1DEB0) != projectionNightColor(0x7FB0D2F8))
    }

    @Test
    fun compactCardsLeaveTheOverviewAndTouchControlsClear() {
        val hud = ProjectionHudLayout(1024f, 480f, 48f)
        assertEquals(348.16f, hud.cardWidth, 0.01f)
        assertEquals(147.2f, hud.guidanceHeight, 0.01f)
        assertTrue(hud.leadingSize >= 48f && hud.buttonSize >= 48f)
        assertTrue(hud.overviewArea.left > hud.inset + hud.cardWidth)
        assertTrue(hud.overviewArea.right < 1024f - hud.inset - hud.controlWidth)
        val portrait = ProjectionHudLayout(480f, 1024f, 48f)
        assertEquals(portrait.scale, portrait.cardScale)
        assertEquals(480f * 0.67f, portrait.cardWidth)
    }

    @Test
    fun rotatedRoadLabelsUseStraightVisibleSpansAndReserveTheirBounds() {
        fun layout() = ProjectionLabelLayout(800f, 480f, 1f, null, Offset.Zero, null, false)
        val target = Offset(400f, 240f)
        val samples = (0..12).map { Offset(340f + it * 10f, 180f + it * 10f) }
        for (line in listOf(samples, samples.reversed())) {
            val layout = layout()
            val label = assertNotNull(layout.placeRoad(line, target, 100f, 20f, 17f))
            assertEquals(45f, label.angle, 0.01f)
            assertNull(layout.place(label.center, 40f, 16f, 3f, true))
        }
        val bend = listOf(target, target, target + Offset(70f, 0f), target + Offset(70f, 70f))
        assertNull(layout().placeRoad(bend, target, 100f, 20f, 17f))
        assertNull(layout().placeRoad(listOf(Offset(-200f, -50f), Offset(900f, -50f)), target, 100f, 20f, 17f))
        val vertical = listOf(Offset(400f, 900f), Offset(400f, -500f))
        val label = assertNotNull(layout().placeRoad(vertical, target, 100f, 20f, 17f))
        assertEquals(90f, kotlin.math.abs(label.angle), 0.01f)
        assertTrue(kotlin.math.abs(label.center.x - target.x) >= 27f)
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
