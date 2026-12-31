package io.github.lswlc33.zeehowebnext

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint as Point
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.sinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

// GCJ-02 raster and route coordinates share normalized Web Mercator. Keep world offsets
// in doubles until subtracting the camera target, especially at street zoom.
private fun Point.mapX() = (longitude + 180.0) / 360.0
private fun Point.mapY() = (1.0 - asinh(tan(latitude.coerceIn(-85.05112878, 85.05112878) * PI / 180)) / PI) / 2

internal data class ProjectionTileCamera(
    private val x: Double, private val y: Double,
    val anchor: Offset, val zoom: Double, val heading: Double, private val pixelRatio: Float,
) {
    private val world = 256.0 * pixelRatio * 2.0.pow(zoom)
    private val c = cos(heading * PI / 180)
    private val s = sin(heading * PI / 180)

    // This is the geographic pivot, not the display center. Heading changes alone never move it.
    val placeTarget: Point? get() = if (zoom < 14.0) null else Point(
        atan(sinh(PI * (1.0 - 2.0 * y))) * 180.0 / PI, x * 360.0 - 180.0,
    )

    fun pixel(point: Point): Offset {
        val dx = (point.mapX() - x) * world
        val dy = (point.mapY() - y) * world
        return anchor + Offset((dx * c + dy * s).toFloat(), (dy * c - dx * s).toFloat())
    }

    private fun dx(p: Offset) = ((p.x - anchor.x) * c - (p.y - anchor.y) * s) / world
    private fun dy(p: Offset) = ((p.x - anchor.x) * s + (p.y - anchor.y) * c) / world

    fun transform(focus: Offset, pan: Offset, factor: Float, rotation: Float): ProjectionTileCamera {
        val next = copy(zoom = (zoom + log2(factor.toDouble())).coerceIn(3.0, 20.0),
            heading = (heading - rotation + 360.0) % 360.0)
        return next.copy(x = (x + dx(focus) - next.dx(focus + pan)).coerceIn(0.0, 1.0),
            y = (y + dy(focus) - next.dy(focus + pan)).coerceIn(0.0, 1.0))
    }

    // The phone displays a centered ContentScale.Fit copy of the instrument frame.
    fun transformPreview(preview: IntSize, width: Int, height: Int, focus: Offset, pan: Offset,
                         factor: Float, rotation: Float): ProjectionTileCamera? {
        val fit = minOf(preview.width.toFloat() / width, preview.height.toFloat() / height)
        val inset = Offset((preview.width - width * fit) / 2f, (preview.height - height * fit) / 2f)
        val local = (focus - inset) / fit
        if (local.x !in 0f..width.toFloat() || local.y !in 0f..height.toFloat()) return null
        return transform(local, pan / fit, factor, rotation)
    }

    // The canvas rotates around the marker, not the screen center. Invert all four
    // corners so even a non-centered, landscape follow view has complete coverage.
    fun viewport(width: Int, height: Int, dark: Boolean): List<ProjectionTile> {
        val z = floor(zoom).toInt().coerceIn(3, 18)
        val n = 1 shl z
        val edge = world / n
        val corners = listOf(Offset.Zero, Offset(width.toFloat(), 0f), Offset(0f, height.toFloat()),
            Offset(width.toFloat(), height.toFloat()))
        val center = Offset(width / 2f, height / 2f)
        val radius = edge * (abs(c) + abs(s)) / 2
        return buildList {
            for (i in floor((x + corners.minOf(::dx)) * n).toInt()..floor((x + corners.maxOf(::dx)) * n).toInt()) {
                for (j in floor((y + corners.minOf(::dy)) * n).toInt()..floor((y + corners.maxOf(::dy)) * n).toInt()) {
                    if (j !in 0 until n) continue
                    val left = (i - x * n) * edge
                    val top = (j - y * n) * edge
                    val cx = left + edge / 2
                    val cy = top + edge / 2
                    val px = anchor.x + cx * c + cy * s
                    val py = anchor.y + cy * c - cx * s
                    if (px < -radius || px > width + radius || py < -radius || py > height + radius) continue
                    val request = CouiMapTileRequest(CouiMapProvider.AMAP, z, Math.floorMod(i, n), j, dark)
                    add(ProjectionTile(request, anchor.x + left.toFloat(), anchor.y + top.toFloat(), edge.toFloat()))
                }
            }
        }.sortedBy {
            val u = it.left + it.size / 2 - anchor.x - dx(center) * world
            val v = it.top + it.size / 2 - anchor.y - dy(center) * world
            u * u + v * v
        }
    }

    companion object {
        fun follow(origin: Point, anchor: Offset, zoom: Double, heading: Double, pixelRatio: Float) =
            ProjectionTileCamera(origin.mapX(), origin.mapY(), anchor, zoom, heading, pixelRatio)

        fun overview(origin: Point, route: List<Point>, destination: Point?, area: Rect, zoom: Double, pixelRatio: Float): ProjectionTileCamera {
            if (route.size < 2) return follow(origin, area.center, zoom - 4.0, 0.0, pixelRatio)
            var west = origin.mapX()
            var east = west
            var north = origin.mapY()
            var south = north
            fun include(point: Point) {
                val u = point.mapX()
                val v = point.mapY()
                west = minOf(west, u)
                east = maxOf(east, u)
                north = minOf(north, v)
                south = maxOf(south, v)
            }
            route.forEach(::include)
            destination?.let(::include)
            val fit = minOf(area.width.coerceAtLeast(1f) / (east - west), area.height.coerceAtLeast(1f) / (south - north))
            return ProjectionTileCamera((west + east) / 2, (north + south) / 2, area.center,
                log2(fit / (256 * pixelRatio)).coerceIn(3.0, 18.2), 0.0, pixelRatio)
        }
    }
}

internal data class ProjectionTile(val request: CouiMapTileRequest, val left: Float, val top: Float, val size: Float)
