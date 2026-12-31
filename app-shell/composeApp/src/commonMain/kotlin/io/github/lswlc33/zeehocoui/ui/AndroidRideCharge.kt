package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.battery.*
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

private val chargeReadRequests = listOf(AndroidRideRequest("battery_info", "battery_info"), AndroidRideRequest("vehicle_home", "vehicle_home"))

/** Standalone records page. The Home current-charge entry uses HomeChargePanels below. */
@Composable
internal fun AndroidRideChargePage(source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier, initialSession: String = "") {
    val load = rememberAndroidRideLoad(source, chargeReadRequests, range = "30d", includeAnalysis = true)
    val sessions = androidRideUiSessions(load.state)
    val ended = sessions?.filter { it.text("ended") != "false" }
    var selectedKey by remember(source.historyIdentity()) { mutableStateOf(initialSession.takeIf { it.isNotBlank() }) }
    val selected = batteryChargeSelected(sessions, selectedKey)
    AndroidRideScaffold(stringResource(Res.string.bsh_records), load.state, onBack, modifier, rememberAndroidRideFeedback(load), overlays = {
        CouiBottomSheet(show = selectedKey != null, title = stringResource(Res.string.battery_parity_session),
            onDismiss = { selectedKey = null }, startAction = { BatteryChargeBackToRecords { selectedKey = null } }) {
            if (load.loading && !load.hasSnapshot) LoadingPlaceholder(height = 240.dp)
            else if (selected != null) BatteryChargeSessionContent(selected, load.state)
            else BasicComponent(summary = stringResource(Res.string.battery_parity_missing_session))
        }
    }) {
        item("charge_summary") {
            val energies = ended?.map { batteryChargeEnergy(it) }
            val total = energies?.takeIf { it.isNotEmpty() && it.none { row -> row.partial } }
                ?.let { androidRideSum(it.map { row -> row.kwh }) }
            val totalLabel = when {
                total == null -> Res.string.battery_parity_total_energy
                energies.orEmpty().any { it.estimated } -> Res.string.battery_parity_estimated_energy
                else -> Res.string.battery_parity_total_energy
            }
            AndroidRideMetrics(listOf(
                Triple(stringResource(Res.string.ride_parity_charge_sessions), ended?.size?.toString() ?: "—", ""),
                Triple(stringResource(totalLabel), batteryChargeKwhText(total), if (total == null) "" else "kWh"),
                Triple(stringResource(Res.string.ride_parity_duration), androidRideMinutes(ended?.let { androidRideSum(it.map(::androidRideSessionMinutes)) }), ""),
                Triple(stringResource(Res.string.ride_parity_last_charge), androidRideTime(ended?.firstOrNull()?.let { androidRideMillis(it.text("to")) }), "")))
        }
        item("charge_records") { BatteryChargeRecords(ended, load.loading && !load.hasSnapshot, load.error) { selectedKey = androidRideSessionKey(it) } }
    }
}

/** Same Home flow as the native app: current charging -> records -> session, under the existing page overlay host. */
@Composable
internal fun HomeChargePanels(repository: AppRepository, source: AppState, show: Boolean, initialRecords: Boolean = false, onDismiss: () -> Unit) {
    key(source.historyIdentity()) {
        var records by remember(show) { mutableStateOf(false) }
        var pendingRecords by remember { mutableStateOf(false) }
        LaunchedEffect(show) { if (show) pendingRecords = false }
        var cached by remember { mutableStateOf(source) }
        CompositionLocalProvider(LocalAndroidRideRepository provides repository) {
            val load = if (show || records || pendingRecords) rememberAndroidRideLoad(source, chargeReadRequests,
                range = "30d", includeAnalysis = true) else null
            if (load != null) SideEffect { cached = load.state }
            val state = load?.state ?: cached
            val sessions = androidRideUiSessions(state)
            val current = sessions?.firstOrNull { it.text("ended") == "false" }
            val root = (androidRideReply(state, "charge_history") ?: androidRideReply(state, "charge"))?.obj()
            CouiBottomSheet(show = show && !initialRecords, title = stringResource(Res.string.battery_parity_current), onDismiss = onDismiss,
                onDismissFinished = { if (pendingRecords) { pendingRecords = false; records = true } }) {
                if (load?.loading == true) LoadingPlaceholder(height = 160.dp)
                else {
                    if (load?.error == true) BasicComponent(summary = stringResource(Res.string.history_shared_read_error))
                    BatteryChargeCurrent(current, root?.get("live") as? JsonObject) {
                        pendingRecords = true
                        onDismiss()
                    }
                }
            }
            BatteryChargeHistoryPanel(state, sessions, load?.loading == true, load?.error == true, records || show && initialRecords) {
                records = false
                if (show && initialRecords) onDismiss()
            }
        }
    }
}

