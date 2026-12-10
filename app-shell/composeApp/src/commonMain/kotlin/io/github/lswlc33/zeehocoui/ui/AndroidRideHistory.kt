package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronBackward
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlin.math.ceil

@Composable
internal fun AndroidRideHistoryPage(source: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val today = androidRideToday(source)
    var month by remember { mutableStateOf(today.take(7)) }
    var view by remember { mutableIntStateOf(0) }
    var includeZeroDays by remember(month, view) { mutableStateOf(false) }
    val requests = if (view == 0) androidRideMonthRequests(listOf(month))
        else androidRideMonthRequests(androidRideYearMonths(today)).filter { it.endpoint == "ride_month" }
    val load = rememberAndroidRideLoad(source, requests)
    val state = load.state
    val days = androidRideDays(state)
    val ready = state.account != null && state.vehicle != null
    val known = ready && if (view == 0) androidRideMonthKnown(state, month, days) else androidRideYearComplete(state, today, days)
    val shown = days.filter { if (view == 0) it.date.startsWith(month) else it.date in androidRideShiftDay(today, -364)..today }
    val mileage = if (view == 0) androidRideMonthMetric(state, month, "rideMileage", days) else if (known) androidRideSum(shown.map { it.mileage }) else null
    val minutes = androidRideMonthMetric(state, month, "ridingTimeUnitMinute", days)
    AndroidRideScaffold(stringResource(Res.string.ride_parity_history), state, onBack, modifier, rememberAndroidRideFeedback(load), showVehicleSubtitle = false) {
        item("ride_toolbar") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TabRowWithContour(tabs = listOf(stringResource(Res.string.ride_parity_month), stringResource(Res.string.ride_parity_year)),
                    selectedTabIndex = view, onTabSelected = { view = it })
                if (view == 0) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { month = androidRideShiftMonth(month, -1) }) {
                        Icon(COUIIcons.ChevronBackward, stringResource(Res.string.ride_parity_previous_month))
                    }
                    Text(stringResource(Res.string.android_ride_month_label, month.take(4).toInt(), month.takeLast(2).toInt()), Modifier.weight(1f), style = COUITheme.textStyles.headlineS, textAlign = TextAlign.Center)
                    IconButton(onClick = { if (month < today.take(7)) month = androidRideShiftMonth(month, 1) }, enabled = month < today.take(7)) {
                        Icon(COUIIcons.ChevronForward, stringResource(Res.string.ride_parity_next_month))
                    }
                }
            }
        }
        if (!ready) item("ride_need_vehicle") { AndroidRideNotice(stringResource(Res.string.ride_parity_need_vehicle)) }
        if (!known) item("ride_partial") { AndroidRideNotice(stringResource(Res.string.ride_parity_incomplete_period), stringResource(Res.string.ride_parity_incomplete_hint)) }
        if (view == 0) {
            item("ride_month_summary") {
                AndroidRideCard {
                    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(Res.string.android_ride_month_total), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(androidRideNumber(mileage), style = COUITheme.textStyles.displayM)
                                Text("km", style = COUITheme.textStyles.bodyS, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
                            }
                            RideSummaryLine(stringResource(Res.string.ride_parity_riding_days), if (known) shown.count { (it.mileage ?: 0.0) > 0 }.toString() else "—")
                            RideSummaryLine(stringResource(Res.string.ride_parity_duration), androidRideMinutes(minutes))
                            RideSummaryLine(stringResource(Res.string.ride_parity_max_speed), androidRideNumber(androidRideMonthMetric(state, month, "maxSpeed", days)) + " km/h")
                        }
                        AndroidRideMonthDots(month, shown, today, Modifier.weight(1f))
                    }
                }
            }
            item("ride_daily_records") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.ride_parity_daily_records), style = COUITheme.textStyles.headlineS, modifier = Modifier.weight(1f))
                    Chip(selected = includeZeroDays, onClick = { includeZeroDays = !includeZeroDays },
                        label = stringResource(if (includeZeroDays) Res.string.android_ride_filter_active_count else Res.string.android_ride_filter_all_count,
                            if (includeZeroDays) shown.count { (it.mileage ?: 0.0) > 0.0 } else shown.size))
                }
                val visible = androidRideVisibleDays(shown, includeZeroDays)
                AndroidRideCard { CardListGroup {
                    if (visible.isEmpty()) item { BasicComponent(summary = stringResource(if (known) Res.string.ride_parity_no_rides else Res.string.ride_parity_data_unavailable)) }
                    visible.forEach { day -> item {
                        BasicComponent(title = day.date.substring(5).replace('-', '.') + " " + androidRideWeekdayLabel(day.date),
                            summary = stringResource(Res.string.android_ride_day_meta, androidRideMinutes(day.minutes), androidRideNumber(day.maxSpeed)),
                            onClick = { onOpen("ride_day/" + day.date) }, endActions = {
                                Text(androidRideNumber(day.mileage), style = COUITheme.textStyles.headlineS)
                                Text(" km", style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                                Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp))
                            })
                    } }
                } }
            }
        } else {
            item("ride_year_hero") {
                val active = shown.count { (it.mileage ?: 0.0) > 0.0 }
                AndroidRideCard { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(stringResource(Res.string.android_ride_year_total), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Text(androidRideNumber(mileage) + " km", style = COUITheme.textStyles.displayM)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        AndroidRideMetricValue(stringResource(Res.string.ride_parity_riding_days), if (known) active.toString() else "—", stringResource(Res.string.android_ride_days), Modifier.weight(1f), true)
                        AndroidRideMetricValue(stringResource(Res.string.android_ride_year_average), androidRideNumber(mileage?.takeIf { active > 0 }?.div(active)), "km", Modifier.weight(1f), true)
                    }
                    Text(androidRideShiftDay(today, -364) + " – " + today, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                } }
            }
            item("ride_year_heat") { AndroidRideYearHeatmap(shown, today) }
            item("ride_year_bars") {
                AndroidRideSection(stringResource(Res.string.ride_parity_monthly_trend))
                AndroidRideCard {
                    AndroidRideDistribution(androidRideYearMonths(today).map { m -> m to if (androidRideMonthKnown(state, m, days)) androidRideSum(shown.filter { it.date.startsWith(m) }.map { it.mileage }) else null }, "km", onPick = { month = it; view = 0 })
                }
            }
        }
    }
}

