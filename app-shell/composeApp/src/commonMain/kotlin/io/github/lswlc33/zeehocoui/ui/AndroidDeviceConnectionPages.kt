package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@Composable
internal fun AndroidDeviceControllerPage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    var voltage by remember { mutableIntStateOf(0) }
    var current by remember { mutableIntStateOf(8) }
    val factory = stringResource(Res.string.device_parity_cvs_ae4_factory)
    val voltageLabels = CouiVehicleSettingPolicy.ae4VoltageOptions.map { "$it V" }
    val currentLabels = CouiVehicleSettingPolicy.ae4CurrentOptions.map { it?.let { value -> "$value A" } ?: factory }
    CouiPage(title = stringResource(Res.string.device_parity_cc_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar) {
        item("connection") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = state?.vehicle?.name?.takeIf { it.isNotBlank() }
                        ?: stringResource(Res.string.device_parity_ciu_no_vehicle),
                        summary = stringResource(Res.string.device_parity_unavailable)) }
                    item { Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.End) {
                        Button(onClick = feedback.unavailable, minWidth = 0.dp, minHeight = 32.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp), materialBackdrop = false) {
                            Text(stringResource(Res.string.device_parity_cc_retry), style = COUITheme.textStyles.bodyS)
                        }
                    } }
                }
            }
        }
        item("settings") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { SliderPreference(value = voltage.toFloat(), onValueChange = { voltage = it.roundToInt().coerceIn(0, 2) },
                        title = stringResource(Res.string.device_parity_cvs_ae4_voltage), summary = stringResource(Res.string.device_parity_cc_voltage_steps),
                        valueRange = 0f..2f, steps = 1,
                        endActions = { Text(voltageLabels[voltage], style = COUITheme.textStyles.headlineXS, color = COUITheme.colorScheme.primary) }) }
                    item { SliderPreference(value = current.toFloat(), onValueChange = { current = it.roundToInt().coerceIn(0, 8) },
                        title = stringResource(Res.string.device_parity_cvs_ae4_current), summary = stringResource(Res.string.device_parity_cc_current_steps),
                        valueRange = 0f..8f, steps = 7,
                        endActions = { Text(currentLabels[current], style = COUITheme.textStyles.headlineXS, color = COUITheme.colorScheme.primary) }) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = feedback.unavailable, modifier = Modifier.weight(1f), minWidth = 0.dp, minHeight = 48.dp,
                    colors = ButtonDefaults.buttonColors(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cc_nitro_preset)) }
                Button(onClick = feedback.unavailable, modifier = Modifier.weight(1f), minWidth = 0.dp, minHeight = 48.dp,
                    colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cc_save)) }
            }
        }
        item("draft_hint") { Text(stringResource(Res.string.device_parity_cc_not_readings),
            Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary) }
    }
}

@Composable
internal fun AndroidDeviceExternalPage(onBack: () -> Unit, modifier: Modifier = Modifier) {
    AndroidDeviceExternalContent(onBack, modifier, AndroidDeviceExternalSnapshot())
}

@Composable
internal fun AndroidDeviceInductivePage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    CouiPage(title = stringResource(Res.string.device_parity_ciu_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        bottomBar = {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 16.dp)) {
                Button(onClick = feedback.unavailable, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_ciu_pair_step_pair)) }
            }
        }) {
        item("vehicle") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu_vehicle_label),
                        summary = state?.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.device_parity_ciu_no_vehicle)) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_ciu_version_label),
                        summary = stringResource(Res.string.device_parity_ciu_status_unknown)) }
                }
            }
        }
    }
}
