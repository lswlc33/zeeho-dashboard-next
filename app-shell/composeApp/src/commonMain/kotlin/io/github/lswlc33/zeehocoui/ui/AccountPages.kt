package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.PlatformFileExchange
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AccountsPage(repository: AppRepository, state: AppState, files: PlatformFileExchange, onBack: () -> Unit, onAdd: () -> Unit) {
    val task = rememberUiTask()
    var pendingImport by remember { mutableStateOf<AppImportPreview?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    LaunchedEffect(state.accountEpoch) { pendingImport = null }
    CouiPage(
        title = stringResource(Res.string.ios_accounts),
        onBack = onBack,
        overlays = {
            val preview = pendingImport
            CouiOverlayDialog(
                show = preview != null,
                title = stringResource(Res.string.ios_import_review),
                summary = stringResource(Res.string.ios_import_review_body, preview?.accountCount ?: 0),
                onDismissRequest = { pendingImport = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { pendingImport = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm), recommended = true) {
                        val ticket = pendingImport ?: return@DialogButtonBarAction
                        pendingImport = null
                        task.run { repository.confirmImport(ticket.ticketId) }
                    },
                )
            }
            CouiOverlayDialog(
                show = removing != null,
                title = stringResource(Res.string.ios_remove_review),
                summary = stringResource(Res.string.ios_remove_review_body),
                onDismissRequest = { removing = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { removing = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm)) {
                        val id = removing ?: return@DialogButtonBarAction
                        removing = null
                        task.run { repository.removeAccount(id) }
                    },
                )
            }
            CouiOverlayDialog(
                show = exporting,
                title = stringResource(Res.string.ios_export_review),
                summary = stringResource(Res.string.ios_export_review_body),
                onDismissRequest = { exporting = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { exporting = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm)) {
                        exporting = false
                        task.run { files.exportJson("zeeho-accounts.json", repository.exportAccounts()) }
                    },
                )
            }
        },
    ) {
        item { OperationNotice(task.error.ifBlank { state.error }) }
        state.accounts.forEach { account ->
            item(key = account.id) {
                RowsCard {
                    item {
                        BasicComponent(
                            title = accountLabel(state.accounts, account.id),
                            summary = if (account.id == state.currentAccountId) stringResource(Res.string.ios_selected) else "",
                            enabled = !task.busy,
                            onClick = { task.run { repository.selectAccount(account.id) } },
                        )
                    }
                    item { BasicComponent(title = stringResource(Res.string.ios_remove_account), enabled = !task.busy, onClick = { removing = account.id }) }
                }
            }
        }
        item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.ios_add_account), enabled = !task.busy && state.accountsLoaded, onClick = onAdd) }
                item {
                    BasicComponent(
                        title = stringResource(Res.string.ios_import_accounts),
                        summary = stringResource(Res.string.ios_import_hint),
                        enabled = !task.busy && state.accountsLoaded,
                        onClick = { task.run { files.importJson()?.let { pendingImport = repository.importAccounts(it) } } },
                    )
                }
                item { BasicComponent(title = stringResource(Res.string.ios_export_accounts), enabled = !task.busy && state.accounts.isNotEmpty(), onClick = { exporting = true }) }
                item { BasicComponent(title = stringResource(Res.string.ios_token_login_only)) }
            }
        }
        if (task.busy) item {
            LoadingButton(
                text = stringResource(Res.string.ios_cancel_work), isLoading = false,
                loadingText = stringResource(Res.string.ios_cancel_work), enabled = true, onClick = task::cancel,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

@Composable
internal fun AddTokenPage(repository: AppRepository, onBack: () -> Unit) {
    var token by remember { mutableStateOf("") }
    val task = rememberUiTask()
    CouiPage(title = stringResource(Res.string.ios_add_account), onBack = { token = ""; onBack() }) {
        item { OperationNotice(task.error) }
        item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.ios_token_title), summary = stringResource(Res.string.ios_token_hint)) }
            }
        }
        item {
            InputView(
                value = token, onValueChange = { token = it },
                title = stringResource(Res.string.ios_token_title), label = stringResource(Res.string.ios_token_placeholder),
                enabled = !task.busy, maxCount = 16_384, showPasswordToggle = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        item {
            LoadingButton(
                text = stringResource(Res.string.ios_verify_save), isLoading = task.busy,
                loadingText = stringResource(Res.string.ios_working), enabled = token.isNotBlank(),
                onClick = { task.run { repository.addToken(token); token = ""; onBack() } },
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}
