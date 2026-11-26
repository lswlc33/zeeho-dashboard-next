package io.github.lswlc33.zeehowebnext

internal object CouiHomeLayoutPolicy {
    data class Hero(val stageHeight: Float, val tireReserve: Float) {
        val readoutHeight get() = stageHeight - tireReserve
    }
    fun hero(hasTireReadings: Boolean, fontScale: Float): Hero {
        val scale = fontScale.takeIf { it.isFinite() }?.coerceIn(1f, 2f) ?: 1f
        val main = 132f + (scale - 1f) * 90f
        val reserve = if (hasTireReadings) 38f * scale else 0f
        return Hero(main + reserve, reserve)
    }
}
