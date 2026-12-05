package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidDeviceGaugePage(state: AppState?, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val unknown = stringResource(Res.string.device_parity_cg_unknown)
    CouiPage(title = stringResource(Res.string.device_parity_cg_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        actions = { IconButton(onClick = { onOpen("gauge_settings") }) {
            Icon(CouiMaterialSymbols.Settings, stringResource(Res.string.device_parity_cg_settings), Modifier.size(22.dp))
        } }, topBarContainer = { topBar ->
            Column {
                topBar()
                TopTips(text = stringResource(Res.string.device_parity_unavailable), visible = true,
                    actionText = stringResource(Res.string.device_parity_cg_connect), onAction = feedback.unavailable,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            }
        }) {
        item("speed") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state?.vehicle?.name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.device_parity_cg_vehicle),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    DeviceGaugeSpeedDial(unknown)
                    Text(stringResource(Res.string.device_parity_cg_speed_vehicle), style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
        item("metrics") {
            val labels = listOf(stringResource(Res.string.device_parity_cg_soc), stringResource(Res.string.device_parity_cg_temperature),
                stringResource(Res.string.device_parity_cg_mode), stringResource(Res.string.device_parity_cg_voltage),
                stringResource(Res.string.device_parity_cg_current_calculated), stringResource(Res.string.device_parity_cg_power_calculated))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(8.dp)) {
                    labels.chunked(3).forEach { row -> Row(Modifier.fillMaxWidth()) {
                        row.forEach { label -> DeviceGaugeTile(label, unknown, Modifier.weight(1f)) }
                    } }
                }
            }
        }
        item("tires") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(8.dp)) {
                    DeviceGaugeTile(stringResource(Res.string.device_parity_cg_tire_front), unknown, Modifier.weight(1f))
                    DeviceGaugeTile(stringResource(Res.string.device_parity_cg_tire_rear), unknown, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun DeviceGaugeSpeedDial(value: String) {
    val track = COUITheme.colorScheme.labelTertiary.copy(alpha = 0.18f)
    val active = COUITheme.colorScheme.primary
    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(216.dp)) {
            val inset = 10.dp.toPx()
            drawArc(track, 150f, 240f, false, Offset(inset, inset),
                Size(size.width - 2 * inset, size.height - 2 * inset), style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = COUITheme.textStyles.bodyM.copy(fontSize = 72.sp, lineHeight = 82.sp, fontWeight = FontWeight.Medium), color = active)
            Text(stringResource(Res.string.device_parity_cg_speed_unit), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
        }
    }
}

@Composable
private fun DeviceGaugeTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.heightIn(min = 88.dp).padding(horizontal = 4.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(value, style = COUITheme.textStyles.bodyM.copy(fontSize = 22.sp, fontWeight = FontWeight.Medium),
            color = COUITheme.colorScheme.labelPrimary, textAlign = TextAlign.Center)
        Text(label, Modifier.padding(top = 4.dp), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun AndroidDeviceGaugeSettingsPage(onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    var formulaShown by remember { mutableStateOf(false) }
    var formula by remember { mutableStateOf(AndroidDeviceGaugeFormula.DEFAULT_POWER_FORMULA) }
    val validFormula = remember(formula) { AndroidDeviceGaugeFormula.isValidFormula(formula) }
    CouiPage(title = stringResource(Res.string.device_parity_cgs_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(show = formulaShown, title = stringResource(Res.string.device_parity_cgs_power_formula),
                summary = (if (validFormula) "" else stringResource(Res.string.device_parity_cgs_formula_error) + "\n") +
                    stringResource(Res.string.device_parity_cgs_formula_summary) + "\n" + stringResource(Res.string.device_parity_cgs_current_summary),
                onDismissRequest = { formulaShown = false }, customContent = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        InputPreference(value = formula, onValueChange = { formula = it.take(AndroidDeviceGaugeFormula.MAX_FORMULA_LENGTH) },
                            title = stringResource(Res.string.device_parity_cgs_power_formula), hint = AndroidDeviceGaugeFormula.DEFAULT_POWER_FORMULA, maxCount = AndroidDeviceGaugeFormula.MAX_FORMULA_LENGTH)
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_cancel)) { formulaShown = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cgs_formula_save), enabled = validFormula, recommended = true) {
                        formulaShown = false; feedback.unavailable()
                    })
            }
        }) {
        item("speed") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cgs_speed_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { SwitchPreference(title = stringResource(Res.string.device_parity_cgs_gps_above_45),
                    summary = stringResource(Res.string.device_parity_cgs_gps_summary), checked = false,
                    onCheckedChange = { feedback.unavailable() }) } }
            }
        }
        item("power") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cgs_power_category))
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { ArrowPreference(title = stringResource(Res.string.device_parity_cgs_power_formula),
                    onClick = { formula = AndroidDeviceGaugeFormula.DEFAULT_POWER_FORMULA; formulaShown = true }) } }
            }
        }
        item("external") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { ArrowPreference(title = stringResource(Res.string.device_parity_cgs_external_devices),
                    summary = stringResource(Res.string.device_parity_cgs_external_summary), onClick = { onOpen("external_devices") }) } }
            }
        }
    }
}
