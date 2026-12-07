package io.github.lswlc33.zeehowebnext

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** 时间戳统一为毫秒；value=null 表示原始样本无读数，绝不是零。 */
internal data class CouiHistoryPoint(
    val timeMs: Long,
    val value: Double?,
    val displayedValue: Double? = null,
    /** Optional cumulative vehicle mileage in metres for a selected history sample. */
    val odoMeters: Int? = null,
    val gapBefore: Boolean = false,
    /** Explicit unknown-state or invalid-sample boundary; soft sample gaps may be bridged for display. */
    val hardGapBefore: Boolean = true,
)

internal data class CouiTrackPoint(
    val longitude: Double,
    val latitude: Double,
    val timeMs: Long?,
    val speedKmh: Double?,
    val distanceMeters: Double?,
    val gapBefore: Boolean = false,
)

/**
 * 折线图（原版 chgchart / 胎压统计同一套观感口径）。
 *
 * 用户反馈过的四点都在这里处理：
 *  · 左边距按刻度文字实测宽度自适应：以前固定 58dp，量程只有个位数时左边留一大片空白；
 *  · 顶部留空：最高点不贴顶，自适应上限时留 12% 余量；
 *  · 曲线平滑：相邻点用三次贝塞尔过渡，缺测仍用虚线断开；
 *  · 探针：手指按下/拖动时显示竖直探针、选中最近真实采样点并给出具体读数，抬手隐藏。
 *
 * 采样点过多会让曲线变成一团噪点，所以绘制前做保序降采样（每桶只留首尾与极值点）。
 */
