package io.github.lswlc33.zeehocoui.ui

internal data class RidePeriod(
    val start: String, val end: String, val km: Double, val active: Int, val minutes: Double?,
) {
    val activeMean: Double? get() = km.takeIf { active > 0 }?.div(active)
}

internal data class RideComparison(val current: RidePeriod, val previous: RidePeriod) {
    val percent: Double? get() = previous.km.takeIf { it > 0 }?.let { (current.km - it) / it * 100 }
}

private fun String.daysInRideMonth() = androidRideMonthLength(take(4).toInt(), takeLast(2).toInt())

/** Only compare completed calendar dates. An absent or unmeasured date is not a rest day. */
internal fun rideComparison(days: List<AndroidRideDay>, month: String, today: String, week: Boolean): RideComparison? {
    val previousMonth = androidRideShiftMonth(month, -1)
    val currentMonth = month == today.take(7)
    val elapsed = when {
        week -> (androidRideWeekday(today) + 6) % 7
        currentMonth -> minOf(today.takeLast(2).toInt() - 1, previousMonth.daysInRideMonth())
        else -> month.daysInRideMonth()
    }
    if (elapsed == 0) return null
    val start = if (week) androidRideShiftDay(today, -elapsed) else "$month-01"
    val prior = if (week) androidRideShiftDay(start, -7) else "$previousMonth-01"
    val byDate = days.associateBy { it.date }
    fun period(first: String, count: Int): RidePeriod? {
        val rows = List(count) { byDate[androidRideShiftDay(first, it)] ?: return null }
        val km = androidRideSum(rows.map { it.mileage }) ?: return null
        return RidePeriod(first, rows.last().date, km, rows.count { it.mileage!! > 0 }, androidRideSum(rows.map { it.minutes }))
    }
    return RideComparison(
        period(start, elapsed) ?: return null,
        period(prior, if (week || currentMonth) elapsed else previousMonth.daysInRideMonth()) ?: return null,
    )
}

internal data class RideYearRecords(
    val observed: Int, val peak: AndroidRideDay?, val peakMonth: Pair<String, Double>?,
    val streak: Int, val minutes: Double?, val weeklyKm: Double?,
)

/** The visible window may start and end partway through a month. Only full months compete. */
internal fun rideYearRecords(days: List<AndroidRideDay>, today: String): RideYearRecords {
    val first = androidRideShiftDay(today, -364)
    val rows = days.filter { it.date in first..today && it.mileage != null }.sortedBy { it.date }
    val peak = rows.filter { it.mileage!! > 0 }.maxByOrNull { it.mileage!! }
    val peakMonth = rows.groupBy { it.date.take(7) }.mapNotNull { (month, dates) ->
        if (dates.size != month.daysInRideMonth() || month == today.take(7)) return@mapNotNull null
        val km = dates.sumOf { it.mileage!! }
        if (km > 0) month to km else null
    }.maxByOrNull { it.second }
    var streak = 0
    var longest = 0
    var prior = ""
    for (row in rows) {
        streak = when {
            row.mileage == 0.0 -> 0
            streak > 0 && androidRideShiftDay(prior, 1) == row.date -> streak + 1
            else -> 1
        }
        prior = row.date
        longest = maxOf(longest, streak)
    }
    val complete = rows.takeIf { it.size == 365 }
    return RideYearRecords(rows.size, peak, peakMonth, longest,
        complete?.let { androidRideSum(it.map { day -> day.minutes }) },
        complete?.sumOf { it.mileage!! }?.let { it * 7 / 365 })
}

internal const val RideHeatRows = 9

internal fun rideHeatIndex(x: Float, y: Float, width: Int, height: Int, count: Int): Int? {
    if (x < 0 || y < 0 || x >= width || y >= height) return null
    val columns = (count + RideHeatRows - 1) / RideHeatRows
    val index = (x * columns / width).toInt() * RideHeatRows + (y * RideHeatRows / height).toInt()
    return index.takeIf { it < count }
}
