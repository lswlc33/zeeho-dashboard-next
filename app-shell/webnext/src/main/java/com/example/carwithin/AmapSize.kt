package com.example.carwithin

import kotlin.math.roundToInt

/** Pixel dimensions of the map display, before the instrument applies its rotation. */
internal data class AmapSize(val width: Int, val height: Int) {
    val aspectRatio: Float get() = width.toFloat() / height

    /** Render and touch use the same centered FIT rectangle, including in full screen. */
    inline fun <T> fit(viewWidth: Int, viewHeight: Int, rect: (Float, Float, Float, Float) -> T): T {
        val scale = minOf(viewWidth.toFloat() / width, viewHeight.toFloat() / height)
        val x = (viewWidth - width * scale) / 2f
        val y = (viewHeight - height * scale) / 2f
        return rect(x, y, viewWidth - x, viewHeight - y)
    }

    companion object {
        const val MAX_EDGE = 1024

        fun forProfile(profile: StreamProfile, margins: DisplayArea): AmapSize {
            val area = margins.takeIf { it.validFor(profile.width(), profile.height()) } ?: DisplayArea.FULL
            val width = profile.width() - area.left() - area.right()
            val height = profile.height() - area.top() - area.bottom()
            val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(width, height))
            val w = (width * scale).roundToInt()
            val h = (height * scale).roundToInt()
            return if (profile.rotation() % 180 == 0) AmapSize(w, h) else AmapSize(h, w)
        }
    }
}
