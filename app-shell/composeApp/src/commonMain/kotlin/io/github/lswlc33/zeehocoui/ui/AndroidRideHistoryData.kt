package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text

/** The caller owns the account/owner/VIN/epoch partition and the full query keys.
 * A transient failed refresh may warn without erasing the last successful observation.
 * An authentication rejection must still replace cached success. */
internal fun retainAndroidRideReplies(
    previous: Map<String, AppReply>, incoming: Map<String, AppReply>,
): Map<String, AppReply> = previous + incoming.mapValues { (key, reply) ->
    val rideQuery = key.startsWith("ride_month/") || key.startsWith("analyse/") || key.startsWith("ride_track/")
    previous[key]?.takeIf { rideQuery && it.ok && !reply.ok && !reply.auth } ?: reply
}

/** Filtering changes only visibility; measured zeroes and unknown days remain in the period model. */
internal fun androidRideVisibleDays(days: List<AndroidRideDay>, includeZero: Boolean): List<AndroidRideDay> =
    if (includeZero) days else days.filter { it.mileage?.let { km -> km > 0.0 } == true }

/** Calendar arithmetic stays shared; the host formatter supplies the actual local zone. */
internal fun androidRideEpochDay(raw: String): Long? {
    val date = androidRideDate(raw) ?: return null
    val year = date.take(4).toInt(); val month = date.substring(5, 7).toInt(); val day = date.takeLast(2).toInt()
    fun before(y: Int): Long { val n = y - 1L; return 365L * n + n / 4 - n / 100 + n / 400 }
    return before(year) - before(1970) + (1 until month).sumOf { androidRideMonthLength(year, it) } + day - 1
}

internal fun androidRideWeekday(date: String): Int = (((androidRideEpochDay(date) ?: 0L) + 4L) % 7L).toInt()

/** The cloud trajectory protocol records milliseconds. Never guess seconds. */
internal fun androidRideRecordedMillis(raw: String?): Long? = raw?.toDoubleOrNull()?.takeIf {
    it.isFinite() && it % 1.0 == 0.0 && it in 946_684_800_000.0..4_102_444_800_000.0
}?.toLong()

internal fun androidRideWallTime(raw: String): Long? {
    val normalized = raw.trim().replace('.', '-').replace('T', ' ').take(19)
    val date = androidRideDate(normalized) ?: return null
    if (normalized.length != 19) return null
    val hour = normalized.substring(11, 13).toIntOrNull()?.takeIf { it in 0..23 } ?: return null
    val minute = normalized.substring(14, 16).toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    val second = normalized.substring(17, 19).toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    fun naive(text: String): Long? {
        val epoch = androidRideEpochDay(text) ?: return null
        val h = text.substring(11, 13).toIntOrNull() ?: return null
        val m = text.substring(14, 16).toIntOrNull() ?: return null
        val s = text.substring(17, 19).toIntOrNull() ?: return null
        return epoch * 86_400_000L + h * 3_600_000L + m * 60_000L + s * 1000L
    }
    val utc = (androidRideEpochDay(date) ?: return null) * 86_400_000L + hour * 3_600_000L + minute * 60_000L + second * 1000L
    val wall = naive(formatHomeLocalDateTime(utc, "yyyy-MM-dd HH:mm:ss")) ?: return null
    val candidate = utc - (wall - utc)
    return listOf(candidate - 3_600_000L, candidate, candidate + 3_600_000L).firstOrNull {
        formatHomeLocalDateTime(it, "yyyy-MM-dd HH:mm:ss") == normalized
    }
}

/** Trip clocks are independent from whether the rider has expanded the location preview. */
internal fun androidRideTripBounds(row: kotlinx.serialization.json.JsonObject?): LongRange? {
    if (row == null) return null
    val start = androidRideWallTime(row.text("startTime")); val end = androidRideWallTime(row.text("endTime"))
    if (start != null && end != null) return (start..end).takeIf { end > start }
    val times = row.text("trajectory").splitToSequence('&').take(100_001).mapNotNull {
        androidRideRecordedMillis(it.split(',', limit = 5).getOrNull(3))
    }.toList()
    val from = start ?: times.minOrNull() ?: return null
    val to = end ?: times.maxOrNull() ?: return null
    return (from..to).takeIf { to > from }
}

internal fun androidRideUsed(points: List<AndroidRidePoint>, bounds: LongRange?): Double? {
    if (bounds == null || points.any { it.gapBefore && it.timeMs in bounds }) return null
    return androidRideChartEnergyUsed(androidRideChartRows(points, 0.0, 100.0), bounds)
}

internal data class AndroidRideTripSummary(val longestIndex: Int, val longestKm: Double, val averageKm: Double)

