package io.github.lswlc33.zeehowebnext

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Read-only, in-memory discharge evidence derived from ride_track and BatteryHistory. */
internal object CouiDynamicRideHistory {
    private const val DAYS = 7L
    private const val PAGE_SIZE = 20
    private const val MAX_PAGES_PER_DAY = 20
    private const val MAX_TRIPS = 200
    private const val MAX_SPAN_POINTS = 10_000
    private const val MAX_SPAN_MS = 31L * 24 * 60 * 60_000

    suspend fun load(
        context: Context,
        state: CouiState,
        session: NativeStore.Session,
        now: Long,
        call: suspend (String, Map<String, String>, () -> Boolean) -> CouiReply,
    ): List<CouiDischargeTrip> {
        if (!CouiRangeStore.matches(context, state, session)) return emptyList()
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        val byKey = linkedMapOf<String, JSONObject>()
        for (offset in 0 until DAYS) {
            val date = today.minusDays(offset)
            var complete = false
            for (page in 1..MAX_PAGES_PER_DAY) {
                currentCoroutineContext().ensureActive()
                if (!CouiRangeStore.matches(context, state, session)) return emptyList()
                val current = { CouiRangeStore.matches(context, state, session) }
                val reply = call("ride_track", mapOf(
                    "date_dash" to date.format(DateTimeFormatter.ISO_LOCAL_DATE),
                    "month" to date.format(DateTimeFormatter.ofPattern("yyyy-MM")),
                    "page" to page.toString(), "pageSize" to PAGE_SIZE.toString(),
                ), current)
                if (!reply.ok || reply.auth || !current()) return emptyList()
                val rows = rideTrackRows(reply.data)
                rows.forEach { row -> byKey.putIfAbsent(tripKey(row), row) }
                if (rows.size < PAGE_SIZE) { complete = true; break }
            }
            if (!complete) return emptyList()
            if (byKey.size > MAX_TRIPS) return emptyList()
        }
        if (!CouiRangeStore.matches(context, state, session)) return emptyList()
        val bounded = byKey.values.mapNotNull { row ->
            CouiRideEnergyPolicy.bounds(row.optString("startTime"), row.optString("endTime"), row.optString("trajectory"))?.let { row to it }
        }
        val from = bounded.minOfOrNull { it.second.first } ?: return emptyList()
        val to = bounded.maxOfOrNull { it.second.last } ?: return emptyList()
        if (to <= from || to - from > MAX_SPAN_MS) return emptyList()
        val report = runCatching { JSONObject(BatteryHistory.spanReport(context, session.vin, from, to)) }.getOrNull() ?: return emptyList()
        if (!report.optBoolean("ok", false) || report.optBoolean("truncated", false) || !CouiRangeStore.matches(context, state, session)) return emptyList()
        val raw = report.optJSONArray("points") ?: return emptyList()
        if (raw.length() > MAX_SPAN_POINTS) return emptyList()
        val samples = ArrayList<CouiHistoryPoint>(raw.length())
        var gapBefore = false
        for (index in 0 until raw.length()) {
            currentCoroutineContext().ensureActive()
            val point = raw.optJSONObject(index)
            val at = millis(point?.opt("t"))
            if (at == null) { gapBefore = true; continue }
            val charging = number(point.opt("state")) == 1.0
            val soc = number(point.opt("soc"))?.takeIf { it in 0.0..100.0 && !charging }
            if (at in from..to) samples += CouiHistoryPoint(at, soc, gapBefore = gapBefore || charging)
            gapBefore = false
        }
        if (!CouiRangeStore.matches(context, state, session)) return emptyList()
        return bounded.mapNotNull { (row, bounds) ->
            val km = number(row.opt("rideMileage"))?.takeIf { it > 0.0 }
            CouiRideEnergyPolicy.dischargeTrip(samples, bounds, km).trip
        }
    }

    private fun tripKey(row: JSONObject): String {
        val id = row.opt("rideId")?.toString()?.takeUnless { it.isBlank() || it == "null" }
        return id ?: row.optString("startTime") + ":" + row.optString("endTime")
    }

    private fun rideTrackRows(data: Any?): List<JSONObject> {
        val days = data as? JSONArray ?: return emptyList()
        val result = mutableListOf<JSONObject>()
        for (i in 0 until days.length()) {
            val trips = days.optJSONObject(i)?.optJSONArray("historyList") ?: continue
            for (j in 0 until trips.length()) trips.optJSONObject(j)?.let(result::add)
        }
        return result
    }

    private fun millis(value: Any?): Long? {
        val parsed = number(value) ?: return null
        return parsed.takeIf { it % 1.0 == 0.0 && it in 946684800000.0..4102444800000.0 }?.toLong()
    }

    private fun number(value: Any?): Double? = when (value) {
        null, JSONObject.NULL, is Boolean -> null
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }
}
