package io.github.lswlc33.zeehocoui.profile

fun main() {
    var checks = 0
    fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
    val empty = ProfileModel()
    expect(empty.user == null && empty.accounts.count == 0, "Fresh state has no account or demo identity")
    expect(empty.accounts.currentLabel.isEmpty() && empty.accounts.credentialSummary.isEmpty(), "Fresh account fields remain empty")
    expect(!empty.readOnly, "Fresh real model does not manufacture preview mode")
    expect(empty.vehicle == ProfileVehicleModel(), "Missing vehicle facts remain absent while UI entries stay visible")
    expect(empty.background.guard == ProfileBackgroundIndicator.UNKNOWN && empty.background.tasks == ProfileBackgroundIndicator.UNKNOWN && empty.background.notifications == ProfileBackgroundIndicator.UNKNOWN, "Unread platform facts never imply enabled")
    expect(empty.background.protectionTotal == 0 && empty.background.notificationTotal == 0, "No background measurement totals are invented")
    expect(empty.background.signTimes.isEmpty() && empty.background.taskTimes.isEmpty(), "No daily execution schedule is invented")
    expect(!ProfileVehicleModel(vin = "contract-private-vin").toString().contains("contract-private"), "Vehicle model diagnostics redact identity")
    val ride = empty.ride
    expect(listOf(ride.mileage, ride.duration, ride.maxSpeed, ride.acceleration).all { it == "—" }, "Missing readings stay unknown")
    expect(ride.brakes == null && ride.overspeed == null, "Missing optional riding observations stay absent")
    val user = ProfileUserModel(nickname = "contract-private-nickname", avatarUrl = "contract-private-avatar", signature = "contract-private-signature")
    expect(user.serviceDaysLeft == null && user.serviceEndDate.isEmpty(), "No service expiry is invented")
    expect(listOf(user.points, user.signDays, user.green, user.posts, user.follows, user.fans).all { it == "—" }, "Missing user statistics stay unknown")
    val accounts = ProfileAccountsModel(count = 1, currentLabel = "contract-private-account", credentialSummary = "masked-summary")
    val populated = empty.copy(user = user, accounts = accounts)
    expect(populated.user == user && populated.accounts == accounts, "Host projection is preserved unchanged")
    expect(!populated.toString().contains("contract-private-"), "Display model diagnostics redact identity")
    expect(!populated.toString().contains("masked-summary"), "Display model diagnostics redact credential summary")
    expect(ProfileAccountsModel::class.java.declaredFields.none { it.name in listOf("token", "password", "userid", "accountEpoch", "vehicleEpoch") }, "Shared UI model does not own native credentials or epochs")
    expect(populated.copy(readOnly = true).readOnly, "Host controls preview read-only policy")
    println("PASS production shared ProfileModel: $checks empty-state/unknown/privacy assertions")
}