@Composable
private fun BatteryChargeHistoryPanel(state: AppState, sessions: List<JsonObject>?, loading: Boolean, error: Boolean, show: Boolean, onDismiss: () -> Unit) {
    var selectedKey by remember(show) { mutableStateOf<String?>(null) }
    val selected = batteryChargeSelected(sessions, selectedKey)
    CouiBottomSheet(show = show, title = stringResource(if (selectedKey == null) Res.string.bsh_records else Res.string.battery_parity_session),
        onDismiss = onDismiss,
        startAction = if (selectedKey == null) null else ({ BatteryChargeBackToRecords { selectedKey = null } })) {
        if (selectedKey == null) BatteryChargeRecords(sessions, loading, error) { selectedKey = androidRideSessionKey(it) }
        else {
            key(selectedKey) {
                if (selected != null) BatteryChargeSessionContent(selected, state)
                else BasicComponent(summary = stringResource(Res.string.battery_parity_missing_session))
            }
        }
    }
}

@Composable
private fun BatteryChargeBackToRecords(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(COUIIcons.Back, contentDescription = stringResource(Res.string.battery_parity_back_records),
            tint = COUITheme.colorScheme.labelPrimary)
    }
}

@Composable
private fun BatteryChargeRecords(sessions: List<JsonObject>?, loading: Boolean, error: Boolean, onOpen: (JsonObject) -> Unit) {
    val visible = batteryChargeVisibleSessions(sessions)
    if (loading && sessions == null) {
        LoadingPlaceholder(height = 160.dp)
        return
    }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
        if (visible.isEmpty()) item { BasicComponent(summary = stringResource(when {
            error -> Res.string.bsh_read_error
            sessions == null -> Res.string.bsh_records_unavailable
            else -> Res.string.bsh_no_records
        })) }
        visible.forEach { session -> item(key = androidRideSessionKey(session)) {
            val points = session["pts"] as? JsonArray
            val first = points?.firstOrNull() as? JsonObject; val last = points?.lastOrNull() as? JsonObject
            val energy = batteryChargeEnergy(session)
            val soc0 = first?.number("soc")?.takeIf { it in 0.0..100.0 }; val soc1 = last?.number("soc")?.takeIf { it in 0.0..100.0 }
            val soc = if (soc0 != null && soc1 != null) androidRideNumber(soc0, 0) + "–" + androidRideNumber(soc1, 0) + "%" else null
            ArrowPreference(title = androidRideTime(androidRideMillis(session.text("from"))), summary = listOfNotNull(
                if (session.text("ended") == "false") stringResource(Res.string.bsh_active) else null, soc,
                batteryChargeEnergySummary(energy),
                androidRideSessionMinutes(session)?.let { androidRideMinutes(it) }).joinToString(" · "), onClick = { onOpen(session) })
        } }
    } }
}