internal fun androidRideTripSummary(trips: List<kotlinx.serialization.json.JsonObject>): AndroidRideTripSummary? {
    val distances = trips.map { it.number("rideMileage")?.takeIf { km -> km >= 0.0 } ?: return null }
    val longest = distances.indices.maxByOrNull { distances[it] } ?: return null
    return AndroidRideTripSummary(longest, distances[longest], distances.average())
}

/** All seven calendar dates must be measured. Zero covers a date but is not an active day. */
internal fun androidRidePriorActiveMean(date: String, days: List<AndroidRideDay>): Double? {
    val byDate = days.associateBy { it.date }
    val active = (1..7).map { byDate[androidRideShiftDay(date, -it)]?.mileage ?: return null }.filter { it > 0.0 }
    return active.takeIf { it.isNotEmpty() }?.average()
}

/** Unlike the rounded per-trip readout, the daily total requires a continuous trace for every ride. */
internal fun androidRideDaySocDrop(points: List<AndroidRidePoint>, bounds: List<LongRange?>): Double? {
    if (bounds.isEmpty() || points.zipWithNext().any { (a, b) -> b.timeMs <= a.timeMs }) return null
    val trips = bounds.map { it ?: return null }.sortedBy { it.first }
    if (trips.zipWithNext().any { (a, b) -> b.first < a.last }) return null
    return trips.sumOf { trip ->
        if (trip.last <= trip.first) return null
        val start = points.binarySearchBy(trip.first) { it.timeMs }.let { if (it < 0) -it - 2 else it }
        val end = points.binarySearchBy(trip.last) { it.timeMs }.let { if (it < 0) -it - 1 else it }
        if (start < 0 || end >= points.size) return null
        val rows = points.subList(start, end + 1)
        if (rows.any { it.gapBefore || it.value == null || it.value !in 0.0..100.0 }) return null
        if (rows.zipWithNext().any { (a, b) ->
                b.timeMs - a.timeMs > ANDROID_RIDE_CHART_MAX_GAP_MS || b.value!! > a.value!!
            }) return null
        val before = androidRideChartSocAt(rows, trip.first) ?: return null
        val after = androidRideChartSocAt(rows, trip.last) ?: return null
        (before - after).takeIf { it >= 0.0 } ?: return null
    }
}

internal fun androidRideCarbon(trips: List<kotlinx.serialization.json.JsonObject>): Double? {
    if (trips.isEmpty()) return null
    val values = trips.map { it.number("greenContribution")?.takeIf { n -> n >= 0.0 } }
    return androidRideSum(values)?.let { kotlin.math.round(it * 10.0) / 10.0 }
}

internal data class AndroidRideHourlyDistance(val values: List<Double>, val estimated: Boolean) {
    val peakHour = values.indices.maxByOrNull { values[it] }?.takeIf { values[it] > 0.0 }
}

/** Segment metres belong to their recorded local hour; fallback spans are split over every hour. */
internal fun androidRideHourBuckets(trips: List<kotlinx.serialization.json.JsonObject>): AndroidRideHourlyDistance? {
    val hours = DoubleArray(24)
    var estimated = false
    fun hour(time: Long): Int? = formatHomeLocalDateTime(time, "HH").toIntOrNull()?.takeIf { it in 0..23 }
    trips.forEach { row ->
        val points = row.text("trajectory").splitToSequence('&').take(100_001).map { raw ->
            val parts = raw.split(',', limit = 6)
            val time = androidRideRecordedMillis(parts.getOrNull(3)) ?: return@map null
            val metres = parts.getOrNull(4)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return@map null
            time to metres
        }.toList()
        if (points.size in 2..100_000 && null !in points && points.any { it!!.second > 0 }) {
            points.forEach { point ->
                val (time, metres) = point!!
                hours[hour(time) ?: return null] += metres / 1000.0
            }
            return@forEach
        }
        val km = row.number("rideMileage")?.takeIf { it >= 0.0 } ?: return null
        if (km == 0.0) return@forEach
        val start = androidRideWallTime(row.text("startTime")) ?: return null
        val end = androidRideWallTime(row.text("endTime")) ?: return null
        if (end <= start || end - start > 31L * 86_400_000L) return null
        estimated = true
        var cursor = start
        while (cursor < end) {
            val minute = formatHomeLocalDateTime(cursor, "mm").toIntOrNull() ?: return null
            val next = minOf(end, cursor - cursor % 60_000L + (60 - minute) * 60_000L)
            hours[hour(cursor) ?: return null] += km * (next - cursor).toDouble() / (end - start)
            cursor = next
        }
    }
    return AndroidRideHourlyDistance(hours.toList(), estimated)
}

internal fun androidRideHeatLevel(value: Double?): Int = when {
    value == null || !value.isFinite() || value <= 0.0 -> 0
    value <= 25.0 -> 1
    value <= 50.0 -> 2
    value <= 100.0 -> 3
    else -> 4
}
