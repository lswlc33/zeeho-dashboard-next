package io.github.lswlc33.zeehocoui.profile

import io.github.lswlc33.zeehocoui.data.AppState

/**
 * Android CouiFirstRunPreview values, projected only into display models after account loading.
 * The host supplies localized text and its current local month / today + 180 days. No account,
 * vehicle membership, VIN, credential, clock, network request or persistent sample is created.
 * Real-account and still-loading states return null and must use the normal response mapper.
 */
public fun profileFirstRunPreview(
    state: AppState,
    userName: String,
    signature: String,
    vehicleName: String,
    month: String,
    serviceEndDate: String,
    duration: String,
): ProfileModel? {
    if (!state.accountsLoaded || state.accounts.isNotEmpty()) return null
    return ProfileModel(
        user = ProfileUserModel(
            nickname = userName,
            signature = signature,
            serviceEndDate = serviceEndDate,
            serviceDaysLeft = 180,
            points = "1280",
            signDays = "16",
            green = "36.4",
            posts = "8",
            follows = "26",
            fans = "19",
        ),
        ride = ProfileRideModel(
            month = month,
            mileage = "186.5",
            duration = duration,
            maxSpeed = "52",
            acceleration = "24",
            brakes = "32",
            overspeed = "2",
        ),
        accounts = ProfileAccountsModel(),
        readOnly = true,
        vehicle = ProfileVehicleModel(
            name = vehicleName,
            model = "AE5i",
            cloudBoxVersion = "1.2.4",
            activationDate = "2025-09-16",
        ),
        // These are Android's explicit first-run summary examples, not platform permission facts.
        background = ProfileBackgroundModel(
            guard = ProfileBackgroundIndicator.PERIODIC,
            protectionTotal = 4,
            protectionUnknown = 4,
            tasks = ProfileBackgroundIndicator.OFF,
            notifications = ProfileBackgroundIndicator.ENABLED,
            notificationEnabled = 2,
            notificationTotal = 3,
        ),
    )
}
