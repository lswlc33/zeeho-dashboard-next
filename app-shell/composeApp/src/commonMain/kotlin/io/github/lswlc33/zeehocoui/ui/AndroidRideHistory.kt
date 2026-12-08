package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidRideHistoryPage(source: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val today = androidRideToday(source)
    var month by remember { mutableStateOf(today.take(7)) }
    var view by remember { mutableIntStateOf(0) }
    var calendar by remember { mutableStateOf(false) }
    var dateDraft by remember { mutableStateOf(DateValue(today.take(4).toInt(), today.substring(5, 7).toInt(), today.takeLast(2).toInt())) }
    val load = rememberAndroidRideLoad(source, if (view == 0) androidRideMonthRequests(listOf(month))
        else androidRideMonthRequests(androidRideYearMonths(today)).filter { it.endpoint == "ride_month" })
    val state = load.state
    val days = androidRideDays(state)
    val ready = state.account != null && state.vehicle != null
    val known = ready && if (view == 0) androidRideMonthKnown(state, month, days) else androidRideYearComplete(state, today, days)
    val shown = days.filter { if (view == 0) it.date.startsWith(month) else it.date in androidRideShiftDay(today, -364)..today }
    val mileage = if (view == 0) androidRideMonthMetric(state, month, "rideMileage", days)
        else if (known) androidRideSum(shown.map { it.mileage }) else null
    val minutes = if (view == 0) androidRideMonthMetric(state, month, "ridingTimeUnitMinute", days)
        else if (known) androidRideSum(shown.map { it.minutes }) else null
    val feedback = rememberAndroidRideFeedback(load)
    AndroidRideScaffold(stringResource(Res.string.ride_parity_history), state, onBack, modifier, feedback,
        overlays = {
            CouiOverlayDialog(show = calendar, title = stringResource(Res.string.ride_parity_choose_date),
                onDismissRequest = { calendar = false }, customContent = {
                    DatePicker(value = dateDraft, onValueChange = { dateDraft = it },
                        minDate = DateValue(1970, 1, 1), maxDate = DateValue(today.take(4).toInt(), today.substring(5, 7).toInt(), today.takeLast(2).toInt()))
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.ride_parity_cancel)) { calendar = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.ride_parity_open_day), recommended = true) {
                        calendar = false
                        onOpen("ride_day/" + dateDraft.year.toString().padStart(4, '0') + "-" + dateDraft.month.toString().padStart(2, '0') + "-" + dateDraft.day.toString().padStart(2, '0'))
                    })
            }
        }) {
        item("ride_toolbar") {
            ChipTabRow(tabs = listOf(stringResource(Res.string.ride_parity_month), stringResource(Res.string.ride_parity_year)),
                selectedTabIndex = view, onTabSelected = { view = it }, modifier = Modifier.padding(bottom = 16.dp))
            AndroidRideCard { CardListGroup {
                if (view == 0) {
                    item { BasicComponent(title = month, summary = stringResource(Res.string.ride_parity_choose_date), onClick = { calendar = true }) }
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_previous_month), onClick = { month = androidRideShiftMonth(month, -1) }) }
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_next_month), enabled = month < today.take(7), onClick = { month = androidRideShiftMonth(month, 1) }) }
                } else item { BasicComponent(title = androidRideShiftDay(today, -364) + " – " + today) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_calendar), onClick = { calendar = true }) }
            } }
        }
        if (!ready) item("ride_need_vehicle") { AndroidRideNotice(stringResource(Res.string.ride_parity_need_vehicle)) }
        item("ride_summary") {
            AndroidRideMetrics(listOf(
                Triple(stringResource(Res.string.ride_parity_mileage), androidRideNumber(mileage), "km"),
                Triple(stringResource(Res.string.ride_parity_duration), androidRideMinutes(minutes), ""),
                Triple(stringResource(Res.string.ride_parity_riding_days), if (known) shown.count { (it.mileage ?: 0.0) > 0 }.toString() else "—", ""),
                Triple(stringResource(Res.string.ride_parity_max_speed), androidRideNumber(if (view == 0) androidRideMonthMetric(state, month, "maxSpeed", days) else if (known) shown.mapNotNull { it.maxSpeed }.maxOrNull() else null), "km/h")))
        }
        if (!known) item("ride_partial") { AndroidRideNotice(stringResource(Res.string.ride_parity_incomplete_period), stringResource(Res.string.ride_parity_incomplete_hint)) }
        item("ride_distribution") {
            AndroidRideSection(stringResource(if (view == 0) Res.string.ride_parity_daily_trend else Res.string.ride_parity_monthly_trend))
            AndroidRideCard {
                val values = if (view == 0) shown.sortedBy { it.date }.map { it.date.takeLast(2) to it.mileage }
                    else androidRideYearMonths(today).map { m -> m to if (androidRideMonthKnown(state, m, days)) androidRideSum(shown.filter { it.date.startsWith(m) }.map { it.mileage }) else null }
                AndroidRideDistribution(values, "km")
            }
        }
        item("ride_daily_records") {
            AndroidRideSection(stringResource(Res.string.ride_parity_daily_records))
            AndroidRideCard { CardListGroup {
                if (shown.isEmpty()) item { BasicComponent(summary = stringResource(if (known) Res.string.ride_parity_no_rides else Res.string.ride_parity_data_unavailable)) }
                shown.forEach { day -> item {
                    ArrowPreference(title = day.date, summary = androidRideNumber(day.mileage) + " km · " + androidRideMinutes(day.minutes), onClick = { onOpen("ride_day/" + day.date) })
                } }
            } }
        }
        item("ride_more") { AndroidRideFold(stringResource(Res.string.ride_parity_more_stats)) {
            AndroidRideDrivingStats(shown.map { it.row })
        } }
    }
}

