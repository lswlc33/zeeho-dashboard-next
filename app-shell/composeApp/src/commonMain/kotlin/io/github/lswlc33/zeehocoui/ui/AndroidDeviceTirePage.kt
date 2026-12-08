package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource

internal data class AndroidDeviceTireWheel(val position: Int, val pressureBar: Double?, val temperatureC: Double?,
    val pressures: List<AndroidDeviceTirePoint>, val temperatures: List<AndroidDeviceTirePoint>)
internal fun androidDeviceTireWheels(statistics: JsonElement?, monitoring: JsonElement?, vin: String): List<AndroidDeviceTireWheel> {
    val stats = (statistics as? JsonObject)?.get("data") as? JsonArray ?: statistics as? JsonArray
    val now = androidDevicePayload(monitoring)
    fun rows(array: JsonArray?): List<JsonObject> = array.orEmpty().map { it as? JsonObject ?: throw AppFailure("DEVICE_INVALID_DATA") }.onEach { row ->
        if (row.text("vinNo", "vin").let { it.isNotBlank() && it != vin }) throw AppFailure("STALE_RESULT")
    }
    if (now?.text("vinNo", "vin").let { !it.isNullOrBlank() && it != vin }) throw AppFailure("STALE_RESULT")
    val history = rows(stats).associateBy { it.text("sensorPosition").toIntOrNull() ?: -1 }
    val current = rows(now?.get("realTimeData") as? JsonArray).associateBy { it.text("sensorPosition").toIntOrNull() ?: -1 }
    fun number(row: JsonObject?, key: String, range: ClosedFloatingPointRange<Double>) = row?.text(key)?.toDoubleOrNull()?.takeIf { it.isFinite() && it in range }
    return (history.keys + current.keys).filter { it > 0 }.sorted().take(4).map { position ->
        val stat = history[position]; val value = current[position]
        AndroidDeviceTireWheel(position, number(value, "tirePressure", 0.0..10.0), number(value, "tireTemp", -50.0..150.0),
            androidDeviceTirePoints((stat?.get("tirePressureStat") as? JsonObject)?.get("list")),
            androidDeviceTirePoints((stat?.get("tireTempStat") as? JsonObject)?.get("list")))
    }
}

@Composable
internal fun AndroidDeviceTirePage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val handle = LocalAndroidDeviceCloud.current
    var selectedRange by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var wheels by remember { mutableStateOf<List<AndroidDeviceTireWheel>?>(null) }
    LaunchedEffect(handle, selectedRange, refresh) {
        val page = handle ?: return@LaunchedEffect
        busy = true; failed = false; wheels = null
        try {
            coroutineScope {
                suspend fun read(id: String) = try { page.read(id) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                val stats = async { read(if (selectedRange == 0) "tire_stats_24h" else "tire_stats_7d") }
                val monitoring = async { read("tire_monitor") }
                val statistics = stats.await(); val now = monitoring.await()
                currentCoroutineContext().ensureActive()
                if (page.active()) {
                    wheels = androidDeviceTireWheels(statistics?.data, now?.data, state?.selectedVin.orEmpty())
                    failed = statistics == null || now == null || statistics.data !is JsonArray && (statistics.data as? JsonObject)?.get("data") !is JsonArray
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (page.active()) { failed = true; wheels = null } }
        finally { if (page.active()) busy = false }
    }
    CouiPage(title = stringResource(Res.string.device_parity_tire_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, onRefresh = { if (!busy) refresh++ }, actions = {
            IconButton(onClick = { refresh++ }, enabled = handle != null && !busy) { Icon(COUIIcons.Refresh, stringResource(Res.string.device_parity_ch_refresh)) }
        }) {
        if (state?.vehicle == null) item("read_status") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { BasicComponent(summary = stringResource(Res.string.device_parity_ch_need_vehicle)) }
        }
        item("ranges") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_ch_range))
            ChipTabRow(tabs = listOf(stringResource(Res.string.device_parity_ch_range_day), stringResource(Res.string.device_parity_ch_range_week)),
                selectedTabIndex = selectedRange, onTabSelected = { selectedRange = it }, modifier = Modifier.padding(bottom = 16.dp))
        }
        if (failed && !wheels.isNullOrEmpty()) item("partial") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { BasicComponent(summary = stringResource(Res.string.device_wiring_partial)) }
        }
        if (wheels.isNullOrEmpty()) item("tire_empty") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { BasicComponent(summary = stringResource(when {
                busy -> Res.string.device_wiring_loading
                failed -> Res.string.device_wiring_failed
                wheels == null -> Res.string.device_parity_list_unread
                else -> Res.string.device_parity_ch_no_samples
            })) }
        }
        wheels.orEmpty().forEach { wheel -> item("wheel_${wheel.position}") {
            val label = stringResource(when (wheel.position) { 1 -> Res.string.device_wiring_front; 2 -> Res.string.device_wiring_rear; else -> Res.string.device_wiring_sensor })
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column {
                    BasicComponent(title = label, summary = stringResource(Res.string.device_wiring_pressure) + " · " + androidDeviceNumber(wheel.pressureBar, 2, "bar") +
                        "\n" + stringResource(Res.string.device_wiring_temperature) + " · " + androidDeviceNumber(wheel.temperatureC, 1, "°C"))
                    AndroidDeviceTireChart(wheel)
                    val newest = (wheel.pressures + wheel.temperatures).maxOfOrNull { it.timeMs }
                    if (newest != null) BasicComponent(summary = stringResource(Res.string.device_wiring_last_sample, androidRideTime(newest)))
                }
            }
        } }
    }
}

