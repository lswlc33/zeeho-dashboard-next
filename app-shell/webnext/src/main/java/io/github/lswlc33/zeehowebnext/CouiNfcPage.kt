package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** NFC 钥匙列表、改名、删除与学习；页面离开同样保留有界的退出学习收尾。 */
@Composable
// 已废弃：主入口已迁移至 AndroidDeviceNfcPage (composeApp/src/commonMain/.../ui/AndroidDeviceAccessPages.kt)，请勿再修改此旧页面。
@Deprecated("已废弃：已迁移至 AndroidDeviceNfcPage (composeApp/src/commonMain/.../ui/AndroidDeviceAccessPages.kt)，请勿再修改此旧页面")
fun CouiNfcPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val identity = state.accessIdentity()
    val handle = remember(repository, identity) { identity?.let { CouiAccessPageHandle(repository, it) } }
    val context = LocalContext.current
    val snack = remember(identity) { SnackbarHostState() }
    var rows by remember(identity) { mutableStateOf<List<CouiNfcKey>?>(null) }
    var busy by remember(identity) { mutableStateOf(false) }
    var error by remember(identity) { mutableStateOf(false) }
    var cleanupPending by remember(identity) { mutableStateOf(false) }
    var stage by remember(identity) { mutableStateOf(CouiNfcStage.Idle) }
    var learnJob by remember(identity) { mutableStateOf<Job?>(null) }
    var confirmLearn by remember(identity) { mutableStateOf(false) }
    var rename by remember(identity) { mutableStateOf<CouiNfcKey?>(null) }
    var remove by remember(identity) { mutableStateOf<CouiNfcKey?>(null) }
    var draft by remember(identity) { mutableStateOf("") }
    DisposableEffect(handle) { onDispose { handle?.close() } }

    fun launchAction(operation: suspend () -> List<CouiNfcKey>, success: Int? = null) {
        val page = handle ?: return
        if (busy || !page.session.isActive()) return
        busy = true
        page.scope.launch {
            var notice: Int? = null
            try {
                val next = operation()
                if (page.session.isActive()) {
                    rows = next; error = false
                    notice = success
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (page.session.isActive()) {
                    rows = null; error = true
                    val resource = (failure as? CouiAccessFailure)?.let { couiAccessMessage(it.problem) } ?: R.string.cap_request_failed
                    notice = resource
                }
            } finally {
                if (page.session.isActive()) { cleanupPending = page.nfc.needsCleanup; busy = false }
            }
            notice?.let { if (page.session.isActive()) snack.showSnackbar(context.getString(it)) }
        }
    }
    LaunchedEffect(handle) { handle?.let { launchAction({ it.nfc.load() }) } }
    fun back() { confirmLearn = false; rename = null; remove = null; handle?.close(); onBack() }
    BackHandler { when {
        confirmLearn -> confirmLearn = false
        rename != null -> rename = null
        remove != null -> remove = null
        else -> back()
    } }
    fun startLearning() {
        val page = handle ?: return
        if (busy || cleanupPending || !page.session.isActive()) return
        busy = true
        val job = page.scope.launch(start = CoroutineStart.LAZY) {
            var notice = R.string.cap_learn_cancelled
            try {
                val result = page.nfc.learn(
                    defaultName = { slot -> context.getString(R.string.cap_nfc_default_name,
                        slot.ifBlank { ((rows.orEmpty().mapNotNull { it.slot.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString() }) },
                    onStage = { stage = it },
                )
                notice = if (result.named) R.string.cap_learn_complete else R.string.cap_learn_name_failed
                val next = page.nfc.load()
                if (page.session.isActive()) { rows = next; error = false }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                notice = (failure as? CouiAccessFailure)?.let { couiAccessMessage(it.problem) } ?: R.string.cap_request_failed
            } finally {
                if (page.session.isActive()) {
                    busy = false; stage = CouiNfcStage.Idle; learnJob = null
                    cleanupPending = page.nfc.needsCleanup
                    if (cleanupPending) notice = R.string.cap_exit_failed
                    page.scope.launch { if (page.session.isActive()) snack.showSnackbar(context.getString(notice)) }
                }
            }
        }
        learnJob = job
        job.start()
    }
    val online = state.responses["vehicle_home"]?.obj()?.opt("online")
    val knownOffline = online == false || online?.toString() == "0" || online?.toString() == "false"

    CouiPage(
        title = stringResource(R.string.cap_nfc_title), modifier = modifier, onBack = ::back,
        wide = isWideWindow(), snackbarHostState = snack,
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true) {
                FloatingEditToolbarItem(onClick = { confirmLearn = true }, icon = COUIIcons.Add,
                    label = stringResource(R.string.cap_nfc_add), enabled = handle != null && !busy && !cleanupPending && !knownOffline)
                FloatingEditToolbarItem(onClick = { handle?.let { launchAction({ it.nfc.load() }) } }, icon = COUIIcons.Refresh,
                    label = stringResource(R.string.cap_refresh), enabled = handle != null && !busy)
            }
        },
        overlays = {
            CouiOverlayDialog(show = confirmLearn, title = stringResource(R.string.cap_nfc_add),
                summary = stringResource(R.string.cap_learn_confirm), onDismissRequest = { confirmLearn = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cap_cancel)) { confirmLearn = false },
                    positive = DialogButtonBarAction(stringResource(R.string.cap_start), recommended = true, enabled = !busy && !cleanupPending) {
                        confirmLearn = false; startLearning()
                    },
                )
            }
            CouiOverlayDialog(show = rename != null, title = stringResource(R.string.cap_nfc_rename),
                onDismissRequest = { rename = null },
                customContent = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        InputPreference(value = draft, onValueChange = { draft = it.take(20) },
                            title = stringResource(R.string.cap_nfc_name), maxCount = 20, enabled = !busy)
                    }
                },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cap_cancel)) { rename = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cap_confirm), recommended = true, enabled = !busy && draft.trim().isNotEmpty()) {
                        val row = rename; val name = draft; val page = handle; rename = null
                        if (row != null && page != null) launchAction({ page.nfc.rename(row, name) }, R.string.cap_nfc_renamed)
                    },
                )
            }
            CouiOverlayDialog(show = remove != null, title = stringResource(R.string.cap_nfc_delete),
                summary = stringResource(R.string.cap_nfc_delete_confirm, remove?.name.orEmpty()),
                onDismissRequest = { remove = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cap_keep)) { remove = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cap_nfc_delete), recommended = true, enabled = !busy) {
                        val row = remove; val page = handle; remove = null
                        if (row != null && page != null) launchAction({ page.nfc.remove(row) }, R.string.cap_nfc_deleted)
                    },
                )
            }
        },
    ) {
        if (learnJob != null || cleanupPending) item(key = "nfc_actions") {
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    if (learnJob != null) {
                        item { BasicComponent(title = stringResource(when (stage) {
                            CouiNfcStage.Starting -> R.string.cap_learn_starting
                            CouiNfcStage.Waiting -> R.string.cap_learn_waiting
                            CouiNfcStage.Stopping -> R.string.cap_learn_stopping
                            CouiNfcStage.Naming -> R.string.cap_learn_naming
                            CouiNfcStage.Idle -> R.string.cap_loading
                        }), summary = stringResource(R.string.cap_learn_touch_hint)) }
                        item { BasicComponent(title = stringResource(R.string.cap_learn_cancel),
                            enabled = stage == CouiNfcStage.Starting || stage == CouiNfcStage.Waiting,
                            onClick = { learnJob?.cancel() }) }
                    }
                    if (cleanupPending) {
                        item { BasicComponent(title = stringResource(R.string.cap_exit_retry), summary = stringResource(R.string.cap_exit_failed),
                            enabled = !busy, onClick = { handle?.let { page -> launchAction({
                                if (!page.nfc.stopLearning()) throw CouiAccessFailure(CouiAccessProblem.ExitFailed)
                                page.nfc.load()
                            }, R.string.cap_learn_cancelled) } }) }
                    }
                }
            }
        }
        item(key = "nfc_header") { PreferenceCategory(title = stringResource(R.string.cap_nfc_list)) }
        if (handle == null || rows == null || rows?.isEmpty() == true) {
            item(key = "nfc_empty") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    BasicComponent(title = stringResource(when {
                        handle == null -> R.string.cap_choose_vehicle
                        busy -> R.string.cap_loading
                        error -> R.string.cap_read_failed
                        else -> R.string.cap_nfc_empty
                    }))
                }
            }
        }
        rows.orEmpty().forEachIndexed { index, row ->
            item(key = "nfc_$index") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item { BasicComponent(title = row.name.ifBlank { stringResource(R.string.cap_nfc_default_name, row.slot) },
                            summary = stringResource(R.string.cap_nfc_slot, row.slot), enabled = !busy && !cleanupPending && row.id.isNotBlank(),
                            onClick = { rename = row; draft = row.name }) }
                        if (row.createdAt.isNotBlank()) item { BasicComponent(title = stringResource(R.string.cap_nfc_created), summary = row.createdAt) }
                        item { BasicComponent(title = stringResource(R.string.cap_nfc_rename),
                            enabled = !busy && !cleanupPending && row.id.isNotBlank(), onClick = { rename = row; draft = row.name }) }
                        item { BasicComponent(title = stringResource(R.string.cap_nfc_delete),
                            enabled = !busy && !cleanupPending && row.slot.toIntOrNull()?.let { it > 0 } == true,
                            onClick = { remove = row }) }
                    }
                }
            }
        }
    }
}
