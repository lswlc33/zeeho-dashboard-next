package io.github.lswlc33.zeehowebnext

internal data class CouiVersionTapState(val count: Int = 0, val lastAt: Long = 0)

internal object CouiHomeInteractionPolicy {
    fun metric(value: String?): String = value?.takeIf { it in listOf("voltage", "range", "hidden") } ?: "voltage"
    fun nextMetric(value: String): String = when (metric(value)) { "voltage" -> "range"; "range" -> "hidden"; else -> "voltage" }
    fun versionTap(state: CouiVersionTapState, now: Long): Pair<CouiVersionTapState, Boolean> {
        val count = if (now < state.lastAt || now - state.lastAt > 2500) 1 else state.count + 1
        return if (count >= 3) CouiVersionTapState(0, now) to true else CouiVersionTapState(count, now) to false
    }
}
