package io.github.lswlc33.zeehowebnext

/** Explicit progress changes follow immediately, independently of playback or map gesture cooldown. */
internal object RideTrackFollowPolicy {
    fun onSeek(view: RideTrackViewport, frame: RideTrackFrame?, width: Int, height: Int): RideTrackViewport {
        if (width <= 0 || height <= 0) return view
        val x = frame?.x?.takeIf { it.isFinite() } ?: return view
        val y = frame.y?.takeIf { it.isFinite() } ?: return view
        // Keep the current zoom and date-line unwrapping; a missing frame never invents a location.
        return view.copy(x = x, y = y.coerceIn(0.0, 1.0))
    }
}
