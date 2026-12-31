package io.github.lswlc33.zeehowebnext

import kotlin.math.exp

/** 合成图案只验证检测器能拒绝伪模糊，不能代替设备渲染验收。 */
fun main() {
    fun source(x: Int, phase: Int): Double = 25.5 + phase * 102 + if (Math.floorMod(x / 4, 2) == 0) 0.0 else 102.0
    fun image(phase: Int, opacity: Double, blur: Boolean): CouiMaterialProbeSignal.Signal =
        CouiMaterialProbeSignal.measure(256, 64) { x, _ ->
            val background = if (!blur) source(x + 64, phase) else {
                var weighted = 0.0; var weight = 0.0
                for (offset in -32..32) {
                    val kernel = exp(-offset * offset / 200.0)
                    weighted += source(x + 64 + offset, phase) * kernel; weight += kernel
                }
                weighted / weight
            }
            opacity * 220 + (1 - opacity) * background
        }
    for (opacity in listOf(0.0, 0.4, 0.75, 0.94)) {
        val tinted = CouiMaterialProbeSignal.compare(image(0, opacity, false), image(1, opacity, false))
        check(!tinted.isBlur && !tinted.isOpaque) { "透明染色被误报: $opacity $tinted" }
        val blurred = CouiMaterialProbeSignal.compare(image(0, opacity, true), image(1, opacity, true))
        check(blurred.isBlur && !blurred.isOpaque) { "高斯模糊未通过: $opacity $blurred" }
        println(java.lang.String.format(java.util.Locale.ROOT,
            "alpha=%.2f tint_response=%.3f tint_ratio=%.5f blur_response=%.3f blur_ratio=%.5f",
            opacity, tinted.response, tinted.ratio, blurred.response, blurred.ratio))
    }
    val opaque = CouiMaterialProbeSignal.compare(image(0, 1.0, false), image(1, 1.0, false))
    check(opaque.isOpaque && !opaque.isBlur)
    val stale = CouiMaterialProbeSignal.compare(image(0, 0.4, true), image(0, 0.4, true))
    check(!stale.isBlur)
    println("PASS: 4 alpha-only tints rejected; 4 Gaussian controls detected; opaque and stale recordings distinguished. Synthetic detector contract only.")
}
