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
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidRideTripPage(date: String, rawKey: String, source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val load = rememberAndroidRideLoad(source, androidRideDayRequests(date))
    val state = load.state
    val tripKey = androidRideDecode(rawKey)
    val record = androidRideDate(date)?.let { androidRideTrips(state, it).firstOrNull { row -> androidRideTripKey(row) == tripKey } }
    val miles = record?.number("rideMileage")?.takeIf { it >= 0 }
    val minutes = record?.number("ridingTimeUnitMinute")?.takeIf { it >= 0 }
    val average = if (minutes != null && minutes > 0 && miles != null) miles / (minutes / 60) else null
    // Telemetry parsing does not inspect longitude, latitude, or addresses.
    val speed = remember(record) { androidRideUiSpeed(record) }
    val from = speed.firstOrNull()?.timeMs; val to = speed.lastOrNull()?.timeMs
    val span = rememberAndroidRideLoad(state, range = if (from != null && to != null) "30d" else null, fromMs = from, toMs = to)
    val soc = remember(span.state.history, record, state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin) {
        val from = speed.firstOrNull()?.timeMs; val to = speed.lastOrNull()?.timeMs
        if (from == null || to == null) emptyList() else androidRideHistory(span.state).filter { it.timeMs in from..to }
            .map { AndroidRidePoint(it.timeMs, it.soc?.takeIf { v -> v.isFinite() && v in 0.0..100.0 }) }
    }
    val feedback = rememberAndroidRideFeedback(load.copy(loading = load.loading || span.loading, error = load.error || span.error,
        refresh = { load.refresh(); span.refresh() }))
    val historyHost = LocalHistoryHostPort.current
    var trackExpanded by remember { mutableStateOf(false) }
    val title = if (record == null) stringResource(Res.string.ride_parity_trip) else
        androidRideClock(record.text("startTime")) + " – " + androidRideClock(record.text("endTime"))
    AndroidRideScaffold(title, state, onBack, modifier, feedback) {
        item("ride_stats") {
            AndroidRideMetrics(listOf(
                Triple(stringResource(Res.string.ride_parity_mileage), androidRideNumber(miles), "km"),
                Triple(stringResource(Res.string.ride_parity_duration), androidRideMinutes(minutes), ""),
                Triple(stringResource(Res.string.ride_parity_max_speed), androidRideNumber(record?.number("maxSpeed")), "km/h"),
                Triple(stringResource(Res.string.ride_parity_average_speed), androidRideNumber(average), "km/h")))
        }
        if (record == null) item("ride_missing") { AndroidRideNotice(stringResource(Res.string.ride_parity_no_trip)) }
        item("ride_speed") {
            AndroidRideCard {
                AndroidRideDualChart(stringResource(Res.string.ride_parity_speed_soc), speed, soc,
                    stringResource(Res.string.ride_parity_speed), "km/h", stringResource(Res.string.ride_parity_soc), "%")
                CardListGroup { item { BasicComponent(title = stringResource(Res.string.ride_parity_trip_energy),
                    summary = androidRideNumber(androidRideEnergy(soc)) + if (androidRideEnergy(soc) == null) "" else " %") } }
            }
        }
        item("ride_track") {
            AndroidRideCard {
                CardListGroup { item { BasicComponent(title = stringResource(Res.string.ride_parity_track),
                    summary = stringResource(if (trackExpanded) Res.string.ride_parity_collapse else Res.string.ride_parity_expand_track),
                    onClick = { trackExpanded = !trackExpanded }) } }
                ExpandableGroupContent(expanded = trackExpanded) {
                    // Coordinate/address subtree disappears immediately when collapsed; no global setting is changed.
                    if (trackExpanded && state.mapVisible) {
                        val points = remember(record) { androidRideTrack(record?.text("trajectory").orEmpty()) }
                        val identity = state.historyIdentity()
                        if (historyHost != null && identity != null && points.isNotEmpty()) {
                            historyHost.MapSurface(HistoryMapRequest(identity, visible = true,
                                track = points.map { HistoryMapPoint(it.latitude, it.longitude, it.gapBefore) }),
                                Modifier.fillMaxWidth().height(220.dp))
                        } else AndroidRideTrackPreview(points)
                        CardListGroup {
                            item { BasicComponent(title = stringResource(Res.string.ride_parity_start), summary = record?.text("startAddr").orEmpty().ifBlank { "—" }) }
                            item { BasicComponent(title = stringResource(Res.string.ride_parity_end), summary = record?.text("endAddr").orEmpty().ifBlank { "—" }) }
                            item { BasicComponent(title = stringResource(Res.string.ride_parity_replay),
                                summary = stringResource(Res.string.ride_parity_replay_unavailable), onClick = feedback.unavailable) }
                        }
                    } else if (trackExpanded) {
                        BasicComponent(summary = stringResource(Res.string.ride_parity_location_hidden_hint))
                    }
                }
            }
        }
        item("ride_more") { AndroidRideFold(stringResource(Res.string.ride_parity_more_stats)) { AndroidRideDrivingStats(listOfNotNull(record)) } }
    }
}

/** Android uses telemetry fields independently from coordinate validity. */
internal fun androidRideUiSpeed(row: JsonObject?): List<AndroidRidePoint> =
    row?.text("trajectory").orEmpty().splitToSequence('&').take(20_000).mapNotNull { raw ->
        val fields = raw.split(',')
        androidRideMillis(fields.getOrNull(3))?.let { time ->
            AndroidRidePoint(time, fields.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 })
        }
    }.distinctBy { it.timeMs }.sortedBy { it.timeMs }.toList()

@Composable
private fun AndroidRideTrackPreview(points: List<AndroidRideTrackPoint>) {
    val primary = COUITheme.colorScheme.primary
    val secondary = COUITheme.colorScheme.labelSecondary
    val outline = COUITheme.colorScheme.divider
    val title = stringResource(Res.string.ride_parity_track)
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.ride_parity_track_offline), style = COUITheme.textStyles.bodyS, color = secondary)
        if (points.isEmpty()) Text(stringResource(Res.string.ride_parity_no_track), style = COUITheme.textStyles.bodyS, color = secondary)
        else Canvas(Modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = title }) {
            val minX = points.minOf { it.longitude }; val maxX = points.maxOf { it.longitude }
            val minY = points.minOf { it.latitude }; val maxY = points.maxOf { it.latitude }
            val rangeX = (maxX - minX).coerceAtLeast(0.00001)
            val rangeY = (maxY - minY).coerceAtLeast(0.00001)
            val inset = 16.dp.toPx()
            val scale = minOf((size.width - inset * 2) / rangeX, (size.height - inset * 2) / rangeY)
            val left = (size.width - rangeX * scale) / 2
            val top = (size.height - rangeY * scale) / 2
            fun position(point: AndroidRideTrackPoint): Offset = Offset(
                (left + (point.longitude - minX) * scale).toFloat(),
                (size.height - top - (point.latitude - minY) * scale).toFloat())
            drawLine(outline, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            points.zipWithNext().forEach { (a, b) -> if (!b.gapBefore) drawLine(primary, position(a), position(b), 3.dp.toPx(), StrokeCap.Round) }
            drawCircle(primary, 5.dp.toPx(), position(points.first()))
            drawCircle(secondary, 5.dp.toPx(), position(points.last()))
        }
    }
}
