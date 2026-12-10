package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.home.HomeChargingModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

/** Home and the current-charge sheet use native chargeWatt/Amp semantics, without rescaling host live data. */
@Composable
internal fun rememberBatteryChargeHomeModel(repository: AppRepository, state: AppState): HomeChargingModel {
    val identity = state.historyIdentity()
    val host = LocalHistoryHostPort.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val latestState = rememberUpdatedState(state)
    var detail by remember(repository, host, identity, focused) { mutableStateOf<HistoryHostReadout?>(null) }
    LaunchedEffect(repository, host, identity, state.updatedAt, focused) {
        val capture = identity ?: return@LaunchedEffect
        if (!focused || host == null || !repository.featureIdentityCurrent(capture)) return@LaunchedEffect
        val updatedAt = state.updatedAt
        val current = {
            repository.featureIdentityCurrent(capture) && latestState.value.historyIdentity() == capture &&
                latestState.value.updatedAt == updatedAt
        }
        try {
            // Reuse the local ledger's ETA and the configured battery display scale, never request cloud data here.
            val read = host.read(HistoryReadRequest(capture, includeAnalysis = true))
            currentCoroutineContext().ensureActive()
            if (current()) detail = read?.takeIf { it.identity == capture }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) detail = null }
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
