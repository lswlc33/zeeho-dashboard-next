package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.battery.BatteryHistoryState
import io.github.lswlc33.zeehocoui.battery.batteryHistorySnapshot
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehoshared.batteryNumber
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Load the local pack only on demand; opening settings does not visit History or refresh the cloud. */
@Composable
internal fun HomeBatterySettings(
    show: Boolean, state: AppState, repository: AppRepository, host: HistoryHostPort?,
    onDismiss: () -> Unit, onSaved: () -> Unit,
) {
    val identity = state.historyIdentity()
    var snapshot by remember(identity, host, show) {
        mutableStateOf(BatteryHistoryState(loading = show, localAnalysisAvailable = false))
    }
    LaunchedEffect(identity, host, show) {
        if (!show || identity == null || host == null || !repository.featureIdentityCurrent(identity)) return@LaunchedEffect
        val result = try { host.read(HistoryReadRequest(identity, includeAnalysis = true)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (repository.featureIdentityCurrent(identity)) {
            snapshot = batteryHistorySnapshot(state, "24h", result, loading = false,
                error = result?.identity != identity, nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds())
        }
    }
    AndroidRideBatterySettings(show, snapshot, identity, repository, host, onDismiss, onSaved)
}

/** Common editor, backed by the same native nominal/series/dual transaction as Android's original page. */
@Composable
internal fun AndroidRideBatterySettings(
    show: Boolean,
    state: BatteryHistoryState,
    identity: AppFeatureIdentity?,
    repository: AppRepository,
    host: HistoryHostPort?,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val nominal = state.analysis.nominal
    var voltage by remember(identity, show, nominal) { mutableStateOf(nominal.batteryNumber("v")?.toString().orEmpty()) }
    var capacity by remember(identity, show, nominal) { mutableStateOf(nominal.batteryNumber("ah")?.toString().orEmpty()) }
    var series by remember(identity, show, nominal) { mutableStateOf(nominal.batteryNumber("series")?.toInt()?.toString().orEmpty()) }
    var dual by remember(identity, show, state.analysis.scale) { mutableStateOf(state.analysis.scale == 2) }
    var busy by remember(identity, show) { mutableStateOf(false) }
    var failed by remember(identity, show) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = !state.loading && !state.error && state.localAnalysisAvailable
    val spec = historyBatterySpec(voltage, capacity, series, dual)
    val active = rememberUpdatedState(show)
    CouiBottomSheet(show = show, title = stringResource(Res.string.bsh_settings), onDismiss = { if (!busy) onDismiss() }) {
        BatteryChargeRangeSettings(show, identity, repository, host, onSaved)
        if (state.loading) {
            LoadingPlaceholder(height = 96.dp)
            return@CouiBottomSheet
        }
        if (state.error) Text(stringResource(Res.string.ios_error_read), Modifier.padding(horizontal = 20.dp))
        Text(stringResource(Res.string.bsh_spec_note), Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        InputView(value = voltage, onValueChange = { voltage = it.take(32) }, title = stringResource(Res.string.bsh_rated_voltage),
            enabled = !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        InputView(value = capacity, onValueChange = { capacity = it.take(32) }, title = stringResource(Res.string.bsh_rated_capacity),
            enabled = !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        InputView(value = series, onValueChange = { series = it.take(3) }, title = stringResource(Res.string.bsh_series),
            enabled = !busy, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
            item { SwitchPreference(title = stringResource(Res.string.bsh_dual), summary = stringResource(Res.string.bsh_dual_note),
                checked = dual, enabled = !busy, onCheckedChange = { dual = it }) }
        } }
        if (spec == null || failed) Text(stringResource(if (failed) Res.string.bsh_save_failed else Res.string.bsh_invalid),
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = COUITheme.textStyles.bodyS)
        DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.ride_parity_cancel), enabled = !busy, onClick = onDismiss),
            positive = DialogButtonBarAction(stringResource(Res.string.bsh_save), enabled = ready && spec != null && !busy && identity != null && host != null,
                recommended = true) {
                val capture = identity
                if (active.value && ready && spec != null && capture != null && host != null && repository.featureIdentityCurrent(capture)) {
                    busy = true
                    scope.launch {
                        try {
                            val saved = host.saveBatterySpec(capture, spec)
                            if (active.value && repository.featureIdentityCurrent(capture)) {
                                failed = !saved
                                if (saved) { onSaved(); onDismiss() }
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { if (active.value && repository.featureIdentityCurrent(capture)) failed = true }
                        finally { if (active.value && repository.featureIdentityCurrent(capture)) busy = false }
                    }
                }
            })
    }
}
