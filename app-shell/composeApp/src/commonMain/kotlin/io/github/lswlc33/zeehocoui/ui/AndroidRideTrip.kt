package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun AndroidRideTripPage(date: String, rawKey: String, source: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val load = rememberAndroidRideLoad(source, androidRideDayRequests(date))
    val state = load.state; val key = androidRideDecode(rawKey)
    val record = androidRideDate(date)?.let { androidRideTrips(state, it).firstOrNull { row -> androidRideTripKey(row) == key } }
    val miles = record?.number("rideMileage")?.takeIf { it >= 0 }
    val minutes = record?.number("ridingTimeUnitMinute")?.takeIf { it >= 0 }
    val averageSpeed = androidRideAverageSpeed(miles, minutes)
    val speed = remember(record) { androidRideUiSpeed(record) }
    val bounds = remember(record) { androidRideTripBounds(record) }
    val span = rememberAndroidRideLoad(state, range = if (bounds != null) "30d" else null, fromMs = bounds?.first?.minus(600_000L), toMs = bounds?.last?.plus(600_000L))
    val soc = remember(span.state.history, record, span.socBreaks) {
        val all = androidRideHistory(span.state).map { AndroidRidePoint(it.timeMs, it.soc?.takeIf { n -> n.isFinite() && n in 0.0..100.0 }, gapBefore = it.timeMs in span.socBreaks) }
        if (bounds == null) emptyList() else androidRideChartEdgeSamples(all, bounds)
    }
    val used = androidRideUsed(soc, bounds)
    val feedback = rememberAndroidRideFeedback(load.copy(loading = load.loading || span.loading, error = load.error || span.error, refresh = { load.refresh(); span.refresh() }))
    var trackExpanded by remember { mutableStateOf(false) }
    val moreExpanded = remember { mutableStateOf(false) }
    val posterExpanded = remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val selection = remember(state.historyIdentity(), date, key) { mutableStateOf<Long?>(null) }
    val title = if (record == null) stringResource(Res.string.ride_parity_trip) else {
        val start = record.text("startTime"); val end = record.text("endTime")
        if (androidRideDate(start) == androidRideDate(end)) androidRideClock(start) + " – " + androidRideClock(end) else start + " – " + end
    }
    // The track map is opened as a real route so NavDisplay owns its transition.
    AndroidRideScaffold(title, state, onBack, modifier, feedback, showVehicleSubtitle = false, listState = listState) {
        item("ride_stats") { AndroidRideMetrics(listOf(
            Triple(stringResource(Res.string.ride_parity_mileage), androidRideNumber(miles), "km"),
            Triple(stringResource(Res.string.ride_parity_duration), androidRideMinutes(minutes), ""),
            Triple(stringResource(Res.string.ride_parity_max_speed), androidRideNumber(record?.number("maxSpeed")), "km/h"),
            Triple(stringResource(Res.string.ride_parity_average_speed), androidRideNumber(averageSpeed), "km/h"))) }
        if (record == null) item("ride_missing") {
            AndroidRideNotice(stringResource(Res.string.ride_parity_no_trip))
        }
        if (record != null) {
            item("ride_speed") { AndroidRideCard {
                AndroidRideDualChart(
                    stringResource(Res.string.ride_parity_speed_soc), speed, soc,
                    stringResource(Res.string.ride_parity_speed), "km/h", stringResource(Res.string.ride_parity_soc), "%",
                    bounds = bounds, cursor = selection,
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(Res.string.feedback_ride_records_carbon), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        RollingMetric(record.number("greenContribution")?.takeIf { it >= 0.0 }?.let { androidRideNumber(it) + " kg" } ?: "—",
                            style = COUITheme.textStyles.headlineS, color = LocalContentColor.current)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(Res.string.ride_parity_trip_energy), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        RollingMetric(if (used == null) "—" else androidRideNumber(used, 0) + "%",
                            style = COUITheme.textStyles.headlineS, color = LocalContentColor.current)
                    }
                }
            } }
            item("ride_track") { AndroidRideCard(animateHeight = false) {
                CardListGroup { item { BasicComponent(title = stringResource(Res.string.ride_parity_track),
                    summary = stringResource(if (trackExpanded) Res.string.ride_parity_collapse else Res.string.ride_parity_expand_track),
                    onClick = { trackExpanded = !trackExpanded }) } }
                ExpandableGroupContent(expanded = trackExpanded) {
                    if (trackExpanded) {
                        AndroidRideTripPreview(record.text("trajectory"), state, selection.value,
                            record.text("startAddr"), record.text("endAddr"),
                            onOpenReplay = { onOpen("ride_replay/$date/$rawKey") })
                    }
                }
            } }
            item("ride_more") { AndroidRideFold(stringResource(Res.string.ride_parity_more_stats), expandedState = moreExpanded) {
                AndroidRideDrivingStatsOneRow(listOf(record))
                RideDrivingAnalysis(record, speed, if (span.hasSnapshot) soc else emptyList(), bounds)
            } }
            if (load.hasSnapshot) item("ride_poster") {
                key(state.historyIdentity(), date, rawKey) {
                    RidePosterCard(stringResource(Res.string.ride_poster_title), expandedState = posterExpanded) {
                        remember(record, bounds, speed) {
                            RidePosterStats(date, miles, minutes, record.number("maxSpeed"),
                                RidePosterSeries.Trip(
                                    ridePosterInterval(record.text("startTime"), record.text("endTime"), bounds),
                                    androidRideChartWindowRows(speed, bounds),
                                ), record.number("greenContribution")?.takeIf { it >= 0 })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AndroidRideReplayPage(date: String, rawKey: String, source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val load = rememberAndroidRideLoad(source, androidRideDayRequests(date))
    val state = load.state
    val key = androidRideDecode(rawKey)
    val record = androidRideDate(date)?.let { androidRideTrips(state, it).firstOrNull { row -> androidRideTripKey(row) == key } }
    val selection = remember(state.historyIdentity(), date, key) { mutableStateOf<Long?>(null) }
    val feedback = rememberAndroidRideFeedback(load)
    if (record == null) {
        AndroidRideScaffold(stringResource(Res.string.android_ride_track_title), state, onBack, modifier, feedback, showVehicleSubtitle = false) {
            item("ride_replay_missing") { AndroidRideNotice(stringResource(Res.string.ride_parity_no_trip)) }
        }
    } else {
        AndroidRideTrackPage(record.text("trajectory"), state, selection, onBack, modifier)
    }
}

@Composable
private fun RideTripEndpointRow(label: String, address: String, point: HistoryMapPoint?, identity: AppFeatureIdentity?, host: HistoryHostPort?, navigateDescription: String) {
    BasicComponent(
        title = label,
        summary = address,
        endActions = {
            IconButton(onClick = {
                if (point != null && identity != null && host != null) host.navigate(identity, point.latitude, point.longitude, address)
            }, enabled = point != null && identity != null && host != null) {
                Icon(COUIIcons.Send, navigateDescription, tint = COUITheme.colorScheme.primary)
            }
        },
    )
}

/** Read only a human place label from the native address JSON contract. */
internal fun androidRideTripPlaceLabel(raw: String?): String {
    val address = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { text ->
        runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
    } ?: return "—"

    fun textField(name: String): String? {
        val value = address[name] as? JsonPrimitive ?: return null
        val text = value.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
        return text.takeIf { it.isNotEmpty() && !it.startsWith("{") && !it.startsWith("[") }
    }

    return textField("name") ?: textField("address") ?: "—"
}

/** Parsing scalar speed/time never inspects coordinates or requests location content. */
internal fun androidRideUiSpeed(row: JsonObject?): List<AndroidRidePoint> {
    var gap = false
    var previousTime: Long? = null
    return buildList {
        row?.text("trajectory").orEmpty().splitToSequence('&').take(100_000).forEach { raw ->
            val fields = raw.split(',', limit = 6); val time = androidRideRecordedMillis(fields.getOrNull(3))
            val previous = previousTime
            if (time == null || (previous != null && time <= previous)) { gap = true; return@forEach }
            previousTime = time
            val speed = fields.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..250.0 }
            add(AndroidRidePoint(time, speed, gapBefore = gap ||
                (previous != null && time - previous > RideTrackPolicy.MAX_INTERPOLATION_MS)))
            gap = false
        }
    }.let { androidRideChartRows(it, 0.0, 250.0) }
}

@Composable
private fun AndroidRideTripPreview(
    trajectory: String, state: AppState, selectedMs: Long?,
    startAddress: String, endAddress: String, onOpenReplay: () -> Unit,
) {
    val identity = state.historyIdentity(); val host = LocalHistoryHostPort.current
    val repository = LocalAndroidRideRepository.current
    if (identity == null || repository?.featureIdentityCurrent(identity) == false) return
    var parsed by remember(trajectory, identity) { mutableStateOf<RideTrack?>(null) }
    LaunchedEffect(trajectory, identity) {
        val track = withContext(Dispatchers.Default) { val context = currentCoroutineContext(); RideTrackPolicy.parse(trajectory) { context.ensureActive() } }
        if (repository?.featureIdentityCurrent(identity) != false) parsed = track
    }
    val track = parsed
    val points = remember(track, host) { if (host == null) emptyList() else track.ridePreviewPoints() }
    Column {
        Box(Modifier.fillMaxWidth().height(220.dp).clickable(onClick = onOpenReplay)) {
            if (track == null) {
                CircularProgressIndicator()
                return@Box
            }
            val playhead = RideTrackPolicy.selectedFrame(track, selectedMs)?.mapPlayhead()
            if (host == null) {
                AndroidRideTrackOffline(track, playhead, modifier = Modifier.fillMaxSize())
                return@Box
            }
            host.MapSurface(HistoryMapRequest(identity, visible = true, rideVisible = true,
                track = points, interactive = false, playhead = playhead), Modifier.fillMaxSize())
        }
        RideTripEndpointRow(stringResource(Res.string.ride_route_start), androidRideTripPlaceLabel(startAddress),
            points.firstOrNull(), identity, host, stringResource(Res.string.ride_route_navigate_start))
        RideTripEndpointRow(stringResource(Res.string.ride_route_end), androidRideTripPlaceLabel(endAddress),
            points.lastOrNull(), identity, host, stringResource(Res.string.ride_route_navigate_end))
    }
}

/** Preview and navigation share the accepted samples, including gaps but never rejected GPS jumps. */
internal fun RideTrack?.ridePreviewPoints(): List<HistoryMapPoint> =
    this?.samples.orEmpty().map { HistoryMapPoint(it.latitude, it.longitude, it.gapBefore, it.speedKmh) }