@Composable
private fun RideSummaryLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.weight(1f))
        Text(value, style = COUITheme.textStyles.bodyXS)
    }
}

@Composable
internal fun AndroidRideMetricValue(label: String, value: String, unit: String, modifier: Modifier = Modifier, accent: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = COUITheme.textStyles.headlineS, color = if (accent) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary)
            if (unit.isNotBlank()) Text(" " + unit, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(bottom = 2.dp))
        }
    }
}

@Composable
internal fun androidRideWeekdayLabel(date: String): String = stringResource(listOf(Res.string.android_ride_weekday_sun, Res.string.android_ride_weekday_mon,
    Res.string.android_ride_weekday_tue, Res.string.android_ride_weekday_wed, Res.string.android_ride_weekday_thu, Res.string.android_ride_weekday_fri,
    Res.string.android_ride_weekday_sat)[androidRideWeekday(date)])

@Composable
private fun AndroidRideMonthDots(month: String, days: List<AndroidRideDay>, today: String, modifier: Modifier = Modifier) {
    val count = androidRideMonthLength(month.take(4).toInt(), month.takeLast(2).toInt())
    val lead = androidRideWeekday(month + "-01"); val byDate = days.associateBy { it.date }
    val dayNums = buildList { repeat(lead) { add(0) }; addAll(1..count); while (size % 7 != 0) add(0) }
    val primary = COUITheme.colorScheme.primary
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.android_ride_heat_less), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            listOf(0.32f, 0.52f, 0.74f, 1f).forEach { alpha -> Box(Modifier.size(9.dp).clip(androidx.compose.foundation.shape.CircleShape).background(primary.copy(alpha = alpha))) }
            Text(stringResource(Res.string.android_ride_heat_more), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
        }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            dayNums.chunked(7).forEach { week -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                week.forEach { day -> if (day == 0) Box(Modifier.weight(1f).aspectRatio(1f)) else {
                    val date = month + "-" + day.toString().padStart(2, '0')
                    val km = byDate[date]?.mileage
                    val state = androidRideHeatState(date, today, km)
                    val color = androidRideHeatColor(state)
                    val label = androidRideHeatLabel(state)
                    val description = stringResource(Res.string.ride_chart_day_readout, date,
                        if (state == AndroidRideHeatState.Missing || state == AndroidRideHeatState.Future) label
                        else stringResource(Res.string.ride_chart_day_distance, androidRideNumber(km), label))
                    val outline = COUITheme.colorScheme.labelTertiary
                    Canvas(Modifier.weight(1f).aspectRatio(1f).semantics { contentDescription = description }) {
                        drawRideHeatCell(state, color, outline, Offset.Zero, size.minDimension, cornerFraction = 0.5f)
                    }
                } }
            } }
        }
    }
}

