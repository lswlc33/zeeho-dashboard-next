package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Messages
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

/** Preserve the Android status → blindbox → tasks → action → log ordering, with no fabricated tasks. */
@Composable
internal fun AndroidSystemTasksPage(state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    var quick by remember(state.accountEpoch) { mutableStateOf(false) }
    var sign by remember(state.accountEpoch) { mutableStateOf(false) }
    var content by remember(state.accountEpoch) { mutableStateOf("") }
    val unknown = stringResource(Res.string.asp_cat_task_unknown)
    CouiPage(title = stringResource(Res.string.asp_cat_task_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, onRefresh = feedback.unavailable, actions = {
            IconButton(onClick = { onOpen("automation") }) { Icon(COUIIcons.Settings, stringResource(Res.string.asp_me_bg_tasks)) }
            IconButton(onClick = { onOpen("notifications") }) { Icon(COUIIcons.Messages, stringResource(Res.string.asp_me_bg_notify)) }
        }, overlays = {
            CouiOverlayDialog(show = sign, title = stringResource(Res.string.asp_ctp_sign),
                summary = stringResource(Res.string.asp_cat_task_signin_confirm), onDismissRequest = { sign = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel), onClick = { sign = false }),
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), onClick = { sign = false; feedback.unavailable() }))
            }
            CouiOverlayDialog(show = quick, title = stringResource(Res.string.asp_cat_task_quick),
                summary = stringResource(Res.string.asp_cat_task_quick_confirm), onDismissRequest = { quick = false }, customContent = {
                    InputPreference(value = content, onValueChange = { content = it.take(2000) },
                        title = stringResource(Res.string.asp_cat_task_content_optional), hint = stringResource(Res.string.asp_cat_task_default_post),
                        maxCount = 2000, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel), onClick = { quick = false }),
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), onClick = { quick = false; feedback.unavailable() }))
            }
        }) {
        if (state.accounts.isNotEmpty()) item("accounts") {
            ChipTabRow(tabs = state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } },
                selectedTabIndex = state.accounts.indexOfFirst { it.id == state.currentAccountId }.coerceAtLeast(0),
                onTabSelected = { feedback.unavailable() }, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp))
        }
        item("signin") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(Res.string.asp_cat_task_sign_status), style = COUITheme.textStyles.headlineS)
                            Spacer(Modifier.width(8.dp))
                            Text(if (state.account == null) stringResource(Res.string.asp_cat_task_none_short) else unknown,
                                style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(Res.string.asp_cat_task_continue, unknown), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(Res.string.asp_cat_task_integral, unknown), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    }
                    Spacer(Modifier.width(12.dp))
                    LoadingButton(text = stringResource(Res.string.asp_ctp_sign), onClick = { sign = true }, isLoading = false,
                        colors = ButtonDefaults.textButtonColorsPrimary(), minWidth = ButtonDefaults.MinWidthSmall,
                        minHeight = ButtonDefaults.MinHeightSmall, insideMargin = ButtonDefaults.InsideMarginSmall, textStyle = ButtonDefaults.textStyleSmall())
                }
            }
        }
        item("blindbox") {
            PreferenceCategory(title = stringResource(Res.string.asp_cat_task_blind_title))
            AndroidSystemCard { item { BasicComponent(title = stringResource(Res.string.asp_cat_task_blind_unknown), summary = stringResource(Res.string.asp_cat_task_blind_unknown_hint)) } }
        }
        item("tasks_empty") {
            PreferenceCategory(title = stringResource(Res.string.asp_cat_task_list))
            EmptyState(title = stringResource(Res.string.asp_cat_task_empty), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
        item("log") {
            LoadingButton(text = stringResource(Res.string.asp_cat_task_quick), onClick = { quick = true }, isLoading = false,
                colors = ButtonDefaults.textButtonColorsPrimary(), materialBackdrop = false,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp))
            PreferenceCategory(title = stringResource(Res.string.asp_cat_task_log_title))
            AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cat_task_log_empty)) } }
        }
    }
}

