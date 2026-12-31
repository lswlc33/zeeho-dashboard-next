package io.github.lswlc33.zeehocoui.battery

import io.github.lswlc33.zeehoshared.BatteryAnalysis
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.ui.HistoryHostReadout
import io.github.lswlc33.zeehocoui.ui.historyIdentity
import kotlinx.serialization.json.*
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
    /** An exact-identity result exists for this query, so refreshes can retain it in place. */
    val hasSnapshot: Boolean = false,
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

/** Readout fallback contains measured observations only, never derived capacity/SOH. */
internal fun batteryHistorySnapshot(app: AppState, range: String, local: HistoryHostReadout?, loading: Boolean,
    error: Boolean, nowMs: Long): BatteryHistoryState {
    val capture = app.historyIdentity()
    val identity = BatteryHistoryIdentity(app.currentAccountId, app.selectedVehicleAccountId, app.selectedVin,
        app.accountEpoch, app.vehicleEpoch)
    val host = local?.takeIf { it.identity == capture }
    val duration = when (range) { "3d" -> 3L; "7d" -> 7L; "30d" -> 31L; else -> 1L } * 86_400_000L
    val samples = if (capture == null) emptyList() else app.history.filter {
        it.accountId == capture.accountId && it.ownerAccountId == capture.ownerAccountId && it.vin == capture.vin &&
            it.timeMs > 0 && it.timeMs in (nowMs - duration)..nowMs
    }.distinctBy { it.timeMs }.sortedBy { it.timeMs }
    val report = buildJsonObject {
        put("points", buildJsonArray { samples.forEach { sample -> add(buildJsonObject {
            put("t", sample.timeMs)
            sample.soc?.takeIf { it.isFinite() && it in 0.0..100.0 }?.let { put("soc", it) }
            sample.voltage?.takeIf { it.isFinite() && it > 0 }?.let { put("v", it) }
        }) } })
    }
    return BatteryHistoryState(identity, app.vehicle?.name.orEmpty(), range, loading, error || host?.error == true,
        host?.analysis ?: BatteryAnalysis(history = report), canOpenSettings = false,
        localAnalysisAvailable = host?.localAnalysisAvailable == true, hasSnapshot = host != null)
}
