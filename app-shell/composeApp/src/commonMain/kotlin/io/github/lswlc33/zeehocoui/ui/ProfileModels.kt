package io.github.lswlc33.zeehocoui.profile

/** Display values only. Platform adapters retain credentials, identity epochs and network work. */
public data class ProfileModel(
    val user: ProfileUserModel? = null,
    val ride: ProfileRideModel = ProfileRideModel(),
    val accounts: ProfileAccountsModel = ProfileAccountsModel(),
    val readOnly: Boolean = false,
    val vehicle: ProfileVehicleModel = ProfileVehicleModel(),
    val background: ProfileBackgroundModel = ProfileBackgroundModel(),
    val growth: ProfileGrowthModel = ProfileGrowthModel(),
    val badges: List<ProfileBadgeModel> = emptyList(),
)

public data class ProfileUserModel(
    val nickname: String,
    val signature: String = "",
    val avatarUrl: String = "",
    val serviceEndDate: String = "",
    val serviceDaysLeft: Int? = null,
    val points: String = "—",
    val signDays: String = "—",
    val green: String = "—",
    val posts: String = "—",
    val follows: String = "—",
    val fans: String = "—",
    val badges: String = "—",
) {
    override fun toString(): String = "ProfileUserModel(redacted)"
}

public data class ProfileGrowthModel(
    val value: String = "—",
    val level: String = "—",
    val nextLevelValue: String = "—",
    val totalEquityNumber: Int? = null,
    val unlockedEquityNumber: Int? = null,
    val monthValue: String = "—",
    val dayValue: String = "—",
)

public data class ProfileBadgeModel(
    val userBadgeId: String = "",
    val badgeId: String,
    val name: String,
    val imageUrl: String = "",
    val level: String = "",
    val totalTimes: String = "",
    val condition: String = "",
    val ifWear: Boolean = false,
    val currentTimes: String = "",
    val badgeType: String = "",
    val acquireTime: String = "",
    val ifAcquires: String = "",
) {
    val acquired: Boolean get() = ifAcquires in setOf("1", "true", "TRUE") || (userBadgeId.isNotBlank() && userBadgeId != "0")
}

public data class ProfileRideModel(
    val month: String = "",
    val mileage: String = "—",
    val duration: String = "—",
    val maxSpeed: String = "—",
    val acceleration: String = "—",
    val brakes: String? = null,
    val overspeed: String? = null,
)

/** credentialSummary must already be masked. Never pass a raw token. */
public data class ProfileAccountsModel(
    val count: Int = 0,
    val currentLabel: String = "",
    val credentialSummary: String = "",
) {
    override fun toString(): String = "ProfileAccountsModel(count=$count,redacted)"
}
