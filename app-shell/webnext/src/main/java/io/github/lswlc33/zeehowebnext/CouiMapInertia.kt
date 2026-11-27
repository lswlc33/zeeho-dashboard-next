package io.github.lswlc33.zeehowebnext

import kotlin.math.exp

/** Exponential drag integration, bounded across a stalled UI frame. Units are pixels and seconds. */
internal object CouiMapInertia {
    fun decay(elapsedSeconds: Float): Float = exp(-5f * elapsedSeconds.coerceIn(0f, 0.05f))
    fun distance(velocity: Float, decay: Float): Float = velocity * (1f - decay) / 5f
}
