package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.battery.CouiCurvePoint

/** Drawing-only pixel-column reduction. Call per already-separated run so gaps cannot be bridged. */
internal fun canvasMinMaxDecimate(points: List<CouiCurvePoint>, pixelColumns: Int): List<CouiCurvePoint> {
    if (points.size <= pixelColumns.coerceAtLeast(1) * 2 || pixelColumns <= 0) return points
    val firstX = points.first().x
    val span = points.last().x - firstX
    if (!span.isFinite() || span <= 0.0) return points
    val result = ArrayList<CouiCurvePoint>(pixelColumns * 2 + 2)
    var start = 0
    while (start < points.size) {
        val bucket = (((points[start].x - firstX) / span) * pixelColumns).toInt().coerceIn(0, pixelColumns - 1)
        var end = start + 1
        while (end < points.size && (((points[end].x - firstX) / span) * pixelColumns).toInt().coerceIn(0, pixelColumns - 1) == bucket) end++
        var minimum = start
        var maximum = start
        for (index in start + 1 until end) {
            if (points[index].y < points[minimum].y) minimum = index
            if (points[index].y > points[maximum].y) maximum = index
        }
        val chosen = listOf(start, minimum, maximum, end - 1).distinct().sorted()
        chosen.forEach { index -> if (result.lastOrNull() != points[index]) result += points[index] }
        start = end
    }
    return result
}