@Composable
internal fun CouiHistoryChart(
    title: String,
    unit: String,
    points: List<CouiHistoryPoint>,
    modifier: Modifier = Modifier,
    maxGapMs: Long? = null,
    fixedMin: Double? = null,
    fixedMax: Double? = null,
    // 可选第二序列：胎压与胎温这类同轮两项指标画在同一张图上（用户要求不要拆两张）。
    // 第二序列用独立 Y 轴缩放（量纲不同），并在标题后附和它的单位。
    second: List<CouiHistoryPoint>? = null,
    secondUnit: String = "",
    // 读数块里两项的名字（如「胎压」「胎温」）。不传就只用单位，避免出现「平均 %」这种半截文案。
    label: String = "",
    secondLabel: String = "",
    // 标题下的描述：胎压页用来写「最后更新 11/24 20:11」，为空时退回单位串。
    subtitle: String = "",
) {
    val context = LocalContext.current
    val rows = remember(points) {
        rideChartRows(points, -Double.MAX_VALUE)
    }
    val valid = remember(rows) { rows.filter { it.value?.isFinite() == true } }
    var selectedTime by remember(rows) { mutableStateOf<Long?>(null) }
    // 探针只在手指按着时显示；抬手后不再常驻，避免被误当成图表上的永久标记。
    var probing by remember(rows) { mutableStateOf(false) }
    val chosen = valid.firstOrNull { it.timeMs == selectedTime }
    val colors = COUITheme.colorScheme
    val primary = colors.primary
    val grid = colors.divider
    val labels = colors.labelSecondary
    val captionSize = COUITheme.textStyles.bodyS.fontSize
    val description = context.getString(R.string.ch_chart_accessibility, title, valid.size)
    Column(modifier = modifier) {
        BasicComponent(
            title = title,
            summary = subtitle.ifBlank { if (secondUnit.isBlank()) unit else "$unit · $secondUnit" },
        )
        if (valid.isEmpty()) {
            BasicComponent(summary = context.getString(R.string.ch_no_samples))
        } else {
            val secondRows = remember(second) {
                rideChartRows(second.orEmpty(), -Double.MAX_VALUE)
            }
            val secondValid = remember(secondRows) { secondRows.filter { it.value?.isFinite() == true } }
            val primarySegments = remember(rows, maxGapMs) { rideChartSegments(rows, maxGapMs ?: Long.MAX_VALUE) }
            val secondarySegments = remember(secondRows, maxGapMs) { rideChartSegments(secondRows, maxGapMs ?: Long.MAX_VALUE) }
            val from = rows.first().timeMs
            val to = rows.last().timeMs
            val span = (to - from).coerceAtLeast(1L).toDouble()
            val actualMin = valid.minOf { it.value!! }
            val actualMax = valid.maxOf { it.value!! }
            // 下限：显式给就用固定值；没给且数据全部 ≥0（电量/功率/电流这类）就钉在 0，
            // 避免 70~80% 的电量被画成一条贴顶的直线。
            val low = fixedMin ?: if (actualMin >= 0) 0.0 else actualMin
            val rawHigh = fixedMax ?: actualMax
            // 顶部留空：固定上限（比如电量 100%）不再额外抬高，否则 100% 会超出刻度；
            // 自适应时抬 12%（至少抬一档），最高点就不会顶到边框。
            val high = if (fixedMax != null) {
                if (rawHigh == low) low + 1.0 else rawHigh
            } else {
                if (rawHigh == low) low + max(abs(low) * 0.12, 1.0) else rawHigh + (rawHigh - low) * 0.12
            }
            val ySpan = (high - low).takeIf { it > 0 && it.isFinite() } ?: 1.0
            val secondLow = if (secondValid.isEmpty()) 0.0 else min(0.0, secondValid.minOf { it.value!! })
            val secondHigh = if (secondValid.isEmpty()) 1.0 else {
                val max = secondValid.maxOf { it.value!! }
                if (max == secondLow) secondLow + 1.0 else max + (max - secondLow) * 0.12
            }
            val secondSpan = (secondHigh - secondLow).takeIf { it > 0 && it.isFinite() } ?: 1.0
            // COUI Colors 没有 tertiary 槽，第二序列用 primary 的高亮变体区分（同色系不同明度）。
            val secondaryColor = primary.copy(alpha = 0.55f)
            var size by remember { mutableStateOf(IntSize.Zero) }
            val measurer = rememberTextMeasurer()
            // 左边距按「最宽的那个刻度文字」实测宽度算，而不是固定 58dp：
            // 量程 0~3 bar 时以前左边空掉近三分之一宽度（用户反馈左边距太大）。
            val tickValues = remember(low, high) { (0..4).map { low + ySpan * it / 4.0 } }
            val tickLabels = remember(tickValues) { tickValues.map { couiHistoryNumber(it) } }
            val labelStyle = androidx.compose.ui.text.TextStyle(fontSize = captionSize)
            val density = androidx.compose.ui.platform.LocalDensity.current
            val secondTickLabels = remember(secondLow, secondSpan, secondValid.isNotEmpty()) {
                if (secondValid.isEmpty()) emptyList() else
                    (0..4).map { couiHistoryNumber(secondLow + secondSpan * it / 4.0, 1) }
            }
            fun axisWidth(ticks: List<String>): Float {
                val widest = ticks.maxOfOrNull { measurer.measure(it, labelStyle).size.width } ?: 0
                return widest + with(density) { 6.dp.toPx() }
            }
            val leftPad = axisWidth(tickLabels)
            val rightPad = axisWidth(secondTickLabels)
            val plotRight = max(leftPad + 1f, size.width - rightPad)
            val plotTop = with(density) { 14.dp.toPx() }
            val plotBottom = size.height - with(density) { 30.dp.toPx() }
            val budget = max(8, (plotRight - leftPad).toInt())
            val primaryFit = remember(primarySegments, from, to, budget) {
                prepareHistoryChartFit(primarySegments, from, to, budget)
            }
            val secondaryFit = remember(secondarySegments, from, to, budget) {
                prepareHistoryChartFit(secondarySegments, from, to, budget)
            }
            val primaryPath = remember(primaryFit, leftPad, plotRight, plotTop, plotBottom, low, ySpan) {
                prepareChartPath(primaryFit) { point ->
                    Offset((leftPad + point.x * (plotRight - leftPad)).toFloat(),
                        (plotBottom - (point.y - low) / ySpan * (plotBottom - plotTop)).toFloat())
                }
            }
            val secondaryPath = remember(secondaryFit, leftPad, plotRight, plotTop, plotBottom, secondLow, secondSpan) {
                prepareChartPath(secondaryFit) { point ->
                    Offset((leftPad + point.x * (plotRight - leftPad)).toFloat(),
                        (plotBottom - (point.y - secondLow) / secondSpan * (plotBottom - plotTop)).toFloat())
                }
            }
            Canvas(
                modifier = Modifier.fillMaxWidth().height(230.dp)
                    .onSizeChanged { size = it }
                    .semantics { contentDescription = description }
                    // 探针手势：按住图表并横向拖动可连续预览采样点，抬手即退出。
                    .pointerInput(rows, size, leftPad, rightPad) {
                        fun pick(x: Float) {
                            val left = leftPad
                            val right = max(left + 1f, size.width - rightPad)
                            val fraction = ((x - left) / (right - left)).coerceIn(0f, 1f)
                            // 坐标只用于最近真实点查找，不生成或存储插值时间。
                            selectedTime = pickNearest(valid, from, span, fraction)?.timeMs
                        }
                        detectDragGesturesAfterLongPress(
                            onDragStart = { offset -> probing = true; pick(offset.x) },
                            onDrag = { change, _ -> pick(change.position.x); change.consume() },
                            onDragEnd = { probing = false; selectedTime = null },
                            onDragCancel = { probing = false; selectedTime = null },
                        )
                    },
            ) {
                val left = leftPad
                val right = plotRight
                // 顶部留白与预计算路径使用同一套像素坐标。
                val top = plotTop
                val bottom = plotBottom
                fun x(time: Long) = if (to == from) (left + right) / 2f else (left + (time - from) / span * (right - left)).toFloat()
                fun y(value: Double) = (bottom - (value - low) / ySpan * (bottom - top)).toFloat()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = labels.toArgb(); textSize = captionSize.toPx() }
                for (step in 0..4) {
                    val py = y(tickValues[step])
                    drawLine(grid, Offset(left, py), Offset(right, py), strokeWidth = 1.dp.toPx())
                    paint.textAlign = Paint.Align.RIGHT
                    paint.color = labels.toArgb()
                    drawContext.canvas.nativeCanvas.drawText(tickLabels[step], left - 3.dp.toPx(), py + 4.dp.toPx(), paint)
                    // 第二序列有独立量纲（比如胎温 °C 对胎压 bar），所以右轴单独标刻度，
                    // 否则两条线叠在一起会让人误读成同一单位。
                    if (secondTickLabels.isNotEmpty()) {
                        paint.textAlign = Paint.Align.LEFT
                        paint.color = secondaryColor.toArgb()
                        drawContext.canvas.nativeCanvas.drawText(
                            secondTickLabels[step], right + 3.dp.toPx(), py + 4.dp.toPx(), paint,
                        )
                        paint.color = labels.toArgb()
                    }
                }
                drawChartFit(primaryPath, primary, gapColor = labels.copy(alpha = 0.55f))
                drawChartFit(secondaryPath, secondaryColor, gapColor = labels.copy(alpha = 0.55f))
                // 探针：竖线 + 选中点放大，只在手指按着时画。
                if (probing) chosen?.let { point ->
                    val px = x(point.timeMs)
                    drawLine(labels.copy(alpha = 0.6f), Offset(px, top), Offset(px, bottom),
                        strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())))
                    val py = y(point.value!!)
                    drawCircle(colors.backgroundWithCard, 6.dp.toPx(), Offset(px, py))
                    drawCircle(primary, 4.dp.toPx(), Offset(px, py))
                }
                drawChartTimes(paint, from, to, left, right)
            }
            // 读数块常显：探针期间显示该时刻读数，否则显示整段平均值。
            val secondChosen = if (probing && chosen != null) {
                secondValid.binarySearchBy(chosen.timeMs) { it.timeMs }.takeIf { it >= 0 }?.let(secondValid::get)
            } else null
            val readoutText = when {
                probing && chosen != null -> listOfNotNull(
                    formatReadout(label, chosen.displayedValue ?: chosen.value!!, unit),
                    secondChosen?.value?.let { formatReadout(secondLabel, it, secondUnit) },
                    chosen.odoMeters?.let { context.getString(R.string.ch_mileage_at_point, couiHistoryNumber(it / 1000.0, 2)) },
                ).joinToString("  ·  ")
                else -> listOfNotNull(
                    valid.takeIf { it.isNotEmpty() }?.let {
                        formatReadout(
                            if (label.isBlank()) context.getString(R.string.ch_chart_average)
                            else context.getString(R.string.ch_avg_of, label),
                            it.sumOf { point -> point.value!! } / it.size, unit,
                        )
                    },
                    secondValid.takeIf { it.isNotEmpty() }?.let {
                        formatReadout(
                            if (secondLabel.isBlank()) context.getString(R.string.ch_chart_average)
                            else context.getString(R.string.ch_avg_of, secondLabel),
                            it.sumOf { point -> point.value!! } / it.size, secondUnit,
                        )
                    },
                ).joinToString("  ·  ")
            }
            BasicComponent(
                title = if (probing && chosen != null) couiHistoryTime(chosen.timeMs)
                    else context.getString(R.string.ch_chart_average),
                summary = readoutText.ifBlank { context.getString(R.string.ch_no_samples) },
            )
        }
    }
}

