package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.home.HomeChargingModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

/** A successful local analysis belongs to one account/vehicle frame and source observation time. */
internal data class BatteryMeasuredSnapshot(val identity: AppFeatureIdentity, val updatedAt: Long, val readout: HistoryHostReadout)

/** Reject late or report-only results. Focus is deliberately absent: it controls work, never displayed facts. */
internal fun batteryMeasuredSnapshot(
    previous: BatteryMeasuredSnapshot?, identity: AppFeatureIdentity, updatedAt: Long, readout: HistoryHostReadout?,
): BatteryMeasuredSnapshot? = when {
    readout != null && readout.identity == identity && readout.localAnalysisAvailable &&
        (!readout.error || readout.analysis.capacityAh != null || readout.analysis.healthPercent != null) ->
        BatteryMeasuredSnapshot(identity, updatedAt, readout)
    else -> previous?.takeIf { it.identity == identity }
}

/** Same local calculator and identity/time capture as battery detail; never derives health from live SOC/SOH. */
@Composable
internal fun rememberBatteryHealthAnalysis(repository: AppRepository?, state: AppState): BatteryAnalysis {
    val identity = state.historyIdentity()
    val host = LocalHistoryHostPort.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val currentFocus = rememberUpdatedState(focused)
    val latestState = rememberUpdatedState(state)
    var snapshot by remember(repository, host, identity) { mutableStateOf<BatteryMeasuredSnapshot?>(null) }
    // Focus gates request start, while identity/time own the retained analysis snapshot.
    LaunchedEffect(repository, host, identity, state.updatedAt) {
        snapshotFlow { currentFocus.value }.distinctUntilChanged().collectLatest { active ->
            val capture = identity ?: return@collectLatest
            val activeRepository = repository ?: return@collectLatest
            if (!active || host == null || !activeRepository.featureIdentityCurrent(capture)) return@collectLatest
            val updatedAt = state.updatedAt
            val current = {
                activeRepository.featureIdentityCurrent(capture) && latestState.value.historyIdentity() == capture &&
                    latestState.value.updatedAt == updatedAt
            }
            try {
                val read = host.read(HistoryReadRequest(capture, includeAnalysis = true))
                currentCoroutineContext().ensureActive()
                if (current()) snapshot = batteryMeasuredSnapshot(snapshot, capture, updatedAt, read)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Preserve the last successful reading for this identity and its original time. */ }
        }
    }
    return snapshot?.takeIf { it.identity == identity }?.readout?.analysis ?: BatteryAnalysis()
}

/** Home and the current-charge sheet use native chargeWatt/Amp semantics, without rescaling host live data. */
@Composable
internal fun rememberBatteryChargeHomeModel(repository: AppRepository, state: AppState): HomeChargingModel {
    val identity = state.historyIdentity()
    val host = LocalHistoryHostPort.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val currentFocus = rememberUpdatedState(focused)
    val latestState = rememberUpdatedState(state)
    var detail by remember(repository, host, identity) { mutableStateOf<HistoryHostReadout?>(null) }
    // Focus gates request start, while identity/time own the retained charge snapshot.
    LaunchedEffect(repository, host, identity, state.updatedAt) {
        snapshotFlow { currentFocus.value }.distinctUntilChanged().collectLatest { active ->
            val capture = identity ?: return@collectLatest
            if (!active || host == null || !repository.featureIdentityCurrent(capture)) return@collectLatest
            val updatedAt = state.updatedAt
            val current = {
                repository.featureIdentityCurrent(capture) && latestState.value.historyIdentity() == capture &&
                    latestState.value.updatedAt == updatedAt
            }
            try {
                // Reuse the local ledger's ETA and the configured battery display scale, never request cloud data here.
                val read = host.read(HistoryReadRequest(capture, includeAnalysis = true))
                currentCoroutineContext().ensureActive()
                if (current() && read != null && read.identity == capture && !read.error) detail = read
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* A temporary read failure must not erase the visible same-identity snapshot. */ }
        }
    }
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    val battery = state.responses["battery_info"]?.takeIf { it.ok }?.obj()
    val readings = batteryChargeReadings(home, battery, detail?.analysis?.scale ?: 1)
    val etaAt = batteryChargeEtaAt(detail?.chargeHistory, Clock.System.now().toEpochMilliseconds())
    return HomeChargingModel(
        title = etaAt?.let { stringResource(Res.string.battery_charge_eta_at, batteryChargeClock(it)) }
            ?: stringResource(Res.string.battery_parity_current),
        subtitle = readings.chargedMinutes?.let {
            stringResource(Res.string.battery_charge_elapsed, batteryChargeDuration(it))
        } ?: stringResource(Res.string.battery_parity_current),
        powerW = readings.powerW,
        temperatureC = readings.temperatureC,
        currentA = readings.currentA,
    )
}

@Composable
internal fun batteryChargeDuration(minutes: Double?): String {
    if (minutes == null || !minutes.isFinite() || minutes < 0) return "—"
    val total = minutes.toInt()
    return when {
        total < 60 -> stringResource(Res.string.battery_charge_minutes, total)
        total % 60 == 0 -> stringResource(Res.string.battery_charge_hours, total / 60)
        else -> stringResource(Res.string.battery_charge_hours_minutes, total / 60, total % 60)
    }
}

@Composable
internal fun batteryChargeClock(atMs: Long): String {
    val clock = formatHomeLocalDateTime(atMs, "HH:mm")
    val tomorrow = formatHomeLocalDateTime(atMs, "yyyy-MM-dd") >
        formatHomeLocalDateTime(Clock.System.now().toEpochMilliseconds(), "yyyy-MM-dd")
    return if (tomorrow) stringResource(Res.string.battery_parity_tomorrow, clock) else clock
}
