package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort
import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AutomationSettingsPage(
    state: AppState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val port = LocalSystemHostPort.current
    val identity = SystemHostIdentity.capture(state)
    val accountIds = state.accounts.map { it.id }.toSet()
    val latestState by rememberUpdatedState(state)
    val model = remember(port, identity, accountIds) {
        AutomationSettingsModel(port, identity, accountIds) {
            identity.matches(latestState) && (port.repository?.state?.value?.let(identity::matches) != false)
        }
    }
    val listState = remember(model) { LazyListState() }
    val initialScrollPolicy = remember(model) { AutomationSettingsInitialScrollPolicy() }
    val scope = rememberCoroutineScope()
    val snackbar = remember(model) { SnackbarHostState() }
    fun reportOutcome(includeSaved: Boolean = true) {
        if (!identity.matches(latestState) || port.repository?.state?.value?.let(identity::matches) == false) return
        val message = when (model.outcome) {
            AutomationSettingsOutcome.Saved -> if (includeSaved) Res.string.automation_readback_ok else return
            AutomationSettingsOutcome.ReadFailed -> Res.string.automation_read_failed
            AutomationSettingsOutcome.SaveUnconfirmed -> Res.string.automation_save_unconfirmed
            AutomationSettingsOutcome.ReadbackMismatch -> Res.string.automation_readback_mismatch
            else -> return
        }
        scope.launch { snackbar.showSnackbar(getString(message)) }
    }
    fun saveGlobal(key: String, value: JsonElement) {
        val revision = model.patch(key, value) ?: return
        scope.launch { model.saveKey(AutomationSettingKey.global(key), revision); reportOutcome(includeSaved = false) }
    }
    fun saveAccount(accountId: String, key: String, value: JsonElement) {
        val revision = model.patchAccount(accountId, key, value) ?: return
        scope.launch { model.saveKey(AutomationSettingKey.account(accountId, key), revision); reportOutcome(includeSaved = false) }
    }
    var confirmation by remember(model) { mutableStateOf("") }
    var destination by remember(model) { mutableStateOf("") }
    var timeDialog by remember(model) { mutableStateOf(false) }
    var timeDraft by remember(model) { mutableStateOf(TimeValue(0, 0)) }
    var timeConfirmed by remember(model) { mutableStateOf(false) }
    var timeWasInvalid by remember(model) { mutableStateOf(false) }
    val registerBack = LocalRideBackHandler.current
    LaunchedEffect(model) { model.reload(); reportOutcome() }
    DisposableEffect(model) { onDispose { model.dispose() } }

    fun navigate(target: String) {
        model.dispose()
        registerBack(null)
        if (target == "back") onBack() else onOpen(target)
    }
    fun requestLeave(target: String) {
        if (model.dirty || model.pendingReadback != null || model.hasPendingKeyReadbacks || model.hasSavingKeys) { destination = target; confirmation = "leave" }
        else navigate(target)
    }
    fun refresh() {
        if (model.refreshing || model.busy || model.hasSavingKeys) return
        if (model.dirty || model.pendingReadback != null || model.hasPendingKeyReadbacks) confirmation = "reload"
        else scope.launch { model.reload(); reportOutcome() }
    }
    val back by rememberUpdatedState({
        when {
            timeDialog -> timeDialog = false
            confirmation.isNotEmpty() -> confirmation = ""
            else -> requestLeave("back")
        }
    })
    DisposableEffect(registerBack, model) {
        registerBack { back() }
        onDispose { registerBack(null) }
    }
    val (refreshing, onRefresh) = rememberCouiPullRefresh(model.refreshing || model.busy, ::refresh)
    val data = model.draft
    LaunchedEffect(model, data != null) {
        if (initialScrollPolicy.shouldScrollToTop(data != null)) listState.scrollToItem(0)
    }
    val ready = data != null && !model.busy && model.pendingReadback == null
    val savingNotice = model.hasSavingKeys
    val notice = when (model.outcome) {
        AutomationSettingsOutcome.SaveUnconfirmed -> Res.string.automation_save_unconfirmed
        AutomationSettingsOutcome.ReadbackMismatch -> Res.string.automation_readback_mismatch
        else -> when {
            model.pendingReadback != null || model.hasPendingKeyReadbacks -> Res.string.automation_unconfirmed
            model.dirty -> Res.string.automation_unsaved
            else -> null
        }
    }
    val accounts = data?.systemRows("accounts").orEmpty()
    val account = accounts.firstOrNull { it.systemText("id") == model.selectedAccountId }
    val editableAccount = ready && account?.automationBoolean("available") == true
    val selectedName = state.accounts.firstOrNull { it.id == model.selectedAccountId }?.let {
        it.name.ifBlank { it.confirmedName }
    }.orEmpty().ifBlank { stringResource(Res.string.asp_cu_account) }
    fun globalEnabled(key: String) = ready && !model.isSaving(AutomationSettingKey.global(key))
    fun accountEnabled(accountId: String, key: String) = editableAccount &&
        (key == "content" || key == "gap" || !model.isSaving(AutomationSettingKey.account(accountId, key)))

    CouiPage(
        title = stringResource(Res.string.asp_cu_automation),
        modifier = modifier,
        listState = listState,
        snackbarHostState = snackbar,
        onBack = { requestLeave("back") },
        actions = {
            IconButton(onClick = ::refresh, enabled = !model.refreshing && !model.busy && !model.hasSavingKeys) {
                Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cu_refresh))
            }
        },
        refreshing = refreshing,
        onRefresh = onRefresh,
        overlays = {
            CouiOverlayDialog(
                show = timeDialog,
                title = stringResource(Res.string.automation_choose_time),
                summary = if (timeWasInvalid) stringResource(Res.string.automation_time_repair) else stringResource(Res.string.automation_time_shared),
                onDismissRequest = { timeDialog = false },
                customContent = {
                    TimePicker(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), value = timeDraft, onValueChange = { timeDraft = it; timeConfirmed = true }, is24Hour = true,
                        hourUnit = stringResource(Res.string.automation_hour), minuteUnit = stringResource(Res.string.automation_minute))
                },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { timeDialog = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), enabled = timeConfirmed, recommended = true) {
                        if (timeConfirmed) automationTimeText(timeDraft.hour, timeDraft.minute)?.let {
                            saveGlobal("time", JsonPrimitive(it)); timeDialog = false
                        }
                    },
                )
            }
            CouiOverlayDialog(
                show = confirmation.isNotEmpty(),
                title = stringResource(Res.string.automation_discard_title),
                summary = stringResource(if (confirmation == "reload") Res.string.automation_discard_refresh else Res.string.automation_discard_leave),
                onDismissRequest = { confirmation = "" },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { confirmation = "" },
                    positive = DialogButtonBarAction(stringResource(Res.string.automation_discard), recommended = true) {
                        val action = confirmation; confirmation = ""
                        when (action) {
                            "reload" -> scope.launch { model.reload(discardDraft = true); reportOutcome() }
                            "leave" -> navigate(destination)
                        }
                    },
                )
            }
        },
    ) {
        if (data == null) {
            item("automation_initial") {
                if (model.refreshing || model.outcome != AutomationSettingsOutcome.ReadFailed) LoadingPlaceholder(height = 240.dp)
                else AndroidSystemAction(Res.string.asp_cu_refresh, ::refresh)
            }
        }
        if (savingNotice) item("automation_saving") {
            BasicComponent(summary = stringResource(Res.string.automation_saving_keys))
        }
        if (notice != null) item("automation_state") {
            DashboardCardVisibility(notice != null) { active ->
            if (active) AndroidSystemCard {
                item { BasicComponent(summary = stringResource(notice)) }
                if (model.pendingReadback != null) item {
                    BasicComponent(title = stringResource(Res.string.automation_retry_readback), enabled = !model.refreshing && !model.busy,
                        onClick = { scope.launch { model.retryReadback(); reportOutcome() } })
                }
            }
            }
        }
        if (data != null) {
            item("automation_background") {
                PreferenceCategory(title = stringResource(Res.string.automation_sync_section))
                AndroidSystemCard {
                    item { AutomationSettingsSwitch(Res.string.asp_cu_auto_background, Res.string.automation_sync_hint,
                        data.automationBoolean("background"), globalEnabled("background")) { saveGlobal("background", JsonPrimitive(it)) } }
                    if (data.automationBoolean("background") != model.baseline?.automationBoolean("background")) item {
                        BasicComponent(summary = stringResource(Res.string.automation_effective_setting,
                            automationFlagLabel(model.baseline?.automationBoolean("background"))))
                    }
                    item { ArrowPreference(title = stringResource(Res.string.automation_background_details), enabled = !model.busy,
                        onClick = { requestLeave("background") }) }
                }
            }
            item("automation_account_picker") {
                PreferenceCategory(title = stringResource(Res.string.automation_account_section))
                if (state.accounts.isNotEmpty()) {
                    ChipTabRow(tabs = state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } },
                        selectedTabIndex = state.accounts.indexOfFirst { it.id == model.selectedAccountId }.coerceAtLeast(0),
                        onTabSelected = { index -> state.accounts.getOrNull(index)?.let { model.selectAccount(it.id) } },
                        enabled = ready,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
                } else AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cu_need_account)) } }
                AndroidSystemCard {
                    item { BasicComponent(summary = stringResource(Res.string.automation_account_hint)) }
                    if (state.accounts.isNotEmpty() && account?.automationBoolean("available") != true) item { BasicComponent(summary = stringResource(Res.string.automation_account_unavailable)) }
                    else if (account?.automationBoolean("participating") != true) item { BasicComponent(summary = stringResource(Res.string.automation_account_excluded)) }
                }
            }
            item("automation_schedule") {
                PreferenceCategory(title = stringResource(Res.string.automation_schedule_section))
                AndroidSystemCard {
                    item { AutomationSettingsSwitch(Res.string.asp_cu_auto_enabled, Res.string.automation_schedule_hint,
                        data.automationBoolean("enabled"), globalEnabled("enabled")) { saveGlobal("enabled", JsonPrimitive(it)) } }
                    item { BasicComponent(title = stringResource(Res.string.asp_cu_auto_time),
                        summary = if (automationTimeParts(data.systemText("time")) == null) stringResource(Res.string.automation_invalid_time)
                            else data.systemText("time") + " · " + stringResource(Res.string.asp_cu_auto_time_hint),
                        enabled = globalEnabled("time"), onClick = {
                            val parts = automationTimeParts(data.systemText("time"))
                            timeWasInvalid = parts == null
                            timeConfirmed = parts != null
                            timeDraft = parts?.let { TimeValue(it.first, it.second) } ?: TimeValue(0, 0)
                            timeDialog = true
                        }) }
                    item { AutomationSettingsSwitch(Res.string.asp_cu_auto_random_enabled, Res.string.automation_random_hint,
                        data.automationBoolean("random"), globalEnabled("random")) { saveGlobal("random", JsonPrimitive(it)) } }
                    if (data.automationBoolean("random") == true || data.systemText("range").toIntOrNull() !in listOf(30, 60)) item {
                        val ranges = listOf(30, 60)
                        val labels = listOf(stringResource(Res.string.automation_choose_range)) + ranges.map { stringResource(Res.string.asp_cu_auto_random_minutes, it) }
                        CouiOverlayLifetime {
                            OverlayDropdownPreference(title = stringResource(Res.string.asp_cu_auto_random_range), items = labels,
                                selectedIndex = ranges.indexOfFirst { it == data.systemText("range").toIntOrNull() } + 1,
                                enabled = globalEnabled("range"), onSelectedIndexChange = { index -> ranges.getOrNull(index - 1)?.let { saveGlobal("range", JsonPrimitive(it)) } })
                        }
                    }
                }
            }
            if (account != null) {
                item("automation_account_tasks") {
                    PreferenceCategory(title = stringResource(Res.string.automation_tasks_section, selectedName))
                    AndroidSystemCard {
                        item { AutomationSettingsSwitch(Res.string.automation_sign, Res.string.automation_sign_hint,
                            account.automationBoolean("sign"), accountEnabled(account.systemText("id"), "sign")) { saveAccount(account.systemText("id"), "sign", JsonPrimitive(it)) } }
                        item { AutomationSettingsSwitch(Res.string.automation_tasks, Res.string.asp_cu_auto_tasks_hint,
                            account.automationBoolean("tasks"), accountEnabled(account.systemText("id"), "tasks")) { saveAccount(account.systemText("id"), "tasks", JsonPrimitive(it)) } }
                    }
                }
                item("automation_account_parameters") {
                    PreferenceCategory(title = stringResource(Res.string.automation_params_section, selectedName))
                    AndroidSystemCard {
                        item { InputPreference(title = stringResource(Res.string.asp_cu_auto_content), hint = stringResource(Res.string.asp_cu_auto_content_hint),
                            value = account.systemText("content"), maxCount = 2000, enabled = accountEnabled(account.systemText("id"), "content"),
                            onValueChange = { saveAccount(account.systemText("id"), "content", JsonPrimitive(it)) }) }
                        item { AutomationSettingsSwitch(Res.string.asp_cu_auto_delete, Res.string.automation_delete_hint,
                            account.automationBoolean("delete"), accountEnabled(account.systemText("id"), "delete")) { saveAccount(account.systemText("id"), "delete", JsonPrimitive(it)) } }
                        item { InputPreference(title = stringResource(Res.string.asp_cu_auto_gap), hint = stringResource(Res.string.asp_cu_auto_gap_hint),
                            value = account.systemText("gap"), maxCount = 5, enabled = accountEnabled(account.systemText("id"), "gap"),
                            onValueChange = { saveAccount(account.systemText("id"), "gap", JsonPrimitive(it)) }) }
                    }
                }
            }
            item("automation_save_status") {
                model.issue?.let { issue ->
                    BasicComponent(summary = stringResource(when (issue) {
                        AutomationSettingsIssue.Time -> Res.string.automation_invalid_time
                        AutomationSettingsIssue.Range -> Res.string.automation_invalid_range
                        AutomationSettingsIssue.Accounts -> Res.string.automation_invalid_accounts
                        AutomationSettingsIssue.Gap -> Res.string.automation_invalid_gap
                        AutomationSettingsIssue.Content -> Res.string.automation_invalid_content
                        AutomationSettingsIssue.Fields -> Res.string.automation_invalid_fields
                    }))
                }
                if (model.hasPendingKeyReadbacks) AndroidSystemCard {
                    item { BasicComponent(title = stringResource(Res.string.automation_retry_readback), enabled = !model.refreshing && !model.hasSavingKeys,
                        onClick = { scope.launch { model.retryKeyReadbacks(); reportOutcome() } }) }
                }
            }
            item("automation_history") {
                PreferenceCategory(title = stringResource(Res.string.automation_history_section))
                AndroidSystemCard {
                    item { BasicComponent(title = stringResource(Res.string.asp_cu_auto_last),
                        summary = model.baseline?.systemText("lastResult").orEmpty().ifBlank { stringResource(Res.string.automation_not_run) }) }
                    if ((model.baseline?.systemLong("lastAt") ?: 0) > 0) item { BasicComponent(summary = systemTime(model.baseline!!.systemLong("lastAt"))) }
                    item { ArrowPreference(title = stringResource(Res.string.automation_open_logs), enabled = !model.busy, onClick = { requestLeave("logs") }) }
                }
            }
        }
    }
}

internal class AutomationSettingsInitialScrollPolicy {
    private var initialSnapshotHandled = false

    fun shouldScrollToTop(hasSnapshot: Boolean): Boolean {
        if (!hasSnapshot || initialSnapshotHandled) return false
        initialSnapshotHandled = true
        return true
    }
}

@Composable
private fun automationFlagLabel(value: Boolean?): String = stringResource(when (value) {
    true -> Res.string.sys_on
    false -> Res.string.sys_off
    null -> Res.string.asp_unknown
})

@Composable
private fun AutomationSettingsSwitch(title: StringResource, hint: StringResource, value: Boolean?, enabled: Boolean, onChange: (Boolean) -> Unit) {
    if (value == null) BasicComponent(title = stringResource(title), summary = stringResource(Res.string.automation_invalid_fields))
    else SwitchPreference(title = stringResource(title), summary = stringResource(hint), checked = value, enabled = enabled, onCheckedChange = onChange)
}
