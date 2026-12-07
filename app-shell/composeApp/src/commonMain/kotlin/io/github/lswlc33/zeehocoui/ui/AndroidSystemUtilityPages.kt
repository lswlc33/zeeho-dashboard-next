package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Search
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Static trees from CouiUtilityPages; device storage and automation are never invoked here. */
@Composable
internal fun AndroidSystemUtilityPage(route: String, state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    var search by remember { mutableStateOf("") }
    val searchState = rememberToolbarSearchState()
    val title = stringResource(when (route) {
        "logs" -> Res.string.asp_cu_logs
        "cache" -> Res.string.asp_cu_cache
        else -> Res.string.asp_cu_automation
    })
    CouiPage(title = title, modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar,
        actions = {
            if (route == "logs") IconButton(onClick = { searchState.expand() }, modifier = Modifier.toolbarSearchEntry(searchState)) {
                Icon(COUIIcons.Search, stringResource(Res.string.asp_cu_search_hint))
            }
            IconButton(onClick = feedback.unavailable, modifier = if (route == "logs") Modifier.toolbarSearchItem(searchState) else Modifier) {
                Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cu_refresh))
            }
        }, onRefresh = feedback.unavailable,
        topBarContainer = { topBar ->
            if (route == "logs") Box {
                ToolbarSearchAnchor(state = searchState) { topBar() }
                ToolbarFloatingSearchBar(state = searchState,
                    modifier = Modifier.padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())) {
                    SearchBar(inputField = {
                        InputField(query = search, onQueryChange = { search = it }, onSearch = { searchState.collapse() },
                            expanded = searchState.expanded, onExpandedChange = { if (it) searchState.expand() else searchState.collapse() },
                            label = stringResource(Res.string.asp_cu_search_hint))
                    }, expanded = searchState.expanded,
                        onExpandedChange = { if (it) searchState.expand() else searchState.collapse() },
                        modifier = Modifier.fillMaxWidth(), outsideEndAction = {
                            CancelButton(onClick = { search = ""; searchState.collapse() }, text = stringResource(Res.string.asp_cs_cancel))
                        }) {}
                }
            } else topBar()
        }) {
        item("status") { PreferenceCategory(title = title) }
        when (route) {
            "logs" -> androidLogContent(state, feedback)
            "cache" -> androidCacheContent(feedback)
            "automation" -> androidAutomationContent(state, feedback)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.androidLogContent(state: AppState, feedback: AndroidSystemFeedback) {
    item("log_filters") { AndroidLogFilters(state, feedback) }
    item("log_count") {
        Text(stringResource(Res.string.asp_log_count_unknown), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp))
    }
    item("no_logs") { EmptyState(title = stringResource(Res.string.asp_cu_empty), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
    item("log_more") {
        AndroidSystemCard {
            item { AndroidSystemAction(Res.string.asp_cu_export, feedback.unavailable) }
            item { AndroidSystemAction(Res.string.asp_cu_clear_logs, feedback.unavailable) }
        }
    }
}

@Composable
private fun AndroidLogFilters(state: AppState, feedback: AndroidSystemFeedback) {
    var accountIndex by remember(state.accountEpoch) { mutableIntStateOf(0) }
    var kind by remember { mutableIntStateOf(0) }
    var category by remember { mutableIntStateOf(0) }
    var currentSession by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf(false) }
    val accountLabels = listOf(stringResource(Res.string.asp_cu_all_accounts)) + state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } }
    AndroidSystemCard {
        item { AndroidSystemDropdown(Res.string.asp_cu_account, accountLabels, accountIndex, { accountIndex = it }) }
        item { BasicComponent(summary = stringResource(Res.string.asp_cu_log_notice)) }
        item { BasicComponent(summary = stringResource(Res.string.asp_clog_search_syntax)) }
    }
    ChipTabRow(tabs = listOf(Res.string.asp_cu_all_logs, Res.string.asp_cu_requests, Res.string.asp_cu_events, Res.string.asp_cu_errors).map { stringResource(it) },
        selectedTabIndex = kind, onTabSelected = { kind = it }, modifier = Modifier.padding(bottom = 16.dp))
    ChipTabRow(tabs = listOf(Res.string.asp_cu_all_logs, Res.string.asp_cu_category_network, Res.string.asp_cu_category_task,
        Res.string.asp_cu_category_action, Res.string.asp_cu_category_background, Res.string.asp_cu_category_notification,
        Res.string.asp_cu_category_battery, Res.string.asp_cu_category_lifecycle).map { stringResource(it) },
        selectedTabIndex = category, onTabSelected = { category = it }, modifier = Modifier.padding(bottom = 16.dp))
    AndroidSystemCard {
        item { SwitchPreference(title = stringResource(Res.string.asp_cu_log_current_session), summary = stringResource(Res.string.asp_cu_log_current_session_missing),
            checked = currentSession, onCheckedChange = { currentSession = it; feedback.draft() }) }
        item { SwitchPreference(title = stringResource(Res.string.asp_clog_detail_title),
            summary = stringResource(if (detail) Res.string.asp_clog_detail_on else Res.string.asp_clog_detail_off),
            checked = detail, onCheckedChange = { detail = it; feedback.draft() }) }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.androidCacheContent(feedback: AndroidSystemFeedback) {
    item("cache_overview") {
        AndroidSystemCard {
            item { BasicComponent(title = stringResource(Res.string.asp_cu_cache_total), summary = stringResource(Res.string.asp_unknown)) }
            item { AndroidSystemAction(Res.string.asp_cu_cache_recount, feedback.unavailable) }
        }
    }
    item("cache_notice") { AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cu_storage_notice)) } } }
    item("cache_recommended") {
        PreferenceCategory(title = stringResource(Res.string.asp_cu_cache_section_recommended))
        AndroidSystemHint(Res.string.asp_cu_cache_section_recommended_hint)
    }
    item("temporary") { AndroidCacheCategory(Res.string.asp_cu_temporary, Res.string.asp_cu_cache_temporary_hint) }
    item("cache_optional") {
        PreferenceCategory(title = stringResource(Res.string.asp_cu_cache_section_optional))
        AndroidSystemHint(Res.string.asp_cu_cache_section_optional_hint)
    }
    item("battery") { AndroidCacheCategory(Res.string.asp_cu_battery_history, Res.string.asp_cu_cache_battery_hint) }
    item("charge") { AndroidCacheCategory(Res.string.asp_cu_charge_history, Res.string.asp_cu_cache_charge_hint) }
    item("estimate") { AndroidCacheCategory(Res.string.asp_cu_charge_estimate, Res.string.asp_cu_cache_estimate_hint) }
    item("logs") { AndroidCacheCategory(Res.string.asp_cu_log_storage, Res.string.asp_cu_cache_logs_hint) }
    item("webcache") {
        AndroidSystemCard { item { BasicComponent(title = stringResource(Res.string.asp_cu_webcache), enabled = false,
            summary = stringResource(Res.string.asp_cu_storage_incomplete) + "\n" + stringResource(Res.string.asp_cu_cache_webcache_hint)) } }
    }
    item("cache_protected") {
        PreferenceCategory(title = stringResource(Res.string.asp_cu_cache_section_protected))
        AndroidSystemHint(Res.string.asp_cu_cache_section_protected_hint)
    }
    item("archives") { AndroidSystemCard { item { BasicComponent(title = stringResource(Res.string.asp_cu_battery_archives), enabled = false, summary = stringResource(Res.string.asp_cu_storage_incomplete)) } } }
    item("protected") { AndroidSystemCard { item { BasicComponent(title = stringResource(Res.string.asp_cu_protected), enabled = false, summary = stringResource(Res.string.asp_cu_storage_incomplete)) } } }
    item("cache_clear_selected") {
        AndroidSystemCard {
            item { BasicComponent(summary = stringResource(Res.string.asp_cu_cache_none_selected)) }
            item { AndroidSystemAction(Res.string.asp_cu_cache_clear_selected, feedback.unavailable) }
        }
    }
}

