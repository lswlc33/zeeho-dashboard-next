package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** The cache key includes every query dimension; account/owner/VIN/epochs belong to its containing session. */
internal data class AndroidRideRequest(val endpoint: String, val key: String, val params: Map<String, String> = emptyMap())

internal fun androidRideMonthRequests(months: List<String>): List<AndroidRideRequest> = months.distinct().flatMap { month ->
    listOf(AndroidRideRequest("ride_month", "ride_month/" + month, mapOf("month" to month)),
        AndroidRideRequest("analyse", "analyse/" + month, mapOf("month" to month)))
}

internal fun androidRideDayRequests(rawDate: String): List<AndroidRideRequest> {
    val date = androidRideDate(rawDate) ?: return emptyList()
    return androidRideMonthRequests(listOf(date.take(7))) + androidRideTrackRequest(date)
}

private fun androidRideTrackRequest(date: String) = AndroidRideRequest("ride_track", "ride_track/" + date,
    mapOf("date_dash" to date, "month" to date.take(7), "startDateTime" to date, "startTime" to date.take(7), "pageSize" to "20"))

/** Only an empty, complete day permits falling back to yesterday. */
internal suspend fun latestHomeRide(
    state: AppState,
    identity: AppFeatureIdentity,
    today: String,
    current: () -> Boolean,
    call: suspend (AppFeatureIdentity, String, Map<String, String>) -> AppReply,
): Pair<String, String>? {
    for (date in listOf(today, androidRideShiftDay(today, -1))) {
        val request = androidRideTrackRequest(date)
        val replies = loadAndroidRideRequests(identity, listOf(request), current, call = call)
        if (!current()) return null
        if (replies[request.key]?.ok != true) throw AppFailure("READ_FAILED")
        val trip = androidRideTrips(state.copy(responses = replies), date).firstOrNull() ?: continue
        return date to androidRideTripKey(trip)
    }
    return null
}

/** Paginate before publishing. A capped/failed page never becomes a complete day or year total. */
internal suspend fun loadAndroidRideRequests(
    identity: AppFeatureIdentity,
    requests: List<AndroidRideRequest>,
    current: () -> Boolean,
    onResult: (String, AppReply) -> Unit = { _, _ -> },
    call: suspend (AppFeatureIdentity, String, Map<String, String>) -> AppReply,
): Map<String, AppReply> = coroutineScope {
    requests.map { request -> async {
        currentCoroutineContext().ensureActive()
        if (!current()) return@async null
        val reply = try {
            if (request.endpoint != "ride_track") call(identity, request.endpoint, request.params)
            else {
                val days = mutableListOf<JsonElement>()
                var result = AppReply(code = "HISTORY_INCOMPLETE")
                for (page in 1..20) {
                    currentCoroutineContext().ensureActive()
                    if (!current()) return@async null
                    val next = call(identity, request.endpoint, request.params + ("page" to page.toString()))
                    if (!current()) return@async null
                    if (!next.ok) { result = next; break }
                    val rows = next.data as? JsonArray ?: next.obj()["data"] as? JsonArray
                    if (rows == null) { result = AppReply(code = "HISTORY_INVALID_REPLY"); break }
                    days.addAll(rows)
                    val count = rows.filterIsInstance<JsonObject>().sumOf { (it["historyList"] as? JsonArray)?.size ?: 0 }
                    if (count < 20) { result = next.copy(data = JsonArray(days)); break }
                }
                result
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { AppReply(code = "HISTORY_READ_FAILED") }
        currentCoroutineContext().ensureActive()
        if (!current()) return@async null
        onResult(request.key, reply)
        request.key to reply
    } }.awaitAll().filterNotNull().toMap().takeIf { current() }.orEmpty()
}