@Composable
private fun BatteryChargeCurrent(current: JsonObject?, live: JsonObject?, onOpenHistory: () -> Unit) {
    val eta = current?.get("eta") as? JsonObject
    val minutes = eta?.number("minutes")
    val span = batteryChargeDurationShort(eta?.number("spanMinutes"))
    val rate = androidRideNumber(eta?.number("ratePerHour")) + " %"
    val samples = (current?.get("pts") as? JsonArray)?.size ?: 0
    val finish = eta?.number("at")?.toLong()
    val title = when {
        current == null -> stringResource(Res.string.battery_parity_no_current)
        eta == null -> stringResource(Res.string.battery_parity_not_enough)
        eta.text("stalled") == "true" -> stringResource(Res.string.battery_parity_stalled)
        else -> stringResource(Res.string.battery_parity_remaining, batteryChargeDuration(minutes))
    }
    val subtitle = when {
        current == null -> stringResource(Res.string.battery_parity_no_current_hint)
        eta == null -> stringResource(Res.string.battery_parity_not_enough_hint, samples, batteryChargeDurationShort(androidRideSessionMinutes(current)))
        eta.text("stalled") == "true" -> stringResource(Res.string.battery_parity_stalled_hint, span, rate)
        finish == null -> stringResource(Res.string.battery_parity_remaining_hint, rate)
        else -> stringResource(Res.string.battery_parity_finish_at, batteryChargeClock(finish), rate, span, eta.number("samples")?.toInt() ?: samples)
    }
    BatteryCard { BatteryHeading(title, subtitle) }
    val last = (current?.get("pts") as? JsonArray)?.lastOrNull() as? JsonObject
    val soc = last?.number("soc")?.takeIf { it in 0.0..100.0 } ?: live?.number("soc")?.takeIf { it in 0.0..100.0 }
    val metrics = buildList {
        soc?.let { add(Triple(stringResource(Res.string.ride_parity_soc), androidRideNumber(it, 0), "%")) }
        live?.number("chargedMinutes")?.takeIf { it > 0 }?.let { add(Triple(stringResource(Res.string.battery_charge_duration), batteryChargeDuration(it), "")) }
        // The host has already corrected and scaled these display readings; do not project again.
        live?.number("w")?.let { add(Triple(stringResource(Res.string.home_dashboard_charge_power), androidRideNumber(it, 0), "W")) }
        live?.number("temp")?.takeIf { it != 0.0 && it in -50.0..150.0 }?.let {
            add(Triple(stringResource(Res.string.home_dashboard_temperature), androidRideNumber(it), "℃")) }
        live?.number("a")?.let { add(Triple(stringResource(Res.string.home_dashboard_charge_current), androidRideNumber(it), "A")) }
    }
    if (metrics.isNotEmpty()) AndroidRideMetrics(metrics)
    if (current != null) {
        BatteryChargeCurve(current)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { BasicComponent(
            title = stringResource(Res.string.battery_charge_samples), summary = stringResource(Res.string.battery_charge_samples_value,
                samples, batteryChargeDurationShort(androidRideSessionMinutes(current)))) }
    }
    Button(onClick = onOpenHistory, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), minHeight = 44.dp,
        colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton, contentColor = COUITheme.colorScheme.labelPrimary)) {
        Text(stringResource(Res.string.battery_parity_open_records))
    }
}

internal fun BatteryChargeEnergy.labelResource() = when {
    kwh == null -> Res.string.battery_parity_energy_unavailable
    partial -> Res.string.battery_parity_partial_energy
    estimated -> Res.string.battery_parity_estimated_energy
    else -> Res.string.ride_parity_measured_energy
}

@Composable
internal fun batteryChargeEnergySummary(energy: BatteryChargeEnergy): String {
    val label = stringResource(energy.labelResource())
    val kwh = energy.kwh ?: return label
    val value = batteryChargeKwhText(kwh) + " kWh"
    return if (energy.partial || energy.estimated) "$value ($label)" else value
}

