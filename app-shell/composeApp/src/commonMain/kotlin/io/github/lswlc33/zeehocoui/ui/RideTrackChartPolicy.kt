package io.github.lswlc33.zeehocoui.ui

internal fun androidRideChartRows(points: List<AndroidRidePoint>, minimum: Double, maximum: Double = Double.MAX_VALUE): List<AndroidRidePoint> =
    points.filter { it.timeMs > 0 }.map { point ->
        point.copy(value = point.value?.takeIf { it.isFinite() && it in minimum..maximum })
    }.groupBy { it.timeMs }.map { (_, rows) ->
        rows.last().copy(
            gapBefore = rows.any { it.gapBefore } || rows.dropLast(1).any { it.value == null },
            hardGapBefore = rows.any { it.gapBefore && it.hardGapBefore } || rows.dropLast(1).any { it.value == null },
        )
    }.sortedBy { it.timeMs }

/** Break before drawing/downsampling so even a one-point gap cannot be hidden in a dense bucket. */
internal fun androidRideChartSegments(rows: List<AndroidRidePoint>, maxGapMs: Long = ANDROID_RIDE_CHART_MAX_GAP_MS): List<List<AndroidRidePoint>> {
    val segments = mutableListOf<List<AndroidRidePoint>>()
    var current = mutableListOf<AndroidRidePoint>()
    rows.forEach { point ->
        if (point.value?.isFinite() != true) {
            if (current.isNotEmpty()) segments += current
            current = mutableListOf()
        } else {
            if (point.gapBefore || (current.lastOrNull()?.let { point.timeMs - it.timeMs > maxGapMs } == true)) {
                if (current.isNotEmpty()) segments += current
                current = mutableListOf()
            }
            current += point
        }
    }
    if (current.isNotEmpty()) segments += current
    return segments
}

/** Drawing-only min/max reduction inside one already-separated segment; probes must use original rows. */
internal fun androidRideChartDecimateSegment(rows: List<AndroidRidePoint>, pixelColumns: Int): List<AndroidRidePoint> {
    if (rows.size <= pixelColumns.coerceAtLeast(1) * 2 || pixelColumns <= 0) return rows
    val from = rows.first().timeMs
    val span = (rows.last().timeMs - from).toDouble()
    if (span <= 0.0) return rows
    val result = ArrayList<AndroidRidePoint>(pixelColumns * 2 + 2)
    var start = 0
    while (start < rows.size) {
        val bucket = ((rows[start].timeMs - from) / span * pixelColumns).toInt().coerceIn(0, pixelColumns - 1)
        var end = start + 1
        while (end < rows.size && ((rows[end].timeMs - from) / span * pixelColumns).toInt().coerceIn(0, pixelColumns - 1) == bucket) end++
        var minimum = start; var maximum = start
        for (index in start + 1 until end) {
            if (rows[index].value!! < rows[minimum].value!!) minimum = index
            if (rows[index].value!! > rows[maximum].value!!) maximum = index
        }
        listOf(start, minimum, maximum, end - 1).distinct().sorted().forEach { index ->
            if (result.lastOrNull()?.timeMs != rows[index].timeMs) result += rows[index]
        }
        start = end
    }
    return result
}

