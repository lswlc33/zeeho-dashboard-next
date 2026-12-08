package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import kotlinx.serialization.json.JsonObject

/** Platform storage only. Cloud reads always use AppRepository.callFeature in common code. */
data class HistoryReadRequest(
    val identity: AppFeatureIdentity,
    val range: String = "24h",
    val fromMs: Long? = null,
    val toMs: Long? = null,
    val includeAnalysis: Boolean = false,
    val force: Boolean = false,
)

data class HistoryHostReadout(
    val identity: AppFeatureIdentity,
    val samples: List<AppHistorySample> = emptyList(),
    val analysis: BatteryAnalysis = BatteryAnalysis(),
    val chargeHistory: JsonObject? = null,
    val localAnalysisAvailable: Boolean = false,
    val error: Boolean = false,
)

/** Local manual pack specifications. An empty pair clears the override, never substitutes SOC/SOH. */
data class HistoryBatterySpec(val voltage: Double?, val ampHours: Double?, val series: Int?, val dual: Boolean) {
    val valid: Boolean get() = (voltage == null && ampHours == null ||
        voltage?.let { it.isFinite() && it in 1.0..160.0 } == true &&
            ampHours?.let { it.isFinite() && it in 0.1..5000.0 } == true) && (series == null || series in 1..40)
}

internal fun historyBatterySpec(voltage: String, ampHours: String, series: String, dual: Boolean): HistoryBatterySpec? {
    if ((voltage.isBlank()) != (ampHours.isBlank())) return null
    val v = if (voltage.isBlank()) null else voltage.toDoubleOrNull() ?: return null
    val a = if (ampHours.isBlank()) null else ampHours.toDoubleOrNull() ?: return null
    val cells = if (series.isBlank()) null else series.toIntOrNull() ?: return null
    return HistoryBatterySpec(v, a, cells, dual).takeIf { it.valid }
}

data class HistoryMapPoint(val latitude: Double, val longitude: Double, val gapBefore: Boolean = false)
data class HistoryMapRequest(
    val identity: AppFeatureIdentity,
    val visible: Boolean,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val track: List<HistoryMapPoint> = emptyList(),
    val recenter: Int = 0,
    /** Increased only by the user's locate button; composing a map never requests permission. */
    val locate: Int = 0,
)

/** Implementations must revalidate both the shared capture and native storage receipt after IO. */
interface HistoryHostPort {
    suspend fun read(request: HistoryReadRequest): HistoryHostReadout?
    suspend fun saveBatterySpec(identity: AppFeatureIdentity, spec: HistoryBatterySpec): Boolean
    fun navigate(identity: AppFeatureIdentity, latitude: Double, longitude: Double, address: String): Boolean
    suspend fun address(identity: AppFeatureIdentity, latitude: Double, longitude: Double): String? = null
    @Composable fun MapSurface(request: HistoryMapRequest, modifier: Modifier = Modifier)
}

val LocalHistoryHostPort = staticCompositionLocalOf<HistoryHostPort?> { null }

internal fun AppState.historyIdentity(): AppFeatureIdentity? =
    if (account == null || vehicle == null) null else AppFeatureIdentity(
        currentAccountId, selectedVehicleAccountId, selectedVin, accountEpoch, vehicleEpoch)

internal fun AppState.matchesHistory(identity: AppFeatureIdentity): Boolean = historyIdentity() == identity
