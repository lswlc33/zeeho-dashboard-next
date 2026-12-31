package io.github.lswlc33.zeehowebnext

/** Synthetic route only. Runs the production seek camera policy without Android, network or a device. */
fun main() {
    val epoch = 1_700_000_000_000L
    val track = RideTrackPolicy.parse((0..4).joinToString("&") { index ->
        "${12.0 + index * 0.0075},8,80,${epoch + index * 30_000L},100"
    })
    val width = 960
    val height = 540
    val overview = RideTrackPolicy.fit(track, width, height)
    val bounds = checkNotNull(RideTrackPolicy.bounds(track))
    val zoomed = overview.copy(zoom = overview.zoom + 2.0)
    var view = RideTrackPolicy.transform(zoomed, width, height, 480.0, 270.0, 150.0, -70.0, 1.0)
    // Every drag update, including backwards motion, takes effect before any release callback.
    for (progress in listOf(0.1f, 0.25f, 0.55f, 0.9f, 0.4f, 1f, 0f)) {
        val time = RideTrackPolicy.seek(track, progress)
        val frame = checkNotNull(RideTrackPolicy.frame(track, time))
        val previous = view
        view = RideTrackFollowPolicy.onSeek(view, frame, width, height)
        check(view.x == frame.x && view.y == frame.y && view.zoom == previous.zoom) {
            "Each seek update must centre its current frame and retain the chosen zoom: $progress"
        }
    }
    val first = checkNotNull(RideTrackPolicy.frame(track, epoch))
    val overviewSeek = RideTrackFollowPolicy.onSeek(overview, first, width, height)
    check(overviewSeek.x == first.x && overviewSeek.y == first.y && overviewSeek.zoom == overview.zoom) {
        "Explicit seek follows even when the route fits; a panned overview must not hide the cursor"
    }
    check(RideTrackPolicy.follow(overview, bounds, first, width, height, true) == overview) {
        "Automatic playback must retain its stable full-route overview"
    }
    val dragged = RideTrackPolicy.transform(view, width, height, 480.0, 270.0, 120.0, 60.0, 1.0)
    check(dragged != view && RideTrackPolicy.follow(dragged, bounds, first, width, height, false) == dragged) {
        "After seek, paused manual map movement must remain free"
    }
    check(RideTrackFollowPolicy.onSeek(dragged, first, width, height).x == first.x) {
        "The next explicit seek must reacquire follow after paused map movement"
    }
    val gapTrack = RideTrackPolicy.parse("12,8,40,$epoch,0&12.0001,8,40,,10&12.0002,8,40,${epoch + 10_000},10")
    val missing = checkNotNull(RideTrackPolicy.frame(gapTrack, epoch + 5_000))
    check(missing.missing && RideTrackFollowPolicy.onSeek(dragged, missing, width, height) == dragged)
    check(RideTrackFollowPolicy.onSeek(dragged, null, width, height) == dragged)
    check(RideTrackFollowPolicy.onSeek(dragged, first.copy(x = Double.NaN), width, height) == dragged)
    check(RideTrackFollowPolicy.onSeek(dragged, first.copy(y = Double.POSITIVE_INFINITY), width, height) == dragged)
    check(RideTrackFollowPolicy.onSeek(dragged, first, 0, height) == dragged)
    check(RideTrackFollowPolicy.onSeek(dragged, first, width, 0) == dragged)
    val dateLine = RideTrackPolicy.parse("179.99,8,40,$epoch,0&-179.99,8,40,${epoch + 120_000},100")
    val dateFrame = checkNotNull(RideTrackPolicy.frame(dateLine, dateLine.endMs))
    val dateView = RideTrackPolicy.fit(dateLine, width, height).copy(zoom = 19.0)
    val dateSeek = RideTrackFollowPolicy.onSeek(dateView, dateFrame, width, height)
    check(dateSeek.x == dateFrame.x && dateSeek.x > 1.0 && dateSeek.zoom == 19.0) {
        "Seek keeps date-line coordinates unwrapped rather than jumping around the world"
    }
    println("COUI seek camera policy: PASS (7 in-drag updates, reverse seek, paused pan/reacquire, overview, missing/invalid frames, zero layout, date line; synthetic offline)")
}