/** Presentation only: a missing observation is never the measured-zero colour. */
internal enum class AndroidRideHeatState { Zero, UpTo25, UpTo50, UpTo100, Over100, Missing, Future }

internal fun androidRideHeatState(date: String, today: String, km: Double?): AndroidRideHeatState = when {
    date > today -> AndroidRideHeatState.Future
    km == null || !km.isFinite() || km < 0.0 -> AndroidRideHeatState.Missing
    km == 0.0 -> AndroidRideHeatState.Zero
    else -> when (androidRideHeatLevel(km)) {
        1 -> AndroidRideHeatState.UpTo25
        2 -> AndroidRideHeatState.UpTo50
        3 -> AndroidRideHeatState.UpTo100
        else -> AndroidRideHeatState.Over100
    }
}

@Composable
private fun androidRideHeatColor(state: AndroidRideHeatState): androidx.compose.ui.graphics.Color = when (state) {
    AndroidRideHeatState.Zero -> COUITheme.colorScheme.labelPrimary.copy(alpha = 0.10f)
    AndroidRideHeatState.UpTo25 -> COUITheme.colorScheme.primary.copy(alpha = 0.32f)
    AndroidRideHeatState.UpTo50 -> COUITheme.colorScheme.primary.copy(alpha = 0.52f)
    AndroidRideHeatState.UpTo100 -> COUITheme.colorScheme.primary.copy(alpha = 0.74f)
    AndroidRideHeatState.Over100 -> COUITheme.colorScheme.primary
    AndroidRideHeatState.Missing -> androidx.compose.ui.graphics.Color.Transparent
    AndroidRideHeatState.Future -> COUITheme.colorScheme.labelPrimary.copy(alpha = 0.035f)
}

@Composable
private fun androidRideHeatLabel(state: AndroidRideHeatState): String = stringResource(when (state) {
    AndroidRideHeatState.Zero -> Res.string.ride_chart_heat_zero
    AndroidRideHeatState.UpTo25 -> Res.string.ride_chart_heat_up_to_25
    AndroidRideHeatState.UpTo50 -> Res.string.ride_chart_heat_up_to_50
    AndroidRideHeatState.UpTo100 -> Res.string.ride_chart_heat_up_to_100
    AndroidRideHeatState.Over100 -> Res.string.ride_chart_heat_over_100
    AndroidRideHeatState.Missing -> Res.string.ride_chart_heat_missing
    AndroidRideHeatState.Future -> Res.string.ride_chart_heat_future
})

