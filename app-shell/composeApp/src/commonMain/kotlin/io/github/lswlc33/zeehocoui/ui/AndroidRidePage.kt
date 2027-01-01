package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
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
                "ride_trip" -> AndroidRideTripPage(route.getOrNull(1).orEmpty(), route.drop(2).joinToString("/"), state, onBack, onOpen, modifier)
                "ride_replay" -> AndroidRideReplayPage(route.getOrNull(1).orEmpty(), route.drop(2).joinToString("/"), state, onBack, modifier)
                "charge" -> AndroidRideChargePage(state, onBack, modifier, path.substringAfter("?session=", "").let(::androidRideDecode))
                "big_map", "location" -> AndroidRideLocationPage(state, onBack, modifier)
                "battery_telemetry_history" -> AndroidRideTelemetryPage(state, onBack, modifier)
                else -> AndroidRideHistoryPage(state, onBack, onOpen, modifier)
            }
        }
    }
}

internal class AndroidRideFeedback(val snackbar: SnackbarHostState, val unavailable: () -> Unit,
    val refresh: () -> Unit, val loading: Boolean, val error: Boolean, val hasSnapshot: Boolean)

@Composable
internal fun rememberAndroidRideFeedback(load: AndroidRideLoad? = null): AndroidRideFeedback {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val message = stringResource(Res.string.ride_parity_action_unavailable)
    val unavailable: () -> Unit = { scope.launch { snackbar.showSnackbar(message) }; Unit }
    return AndroidRideFeedback(snackbar, unavailable, if (LocalAndroidRideRepository.current == null) unavailable else load?.refresh ?: unavailable,
        load?.loading == true, load?.error == true, load?.hasSnapshot == true)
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
    listState: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val (refreshing, refresh) = rememberCouiPullRefresh(feedback.loading, feedback.refresh)
    if (feedback.error && !feedback.loading && feedback.hasSnapshot) {
        val message = stringResource(Res.string.history_shared_read_error)
        LaunchedEffect(feedback.snackbar) { feedback.snackbar.showSnackbar(message) }
    }
    CouiPage(title = title, subtitle = if (showVehicleSubtitle) state.vehicle?.name.orEmpty() else "", onBack = onBack,
        modifier = modifier, wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        refreshing = refreshing, onRefresh = refresh, overlays = overlays, listState = listState,
        actions = { IconButton(onClick = feedback.refresh) {
            Icon(COUIIcons.Refresh, stringResource(Res.string.ride_parity_refresh))
        } }, content = {
            if (feedback.loading && !feedback.hasSnapshot) {
                item("history_loading") { LoadingPlaceholder(height = 240.dp) }
                return@CouiPage
            }
            if (feedback.error && !feedback.hasSnapshot) item("history_read_error") { AndroidRideNotice(stringResource(Res.string.history_shared_read_error)) }
            content()
        })
}

