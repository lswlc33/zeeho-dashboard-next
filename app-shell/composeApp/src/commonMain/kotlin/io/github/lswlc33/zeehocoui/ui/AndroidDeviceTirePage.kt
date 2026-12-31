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
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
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
    var failed by remember(handle, selectedRange) { mutableStateOf(false) }
    var wheels by remember(handle, selectedRange) { mutableStateOf<List<AndroidDeviceTireWheel>?>(null) }
    LaunchedEffect(handle, selectedRange, refresh) {
        val page = handle ?: return@LaunchedEffect
        busy = true
        try {
            coroutineScope {
                suspend fun read(id: String) = try { page.read(id) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                val stats = async { read(if (selectedRange == 0) "tire_stats_24h" else "tire_stats_7d") }
                val monitoring = async { read("tire_monitor") }
                val statistics = stats.await(); val now = monitoring.await()
                currentCoroutineContext().ensureActive()
                if (page.active()) {
                    val next = androidDeviceTireWheels(statistics?.data, now?.data, state?.selectedVin.orEmpty())
                    failed = statistics == null || now == null || statistics.data !is JsonArray && (statistics.data as? JsonObject)?.get("data") !is JsonArray
                    if (!failed || wheels == null) wheels = next
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (page.active()) failed = true }
        finally { if (page.active()) busy = false }
    }
    val (pulling, pullRefresh) = rememberCouiPullRefresh(busy) { if (handle != null && !busy) refresh++ }
    CouiPage(title = stringResource(Res.string.device_parity_tire_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, refreshing = pulling, onRefresh = pullRefresh, actions = {
            IconButton(onClick = { refresh++ }, enabled = handle != null && !busy) { Icon(COUIIcons.Refresh, stringResource(Res.string.device_parity_ch_refresh)) }
        }) {
        if (state?.vehicle == null) item("read_status") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { BasicComponent(summary = stringResource(Res.string.device_parity_ch_need_vehicle)) }
        }
        item("ranges") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_ch_range))
            SegmentButton(items = listOf(stringResource(Res.string.device_parity_ch_range_day), stringResource(Res.string.device_parity_ch_range_week)),
                selectedIndex = selectedRange, onSelectedIndexChange = { selectedRange = it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp))
        }
        if (handle != null && wheels == null && (!failed || busy)) {
            item("tire_loading") { LoadingPlaceholder(height = 200.dp) }
            return@CouiPage
        }
        item("partial") {
            DashboardCardVisibility(visible = failed && !wheels.isNullOrEmpty(), animateInitial = true) {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { BasicComponent(summary = stringResource(Res.string.device_wiring_partial)) }
            }
        }
        item("tire_empty") {
            DashboardCardVisibility(visible = wheels.isNullOrEmpty(), animateInitial = true) {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { BasicComponent(summary = stringResource(when {
                failed -> Res.string.device_wiring_failed
                wheels == null -> Res.string.device_parity_list_unread
                else -> Res.string.device_parity_ch_no_samples
            })) }
            }
        }
        wheels.orEmpty().forEach { wheel -> item("wheel_${wheel.position}") {
            DashboardCardVisibility(visible = true, animateInitial = true) {
            val label = stringResource(when (wheel.position) { 1 -> Res.string.device_wiring_front; 2 -> Res.string.device_wiring_rear; else -> Res.string.device_wiring_sensor })
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column {
                    val newest = (wheel.pressures + wheel.temperatures).maxOfOrNull { it.timeMs }
                    BasicComponent(title = label, summary = stringResource(Res.string.device_wiring_pressure) + " · " +
                        androidDeviceNumber(wheel.pressureBar, 2, "bar") + "\n" + stringResource(Res.string.device_wiring_temperature) + " · " +
                        androidDeviceNumber(wheel.temperatureC, 1, "°C"))
                    if (newest != null) BasicComponent(summary = stringResource(Res.string.device_wiring_last_sample, androidRideTime(newest)))
                    AndroidDeviceTireChart(wheel)
                }
            }
            }
        } }
    }
}

/** Pressure is drawn from raw samples; displayedValue is used only for a selected probe, as in native. */
@Composable
private fun AndroidDeviceTireChart(wheel: AndroidDeviceTireWheel) {
    val pressure = BatteryChargeSeries(stringResource(Res.string.device_wiring_pressure), "bar",
        wheel.pressures.map { AndroidRidePoint(it.timeMs, it.value) }, fixedMin = 0.0, fixedMax = 3.0,
        displayedValues = wheel.pressures.mapNotNull { p -> p.displayedValue?.let { p.timeMs to it } }.toMap())
    val temperature = BatteryChargeSeries(stringResource(Res.string.device_wiring_temperature), "℃",
        wheel.temperatures.map { AndroidRidePoint(it.timeMs, it.value) },
        displayedValues = wheel.temperatures.mapNotNull { p -> p.displayedValue?.let { p.timeMs to it } }.toMap())
    BatteryChargePlot(listOf(pressure, temperature), charge = false)
}