/** 按下位置（0..1）→ 最近的可见采样点；用时间比例查，不插值。 */
private fun pickNearest(valid: List<CouiHistoryPoint>, from: Long, span: Double, fraction: Float): CouiHistoryPoint? {
    if (valid.isEmpty()) return null
    val target = from + fraction * span
    return valid.minByOrNull { abs(it.timeMs - target) }
}

/**
 * One pass over a time-ordered, already split run. Each time bucket retains its
 * first/last observations and extrema, within [maxPoints]; probe data is untouched.
 */
internal fun downsample(points: List<CouiHistoryPoint>, maxPoints: Int): List<CouiHistoryPoint> {
    if (points.size <= maxPoints || maxPoints < 8) return points
    val bucketCount = maxPoints / 4
    val firstTime = points.first().timeMs
    val span = (points.last().timeMs - firstTime).coerceAtLeast(1L).toDouble()
    val kept = ArrayList<CouiHistoryPoint>(maxPoints)
    var bucket = -1
    var first = 0
    var last = 0
    var minimum = 0
    var maximum = 0
    fun flush() {
        if (bucket < 0) return
        for (index in listOf(first, minimum, maximum, last).distinct().sorted()) kept += points[index]
    }
    for (index in points.indices) {
        val point = points[index]
        val nextBucket = (((point.timeMs - firstTime) / span) * bucketCount).toInt().coerceIn(0, bucketCount - 1)
        if (nextBucket != bucket) {
            flush()
            bucket = nextBucket
            first = index
            minimum = index
            maximum = index
        }
        if ((point.value ?: Double.POSITIVE_INFINITY) < (points[minimum].value ?: Double.POSITIVE_INFINITY)) minimum = index
        if ((point.value ?: Double.NEGATIVE_INFINITY) > (points[maximum].value ?: Double.NEGATIVE_INFINITY)) maximum = index
        last = index
    }
    flush()
    return kept
}

