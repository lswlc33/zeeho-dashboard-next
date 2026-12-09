package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.MarkWithDividerPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Android CouiAppSettingsSheet content, promoted to a shared secondary page. */
@Composable
internal fun AndroidSecondaryAppSettingsPage(
    repository: AppRepository,
    state: AppState,
    onBack: (() -> Unit)?,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    bottomBar: @Composable () -> Unit = {},
    onUnsupported: ((String) -> Unit)? = null,
    onCopyToken: ((String) -> Unit)? = null,
    nativeEntries: @Composable () -> Unit = {},
) {
    val task = rememberUiTask()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val host = io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort.current
    var exportLogs by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(Res.string.secondary_unavailable)
    var detailAccountId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    fun unsupported(action: String) {
        if (onUnsupported != null) onUnsupported(action)
        else scope.launch { snackbar.showSnackbar(unavailable) }
    }
    val shown = state.accounts.firstOrNull { it.id == detailAccountId }
    LaunchedEffect(state.accountEpoch) { detailAccountId = null; pendingDelete = null }
    CouiPage(
        title = stringResource(Res.string.secondary_home_topbar_settings),
        modifier = modifier,
        onBack = onBack,
        snackbarHostState = snackbar,
        bottomBar = bottomBar,
        overlays = {
            CouiOverlayDialog(show = exportLogs, title = stringResource(Res.string.sys_panel_export_title),
                summary = stringResource(Res.string.sys_panel_export_body), onDismissRequest = { exportLogs = false }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { exportLogs = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), recommended = true, enabled = !task.busy) {
                        exportLogs = false
                        val identity = io.github.lswlc33.zeehocoui.platform.SystemHostIdentity.capture(state)
                        task.run { host.perform("logs.export", identity) }
                    })
            }
            CouiBottomSheet(
                show = shown != null,
                title = stringResource(Res.string.secondary_home_settings_account_detail),
                onDismiss = { detailAccountId = null },
            ) {
                if (shown != null) {
                    val isCurrent = shown.id == state.currentAccountId
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        CardListGroup {
                            item { BasicComponent(title = stringResource(Res.string.secondary_home_settings_account_name), summary = accountLabel(state.accounts, shown.id)) }
                            item { BasicComponent(
                                title = stringResource(Res.string.secondary_coui_login_credential),
                                summary = stringResource(Res.string.secondary_token_masked),
                                endActions = {
                                    Button(onClick = { if (repository.state.value.accounts.any { it.id == shown.id && it.token == shown.token }) { if (onCopyToken != null) onCopyToken(shown.token) else clipboard.setText(AnnotatedString(shown.token)) } },
                                        colors = ButtonDefaults.buttonColorsPrimary()) {
                                        Text(stringResource(Res.string.secondary_coui_copy_token), style = COUITheme.textStyles.bodyS)
                                    }
                                },
                            ) }
                            item { BasicComponent(
                                title = stringResource(Res.string.secondary_home_settings_login_state),
                                summary = stringResource(if (shown.id in state.failedAccountIds) Res.string.secondary_cvl_token_expired else Res.string.secondary_home_settings_logged_in),
                            ) }
                            item { BasicComponent(
                                title = stringResource(Res.string.secondary_home_settings_vehicles),
                                summary = stringResource(Res.string.secondary_home_settings_vehicle_count, state.vehicles.count { it.ownerAccountId == shown.id }),
                            ) }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { detailAccountId = null; pendingDelete = shown.id }, modifier = Modifier.weight(1f), minHeight = 44.dp,
                            colors = ButtonDefaults.buttonColorsPrimary()) {
                            Text(stringResource(Res.string.secondary_coui_delete), style = COUITheme.textStyles.bodyM)
                        }
                        Button(onClick = { detailAccountId = null; if (!isCurrent) task.run { repository.selectAccount(shown.id) } },
                            enabled = !isCurrent && !task.busy, colors = ButtonDefaults.buttonColorsPrimary(), modifier = Modifier.weight(1f), minHeight = 44.dp) {
                            Text(stringResource(if (isCurrent) Res.string.secondary_coui_selected else Res.string.secondary_coui_select), style = COUITheme.textStyles.bodyM)
                        }
                    }
                }
            }
            CouiOverlayDialog(
                show = pendingDelete != null,
                title = stringResource(Res.string.secondary_coui_remove_account),
                summary = stringResource(Res.string.secondary_coui_account_retention_remove_hint),
                onDismissRequest = { pendingDelete = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { pendingDelete = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.secondary_coui_delete), recommended = true) {
                        val id = pendingDelete
                        pendingDelete = null
                        if (id != null) task.run { repository.removeAccount(id) }
                    },
                )
            }
        },
    ) {
        item { OperationNotice(task.error.ifBlank { state.error }) }
        item(key = "app_settings_accounts") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                CardListGroup {
                    if (state.accounts.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.secondary_home_settings_no_account)) }
                    state.accounts.forEach { account ->
                        item(key = account.id) {
                            val count = state.vehicles.count { it.ownerAccountId == account.id }
                            MarkWithDividerPreference(
                                checked = account.id == state.currentAccountId,
                                onCheckedChange = { if (account.id != state.currentAccountId) task.run { repository.selectAccount(account.id) } },
                                title = accountLabel(state.accounts, account.id),
                                summary = if (account.id in state.failedAccountIds) stringResource(Res.string.secondary_cvl_expired_count, count)
                                    else count.takeIf { it > 0 }?.let { stringResource(Res.string.secondary_home_settings_vehicle_count, it) },
                                onClick = { detailAccountId = account.id },
                            )
                        }
                    }
                }
            }
        }
        item(key = "app_settings_add_account") {
            Button(
                onClick = { onOpen("accounts") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 10.dp),
                minHeight = 48.dp,
                enabled = state.accountsLoaded,
                colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.primary, contentColor = COUITheme.colorScheme.onPrimary),
            ) {
                Text("＋ " + stringResource(Res.string.secondary_home_settings_add_account), style = COUITheme.textStyles.bodyL)
            }
        }
        item(key = "app_settings_preferences") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 16.dp)) {
                CardListGroup {
                    item { VehicleDisplayModePreference(state) }
                    item { ParkingMapProviderPreference { unsupported("map_provider") } }
                    item { ArrowPreference(title = stringResource(Res.string.asp_cm_title), onClick = { onOpen("recovery") }) }
                    item { ArrowPreference(title = stringResource(Res.string.ios_accounts), onClick = { onOpen("account_management") }) }
                    if ("logs" in host.capabilities) item { BasicComponent(title = stringResource(Res.string.asp_cu_export), enabled = !task.busy, onClick = { exportLogs = true }) }
                    item { ArrowPreference(title = stringResource(Res.string.secondary_coui_settings), onClick = { onOpen("catalog") }) }
                }
            }
        }
        item(key = "app_settings_native_entries") { nativeEntries() }
    }
}
