package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidRideChargePage(source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier, initialSession: String = "") {
    val load = rememberAndroidRideLoad(source, listOf(AndroidRideRequest("battery_info", "battery_info")), range = "30d", includeAnalysis = true)
    val state = load.state
    val sessions = androidRideUiSessions(state)
    val current = sessions?.firstOrNull { it.text("ended") == "false" }
    var tab by remember { mutableIntStateOf(1) }
    var selectedKey by remember { mutableStateOf(initialSession.takeIf { it.isNotBlank() }) }
    val selected = if (tab == 0) current else sessions?.firstOrNull { androidRideSessionKey(it) == selectedKey } ?: sessions?.firstOrNull()
    var visible by remember(androidRideSessionKeyOrEmpty(selected)) { mutableStateOf(setOf("soc", "w")) }
    val feedback = rememberAndroidRideFeedback(load)
    AndroidRideScaffold(stringResource(Res.string.ride_parity_charge), state, onBack, modifier, feedback) {
        item("charge_tabs") {
            ChipTabRow(tabs = listOf(stringResource(Res.string.ride_parity_current_session), stringResource(Res.string.ride_parity_charge_history)),
                selectedTabIndex = tab, onTabSelected = { tab = it }, modifier = Modifier.padding(bottom = 16.dp))
        }
        if (tab == 0) {
            item("charge_status") { AndroidRideNotice(stringResource(if (current == null) Res.string.ride_parity_no_current_session else Res.string.ride_parity_charging),
                current?.number("etaMinutes")?.takeIf { it >= 0 }?.let { stringResource(Res.string.history_shared_eta, androidRideMinutes(it)) }
                    ?: stringResource(Res.string.history_shared_eta_pending)) }
            item("charge_live_stats") {
                val point = (current?.get("pts") as? JsonArray)?.lastOrNull() as? JsonObject
                AndroidRideMetrics(listOf(
                    Triple(stringResource(Res.string.ride_parity_soc), androidRideNumber(point?.number("soc")?.takeIf { it in 0.0..100.0 }), "%"),
                    Triple(stringResource(Res.string.ride_parity_duration), current?.let { androidRideMinutes(androidRideSessionMinutes(it)) } ?: "—", ""),
                    Triple(stringResource(Res.string.ride_parity_power), androidRideNumber(point?.number("w")), "W"),
                    Triple(stringResource(Res.string.ride_parity_temperature), androidRideNumber(point?.number("temp", "tc", "temperature")), "℃"),
                    Triple(stringResource(Res.string.ride_parity_current), androidRideNumber(point?.number("a")), "A")))
            }
        } else {
            item("charge_summary") {
                val totalEnergy = sessions?.let { androidRideSum(it.map { row -> row.number("kwh")?.takeIf { kwh -> kwh >= 0 } }) }
                val totalMinutes = sessions?.let { androidRideSum(it.map(::androidRideSessionMinutes)) }
                AndroidRideMetrics(listOf(
                    Triple(stringResource(Res.string.ride_parity_charge_sessions), sessions?.size?.toString() ?: "—", ""),
                    Triple(stringResource(Res.string.ride_parity_measured_energy), androidRideNumber(totalEnergy, 2), "kWh"),
                    Triple(stringResource(Res.string.ride_parity_duration), androidRideMinutes(totalMinutes), ""),
                    Triple(stringResource(Res.string.ride_parity_last_charge), androidRideTime(sessions?.firstOrNull()?.let { androidRideMillis(it.text("to")) }), "")))
            }
            item("charge_list") {
                AndroidRideSection(stringResource(Res.string.ride_parity_sessions))
                AndroidRideCard { CardListGroup {
                    item { BasicComponent(summary = stringResource(Res.string.ride_parity_charge_notice)) }
                    if (sessions.isNullOrEmpty()) item { BasicComponent(summary = stringResource(if (sessions == null) Res.string.ride_parity_data_unavailable else Res.string.ride_parity_no_sessions)) }
                    sessions.orEmpty().filterNot { it.text("hidden") == "true" }.forEach { session -> item {
                        ArrowPreference(title = androidRideTime(androidRideMillis(session.text("from"))),
                            summary = stringResource(if (session.text("ended") == "false") Res.string.ride_parity_session_open else Res.string.ride_parity_session_ended) + " · " + androidRideMinutes(androidRideSessionMinutes(session)),
                            onClick = { selectedKey = androidRideSessionKey(session) })
                    } }
                } }
            }
        }
        item("charge_metric") {
            AndroidRideSection(stringResource(Res.string.ride_parity_charge_curve))
            AndroidRideCard {
                Row(Modifier.fillMaxWidth().padding(16.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("soc" to Res.string.ride_parity_soc, "w" to Res.string.ride_parity_power, "v" to Res.string.ride_parity_voltage, "a" to Res.string.ride_parity_current).forEach { (id, label) ->
                        Chip(label = stringResource(label), selected = id in visible, onClick = { visible = if (id in visible) visible - id else visible + id })
                    }
                }
                if (selected?.text("truncated") == "true") BasicComponent(summary = stringResource(Res.string.ride_parity_truncated))
                if (visible.isEmpty()) BasicComponent(summary = stringResource(Res.string.ride_parity_select_metric))
                if ("soc" in visible && "w" in visible) AndroidRideDualChart(stringResource(Res.string.ride_parity_charge_curve),
                    androidRideSessionPoints(selected, "w"), androidRideSessionPoints(selected, "soc"),
                    stringResource(Res.string.ride_parity_power), "W", stringResource(Res.string.ride_parity_soc), "%")
                else {
                    if ("soc" in visible) AndroidRideChart(stringResource(Res.string.ride_parity_soc), androidRideSessionPoints(selected, "soc"), "%")
                    if ("w" in visible) AndroidRideChart(stringResource(Res.string.ride_parity_power), androidRideSessionPoints(selected, "w"), "W")
                }
                if ("v" in visible) AndroidRideChart(stringResource(Res.string.ride_parity_voltage), androidRideSessionPoints(selected, "v"), "V")
                if ("a" in visible) AndroidRideChart(stringResource(Res.string.ride_parity_current), androidRideSessionPoints(selected, "a"), "A")
            }
        }
        item("charge_detail") {
            AndroidRideSection(stringResource(Res.string.ride_parity_session_detail))
            AndroidRideCard { CardListGroup {
                val points = (selected?.get("pts") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                val first = points.firstOrNull(); val last = points.lastOrNull()
                item { BasicComponent(title = stringResource(Res.string.ride_parity_start), summary = androidRideTime(androidRideMillis(selected?.text("from")))) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_end), summary = androidRideTime(androidRideMillis(selected?.text("to")))) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_soc), summary = androidRideNumber(first?.number("soc")?.takeIf { it in 0.0..100.0 }) + " → " + androidRideNumber(last?.number("soc")?.takeIf { it in 0.0..100.0 }) + " %") }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_samples), summary = if (selected == null) "—" else points.size.toString()) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_hide_session), summary = stringResource(Res.string.ride_parity_action_unavailable), onClick = feedback.unavailable) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_export), summary = stringResource(Res.string.ride_parity_action_unavailable), onClick = feedback.unavailable) }
            } }
        }
    }
}

private fun androidRideSessionKeyOrEmpty(row: JsonObject?): String = row?.let(::androidRideSessionKey).orEmpty()

/** Preserve the Android current-session slot alongside ended sessions; no invented ledger. */
internal fun androidRideUiSessions(state: AppState): List<JsonObject>? {
    val reply = androidRideReply(state, "charge_history") ?: androidRideReply(state, "charge") ?: return null
    val root = reply.obj()
    val current = (root["current"] as? JsonObject)?.takeIf { it["pts"] is JsonArray }
    val ended = androidRideSessions(state)
    if (ended == null && current == null) return null
    return (listOfNotNull(current) + ended.orEmpty()).distinctBy(::androidRideSessionKey)
        .sortedByDescending { androidRideMillis(it.text("to")) ?: 0L }
}
