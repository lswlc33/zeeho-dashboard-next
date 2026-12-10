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
internal fun androidRideChartSegments(rows: List<AndroidRidePoint>, maxGapMs: Long = 10 * 60_000L): List<List<AndroidRidePoint>> {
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

/** Both traces use this union and the same timestamp fraction, including SOC-only or speed-only histories. */
internal fun androidRideChartTimes(speed: List<AndroidRidePoint>, soc: List<AndroidRidePoint>): List<Long> =
    (speed + soc).map { it.timeMs }.distinct().sorted()

internal fun androidRideChartTimeFraction(timeMs: Long, from: Long, to: Long): Double =
    if (from == to) 0.5 else (timeMs - from).toDouble() / (to - from).toDouble()

/** Exact timestamp lookup: missing observations remain unknown in synchronized probe readouts. */
internal fun androidRideChartValueAt(rows: List<AndroidRidePoint>, timeMs: Long): Double? =
    rows.firstOrNull { it.timeMs == timeMs }?.value?.takeIf { it.isFinite() }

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
internal const val ANDROID_RIDE_CHART_BOUNDARY_MS = 10 * 60_000L

/**
 * 某个瞬时时刻的电量：优先取同一毫秒的原始采样，否则由两侧最近的采样线性补间。
 * 采样本身是分钟级的，行程端点几乎不会正好落在采样上；中间断了多久不影响端点值。
 */
internal fun androidRideChartSocAt(
    rows: List<AndroidRidePoint>,
    timeMs: Long,
    bracketMs: Long = ANDROID_RIDE_CHART_BOUNDARY_MS,
): Double? {
    var before: AndroidRidePoint? = null
    var after: AndroidRidePoint? = null
    for (row in rows) {
        val value = row.value?.takeIf { it.isFinite() } ?: continue
        if (row.timeMs == timeMs) return value
        if (row.timeMs < timeMs) before = row else { after = row; break }
    }
    val left = before
    val right = after
    if (left != null && right != null) {
        val span = right.timeMs - left.timeMs
        // 跨过已知断点（充电、时间缺失）时不能用直线补间，那是编出来的电量。
        val broken = rows.any { it.gapBefore && it.timeMs > left.timeMs && it.timeMs <= right.timeMs }
        if (span <= 0L || span > bracketMs || broken) return null
        val ratio = (timeMs - left.timeMs).toDouble() / span.toDouble()
        return left.value!! + (right.value!! - left.value!!) * ratio
    }
    val single = left ?: right ?: return null
    return single.value!!.takeIf { kotlin.math.abs(timeMs - single.timeMs) <= bracketMs }
}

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
