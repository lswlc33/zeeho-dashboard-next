package io.github.lswlc33.zeehocoui.battery

import io.github.lswlc33.zeehoshared.BatteryAnalysis
import kotlinx.coroutines.flow.StateFlow

/** Each host captures all three identities and discards results after any identity/epoch changes. */
data class BatteryHistoryIdentity(
    val accountId: String = "",
    val ownerAccountId: String = "",
    val vin: String = "",
    val accountEpoch: Long = 0L,
    val vehicleEpoch: Long = 0L,
)

data class BatteryHistoryState(
    val identity: BatteryHistoryIdentity = BatteryHistoryIdentity(),
    val vehicleName: String = "",
    val range: String = "24h",
    val loading: Boolean = false,
    val error: Boolean = false,
    val analysis: BatteryAnalysis = BatteryAnalysis(),
    val readOnly: Boolean = false,
    val canOpenSettings: Boolean = true,
    /** False for report-only hosts until the exact local calculator/ledger is available. */
    val localAnalysisAvailable: Boolean = true,
)

/** Platform storage/calculator port. It may carry the exact Android bridge output during migration. */
interface BatteryHistoryPort {
    val state: StateFlow<BatteryHistoryState>
    fun refresh()
    fun selectRange(range: String)
    fun openSettings()
    fun openChargeSession(id: String)
    /** Platform-local formatting, no artificial timestamp or sample generation. */
    fun formatTime(timeMs: Long): String = timeMs.toString()
}
