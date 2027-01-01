package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text

/** The first-run preview is a UI-only surface; it is never inserted into AppState. */
internal enum class CouiPreviewMode { None, FirstRun }

internal fun couiPreviewMode(accountsLoaded: Boolean, accountCount: Int): CouiPreviewMode = when {
    !accountsLoaded -> CouiPreviewMode.None
    accountCount == 0 -> CouiPreviewMode.FirstRun
    else -> CouiPreviewMode.None
}

/** Directly displayed vehicle fields shared by real snapshots and the first-run sample. */
internal data class HomeVehicleDisplay(
    val onlineStatus: String? = null,
    val chargeState: String? = null,
    val headLock: String? = null,
    val seatLock: String? = null,
    val soc: Double? = null,
    val voltage: Double? = null,
    val mileageKm: Double? = null,
    val temperatureC: Double? = null,
)

internal fun AppReply.freshForHome(nowMs: Long): Boolean =
    live && receivedAt > 0 && nowMs - receivedAt in 0 until HOME_DATA_STALE_AFTER_MS

internal fun homeVehicleDisplay(state: AppState, nowMs: Long): HomeVehicleDisplay {
    val home = state.responses["vehicle_home"]?.takeIf { it.freshForHome(nowMs) }?.obj()
    return HomeVehicleDisplay(
        onlineStatus = home?.text("onlineStatus"),
        chargeState = home?.text("chargeState"),
        headLock = home?.text("headLock", "headLockState"),
        seatLock = home?.text("seatLockState", "seatLock"),
        soc = state.status?.soc,
        voltage = state.status?.voltage,
        mileageKm = state.status?.mileageKm,
        temperatureC = state.status?.temperatureC,
    )
}

/** Values copied from Android's CouiFirstRunPreview; they carry no account, VIN or credential. */
internal fun firstRunPreviewDisplay(): HomeVehicleDisplay = HomeVehicleDisplay(
    onlineStatus = "1",
    chargeState = "1",
    headLock = "1",
    seatLock = "1",
    soc = 72.0,
    voltage = 71.6,
    mileageKm = 1286.4,
    temperatureC = 30.5,
)