@Composable
internal fun AndroidRideDayPage(rawDate: String, source: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val date = androidRideDate(rawDate)
    val load = rememberAndroidRideLoad(source, androidRideDayRequests(rawDate))
    val state = load.state
    val days = androidRideDays(state)
    val day = days.firstOrNull { it.date == date }
    val trips = if (date == null) emptyList() else androidRideTrips(state, date)
    val monthDays = days.filter { it.date.take(7) == date?.take(7) }
    val monthMiles = androidRideSum(monthDays.map { it.mileage })
    val share = if (day?.mileage != null && monthMiles != null && monthMiles > 0) day.mileage!! / monthMiles * 100 else null
    AndroidRideScaffold(date ?: stringResource(Res.string.ride_parity_day), state, onBack, modifier, rememberAndroidRideFeedback(load)) {
        item("ride_day_primary") {
            AndroidRideMetrics(listOf(
                Triple(stringResource(Res.string.ride_parity_mileage), androidRideNumber(day?.mileage), "km"),
                Triple(stringResource(Res.string.ride_parity_duration), androidRideMinutes(day?.minutes), ""),
                Triple(stringResource(Res.string.ride_parity_segments), if (trips.isNotEmpty()) trips.size.toString() else if (day?.mileage == 0.0) "0" else "—", ""),
                Triple(stringResource(Res.string.ride_parity_month_share), androidRideNumber(share), "%")))
        }
        item("ride_day_trips") {
            AndroidRideSection(stringResource(Res.string.ride_parity_trips))
            AndroidRideCard { CardListGroup {
                if (trips.isEmpty()) item { BasicComponent(summary = stringResource(if (day?.mileage == 0.0) Res.string.ride_parity_no_rides else Res.string.ride_parity_no_trips)) }
                trips.forEach { trip -> item {
                    ArrowPreference(title = androidRideClock(trip.text("startTime")) + " – " + androidRideClock(trip.text("endTime")),
                        summary = androidRideNumber(trip.number("rideMileage")) + " km · " + androidRideMinutes(trip.number("ridingTimeUnitMinute")),
                        onClick = { onOpen("ride_trip/" + date + "/" + androidRideEncode(androidRideTripKey(trip))) })
                } }
            } }
        }
        item("ride_day_hours") { AndroidRideFold(stringResource(Res.string.ride_parity_hour_split)) {
            if (trips.isEmpty()) BasicComponent(summary = stringResource(Res.string.ride_parity_no_samples))
            else AndroidRideDistribution((0..23).map { hour ->
                val rows = trips.filter { it.text("startTime").substringAfter(' ', it.text("startTime").substringAfter('T')).take(2).toIntOrNull() == hour }
                hour.toString().padStart(2, '0') to if (rows.isEmpty()) 0.0 else androidRideSum(rows.map { it.number("rideMileage") })
            }, "km")
        } }
        item("ride_day_more") { AndroidRideFold(stringResource(Res.string.ride_parity_more_stats)) {
            AndroidRideDrivingStats(listOfNotNull(day?.row))
        } }
    }
}

@Composable
internal fun AndroidRideDrivingStats(rows: List<kotlinx.serialization.json.JsonObject>) {
    CardListGroup {
        listOf(Res.string.ride_parity_acceleration to "accelerationTimes", Res.string.ride_parity_brakes to "brakesTimes",
            Res.string.ride_parity_bends to "bendingTimes", Res.string.ride_parity_carbon to "greenContribution").forEach { (label, field) -> item {
            BasicComponent(title = stringResource(label), summary = androidRideNumber(if (rows.isEmpty()) null else androidRideSum(rows.map { it.number(field, field + "Day") }), if (field == "greenContribution") 1 else 0))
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
