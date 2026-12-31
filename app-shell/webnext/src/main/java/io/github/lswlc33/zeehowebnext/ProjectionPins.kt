package io.github.lswlc33.zeehowebnext

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import io.github.lswlc33.zeehocoui.ui.ProjectionPlaceKind as Kind

// Use provider categories only: a store name containing “医院” is not a hospital.
internal fun projectionPlaceKind(typeCode: String, type: String): Kind {
    val code = typeCode.substringBefore("|").trim()
    return when {
        code.startsWith("0111") || "充电站" in type || "充电桩" in type || "换电站" in type -> Kind.Charging
        code.startsWith("1509") || "停车场" in type -> Kind.Parking
        code.startsWith("0901") || code.startsWith("0902") || "医院" in type -> Kind.Hospital
        code.startsWith("1412") || "学校" in type -> Kind.School
        code.startsWith("1203") || "住宅区" in type -> Kind.Residential
        code.startsWith("1202") || "商务写字楼" in type || "楼宇" in type -> Kind.Building
        code.startsWith("05") || "餐饮服务" in type -> Kind.Food
        code.startsWith("06") || "购物服务" in type -> Kind.Shop
        else -> Kind.Other
    }
}

internal val Kind.priority: Int get() = when (this) {
    Kind.Charging, Kind.Parking, Kind.Hospital -> 2
    Kind.School, Kind.Residential, Kind.Building -> 1
    else -> 0
}

// Map artwork is rendered into both the Compose preview and the independent encoder bitmap.
internal class ProjectionPins {
    private val body = PathParser().parsePathString(
        "M13 32 C10 28 0 22 0 13 A13 13 0 1 1 26 13 C26 22 16 28 13 32 Z",
    ).toPath().asAndroidPath()
    private val symbols = Kind.entries.associateWith { kind ->
        val path = when (kind) {
            Kind.Charging -> "M15 5 L7 15 H12 L11 21 L19 11 H14 Z"
            Kind.Parking -> "M10 20 V6 H14 A4.5 4.5 0 0 1 14 15 H10"
            Kind.Hospital -> "M11 6 H15 V11 H20 V15 H15 V20 H11 V15 H6 V11 H11 Z"
            Kind.School -> "M4 11 L13 6 L22 11 L13 16 Z M8 14 V18 Q13 21 18 18 V14 M22 11 V17"
            Kind.Residential -> "M5 13 L13 6 L21 13 M7 11 V20 H11 V15 H15 V20 H19 V11"
            Kind.Building -> "M5 20 H21 M7 20 V6 H15 V20 M15 11 H19 V20 M10 10 H12 M10 14 H12"
            Kind.Shop -> "M5 12 L7 6 H19 L21 12 Q19 16 16 12 Q13 16 10 12 Q7 16 5 12 Z M7 14 V20 H19 V14 M12 20 V17 H15 V20"
            Kind.Food -> "M6 6 V11 Q9 15 12 11 V6 M9 6 V20 M19 20 V6 Q15 9 16 14 H19"
            Kind.Other -> "M8 13 A5 5 0 1 1 18 13 A5 5 0 1 1 8 13 Z"
        }
        PathParser().parsePathString(path).toPath().asAndroidPath()
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    fun draw(canvas: Canvas, point: Offset, scale: Float, kind: Kind, dark: Boolean) {
        canvas.save()
        canvas.translate(point.x, point.y)
        canvas.scale(scale, scale)
        canvas.translate(-PIN_HALF_WIDTH, -PIN_HEIGHT)
        val ink = if (dark) Color.rgb(23, 34, 53) else Color.WHITE
        paint.color = ink
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.6f
        canvas.drawPath(body, paint)
        paint.style = Paint.Style.FILL
        paint.color = when (kind) {
            Kind.Charging -> if (dark) Color.rgb(101, 215, 169) else Color.rgb(13, 128, 94)
            Kind.Parking -> if (dark) Color.rgb(115, 181, 255) else Color.rgb(38, 104, 201)
            Kind.Hospital -> if (dark) Color.rgb(255, 151, 151) else Color.rgb(191, 63, 73)
            else -> if (dark) Color.rgb(147, 169, 200) else Color.rgb(79, 104, 134)
        }
        canvas.drawPath(body, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.1f
        paint.color = ink
        canvas.drawPath(symbols.getValue(kind), paint)
        canvas.restore()
    }
}
