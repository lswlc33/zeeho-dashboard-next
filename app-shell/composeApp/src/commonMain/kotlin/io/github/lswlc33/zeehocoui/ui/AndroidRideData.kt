package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppHistorySample
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.*
import kotlin.math.round
import kotlin.time.Clock
import kotlin.time.Instant

/** Pure read-only projection of the Android ride/history response shapes. No requests or stores. */
internal data class AndroidRideDay(val date: String, val row: JsonObject) {
    val mileage: Double? get() = row.number("rideMileage")?.takeIf { it >= 0 }
    val minutes: Double? get() = row.number("ridingTimeDayUnitMinute")?.takeIf { it >= 0 }
    val maxSpeed: Double? get() = row.number("maxSpeed")?.takeIf { it >= 0 }
}
internal data class AndroidRidePoint(
    val timeMs: Long, val value: Double?, val gapBefore: Boolean = false, val hardGapBefore: Boolean = true,
)
internal data class AndroidRideTrackPoint(
    val longitude: Double, val latitude: Double, val timeMs: Long?,
    val speed: Double?, val distanceMeters: Double?, val gapBefore: Boolean,
)
internal data class AndroidRidePosition(val latitude: Double, val longitude: Double, val address: String)

internal fun androidRideReply(state: AppState, id: String): AppReply? =
    if (state.account == null || state.vehicle == null) null else state.responses[id]?.takeIf { it.ok }

internal fun androidRideDays(state: AppState): List<AndroidRideDay> =
    if (state.account == null || state.vehicle == null) emptyList() else state.responses.entries
        .asSequence().filter { (key, reply) ->
            (key == "ride_month" || key.startsWith("ride_month/") || key.startsWith("ride_month:")) && reply.ok
        }.flatMap { (key, reply) ->
            val month = key.substringAfter("ride_month", "").drop(1).replace('.', '-')
            (reply.obj()["rideRecordList"] as? JsonArray).orEmpty().take(100).asSequence()
                .filterIsInstance<JsonObject>().mapNotNull { row ->
                    val date = androidRideDate(row.text("date")) ?: return@mapNotNull null
                    if (month.isNotEmpty() && date.take(7) != month) return@mapNotNull null
                    AndroidRideDay(date, row)
                }
        }.groupBy { it.date }.values.map { rows ->
            rows.maxBy { it.mileage ?: -1.0 }
        }.sortedByDescending { it.date }

internal fun androidRideTrips(state: AppState, date: String): List<JsonObject> {
    val reply = androidRideReply(state, "ride_track/" + date) ?: androidRideReply(state, "ride_track") ?: return emptyList()
    val days = (reply.data as? JsonArray) ?: (reply.obj()["data"] as? JsonArray) ?: return emptyList()
    return days.take(50).filterIsInstance<JsonObject>().flatMap { day ->
        (day["historyList"] as? JsonArray).orEmpty().take(200).filterIsInstance<JsonObject>()
    }.filter { androidRideDate(it.text("startTime")) == androidRideDate(date) }
        .distinctBy(::androidRideTripKey).sortedByDescending { it.text("startTime") }
}

internal fun androidRideTripKey(row: JsonObject): String = row.text("rideId").ifBlank {
    row.text("startTime") + ":" + row.text("endTime")
}

/** A successful empty month needs an explicit month marker; missing replies never become zero. */
internal fun androidRideMonthKnown(state: AppState, month: String, days: List<AndroidRideDay>): Boolean {
    if (days.any { it.date.startsWith(month) }) return true
    return state.responses.any { (key, reply) ->
        reply.ok && (key == "ride_month" || key.startsWith("ride_month/") || key.startsWith("ride_month:")) &&
            reply.obj()["rideRecordList"] is JsonArray &&
            (reply.obj().text("month").replace('.', '-').take(7) == month ||
                key.removePrefix("ride_month/").removePrefix("ride_month:").replace('.', '-') == month)
    }
}

/** Do not treat a partial collection of months as a year total. */
internal fun androidRideYearComplete(state: AppState, end: String, days: List<AndroidRideDay>): Boolean =
    androidRideYearMonths(end).all { androidRideMonthKnown(state, it, days) }

/** Match Android's analyse-first month summary without treating lifetime mileage as this month. */
internal fun androidRideMonthMetric(state: AppState, month: String, metric: String, rows: List<AndroidRideDay>): Double? {
    val analysis = androidRideReply(state, "analyse/" + month)?.obj()
    val measured = analysis?.number(metric)?.takeIf { it >= 0 }
    if (measured != null) return measured
    if (!androidRideMonthKnown(state, month, rows)) return null
    val shown = rows.filter { it.date.startsWith(month) }
    return when (metric) {
        "rideMileage" -> androidRideSum(shown.map { it.mileage })
        "ridingTimeUnitMinute" -> androidRideSum(shown.map { it.minutes })
        "maxSpeed" -> shown.mapNotNull { it.maxSpeed }.maxOrNull()
        else -> null
    }
}

