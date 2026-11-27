package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Slop-respecting native gestures. A new touch cancels inertia; pinch/rejected gestures never fling. */
internal suspend fun PointerInputScope.couiMapGestures(transform: (Offset, Offset, Float) -> Unit) = coroutineScope {
    var fling: Job? = null
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        fling?.cancel()
        val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
        var dragged = false
        var cancelled = false
        var multiple = false
        var pan = Offset.Zero
        var zoom = 1f
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) { cancelled = true; break }
            if (event.changes.count { it.pressed } > 1) multiple = true
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change != null) velocity.addPosition(change.uptimeMillis, change.position)
            val delta = event.calculatePan()
            val factor = event.calculateZoom()
            if (!dragged) {
                pan += delta
                zoom *= factor
                dragged = pan.getDistance() > viewConfiguration.touchSlop ||
                    abs(1f - zoom) * event.calculateCentroidSize(useCurrent = false) > viewConfiguration.touchSlop
            }
            if (dragged) {
                val anchor = event.calculateCentroid(useCurrent = false)
                if (anchor != Offset.Unspecified && (delta != Offset.Zero || factor != 1f)) transform(anchor, delta, factor)
                event.changes.forEach { if (it.pressed) it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (dragged && !cancelled && !multiple) {
            val speed = velocity.calculateVelocity()
            var vx = speed.x.coerceIn(-8000f, 8000f)
            var vy = speed.y.coerceIn(-8000f, 8000f)
            if (vx * vx + vy * vy > 120f * 120f) fling = launch {
                var previous = withFrameNanos { it }
                while (vx * vx + vy * vy > 20f * 20f) {
                    val now = withFrameNanos { it }
                    val dt = ((now - previous) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    previous = now
                    val decay = CouiMapInertia.decay(dt)
                    // The final UP has no centroid. A pure pan needs no zoom pivot.
                    transform(Offset.Zero, Offset(CouiMapInertia.distance(vx, decay), CouiMapInertia.distance(vy, decay)), 1f)
                    vx *= decay; vy *= decay
                }
            }
        }
    }
}
