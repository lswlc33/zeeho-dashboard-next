package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Shared history destinations. Cloud reads use captured shared requests; storage/maps are host ports. */
@Composable
internal fun AndroidRidePage(
    path: String,
    state: AppState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    repository: AppRepository? = null,
) {
    CompositionLocalProvider(LocalAndroidRideRepository provides repository) {
        // UI intent must not survive an account, vehicle membership, or destination change.
        key(path, state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin,
            state.accountEpoch, state.vehicleEpoch) {
            val route = path.substringBefore('?').trim('/').split('/')
            when (route.firstOrNull()) {
                "ride_day" -> AndroidRideDayPage(route.getOrNull(1).orEmpty(), state, onBack, onOpen, modifier)
                "ride_trip" -> AndroidRideTripPage(route.getOrNull(1).orEmpty(), route.drop(2).joinToString("/"), state, onBack, modifier)
                "charge" -> AndroidRideChargePage(state, onBack, modifier, path.substringAfter("?session=", "").let(::androidRideDecode))
                "big_map", "location" -> AndroidRideLocationPage(state, onBack, modifier)
                "battery_telemetry_history" -> AndroidRideTelemetryPage(state, onBack, modifier)
                else -> AndroidRideHistoryPage(state, onBack, onOpen, modifier)
            }
        }
    }
}

internal class AndroidRideFeedback(val snackbar: SnackbarHostState, val unavailable: () -> Unit,
    val refresh: () -> Unit, val loading: Boolean = false, val error: Boolean = false)

@Composable
internal fun rememberAndroidRideFeedback(load: AndroidRideLoad? = null): AndroidRideFeedback {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val message = stringResource(Res.string.ride_parity_action_unavailable)
    val unavailable: () -> Unit = { scope.launch { snackbar.showSnackbar(message) }; Unit }
    return AndroidRideFeedback(snackbar, unavailable, if (LocalAndroidRideRepository.current == null) unavailable else load?.refresh ?: unavailable, load?.loading == true, load?.error == true)
}

@Composable
internal fun AndroidRideScaffold(
    title: String,
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    feedback: AndroidRideFeedback = rememberAndroidRideFeedback(),
    overlays: @Composable () -> Unit = {},
    showVehicleSubtitle: Boolean = true,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val (refreshing, refresh) = rememberCouiPullRefresh(feedback.loading, feedback.refresh)
    CouiPage(title = title, subtitle = if (showVehicleSubtitle) state.vehicle?.name.orEmpty() else "", onBack = onBack,
        modifier = modifier, wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        refreshing = refreshing, onRefresh = refresh, overlays = overlays,
        actions = { IconButton(onClick = feedback.refresh) {
            Icon(COUIIcons.Refresh, stringResource(Res.string.ride_parity_refresh))
        } }, content = {
            if (feedback.error) item("history_read_error") { AndroidRideNotice(stringResource(Res.string.history_shared_read_error)) }
            content()
        })
}

@Composable
internal fun AndroidRideCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun AndroidRideNotice(title: String, summary: String = stringResource(Res.string.ride_parity_data_unavailable)) {
    AndroidRideCard { CardListGroup { item { BasicComponent(title = title, summary = summary) } } }
}

@Composable
internal fun AndroidRideMetrics(cells: List<Triple<String, String, String>>) {
    AndroidRideCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            cells.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    pair.forEach { (label, value, unit) ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                            if (value == "—") MissingValueTooltip(stringResource(Res.string.ride_parity_data_unavailable), textStyle = COUITheme.textStyles.headlineS)
                            else Text(if (unit.isBlank()) value else "$value $unit", style = COUITheme.textStyles.headlineS)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun AndroidRideFold(title: String, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    AndroidRideCard {
        CardListGroup { item { BasicComponent(title = title,
            summary = stringResource(if (open) Res.string.ride_parity_collapse else Res.string.ride_parity_expand),
            onClick = { open = !open }) } }
        ExpandableGroupContent(expanded = open) { if (open) content() }
    }
}

/** Real timestamp axis; absent readings and gaps are not interpolated. */
@Composable
internal fun AndroidRideChart(title: String, points: List<AndroidRidePoint>, unit: String, modifier: Modifier = Modifier) {
    val valid = points.filter { it.value?.isFinite() == true }
    val color = COUITheme.colorScheme.primary
    val baseline = COUITheme.colorScheme.divider
    val empty = stringResource(Res.string.ride_parity_no_samples)
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = COUITheme.textStyles.headlineXS)
        if (valid.isEmpty()) Text(empty, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        else {
            val min = valid.minOf { it.value!! }; val max = valid.maxOf { it.value!! }
            Text(androidRideNumber(min) + "–" + androidRideNumber(max) + " " + unit,
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            val description = title + ": " + valid.size + " · " + androidRideTime(valid.first().timeMs) + "–" + androidRideTime(valid.last().timeMs)
            Canvas(Modifier.fillMaxWidth().height(150.dp).semantics { contentDescription = description }) {
                val start = points.minOfOrNull { it.timeMs } ?: 0L
                val span = ((points.maxOfOrNull { it.timeMs } ?: start) - start).coerceAtLeast(1L).toDouble()
                val range = (max - min).takeIf { it > 0 } ?: 1.0
                fun location(p: AndroidRidePoint): Offset = Offset(
                    ((p.timeMs - start) / span * size.width).toFloat(),
                    (size.height - 8.dp.toPx() - (p.value!! - min) / range * (size.height - 16.dp.toPx())).toFloat())
                drawLine(baseline, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                points.zipWithNext().forEach { (a, b) ->
                    if (a.value?.isFinite() == true && b.value?.isFinite() == true && b.timeMs - a.timeMs in 1..900_000L)
                        drawLine(color, location(a), location(b), 2.dp.toPx(), StrokeCap.Round)
                }
                valid.forEach { drawCircle(color, 2.dp.toPx(), location(it)) }
            }
            Text(androidRideTime(valid.first().timeMs) + " – " + androidRideTime(valid.last().timeMs),
                style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
        }
    }
}

@Composable
internal fun AndroidRideSection(title: String) { PreferenceCategory(title = title) }
