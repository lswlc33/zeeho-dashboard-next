package io.github.lswlc33.zeehowebnext

import kotlin.math.*

/** Provider is part of every success, failure and in-flight cache identity. */
internal data class CouiMapTileRequest(val provider: String, val z: Int, val x: Int, val y: Int, val dark: Boolean)
internal data class CouiMapTileCenter(val lat: Double, val lon: Double)
internal data class CouiMapTilePlacement(val request: CouiMapTileRequest, val left: Int, val top: Int, val width: Int, val height: Int)

internal object CouiMapTileGeometry {
    fun zoom(provider: String, zoom: Float): Int = zoom.roundToInt().coerceIn(if (provider == "amap2") 4 else 3, 18)

    /** Measured AMap Static REST alignment: an XYZ tile at z uses static-map zoom z - 1. */
    fun staticZoom(tileZoom: Int): Int? = (tileZoom - 1).takeIf { it in 3..17 }

    /** AMap Static REST scale=2 is one XYZ zoom higher; staticZoom compensates before drawing one tile. */
    fun center(z: Int, x: Int, y: Int): CouiMapTileCenter {
        val count = 2.0.pow(z)
        return CouiMapTileCenter(atan(sinh(PI * (1.0 - 2.0 * (y + 0.5) / count))) * 180.0 / PI,
            (x + 0.5) / count * 360.0 - 180.0)
    }

    /** Preview shares the same Mercator pixels as the interactive map; no 3x341 cover rescale. */
    fun viewport(provider: String, lat: Double, lon: Double, z: Int, width: Int, height: Int, dark: Boolean): List<CouiMapTilePlacement> {
        if (width <= 0 || height <= 0 || !lat.isFinite() || !lon.isFinite()) return emptyList()
        val n = 1 shl z
        val world = 256.0 * n
        val rad = lat.coerceIn(-85.05112878, 85.05112878) * PI / 180.0
        val ox = width / 2.0 - (lon + 180.0) / 360.0 * world
        val oy = height / 2.0 - (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * world
        return buildList {
            for (y in floor(-oy / 256).toInt()..floor((height - oy) / 256).toInt()) {
                if (y !in 0 until n) continue
                for (x in floor(-ox / 256).toInt()..floor((width - ox) / 256).toInt()) {
                    val l = (ox + x * 256).roundToInt(); val t = (oy + y * 256).roundToInt()
                    if (l >= width || t >= height || l + 256 <= 0 || t + 256 <= 0) continue
                    add(CouiMapTilePlacement(CouiMapTileRequest(provider, z, ((x % n) + n) % n, y, dark), l, t, 256, 256))
                }
            }
        }
    }
}