/** Same numbered four-step wizard as CouiCapturePage. Text stays local; importing is unavailable. */
@Composable
internal fun AndroidSystemCapturePage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    var pasted by remember(state.accountEpoch) { mutableStateOf("") }
    var diagnostics by remember { mutableStateOf(false) }
    CouiPage(title = stringResource(Res.string.asp_ccap_title), modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(show = diagnostics, title = stringResource(Res.string.asp_ccap_diag),
                summary = stringResource(Res.string.asp_ccap_diag_empty), onDismissRequest = { diagnostics = false }, customContent = {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.End) {
                        Button(onClick = feedback.unavailable) { Text(stringResource(Res.string.asp_ccap_diag_clear)) }
                    }
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel), onClick = { diagnostics = false }),
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_ccap_diag_copy), onClick = feedback.unavailable))
            }
        }) {
        item("intro") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Text(stringResource(Res.string.asp_ccap_intro), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(16.dp))
            }
        }
        item("step1") {
            AndroidCaptureStep(1, stringResource(Res.string.asp_ccap_step1_title)) {
                LoadingButton(text = stringResource(Res.string.asp_ccap_open_app), isLoading = false, onClick = feedback.unavailable, modifier = Modifier.fillMaxWidth())
            }
        }
        item("step2") {
            AndroidCaptureStep(2, stringResource(Res.string.asp_ccap_step2_title), stringResource(Res.string.asp_ccap_step2_hint), stringResource(Res.string.asp_unknown)) {
                LoadingButton(text = stringResource(Res.string.asp_ccap_btn_start_vpn), isLoading = false,
                    colors = ButtonDefaults.textButtonColorsPrimary(), onClick = feedback.unavailable, modifier = Modifier.fillMaxWidth())
            }
        }
        item("step3") {
            AndroidCaptureStep(3, stringResource(Res.string.asp_ccap_step3_title), stringResource(Res.string.asp_ccap_step3_hint)) {
                InputView(value = pasted, onValueChange = { pasted = it }, title = stringResource(Res.string.asp_ccap_paste_title),
                    label = stringResource(Res.string.asp_ccap_paste_placeholder), singleLine = false, maxLines = 4, showClearButton = true)
                Text(stringResource(if (pasted.isBlank()) Res.string.asp_ccap_parse_idle else Res.string.asp_capture_local_input),
                    style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(top = 8.dp))
            }
        }
        item("step4") {
            AndroidCaptureStep(4, stringResource(Res.string.asp_ccap_step4_title), stringResource(Res.string.asp_ccap_step4_hint)) {
                LoadingButton(text = stringResource(Res.string.asp_ccap_confirm), isLoading = false,
                    colors = ButtonDefaults.textButtonColorsPrimary(), onClick = feedback.unavailable, modifier = Modifier.fillMaxWidth())
            }
        }
        item("how") {
            AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_ccap_how_title), summary = stringResource(Res.string.asp_ccap_how_body)) }
                item { BasicComponent(title = stringResource(Res.string.asp_ccap_vpn_settings), summary = stringResource(Res.string.asp_ccap_vpn_settings_hint), onClick = feedback.unavailable) }
            }
        }
        item("diag") {
            AndroidSystemCard { item { BasicComponent(title = stringResource(Res.string.asp_ccap_diag_view), summary = stringResource(Res.string.asp_ccap_diag_hint), onClick = { diagnostics = true }) } }
        }
    }
}

@Composable
private fun AndroidCaptureStep(index: Int, title: String, hint: String? = null, badge: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(COUITheme.colorScheme.containerThemeHalftone), contentAlignment = Alignment.Center) {
                    Text(index.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelPrimary)
                }
                Text(title, style = COUITheme.textStyles.headlineS, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (badge != null) Text(badge, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.clip(CircleShape).background(COUITheme.colorScheme.container8).padding(horizontal = 8.dp, vertical = 3.dp))
            }
            if (hint != null) Text(hint, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            content()
        }
    }
}
