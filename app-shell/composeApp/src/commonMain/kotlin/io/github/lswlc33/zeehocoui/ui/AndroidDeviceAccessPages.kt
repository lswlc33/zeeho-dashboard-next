package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidDeviceSharePage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val rows = androidDeviceShares(state)
    var editor by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<AndroidDeviceShareRow?>(null) }
    var cancel by remember { mutableStateOf<AndroidDeviceShareRow?>(null) }
    var phone by remember { mutableStateOf("") }
    var positioning by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    fun openEditor(row: AndroidDeviceShareRow?) {
        edit = row; phone = row?.phone.orEmpty()
        positioning = row?.positioning ?: false; history = row?.rideHistory ?: false; editor = true
    }
    CouiPage(title = stringResource(Res.string.device_parity_cap_share_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(show = editor, title = stringResource(if (edit == null) Res.string.device_parity_cap_share_add else Res.string.device_parity_cap_share_permissions),
                onDismissRequest = { editor = false }, customContent = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item { if (edit == null) InputPreference(value = phone, onValueChange = { phone = it.filter { char -> char in '0'..'9' }.take(11) },
                                title = stringResource(Res.string.device_parity_cap_phone), hint = stringResource(Res.string.device_parity_cap_phone_hint),
                                maxCount = 11, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                            else BasicComponent(title = androidDeviceMaskPhone(phone)) }
                            item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_positioning), checked = positioning,
                                onCheckedChange = { positioning = it }) }
                            item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_ride_history), checked = history,
                                onCheckedChange = { history = it }) }
                        }
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { editor = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm),
                        enabled = phone.matches(Regex("[0-9]{11}")), recommended = true) {
                        editor = false; feedback.unavailable()
                    })
            }
            CouiOverlayDialog(show = cancel != null, title = stringResource(Res.string.device_parity_cap_share_cancel),
                summary = stringResource(Res.string.device_parity_cap_share_cancel_confirm, androidDeviceMaskPhone(cancel?.phone.orEmpty())),
                onDismissRequest = { cancel = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_keep)) { cancel = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_share_cancel), recommended = true) {
                        cancel = null; feedback.unavailable()
                    })
            }
        }) {
        item("share_actions") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_share_add), onClick = { openEditor(null) }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_refresh), onClick = feedback.unavailable) }
                }
            }
        }
        item("share_header") { PreferenceCategory(title = stringResource(Res.string.device_parity_cap_share_list)) }
        if (rows.isNullOrEmpty()) item("share_empty") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(when {
                    state?.vehicle == null -> Res.string.device_parity_cap_choose_vehicle
                    rows == null -> Res.string.device_parity_list_unread
                    else -> Res.string.device_parity_cap_share_empty
                }), summary = if (rows == null) stringResource(Res.string.device_parity_unavailable) else null)
            }
        }
        rows.orEmpty().forEachIndexed { index, row -> item("share_$index") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = row.name.ifBlank { stringResource(Res.string.device_parity_cap_share_user) },
                        summary = androidDeviceMaskPhone(row.phone), startAction = {
                            Box(Modifier.size(40.dp).clip(CircleShape).background(COUITheme.colorScheme.container8), contentAlignment = Alignment.Center) {
                                Icon(COUIIcons.Contacts, null, Modifier.size(22.dp), tint = COUITheme.colorScheme.labelSecondary)
                            }
                        }, enabled = row.id.isNotBlank(), onClick = { openEditor(row) }) }
                    item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_positioning), checked = row.positioning,
                        enabled = row.id.isNotBlank(), onCheckedChange = { value -> openEditor(row); positioning = value }) }
                    item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_ride_history), checked = row.rideHistory,
                        enabled = row.id.isNotBlank(), onCheckedChange = { value -> openEditor(row); history = value }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_share_cancel),
                        enabled = row.phone.isNotBlank() && row.userId.isNotBlank(), onClick = { cancel = row }) }
                }
            }
        } }
    }
}

@Composable
internal fun AndroidDeviceNfcPage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val rows = androidDeviceNfcKeys(state)
    var confirmLearn by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<AndroidDeviceNfcRow?>(null) }
    var remove by remember { mutableStateOf<AndroidDeviceNfcRow?>(null) }
    var draft by remember { mutableStateOf("") }
    CouiPage(title = stringResource(Res.string.device_parity_cap_nfc_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(show = confirmLearn, title = stringResource(Res.string.device_parity_cap_nfc_add),
                summary = stringResource(Res.string.device_parity_cap_learn_confirm), onDismissRequest = { confirmLearn = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { confirmLearn = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_start), recommended = true) {
                        confirmLearn = false; feedback.unavailable()
                    })
            }
            CouiOverlayDialog(show = rename != null, title = stringResource(Res.string.device_parity_cap_nfc_rename),
                onDismissRequest = { rename = null }, customContent = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        InputPreference(value = draft, onValueChange = { draft = it.take(20) },
                            title = stringResource(Res.string.device_parity_cap_nfc_name), maxCount = 20)
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { rename = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), enabled = draft.trim().isNotEmpty(), recommended = true) {
                        rename = null; feedback.unavailable()
                    })
            }
            CouiOverlayDialog(show = remove != null, title = stringResource(Res.string.device_parity_cap_nfc_delete),
                summary = stringResource(Res.string.device_parity_cap_nfc_delete_confirm, remove?.name.orEmpty()), onDismissRequest = { remove = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_keep)) { remove = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_nfc_delete), recommended = true) {
                        remove = null; feedback.unavailable()
                    })
            }
        }) {
        item("nfc_actions") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_nfc_add), onClick = { confirmLearn = true }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_refresh), onClick = feedback.unavailable) }
                }
            }
        }
        item("nfc_header") { PreferenceCategory(title = stringResource(Res.string.device_parity_cap_nfc_list)) }
        if (rows.isNullOrEmpty()) item("nfc_empty") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                BasicComponent(title = stringResource(when {
                    state?.vehicle == null -> Res.string.device_parity_cap_choose_vehicle
                    rows == null -> Res.string.device_parity_list_unread
                    else -> Res.string.device_parity_cap_nfc_empty
                }), summary = if (rows == null) stringResource(Res.string.device_parity_unavailable) else null)
            }
        }
        rows.orEmpty().forEachIndexed { index, row -> item("nfc_$index") {
            Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = row.name.ifBlank { stringResource(Res.string.device_parity_cap_nfc_default_name, row.slot) },
                        summary = stringResource(Res.string.device_parity_cap_nfc_slot, row.slot), enabled = row.id.isNotBlank(),
                        onClick = { rename = row; draft = row.name }) }
                    if (row.createdAt.isNotBlank()) item { BasicComponent(title = stringResource(Res.string.device_parity_cap_nfc_created), summary = row.createdAt) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_nfc_rename), enabled = row.id.isNotBlank(), onClick = { rename = row; draft = row.name }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_nfc_delete),
                        enabled = row.slot.toIntOrNull()?.let { it > 0 } == true, onClick = { remove = row }) }
                }
            }
        } }
    }
}