internal fun androidRideHistory(state: AppState): List<AppHistorySample> {
    val vehicle = state.vehicle ?: return emptyList()
    if (state.account == null) return emptyList()
    return state.history.filter {
        it.accountId == state.currentAccountId && it.ownerAccountId == vehicle.ownerAccountId &&
            it.vin == vehicle.vin && it.timeMs > 0
    }.distinctBy { it.timeMs }.sortedBy { it.timeMs }
}

internal fun androidRidePosition(state: AppState): AndroidRidePosition? {
    val home = androidRideReply(state, "vehicle_home")?.obj() ?: return null
    return parkingPositionForDisplay(true, home)?.let { AndroidRidePosition(it.latitude, it.longitude, it.address) }
}

internal fun androidRideTrack(text: String): List<AndroidRideTrackPoint> {
    var gap = false
    return buildList {
        text.splitToSequence('&').take(20_000).forEach { raw ->
            val fields = raw.split(',')
            val longitude = fields.getOrNull(0)?.toDoubleOrNull()?.takeIf(Double::isFinite)
            val latitude = fields.getOrNull(1)?.toDoubleOrNull()?.takeIf(Double::isFinite)
            if (longitude == null || latitude == null || longitude !in -180.0..180.0 || latitude !in -85.0..85.0) {
                gap = true
            } else {
                add(AndroidRideTrackPoint(longitude, latitude, androidRideMillis(fields.getOrNull(3)),
                    fields.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 },
                    fields.getOrNull(4)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }, gap))
                gap = false
            }
        }
    }
}

internal fun androidRideSpeed(row: JsonObject?): List<AndroidRidePoint> =
    androidRideTrack(row?.text("trajectory").orEmpty()).mapNotNull { point ->
        point.timeMs?.let { AndroidRidePoint(it, point.speed) }
    }.distinctBy { it.timeMs }.sortedBy { it.timeMs }

/** Only absolute trajectory timestamps bind SOC samples. Never guess a timezone for server wall clocks. */
internal fun androidRideSoc(state: AppState, row: JsonObject?): List<AndroidRidePoint> {
    val times = androidRideSpeed(row)
    val start = times.firstOrNull()?.timeMs ?: return emptyList()
    val end = times.lastOrNull()?.timeMs ?: return emptyList()
    return androidRideHistory(state).filter { it.timeMs in start..end }
        .map { AndroidRidePoint(it.timeMs, it.soc?.takeIf { soc -> soc.isFinite() && soc in 0.0..100.0 }) }
}

internal fun androidRideEnergy(points: List<AndroidRidePoint>): Double? {
    if (points.size < 2 || points.any { it.value == null }) return null
    if (points.zipWithNext().any { (a, b) -> b.timeMs - a.timeMs > 900_000L || b.value!! > a.value!! }) return null
    return (points.first().value!! - points.last().value!!).takeIf { it >= 0 }
}

internal fun androidRideSessions(state: AppState): List<JsonObject>? {
    val root = (androidRideReply(state, "charge_history") ?: androidRideReply(state, "charge"))?.obj() ?: return null
    val array = (root["sessions"] as? JsonArray) ?: (root["segments"] as? JsonArray) ?: return null
    return array.take(2_000).filterIsInstance<JsonObject>().filter { it["pts"] is JsonArray }
        .distinctBy(::androidRideSessionKey).sortedByDescending { androidRideMillis(it.text("to")) ?: 0L }
}
internal fun androidRideSessionKey(row: JsonObject): String = row.text("id").ifBlank {
    row.text("from") + ":" + row.text("to") + ":" + row.text("at")
}
internal fun androidRideSessionMinutes(row: JsonObject): Double? = row.number("durMin", "durationMin")
    ?.takeIf { it >= 0 } ?: run {
        val from = androidRideMillis(row.text("from")) ?: return@run null
        val to = androidRideMillis(row.text("to")) ?: return@run null
        ((to - from) / 60_000.0).takeIf { it >= 0 }
    }
internal fun androidRideSessionPoints(row: JsonObject?, metric: String): List<AndroidRidePoint> {
    var skipped = false
    return (row?.get("pts") as? JsonArray).orEmpty().take(20_000).mapNotNull { element ->
        val point = element as? JsonObject
        val time = point?.let { androidRideMillis(it.text("t", "at", "time")) }
        if (point == null || time == null) { skipped = true; return@mapNotNull null }
        val value = point.number(metric)?.takeIf { metric != "soc" || it in 0.0..100.0 }
        val gap = skipped || point.text("gap") == "true" || point.text("healthGap") == "true"
        val softGap = value != null && point.text("gapReason") == "sample-gap"
        val hardGap = skipped || value == null || gap && !softGap
        skipped = value == null
        AndroidRidePoint(time, value, gapBefore = gap, hardGapBefore = hardGap)
    }.let { androidRideChartRows(it, -Double.MAX_VALUE) }
}

