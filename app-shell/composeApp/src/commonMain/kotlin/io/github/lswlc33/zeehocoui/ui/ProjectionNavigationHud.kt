package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path

/** All dimensions use the caller’s units: dp on the phone and pixels in instrument frames. */
class ProjectionHudLayout(width: Float, height: Float, minTouch: Float = 0f) {
    val landscape = width >= height
    val scale = minOf(width / (if (landscape) 760f else 560f), height / 480f)
    val inset = 16f * scale
    val corner = 26f * scale
    val border = 1.2f * scale
    val cardScale = if (landscape) scale * 0.80f else scale
    val cardInset = 16f * cardScale
    val leadingSize = maxOf(94f * cardScale, minTouch)
    val cardWidth = width * (if (landscape) 0.34f else 0.67f)
    val guidanceHeight = 184f * cardScale
    val tripHeight = 134f * cardScale
    val speedSize = 130f * scale
    val buttonSize = maxOf(84f * scale, minTouch)
    val buttonGap = inset
    val controlWidth = maxOf(speedSize, buttonSize)
    val gapTop = (inset + maxOf(guidanceHeight, speedSize)) / height
    val gapBottom = 1f - (inset + maxOf(tripHeight, 2f * buttonSize + buttonGap)) / height
    val anchorX = if (landscape) ((width + cardWidth - controlWidth) / (2f * width)).coerceAtMost(0.67f) else 0.5f
    val anchorY = if (landscape) 0.69f else 0.54f
    // Fit the full route in the space *between* the overlays, including the marker radius.
    val overviewLeft = inset + (if (landscape) cardWidth else 0f) + 46f * scale
    val overviewRight = inset + (if (landscape) controlWidth else 0f) + 46f * scale
    val overviewTop = inset + (if (landscape) 0f else guidanceHeight) + 48f * scale
    val overviewBottom = inset + (if (landscape) 0f else maxOf(tripHeight, buttonSize * 2 + buttonGap)) + 54f * scale
    val overviewArea = Rect(overviewLeft, overviewTop, width - overviewRight, height - overviewBottom)
}

data class ProjectionMapLabels(
    val places: List<ProjectionNavPlace> = emptyList(),
    val plan: ProjectionNavRoute? = null,
    val destinationName: String = "",
    val onTarget: (HistoryMapPoint?) -> Unit = {},
)

data class ProjectionHudState(
    val headingMode: ProjectionMapHeadingMode,
    val phoneHeading: Double?,
    val overview: Boolean,
    val speedText: String?,
    val origin: HistoryMapPoint?,
    val destination: HistoryMapPoint?,
    val route: List<HistoryMapPoint>,
    val routeBearing: Double,
    val action: String,
    val guidanceDistance: String,
    val guidanceTitle: String,
    val tripTitle: String,
    val tripDetail: String,
    val dark: Boolean,
    val traffic: List<ProjectionNavTrafficRoad> = emptyList(),
    val labels: ProjectionMapLabels = ProjectionMapLabels(),
    val cameraActionId: Int = 0,
)

/** A single set of 24-unit stroke paths for Compose and the independent Android encoder. */
enum class ProjectionHudIcon {
    Overview, Recenter, Phone, Route, North;

    val path: Path by lazy {
        Path().apply {
            when (this@ProjectionHudIcon) {
                Overview -> {
                    moveTo(2.5f, 8f); lineTo(2.5f, 5.5f); quadraticTo(2.5f, 2.5f, 5.5f, 2.5f); lineTo(8f, 2.5f)
                    moveTo(16f, 2.5f); lineTo(18.5f, 2.5f); quadraticTo(21.5f, 2.5f, 21.5f, 5.5f); lineTo(21.5f, 8f)
                    moveTo(21.5f, 16f); lineTo(21.5f, 18.5f); quadraticTo(21.5f, 21.5f, 18.5f, 21.5f); lineTo(16f, 21.5f)
                    moveTo(8f, 21.5f); lineTo(5.5f, 21.5f); quadraticTo(2.5f, 21.5f, 2.5f, 18.5f); lineTo(2.5f, 16f)
                    moveTo(7f, 16f); cubicTo(7f, 7f, 17f, 17f, 17f, 8f)
                }
                Recenter -> {
                    addOval(Rect(4.5f, 4.5f, 19.5f, 19.5f))
                    addOval(Rect(9.5f, 9.5f, 14.5f, 14.5f))
                    moveTo(12f, 1.5f); lineTo(12f, 4.5f); moveTo(12f, 19.5f); lineTo(12f, 22.5f)
                    moveTo(1.5f, 12f); lineTo(4.5f, 12f); moveTo(19.5f, 12f); lineTo(22.5f, 12f)
                }
                Phone -> {
                    addRoundRect(RoundRect(5f, 2f, 19f, 22f, 3.5f, 3.5f))
                    moveTo(9f, 12f); lineTo(12f, 8f); lineTo(15f, 12f)
                    moveTo(10.5f, 18f); lineTo(13.5f, 18f)
                }
                Route -> {
                    moveTo(11f, 3.5f); quadraticTo(12f, 1.5f, 13f, 3.5f)
                    lineTo(20.5f, 19.5f); quadraticTo(21f, 21.5f, 19f, 20.5f)
                    lineTo(12f, 17f); lineTo(5f, 20.5f); quadraticTo(3f, 21.5f, 3.5f, 19.5f); close()
                }
                North -> {
                    addOval(Rect(2f, 2f, 22f, 22f))
                    moveTo(12f, 6f); lineTo(15.5f, 12f); lineTo(12f, 18f); lineTo(8.5f, 12f); close()
                    moveTo(8.5f, 12f); lineTo(15.5f, 12f)
                }
            }
        }
    }

    companion object {
        const val STROKE = 2f
        const val SIZE_FRACTION = 0.56f

        fun heading(mode: ProjectionMapHeadingMode) = when (mode) {
            ProjectionMapHeadingMode.Route -> Route
            ProjectionMapHeadingMode.Phone -> Phone
            ProjectionMapHeadingMode.North -> North
        }
    }
}