/** Visual controls only: fit sampled points without introducing measurements or exceeding adjacent bounds. */
internal fun androidRideChartFitControlValue(
    previous: AndroidRidePoint?,
    start: AndroidRidePoint,
    end: AndroidRidePoint,
    next: AndroidRidePoint?,
    controlAtStart: Boolean,
    maxGapMs: Long = ANDROID_RIDE_CHART_MAX_GAP_MS,
): Double {
    val startValue = start.value?.takeIf { it.isFinite() } ?: return Double.NaN
    val endValue = end.value?.takeIf { it.isFinite() } ?: return Double.NaN
    val interval = end.timeMs - start.timeMs
    if (interval <= 0L) return if (controlAtStart) startValue else endValue

    val secant = (endValue - startValue) / interval.toDouble()
    val tangent = if (controlAtStart) {
        val before = previous
        val beforeValue = before?.value?.takeIf { it.isFinite() }
        val beforeSpan = before?.let { start.timeMs - it.timeMs }
        if (before != null && beforeValue != null && beforeSpan != null && beforeSpan in 1..maxGapMs && !start.gapBefore) {
            (endValue - beforeValue) / (end.timeMs - before.timeMs).toDouble()
        } else secant
    } else {
        val after = next
        val afterValue = after?.value?.takeIf { it.isFinite() }
        val afterSpan = after?.let { it.timeMs - end.timeMs }
        if (after != null && afterValue != null && afterSpan != null && afterSpan in 1..maxGapMs && !after.gapBefore) {
            (afterValue - startValue) / (after.timeMs - start.timeMs).toDouble()
        } else secant
    }
    val control = if (controlAtStart) startValue + tangent * interval / 3.0 else endValue - tangent * interval / 3.0
    return control.coerceIn(minOf(startValue, endValue), maxOf(startValue, endValue))
}

/** Both traces use this union and the same timestamp fraction, including SOC-only or speed-only histories. */
internal fun androidRideChartTimes(speed: List<AndroidRidePoint>, soc: List<AndroidRidePoint>): List<Long> =
    (speed + soc).map { it.timeMs }.distinct().sorted()

internal fun androidRideChartTimeFraction(timeMs: Long, from: Long, to: Long): Double =
    if (from == to) 0.5 else (timeMs - from).toDouble() / (to - from).toDouble()

/** A cursor readout is either a recorded value or a visibly marked, bounded preview. */
internal data class AndroidRideChartProbe(val value: Double, val interpolated: Boolean)

/** Interpolate only between adjacent valid samples; a null row, gap, or long interval stays unknown. */
internal fun androidRideChartProbeAt(
    rows: List<AndroidRidePoint>,
    timeMs: Long,
    maxGapMs: Long = ANDROID_RIDE_CHART_MAX_GAP_MS,
): AndroidRideChartProbe? {
    val exactIndex = rows.binarySearchBy(timeMs) { it.timeMs }
    if (exactIndex >= 0) {
        val value = rows[exactIndex].value?.takeIf { it.isFinite() } ?: return null
        return AndroidRideChartProbe(value, interpolated = false)
    }

    val rightIndex = -exactIndex - 1
    val left = rows.getOrNull(rightIndex - 1) ?: return null
    val right = rows.getOrNull(rightIndex) ?: return null
    val leftValue = left.value?.takeIf { it.isFinite() } ?: return null
    val rightValue = right.value?.takeIf { it.isFinite() } ?: return null
    val span = right.timeMs - left.timeMs
    if (span !in 1..maxGapMs || right.gapBefore) return null

    val fraction = (timeMs - left.timeMs).toDouble() / span.toDouble()
    val previous = rows.getOrNull(rightIndex - 2)
    val next = rows.getOrNull(rightIndex + 1)
    val controlStart = androidRideChartFitControlValue(previous, left, right, next, controlAtStart = true, maxGapMs)
    val controlEnd = androidRideChartFitControlValue(previous, left, right, next, controlAtStart = false, maxGapMs)
    val inverse = 1.0 - fraction
    val value = inverse * inverse * inverse * leftValue +
        3.0 * inverse * inverse * fraction * controlStart +
        3.0 * inverse * fraction * fraction * controlEnd +
        fraction * fraction * fraction * rightValue
    return AndroidRideChartProbe(value, interpolated = true)
}

internal fun androidRideChartValueAt(rows: List<AndroidRidePoint>, timeMs: Long): Double? =
    androidRideChartProbeAt(rows, timeMs)?.value

internal data class AndroidRideChartSelectionTrack(
    val rows: List<AndroidRidePoint>,
    val minimum: Double,
    val maximum: Double,
    val rangeFloor: Double = 1.0,
    val maxGapMs: Long = ANDROID_RIDE_CHART_MAX_GAP_MS,
    val linear: Boolean = false,
)

