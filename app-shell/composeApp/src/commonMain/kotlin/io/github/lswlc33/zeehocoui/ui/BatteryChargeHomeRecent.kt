package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import io.github.lswlc33.zeehocoui.battery.BatteryHealthValues
import io.github.lswlc33.zeehocoui.battery.BatteryStat
import io.github.lswlc33.zeehocoui.battery.batteryNumberText
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehoshared.BatteryAnalysis
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

/** Native CouiRecentChargeCard layout. Only the host supplies usage/range/calculator data; unknown stays unknown. */
@Composable
internal fun HomeRecentChargeCard(repository: AppRepository, state: AppState, onOpenHistory: () -> Unit, modifier: Modifier = Modifier) {
    val identity = state.historyIdentity()
    val host = LocalHistoryHostPort.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val currentState = rememberUpdatedState(state)
    var expanded by remember(identity) { mutableStateOf(false) }
    var range by remember(identity) { mutableStateOf<BatteryRangeReadout?>(null) }
    var detail by remember(identity) { mutableStateOf<HistoryHostReadout?>(null) }
    var loading by remember(identity) { mutableStateOf(false) }
    var failed by remember(identity) { mutableStateOf(false) }
    LaunchedEffect(repository, host, identity, state.updatedAt, focused) {
        val capture = identity ?: return@LaunchedEffect
        if (!focused || host == null || !repository.featureIdentityCurrent(capture)) return@LaunchedEffect
        val updatedAt = state.updatedAt
        try {
            val read = host.batteryRange(capture)
            currentCoroutineContext().ensureActive()
            if (repository.featureIdentityCurrent(capture) && currentState.value.historyIdentity() == capture &&
                currentState.value.updatedAt == updatedAt && read?.identity == capture) range = read
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the successful same-identity range while this read is unavailable. */ }
    }
    LaunchedEffect(repository, host, identity, state.updatedAt, focused, expanded) {
        val capture = identity ?: return@LaunchedEffect
        if (!expanded || !focused || host == null || !repository.featureIdentityCurrent(capture)) return@LaunchedEffect
        val updatedAt = state.updatedAt
        loading = true; failed = false
        try {
            val read = host.read(HistoryReadRequest(capture, includeAnalysis = true))
            currentCoroutineContext().ensureActive()
            if (repository.featureIdentityCurrent(capture) && currentState.value.historyIdentity() == capture && currentState.value.updatedAt == updatedAt) {
                if (read != null && read.identity == capture && !read.error) detail = read
                failed = read == null || read.error || read.identity != capture
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (repository.featureIdentityCurrent(capture)) failed = true }
        finally { if (repository.featureIdentityCurrent(capture)) loading = false }
    }
    val dayText = range?.daysSinceCharge?.let { days ->
        if (days == 0) stringResource(Res.string.battery_recent_less_day) else stringResource(Res.string.battery_recent_days, days)
    }
    val short = dayText.orEmpty()
    MediaHomeSurfaceCard(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), animateHeight = false) {
        Column {
            BasicComponent(onClick = { expanded = !expanded }, endActions = {
                Icon(COUIIcons.ExpandMore, stringResource(if (expanded) Res.string.battery_recent_collapse else Res.string.battery_recent_expand),
                    Modifier.size(20.dp).rotate(if (expanded) 180f else 0f))
            }, content = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(Res.string.battery_recent_title), style = COUITheme.textStyles.headlineXS)
                    Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.CenterStart) {
                        androidx.compose.animation.AnimatedVisibility(visible = short.isNotBlank(), enter = fadeIn(tween(180)), exit = fadeOut(tween(120))) {
                            Text(stringResource(Res.string.battery_recent_since) + " · " + short,
                                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            })
            AnimatedVisibility(visible = expanded, modifier = Modifier.fillMaxWidth(),
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()) {
                val now = Clock.System.now().toEpochMilliseconds()
                val last = (detail?.chargeHistory?.get("sessions") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    .filter { it.text("ended") != "false" }.maxByOrNull { androidRideMillis(it.text("to")) ?: 0L }?.takeIf { row ->
                        val from = androidRideMillis(row.text("from")); val to = androidRideMillis(row.text("to"))
                        row.text("hidden") != "true" && (row["pts"] as? JsonArray)?.size?.let { it >= 2 } == true && from != null && to != null && to > from && to <= now
                    }
                Column(Modifier.fillMaxWidth().dashboardCardHeight().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (last != null) {
                        BatteryHealthValues(detail?.takeIf { it.localAnalysisAvailable }?.analysis ?: BatteryAnalysis())
                        val energy = batteryChargeEnergy(last)
                        val usage = batteryChargeUsage(detail?.chargeHistory, last, state, now).takeUnless { loading || failed }
                        val snapshot = range
                        val remaining = snapshot?.remainingKm
                        val depleted = snapshot?.depleted == true; val reserve = snapshot?.lowReserve == true
                        val cells = buildList {
                            add(Triple(stringResource(Res.string.battery_recent_remaining), when {
                                depleted -> stringResource(Res.string.battery_recent_depleted)
                                reserve -> stringResource(Res.string.battery_recent_reserve)
                                remaining != null -> stringResource(Res.string.battery_recent_approx, batteryNumberText(remaining, 1))
                                else -> "—"
                            }, if (remaining != null && !depleted && !reserve) "km" else ""))
                            energy.kwh?.let { add(Triple(stringResource(energy.labelResource()), batteryChargeKwhText(it), "kWh")) }
                            androidRideSessionMinutes(last)?.takeIf { it > 0 }?.let { add(Triple(stringResource(Res.string.bsh_duration), androidRideMinutes(it), "")) }
                            dayText?.let { add(Triple(stringResource(Res.string.battery_recent_since), it, "")) }
                        }
                        cells.chunked(2).forEachIndexed { index, pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                pair.forEachIndexed { column, (label, value, unit) -> BatteryStat(label, value, unit, Modifier.weight(1f),
                                    tooltip = if (index == 0 && column == 0 && value == "—") stringResource(Res.string.battery_recent_range_unknown) else null) }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                        BatteryChargeUsageStats(usage)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (loading) CircularProgressIndicator(Modifier.size(20.dp))
                        Text(stringResource(when {
                            last != null -> Res.string.battery_recent_estimate_note
                            loading -> Res.string.bsh_loading
                            failed -> Res.string.bsh_read_error
                            else -> Res.string.bsh_no_records
                        }), Modifier.weight(1f), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        Button(onClick = onOpenHistory, enabled = expanded, minWidth = 0.dp, minHeight = 32.dp, cornerRadius = 16.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton, contentColor = COUITheme.colorScheme.labelPrimary)) {
                            Text(stringResource(Res.string.bsh_records), style = COUITheme.textStyles.bodyS)
                        }
                    }
                }
            }
        }
    }
}
