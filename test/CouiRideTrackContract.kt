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
    check(RideTrackPolicy.frame(irregular, epoch + 5_500)?.interpolated == true)
    check(RideTrackPolicy.frame(irregular, epoch + 1_000)?.interpolated == false)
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
    near(RideTrackPolicy.frame(unknown, epoch + 500)?.distanceMeters, 2.5, "Distance remains independent from missing speed")
    val dateLine = RideTrackPolicy.parse(row(179.9999, epoch) + "&" + row(-179.9999, epoch + 10_000))
    check(dateLine.samples.size == 2 && abs(dateLine.samples.last().x - dateLine.samples.first().x) < 0.000001)
    check(RideTrackPolicy.fit(dateLine, 1080, 600).zoom > 15)
    val long = RideTrackPolicy.parse((0 until 30_000).joinToString("&") { index ->
        row(12.0 + index * 0.000001, if (index == 15_000) null else epoch + index * 1_000L,
            (index % 40).toString(), if (index == 0) "0" else "1")
    })
    check(long.samples.size == 30_000 && long.timeline.size == 29_999)
    check(long.geometry.size <= RideTrackPolicy.MAX_GEOMETRY)
    check(long.geometry.first().sourceIndex == 0 && long.geometry.last().sourceIndex == 29_999)
    check(long.geometry.any { it.sourceIndex >= 15_000 && it.gapBefore })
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
    println("COUI track policy: PASS (real millisecond clock, seek/rates, missing/invalid/duplicate clocks, gaps, GPS outliers, unknown metrics, date line, 30k geometry-only sampling, 100k cap, cancellation, viewport/tiles, 4 visible-tile boundary cases)")
}