@Composable
internal fun AndroidRideCard(animateHeight: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), animateHeight = animateHeight) {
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
                            val display = if (unit.isBlank()) value else "$value $unit"
                            when {
                                value == "—" -> MissingValueTooltip(stringResource(Res.string.ride_parity_data_unavailable), textStyle = COUITheme.textStyles.headlineS)
                                ':' in value -> Text(display, style = COUITheme.textStyles.headlineS)
                                else -> RollingMetric(display, style = COUITheme.textStyles.headlineS, color = LocalContentColor.current,
                                    rollOnesDigit = unit != "W" && unit != "A")
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun AndroidRideFold(title: String, expandedState: MutableState<Boolean>? = null, content: @Composable () -> Unit) {
    val state = expandedState ?: remember { mutableStateOf(false) }
    val open by state
    AndroidRideCard(animateHeight = false) {
        CardListGroup { item { BasicComponent(title = title,
            summary = stringResource(if (open) Res.string.ride_parity_collapse else Res.string.ride_parity_expand),
            onClick = { state.value = !state.value }) } }
        ExpandableGroupContent(expanded = open) { if (open) content() }
    }
}

/** Real timestamp axis with a bounded readout on the same straight segments. */
@Composable
internal fun AndroidRideChart(title: String, points: List<AndroidRidePoint>, unit: String, modifier: Modifier = Modifier) {
    val rows = remember(points) { androidRideChartRows(points, -Double.MAX_VALUE) }
    val valid = rows.filter { it.value?.isFinite() == true }
    val color = COUITheme.colorScheme.primary
    val baseline = COUITheme.colorScheme.divider
    val empty = stringResource(Res.string.ride_parity_no_samples)
    var selected by remember(rows) { mutableStateOf<Long?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    var height by remember { mutableFloatStateOf(1f) }
    val hitTolerancePx = with(LocalDensity.current) { 20.dp.toPx() }
    val verticalPaddingPx = with(LocalDensity.current) { 8.dp.toPx() }
    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = COUITheme.textStyles.headlineXS)
        if (valid.isEmpty()) Text(empty, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        else {
            val min = valid.minOf { it.value!! }; val max = valid.maxOf { it.value!! }
            val start = rows.first().timeMs
            val end = rows.last().timeMs
            val drawingSegments = remember(rows, width) { androidRideChartSegments(rows, 900_000L).map { androidRideChartDecimateSegment(it, width.toInt()) } }
            val range = (max - min).takeIf { it > 0 } ?: 1.0
            val description = title + ": " + valid.size + " · " + androidRideTime(valid.first().timeMs) + "–" + androidRideTime(valid.last().timeMs)
            val track = AndroidRideChartSelectionTrack(rows, min, max, rangeFloor = 0.0, maxGapMs = 900_000L, linear = true)
            fun select(position: Offset) {
                selected = androidRideChartSelectionTimeAt(
                    position.x.toDouble() / width, position.y.toDouble() / height, start, end, listOf(track),
                    hitToleranceFraction = (hitTolerancePx / height).toDouble(),
                    verticalPaddingFraction = (verticalPaddingPx / height).toDouble(),
                    wholePlot = true,
                )
            }
            val readout = selected?.let { time ->
                androidRideChartLinearProbeAt(rows, time, 900_000L)?.let { probe ->
                    (if (probe.interpolated) "~" else "") + androidRideNumber(probe.value) + " " + unit
                } ?: "—"
            } ?: (androidRideNumber(min) + "–" + androidRideNumber(max) + " " + unit)
            Text(readout, style = COUITheme.textStyles.bodyS, color = if (selected == null) COUITheme.colorScheme.labelSecondary else color,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Canvas(Modifier.fillMaxWidth().height(150.dp).onSizeChanged {
                width = it.width.toFloat().coerceAtLeast(1f); height = it.height.toFloat().coerceAtLeast(1f)
            }.semantics { contentDescription = description }
                .pointerInput(rows) { detectTapGestures { select(it) } }
                .pointerInput(rows) { detectDragGesturesAfterLongPress(onDragStart = ::select) { change, _ -> select(change.position); change.consume() } }) {
                val span = (end - start).coerceAtLeast(1L).toDouble()
                val range = (max - min).takeIf { it > 0 } ?: 1.0
                fun location(time: Long, value: Double): Offset = Offset(
                    ((time - start) / span * size.width).toFloat(),
                    (size.height - 8.dp.toPx() - (value - min) / range * (size.height - 16.dp.toPx())).toFloat())
                drawLine(baseline, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                drawingSegments.forEach { segment ->
                    segment.zipWithNext().forEach { (a, b) ->
                        drawLine(color, location(a.timeMs, a.value!!), location(b.timeMs, b.value!!), 2.dp.toPx(), StrokeCap.Round)
                    }
                    segment.forEach { drawCircle(color, 2.dp.toPx(), location(it.timeMs, it.value!!)) }
                }
                selected?.let { time ->
                    val x = ((time - start) / span * size.width).toFloat()
                    drawLine(baseline, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                    androidRideChartLinearProbeAt(rows, time, 900_000L)?.let { probe ->
                        drawCircle(color, 4.dp.toPx(), location(time, probe.value))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(androidRideTime(valid.first().timeMs), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                selected?.let { Text(androidRideTime(it), style = COUITheme.textStyles.bodyXS, color = color) }
                Text(androidRideTime(valid.last().timeMs), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            }
        }
    }
}

@Composable
internal fun AndroidRideSection(title: String) { PreferenceCategory(title = title) }
