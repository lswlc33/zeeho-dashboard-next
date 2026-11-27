package io.github.lswlc33.zeehowebnext

import kotlin.math.max
import kotlin.math.roundToInt

/** 平移用仪表像素而不是屏幕 dp 或滑杆百分比。两个图层可以共用原图，但取景彼此独立。 */
internal data class WallpaperTransform(val zoom: Double = 1.0, val panX: Double = 0.0, val panY: Double = 0.0) {
    init { require(zoom.isFinite() && panX.isFinite() && panY.isFinite()) }
}

internal data class WallpaperSourceSize(val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) }
}

internal enum class WallpaperLayer { MAIN, SPEED }

/** 原图整体绘制到此矩形，超出目标画布的部分直接剪掉；采样解码不改变这个矩形。 */
internal data class WallpaperFit(
    val transform: WallpaperTransform, val scale: Double, val zoomLimit: Double,
    val maxPanX: Double, val maxPanY: Double,
    val left: Double, val top: Double, val drawWidth: Double, val drawHeight: Double,
)

internal data class WallpaperFraming(val canvas: WallpaperCanvas, val layer: WallpaperLayer, val edit: WallpaperTransform) {
    init { require(canvas.width in 1..4096 && canvas.height in 1..4096) }
    private val box = if (layer == WallpaperLayer.SPEED) canvas.speed else WallpaperSpeedBox(
        canvas.width.toDouble(), canvas.height.toDouble(), 0.0, 0.0)
    // 800×480 仪表的卡片几何有小数；只在分配导出位图时取整。
    val pixelWidth get() = box.width.roundToInt().coerceAtLeast(1)
    val pixelHeight get() = box.height.roundToInt().coerceAtLeast(1)

    fun fit(source: WallpaperSourceSize): WallpaperFit {
        val cover = max(box.width / source.width, box.height / source.height)
        val mainCover = max(canvas.width.toDouble() / source.width, canvas.height.toDouble() / source.height)
        val limit = if (layer == WallpaperLayer.MAIN) 8.0 else 8.0 * compensation(canvas.model) * max(1.0, mainCover / cover)
        val zoom = edit.zoom.coerceIn(1.0, limit)
        val scale = cover * zoom
        val w = source.width * scale
        val h = source.height * scale
        val mx = max(0.0, (w - box.width) / 2)
        val my = max(0.0, (h - box.height) / 2)
        val x = edit.panX.coerceIn(-mx, mx)
        val y = edit.panY.coerceIn(-my, my)
        return WallpaperFit(WallpaperTransform(zoom, x, y), scale, limit, mx, my,
            (box.width - w) / 2 + x, (box.height - h) / 2 + y, w, h)
    }

    /** 从整屏已经钳制的构图计算速度卡独立快照；之后修改任一层均不会跟着移动另一层。 */
    fun alignSpeed(source: WallpaperSourceSize): WallpaperTransform {
        require(layer == WallpaperLayer.MAIN)
        val main = fit(source)
        val card = canvas.speed
        val k = compensation(canvas.model)
        val cover = max(card.width / source.width, card.height / source.height)
        val aligned = WallpaperTransform(main.scale * k / cover,
            (main.transform.panX + (canvas.width - card.width) / 2 - card.left) * k,
            (main.transform.panY + (canvas.height - card.height) / 2 - card.top) * k)
        return WallpaperFraming(canvas, WallpaperLayer.SPEED, aligned).fit(source).transform
    }

    private companion object {
        // 旧版按截图校准的约 1% 补偿，不等于实车重新标定；车型名由 CanvasPolicy 归一。
        val noCompensation = Regex("^(?:AE4MAX(?:MY(?:20)?\\d{2}|(?:20)?\\d{2}年?款)?$|AE6(?:(?:20)?26年?款|MY(?:20)?26)?$|AE3)")
        fun compensation(model: String) = if (noCompensation.containsMatchIn(model)) 1.0 else 1.01
    }
}
