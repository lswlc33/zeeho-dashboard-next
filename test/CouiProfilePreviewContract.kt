package io.github.lswlc33.zeehocoui.profile

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*

fun main() {
    var checks = 0
    fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
    fun preview(state: AppState) = profileFirstRunPreview(
        state, "Sample rider", "Weekend rides and scenic routes", "Sample vehicle",
        "2026-12", "2027-06-03", "7h6m",
    )
    expect(preview(AppState()) == null, "Do not show samples before account loading finishes")
    val account = AppAccount("fixture-account", "fixture-private-token", "fixture-user", name = "Real account")
    for (loaded in listOf(false, true)) {
        expect(preview(AppState(accounts = listOf(account), accountsLoaded = loaded)) == null,
            "A nonempty account list never becomes first-run, even without current account")
        expect(preview(AppState(accounts = listOf(account), currentAccountId = account.id, accountsLoaded = loaded)) == null,
            "A current real account never becomes first-run")
    }
    val empty = AppState(accountsLoaded = true)
    val model = requireNotNull(preview(empty))
    val user = requireNotNull(model.user)
    expect(model.readOnly, "Preview is explicitly read-only")
    expect(model.accounts == ProfileAccountsModel(), "Preview has no account label, count or credential summary")
    expect(user.nickname == "Sample rider" && user.signature == "Weekend rides and scenic routes", "Host-localized user text is retained")
    expect(user.avatarUrl.isEmpty(), "Preview never creates an avatar network URL")
    expect(user.serviceDaysLeft == 180 && user.serviceEndDate == "2027-06-03", "Use Android 180-day example and host-supplied local end date")
    expect(user.points == "1280" && user.signDays == "16" && user.green == "36.4", "Original Android first-run primary statistics")
    expect(user.posts == "8" && user.follows == "26" && user.fans == "19", "Original Android first-run social statistics")
    expect(model.ride == ProfileRideModel("2026-12", "186.5", "7h6m", "52", "24", "32", "2"), "All Android preview analysis values and host-localized duration")
    expect(model.vehicle == ProfileVehicleModel("Sample vehicle", "AE5i", "", "1.2.4", "2025-09-16"), "Original Android vehicle properties without a VIN")
    expect(model.background == ProfileBackgroundModel(
        guard = ProfileBackgroundIndicator.PERIODIC, protectionTotal = 4, protectionUnknown = 4,
        tasks = ProfileBackgroundIndicator.OFF, notifications = ProfileBackgroundIndicator.ENABLED,
        notificationEnabled = 2, notificationTotal = 3,
    ), "Original Android explicit preview summaries, not host capability facts")
    val stale = empty.copy(
        currentAccountId = "stale-account", selectedVin = "stale-vin", selectedVehicleAccountId = "stale-owner",
        vehicles = listOf(AppVehicle("stale-vin", "stale vehicle", "stale-owner")),
        responses = mapOf("user_info" to AppReply(ok = true, data = Json.parseToJsonElement(
            """{"nickName":"stale user","avatar":"https://invalid.example/avatar","score":999}"""))),
    )
    expect(preview(stale) == model, "Loaded-empty preview ignores retained account, VIN and response data")
    expect(preview(stale.copy(accountsLoaded = false)) == null, "Loading fence also applies when responses remain")
    expect(empty.accounts.isEmpty() && empty.vehicles.isEmpty() && empty.responses.isEmpty(), "Projection never populates repository state")
    expect(stale.responses.size == 1 && stale.selectedVin == "stale-vin", "Projection never rewrites retained state")
    val localized = requireNotNull(profileFirstRunPreview(empty, "示例骑友", "周末骑行，沿途慢慢看", "示例小车", "2027-01", "2027-07-01", "7小时6分钟"))
    expect(localized.user?.nickname == "示例骑友" && localized.user.signature == "周末骑行，沿途慢慢看", "Chinese resources can be supplied without platform APIs")
    expect(localized.vehicle.name == "示例小车" && localized.ride.duration == "7小时6分钟", "Vehicle and duration localization stays at the host")
    expect(localized.ride.month == "2027-01" && localized.user?.serviceEndDate == "2027-07-01", "Clock and timezone remain host-owned")
    for (privateValue in listOf("stale-account", "stale-vin", "stale-owner", "stale user", "fixture-private-token", "https://invalid.example/avatar")) {
        expect(!model.toString().contains(privateValue), "Preview diagnostics exclude retained identity and network values")
    }
    println("PASS production profile first-run preview: $checks trigger/value/read-only/privacy assertions")
}
