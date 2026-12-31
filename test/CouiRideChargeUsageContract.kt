package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*

/** Synthetic ledger and HTTP observations only; no real vehicle, account or host storage. */
fun main() {
    val end = 1_800_000_000_000L
    val until = end + 3_600_000L
    val now = until + 86_400_000L
    fun point(t: Long, soc: Int? = 90, metres: Int? = 100_000, gap: Boolean = false, state: Int = 1) = buildJsonObject {
        put("t", t); put("state", state); put("gap", gap)
        soc?.let { put("soc", it) }; metres?.let { put("odo", it) }
    }
    fun session(id: String, from: Long, to: Long, vararg pts: JsonObject, ended: Boolean = true,
        hidden: Boolean = false, truncated: Boolean = false) = buildJsonObject {
        put("id", id); put("from", from); put("to", to); put("ended", ended)
        put("hidden", hidden); put("truncated", truncated); put("pts", JsonArray(pts.toList()))
    }
    fun history(vararg rows: JsonObject, current: JsonObject? = null, owner: String = "owner") = buildJsonObject {
        put("ownerId", owner); put("vin", "SYNTHETIC"); put("current", current ?: JsonNull)
        put("sessions", JsonArray(rows.toList()))
    }
    fun reply(data: JsonObject, at: Long = now - 1_000) = AppReply(ok = true, data = data, requestAt = at - 10, receivedAt = at)
    val home = reply(buildJsonObject { put("totalRideMile", 140.5); put("chargeState", 0) })
    val battery = reply(buildJsonObject { put("bmssoc", 60) }, now - 500)
    val st = AppState(accounts = listOf(AppAccount("active", "", ""), AppAccount("owner", "", "")),
        currentAccountId = "active", selectedVin = "SYNTHETIC", selectedVehicleAccountId = "owner",
        vehicles = listOf(AppVehicle("SYNTHETIC", "", "owner")), accountEpoch = 1, vehicleEpoch = 2,
        responses = mapOf("vehicle_home" to home, "battery_info" to battery))
    val first = session("first", end - 60_000, end, point(end - 60_000, 80), point(end - 1_000))
    val active = session("active", until, now, point(until, 70, 125_000), ended = false)
    val hidden = session("hidden", until, until + 600_000, point(until, 70, 125_000), point(until + 600_000), hidden = true)
    val historical = BatteryChargeUsage(until, 3_600_000, true, 25.0, 20.0, 12.5)
    check(batteryChargeUsage(history(hidden, first), first, st, now) == historical)
    check(batteryChargeUsage(history(first, current = active), first, st, now) == historical)
    check(batteryChargeUsage(history(first, current = active), active, st, now) == null)
    check(batteryChargeUsage(history(first, owner = "other"), first, st, now) == null)
    check(batteryChargeUsage(history(first), first, st.copy(selectedVin = "OTHER"), now) == null)
    val empty = session("empty", until, until + 60_000)
    val emptyMetrics = historical.copy(distanceKm = null, usedPoints = null, kmPerTenPoints = null)
    check(batteryChargeUsage(history(hidden, empty, first), first, st, now) == emptyMetrics)
    fun between(next: JsonObject) = batteryChargeUsage(history(next, first), first, st, now)
    fun after(p: JsonObject) = between(session("next", until, until + 600_000, p))
    check(between(session("overlap", end - 1, until, point(until))) == null)
    check(between(session("future", now + 1, now + 2)) == null)
    check(between(session("cut", until, until + 600_000, point(until), truncated = true)) == emptyMetrics)
    check(after(point(until, gap = true)) == emptyMetrics)
    check(after(point(until, state = -1)) == emptyMetrics)
    check(after(point(until + 300_001)) == emptyMetrics)
    check(after(point(until, 70, 99_999)) == historical.copy(distanceKm = null, kmPerTenPoints = null))
    check(after(point(until, 70, null)) == historical.copy(distanceKm = null, kmPerTenPoints = null))
    check(after(point(until, 91, 125_000)) == historical.copy(usedPoints = null, kmPerTenPoints = null))
    check(after(point(until, null, 125_000)) == historical.copy(usedPoints = null, kmPerTenPoints = null))
    check(after(point(until)) == historical.copy(distanceKm = 0.0, usedPoints = 0.0, kmPerTenPoints = null))
    check(after(point(until, 86, 125_000))?.kmPerTenPoints == null)
    check(after(point(until, 85, 125_000))?.kmPerTenPoints == 50.0)
    val missingEnd = session("gap", end - 600_000, end, point(end - 600_000), point(end - 1_000, gap = true))
    check(batteryChargeUsage(history(hidden, missingEnd), missingEnd, st, now) == emptyMetrics)

    fun live(homeReply: AppReply = home, batteryReply: AppReply = battery) = batteryChargeUsage(history(first), first,
        st.copy(responses = mapOf("vehicle_home" to homeReply, "battery_info" to batteryReply)), now)
    val current = BatteryChargeUsage(now - 500, now - 500 - end, false, 40.5, 30.0, 13.5)
    check(live() == current)
    check(live(home.copy(stale = true)) == null)
    check(live(home.copy(retained = true)) == null)
    check(live(home.copy(receivedAt = now + 1)) == null)
    check(live(home.copy(requestAt = end, receivedAt = end)) == null)
    check(live(reply(buildJsonObject { put("chargeState", 1) })) == null)
    check(live(reply(buildJsonObject { put("totalRideMile", 141) })) == null)
    check(live(batteryReply = battery.copy(retained = true))?.usedPoints == null)
    check(live(batteryReply = battery.copy(requestAt = now - 120_000, receivedAt = now - 119_000))?.kmPerTenPoints == null)
    val range = BatteryRangeReadout(st.historyIdentity()!!, BatteryRangePreferences())
    fun summary(s: AppState) = range.withLatestChargeUsage(s, end - 60_000, end, point(end), now)
    check(summary(st) == range.copy(daysSinceCharge = 1, drivenKm = 40.5, usedPercent = 30.0, kmPerTenPercent = 13.5))
    check(summary(st.copy(accountEpoch = 2)) == range && summary(st.copy(vehicleEpoch = 3)) == range)
    val links = batteryChargeSessions(history(hidden, first, current = active))
    check(links.map { it.id } == listOf("active", "hidden", "first") && !links.first().ended && links[1].hidden)
    check(links.last().socStart == 80.0 && links.last().socEnd == 90.0)
    println("PASS charge usage: adjacent sessions, live observations, gaps, rollback, independent values, range and identity")
}