/** Pressure remains fixed at 0–3 bar; temperature uses its own scale on the same time axis. */
@Composable
private fun AndroidDeviceTireChart(wheel: AndroidDeviceTireWheel) {
    val primary = COUITheme.colorScheme.primary
    val secondary = COUITheme.colorScheme.labelSecondary
    val grid = COUITheme.colorScheme.divider
    val all = (wheel.pressures + wheel.temperatures).sortedBy { it.timeMs }
    val validPressure = wheel.pressures.filter { it.value?.isFinite() == true }
    val validTemperature = wheel.temperatures.filter { it.value?.isFinite() == true }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("0–3 bar", style = COUITheme.textStyles.bodyS, color = primary)
            Text(if (validTemperature.isEmpty()) "— °C" else androidDeviceNumber(validTemperature.minOf { it.value!! }, 1) + "–" + androidDeviceNumber(validTemperature.maxOf { it.value!! }, 1, "°C"),
                style = COUITheme.textStyles.bodyS, color = secondary)
        }
        if (validPressure.isEmpty() && validTemperature.isEmpty()) Text(stringResource(Res.string.device_parity_ch_no_samples), style = COUITheme.textStyles.bodyS, color = secondary)
        else Canvas(Modifier.fillMaxWidth().height(180.dp)) {
            val first = all.first().timeMs; val span = (all.last().timeMs - first).coerceAtLeast(1).toDouble()
            val pad = 8.dp.toPx(); val height = size.height - 2 * pad
            repeat(4) { index -> val y = pad + height * index / 3; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
            fun draw(points: List<AndroidDeviceTirePoint>, color: Color, minimum: Double, maximum: Double) {
                val range = (maximum - minimum).takeIf { it > 0 } ?: 1.0
                fun at(point: AndroidDeviceTirePoint) = Offset(((point.timeMs - first) / span * size.width).toFloat(), (size.height - pad - (point.value!! - minimum) / range * height).toFloat())
                clipRect {
                    points.zipWithNext().forEach { (a, b) -> if (a.value?.isFinite() == true && b.value?.isFinite() == true && b.timeMs - a.timeMs in 1..900_000L)
                        drawLine(color, at(a), at(b), 2.dp.toPx(), StrokeCap.Round) }
                    points.filter { it.value?.isFinite() == true }.forEach { drawCircle(color, 2.dp.toPx(), at(it)) }
                }
            }
            draw(wheel.pressures, primary, 0.0, 3.0)
            if (validTemperature.isNotEmpty()) draw(wheel.temperatures, secondary, validTemperature.minOf { it.value!! }, validTemperature.maxOf { it.value!! })
        }
    }
}
