package io.github.lswlc33.zeehocoui.ui.home

/** Account and vehicle owner are intentionally distinct identities. */
data class HomePageIdentity(val accountId: String, val vehicleOwnerAccountId: String, val vin: String)

data class HomeRideDay(val label: String, val mileageKm: Double)

/** Production snapshot; networking, persistence and confirmation tickets remain in the host. */
data class HomePageModel(
    val identity: HomePageIdentity? = null,
    val accountEpoch: Long = 0,
    val vehicleEpoch: Long = 0,
    val active: Boolean = true,
    val busy: Boolean = false,
    val readOnly: Boolean = false,
    val locationVisible: Boolean = false,
    val onlineStatus: String? = null,
    val chargeState: String? = null,
    val headLock: String? = null,
    val seatLock: String? = null,
    val soc: Double? = null,
    val primaryMetricTitle: String = "",
    val primaryMetricValue: String = "—",
    val primaryMetricUnit: String = "",
    val primaryMetricHidden: Boolean = false,
    val primaryMetricKnown: Boolean = false,
    val totalMileage: String = "—",
    val signal: String? = null,
    val syncedAt: String? = null,
    val todayMileageKm: Double? = null,
    val monthMileageKm: Double? = null,
    val monthRideMinutes: Double? = null,
    val averageSpeed: Double? = null,
    val rideDays: List<HomeRideDay> = emptyList(),
) {
    val charging: Boolean get() = chargeState == "1"
    val validSoc: Double? get() = soc?.takeIf { it.isFinite() && it in 0.0..100.0 }
    val canInteract: Boolean get() = active && !busy && !readOnly

    fun matchesCapture(captured: HomePageModel): Boolean =
        identity != null && identity == captured.identity &&
            accountEpoch == captured.accountEpoch && vehicleEpoch == captured.vehicleEpoch
}
