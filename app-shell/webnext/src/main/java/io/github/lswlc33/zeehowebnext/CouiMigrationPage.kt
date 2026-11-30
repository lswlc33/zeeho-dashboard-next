package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-selected file → full preflight → explicit confirmation → journalled local import. */
@Composable
fun CouiMigrationPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<CouiMigrationPlan?>(null) }
    var accountEpoch by remember { mutableStateOf(0L) }
    var vehicleEpoch by remember { mutableStateOf(0L) }
    fun discard() { pending?.close(); pending = null }
    DisposableEffect(Unit) { onDispose { if (!busy) pending?.close() } }
    BackHandler(enabled = busy) { }
    fun failure(error: Exception) {
        val id = when ((error as? CouiMigrationFailure)?.reason ?: error.message.orEmpty()) {
            "SOURCE_LIMIT", "MIGRATION_HISTORY_LIMIT", "MIGRATION_ARCHIVE_LIMIT" -> R.string.cm_limit
            "ACCOUNT_LIMIT" -> R.string.cm_account_limit
            "ACCOUNT_CONFLICT" -> R.string.cm_account_conflict
            "RECOVERY_REQUIRED" -> R.string.cm_recovery_required
            "MIGRATION_IDENTITY_CHANGED" -> R.string.cm_identity_changed
            "MIGRATION_HISTORY_ENCRYPTED" -> R.string.cm_encrypted
            "WRITE_FAILED" -> R.string.cm_write_failed
            "BACKUP_INVALID" -> R.string.cm_backup_invalid
            else -> R.string.cm_source_invalid
        }
        status = context.getString(id)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            discard(); busy = true; status = context.getString(R.string.cm_checking)
            val identity = repository.state.value
            accountEpoch = identity.accountEpoch; vehicleEpoch = identity.vehicleEpoch
            scope.launch {
                var plan: CouiMigrationPlan? = null
                try {
                    withContext(Dispatchers.IO) { plan = CouiMigrationStore.backupPlan(context, uri) }
                    if (repository.state.value.accountEpoch != accountEpoch || repository.state.value.vehicleEpoch != vehicleEpoch)
                        throw CouiMigrationFailure("MIGRATION_IDENTITY_CHANGED")
                    pending = plan; plan = null; status = context.getString(R.string.cm_checked)
                } catch (error: Exception) { plan?.close(); failure(error) }
                finally { busy = false }
            }
        }
    }
    CouiPage(title = stringResource(R.string.cm_title), modifier = modifier, onBack = { if (!busy) { discard(); onBack() } }) {
        item(key = "migration_guide") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(R.string.cm_prepare_title), summary = stringResource(R.string.cm_scope)) }
                    item { ArrowPreference(title = stringResource(R.string.cm_backup_pick), summary = stringResource(R.string.cm_backup_scope), enabled = !busy,
                        onClick = { picker.launch(arrayOf("application/zip", "application/json", "application/octet-stream", "text/plain")) }) }
                }
            }
        }
        pending?.let { plan -> item(key = "migration_preview") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(R.string.cm_preview_title), summary = if (plan.accountOnly)
                        context.getString(R.string.cm_accounts_only, plan.accounts.size) else plan.preview.let { p ->
                        context.getString(R.string.cm_preview_counts, plan.accounts.size, p.samples, p.charges, p.rides, p.images, p.settings, p.retained, p.inductive) }) }
                    if (!plan.accountOnly) item { BasicComponent(summary = plan.preview.let { p ->
                        context.getString(R.string.cm_material_counts, p.materials, p.retainedStyles, p.retainedUploads) }) }
                    item { BasicComponent(title = stringResource(R.string.cm_rebind_title), summary = stringResource(R.string.cm_rebind_scope)) }
                    item { BasicComponent(summary = stringResource(R.string.cm_merge_policy)) }
                    item {
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = { discard(); status = "" }, enabled = !busy,
                                modifier = Modifier.weight(1f), minWidth = 0.dp,
                                colors = ButtonDefaults.buttonColors()) { Text(stringResource(R.string.cm_import_cancel)) }
                            LoadingButton(text = stringResource(R.string.cm_import_confirm), enabled = !busy, isLoading = busy,
                                modifier = Modifier.weight(1f), minWidth = 0.dp,
                                colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                                    if (!busy) { busy = true; status = context.getString(R.string.cm_working)
                                        scope.launch { withContext(NonCancellable) {
                                            try { val report = repository.importMigration(plan, accountEpoch, vehicleEpoch)
                                                status = context.getString(R.string.cm_success, report.accounts, report.samples, report.charges, report.settings, report.rides, report.images) +
                                                    if (plan.accountOnly) "" else "\n" + context.getString(R.string.cm_material_counts, report.materials, report.retainedStyles, report.retainedUploads)
                                            } catch (error: Exception) { failure(error) }
                                            finally { plan.close(); pending = null; busy = false }
                                        } }
                                    }
                                })
                        }
                    }
                }
            }
        } }
        if (status.isNotEmpty()) item(key = "migration_status") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { BasicComponent(title = stringResource(R.string.cm_migration_status), summary = status) } }
            }
        }
    }
}
