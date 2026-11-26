package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** 自有 runner，禁止接触正式包；真实像素门槛不以透明度或 shader API 布尔值代替。 */
class CouiMaterialInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        val report = JSONArray()
        val failures = mutableListOf<String>()
        try {
            check(targetContext.packageName.endsWith(".materialprobe"))
            val directory = File(targetContext.getExternalFilesDir(null), "material-evidence").apply { mkdirs() }
            val surfaces = listOf("view", "dialog", "sheet", "popup", "topbar", "topbar-refresh")
            for (dark in listOf(false, true)) for (surface in surfaces) {
                for (enabled in listOf(false, true)) {
                    val label = "${if (dark) "dark" else "light"}-$surface-${if (enabled) "blur" else "opaque"}"
                    var activity: CouiMaterialProbeActivity? = null
                    val row = JSONObject().put("case", label)
                    try {
                        activity = startActivitySync(Intent(targetContext, CouiMaterialProbeActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("dark", dark)
                            .putExtra("surface", surface).putExtra("blur", enabled)) as CouiMaterialProbeActivity
                        val page = activity
                        await { !page.sample.isEmpty && page.draws.get() > 0 && page.facts.containsKey("topBar.material") }
                        if (surface == "topbar-refresh") {
                            val metrics = page.resources.displayMetrics
                            val x = metrics.widthPixels / 2
                            val y = metrics.heightPixels / 2
                            val targetY = metrics.heightPixels / 3
                            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                                uiAutomation.executeShellCommand("input swipe $x $y $x $targetY 460"),
                            ).use { it.readBytes() }
                        }
                        // COUI 弹层/胶囊使用弹簧入场，等到它落定后测量稳定内区。
                        Thread.sleep(1200)
                        waitForIdleSync()
                        var bounds = Rect()
                        var facts: Map<String, String> = emptyMap()
                        var layerSizes: Map<String, String> = emptyMap()
                        runOnMainSync {
                            bounds = Rect(page.sample)
                            facts = page.facts.toMap() + ("hardwareAccelerated" to page.window.decorView.isHardwareAccelerated.toString())
                            layerSizes = page.layers.mapValues { (_, layer) -> layer?.graphicsLayer?.size.toString() }
                        }
                        row.put("facts", JSONObject(facts)).put("layerSizes", JSONObject(layerSizes))
                        val runtime = facts["runtimeShader"] == "true"
                        val active = runtime && enabled
                        check(facts["root.popup"] == "false") { "popup provider 泄漏到根 Scaffold" }
                        for (scope in listOf("root", "navigation", "topBar", "content")) {
                            check(facts["$scope.rootInside"] == "false") { "$scope 根 popup host 被标记为录制层内" }
                        }
                        check(facts["content.material"] == "false") { "录制层内继承了 view backdrop" }
                        check(facts["navigation.material"] == active.toString())
                        check(facts["topBar.material"] == active.toString())
                        check(facts["topBar.popup"] == active.toString())
                        check(facts["content.popup"] == active.toString())
                        check(facts["isDark"] == dark.toString())
                        check(facts["primary"] == "ff22c55e") { "普通明暗模式未应用主题色族" }
                        if (surface in listOf("dialog", "sheet")) {
                            check(facts["panel.material"] == "false") { "面板内容误采样背后的页面" }
                        }
                        if (active) runOnMainSync {
                            for (name in listOf("topBar", "navigation")) {
                                val layer = checkNotNull(page.layers[name])
                                check(layer.graphicsLayer.size.width > 0 && layer.graphicsLayer.size.height > 0) { "$name 未录制图层" }
                            }
                        }
                        val first = capture(directory, "$label-phase0")
                        val (roi, a) = try {
                            val region = Rect(bounds).apply {
                                inset(maxOf(12, width() / 8), maxOf(12, height() / 4))
                                check(intersect(0, 0, first.width, first.height)) { "采样区域位于屏幕外" }
                            }
                            check(region.width() >= 64 && region.height() >= 8) { "面板采样区域过小: $region" }
                            region to signal(first, region)
                        } finally { first.recycle() }
                        val before = page.draws.get()
                        runOnMainSync { page.phase = 1 }
                        await { page.draws.get() > before }
                        Thread.sleep(250)
                        waitForIdleSync()
                        val second = capture(directory, "$label-phase1")
                        val b = try { signal(second, roi) } finally { second.recycle() }
                        val comparison = CouiMaterialProbeSignal.compare(a, b)
                        val response = comparison.response
                        val highFrequency = comparison.highFrequency
                        val ratio = comparison.ratio
                        row.put("runtimeShader", runtime).put("active", active)
                            .put("roi", roi.toShortString()).put("mean0", a.mean).put("mean1", b.mean)
                            .put("temporalResponse", response).put("highFrequency", highFrequency)
                            .put("frequencyRatio", ratio).put("drawsAfterChange", page.draws.get())
                            .put("facts", JSONObject(facts)).put("layerSizes", JSONObject(layerSizes))
                        if (active) {
                            check(response > 2.0) { "材质不响应背后亮度变化: $response" }
                            // 同样透明度的染色对照约为 0.25；要求细纹相对低频至少再衰减 60%。
                            check(comparison.isBlur) { "细纹未平滑，可能只是透明着色: $ratio" }
                        } else {
                            check(comparison.isOpaque) { "实色 fallback 泄漏了背后图案: $response" }
                        }
                        row.put("status", if (active) "PASS_BLUR_PIXELS" else "PASS_OPAQUE_FALLBACK")
                    } catch (failure: Throwable) {
                        failures += "$label: $failure"
                        row.put("status", "FAIL").put("error", failure.toString())
                    } finally {
                        activity?.let { page -> runOnMainSync { page.finish() } }
                        report.put(row)
                    }
                    sendStatus(0, Bundle().apply { putString("stream", row.toString()) })
                }
            }
            File(directory, "metrics.json").writeText(report.toString(2))
            check(failures.isEmpty()) { failures.joinToString("\n") }
            result.putString("stream", "PASS: ${report.length()} cases; metrics.json and phase PNGs; $directory. Unsupported shaders validate fallback only.")
            finish(0, result)
        } catch (failure: Throwable) {
            result.putString("stream", "FAIL material probe: $failure")
            finish(1, result)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 6000
        while (true) {
            var ready = false
            runOnMainSync { ready = condition() }
            if (ready) return
            check(android.os.SystemClock.uptimeMillis() < deadline) { "等待探针绘制超时" }
            Thread.sleep(50)
        }
    }

    private fun capture(directory: File, name: String): Bitmap {
        val image = checkNotNull(uiAutomation.takeScreenshot())
        File(directory, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        return image
    }

    /** 亮度均值和相邻像素高频能量；采样内区无文字、图标、圆角或阴影。 */
    private fun signal(image: Bitmap, roi: Rect): CouiMaterialProbeSignal.Signal =
        CouiMaterialProbeSignal.measure(roi.width(), roi.height()) { x, y ->
            val p = image.getPixel(roi.left + x, roi.top + y)
            Color.red(p) * 0.2126 + Color.green(p) * 0.7152 + Color.blue(p) * 0.0722
        }
}
