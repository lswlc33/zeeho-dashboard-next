package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 电压/温度历史：只画 App 本地从真实 battery_info 采样并持久化的数据，缺测不补零。 */
@Composable
fun CouiBatteryTelemetryPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val context = LocalContext.current
    val key = CouiBatteryTelemetryStore.scopeKey(state)
    val lease = Triple(key, state.accountEpoch, state.vehicleEpoch)
    var range by remember(lease) { mutableStateOf("24h") }
    var refresh by remember(lease) { mutableIntStateOf(0) }
    var samples by remember(lease, refresh) { mutableStateOf<List<CouiBatteryTelemetrySample>?>(null) }
    var failed by remember(lease, refresh) { mutableStateOf(false) }
    LaunchedEffect(lease, refresh) {
        val result = withContext(Dispatchers.IO) { runCatching { CouiBatteryTelemetryStore.samples(context, key) } }
        val current = repository.state.value
        if (lease == Triple(CouiBatteryTelemetryStore.scopeKey(current), current.accountEpoch, current.vehicleEpoch)) {
            samples = result.getOrNull()
            failed = result.isFailure
        }
    }
    val spanDays = when (range) { "3d" -> 3L; "7d" -> 7L; else -> 1L }
    val from = System.currentTimeMillis() - spanDays * 24L * 60 * 60 * 1000
    val rows = remember(samples, range) { samples.orEmpty().filter { it.timeMs >= from } }
    val voltagePoints = rows.map { CouiHistoryPoint(it.timeMs, it.voltage) }
    val tempPoints = rows.map { CouiHistoryPoint(it.timeMs, it.tempC) }
    val voltages = rows.mapNotNull { it.voltage }
    val temps = rows.mapNotNull { it.tempC }

    CouiPage(
        title = stringResource(R.string.cbt_title),
        subtitle = state.vehicle?.name.orEmpty(),
        modifier = modifier,
        onBack = onBack,
        actions = { SmallSecondaryButton(stringResource(R.string.cbt_refresh)) { refresh++ } },
    ) {
        item("hint") {
            Text(stringResource(R.string.cbt_hint), style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
        }
        if (failed || samples != null && rows.isEmpty()) item("empty") {
            Text(stringResource(if (failed) R.string.cv_read_error else R.string.cbt_empty), style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp))
        }
        item("chart") {
            BatteryCard {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("24h" to R.string.cb_24h, "3d" to R.string.cb_3d, "7d" to R.string.cb_7d).forEach { (id, label) ->
                        Chip(selected = range == id, onClick = { range = id }, label = stringResource(label))
                    }
                }
                CouiHistoryChart(
                    title = stringResource(R.string.cbt_title),
                    unit = "V",
                    points = voltagePoints,
                    second = tempPoints,
                    secondUnit = "℃",
                    label = stringResource(R.string.cb_voltage),
                    secondLabel = stringResource(R.string.cb_temperature),
                )
            }
        }
        if (voltages.isNotEmpty() || temps.isNotEmpty()) item("stats") {
            BatteryCard {
                BatteryHeading(stringResource(R.string.cbt_live_title), stringResource(R.string.cbt_hint))
                if (voltages.isNotEmpty()) BatteryStat(stringResource(R.string.cb_voltage),
                    stringResource(R.string.cbt_minmax, couiHistoryNumber(voltages.min(), 1),
                        couiHistoryNumber(voltages.max(), 1)), "V", Modifier.fillMaxWidth())
                if (temps.isNotEmpty()) BatteryStat(stringResource(R.string.cb_temperature),
                    stringResource(R.string.cbt_minmax, couiHistoryNumber(temps.min(), 1),
                        couiHistoryNumber(temps.max(), 1)), "℃", Modifier.fillMaxWidth())
            }
        }
    }
}
