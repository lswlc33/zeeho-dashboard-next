package io.github.lswlc33.zeehowebnext

import kotlin.math.abs

/** 合成取景样本：不读照片、不连车，不把预览装饰当作导出像素。 */
fun main() {
    var checks = 0
    fun verify(value: Boolean, why: String) { check(value) { why }; checks++ }
    fun near(actual: Double, expected: Double) = verify(abs(actual - expected) < 1e-8, "$actual != $expected")
    val wide = WallpaperSourceSize(1600, 900)
    val portrait = WallpaperSourceSize(997, 1601)
    val square = WallpaperSourceSize(1024, 1024)
    val edit = WallpaperTransform(2.2, 53.0, -28.0)
    val cases = listOf(
        WallpaperCanvas(1024, 600, "AE7") to 1.01,
        WallpaperCanvas(1024, 600, "AE626款") to 1.0,
        WallpaperCanvas(1024, 600, "AE4MAXMY25") to 1.0,
        WallpaperCanvas(800, 480, "AE3PRO") to 1.0,
        WallpaperCanvas(800, 480, "AE4PRO2") to 1.01,
        WallpaperCanvas(1280, 800, "unknown") to 1.01,
    )
    for ((canvas, k) in cases) for (source in listOf(wide, portrait, square)) {
        for (requested in listOf(edit, WallpaperTransform(), WallpaperTransform(8.0, -1e7, 1e7))) {
            val main = WallpaperFraming(canvas, WallpaperLayer.MAIN, requested)
            val m = main.fit(source)
            val card = canvas.speed
            val aligned = main.alignSpeed(source)
            val speed = WallpaperFraming(canvas, WallpaperLayer.SPEED, aligned)
            val s = speed.fit(source)
            near(s.scale, m.scale * k)
            // 独立取样：反投影卡内左上、中心、右下到原图，逐点比较整屏同一像素。
            for (fraction in listOf(0.0, 0.5, 1.0)) {
                val x = card.width * fraction; val y = card.height * fraction
                near((x - s.left) / s.scale, (card.left + card.width / 2 + (x - card.width / 2) / k - m.left) / m.scale)
                near((y - s.top) / s.scale, (card.top + card.height / 2 + (y - card.height / 2) / k - m.top) / m.scale)
            }
            check(main.edit == requested)
        }
    }
    val compact = WallpaperCanvas(800, 480, "AE3PRO")
    val subpixel = WallpaperFraming(compact, WallpaperLayer.SPEED, WallpaperTransform())
    near(compact.speed.width, 276.5625); near(compact.speed.height, 395.3125)
    near(compact.speed.top, 34.375); near(compact.speed.left, 261.71875)
    verify(subpixel.pixelWidth == 277 && subpixel.pixelHeight == 395, "只在导出取整")
    val full = WallpaperFraming(WallpaperCanvas(1024, 600, "AE7"), WallpaperLayer.MAIN, WallpaperTransform(999.0, 1e6, -1e6))
    val bounded = full.fit(wide)
    near(bounded.transform.zoom, 8.0); near(bounded.transform.panX, bounded.maxPanX); near(bounded.transform.panY, -bounded.maxPanY)
    near(full.copy(edit = WallpaperTransform(-10.0)).fit(wide).transform.zoom, 1.0)
    verify(full.alignSpeed(portrait).zoom > 8, "不可把已经对齐的速度卡截回整屏上限")
    val noPan = full.copy(edit = WallpaperTransform(1.0, 1e5, 1e5)).fit(WallpaperSourceSize(1024,600))
    near(noPan.left, 0.0); near(noPan.top, 0.0)
    verify(runCatching { WallpaperSourceSize(0, 1) }.isFailure, "空图无效")
    verify(runCatching { WallpaperTransform(Double.NaN) }.isFailure, "非有限缩放无效")
    verify(runCatching { WallpaperTransform(panX = Double.POSITIVE_INFINITY) }.isFailure, "非有限平移无效")
    verify(runCatching { subpixel.alignSpeed(wide) }.isFailure, "只有整屏能作为对齐源")
    // 云端确认引用预览成品本身。速度卡可以不选，但不能把渲染中/失败的已选层静默省略。
    val key = WallpaperReviewKey(compact, 2, 3)
    val mainBytes = byteArrayOf(1); val cardBytes = byteArrayOf(2)
    val both = requireNotNull(WallpaperCloudReview.capture(key, " 指定取景 ", mainBytes, true, cardBytes))
    verify(both.main === mainBytes && both.speed === cardBytes, "预览与确认复用同一成品")
    verify(both.matches(key, "指定取景"), "同一草稿可提交")
    verify(!both.matches(key.copy(mainRevision = 3), both.name), "替换整屏后旧确认失效")
    verify(!both.matches(key.copy(speedRevision = 4), both.name), "速度卡重置或移除后旧确认失效")
    verify(!both.matches(key.copy(canvas = compact.copy(model = "AE4PRO2")), both.name), "相同尺寸但车型卡位不同不能复用确认")
    verify(!both.matches(key, "新名称"), "改名需重新确认")
    verify(WallpaperCloudReview.capture(key, "单层", mainBytes, false, null)?.speed == null, "未选择速度卡可只发整屏")
    verify(WallpaperCloudReview.capture(key, "缺整屏", null, true, cardBytes) == null, "速度卡不能替代云端必选整屏")
    verify(WallpaperCloudReview.capture(key, "未生成", mainBytes, true, null) == null, "已选择速度卡时须等它成功")
    verify(WallpaperCloudReview.capture(key, "已移除", mainBytes, false, cardBytes) == null, "移除后不接收迟到成品")
    verify(WallpaperCloudReview.capture(key, "  ", mainBytes, false, null) == null, "空名称不能提交")
    // 模拟实际编辑过程：调整整屏、对齐、独立移动速度层、重置。两种输出只应在编码阶段分流。
    val mainEdit = WallpaperFraming(compact, WallpaperLayer.MAIN, edit)
    val aligned = WallpaperFraming(compact, WallpaperLayer.SPEED, mainEdit.alignSpeed(portrait))
    val local = aligned.fit(portrait)
    val d = 5.0
    val moved = aligned.copy(edit = aligned.edit.copy(panX = aligned.edit.panX + d)).fit(portrait)
    near(moved.left - local.left, d); near(moved.top, local.top)
    near(mainEdit.fit(portrait).transform.panX, edit.panX)
    val reset = aligned.copy(edit = WallpaperTransform()).fit(portrait)
    near(reset.transform.zoom, 1.0); near(reset.transform.panX, 0.0); near(reset.transform.panY, 0.0)
    println("Wallpaper transform/export geometry: $checks checks passed")
}