/** Use the same fill and outline for cells and their key, including dark themes. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRideHeatCell(
    state: AndroidRideHeatState,
    color: androidx.compose.ui.graphics.Color,
    outline: androidx.compose.ui.graphics.Color,
    point: Offset,
    side: Float,
    cornerFraction: Float = 0.32f,
) {
    val corner = CornerRadius(side * cornerFraction)
    drawRoundRect(color, point, Size(side, side), corner)
    if (state == AndroidRideHeatState.Missing) {
        val stroke = (side * 0.12f).coerceAtMost(1.dp.toPx())
        drawRoundRect(outline, point + Offset(stroke / 2, stroke / 2), Size(side - stroke, side - stroke),
            corner, style = Stroke(stroke))
    } else if (state == AndroidRideHeatState.Future) {
        drawLine(outline, point + Offset(side * 0.25f, side * 0.75f),
            point + Offset(side * 0.75f, side * 0.25f), (side * 0.10f).coerceAtMost(1.dp.toPx()))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AndroidRideHeatLegend() {
    val outline = COUITheme.colorScheme.labelTertiary
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.ride_chart_heat_key), style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AndroidRideHeatState.entries.forEach { state ->
                val color = androidRideHeatColor(state)
                val label = androidRideHeatLabel(state)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.semantics(mergeDescendants = true) { }) {
                    Canvas(Modifier.size(12.dp)) { drawRideHeatCell(state, color, outline, Offset.Zero, size.minDimension) }
                    Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
    }
}

@Composable
private fun AndroidRideYearHeatmap(days: List<AndroidRideDay>, today: String) {
    val first = androidRideShiftDay(today, -364)
    val dates = remember(today) { (0..364).map { androidRideShiftDay(first, it) } }
    val byDate = days.associateBy { it.date }
    val outline = COUITheme.colorScheme.labelTertiary
    val states = dates.map { androidRideHeatState(it, today, byDate[it]?.mileage) }
    val colors = states.map { androidRideHeatColor(it) }
    val readings = dates.mapIndexed { index, date ->
        val label = androidRideHeatLabel(states[index])
        stringResource(Res.string.ride_chart_day_readout, date,
            if (states[index] == AndroidRideHeatState.Missing || states[index] == AndroidRideHeatState.Future) label
            else stringResource(Res.string.ride_chart_day_distance, androidRideNumber(byDate[date]?.mileage), label))
    }
    AndroidRideCard { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.android_ride_year_heat), style = COUITheme.textStyles.bodyL)
        val columns = ceil(dates.size / 9.0).toInt()
        val monthLabels = dates.mapIndexedNotNull { index, date ->
            if (index > 0 && date.take(7) == dates[index - 1].take(7)) null else {
                val monthNumber = date.substring(5, 7).toInt()
                index / 9 to if (monthNumber == 1) stringResource(Res.string.android_ride_heat_year_short, date.take(4).toInt() % 100)
                    else stringResource(Res.string.android_ride_heat_month_short, monthNumber)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gridHeight = maxWidth / columns * 9
            Column {
                AndroidRideYearMonthAxis(monthLabels, columns)
                Canvas(Modifier.fillMaxWidth().height(gridHeight)
                    .semantics { contentDescription = readings.joinToString("; ") }) {
                    val pitch = size.width / columns
                    val gap = 2.dp.toPx().coerceAtMost(pitch * 0.22f)
                    val cell = (pitch - gap).coerceAtLeast(1f)
                    dates.indices.forEach { index ->
                        val point = Offset(index / 9 * pitch + gap / 2, index % 9 * pitch + gap / 2)
                        drawRideHeatCell(states[index], colors[index], outline, point, cell)
                    }
                }
            }
        }
        AndroidRideHeatLegend()
    } }
}

@Composable
private fun AndroidRideYearMonthAxis(labels: List<Pair<Int, String>>, columns: Int) {
    Layout(content = {
        labels.forEach { (_, label) -> Text(label, style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelTertiary, maxLines = 1, softWrap = false) }
    }, modifier = Modifier.fillMaxWidth().height(18.dp)) { children, constraints ->
        val pitch = constraints.maxWidth.toFloat() / columns
        val gap = 4.dp.roundToPx()
        val measured = children.map { it.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = constraints.maxHeight)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            var lastRight = -gap
            measured.forEachIndexed { index, label ->
                val left = (labels[index].first * pitch).toInt().coerceAtMost((constraints.maxWidth - label.width).coerceAtLeast(0))
                if (left >= lastRight + gap) {
                    label.placeRelative(left, (constraints.maxHeight - label.height - gap).coerceAtLeast(0))
                    lastRight = left + label.width
                }
            }
        }
    }
}

@Composable
internal fun AndroidRideDrivingStats(rows: List<kotlinx.serialization.json.JsonObject>) {
    val fields = listOf(Res.string.ride_parity_acceleration to "accelerationTimes", Res.string.ride_parity_brakes to "brakesTimes", Res.string.ride_parity_bends to "bendingTimes")
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        fields.chunked(2).forEach { pair -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            pair.forEach { (label, field) -> AndroidRideMetricValue(stringResource(label), androidRideNumber(if (rows.isEmpty()) null else androidRideSum(rows.map { it.number(field, field + "Day") }), 0), stringResource(Res.string.android_ride_times), Modifier.weight(1f)) }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        } }
    }
}

internal fun androidRideEncode(value: String): String = buildString {
    value.encodeToByteArray().forEach { byte ->
        val n = byte.toInt() and 255; val c = n.toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c)
        else { append('%'); append("0123456789ABCDEF"[n / 16]); append("0123456789ABCDEF"[n % 16]) }
    }
}
internal fun androidRideDecode(value: String): String {
    val bytes = ArrayList<Byte>(); var index = 0
    while (index < value.length) {
        val hex = if (value[index] == '%' && index + 2 < value.length) value.substring(index + 1, index + 3).toIntOrNull(16) else null
        if (hex != null) { bytes.add(hex.toByte()); index += 3 }
        else { bytes.addAll(value[index].toString().encodeToByteArray().toList()); index++ }
    }
    return bytes.toByteArray().decodeToString()
}
