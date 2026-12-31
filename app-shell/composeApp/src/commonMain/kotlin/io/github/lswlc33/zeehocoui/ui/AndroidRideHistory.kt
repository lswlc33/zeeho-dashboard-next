package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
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
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.lazy.rememberLazyListState

@Composable
internal fun AndroidRideHistoryPage(source: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val today = androidRideToday(source)
    var month by remember { mutableStateOf(today.take(7)) }
    var view by remember { mutableIntStateOf(0) }
    var includeZeroDays by remember(month, view) { mutableStateOf(false) }
    val requests = remember(view, month, today) {
        if (view == 0) androidRideMonthRequests(listOf(month, androidRideShiftMonth(month, -1)))
            .filter { it.endpoint == "ride_month" || it.key == "analyse/$month" }
        else androidRideMonthRequests(androidRideYearMonths(today)).filter { it.endpoint == "ride_month" }
    }
    val load = rememberAndroidRideLoad(source, requests)
    val state = load.state
    val days = remember(state.responses, today) { androidRideDays(state).filter { it.date <= today } }
    val ready = state.account != null && state.vehicle != null
    val fresh = ready && !load.loading && !load.error
    var hadResult by remember(state.historyIdentity(), view, month, today) { mutableStateOf(false) }
    if (!load.loading) SideEffect { hadResult = fresh }
    val showResult = fresh || (load.loading && hadResult)
    val known = ready && if (view == 0) androidRideMonthKnown(state, month, days) else androidRideYearComplete(state, today, days)
    val successfulMonths = remember(state.responses, requests, view) {
        if (view == 1) requests.filter { it.endpoint == "ride_month" && state.responses[it.key]?.ok == true }.map { it.key.removePrefix("ride_month/") } else emptyList()
    }
    val shown = remember(days, month, view, today) {
        val first = androidRideShiftDay(today, -364)
        days.filter { if (view == 0) it.date.startsWith(month) else it.date in first..today }
    }
    val records = remember(shown, today, view) { if (view == 1) rideYearRecords(shown, today) else null }
    val mileage = if (view == 0) androidRideMonthMetric(state, month, "rideMileage", days) else if (known) androidRideSum(shown.map { it.mileage }) else null
    val minutes = androidRideMonthMetric(state, month, "ridingTimeUnitMinute", days)
    val openDay: (String) -> Unit = { onOpen("ride_day/$it") }
    val listState = rememberLazyListState()
    val openMonth: (String) -> Unit = { month = it; view = 0; listState.requestScrollToItem(0) }
    CompositionLocalProvider(LocalResultAnimationsReady provides fresh) { AndroidRideScaffold(
        stringResource(Res.string.ride_parity_history), state, onBack, modifier, rememberAndroidRideFeedback(load),
        showVehicleSubtitle = false, listState = listState,
    ) {
        item("ride_toolbar") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SegmentButton(items = listOf(stringResource(Res.string.ride_parity_month), stringResource(Res.string.ride_parity_year)),
                    selectedIndex = view, onSelectedIndexChange = { view = it }, modifier = Modifier.fillMaxWidth())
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
        item("ride_partial") {
            DashboardCardVisibility(visible = ready && (!load.loading || hadResult) && !known, animateInitial = true) {
                AndroidRideNotice(stringResource(Res.string.ride_parity_incomplete_period), stringResource(Res.string.ride_parity_incomplete_hint))
            }
        }
        if (view == 0) {
            item("ride_month_summary") {
                key(state.historyIdentity(), month) {
                    DashboardCardVisibility(visible = showResult, animateInitial = true) {
                        AndroidRideCard {
                            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(stringResource(if (month == today.take(7)) Res.string.android_ride_month_total else Res.string.ride_insight_month_distance), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                                    Row(verticalAlignment = Alignment.Bottom) {
                                        RollingMetric(androidRideNumber(mileage), style = COUITheme.textStyles.displayM, color = LocalContentColor.current)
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
                }
            }
            item("ride_daily_records") {
                key(state.historyIdentity(), month) {
                    DashboardCardVisibility(visible = showResult, animateInitial = true) { active ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(Res.string.ride_parity_daily_records), style = COUITheme.textStyles.headlineS, modifier = Modifier.weight(1f))
                            Chip(selected = includeZeroDays, onClick = { if (active) includeZeroDays = !includeZeroDays },
                                label = stringResource(if (includeZeroDays) Res.string.android_ride_filter_active_count else Res.string.android_ride_filter_all_count,
                                    if (includeZeroDays) shown.count { (it.mileage ?: 0.0) > 0.0 } else shown.size))
                        }
                        val visible = androidRideVisibleDays(shown, includeZeroDays)
                        AndroidRideCard { CardListGroup {
                            if (visible.isEmpty()) item(key = "ride_daily_empty") { BasicComponent(summary = stringResource(if (known) Res.string.ride_parity_no_rides else Res.string.ride_parity_data_unavailable)) }
                            visible.forEach { day -> item(key = "ride_daily_${day.date}") {
                                BasicComponent(title = day.date.substring(5).replace('-', '.') + " " + androidRideWeekdayLabel(day.date),
                                    summary = stringResource(Res.string.android_ride_day_meta, androidRideMinutes(day.minutes), androidRideNumber(day.maxSpeed)),
                                    onClick = if (active) ({ onOpen("ride_day/" + day.date) }) else null, endActions = {
                                        Text(androidRideNumber(day.mileage), style = COUITheme.textStyles.headlineS)
                                        Text(" km", style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                                        Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp))
                                    })
                            } }
                        } }
                    }
                }
            }
            item("ride_comparison") {
                key(state.historyIdentity(), month) {
                    DashboardCardVisibility(visible = showResult, animateInitial = true) { active ->
                        AndroidRideSection(stringResource(Res.string.ride_insight_compare))
                        RideComparisonCard(days, month, today, enabled = active)
                    }
                }
            }
            item("ride_month_poster") {
                key(state.historyIdentity(), month) {
                    DashboardCardVisibility(visible = showResult, animateInitial = true) {
                        RidePosterCard(stringResource(Res.string.ride_poster_month)) {
                            remember(state, month, today, shown, mileage, minutes) {
                                RidePosterStats(month, mileage, minutes, androidRideMonthMetric(state, month, "maxSpeed", days),
                                    RidePosterSeries.Month(ridePosterMonthDistances(month, today, shown)))
                            }
                        }
                    }
                }
            }
        } else {
            item("ride_year_hero") {
                val active = shown.count { (it.mileage ?: 0.0) > 0.0 }
                AndroidRideCard { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(stringResource(if (records?.observed == 365) Res.string.android_ride_year_total else Res.string.ride_insight_partial), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    RollingMetric(androidRideNumber(mileage) + " km", style = COUITheme.textStyles.displayM, color = LocalContentColor.current)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        AndroidRideMetricValue(stringResource(Res.string.ride_parity_riding_days), if (known) active.toString() else "—", stringResource(Res.string.android_ride_days), Modifier.weight(1f), true)
                        AndroidRideMetricValue(stringResource(Res.string.android_ride_year_average), androidRideNumber(mileage?.takeIf { active > 0 }?.div(active)), "km", Modifier.weight(1f), true)
                    }
                    Text(androidRideShiftDay(today, -364) + " – " + today, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
                } }
            }
            item("ride_year_heat") {
                key(state.historyIdentity(), today) { AndroidRideYearHeatmap(shown, today, successfulMonths) }
            }
            item("ride_year_records") {
                key(state.historyIdentity(), today) {
                    DashboardCardVisibility(visible = showResult && records != null, animateInitial = true) { active ->
                        if (records != null) RideRecordsCard(records, { if (active) openDay(it) }, { if (active) openMonth(it) })
                    }
                }
            }
            item("ride_year_bars") {
                AndroidRideSection(stringResource(Res.string.ride_parity_monthly_trend))
                AndroidRideCard {
                    AndroidRideDistribution(androidRideYearMonths(today).map { m -> m to if (androidRideMonthKnown(state, m, days)) androidRideSum(shown.filter { it.date.startsWith(m) }.map { it.mileage }) else null }, "km")
                }
            }
        }
    } }
}

@Composable
private fun RideComparisonCard(days: List<AndroidRideDay>, month: String, today: String, enabled: Boolean) {
    val current = month == today.take(7)
    var week by remember(month) { mutableStateOf(false) }
    val comparison = remember(days, month, today, week) { rideComparison(days, month, today, week) }
    AndroidRideCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (current) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(label = stringResource(Res.string.ride_insight_month), selected = !week, onClick = { if (enabled) week = false })
                    Chip(label = stringResource(Res.string.ride_insight_week), selected = week, onClick = { if (enabled) week = true })
                }
            }
            if (!current) Text(stringResource(Res.string.ride_insight_compare_full), style = COUITheme.textStyles.headlineXS)
            if (comparison == null) {
                val firstDay = current && if (week) androidRideWeekday(today) == 1 else today.endsWith("-01")
                Text(stringResource(if (firstDay) Res.string.ride_insight_compare_wait else Res.string.ride_insight_compare_missing),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                return@Column
            }
            val now = comparison.current
            val prior = comparison.previous
            Text(stringResource(Res.string.ride_insight_compare_period, now.start.takeLast(5), now.end.takeLast(5),
                prior.start.takeLast(5), prior.end.takeLast(5)), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
            val delta = comparison.percent?.let { (if (it >= 0.05) "+" else "") + androidRideNumber(it) + "%" }
                ?: (if (now.km > 0.0) "+" else "") + androidRideNumber(now.km) + " km"
            RollingMetric(androidRideNumber(now.km) + " km", style = COUITheme.textStyles.headlineL, color = LocalContentColor.current)
            Text(stringResource(Res.string.ride_insight_compare_change, delta) + " · " +
                stringResource(Res.string.ride_insight_compare_previous, androidRideNumber(prior.km)),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primary)
            Text(stringResource(Res.string.ride_insight_compare_order), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelTertiary, modifier = Modifier.align(Alignment.End))
            RideSummaryLine(stringResource(Res.string.ride_parity_riding_days),
                stringResource(Res.string.ride_insight_compare_cells, now.active.toString(), prior.active.toString()))
            RideSummaryLine(stringResource(Res.string.ride_parity_duration),
                stringResource(Res.string.ride_insight_compare_cells, androidRideMinutes(now.minutes), androidRideMinutes(prior.minutes)))
            RideSummaryLine(stringResource(Res.string.ride_insight_compare_avg) + " (km)",
                stringResource(Res.string.ride_insight_compare_cells, androidRideNumber(now.activeMean), androidRideNumber(prior.activeMean)))
        }
    }
}

