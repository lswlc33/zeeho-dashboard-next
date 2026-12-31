package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.battery.*
import io.github.lswlc33.zeehoshared.*
import io.github.lswlc33.zeehowebnext.historyMapGcj
import io.github.lswlc33.zeehowebnext.historyMapWgs
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Synthetic execution of production request/query/identity and battery projection logic. */
fun main() = runBlocking {
    var checks = 0
    fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
    val identity = AppFeatureIdentity("history-viewer", "history-owner", "history-vehicle", 4, 9)
    val account = AppAccount(identity.accountId, "synthetic-token", "synthetic-uid")
    val owner = AppAccount(identity.ownerAccountId, "synthetic-owner-token", "synthetic-owner-uid")
    val vehicle = AppVehicle(identity.vin, "Synthetic vehicle", identity.ownerAccountId)
    val state = AppState(accounts = listOf(account, owner), currentAccountId = identity.accountId,
        vehicles = listOf(vehicle), selectedVin = identity.vin, selectedVehicleAccountId = identity.ownerAccountId,
        accountEpoch = identity.accountEpoch, vehicleEpoch = identity.vehicleEpoch)
    expect(state.historyIdentity() == identity && state.matchesHistory(identity), "Capture includes active account and membership owner separately")
    val changed = listOf(identity.copy(accountId = "other"), identity.copy(ownerAccountId = "other"),
        identity.copy(vin = "other"), identity.copy(accountEpoch = 5), identity.copy(vehicleEpoch = 10))
    changed.forEach { expect(!state.matchesHistory(it), "Each identity/epoch dimension invalidates a capture") }
    expect(AppState().historyIdentity() == null, "Fresh install has no history identity")
    expect(!state.copy(accounts = emptyList()).matchesHistory(identity), "Missing account fails closed")
    expect(!state.copy(vehicles = emptyList()).matchesHistory(identity), "Missing vehicle fails closed")

    val day = androidRideDayRequests("2025-04-30")
    val trackRequest = day.single { it.endpoint == "ride_track" }
    expect(trackRequest.key == "ride_track/2025-04-30", "Days get independent cache keys")
    expect(trackRequest.params["month"] == "2025-04" && trackRequest.params["startDateTime"] == "2025-04-30" &&
        trackRequest.params["startTime"] == "2025-04", "Old-day pagination binds both day and month")
    expect(androidRideDayRequests("2025-02-29").isEmpty(), "Invalid dates never dispatch")
    expect(androidRideMonthRequests(listOf("2025-01", "2025-02")).map { it.key }.distinct().size == 4, "Monthly record and analysis queries never overwrite each other")
    expect(androidRideYearMonths("2026-12-05").size == 13, "Rolling year can cross thirteen months")

    fun page(count: Int, offset: Int = 0): AppReply = AppReply(ok = true, data = buildJsonArray {
        add(buildJsonObject { put("historyList", buildJsonArray { repeat(count) { index -> add(buildJsonObject {
            put("rideId", offset + index); put("startTime", "2025-04-30 12:00:00"); put("endTime", "2025-04-30 12:10:00")
        }) } }) })
    })
    val calls = mutableListOf<Map<String, String>>()
    val complete = loadAndroidRideRequests(identity, listOf(trackRequest), { true }) { capture, endpoint, params ->
        expect(capture == identity && endpoint == "ride_track", "Every request carries the exact capture")
        calls += params
        if (params["page"] == "1") page(20) else page(1, 20)
    }
    expect(calls.map { it["page"] } == listOf("1", "2"), "A full page reads the next page")
    expect(calls.all { it["month"] == "2025-04" && it["startDateTime"] == "2025-04-30" }, "Pagination retains query bounds")
    expect(androidRideTrips(state.copy(responses = complete), "2025-04-30").size == 21, "A trip after the first twenty records remains accessible")
    val failed = loadAndroidRideRequests(identity, listOf(trackRequest), { true }) { _, _, params ->
        if (params["page"] == "1") page(20) else AppReply(code = "synthetic-failure")
    }
    expect(failed[trackRequest.key]?.ok == false, "Failed later pages never publish a complete first page")
    var cappedCalls = 0
    val capped = loadAndroidRideRequests(identity, listOf(trackRequest), { true }) { _, _, _ -> cappedCalls++; page(20) }
    expect(cappedCalls == 20 && capped[trackRequest.key]?.code == "HISTORY_INCOMPLETE", "Safety cap is an explicit incomplete result")
    val invalid = loadAndroidRideRequests(identity, listOf(trackRequest), { true }) { _, _, _ -> AppReply(ok = true, data = JsonObject(emptyMap())) }
    expect(invalid[trackRequest.key]?.ok == false, "Malformed successful replies are not empty days")
    var sends = 0
    expect(loadAndroidRideRequests(identity, day, { false }) { _, _, _ -> sends++; page(0) }.isEmpty() && sends == 0, "Stale captures cannot start reads")
    changed.forEach { replacement ->
        var selected = identity
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val late = async { loadAndroidRideRequests(identity, listOf(trackRequest), { selected == identity }) { _, _, _ ->
            entered.complete(Unit); release.await(); page(1)
        } }
        entered.await(); selected = replacement; release.complete(Unit)
        expect(late.await().isEmpty(), "Late reply discarded after account/owner/VIN/either epoch changes")
    }
    run {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var adopted = false
        val job = launch { val reply = loadAndroidRideRequests(identity, listOf(trackRequest), { true }) { _, _, _ ->
            withContext(NonCancellable) { entered.complete(Unit); release.await(); page(1) }
        }; adopted = reply.isNotEmpty() }
        entered.await(); job.cancel(); release.complete(Unit); job.join()
        expect(!adopted && job.isCancelled, "A sent non-cooperative call cannot adopt a response after cancellation")
    }

    val months = androidRideYearMonths("2026-12-05")
    val emptyMonths = months.associate { month -> "ride_month/" + month to AppReply(ok = true, data = buildJsonObject { put("rideRecordList", JsonArray(emptyList())) }) }
    expect(androidRideYearComplete(state.copy(responses = emptyMonths), "2026-12-05", emptyList()), "Successful empty months are known zero activity")
    expect(!androidRideYearComplete(state.copy(responses = emptyMonths - ("ride_month/" + months.first())), "2026-12-05", emptyList()), "A missing month never becomes a full year total")

    val monthAnalysis = state.copy(responses = mapOf("analyse/2025-04" to AppReply(ok = true, data = buildJsonObject {
        put("rideMileage", 18.4); put("ridingTimeUnitMinute", 42.0); put("maxSpeed", 52.5)
    })))
    expect(androidRideMonthMetric(monthAnalysis, "2025-04", "rideMileage", emptyList()) == 18.4, "Monthly analyse total takes precedence")
    expect(androidRideMonthMetric(monthAnalysis, "2025-05", "rideMileage", emptyList()) == null, "Month analysis is query partitioned")
    expect(historyBatterySpec("72", "40.5", "20", true) == HistoryBatterySpec(72.0, 40.5, 20, true), "Original manual pack settings remain supported")
    expect(historyBatterySpec("", "", "", false) == HistoryBatterySpec(null, null, null, false), "Empty spec clears an override")
    for ((voltage, capacity, cells) in listOf(Triple("NaN", "40", "20"), Triple("72", "", "20"),
        Triple("161", "40", "20"), Triple("72", "0", "20"), Triple("72", "40", "41"), Triple("72", "40", "2.5"))) {
        expect(historyBatterySpec(voltage, capacity, cells, false) == null, "Invalid manual specifications never persist")
    }
    val now = 1_700_000_000_000L
    val known = AppHistorySample(identity.accountId, identity.ownerAccountId, identity.vin, now - 1000, voltage = 72.5, soc = 33.0)
    val unknown = known.copy(timeMs = now, voltage = null, soc = null)
    val samples = listOf(known, unknown, known.copy(accountId = "foreign", timeMs = now - 1),
        known.copy(ownerAccountId = "foreign", timeMs = now - 2), known.copy(vin = "foreign", timeMs = now - 3),
        known.copy(timeMs = now + 1000), known.copy(timeMs = now - 2 * 86_400_000L))
    val snapshot = batteryHistorySnapshot(state.copy(history = samples), "24h", null, false, false, now)
    expect(snapshot.analysis.historyPoints("soc").map { it.value } == listOf(33.0, null), "Fallback is owner/account/vehicle/range partitioned and keeps unknown SOC")
    expect(snapshot.analysis.historyPoints("v").map { it.value } == listOf(72.5, null), "Missing voltage is never copied from SOC or zero")
    expect(!snapshot.localAnalysisAvailable && snapshot.analysis.capacityAh == null && snapshot.analysis.healthPercent == null, "Observations do not fabricate local capacity/SOH")
    val analysis = BatteryAnalysis(capacity = buildJsonObject { put("ah", 25.5) })
    val local = HistoryHostReadout(identity, analysis = analysis, localAnalysisAvailable = true)
    expect(batteryHistorySnapshot(state, "7d", local, false, false, now).analysis.capacityAh == 25.5, "Exact host local analysis is retained")
    changed.forEach { replacement -> expect(!batteryHistorySnapshot(state, "7d", local.copy(identity = replacement), false, false, now).localAnalysisAvailable,
        "Local analysis is discarded after any identity/epoch mismatch") }
    val home = AppReply(ok = true, data = buildJsonObject { put("location", buildJsonObject { put("latitude", 30.0); put("longitude", 120.0) }); put("address", "Synthetic place") })
    expect(parkingPositionForDisplay(false, home.obj()) == null, "Hidden Home card never projects coordinates or address")
    for (shown in listOf(false, true)) {
        expect(androidRidePosition(state.copy(mapVisible = shown, responses = mapOf("vehicle_home" to home)))?.address == "Synthetic place",
            "Opening parking details does not depend on the Home eye")
    }
    expect(batteryHistoryReadout(listOf(BatteryHistoryPoint(1, null))).value == null, "Unknown resting readout stays unknown")
    expect(historyMapGcj(0.0, 0.0) == HistoryMapPoint(0.0, 0.0), "Outside-China coordinates retain the device datum")
    val mapped = historyMapGcj(120.0, 30.0)
    val original = historyMapWgs(mapped.longitude, mapped.latitude)
    expect(kotlin.math.abs(original.first - 120.0) < 0.000001 && kotlin.math.abs(original.second - 30.0) < 0.000001,
        "Phone-location map projection and generic navigation datum round-trip")
    println("PASS shared history production contracts: " + checks + " checks (query partition, complete pagination, identity epochs, cancellation, battery unknowns, location visibility)")
}
