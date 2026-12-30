package io.github.lswlc33.zeehowebnext

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.lswlc33.zeehocoui.ui.ProjectionHudLayout

/** All bounds are screen pixels. Only the geographic anchor is rotated, never the text box. */
internal class ProjectionLabelLayout(
    width: Float, height: Float, private val scale: Float, hud: ProjectionHudLayout?,
    origin: Offset, destination: Offset?, overview: Boolean,
) {
    private val screen = Rect(0f, 0f, width, height)
    private val safe = Rect(4f * scale, 4f * scale, width - 4f * scale, height - 26f * scale)
    private val occupied = mutableListOf<Rect>()

    init {
        val radius = if (hud != null && !overview) 85f else if (overview) 22f else 38f
        occupied += Rect(origin, radius * scale)
        if (destination != null) occupied += Rect(destination, (if (overview) 10f else 17f) * scale)
        if (hud != null) {
            val x = hud.inset + hud.cardWidth
            val right = width - hud.inset - hud.controlWidth
            occupied += Rect(0f, 0f, x, hud.inset + hud.guidanceHeight)
            occupied += Rect(0f, height - hud.inset - hud.tripHeight, x, height)
            occupied += Rect(right, 0f, width, hud.inset + hud.speedSize)
            occupied += Rect(right, height - hud.inset - 2 * hud.buttonSize - hud.buttonGap, width, height)
        }
    }

    fun place(p: Offset, textWidth: Float, textHeight: Float, gap: Float, pin: Boolean): Rect? {
        if (p !in screen || pin && occupied.any { p in it }) return null
        val w = textWidth / 2 + 5f * scale
        val h = textHeight / 2 + 3f * scale
        val dx = w + gap * scale
        val dy = h + gap * scale
        for (center in listOf(p.copy(x = p.x + dx), p.copy(x = p.x - dx), p.copy(y = p.y - dy), p.copy(y = p.y + dy))) {
            val box = Rect(center.x - w, center.y - h, center.x + w, center.y + h)
            if (box.topLeft !in safe || box.bottomRight !in safe || occupied.any { it.overlaps(box) }) continue
            occupied += box.inflate(2f * scale)
            if (pin) occupied += Rect(p, 5f * scale)
            return box
        }
        return null
    }
}