@Composable
private fun RideRecordsCard(records: RideYearRecords, onDay: (String) -> Unit, onMonth: (String) -> Unit) {
    AndroidRideCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.ride_insight_records), style = COUITheme.textStyles.headlineS)
            Text(stringResource(Res.string.ride_insight_recorded, records.observed), style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelSecondary)
            RideSummaryLine(stringResource(Res.string.ride_insight_streak),
                if (records.observed == 0) "—" else records.streak.toString() + " " + stringResource(Res.string.android_ride_days))
            RideSummaryLine(stringResource(Res.string.ride_insight_total_time), androidRideMinutes(records.minutes))
            RideSummaryLine(stringResource(Res.string.ride_insight_week_avg), androidRideNumber(records.weeklyKm) + " km")
        }
        CardListGroup {
            item {
                val peak = records.peak
                BasicComponent(title = stringResource(Res.string.ride_insight_best_day), summary = peak?.date,
                    onClick = peak?.let { { onDay(it.date) } }, endActions = {
                        Text(androidRideNumber(peak?.mileage) + " km", style = COUITheme.textStyles.headlineXS)
                        if (peak != null) Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp))
                    })
            }
            item {
                val peak = records.peakMonth
                BasicComponent(title = stringResource(Res.string.ride_insight_best_month), summary = peak?.first,
                    onClick = peak?.let { { onMonth(it.first) } }, endActions = {
                        Text(androidRideNumber(peak?.second) + " km", style = COUITheme.textStyles.headlineXS)
                        if (peak != null) Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp))
                    })
            }
        }
    }
}

