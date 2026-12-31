package io.github.lswlc33.zeehowebnext

internal enum class CouiPreviewMode { None, FirstRun, OfficialVehicle }

internal fun couiPreviewMode(accountsLoaded: Boolean, accountCount: Int, selectedVin: String): CouiPreviewMode = when {
    !accountsLoaded -> CouiPreviewMode.None
    accountCount == 0 -> CouiPreviewMode.FirstRun
    selectedVin.trim().equals("MNC00000", ignoreCase = true) -> CouiPreviewMode.OfficialVehicle
    else -> CouiPreviewMode.None
}
