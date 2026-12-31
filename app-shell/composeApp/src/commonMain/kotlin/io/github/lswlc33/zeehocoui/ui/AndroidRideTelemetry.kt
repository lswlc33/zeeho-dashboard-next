package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidRideTelemetryPage(source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var range by remember { mutableIntStateOf(0) }
    var showVoltage by remember { mutableStateOf(true) }
    var showTemperature by remember { mutableStateOf(true) }
    val load = rememberAndroidRideLoad(source, listOf(AndroidRideRequest("battery_info", "battery_info")),
        range = listOf("24h", "3d", "7d")[range], telemetryOnly = true)
    val state = load.state
    val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
    val rows = remember(state.history, range, now) {
        batteryTelemetryWindow(state.history, listOf(1L, 3L, 7L)[range], now)
    }
    val voltage = rows.map { AndroidRidePoint(it.timeMs, it.voltage?.takeIf { v -> v.isFinite() && v > 0 }) }
    val temperature = rows.map { AndroidRidePoint(it.timeMs, it.temperatureC?.takeIf(Double::isFinite)) }
    AndroidRideScaffold(stringResource(Res.string.ride_parity_telemetry), state, onBack, modifier, rememberAndroidRideFeedback(load)) {
        item("hint") { AndroidRideCard { CardListGroup { item {
            BasicComponent(title = stringResource(Res.string.ride_parity_telemetry_hint), endActions = {
                CouiInfoTooltip(stringResource(Res.string.ride_parity_telemetry_hint),
                    stringResource(Res.string.ride_parity_samples_local) + "\n\n" + stringResource(Res.string.explanations_telemetry_values))
            })
        } } } }
        item("chart") {
            AndroidRideCard {
                SegmentButton(items = listOf(stringResource(Res.string.ride_parity_24h), stringResource(Res.string.ride_parity_3d), stringResource(Res.string.ride_parity_7d)),
                    selectedIndex = range, onSelectedIndexChange = { range = it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(label = stringResource(Res.string.ride_parity_voltage), selected = showVoltage, onClick = { showVoltage = !showVoltage })
                    Chip(label = stringResource(Res.string.ride_parity_temperature), selected = showTemperature, onClick = { showTemperature = !showTemperature })
                }
                when {
                    showVoltage && showTemperature -> AndroidRideDualChart(stringResource(Res.string.ride_parity_telemetry), voltage, temperature,
                        stringResource(Res.string.ride_parity_voltage), "V", stringResource(Res.string.ride_parity_temperature), "℃")
                    showVoltage -> AndroidRideChart(stringResource(Res.string.ride_parity_voltage), voltage, "V")
                    showTemperature -> AndroidRideChart(stringResource(Res.string.ride_parity_temperature), temperature, "℃")
                    else -> BasicComponent(summary = stringResource(Res.string.ride_parity_select_metric))
                }
            }
        }
        item("stats") {
            AndroidRideSection(stringResource(Res.string.ride_parity_sample_range))
            val values = voltage.mapNotNull { it.value }; val temperatures = temperature.mapNotNull { it.value }
            AndroidRideMetrics(listOf(
                Triple(stringResource(Res.string.ride_parity_samples), rows.size.toString(), ""),
                Triple(stringResource(Res.string.ride_parity_voltage), if (values.isEmpty()) "—" else androidRideNumber(values.min()) + "–" + androidRideNumber(values.max()), "V"),
                Triple(stringResource(Res.string.ride_parity_temperature), if (temperatures.isEmpty()) "—" else androidRideNumber(temperatures.min()) + "–" + androidRideNumber(temperatures.max()), "℃")))
        }
        item("samples") {
            AndroidRideSection(stringResource(Res.string.ride_parity_samples))
            AndroidRideCard { CardListGroup {
                if (rows.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.ride_parity_no_samples)) }
                rows.takeLast(100).asReversed().forEach { row -> item {
                    BasicComponent(title = androidRideTime(row.timeMs), summary = androidRideNumber(row.voltage) + " V · " + androidRideNumber(row.temperatureC) + " ℃")
                } }
                if (rows.size > 100) item { BasicComponent(summary = stringResource(Res.string.ride_parity_recent_samples)) }
            } }
        }
    }
}