/** Linear preview for the existing straight-segment telemetry chart. */
internal fun androidRideChartLinearProbeAt(
    rows: List<AndroidRidePoint>, timeMs: Long, maxGapMs: Long = ANDROID_RIDE_CHART_MAX_GAP_MS,
): AndroidRideChartProbe? {
    val exactIndex = rows.binarySearchBy(timeMs) { it.timeMs }
    if (exactIndex >= 0) {
        val value = rows[exactIndex].value?.takeIf { it.isFinite() } ?: return null
        return AndroidRideChartProbe(value, interpolated = false)
    }
    val rightIndex = -exactIndex - 1
    val left = rows.getOrNull(rightIndex - 1) ?: return null
    val right = rows.getOrNull(rightIndex) ?: return null
    val leftValue = left.value?.takeIf { it.isFinite() } ?: return null
    val rightValue = right.value?.takeIf { it.isFinite() } ?: return null
    val span = right.timeMs - left.timeMs
    if (span !in 1..maxGapMs || right.gapBefore) return null
    val fraction = (timeMs - left.timeMs).toDouble() / span
    return AndroidRideChartProbe(leftValue + (rightValue - leftValue) * fraction, interpolated = true)
}

/** Select a bounded trace by time. UI callers may make the entire plot vertically interactive. */
internal fun androidRideChartSelectionTimeAt(
    xFraction: Double,
    yFraction: Double,
    from: Long,
    to: Long,
    tracks: List<AndroidRideChartSelectionTrack>,
    hitToleranceFraction: Double = 0.14,
    verticalPaddingFraction: Double = 8.0 / 180.0,
    wholePlot: Boolean = false,
): Long? {
    if (from > to || !xFraction.isFinite() || !yFraction.isFinite() || yFraction !in 0.0..1.0 ||
        !hitToleranceFraction.isFinite() || hitToleranceFraction < 0.0 ||
        !verticalPaddingFraction.isFinite()) return null
    val time = from + ((to - from).toDouble() * xFraction.coerceIn(0.0, 1.0)).toLong()
    if (wholePlot) return time.takeIf {
        tracks.any { track -> track.rows.any { row -> row.value?.isFinite() == true } }
    }
    val padding = verticalPaddingFraction.coerceIn(0.0, 0.49)
    return time.takeIf {
        tracks.any { track ->
            val probe = if (track.linear) androidRideChartLinearProbeAt(track.rows, time, track.maxGapMs)
                else androidRideChartProbeAt(track.rows, time, track.maxGapMs)
            val value = probe?.value ?: return@any false
            val range = if (track.rangeFloor > 0.0) (track.maximum - track.minimum).coerceAtLeast(track.rangeFloor)
                else (track.maximum - track.minimum).takeIf { it > 0.0 } ?: 1.0
            val fraction = ((value - track.minimum) / range).coerceIn(0.0, 1.0)
            val expectedY = padding + (1.0 - 2.0 * padding) * (1.0 - fraction)
            kotlin.math.abs(yFraction - expectedY) <= hitToleranceFraction
        }
    }
}

internal fun androidRideMonthBarIndexAt(xFraction: Double, count: Int): Int? {
    if (count <= 0 || !xFraction.isFinite() || xFraction !in 0.0..1.0) return null
    return (xFraction.coerceAtMost(0.999999999) * count).toInt().coerceIn(0, count - 1)
}

internal fun androidRideMonthBarHitIndexAt(
    xFraction: Double, yFraction: Double, values: List<Pair<String, Double?>>, top: Double,
    barWidthFraction: Double = 0.74, minimumBarHeightFraction: Double = 2.0 / 140.0,
): Int? {
    if (values.isEmpty() || !top.isFinite() || top <= 0.0 || !yFraction.isFinite() || yFraction !in 0.0..1.0 ||
        !barWidthFraction.isFinite() || barWidthFraction !in 0.0..1.0) return null
    val index = androidRideMonthBarIndexAt(xFraction, values.size) ?: return null
    val slot = xFraction * values.size - index
    if (kotlin.math.abs(slot - 0.5) > barWidthFraction / 2.0) return null
    val value = values[index].second?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
    val height = if (value == 0.0) minimumBarHeightFraction else (value / top).coerceIn(minimumBarHeightFraction, 1.0)
    return index.takeIf { yFraction >= 1.0 - height }
}