@Composable
private fun RideSummaryLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.weight(1f))
        RollingMetric(value, style = COUITheme.textStyles.bodyXS, color = LocalContentColor.current)
    }
}

@Composable
internal fun AndroidRideMetricValue(label: String, value: String, unit: String, modifier: Modifier = Modifier, accent: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        Row(verticalAlignment = Alignment.Bottom) {
            RollingMetric(value, style = COUITheme.textStyles.headlineS,
                color = if (accent) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary)
            if (unit.isNotBlank()) Text(" " + unit, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(bottom = 2.dp))
        }
    }
}

@Composable
internal fun androidRideWeekdayLabel(date: String): String = stringResource(listOf(Res.string.android_ride_weekday_sun, Res.string.android_ride_weekday_mon,
    Res.string.android_ride_weekday_tue, Res.string.android_ride_weekday_wed, Res.string.android_ride_weekday_thu, Res.string.android_ride_weekday_fri,
    Res.string.android_ride_weekday_sat)[androidRideWeekday(date)])

@Composable
private fun AndroidRideMonthDots(month: String, days: List<AndroidRideDay>, today: String,
    modifier: Modifier) {
    val count = androidRideMonthLength(month.take(4).toInt(), month.takeLast(2).toInt())
    val lead = androidRideWeekday(month + "-01"); val byDate = days.associateBy { it.date }
    val dayNums = buildList { repeat(lead) { add(0) }; addAll(1..count); while (size % 7 != 0) add(0) }
    val primary = COUITheme.colorScheme.primary
    val revealProgress = key(month, days) { rememberRideReveal(1250, days.any { it.mileage != null }) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Res.string.android_ride_heat_less), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            listOf(0.32f, 0.52f, 0.74f, 1f).forEach { alpha -> Box(Modifier.size(9.dp).clip(androidx.compose.foundation.shape.CircleShape).background(primary.copy(alpha = alpha))) }
            Text(stringResource(Res.string.android_ride_heat_more), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
        }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            dayNums.chunked(7).forEachIndexed { weekIndex, week -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                week.forEachIndexed { dayIndex, day -> if (day == 0) Box(Modifier.weight(1f).aspectRatio(1f)) else {
                    val cellIndex = weekIndex * 7 + dayIndex
                    val date = month + "-" + day.toString().padStart(2, '0')
                    val km = byDate[date]?.mileage
                    val state = androidRideHeatState(date, today, km)
                    val color = androidRideHeatColor(state)
                    val label = androidRideHeatLabel(state)
                    val outline = COUITheme.colorScheme.labelTertiary
                    Canvas(Modifier.weight(1f).aspectRatio(1f)) {
                        val reveal = ((revealProgress.value * 1250f - cellIndex * 18f) / 420f).coerceIn(0f, 1f)
                        drawRideHeatCell(state, color.copy(alpha = color.alpha * reveal), outline.copy(alpha = outline.alpha * reveal), Offset.Zero, size.minDimension, cornerFraction = 0.5f)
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
    AndroidRideHeatState.Missing -> COUITheme.colorScheme.labelPrimary.copy(alpha = 0.10f)
    AndroidRideHeatState.Future -> COUITheme.colorScheme.labelPrimary.copy(alpha = 0.10f)
}

@Composable
private fun androidRideHeatPalette() = listOf(
    COUITheme.colorScheme.labelPrimary.copy(alpha = 0.10f),
    COUITheme.colorScheme.primary.copy(alpha = 0.32f),
    COUITheme.colorScheme.primary.copy(alpha = 0.52f),
    COUITheme.colorScheme.primary.copy(alpha = 0.74f),
    COUITheme.colorScheme.primary,
    COUITheme.colorScheme.labelPrimary.copy(alpha = 0.10f),
    COUITheme.colorScheme.labelPrimary.copy(alpha = 0.10f),
)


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
    if (state == AndroidRideHeatState.Future) {
        drawLine(outline, point + Offset(side * 0.25f, side * 0.75f),
            point + Offset(side * 0.75f, side * 0.25f), (side * 0.10f).coerceAtMost(1.dp.toPx()))
    }
}

@Composable
private fun AndroidRideHeatLegend() {
    val less = stringResource(Res.string.android_ride_heat_less)
    val more = stringResource(Res.string.android_ride_heat_more)
    val primary = COUITheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(less, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
        listOf(0.32f, 0.52f, 0.74f, 1f).forEach { alpha ->
            Box(Modifier.size(9.dp).clip(androidx.compose.foundation.shape.CircleShape).background(primary.copy(alpha = alpha)))
        }
        Text(more, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
    }
}

@Composable
internal fun AndroidRideYearHeatmap(days: List<AndroidRideDay>, today: String, successfulMonths: List<String>) {
    val dates = remember(today) { (364 downTo 0).map { androidRideShiftDay(today, -it) } }
    val byDate = remember(days) { days.associateBy { it.date } }
    val outline = COUITheme.colorScheme.labelTertiary
    val palette = androidRideHeatPalette()
    val zero = palette[AndroidRideHeatState.Zero.ordinal]
    val states = remember(byDate, dates) { dates.map { androidRideHeatState(it, today, byDate[it]?.mileage) } }
    val targets = remember(states, palette) { states.map { palette[it.ordinal] } }
    val revealed = rememberAndroidRideYearCellReveal(
        today, dates.map { it.take(7) },
        states.map { it in setOf(AndroidRideHeatState.UpTo25, AndroidRideHeatState.UpTo50, AndroidRideHeatState.UpTo100, AndroidRideHeatState.Over100) },
        successfulMonths,
    )
    val columns = (dates.size + RideHeatRows - 1) / RideHeatRows
    val monthLabels = dates.mapIndexedNotNull { index, date ->
        if (index > 0 && date.take(7) == dates[index - 1].take(7)) null else {
            val monthNumber = date.substring(5, 7).toInt()
            index / RideHeatRows to if (monthNumber == 1) stringResource(Res.string.android_ride_heat_year_short, date.take(4).toInt() % 100)
                else stringResource(Res.string.android_ride_heat_month_short, monthNumber)
        }
    }
    AndroidRideCard { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(Res.string.android_ride_year_heat), style = COUITheme.textStyles.bodyL)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gridHeight = maxWidth / columns * RideHeatRows
            Column {
                AndroidRideYearMonthAxis(monthLabels, columns)
                Canvas(Modifier.fillMaxWidth().height(gridHeight)) {
                    val pitch = size.width / columns
                    val gap = 2.dp.toPx().coerceAtMost(pitch * 0.22f)
                    val cell = (pitch - gap).coerceAtLeast(1f)
                    dates.indices.forEach { index ->
                        val point = Offset(index / RideHeatRows * pitch + gap / 2, index % RideHeatRows * pitch + gap / 2)
                        val monthReady = successfulMonths.any { dates[index].startsWith(it) }
                        val state = if (monthReady) states[index] else AndroidRideHeatState.Zero
                        val color = lerp(zero, if (monthReady) targets[index] else zero, revealed[index])
                        drawRideHeatCell(state, color, outline, point, cell)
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
