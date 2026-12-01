package io.github.lswlc33.zeehowebnext

import kotlin.math.abs

/** Synthetic coordinates/timestamps only. Executes the actual production policy without Android. */
fun main() {
    val epoch = 1_700_000_000_000L
    fun row(lon: Double, ms: Long? = null, speed: String = "10", distance: String = "0", lat: Double = 8.0) =
        "$lon,$lat,$speed,${ms ?: ""},$distance"
    fun near(actual: Double?, expected: Double, message: String) {
        check(actual != null && abs(actual - expected) < 1e-7) { "$message: $actual vs $expected" }
    }
    val irregular = RideTrackPolicy.parse(listOf(row(12.0, epoch, "0", "0"),
        row(12.0001, epoch + 1_000, "10", "10"), row(12.0002, epoch + 10_000, "28", "100")).joinToString("&"))
    check(irregular.playable && irregular.durationMs == 10_000L)
    near(RideTrackPolicy.frame(irregular, epoch + 500)?.speedKmh, 5.0, "500 ms follows first 1-second interval")
    near(RideTrackPolicy.frame(irregular, epoch + 5_500)?.speedKmh, 19.0, "Uneven timestamp interpolation, not point count")
    near(RideTrackPolicy.frame(irregular, epoch)?.distanceMeters, 0.0, "Distance starts at zero")
    near(RideTrackPolicy.frame(irregular, epoch + 5_500)?.distanceMeters, 60.0, "Distance accumulates segment samples")
    val interpolated = checkNotNull(RideTrackPolicy.frame(irregular, epoch + 5_500))
    check(interpolated.interpolated == true)
    near(interpolated.dynamics.accelerationMps2, (18.0 / 3.6) / 9.0, "Interpolated acceleration follows bracketing speeds")
    near(interpolated.dynamics.decelerationMps2, 0.0, "Acceleration has zero deceleration")
    check(RideTrackPolicy.frame(irregular, epoch + 1_000)?.interpolated == false)
    // Sparse rendering uses the same endpoints; no inserted observations or altered timestamps.
    val sparse = RideTrackPolicy.parse(row(12.0, epoch, "0") + "&" + row(12.0002, epoch + 40_000, "72", lat = 8.0002))
    check(sparse.samples.size == 2 && sparse.timeline.size == 2 && sparse.durationMs == 40_000L)
    check(sparse.timeline.map { it.sample.timeMs } == listOf(epoch, epoch + 40_000))
    val sparseEdge = checkNotNull(RideTrackPolicy.speedEdge(sparse, sparse.geometry[0], sparse.geometry[1]))
    near(sparseEdge.startKmh, 0.0, "Gradient starts at the left endpoint speed")
    near(sparseEdge.endKmh, 72.0, "Gradient ends at the right endpoint speed")
    val sparseColors = RideTrackPolicy.speedColorStops(sparseEdge)
    check(sparseColors.map { it.second }.take(3) == listOf(220f, 140f, 55f))
    near(sparseColors[1].first.toDouble(), 33.0 / 72.0, "Sparse edge retains the green anchor")
    near(sparseColors[2].first.toDouble(), 66.0 / 72.0, "Sparse edge retains the yellow anchor")
    val fastColors = RideTrackPolicy.speedColorStops(RideTrackSpeedEdge(0.0, 125.0))
    check(fastColors.map { it.second } == listOf(220f, 140f, 55f, 0f, 0f))
    near(fastColors[3].first.toDouble(), 0.8, "Speed past 100 stays red from the crossing onward")
    val reverseColors = RideTrackPolicy.speedColorStops(RideTrackSpeedEdge(125.0, 0.0))
    check(reverseColors.map { it.second } == fastColors.map { it.second }.asReversed())
    check(reverseColors.zipWithNext().all { (a, b) -> a.first < b.first })
    check(RideTrackPolicy.speedColorStops(RideTrackSpeedEdge(50.0, 50.0)).let { it.size == 2 && it.first().second == it.last().second })
    check(RideTrackPolicy.speedColorHue(-12.0) == RideTrackPolicy.speedColorHue(0.0))
    check(RideTrackPolicy.speedColorHue(120.0) == RideTrackPolicy.speedColorHue(100.0))
    val sparseQuarter = checkNotNull(RideTrackPolicy.frame(sparse, epoch + 10_000))
    near(sparseQuarter.speedKmh, 18.0, "Sparse speeds interpolate at the real timestamp fraction")
    near(RideTrackPolicy.longitude(checkNotNull(sparseQuarter.x)), 12.00005, "Longitude follows the current Mercator frame")
    near(RideTrackPolicy.latitude(checkNotNull(sparseQuarter.y)),
        RideTrackPolicy.latitude(sparse.samples[0].y * 0.75 + sparse.samples[1].y * 0.25), "Latitude inversely projects the marker frame")
    val slowing = RideTrackPolicy.parse(row(12.0, epoch, "36") + "&" + row(12.0001, epoch + 5_000, "18"))
    for (time in listOf(epoch, epoch + 2_500, epoch + 5_000)) {
        near(RideTrackPolicy.frame(slowing, time)?.dynamics?.accelerationMps2, -1.0,
            "Braking stays negative at the first, interpolated and final frames")
    }
    near(RideTrackPolicy.frame(irregular, epoch)?.dynamics?.accelerationMps2, 10.0 / 3.6,
        "Initial forward difference keeps positive acceleration")
    val derived = RideTrackPolicy.parse(listOf(row(12.0, epoch, "", "0"), row(12.0001, epoch + 1_000, "", "10"), row(12.0002, epoch + 2_000, "", "10")).joinToString("&"))
    near(derived.samples[1].speedKmh, 36.0, "Distance/time derives a missing speed")
    check(derived.samples[1].speedSource == RideTrackSpeedSource.DERIVED)
    near(RideTrackPolicy.frame(derived, epoch + 1_500)?.speedKmh, 36.0, "Derived speed is available during playback")
    check(RideTrackPolicy.frame(irregular, epoch - 1)?.timeMs == epoch)
    check(RideTrackPolicy.frame(irregular, epoch + 99_000)?.timeMs == epoch + 10_000)
    check(RideTrackPolicy.seek(irregular, 0.55f) in epoch + 5_499..epoch + 5_501)
    check(RideTrackPolicy.seek(irregular, Float.NaN) == epoch)
    check(RideTrackPolicy.seek(irregular, 2f) == irregular.endMs)
    check(RideTrackPolicy.advance(epoch, 1_500_000_000, 2.0, irregular.endMs) == epoch + 3_000)
    check(RideTrackPolicy.advance(epoch, 1_500_000_000, 0.5, irregular.endMs) == epoch + 750)
    check(RideTrackPolicy.advance(epoch, -1, 1.0, irregular.endMs) == epoch)
    check(RideTrackPolicy.advance(epoch, Long.MAX_VALUE, 16.0, irregular.endMs) == irregular.endMs)
    check(RideTrackPolicy.advance(epoch, 1_000_000_000, Double.NaN, irregular.endMs) == epoch + 1_000)
    val allMissing = RideTrackPolicy.parse("12,8,10,,0&12.0001,8,20,1700000000,10")
    check(allMissing.samples.size == 2 && !allMissing.playable && allMissing.timeline.isEmpty())
    check(RideTrackPolicy.frame(allMissing, epoch) == null)
    val broken = RideTrackPolicy.parse(listOf(row(12.0, epoch), row(12.0001),
        row(12.0002, epoch + 10_000)).joinToString("&"))
    check(broken.samples.size == 3 && broken.timeline.size == 2 && broken.incomplete)
    check(RideTrackPolicy.frame(broken, epoch + 5_000)?.missing == true)
    check(RideTrackPolicy.frame(broken, epoch + 10_000)?.missing == false)
    check(RideTrackPolicy.frame(broken, epoch + 5_000)?.dynamics?.accelerationMps2 == null)
    check(broken.geometry.zipWithNext().all { (a, b) -> RideTrackPolicy.speedEdge(broken, a, b) == null })
    val resumedRoute = RideTrackPolicy.parse(listOf(row(12.0, epoch, "0"), row(12.0001, epoch + 600_000, "36"),
        row(12.0002, epoch + 605_000, "18")).joinToString("&"))
    check(RideTrackPolicy.speedEdge(resumedRoute, resumedRoute.geometry[0], resumedRoute.geometry[1]) == null)
    check(RideTrackPolicy.speedEdge(resumedRoute, resumedRoute.geometry[1], resumedRoute.geometry[2]) != null)
    near(RideTrackPolicy.frame(resumedRoute, epoch + 602_500)?.dynamics?.accelerationMps2, -1.0,
        "A previous gap does not erase the next valid interval")
    near(RideTrackPolicy.frame(resumedRoute, epoch + 605_000)?.dynamics?.accelerationMps2, -1.0,
        "Observed acceleration uses only the current valid interval")
    val duplicates = RideTrackPolicy.parse(listOf(row(12.0, epoch), row(12.0, epoch),
        row(12.0001, epoch), row(12.0002, epoch - 1), row(12.0003, epoch + 10_000)).joinToString("&"))
    check(duplicates.samples.size == 4 && duplicates.timeline.size == 2)
    check(duplicates.samples[1].timeMs == null && duplicates.samples[2].timeMs == null)
    check(RideTrackPolicy.frame(duplicates, epoch + 1)?.missing == true)
    val hugeGap = RideTrackPolicy.parse(row(12.0, epoch) + "&" + row(12.1, epoch + 600_000))
    check(hugeGap.playable && RideTrackPolicy.frame(hugeGap, epoch + 300_000)?.missing == true)
    val invalid = RideTrackPolicy.parse(listOf(row(12.0, epoch), "NaN,8,10,${epoch + 1_000},1",
        row(181.0, epoch + 2_000), row(13.0, epoch + 3_000), row(12.0001, epoch + 4_000, "-1", "-2")).joinToString("&"))
    check(invalid.samples.size == 2 && invalid.samples.last().gapBefore && invalid.incomplete)
    check(invalid.samples.last().speedKmh == null && invalid.samples.last().distanceMeters == null)
    check(RideTrackPolicy.frame(invalid, epoch + 2_000)?.missing == true)
    val unknown = RideTrackPolicy.parse(row(12.0, epoch, "", "10") + "&" + row(12.0001, epoch + 1_000, "20", "5"))
    check(RideTrackPolicy.frame(unknown, epoch + 500)?.speedKmh == null)
    check(RideTrackPolicy.speedEdge(unknown, unknown.geometry[0], unknown.geometry[1]) == null)
    check(RideTrackPolicy.frame(unknown, epoch + 500)?.dynamics?.accelerationMps2 == null)
    check(RideTrackPolicy.frame(hugeGap, epoch + 300_000)?.let { it.x == null && it.y == null && it.speedKmh == null } == true)
    check(RideTrackPolicy.speedEdge(hugeGap, hugeGap.geometry[0], hugeGap.geometry[1]) == null)
    check(RideTrackPolicy.speedEdge(allMissing, allMissing.geometry[0], allMissing.geometry[1]) == null)
    near(RideTrackPolicy.frame(unknown, epoch + 500)?.distanceMeters, 2.5, "Distance remains independent from missing speed")
    val dateLine = RideTrackPolicy.parse(row(179.9999, epoch) + "&" + row(-179.9999, epoch + 10_000))
    check(dateLine.samples.size == 2 && abs(dateLine.samples.last().x - dateLine.samples.first().x) < 0.000001)
    check(RideTrackPolicy.fit(dateLine, 1080, 600).zoom > 15)
    near(abs(RideTrackPolicy.longitude(checkNotNull(RideTrackPolicy.frame(dateLine, epoch + 5_000)?.x))),
        180.0, "Current-frame longitude wraps at the antimeridian")
    near(RideTrackPolicy.latitude(RideTrackPolicy.normY(-35.25)), -35.25, "Inverse Mercator preserves southern latitude")
    val long = RideTrackPolicy.parse((0 until 30_000).joinToString("&") { index ->
        row(12.0 + index * 0.000001, if (index == 15_000) null else epoch + index * 1_000L,
            (index % 40).toString(), if (index == 0) "0" else "1")
    })
    check(long.samples.size == 30_000 && long.timeline.size == 29_999)
    check(long.geometry.size <= RideTrackPolicy.MAX_GEOMETRY)
    check(long.geometry.first().sourceIndex == 0 && long.geometry.last().sourceIndex == 29_999)
    check(long.geometry.any { it.sourceIndex >= 15_000 && it.gapBefore })
    val reducedEdges = long.geometry.zipWithNext().filter { (a, b) -> b.sourceIndex > a.sourceIndex + 1 }
    check(reducedEdges.isNotEmpty())
    check(reducedEdges.all { (a, b) -> RideTrackPolicy.speedEdge(long, a, b) == null }) {
        "A reduced edge must not invent a smooth speed history over omitted observations"
    }
    val preservedEdges = long.geometry.zipWithNext().filter { (a, b) -> b.sourceIndex == a.sourceIndex + 1 && !b.gapBefore }
    check(preservedEdges.isNotEmpty() && preservedEdges.all { (a, b) -> RideTrackPolicy.speedEdge(long, a, b) != null })
    near(RideTrackPolicy.frame(long, epoch + 25_500_000)?.distanceMeters, 25_500.0, "Long track accumulates full path data")
    val limited = RideTrackPolicy.parse((0..RideTrackPolicy.MAX_ROWS).joinToString("&") { index -> row(12.0, epoch + index * 1_000L) })
    check(limited.truncated && limited.samples.size == RideTrackPolicy.MAX_ROWS)
    var cancelled = false
    try { RideTrackPolicy.parse((0..300).joinToString("&") { row(12.0, epoch + it * 1_000L) }) { throw InterruptedException("synthetic cancel") } }
    catch (_: InterruptedException) { cancelled = true }
    check(cancelled)
    val fit = RideTrackPolicy.fit(irregular, 1080, 600)
    val zoom = RideTrackPolicy.transform(fit, 1080, 600, 540.0, 300.0, 0.0, 0.0, 2.0)
    near(zoom.x, fit.x, "Centered zoom retains center")
    near(zoom.zoom, fit.zoom + 1.0, "Pinch doubles scale")
    val pan = RideTrackPolicy.transform(fit, 1080, 600, 540.0, 300.0, 100.0, 50.0, 1.0)
    near(pan.x, fit.x - 100.0 / fit.scale, "Horizontal pan uses screen pixels")
    near(pan.y, fit.y - 50.0 / fit.scale, "Vertical pan uses screen pixels")
    check(RideTrackPolicy.fit(irregular, 1080, 600) == fit)
    check(RideTrackPolicy.tiles(fit, 1080, 600).isNotEmpty())
    check(RideTrackPolicy.tiles(RideTrackViewport(1.1, 0.5, 1.0), 1080, 600).all { it.key.x in 0 until (1 shl it.key.z) })
    check(RideTrackPolicy.tiles(fit, 0, 0).isEmpty())
    // Synthetic normalized coordinates: a 256 px viewport aligned to one z3 tile.
    val aligned = RideTrackViewport(4.5 / 8, 4.5 / 8, 3.0)
    val oneKey = setOf(RideTrackTileKey(3, 4, 4))
    fun keys(view: RideTrackViewport) = RideTrackPolicy.tiles(view, 256, 256, maxZoom = 17, minZoom = 3)
        .map { it.key }.toSet()
    val alignedKeys = keys(aligned)
    check(alignedKeys == oneKey) { "Aligned viewport: expected 1 visible tile key, got ${alignedKeys.size}: $alignedKeys" }
    check(keys(aligned.copy(x = aligned.x + 0.25 / aligned.scale, y = aligned.y + 0.25 / aligned.scale)) == oneKey) {
        "A sub-pixel intersection must not request a tile rounded outside the viewport"
    }
    val onePixel = aligned.copy(x = aligned.x + 1 / aligned.scale, y = aligned.y + 1 / aligned.scale)
    check(keys(onePixel) == setOf(RideTrackTileKey(3, 4, 4), RideTrackTileKey(3, 5, 4),
        RideTrackTileKey(3, 4, 5), RideTrackTileKey(3, 5, 5))) { "Keep tiles with even one visible pixel" }
    check(keys(aligned.copy(x = 1.0)) == setOf(RideTrackTileKey(3, 7, 4), RideTrackTileKey(3, 0, 4))) {
        "Visible east/west tiles still wrap at the antimeridian"
    }
    println("COUI track policy: PASS (real millisecond clock, sparse endpoint interpolation, signed braking/acceleration, inverse-Mercator frame coordinates, seek/rates, missing/invalid/duplicate clocks, gaps, GPS outliers, unknown metrics, date line, conservative 30k geometry-only sampling, 100k cap, cancellation, viewport/tiles, 4 visible-tile boundary cases)")
}
