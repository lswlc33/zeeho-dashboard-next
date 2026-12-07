package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal enum class AndroidDeviceExternalFamily(val supportsConnection: Boolean) {
    UNKNOWN(false), ANT(true), YANYANG(true), JBD(true), JIKONG(true), YADI(false), MINGTANG(false),
    LANBAO(true), LUXING(true), XINGHENG(false), ZHIBA(false), SHANCHONG(false), XIAOHA(false),
}
internal data class AndroidDeviceExternalRow(val id: String, val name: String, val family: AndroidDeviceExternalFamily, val rssi: Int? = null)
/** Values can only be supplied by a future identity-scoped hardware read port. */
internal data class AndroidDeviceExternalSnapshot(
    val devices: List<AndroidDeviceExternalRow> = emptyList(), val remembered: AndroidDeviceExternalRow? = null,
    val connected: Boolean = false,
)
internal fun androidDeviceExternalSecretValid(secret: String): Boolean =
    secret.trim().replace(" ", "").let { it.matches(Regex("[0-9]{6}")) || it.matches(Regex("[0-9a-fA-F]{12}")) }

private fun externalFamilyLabel(family: AndroidDeviceExternalFamily): StringResource = when (family) {
    AndroidDeviceExternalFamily.UNKNOWN -> Res.string.device_parity_cext_family_unknown
    AndroidDeviceExternalFamily.ANT -> Res.string.device_parity_cext_family_ant
    AndroidDeviceExternalFamily.YANYANG -> Res.string.device_parity_cext_family_yanyang
    AndroidDeviceExternalFamily.JBD -> Res.string.device_parity_cext_family_jbd
    AndroidDeviceExternalFamily.JIKONG -> Res.string.device_parity_cext_family_jikong
    AndroidDeviceExternalFamily.YADI -> Res.string.device_parity_cext_family_yadi
    AndroidDeviceExternalFamily.MINGTANG -> Res.string.device_parity_cext_family_mingtang
    AndroidDeviceExternalFamily.LANBAO -> Res.string.device_parity_cext_family_lanbao
    AndroidDeviceExternalFamily.LUXING -> Res.string.device_parity_cext_family_luxing
    AndroidDeviceExternalFamily.XINGHENG -> Res.string.device_parity_cext_family_xingheng
    AndroidDeviceExternalFamily.ZHIBA -> Res.string.device_parity_cext_family_zhiba
    AndroidDeviceExternalFamily.SHANCHONG -> Res.string.device_parity_cext_family_shanchong
    AndroidDeviceExternalFamily.XIAOHA -> Res.string.device_parity_cext_family_xiaoha
}

@Composable
internal fun AndroidDeviceExternalContent(onBack: () -> Unit, modifier: Modifier, snapshot: AndroidDeviceExternalSnapshot) {
    val feedback = rememberDevicePageFeedback()
    var candidate by remember(snapshot) { mutableStateOf<AndroidDeviceExternalRow?>(null) }
    var forget by remember(snapshot) { mutableStateOf(false) }
    var family by remember(snapshot) { mutableStateOf(AndroidDeviceExternalFamily.UNKNOWN) }
    var secret by remember(snapshot) { mutableStateOf("") }
    fun dismiss() { candidate = null; secret = "" }
    CouiPage(title = stringResource(Res.string.device_parity_cext_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = candidate != null, title = stringResource(Res.string.device_parity_cext_connect_title),
                summary = candidate?.name?.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) },
                onDismissRequest = ::dismiss, customContent = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_connect_hint)) }
                            item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_cext_family),
                                items = AndroidDeviceExternalFamily.entries.map { stringResource(externalFamilyLabel(it)) },
                                selectedIndex = family.ordinal, onSelectedIndexChange = { index ->
                                    family = AndroidDeviceExternalFamily.entries[index]
                                    secret = if (family == AndroidDeviceExternalFamily.LANBAO) "666666" else ""
                                }) } }
                            if (family == AndroidDeviceExternalFamily.UNKNOWN) item {
                                BasicComponent(summary = stringResource(Res.string.device_parity_cext_select_family))
                            } else if (!family.supportsConnection) item {
                                BasicComponent(summary = stringResource(Res.string.device_parity_cext_identify_only))
                            }
                            if (family == AndroidDeviceExternalFamily.LANBAO) {
                                item { InputPreference(value = secret, onValueChange = { secret = it.take(12) },
                                    title = stringResource(Res.string.device_parity_cext_secret_title), hint = stringResource(Res.string.device_parity_cext_secret_hint),
                                    maxCount = 12, showPasswordToggle = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    visualTransformation = PasswordVisualTransformation(),
                                    errorMessage = if (androidDeviceExternalSecretValid(secret)) "" else stringResource(Res.string.device_parity_cext_secret_invalid)) }
                                item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_secret_note)) }
                            }
                        }
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_cancel)) { dismiss() },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_connect_remember), recommended = true,
                        enabled = candidate?.let { chosen -> snapshot.devices.any { it.id == chosen.id } } == true && family.supportsConnection &&
                            (family != AndroidDeviceExternalFamily.LANBAO || androidDeviceExternalSecretValid(secret))) {
                        dismiss(); feedback.unavailable()
                    })
            }
            CouiOverlayDialog(show = forget && snapshot.remembered != null, title = stringResource(Res.string.device_parity_cext_forget_title),
                summary = stringResource(Res.string.device_parity_cext_forget_body), onDismissRequest = { forget = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_keep)) { forget = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_forget), recommended = true) {
                        forget = false; feedback.unavailable()
                    })
            }
        }) {
        item("remembered") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cext_remembered_title))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                val row = snapshot.remembered
                BasicComponent(title = row?.name?.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) }
                    ?: stringResource(Res.string.device_parity_cext_remembered_empty),
                    summary = row?.let { stringResource(externalFamilyLabel(it.family)) + " · " + it.id + "\n" +
                        stringResource(if (snapshot.connected) Res.string.device_parity_cext_connected else Res.string.device_parity_cext_disconnected) }
                        ?: stringResource(Res.string.device_parity_cext_remembered_hint), endActions = {
                        if (row != null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(text = stringResource(if (snapshot.connected) Res.string.device_parity_cext_disconnect_short else Res.string.device_parity_cext_retry_short), onClick = feedback.unavailable)
                            TextButton(text = stringResource(Res.string.device_parity_cext_forget_short), onClick = { forget = true })
                        }
                    })
            }
        }
        item("scan") {
            PreferenceCategory(title = stringResource(Res.string.device_parity_cext_scan_title))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(Res.string.device_parity_cext_scan_stopped), summary = stringResource(Res.string.device_parity_cext_scan_hint),
                    endActions = { Button(onClick = feedback.unavailable, minWidth = 0.dp, materialBackdrop = false) { Text(stringResource(Res.string.device_parity_cext_start_scan)) } })
            }
        }
        if (snapshot.devices.isEmpty()) item("empty") {
            EmptyState(title = stringResource(Res.string.device_parity_cext_no_devices), modifier = Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 16.dp))
            Text(stringResource(Res.string.device_parity_cext_no_devices_hint), Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        } else item("results") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { snapshot.devices.forEach { row -> item {
                    BasicComponent(title = row.name.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) },
                        summary = stringResource(externalFamilyLabel(row.family)) + "\n" + row.id,
                        endActions = { row.rssi?.let { Text(stringResource(Res.string.device_parity_cext_rssi, it), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary) } },
                        onClick = { candidate = row; family = row.family; secret = if (row.family == AndroidDeviceExternalFamily.LANBAO) "666666" else "" })
                } } }
            }
        }
    }
}