/** 平滑线段先按原始断点分段，再降采样和拟合；探针始终读取原始样本。 */
internal fun prepareHistoryChartFit(
    segments: List<List<CouiHistoryPoint>>,
    from: Long,
    to: Long,
    budget: Int,
): List<CouiCurveRun> = segments.flatMap { segment ->
    couiShapePreservingRuns(downsample(segment, budget).map { point ->
        CouiCurvePoint(
            rideChartTimeFraction(point.timeMs, from, to),
            (point.displayedValue ?: point.value)!!,
        )
    })
}

/** Immutable-by-convention pixel geometry, built only when data or viewport changes. */
internal data class CouiPreparedChart(
    val path: Path,
    val singletons: List<Offset>,
    val gaps: List<Pair<Offset, Offset>>,
)

internal fun prepareChartPath(
    runs: List<CouiCurveRun>,
    project: (CouiCurvePoint) -> Offset,
): CouiPreparedChart {
    val path = Path()
    val singletons = ArrayList<Offset>()
    val gaps = ArrayList<Pair<Offset, Offset>>()
    var previous: Offset? = null
    for (run in runs) {
        val first = run.points.firstOrNull()?.let(project) ?: continue
        previous?.let { gaps += it to first }
        if (run.cubics.isEmpty()) singletons += first else {
            path.moveTo(first.x, first.y)
            for (cubic in run.cubics) {
                val c1 = project(cubic.control1)
                val c2 = project(cubic.control2)
                val end = project(cubic.end)
                path.cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
            }
        }
        previous = project(run.points.last())
    }
    return CouiPreparedChart(path, singletons, gaps)
}

