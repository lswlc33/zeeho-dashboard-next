package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** recovery 路由入口。跨沙箱读取只从用户明确点击的主按钮开始。 */
@Composable
fun CouiMigrationPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    BackHandler(enabled = busy) { /* 完整事务结束前禁止返回造成重复迁移。 */ }
    fun migrate(prepare: () -> CouiMigrationPlan) {
        if (busy) return
        busy = true
        status = context.getString(R.string.cm_working)
        scope.launch {
            // 已显式受理的迁移包含落盘与回滚，不能因页面重组或后台化取消一半。
            withContext(NonCancellable) {
                try {
                    val report = withContext(Dispatchers.IO) { prepare() }.use { plan -> repository.importMigration(plan) }
                    status = context.getString(R.string.cm_success, report.accounts, report.samples, report.charges, report.settings)
                } catch (failure: Exception) {
                    val reason = (failure as? CouiMigrationFailure)?.reason ?: failure.message.orEmpty()
                    val message = when (reason) {
                        "OLD_MISSING" -> R.string.cm_old_missing
                        "ROOT_UNAVAILABLE" -> R.string.cm_root_unavailable
                        "SOURCE_CHANGED" -> R.string.cm_source_changed
                        "SOURCE_EMPTY" -> R.string.cm_source_empty
                        "SOURCE_INVALID", "MIGRATION_HISTORY_INVALID" -> R.string.cm_source_invalid
                        "WRITE_FAILED" -> R.string.cm_write_failed
                        "SOURCE_LIMIT", "MIGRATION_HISTORY_LIMIT" -> R.string.cm_limit
                        "ACCOUNT_LIMIT" -> R.string.cm_account_limit
                        "ACCOUNT_CONFLICT" -> R.string.cm_account_conflict
                        "BACKUP_INVALID" -> R.string.cm_backup_invalid
                        "MIGRATION_HISTORY_ENCRYPTED" -> R.string.cm_encrypted
                        "RECOVERY_REQUIRED" -> R.string.cm_recovery_required
                        else -> R.string.cm_failed
                    }
                    status = context.getString(message)
                } finally { busy = false }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) migrate { CouiMigrationStore.backupPlan(context, uri) }
    }
    CouiPage(title = stringResource(R.string.cm_title), modifier = modifier, onBack = { if (!busy) onBack() }) {
        item(key = "migration_actions") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup {
                    item { ArrowPreference(title = stringResource(R.string.cm_one_click), summary = stringResource(R.string.cm_scope),
                        enabled = !busy, onClick = { migrate { CouiMigrationStore.rootPlan(context) } }) }
                    item { ArrowPreference(title = stringResource(R.string.cm_backup_pick), summary = stringResource(R.string.cm_backup_scope), enabled = !busy,
                        onClick = { if (!busy) picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) }
                }
            }
        }
        if (status.isNotEmpty()) item(key = "migration_status") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup { item { BasicComponent(title = stringResource(R.string.cm_migration_status), summary = status) } }
            }
        }
    }
}
