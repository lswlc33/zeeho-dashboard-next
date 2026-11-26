package io.github.lswlc33.zeehowebnext

import kotlin.math.abs

/** 设备 runner 与桌面反例契约共用；单位为截图 0..255 亮度。 */
internal object CouiMaterialProbeSignal {
    data class Signal(val mean: Double, val highFrequency: Double)
    data class Comparison(val response: Double, val highFrequency: Double) {
        val ratio get() = highFrequency / maxOf(response, 0.001)
        val isBlur get() = response > 2.0 && ratio < 0.10
        val isOpaque get() = response <= 2.0
    }

    fun measure(width: Int, height: Int, luma: (Int, Int) -> Double): Signal {
        require(width > 1 && height > 0)
        var mean = 0.0
        var energy = 0.0
        var count = 0
        var edges = 0
        for (y in 0 until height step 2) for (x in 0 until width) {
            val value = luma(x, y)
            mean += value; count++
            if (x > 0) { energy += abs(value - luma(x - 1, y)); edges++ }
        }
        return Signal(mean / count, energy / edges)
    }

    fun compare(first: Signal, second: Signal) = Comparison(
        abs(first.mean - second.mean), (first.highFrequency + second.highFrequency) / 2.0,
    )
}