/** Draw-only: no sample reduction, fitting, point mapping, or Path allocation per frame. */
internal fun DrawScope.drawChartFit(prepared: CouiPreparedChart, color: Color, gapColor: Color? = null) {
    drawPath(prepared.path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    prepared.singletons.forEach { drawCircle(color, 2.5.dp.toPx(), it) }
    if (gapColor != null) prepared.gaps.forEach { (start, end) ->
        drawLine(gapColor, start, end, strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())))
    }
}

internal fun DrawScope.drawChartTimes(paint: Paint, from: Long, to: Long, left: Float, right: Float) {
    val canvas = drawContext.canvas.nativeCanvas
    val a = couiHistoryTime(from, short = true)
    val b = couiHistoryTime(to, short = true)
    val y = size.height - 6.dp.toPx()
    val width = right - left
    paint.textAlign = Paint.Align.LEFT
    if (from == to || width <= 1f) {
        if (paint.measureText(a) <= width) canvas.drawText(a, left, y, paint)
    } else if (paint.measureText(a) + paint.measureText(b) + 6.dp.toPx() <= width) {
        canvas.drawText(a, left, y, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(b, right, y, paint)
    } else {
        // Separate baselines on narrow viewports rather than overlap the labels.
        if (paint.measureText(a) <= width) canvas.drawText(a, left, y - paint.fontSpacing, paint)
        paint.textAlign = Paint.Align.RIGHT
        if (paint.measureText(b) <= width) canvas.drawText(b, right, y, paint)
    }
}

/** 本地无底图经纬度简图；触控缩放平移，点击选取原始轨迹点。 */
@Composable
internal fun CouiTrackChart(
    points: List<CouiTrackPoint>,
    modifier: Modifier = Modifier,
    onSelected: (CouiTrackPoint?) -> Unit = {},
) {
    val context = LocalContext.current
    val rows = remember(points) { points.filter { it.longitude.isFinite() && it.latitude.isFinite() && it.longitude in -180.0..180.0 && it.latitude in -85.0..85.0 } }
    var scale by remember(points) { mutableStateOf(1f) }
    var pan by remember(points) { mutableStateOf(Offset.Zero) }
    var selected by remember(points) { mutableStateOf<Int?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val primary = COUITheme.colorScheme.primary
    val secondary = COUITheme.colorScheme.labelSecondary
    val divider = COUITheme.colorScheme.divider
    val normalized = remember(rows) {
        if (rows.isEmpty()) emptyList() else {
            val mercator = rows.map { point ->
                val x = Math.toRadians(point.longitude)
                val y = ln(tan(Math.PI / 4 + Math.toRadians(point.latitude) / 2))
                x to y
            }
            val minX = mercator.minOf { it.first }; val maxX = mercator.maxOf { it.first }
            val minY = mercator.minOf { it.second }; val maxY = mercator.maxOf { it.second }
            val span = max(maxX - minX, maxY - minY).coerceAtLeast(0.000001)
            val cx = (maxX + minX) / 2; val cy = (maxY + minY) / 2
            mercator.map { (x, y) -> Offset(((x - cx) / span).toFloat(), (-(y - cy) / span).toFloat()) }
        }
    }
    fun screenPoint(index: Int): Offset {
        val dimension = min(canvasSize.width, canvasSize.height) * 0.82f
        val center = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
        return center + normalized[index] * (dimension * scale) + pan
    }
    Column(modifier = modifier) {
        BasicComponent(title = context.getString(R.string.ch_track_title), summary = context.getString(R.string.ch_track_notice))
        if (rows.isEmpty()) BasicComponent(summary = context.getString(R.string.ch_no_track))
        else {
            Canvas(
                modifier = Modifier.fillMaxWidth().height(290.dp).padding(horizontal = 16.dp)
                    .onSizeChanged { canvasSize = it }
                    .semantics { contentDescription = context.getString(R.string.ch_track_accessibility, rows.size) }
                    .pointerInput(rows, scale, pan, canvasSize) {
                        detectTapGestures { location ->
                            selected = normalized.indices.minByOrNull { (screenPoint(it) - location).getDistanceSquared() }
                            onSelected(selected?.let { rows[it] })
                        }
                    }
                    .pointerInput(rows) {
                        detectTransformGestures { centroid, movement, zoom, _ ->
                            val next = (scale * zoom).coerceIn(0.5f, 12f)
                            val center = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
                            val factor = next / scale
                            pan = ((pan - (centroid - center)) * factor + (centroid - center) + movement).let {
                                Offset(it.x.coerceIn(-canvasSize.width * 8f, canvasSize.width * 8f), it.y.coerceIn(-canvasSize.height * 8f, canvasSize.height * 8f))
                            }
                            scale = next
                        }
                    },
            ) {
                for (step in 0..4) {
                    drawLine(divider, Offset(size.width * step / 4, 0f), Offset(size.width * step / 4, size.height))
                    drawLine(divider, Offset(0f, size.height * step / 4), Offset(size.width, size.height * step / 4))
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
                for (index in 1 until rows.size) {
                    val previous = rows[index - 1]
                    val current = rows[index]
                    val timeGap = previous.timeMs != null && current.timeMs != null && (current.timeMs - previous.timeMs !in 1..300_000L)
                    val missing = current.gapBefore || timeGap
                    drawLine(if (missing) secondary else primary, screenPoint(index - 1), screenPoint(index),
                        strokeWidth = 2.dp.toPx(), pathEffect = if (missing) dash else null)
                }
                drawCircle(primary, 5.dp.toPx(), screenPoint(0))
                drawCircle(secondary, 5.dp.toPx(), screenPoint(rows.lastIndex))
                selected?.let { drawCircle(primary, 8.dp.toPx(), screenPoint(it)) }
            }
            BasicComponent(title = context.getString(R.string.ch_reset_track), onClick = { scale = 1f; pan = Offset.Zero })
            selected?.let { index ->
                val point = rows[index]
                BasicComponent(title = context.getString(R.string.ch_track_point, index + 1, rows.size), summary = buildString {
                    append(context.getString(R.string.ch_coordinates, couiHistoryNumber(point.longitude, 6), couiHistoryNumber(point.latitude, 6)))
                    point.timeMs?.let { append("\n"); append(couiHistoryTime(it)) }
                    point.speedKmh?.let { append("\n"); append(context.getString(R.string.ch_speed_value, couiHistoryNumber(it))) }
                    point.distanceMeters?.let { append("\n"); append(context.getString(R.string.ch_distance_meters, couiHistoryNumber(it))) }
                })
            }
        }
    }
}


/**
 * 多指标同图（原版充电曲线的多序列口径）。
 *
 * 用户要求：「本段充电曲线需要展示电流、电压、功率电量，可以选择开和关；默认显示功率和电量；
 * 这些数据最低都是 0，最高按实际情况自适应；顶部要留空，不能直接到顶」。
 *
 * 实现口径：
 *  · 每条序列**各自归一化**（0 起、峰值留 12% 顶部余量），量纲不同也不互相压平；
 *  · 关掉的序列完全不画、也不进探针读数；
 *  · 探针按下时给出该时刻每条可见序列的具体值，抬手消失。
 */
internal data class CouiChartSeries(
    val label: String,
    val unit: String,
    val points: List<CouiHistoryPoint>,
    val colorIndex: Int,
)

@Composable
internal fun CouiMultiSeriesChart(
    series: List<CouiChartSeries>,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 230.dp,
) {
    val context = LocalContext.current
    val colors = COUITheme.colorScheme
    val palette = listOf(
        colors.primary,
        colors.primary.copy(alpha = 0.62f),
        colors.primary.copy(alpha = 0.42f),
        colors.primary.copy(alpha = 0.85f),
    )
    val grid = colors.divider
    val labels = colors.labelSecondary
    val captionSize = COUITheme.textStyles.bodyS.fontSize
    // 只用有有效读数的序列建坐标系；全空就退化成一句说明。
    val prepared = remember(series) {
        series.mapNotNull { item ->
            val rows = item.points.filter { it.timeMs > 0 && it.value?.isFinite() == true }.sortedBy { it.timeMs }
            if (rows.isEmpty()) null else item to rows
        }
    }
    if (prepared.isEmpty()) {
        Column(modifier) { BasicComponent(summary = context.getString(R.string.ch_no_samples)) }
        return
    }
    val from = prepared.minOf { it.second.first().timeMs }
    val to = prepared.maxOf { it.second.last().timeMs }
    val segments = remember(prepared) {
        prepared.map { (item, _) -> chargeChartSegments(rideChartRows(item.points, -Double.MAX_VALUE)) }
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val sampleTimes = remember(prepared) { prepared.flatMap { (_, rows) -> rows.map { it.timeMs } }.distinct().sorted() }
    var selectedTime by remember(prepared) { mutableStateOf<Long?>(null) }
    val probeRows = selectedTime?.let { time ->
        prepared.mapNotNull { (item, rows) ->
            rows.binarySearchBy(time) { it.timeMs }.takeIf { it >= 0 }?.let { item to rows[it] }
        }
    }.orEmpty()
    // 每条序列的「0 起 + 顶部留 12%」量程，绘制与刻度共用同一套，避免两处算错。
    fun rangeOf(rows: List<CouiHistoryPoint>): Pair<Double, Double> {
        val minV = min(0.0, rows.minOf { it.value!! })
        val maxV = rows.maxOf { it.value!! }
        val high = if (maxV == minV) minV + 1.0 else maxV + (maxV - minV) * 0.12
        val span = (high - minV).takeIf { it > 0 } ?: 1.0
        return minV to span
    }
    val ranges = remember(prepared) { prepared.map { rangeOf(it.second) } }
    // 刻度：第一条序列用左轴、第二条用右轴（各自颜色标注），其余序列只画线不标轴，
    // 否则四条量纲不同的序列抢一个轴会互相误导。用户反馈「左右都没有刻度」，就是这里补的。
    val measurer = rememberTextMeasurer()
    val labelStyle = androidx.compose.ui.text.TextStyle(fontSize = captionSize)
    val density = androidx.compose.ui.platform.LocalDensity.current
    fun axisLabels(rows: List<CouiHistoryPoint>): List<String> {
        val (minV, span) = rangeOf(rows)
        return (0..4).map { couiHistoryNumber(minV + span * it / 4.0, 1) }
    }
    val leftLabels = remember(prepared) { axisLabels(prepared[0].second) }
    val rightLabels = remember(prepared) {
        if (prepared.size > 1) axisLabels(prepared[1].second) else emptyList()
    }
    fun widthOf(texts: List<String>): Float = with(density) {
        (texts.maxOfOrNull { measurer.measure(it, labelStyle).size.width } ?: 0) + 8.dp.toPx()
    }
    val leftPad = remember(leftLabels, density, labelStyle) { widthOf(leftLabels) }
    val rightPad = remember(rightLabels, density, labelStyle) {
        if (rightLabels.isEmpty()) with(density) { 8.dp.toPx() } else widthOf(rightLabels)
    }
    val plotRight = max(leftPad + 1f, size.width - rightPad)
    val plotTop = with(density) { 14.dp.toPx() }
    val plotBottom = size.height - with(density) { max(30.dp.toPx(), captionSize.toPx() * 2.4f + 12.dp.toPx()) }
    val budget = max(8, (plotRight - leftPad).toInt())
    val fits = remember(segments, from, to, budget) {
        segments.map { prepareHistoryChartFit(it, from, to, budget) }
    }
    val paths = remember(fits, ranges, leftPad, plotRight, plotTop, plotBottom) {
        fits.mapIndexed { index, fit ->
            val (minV, ySpan) = ranges[index]
            prepareChartPath(fit) { point ->
                Offset((leftPad + point.x * (plotRight - leftPad)).toFloat(),
                    (plotBottom - (point.y - minV) / ySpan * (plotBottom - plotTop)).toFloat())
            }
        }
    }
    Canvas(
        modifier = modifier.fillMaxWidth().height(height)
            .onSizeChanged { size = it }
            // 探针手势：按住图表并横向拖动连续预览，抬手退出。
            .pointerInput(sampleTimes, size, leftPad, rightPad) {
                fun pick(x: Float) {
                    val right = max(leftPad + 1f, size.width - rightPad)
                    val fraction = ((x - leftPad) / (right - leftPad)).coerceIn(0f, 1f)
                    val target = from + fraction * (to - from).toDouble()
                    selectedTime = sampleTimes.minByOrNull { abs(it - target) }
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset -> pick(offset.x) },
                    onDrag = { change, _ -> pick(change.position.x); change.consume() },
                    onDragEnd = { selectedTime = null },
                    onDragCancel = { selectedTime = null },
                )
            },
    ) {
        val left = leftPad
        val right = plotRight
        val top = plotTop
        val bottom = plotBottom
        val span = (to - from).coerceAtLeast(1L).toDouble()
        fun x(t: Long) = if (to == from) (left + right) / 2f else (left + (t - from) / span * (right - left)).toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = labels.toArgb(); textSize = captionSize.toPx() }
        for (step in 0..4) {
            val py = top + (bottom - top) * step / 4f
            drawLine(grid, Offset(left, py), Offset(right, py), strokeWidth = 1.dp.toPx())
            // 左轴：第一条序列（顶部是最大值，所以倒序取）。
            paint.textAlign = Paint.Align.RIGHT
            paint.color = palette[prepared[0].first.colorIndex % palette.size].toArgb()
            drawContext.canvas.nativeCanvas.drawText(
                leftLabels[4 - step], left - 6.dp.toPx(), py + 4.dp.toPx(), paint)
            if (rightLabels.isNotEmpty()) {
                paint.textAlign = Paint.Align.LEFT
                paint.color = palette[prepared[1].first.colorIndex % palette.size].toArgb()
                drawContext.canvas.nativeCanvas.drawText(
                    rightLabels[4 - step], right + 6.dp.toPx(), py + 4.dp.toPx(), paint)
            }
        }
        prepared.forEachIndexed { index, (item, _) ->
            drawChartFit(paths[index], palette[item.colorIndex % palette.size], labels.copy(alpha = 0.55f))
        }
        // Only show readings recorded at the same timestamp as the probe line.
        selectedTime?.let { time ->
            val px = x(time)
            drawLine(labels.copy(alpha = 0.6f), Offset(px, top), Offset(px, bottom), strokeWidth = 1.dp.toPx())
            probeRows.forEach { (item, point) ->
                val index = prepared.indexOfFirst { it.first == item }
                val (minV, ySpan) = ranges[index]
                val py = (bottom - (point.value!! - minV) / ySpan * (bottom - top)).toFloat()
                drawCircle(colors.backgroundWithCard, 6.dp.toPx(), Offset(px, py))
                drawCircle(palette[item.colorIndex % palette.size], 4.dp.toPx(), Offset(px, py))
            }
        }
        paint.color = labels.toArgb()
        drawChartTimes(paint, from, to, left, right)
    }
    // 读数块常显（与折线图一致）：按住看该时刻，松手看整段平均，避免页面跳动。
    val time = selectedTime
    val readout = if (time != null) {
        couiHistoryTime(time) to probeRows.joinToString("  ·  ") { (item, point) ->
            formatReadout(item.label, point.displayedValue ?: point.value!!, item.unit)
        }
    } else {
        context.getString(R.string.ch_chart_average) to prepared.joinToString("  ·  ") { (item, points) ->
            formatReadout(
                context.getString(R.string.ch_avg_of, item.label),
                points.sumOf { it.value!! } / points.size,
                item.unit,
            )
        }
    }
    BasicComponent(title = readout.first, summary = readout.second)
}

/** 读数块的一行：有名字就写「胎压 2.0 bar」，没名字只写「2.0 bar」。 */
private fun formatReadout(label: String, value: Double, unit: String): String {
    val number = couiHistoryNumber(value)
    return when {
        label.isBlank() && unit.isBlank() -> number
        label.isBlank() -> "$number $unit"
        unit.isBlank() -> "$label $number"
        else -> "$label $number $unit"
    }
}

internal fun couiHistoryNumber(number: Double, digits: Int = 2): String = NumberFormat.getNumberInstance().apply {
    maximumFractionDigits = digits
}.format(number)

internal fun couiHistoryTime(timeMs: Long, short: Boolean = false): String = if (short)
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timeMs))
else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(timeMs))
