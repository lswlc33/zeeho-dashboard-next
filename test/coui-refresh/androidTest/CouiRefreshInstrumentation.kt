package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.suqi8.coui.kmp.basic.RefreshState
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** 直接调用固定 COUI 2.1.0 的真实绘制器；不复制或模拟圆弧/直线实现。 */
class CouiRefreshInstrumentation : Instrumentation() {
    private val renderer = Class.forName("io.github.suqi8.coui.kmp.basic.PullToRefreshKt")
    private fun method(name: String) = renderer.declaredMethods.single { it.name.startsWith(name + "-") }
        .apply { isAccessible = true }
    private val threshold by lazy { method("drawThresholdIndicator") }
    private val pulling by lazy { method("drawPullingIndicator") }
    private val complete by lazy { method("drawRefreshCompleteIndicator") }

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        try {
            check(targetContext.packageName == "io.github.lswlc33.zeehocoui.refreshprobe")
            val themes = listOf(
                Triple("dark", Color.White.copy(alpha = .54f), Color.Black),
                Triple("light", Color.Black.copy(alpha = .54f), Color.White),
                Triple("dark-card", Color.White.copy(alpha = .6f), Color(0xFF181818)),
                Triple("tinted", Color(0xFF6286A9).copy(alpha = .62f), Color(0xFFF5F4F8)),
            )
            val densities = listOf(1f, 1.5f, 2f, 3f)
            val stretches = listOf(0f, .5f, 3f, 14f, 30f)
            var thresholdCases = 0
            var unchangedCases = 0
            var oldWorst = 0
            var fixedWorst = 0
            val evidence = File(targetContext.getExternalFilesDir(null), "refresh-evidence").apply { mkdirs() }
            for ((name, quiet, background) in themes) {
                val fixed = couiPullRefreshIndicatorColor(RefreshState.ThresholdReached, quiet, background)
                check(fixed.alpha == 1f)
                check(fixed == quiet.compositeOver(background))
                for (density in densities) for (stretch in stretches) {
                    val before = draw(quiet, background, density, stretch)
                    val after = draw(fixed, background, density, stretch)
                    val oldExcess = overshoot(before, quiet, background)
                    val newExcess = overshoot(after, quiet, background)
                    check(newExcess <= 2) { "$name d=$density stretch=$stretch: fixed excess=$newExcess" }
                    // 高密度/非退化胶囊必须先复现旧缺陷，防止测试没有画到真实接头。
                    if (density >= 2f && stretch >= 3f) {
                        for (joint in 0..3) check(overshoot(before, quiet, background, density, stretch, joint) >= 10) {
                            "$name d=$density stretch=$stretch: original joint $joint did not reproduce"
                        }
                    }
                    if (density == 3f && stretch == 14f && name in listOf("dark", "light")) {
                        save(before, File(evidence, "$name-before.png"))
                        save(after, File(evidence, "$name-after.png"))
                    }
                    oldWorst = maxOf(oldWorst, oldExcess)
                    fixedWorst = maxOf(fixedWorst, newExcess)
                    thresholdCases++
                    before.recycle(); after.recycle()
                }
                for (state in listOf(RefreshState.Idle, RefreshState.Pulling, RefreshState.Refreshing, RefreshState.RefreshComplete)) {
                    check(couiPullRefreshIndicatorColor(state, quiet, background) == quiet) { "$state changed its source color" }
                }
                for (density in densities) for (progress in listOf(.05f, .35f, .75f, 1f)) {
                    for (state in listOf(RefreshState.Pulling, RefreshState.RefreshComplete)) {
                        val unchanged = couiPullRefreshIndicatorColor(state, quiet, background)
                        val before = draw(quiet, background, density, progress, state)
                        val after = draw(unchanged, background, density, progress, state)
                        check(before.sameAs(after)) { "$state animation changed: $name d=$density p=$progress" }
                        unchangedCases++
                        before.recycle(); after.recycle()
                    }
                }
            }
            result.putString("stream", "PASS: threshold=$thresholdCases, unchangedAnimation=$unchangedCases, originalMaxExcess=$oldWorst, fixedMaxExcess=$fixedWorst; evidence=$evidence\n")
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            result.putString("stream", "FAIL: "+error.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun draw(color: Color, background: Color, density: Float, value: Float,
                     state: RefreshState = RefreshState.ThresholdReached): Bitmap {
        val bitmap = Bitmap.createBitmap(ceil(44 * density).toInt(), ceil(70 * density).toInt(), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(background.toArgb())
        val center = Offset(22 * density, 16 * density)
        CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()),
            Size(bitmap.width.toFloat(), bitmap.height.toFloat())) {
            val args = arrayOf(this, center.packedValue, 7.5f * density, 15f * density / 11f, color.value.toLong())
            when (state) {
                RefreshState.ThresholdReached -> threshold.invoke(null, *args, (50f + value) * density, 50f * density, 80f * density)
                RefreshState.Pulling -> pulling.invoke(null, *args, value)
                RefreshState.RefreshComplete -> complete.invoke(null, *args, value)
                else -> error("Unsupported renderer $state")
            }
        }
        return bitmap
    }

    private fun overshoot(bitmap: Bitmap, quiet: Color, background: Color,
                          density: Float = 0f, stretch: Float = 0f, joint: Int = -1): Int {
        val expected = quiet.compositeOver(background).toArgb()
        val bg = background.toArgb()
        var excess = 0
        val cx = ((22f + if (joint % 2 == 0) -7.5f else 7.5f) * density).roundToInt()
        val cy = ((16f + if (joint < 2) 0f else stretch) * density).roundToInt()
        val pad = ceil(15f * density / 11f + 2f).toInt()
        val xs = if (joint < 0) 0 until bitmap.width else maxOf(0, cx - pad)..minOf(bitmap.width - 1, cx + pad)
        val ys = if (joint < 0) 0 until bitmap.height else maxOf(0, cy - pad)..minOf(bitmap.height - 1, cy + pad)
        for (y in ys) for (x in xs) for (shift in listOf(16, 8, 0)) {
            val target = expected shr shift and 255
            val backdrop = bg shr shift and 255
            val pixel = bitmap.getPixel(x, y) shr shift and 255
            if (abs(target - backdrop) > 4) {
                excess = maxOf(excess, if (target > backdrop) pixel - target else target - pixel)
            }
        }
        return excess
    }

    private fun save(bitmap: Bitmap, file: File) {
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
