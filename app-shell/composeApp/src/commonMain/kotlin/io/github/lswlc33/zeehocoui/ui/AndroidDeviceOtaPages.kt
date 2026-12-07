package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

private data class DeviceMeterWarnPalette(val container: Color, val stroke: Color, val icon: Color, val title: Color, val body: Color)
private val DeviceMeterWarnLight = DeviceMeterWarnPalette(Color(0xFFFFF6E5), Color(0xFFF0B429), Color(0xFFB7791F), Color(0xFF8A5A00), Color(0xFF7A5B00))
private val DeviceMeterWarnDark = DeviceMeterWarnPalette(Color(0xFF3F300E), Color(0xFF9E8433), Color(0xFFFFC94D), Color(0xFFFFD149), Color(0xFFE9CD7E))

@Composable
internal fun AndroidDeviceFirmwarePage(onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    CouiPage(title = stringResource(Res.string.device_parity_firmware_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, actions = {
            IconButton(onClick = { onOpen("ota_push") }) {
                Icon(CouiMaterialSymbols.Settings, stringResource(Res.string.device_parity_fwc_advanced), Modifier.size(22.dp))
            }
        }) {
        item("firmware_check_result") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(Res.string.device_parity_fwc_check), summary = stringResource(Res.string.device_parity_firmware_unchecked))
            }
        }
        item("firmware_check_action") {
            Button(onClick = feedback.unavailable, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_fwc_check)) }
        }
    }
}

@Composable
internal fun AndroidDeviceOtaPushPage(onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier = Modifier, state: AppState? = null) {
    val model = androidDeviceMeterModel(state)
    val ownedMeter = androidDeviceOwnedMeter(state)
    if (model in setOf("AE3", "AE3PRO", "AE3I", "AE3IPRO")) {
        AndroidDeviceAe3PackagePage(onBack, modifier, ownedMeter)
        return
    }
    val feedback = rememberDevicePageFeedback()
    var flashAsk by remember { mutableStateOf(false) }
    CouiPage(title = stringResource(Res.string.device_parity_cmota_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = flashAsk, title = stringResource(Res.string.device_parity_cmota_flash),
                summary = stringResource(Res.string.device_parity_cmota_confirm_flash), onDismissRequest = { flashAsk = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { flashAsk = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cmota_start), recommended = true) {
                        flashAsk = false; feedback.unavailable()
                    })
            }
        }, actions = {
            IconButton(onClick = { onOpen("ota_settings") }) {
                Icon(CouiMaterialSymbols.Settings, stringResource(Res.string.device_parity_cmota_settings), Modifier.size(22.dp))
            }
        }) {
        item("warn") {
            val warn = if (COUITheme.colorScheme.isDark) DeviceMeterWarnDark else DeviceMeterWarnLight
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                .background(warn.container, RoundedCornerShape(22.dp))
                .border(1.dp, warn.stroke, RoundedCornerShape(22.dp)).padding(14.dp)) {
                Row {
                    Text("⚠", color = warn.icon, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(stringResource(Res.string.device_parity_cmota_warn_title), color = warn.title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(Res.string.device_parity_cmota_warn_lines), color = warn.body, fontSize = 12.sp, style = COUITheme.textStyles.bodyS)
                    }
                }
            }
        }
        item("pack") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_pack))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(Res.string.device_parity_unknown), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = feedback.unavailable, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cmota_pick)) }
                }
            }
        }
        item("link") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_link))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item { Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = feedback.unavailable, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
                            Text(stringResource(Res.string.device_parity_cmota_scan))
                        }
                        Button(onClick = feedback.unavailable, modifier = Modifier.weight(1f), materialBackdrop = false) {
                            Text(stringResource(Res.string.device_parity_cmota_stop_connect))
                        }
                    } }
                    item { Text(stringResource(Res.string.device_parity_cmota_peer_none), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary) }
                }
            }
        }
        item("carinfo") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_carinfo))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    DeviceOtaInfoRow(stringResource(Res.string.device_parity_cmota_device))
                    DeviceOtaInfoRow(stringResource(Res.string.device_parity_cmota_owner_addr))
                    DeviceOtaInfoRow(stringResource(Res.string.device_parity_cmota_role))
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(Res.string.device_parity_cmota_link_none), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
        item("flash") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_flash))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(Res.string.device_parity_cmota_ready), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = 0f, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(4.dp))
                    Text("0%", style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { flashAsk = true }, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cmota_flash)) }
                }
            }
        }
        if (ownedMeter && model == "AE5I") item("meter_controls") {
            AndroidDeviceMeterControls(onUnavailable = feedback.unavailable)
            Button(onClick = feedback.unavailable, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 12.dp),
                materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cmota_phone_ota)) }
        }
        item("log") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_log))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(Res.string.device_parity_cmota_log), style = COUITheme.textStyles.bodyM)
                        Button(onClick = feedback.unavailable, minWidth = 0.dp, materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cmota_copy)) }
                    }
                    Box(Modifier.fillMaxWidth().height(240.dp).padding(12.dp)) {
                        Text(stringResource(Res.string.device_parity_unknown), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceOtaInfoRow(title: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, Modifier.width(110.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        Text(stringResource(Res.string.device_parity_unknown), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelPrimary)
    }
}

@Composable
private fun AndroidDeviceAe3PackagePage(onBack: () -> Unit, modifier: Modifier = Modifier, ownedMeter: Boolean = false) {
    val feedback = rememberDevicePageFeedback()
    CouiPage(title = stringResource(Res.string.device_parity_cmota_ae3_title), onBack = onBack,
        modifier = modifier, snackbarHostState = feedback.snackbar) {
        item("package") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item { BasicComponent(summary = stringResource(Res.string.device_parity_cmota_ae3_hint)) }
                    item { ArrowPreference(title = stringResource(Res.string.device_parity_cmota_pick), onClick = feedback.unavailable) }
                }
            }
        }
        if (ownedMeter) item("meter_audio") { AndroidDeviceMeterControls(onUnavailable = feedback.unavailable, audioOnly = true) }
    }
}

@Composable
internal fun AndroidDeviceOtaSettingsPage(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    CouiPage(title = stringResource(Res.string.device_parity_cmota_settings), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar) {
        item("switches") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cmota_settings))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { SwitchPreference(title = stringResource(Res.string.device_parity_cmota_push_only),
                    summary = stringResource(Res.string.device_parity_cmota_push_only_hint), checked = false,
                    onCheckedChange = { feedback.unavailable() }) } }
            }
        }
    }
}