@Composable
private fun BatteryChargeSessionContent(session: JsonObject, state: AppState) {
    val energy = batteryChargeEnergy(session)
    val points = session["pts"] as? JsonArray
    val first = points?.firstOrNull() as? JsonObject; val last = points?.lastOrNull() as? JsonObject
    BatteryCard {
        BatteryHeading(androidRideTime(androidRideMillis(session.text("from"))), androidRideTime(androidRideMillis(session.text("to"))))
        if (session.text("ended") == "false") Text(stringResource(Res.string.bsh_active), style = COUITheme.textStyles.bodyS)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            BatteryStat(stringResource(energy.labelResource()), batteryChargeKwhText(energy.kwh),
                if (energy.kwh != null) "kWh" else "", Modifier.weight(1f))
            BatteryStat(stringResource(Res.string.ride_parity_duration), androidRideMinutes(androidRideSessionMinutes(session)), modifier = Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            BatteryStat(stringResource(Res.string.ride_parity_start), androidRideNumber(first?.number("soc")?.takeIf { it in 0.0..100.0 }, 0), "%", Modifier.weight(1f))
            BatteryStat(stringResource(Res.string.ride_parity_end), androidRideNumber(last?.number("soc")?.takeIf { it in 0.0..100.0 }, 0), "%", Modifier.weight(1f))
        }
        if (session.text("truncated") == "true") Text(stringResource(Res.string.battery_parity_truncated_energy),
            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        if (energy.estimated) Text(stringResource(Res.string.battery_parity_repaired), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        if (energy.observedMinutes != null) Text(stringResource(Res.string.battery_parity_coverage,
            androidRideMinutes(energy.observedMinutes), androidRideMinutes(energy.missingMinutes)), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
    }
    if (session.text("ended") == "true") BatteryCard {
        val history = androidRideReply(state, "charge_history")?.obj()
        BatteryChargeUsageStats(batteryChargeUsage(history, session, state, Clock.System.now().toEpochMilliseconds()))
    }
    BatteryChargeCurve(session)
}

@Composable
internal fun BatteryChargeUsageStats(usage: BatteryChargeUsage?) {
    BatteryHeading(stringResource(Res.string.ride_charge_usage_title))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryStat(stringResource(Res.string.ride_charge_usage_distance), batteryNumberText(usage?.distanceKm), "km", Modifier.weight(1f))
        BatteryStat(stringResource(Res.string.ride_charge_usage_soc), batteryNumberText(usage?.usedPoints),
            stringResource(Res.string.ride_charge_usage_point_unit), Modifier.weight(1f))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryStat(stringResource(Res.string.ride_charge_usage_per_ten), batteryNumberText(usage?.kmPerTenPoints),
            "km", Modifier.weight(1f), tooltip = stringResource(Res.string.ride_charge_usage_per_ten_hint))
        BatteryStat(stringResource(Res.string.ride_charge_usage_elapsed), batteryDuration(usage?.elapsedMs?.div(60_000.0)),
            modifier = Modifier.weight(1f))
    }
}

@Composable
private fun BatteryChargeCurve(session: JsonObject) {
    val metrics = listOf("soc" to Res.string.ride_parity_soc, "w" to Res.string.ride_parity_power,
        "v" to Res.string.ride_parity_voltage, "a" to Res.string.ride_parity_current)
    val available = metrics.filter { (id, _) -> androidRideSessionPoints(session, id).any { it.value != null } }
    var visible by remember(androidRideSessionKey(session)) { mutableStateOf(setOf("soc", "w")) }
    BatteryCard {
        BatteryHeading(stringResource(Res.string.battery_charge_curve))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            available.forEach { (id, label) -> Chip(label = stringResource(label), selected = id in visible,
                onClick = { visible = if (id in visible) visible - id else visible + id }) }
        }
        if (session.text("truncated") == "true") Text(stringResource(Res.string.ride_parity_truncated), style = COUITheme.textStyles.bodyS)
        val curves = available.filter { it.first in visible }.map { (id, label) -> BatteryChargeSeries(stringResource(label),
            when (id) { "soc" -> "%"; "w" -> "W"; "v" -> "V"; else -> "A" }, androidRideSessionPoints(session, id)) }
        BatteryChargePlot(curves)
    }
}

/** Preserve the native current-session slot alongside ended sessions, without inventing a ledger. */
internal fun androidRideUiSessions(state: AppState): List<JsonObject>? {
    val reply = androidRideReply(state, "charge_history") ?: androidRideReply(state, "charge") ?: return null
    val root = reply.obj()
    val current = (root["current"] as? JsonObject)?.takeIf { it["pts"] is JsonArray }
    val ended = androidRideSessions(state)
    if (ended == null && current == null) return null
    return (listOfNotNull(current) + ended.orEmpty()).distinctBy(::androidRideSessionKey)
        .sortedByDescending { androidRideMillis(it.text("to")) ?: 0L }
}
