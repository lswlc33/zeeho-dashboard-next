package io.github.lswlc33.zeehowebnext

internal object CouiHomeLayoutPolicy {
    data class Hero(val readoutHeight: Float, val tireReserve: Float) {
        val stageHeight get() = readoutHeight + tireReserve
    }
    fun hero(hasTireReadings: Boolean, fontScale: Float): Hero {
        val scale = fontScale.takeIf { it.isFinite() }?.coerceIn(1f, 2f) ?: 1f
        val main = 132f + (scale - 1f) * 90f
        val reserve = if (hasTireReadings) 38f * scale else 0f
        return Hero(main, reserve)
    }

    fun showBatteryInfo(demo: Boolean, hasLocalSessions: Boolean, charging: Boolean): Boolean =
        !demo && (hasLocalSessions || charging)
}