internal fun androidRideChartEdgeSamples(rows: List<AndroidRidePoint>, trip: LongRange): List<AndroidRidePoint> {
    if (trip.last < trip.first) return emptyList()
    val bounded = rows.filter { it.timeMs >= trip.first - ANDROID_RIDE_CHART_BOUNDARY_MS &&
        it.timeMs <= trip.last + ANDROID_RIDE_CHART_BOUNDARY_MS }.sortedBy { it.timeMs }
    val before = bounded.asReversed().filter { it.timeMs < trip.first && it.value?.isFinite() == true }.take(2)
    val after = bounded.filter { it.timeMs > trip.last && it.value?.isFinite() == true }.take(2)
    // The read window is bounded even when the repository also contains today's live SOC.
    // Keep missing rows between selected samples so a known break is never bridged.
    val from = before.lastOrNull()?.timeMs ?: trip.first
    val to = after.lastOrNull()?.timeMs ?: trip.last
    return bounded.filter { it.timeMs in from..to }
}

/** Display only this trip. Boundary interpolation needs two real, nearby observations; no carry-forward. */
internal fun androidRideChartWindowRows(
    rows: List<AndroidRidePoint>, trip: LongRange?, interpolateBoundaries: Boolean = false,
): List<AndroidRidePoint> {
    if (trip == null) return rows
    if (trip.last < trip.first) return emptyList()
    val scoped = androidRideChartEdgeSamples(rows, trip)
    val inside = scoped.filter { it.timeMs in trip }
    if (!interpolateBoundaries) return inside
    fun boundary(time: Long): AndroidRidePoint? {
        if (scoped.any { it.timeMs == time }) return null
        val left = scoped.lastOrNull { it.timeMs < time && it.value?.isFinite() == true } ?: return null
        val right = scoped.firstOrNull { it.timeMs > time && it.value?.isFinite() == true } ?: return null
        val span = right.timeMs - left.timeMs
        if (span !in 1..ANDROID_RIDE_CHART_BOUNDARY_MS || scoped.any {
            it.timeMs > left.timeMs && it.timeMs <= right.timeMs && (it.gapBefore || it.value?.isFinite() != true)
        }) return null
        val fraction = (time - left.timeMs).toDouble() / span
        return AndroidRidePoint(time, left.value!! + (right.value!! - left.value!!) * fraction)
    }
    return (inside + listOfNotNull(boundary(trip.first), boundary(trip.last))).distinctBy { it.timeMs }.sortedBy { it.timeMs }
}

/** 端点两侧最近的采样最多相隔 10 分钟，超过就不再认为这段补间可信。 */
internal const val ANDROID_RIDE_CHART_MAX_GAP_MS = 10 * 60_000L
internal const val ANDROID_RIDE_CHART_BOUNDARY_MS = ANDROID_RIDE_CHART_MAX_GAP_MS

/** SOC at a trip boundary requires an exact sample or two-sided interpolation in one segment. */
internal fun androidRideChartSocAt(
    rows: List<AndroidRidePoint>,
    timeMs: Long,
    bracketMs: Long = ANDROID_RIDE_CHART_BOUNDARY_MS,
): Double? = androidRideChartProbeAt(rows, timeMs, bracketMs)?.value

/** 行程消耗的百分比只取决于首尾两个瞬时电量；中间采样断档不影响，结果取整。 */
internal fun androidRideChartEnergyUsed(rows: List<AndroidRidePoint>, trip: LongRange): Double? {
    if (trip.last <= trip.first) return null
    val start = androidRideChartSocAt(rows, trip.first) ?: return null
    val end = androidRideChartSocAt(rows, trip.last) ?: return null
    val used = start - end
    // 电量百分比给整数（四舍五入）；回涨说明中间充过电，保持未知。
    if (used < 0.0) return null
    return kotlin.math.floor(used + 0.5)
}
