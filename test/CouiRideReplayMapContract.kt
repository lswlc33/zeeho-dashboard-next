package io.github.lswlc33.zeehocoui.ui

/**
 * Behavioural contract for replay publication on the ride-track page.
 *
 * The playback clock advances on every display frame (cursor stays time-accurate), while the map and
 * the metric rows are published at most once per [RideTrackPolicy.PUBLISH_BUDGET_NANOS]. The old
 * code published every frame, and on iOS each publication rebuilt a full map snapshot, which is what
 * made the replay map stutter and ignore pinch input. Synthetic input only; no device, no MapKit.
 */

private fun expect(ok: Boolean, message: String) {
    if (!ok) error("FAILED: " + message)
}

private class PublishRun(
    val published: Int,
    val firstPublishNanos: Long,
    val lastPublishNanos: Long,
    val minGapNanos: Long,
    val monotonic: Boolean,
    val finalCursorMs: Long,
    val maxCursorMs: Long,
)

/** Replays the production loop shape: sample the clock every frame, publish only when due. */
private fun runStream(
    frameStepNanos: Long,
    durationNanos: Long,
    rate: Double = 1.0,
    startMs: Long = 0L,
    endMs: Long = 600_000L,
): PublishRun {
    var lastPublished = 0L
    var published = 0
    var firstPublish = -1L
    var minGap = Long.MAX_VALUE
    var monotonic = true
    var finalCursor = startMs
    var maxCursor = startMs
    var previousCursor = startMs
    var t = 0L
    while (true) {
        t += frameStepNanos
        if (t > durationNanos) break
        if (!RideTrackPolicy.publishDue(t, lastPublished)) continue
        if (lastPublished != 0L) minGap = minOf(minGap, t - lastPublished)
        if (firstPublish < 0L) firstPublish = t
        lastPublished = t
        published++
        finalCursor = RideTrackPolicy.advance(startMs, t, rate, endMs)
        if (finalCursor < previousCursor) monotonic = false
        previousCursor = finalCursor
        maxCursor = maxOf(maxCursor, finalCursor)
    }
    return PublishRun(published, firstPublish, lastPublished, if (published < 2) Long.MAX_VALUE else minGap,
        monotonic, finalCursor, maxCursor)
}

private fun checkTripSelection() {
    val t = 1_700_000_000_000L
    val track = RideTrackPolicy.parse(listOf(
        "1,1,8,$t", "1.0001,1,12,${t + 10_000}", "bad,1,20,${t + 15_000}",
        "1.0002,1,22,${t + 20_000}", "1.01,1,30,${t + 320_001}",
    ).joinToString("&"))
    expect(RideTrackPolicy.replayTime(track, null) == t, "no selection starts at the first timed observation")
    expect(RideTrackPolicy.selectedFrame(track, null) == null, "no preview pin before selection")
    for (time in listOf(t - 1, track.endMs + 1)) {
        expect(RideTrackPolicy.selectedFrame(track, time) == null, "no preview pin outside the route")
        expect(RideTrackPolicy.replayTime(track, time) == time.coerceIn(t, track.endMs), "playback clamps to the route")
    }
    val selected = RideTrackPolicy.selectedFrame(track, t + 5_000)
    expect(selected?.interpolated == true && selected.speedKmh == 10.0, "continuous timestamps allow a preview")
    for (time in listOf(t + 15_000, t + 30_000)) {
        expect(RideTrackPolicy.selectedFrame(track, time) == null, "neither invalid GPS nor a long gap gets a pin")
        expect(RideTrackPolicy.replayTime(track, time) == time, "the shared clock never snaps across a gap")
        expect(RideTrackPolicy.frame(track, time)?.missing == true, "playback also hides the marker")
    }
    expect(RideTrackPolicy.selectedFrame(track, t + 20_000)?.speedKmh == 22.0, "valid observations resume after a gap")
}

fun main() {
    checkTripSelection()
    // 1. Budget boundary: one publication per budget, never faster.
    expect(!RideTrackPolicy.publishDue(0L, 0L), "the playback start itself publishes nothing")
    expect(!RideTrackPolicy.publishDue(31_999_999L, 0L), "31.99 ms is still inside the budget")
    expect(RideTrackPolicy.publishDue(32_000_000L, 0L), "32 ms reaches the budget")
    expect(!RideTrackPolicy.publishDue(5_000_000L, 40_000_000L), "a clock that went backwards publishes nothing")

    // 2. 120 Hz display, 60 s of track: bounded to ~31 publications per second, not 120.
    val hz120 = runStream(8_333_333L, 60_000_000_000L, endMs = 60_000L)
    expect(hz120.published in 1_780..1_820, "120 Hz publishes about duration/budget, got " + hz120.published)
    expect(hz120.published <= 1_876, "120 Hz must not exceed 32 publications per second, got " + hz120.published)
    expect(hz120.minGapNanos >= RideTrackPolicy.PUBLISH_BUDGET_NANOS, "published frames keep the budget apart")
    expect(hz120.firstPublishNanos < 40_000_000L, "the first publication is not delayed past one budget")
    expect(hz120.monotonic, "the cursor never moves backwards while publishing")

    // 3. 60 Hz display: same bounded publication rate, so a different refresh rate cannot change the load.
    val hz60 = runStream(16_666_667L, 60_000_000_000L, endMs = 60_000L)
    expect(kotlin.math.abs(hz60.published - hz120.published) <= 5, "publication count is independent of the display rate")
    expect(hz60.minGapNanos >= RideTrackPolicy.PUBLISH_BUDGET_NANOS, "60 Hz also keeps the budget between publications")

    // 4. The clock stays time-based: the cursor tracks wall time, not the published frame count.
    val exact = RideTrackPolicy.advance(1_000L, 5_000_000_000L, 1.0, 600_000L)
    expect(exact == 6_000L, "5 s at 1x advances the cursor by exactly 5 s, got " + exact)
    expect(hz60.finalCursorMs >= 60_000L - 34L,
        "the last publication still lands within one budget of the end, got " + hz60.finalCursorMs +
            " of " + hz60.published + " publications")
    expect(hz60.finalCursorMs <= 60_000L, "publication never passes the track end, got " + hz60.finalCursorMs)

    // 5. A fast rate publishes at the same cadence and still clamps to the track end.
    val fast = runStream(8_333_333L, 10_000_000_000L, rate = 16.0, endMs = 60_000L)
    expect(fast.published in 290..310, "16x keeps the same publication cadence, got " + fast.published)
    expect(fast.maxCursorMs == 60_000L, "16x clamps to the track end instead of overshooting")
    expect(fast.minGapNanos >= RideTrackPolicy.PUBLISH_BUDGET_NANOS, "rate does not shrink the publication budget")

    println("PASS ride selection, gap-safe preview and replay map publication: 32 ms budget, 120 Hz bounded to ~31 publishes/s, 60 Hz identical," +
        " time-accurate cursor, 16x clamped; synthetic offline, no MapKit/device")
}