@Composable
private fun AndroidCacheCategory(title: StringResource, hint: StringResource) {
    AndroidSystemCard { item { CheckboxPreference(title = stringResource(title),
        summary = stringResource(Res.string.asp_cu_storage_incomplete) + "\n" + stringResource(hint),
        checked = false, enabled = false, onCheckedChange = {}) } }
}

private fun androidx.compose.foundation.lazy.LazyListScope.androidAutomationContent(state: AppState, feedback: AndroidSystemFeedback) {
    item("auto_notice") { AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cu_auto_notice)) } } }
    item("auto_form") { AndroidAutomationForm(state, feedback) }
}

@Composable
private fun AndroidAutomationForm(state: AppState, feedback: AndroidSystemFeedback) {
    var enabled by remember(state.accountEpoch) { mutableStateOf(false) }
    var random by remember { mutableStateOf(false) }
    var range by remember { mutableIntStateOf(0) }
    var background by remember { mutableStateOf(false) }
    var selected by remember(state.accountEpoch) { mutableIntStateOf(0) }
    var scopes by remember(state.accountEpoch) { mutableStateOf<Map<String, Pair<Boolean, Boolean>>>(emptyMap()) }
    var content by remember(state.accountEpoch, selected) { mutableStateOf("") }
    var delete by remember(state.accountEpoch, selected) { mutableStateOf(false) }
    var gap by remember(state.accountEpoch, selected) { mutableStateOf("") }
    var time by remember { mutableStateOf("08:00") }
    var timeDialog by remember { mutableStateOf(false) }
    val labels = state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } }
    PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_global))
    AndroidSystemCard {
        item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_enabled), summary = stringResource(Res.string.asp_cu_auto_enabled_hint),
            checked = enabled, onCheckedChange = { enabled = it; feedback.draft() }) }
        item { BasicComponent(title = stringResource(Res.string.asp_cu_auto_time), summary = time + " · " + stringResource(Res.string.asp_cu_auto_time_hint), onClick = { timeDialog = true }) }
        item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_random_enabled), checked = random, onCheckedChange = { random = it; feedback.draft() }) }
        if (random) item { AndroidSystemDropdown(Res.string.asp_cu_auto_random_range,
            listOf(stringResource(Res.string.asp_cu_auto_random_minutes, 30), stringResource(Res.string.asp_cu_auto_random_minutes, 60)), range, { range = it; feedback.draft() }) }
    }
    PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_scope_title))
    AndroidSystemHint(Res.string.asp_cu_auto_chip_hint)
    AndroidSystemCard {
        state.accounts.forEachIndexed { index, account -> item(key = account.id) {
            val scope = scopes[account.id] ?: (false to false)
            BasicComponent(title = labels[index], summary = stringResource(when {
                scope.first && scope.second -> Res.string.asp_cu_auto_scope_both
                scope.first -> Res.string.asp_cu_auto_scope_sign
                scope.second -> Res.string.asp_cu_auto_scope_tasks
                else -> Res.string.asp_cu_auto_scope_off
            }), endActions = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip(selected = scope.first, label = stringResource(Res.string.asp_cu_auto_chip_sign), onClick = { scopes = scopes + (account.id to (!scope.first to scope.second)); feedback.draft() })
                    Chip(selected = scope.second, label = stringResource(Res.string.asp_cu_auto_chip_tasks), onClick = { scopes = scopes + (account.id to (scope.first to !scope.second)); feedback.draft() })
                }
            })
        } }
        if (state.accounts.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.asp_cu_need_account)) }
        item { BasicComponent(summary = stringResource(Res.string.asp_cu_auto_tasks_hint)) }
    }
    PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_background_section))
    AndroidSystemCard { item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_background), summary = stringResource(Res.string.asp_cu_auto_background_hint),
        checked = background, onCheckedChange = { background = it; feedback.draft() }) } }
    PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_accounts))
    AndroidSystemCard {
        item { AndroidSystemDropdown(Res.string.asp_cu_auto_current_account, labels, selected, { selected = it }, labels.isNotEmpty()) }
        item { InputPreference(value = content, onValueChange = { content = it.take(2000) }, title = stringResource(Res.string.asp_cu_auto_content), hint = stringResource(Res.string.asp_cu_auto_content_hint), maxCount = 2000, enabled = labels.isNotEmpty()) }
        item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_delete), checked = delete, onCheckedChange = { delete = it; feedback.draft() }, enabled = labels.isNotEmpty()) }
        item { InputPreference(value = gap, onValueChange = { gap = it.filter { char -> char in '0'..'9' }.take(5) }, title = stringResource(Res.string.asp_cu_auto_gap), hint = stringResource(Res.string.asp_cu_auto_gap_hint), maxCount = 5, enabled = labels.isNotEmpty()) }
        item { BasicComponent(summary = stringResource(Res.string.asp_cu_auto_scope_hint)) }
    }
    AndroidSystemCard {
        item { AndroidSystemAction(Res.string.asp_cu_save, feedback.unavailable) }
        item { BasicComponent(title = stringResource(Res.string.asp_cu_auto_last), summary = stringResource(Res.string.asp_unknown)) }
    }
    CouiOverlayDialog(show = timeDialog, title = stringResource(Res.string.asp_cu_auto_time), onDismissRequest = { timeDialog = false }, customContent = {
        InputPreference(value = time, onValueChange = { time = it.take(5) }, title = stringResource(Res.string.asp_cu_auto_time), hint = stringResource(Res.string.asp_cu_auto_time_hint), maxCount = 5)
    }) {
        io.github.suqi8.coui.kmp.layout.DialogButtonBar(negative = null, positive = io.github.suqi8.coui.kmp.layout.DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), onClick = { timeDialog = false; feedback.draft() }))
    }
}

@Composable
internal fun AndroidSystemAction(text: StringResource, onClick: () -> Unit, enabled: Boolean = true) {
    LoadingButton(text = stringResource(text), onClick = onClick, isLoading = false, enabled = enabled,
        colors = ButtonDefaults.textButtonColorsPrimary(), modifier = Modifier.fillMaxWidth().padding(16.dp))
}

@Composable
internal fun AndroidSystemDropdown(title: StringResource, items: List<String>, selected: Int, onSelected: (Int) -> Unit, enabled: Boolean = true) {
    CouiOverlayLifetime {
        OverlayDropdownPreference(title = stringResource(title), items = items, selectedIndex = selected,
            enabled = enabled && items.isNotEmpty(), onSelectedIndexChange = onSelected)
    }
}

@Composable
internal fun AndroidSystemHint(text: StringResource) {
    Text(stringResource(text), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp))
}