internal fun androidRideSum(values: List<Double?>): Double? =
    if (values.any { it == null }) null else values.sumOf { it!! }

/** One trip's average speed uses the recorded distance and positive ride duration only. */
internal fun androidRideAverageSpeed(mileage: Double?, minutes: Double?): Double? {
    if (mileage == null || !mileage.isFinite() || mileage < 0.0 ||
        minutes == null || !minutes.isFinite() || minutes <= 0.0) return null
    return (mileage / (minutes / 60.0)).takeIf { it.isFinite() && it >= 0.0 }
}

internal fun androidRideNumber(value: Double?, decimals: Int = 1): String {
    if (value == null || !value.isFinite()) return "—"
    val places = decimals.coerceIn(0, 6)
    var factor = 1.0
    repeat(places) { factor *= 10.0 }
    val rounded = round(value * factor) / factor
    return if (places == 0) rounded.toLong().toString() else {
        val whole = rounded.toLong()
        val fraction = round(kotlin.math.abs(rounded - whole) * factor).toLong().toString().padStart(places, '0')
        (if (rounded < 0 && whole == 0L) "-" else "") + whole + "." + fraction
    }
}
internal fun androidRideMinutes(value: Double?): String {
    if (value == null || !value.isFinite() || value < 0) return "—"
    val total = round(value).toLong()
    return if (total < 60) total.toString() + "min" else (total / 60).toString() + "h" +
        if (total % 60 > 0) (total % 60).toString() + "min" else ""
}
internal fun androidRideClock(text: String): String = text.takeIf { it.length >= 16 }?.substring(11, 16) ?: text.ifBlank { "—" }
internal fun androidRideMillis(raw: String?): Long? {
    val value = raw?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
    val millis = if (value < 10_000_000_000.0) value * 1000 else value
    return millis.takeIf { it in 946_684_800_000.0..4_102_444_800_000.0 }?.toLong()
}
internal fun androidRideTime(ms: Long?): String = ms?.let {
    runCatching { formatHomeLocalDateTime(it, "yyyy-MM-dd HH:mm") }.getOrNull()
} ?: "—"
/** Calendar selection follows the current local day, independently of cached telemetry timestamps. */
@Suppress("UNUSED_PARAMETER")
internal fun androidRideToday(state: AppState, nowMillis: Long = Clock.System.now().toEpochMilliseconds()): String =
    formatHomeLocalDateTime(nowMillis, "yyyy-MM-dd")
internal fun androidRideDate(text: String): String? {
    val date = text.take(10).replace('.', '-')
    if (date.length != 10 || date[4] != '-' || date[7] != '-') return null
    val year = date.take(4).toIntOrNull() ?: return null
    val month = date.substring(5, 7).toIntOrNull() ?: return null
    val day = date.takeLast(2).toIntOrNull() ?: return null
    if (year !in 1970..2099 || month !in 1..12 || day !in 1..androidRideMonthLength(year, month)) return null
    return date
}
internal fun androidRideMonthLength(year: Int, month: Int): Int = when (month) {
    2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
}
internal fun androidRideShiftMonth(month: String, delta: Int): String {
    val parts = month.split('-')
    val year = parts.getOrNull(0)?.toIntOrNull() ?: return month
    val m = parts.getOrNull(1)?.toIntOrNull() ?: return month
    val index = year * 12 + m - 1 + delta
    return (index / 12).toString().padStart(4, '0') + "-" + (index % 12 + 1).toString().padStart(2, '0')
}
internal fun androidRideYearMonths(end: String): List<String> {
    val last = end.take(7)
    // The rolling 365-day window can cross thirteen calendar months.
    val start = androidRideShiftDay(end, -364).take(7)
    return buildList {
        var cursor = start
        while (cursor <= last && size < 13) { add(cursor); cursor = androidRideShiftMonth(cursor, 1) }
    }
}
internal fun androidRideShiftDay(raw: String, delta: Int): String {
    val date = androidRideDate(raw) ?: return raw
    var year = date.take(4).toInt(); var month = date.substring(5, 7).toInt(); var day = date.takeLast(2).toInt()
    repeat(kotlin.math.abs(delta).coerceAtMost(366)) {
        if (delta < 0) {
            day--
            if (day < 1) { month--; if (month < 1) { year--; month = 12 }; day = androidRideMonthLength(year, month) }
        } else {
            day++
            if (day > androidRideMonthLength(year, month)) { day = 1; month++; if (month > 12) { month = 1; year++ } }
        }
    }
    return year.toString().padStart(4, '0') + "-" + month.toString().padStart(2, '0') + "-" + day.toString().padStart(2, '0')
}
