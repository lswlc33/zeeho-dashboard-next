package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.abs

/** Synthetic tracks and request keys; executes production policy without Android, network or Gradle. */
fun main() = runBlocking {
    val epoch = 1_700_000_000_000L
    val track = RideTrackPolicy.parse((0..4).joinToString("&") { index ->
        "${12.0 + index * 0.0075},8,80,${epoch + index * 30_000L},100"
    })
    check(track.playable && track.samples.size == 5)
    val width = 960
    val height = 540
    val bounds = checkNotNull(RideTrackPolicy.bounds(track))
    val overview = RideTrackPolicy.fit(track, width, height)
    val first = checkNotNull(RideTrackPolicy.frame(track, epoch))
    check(RideTrackPolicy.follow(overview, bounds, first, width, height, true) == overview) {
        "A full-route overview must stay stable during playback"
    }
    val slightZoom = RideTrackPolicy.transform(overview, width, height, 480.0, 270.0, 0.0, 0.0, 1.1)
    check(RideTrackPolicy.follow(slightZoom, bounds, first, width, height, true) == slightZoom) {
        "A slightly enlarged route that still fits the visible map must not follow prematurely"
    }
    val zoomed = overview.copy(zoom = overview.zoom + 2.0)
    val atQuarter = checkNotNull(RideTrackPolicy.frame(track, epoch + 30_000))
    val followed = RideTrackPolicy.follow(zoomed, bounds, atQuarter, width, height, true)
    check(followed.zoom == zoomed.zoom && followed.x == atQuarter.x && followed.y == atQuarter.y)
    check(followed != zoomed) { "A zoomed route must follow its playback point" }
    var moving = zoomed
    repeat(121) { second ->
        val frame = checkNotNull(RideTrackPolicy.frame(track, epoch + second * 1_000L))
        moving = RideTrackPolicy.follow(moving, bounds, frame, width, height, true)
        check(moving.zoom == zoomed.zoom && moving.x == frame.x && moving.y == frame.y) {
            "Continuous follow must retain zoom and centre the current frame"
        }
    }
    val dragged = RideTrackPolicy.transform(followed, width, height, 480.0, 270.0, 150.0, -70.0, 1.0)
    check(RideTrackPolicy.follow(dragged, bounds, first, width, height, false) == dragged) {
        "Manual interaction or paused playback must retain the user's viewport"
    }
    check(RideTrackPolicy.follow(dragged, bounds, first, width, height, true).zoom == dragged.zoom)
    check(RideTrackPolicy.follow(zoomed, bounds, null, width, height, true) == zoomed)
    check(RideTrackPolicy.follow(zoomed, bounds, first.copy(x = null, y = null), width, height, true) == zoomed)
    check(RideTrackPolicy.follow(zoomed, bounds, first.copy(x = Double.NaN), width, height, true) == zoomed)
    check(RideTrackPolicy.follow(zoomed, bounds, first, 0, height, true) == zoomed)
    check(RideTrackPolicy.follow(zoomed, null, first, width, height, true) == zoomed)
    val dateLine = RideTrackPolicy.parse("179.99,8,40,$epoch,0&-179.99,8,40,${epoch + 120_000},100")
    val dateBounds = checkNotNull(RideTrackPolicy.bounds(dateLine))
    val dateFrame = checkNotNull(RideTrackPolicy.frame(dateLine, dateLine.endMs))
    val dateView = RideTrackPolicy.fit(dateLine, width, height).copy(zoom = 19.0)
    val dateFollow = RideTrackPolicy.follow(dateView, dateBounds, dateFrame, width, height, true)
    check(dateFollow.x == dateFrame.x && dateFollow.zoom == 19.0 && abs(dateFollow.x - dateView.x) < 0.01) {
        "Date-line follow must preserve unwrapped coordinates rather than jumping a world"
    }

    withTimeout(5_000) {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val framesEmitted = CompletableDeferred<Unit>()
        val completed = mutableListOf<Int>()
        var cancelledLoads = 0
        val frames = flow {
            emit(setOf(0))
            entered.await()
            repeat(120) { emit(setOf(it + 1)) }
            framesEmitted.complete(Unit)
        }
        val job = launch {
            RideTrackPolicy.collectTileRequests(frames) { keys ->
                var finished = false
                try {
                    if (keys.single() == 0) {
                        entered.complete(Unit)
                        release.await()
                    }
                    completed += keys.single()
                    finished = true
                } finally {
                    if (!finished) cancelledLoads++
                }
            }
        }
        framesEmitted.await()
        check(completed.isEmpty()) { "The initial IO batch must remain in flight during 120 view changes" }
        release.complete(Unit)
        job.join()
        check(completed == listOf(0, 120) && cancelledLoads == 0) {
            "Finish in-flight IO and coalesce to the latest viewport: $completed, cancelled=$cancelledLoads"
        }
    }
    withTimeout(5_000) {
        val entered = CompletableDeferred<Unit>()
        var cancelled = false
        val session = launch {
            RideTrackPolicy.collectTileRequests(flowOf(setOf(1))) {
                try {
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        entered.await()
        session.cancelAndJoin()
        check(cancelled) { "Leaving the track session must still cancel in-flight IO" }
    }
    println("COUI playback acceptance policy: PASS (overview, follow, gesture suspension, gaps, date line, 120-frame IO coalescing, session cancellation; synthetic offline)")
}
