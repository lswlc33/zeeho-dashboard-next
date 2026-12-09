package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import kotlinx.serialization.encodeToString
import androidx.compose.foundation.lazy.LazyListScope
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
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidSystemUtilityPage(route: String, state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession(route, state, feedback.snackbar)
    var search by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var logRows by remember { mutableStateOf(emptyList<JsonObject>()) }
    var logGeneration by remember { mutableLongStateOf(-1) }
    var accountIndex by remember { mutableIntStateOf(0) }
    var kind by remember { mutableIntStateOf(0) }
    var category by remember { mutableIntStateOf(0) }
    var currentSession by remember { mutableStateOf(false) }
    var autoDraft by remember { mutableStateOf(JsonObject(emptyMap())) }
    var detail by remember { mutableStateOf<JsonObject?>(null) }
    val searchState = rememberToolbarSearchState()
    val title = stringResource(when (route) { "logs" -> Res.string.asp_cu_logs; "cache" -> Res.string.asp_cu_cache; else -> Res.string.asp_cu_automation })
    LaunchedEffect(session.data) {
        if (route == "logs") {
            val generation = session.data.systemLong("generation")
            val page = session.data.systemRows("rows")
            logRows = if (session.readArgs.systemText("after").isBlank() || generation != logGeneration) page
                else (logRows + page).distinctBy { it.systemText("id") }
            logGeneration = generation
        }
        if (route == "automation") autoDraft = session.data
    }
    LaunchedEffect(search) { if (route == "logs") { delay(250); session.refresh(systemArgs("search" to JsonPrimitive(search))) } }
    fun refresh() { session.refresh(systemArgs("search" to JsonPrimitive(search))) }
    CouiPage(title = title, modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar,
        actions = {
            if (route == "logs") IconButton(onClick = { searchState.expand() }, modifier = Modifier.toolbarSearchEntry(searchState)) { Icon(COUIIcons.Search, stringResource(Res.string.asp_cu_search_hint)) }
            IconButton(onClick = { refresh() }, modifier = if (route == "logs") Modifier.toolbarSearchItem(searchState) else Modifier) { Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cu_refresh)) }
        }, onRefresh = { refresh() }, topBarContainer = { topBar ->
            if (route == "logs") Box {
                ToolbarSearchAnchor(state = searchState) { topBar() }
                ToolbarFloatingSearchBar(state = searchState, modifier = Modifier.padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())) {
                    SearchBar(inputField = {
                        InputField(query = search, onQueryChange = { search = it }, onSearch = { searchState.collapse() }, expanded = searchState.expanded,
                            onExpandedChange = { if (it) searchState.expand() else searchState.collapse() }, label = stringResource(Res.string.asp_cu_search_hint))
                    }, expanded = searchState.expanded, onExpandedChange = { if (it) searchState.expand() else searchState.collapse() },
                        modifier = Modifier.fillMaxWidth(), outsideEndAction = {
                            CancelButton(onClick = { search = ""; searchState.collapse() }, text = stringResource(Res.string.asp_cs_cancel))
                        }) {}
                }
            } else topBar()
        }, overlays = {
            CouiOverlayDialog(show = confirmation.isNotEmpty(), title = stringResource(Res.string.sys_confirm),
                summary = stringResource(when (confirmation) {
                    "logs.detail" -> Res.string.sys_detail_confirm
                    "automation.save" -> Res.string.asp_cu_auto_notice
                    else -> Res.string.sys_clear_body
                }), onDismissRequest = { confirmation = "" }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { confirmation = "" },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) {
                        val action = confirmation; confirmation = ""
                        val args = when (action) {
                            "cache.clear" -> systemArgs("ids" to JsonArray(selected.map(::JsonPrimitive)))
                            "logs.detail" -> systemArgs("enabled" to JsonPrimitive(true))
                            "automation.save" -> autoDraft
                            else -> JsonObject(emptyMap())
                        }
                        session.run(action, args) { result ->
                            if (action == "cache.clear") selected = selected - (result["cleared"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }.toSet()
                        }
                    })
            }
            val open = detail
            CouiBottomSheet(show = open != null, title = stringResource(Res.string.sys_panel_log_detail),
                subtitle = open?.let { systemTime(it.systemLong("at")) + " · " + it.systemText("level") },
                onDismiss = { detail = null }) {
                if (open != null) {
                    val json = open
                    val request = json.systemText("kind") == "request" || json.systemText("method").isNotBlank() && json.systemText("url").isNotBlank()
                    var pretty by remember(open) { mutableStateOf(true) }
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        CardListGroup { item { SwitchPreference(title = stringResource(Res.string.sys_panel_log_pretty), checked = pretty, onCheckedChange = { pretty = it }) } }
                    }
                    val reqRaw = json.systemText("reqBody")
                    val respRaw = if (request) json.systemText("respBody") else json.systemText("detail").ifBlank { json.systemText("extra") }
                    val reqInfo = listOfNotNull(json.systemText("method").takeIf(String::isNotBlank), json.systemText("api").takeIf(String::isNotBlank), json.systemText("url").takeIf(String::isNotBlank),
                        json["reqHeaders"]?.jsonPrimitive?.contentOrNull.orEmpty().takeIf(String::isNotBlank)?.let { stringResource(Res.string.sys_panel_log_headers) + "\n" + it })
                        .filter(String::isNotBlank).joinToString("\n")
                    val respInfo = listOfNotNull(json["status"]?.takeUnless { it == JsonNull }?.let { stringResource(Res.string.sys_panel_log_status, it.toString()) },
                        json.systemText("code").takeIf(String::isNotBlank)?.let { stringResource(Res.string.sys_panel_log_code, it) },
                        json.systemText("message"), json.systemText("transport")).filter(String::isNotBlank).joinToString("\n")
                    if (request) {
                        if (reqInfo.isNotBlank()) SystemLogDetailSection(stringResource(Res.string.sys_panel_log_request_info), reqInfo, pretty)
                        if (respInfo.isNotBlank()) SystemLogDetailSection(stringResource(Res.string.sys_panel_log_response_info), respInfo, pretty)
                        if (reqRaw.isNotBlank()) SystemLogDetailSection(stringResource(Res.string.sys_panel_log_request_body), reqRaw, pretty, json.systemFlag("reqTruncated"), copyable = true)
                        val metadataOnly = respRaw.trimStart().startsWith("{\"metadataOnly\"")
                        val response = when { metadataOnly -> stringResource(Res.string.sys_panel_log_metadata_only); respRaw.isBlank() -> stringResource(Res.string.sys_panel_log_empty); else -> respRaw }
                        if (response.isNotBlank()) SystemLogDetailSection(stringResource(Res.string.sys_panel_log_response_body), response, pretty,
                            json.systemFlag("respTruncated"), copyable = !metadataOnly)
                    } else {
                        val result = respRaw.ifBlank { json.systemText("text") }
                        if (result.isNotBlank()) SystemLogDetailSection(stringResource(Res.string.sys_panel_log_result), result, pretty,
                            copyable = true)
                    }
                }
            }
        }) {
        item("status") { PreferenceCategory(title = title) }
        when (route) {
            "logs" -> {
                item("log_filters") {
                    val labels = listOf(stringResource(Res.string.asp_cu_all_accounts)) + state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } }
                    AndroidSystemCard {
                        item { AndroidSystemDropdown(Res.string.asp_cu_account, labels, accountIndex, { accountIndex = it }) }
                        item { BasicComponent(summary = stringResource(Res.string.asp_cu_log_notice)) }
                        item { BasicComponent(summary = stringResource(Res.string.asp_clog_search_syntax)) }
                    }
                    ChipTabRow(tabs = listOf(Res.string.asp_cu_all_logs, Res.string.asp_cu_requests, Res.string.asp_cu_events, Res.string.asp_cu_errors).map { stringResource(it) },
                        selectedTabIndex = kind, onTabSelected = { kind = it }, modifier = Modifier.padding(bottom = 16.dp))
                    ChipTabRow(tabs = listOf(Res.string.asp_cu_all_logs, Res.string.asp_cu_category_network, Res.string.asp_cu_category_task, Res.string.asp_cu_category_action,
                        Res.string.asp_cu_category_background, Res.string.asp_cu_category_notification, Res.string.asp_cu_category_battery, Res.string.asp_cu_category_lifecycle).map { stringResource(it) },
                        selectedTabIndex = category, onTabSelected = { category = it }, modifier = Modifier.padding(bottom = 16.dp))
                    AndroidSystemCard {
                        item { SwitchPreference(title = stringResource(Res.string.asp_cu_log_current_session), checked = currentSession, onCheckedChange = { currentSession = it }) }
                        item { SwitchPreference(title = stringResource(Res.string.asp_clog_detail_title),
                            summary = stringResource(if (session.data.systemFlag("detail")) Res.string.asp_clog_detail_on else Res.string.asp_clog_detail_off),
                            checked = session.data.systemFlag("detail"), enabled = !session.busy, onCheckedChange = {
                                if (it) confirmation = "logs.detail" else session.run("logs.detail", systemArgs("enabled" to JsonPrimitive(false)))
                            }) }
                    }
                }
                val account = state.accounts.getOrNull(accountIndex - 1)?.id
                val categoryId = listOf("", "network", "task", "action", "background", "notification", "battery", "lifecycle").getOrElse(category) { "" }
                val rows = logRows.filter { row ->
                    (account == null || row.systemText("accountId") == account) &&
                        (kind == 0 || kind == 1 && row.systemText("kind") == "request" || kind == 2 && row.systemText("kind") == "event" || kind == 3 && row.systemText("level") == "err") &&
                        (categoryId.isEmpty() || row.systemText("category") == categoryId) &&
                        (!currentSession || row.systemText("sessionId") == session.data.systemText("session")) &&
                        (session.readArgs.systemText("search") == search)
                }
                item("log_count") { Text(stringResource(Res.string.sys_count, rows.size), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp)) }
                rows.forEachIndexed { index, row -> item("log_" + row.systemText("id") + index) {
                    AndroidSystemCard { item { BasicComponent(title = row.systemText("title"), summary = listOf(systemTime(row.systemLong("at")), row.systemText("category"),
                        row.systemText("level"), row.systemText("detail")).filter(String::isNotBlank).joinToString(" · "), onClick = { detail = row }) } }
                } }
                if (rows.isEmpty()) item("log_empty") { EmptyState(title = stringResource(Res.string.asp_cu_empty), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                item("log_more") { AndroidSystemCard {
                    if (session.data.systemText("next").isNotEmpty()) item { AndroidSystemAction(Res.string.sys_load_more,
                        { session.refresh(systemArgs("after" to JsonPrimitive(session.data.systemText("next")), "search" to JsonPrimitive(search))) }, !session.busy) }
                    item { AndroidSystemAction(Res.string.asp_cu_export, { session.run("logs.export") }, !session.busy) }
                    item { AndroidSystemAction(Res.string.asp_cu_clear_logs, { confirmation = "logs.clear" }, !session.busy) }
                } }
            }
            "cache" -> {
                val rows = session.data.systemRows("categories")
                val complete = rows.isNotEmpty() && rows.all { it["bytes"] is JsonPrimitive && it["bytes"] != JsonNull }
                item("cache_overview") { AndroidSystemCard {
                    item { BasicComponent(title = stringResource(Res.string.asp_cu_cache_total), summary = if (complete) rows.sumOf { it.systemLong("bytes") }.toString() else stringResource(Res.string.asp_unknown)) }
                    item { AndroidSystemAction(Res.string.asp_cu_cache_recount, { session.refresh() }, !session.busy) }
                } }
                item("cache_notice") { AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cu_storage_notice)) } } }
                val specs = listOf(
                    Triple("temporary", Res.string.asp_cu_temporary, Res.string.asp_cu_cache_temporary_hint),
                    Triple("battery", Res.string.asp_cu_battery_history, Res.string.asp_cu_cache_battery_hint),
                    Triple("charge", Res.string.asp_cu_charge_history, Res.string.asp_cu_cache_charge_hint),
                    Triple("estimate", Res.string.asp_cu_charge_estimate, Res.string.asp_cu_cache_estimate_hint),
                    Triple("logs", Res.string.asp_cu_log_storage, Res.string.asp_cu_cache_logs_hint),
                    Triple("webcache", Res.string.asp_cu_webcache, Res.string.asp_cu_cache_webcache_hint),
                    Triple("archives", Res.string.asp_cu_battery_archives, Res.string.asp_cu_cache_section_protected_hint),
                    Triple("protected", Res.string.asp_cu_protected, Res.string.asp_cu_cache_section_protected_hint),
                )
                specs.forEach { (id, label, hint) -> item("cache_" + id) {
                    val row = rows.firstOrNull { it.systemText("id") == id }
                    val size = if (row?.get("bytes") is JsonPrimitive && row["bytes"] != JsonNull)
                        stringResource(Res.string.sys_cache_size, row.systemText("bytes"), row.systemText("files")) else stringResource(Res.string.asp_cu_storage_incomplete)
                    AndroidSystemCard { item { CheckboxPreference(title = stringResource(label), summary = size + "\n" + stringResource(hint),
                        checked = id in selected, enabled = row?.systemFlag("clearable") == true && !session.busy,
                        onCheckedChange = { selected = if (it) selected + id else selected - id }) } }
                } }
                item("cache_clear") { AndroidSystemCard { item { AndroidSystemAction(Res.string.asp_cu_cache_clear_selected,
                    { confirmation = "cache.clear" }, selected.isNotEmpty() && !session.busy) } } }
            }
            "automation" -> item("automation_form") { AndroidAutomationForm(state, session, autoDraft, { autoDraft = it }, { confirmation = "automation.save" }) }
        }
    }
}

@Composable
private fun AndroidAutomationForm(state: AppState, session: AndroidSystemSession, draft: JsonObject, onDraft: (JsonObject) -> Unit, onSave: () -> Unit) {
    var selected by remember { mutableIntStateOf(0) }
    fun patch(key: String, value: JsonElement) { onDraft(JsonObject(draft + (key to value))) }
    val accounts = draft.systemRows("accounts")
    fun accountPatch(id: String, key: String, value: JsonElement) {
        patch("accounts", JsonArray(accounts.map { if (it.systemText("id") == id) JsonObject(it + (key to value)) else it }))
    }
    val labels = state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } }
    val ready = session.loaded && !session.busy
    Column {
        AndroidSystemCard { item { BasicComponent(summary = stringResource(Res.string.asp_cu_auto_notice)) } }
        PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_global))
        AndroidSystemCard {
            item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_enabled), summary = stringResource(Res.string.asp_cu_auto_enabled_hint), checked = draft.systemFlag("enabled"), enabled = ready,
                onCheckedChange = { patch("enabled", JsonPrimitive(it)) }) }
            item { InputPreference(value = draft.systemText("time"), onValueChange = { patch("time", JsonPrimitive(it.take(5))) },
                title = stringResource(Res.string.asp_cu_auto_time), hint = stringResource(Res.string.asp_cu_auto_time_hint), maxCount = 5, enabled = ready) }
            item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_random_enabled), checked = draft.systemFlag("random"), enabled = ready,
                onCheckedChange = { patch("random", JsonPrimitive(it)) }) }
            if (draft.systemFlag("random")) item { AndroidSystemDropdown(Res.string.asp_cu_auto_random_range,
                listOf(stringResource(Res.string.asp_cu_auto_random_minutes, 30), stringResource(Res.string.asp_cu_auto_random_minutes, 60)),
                if (draft.systemLong("range") == 60L) 1 else 0, { patch("range", JsonPrimitive(if (it == 1) 60 else 30)) }, ready) }
        }
        PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_scope_title))
        AndroidSystemHint(Res.string.asp_cu_auto_chip_hint)
        AndroidSystemCard {
            state.accounts.forEachIndexed { index, account -> item(key = account.id) {
                val row = accounts.firstOrNull { it.systemText("id") == account.id }
                BasicComponent(title = labels[index], summary = stringResource(when {
                    row?.systemFlag("sign") == true && row.systemFlag("tasks") -> Res.string.asp_cu_auto_scope_both
                    row?.systemFlag("sign") == true -> Res.string.asp_cu_auto_scope_sign
                    row?.systemFlag("tasks") == true -> Res.string.asp_cu_auto_scope_tasks
                    else -> Res.string.asp_cu_auto_scope_off
                }), endActions = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Chip(selected = row?.systemFlag("sign") == true, label = stringResource(Res.string.asp_cu_auto_chip_sign), onClick = {
                            if (ready && row?.systemFlag("available") == true) accountPatch(account.id, "sign", JsonPrimitive(!row.systemFlag("sign"))) })
                        Chip(selected = row?.systemFlag("tasks") == true, label = stringResource(Res.string.asp_cu_auto_chip_tasks), onClick = {
                            if (ready && row?.systemFlag("available") == true) accountPatch(account.id, "tasks", JsonPrimitive(!row.systemFlag("tasks"))) })
                    }
                })
            } }
            if (state.accounts.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.asp_cu_need_account)) }
            item { BasicComponent(summary = stringResource(Res.string.asp_cu_auto_tasks_hint)) }
        }
        PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_background_section))
        AndroidSystemCard { item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_background), summary = stringResource(Res.string.asp_cu_auto_background_hint),
            checked = draft.systemFlag("background"), enabled = ready, onCheckedChange = { patch("background", JsonPrimitive(it)) }) } }
        PreferenceCategory(title = stringResource(Res.string.asp_cu_auto_accounts))
        val selectedAccount = state.accounts.getOrNull(selected)
        val row = accounts.firstOrNull { it.systemText("id") == selectedAccount?.id }
        AndroidSystemCard {
            item { AndroidSystemDropdown(Res.string.asp_cu_auto_current_account, labels, selected, { selected = it }, ready && labels.isNotEmpty()) }
            item { InputPreference(value = row?.systemText("content").orEmpty(), onValueChange = { selectedAccount?.let { account -> accountPatch(account.id, "content", JsonPrimitive(it.take(2000))) } },
                title = stringResource(Res.string.asp_cu_auto_content), hint = stringResource(Res.string.asp_cu_auto_content_hint), maxCount = 2000, enabled = ready && row != null) }
            item { SwitchPreference(title = stringResource(Res.string.asp_cu_auto_delete), checked = row?.systemFlag("delete") == true, enabled = ready && row != null,
                onCheckedChange = { selectedAccount?.let { account -> accountPatch(account.id, "delete", JsonPrimitive(it)) } }) }
            item { InputPreference(value = row?.systemText("gap").orEmpty(), onValueChange = { value -> selectedAccount?.let { account ->
                accountPatch(account.id, "gap", JsonPrimitive(value.filter(Char::isDigit).take(5))) } },
                title = stringResource(Res.string.asp_cu_auto_gap), hint = stringResource(Res.string.asp_cu_auto_gap_hint), maxCount = 5, enabled = ready && row != null) }
            item { BasicComponent(summary = stringResource(Res.string.asp_cu_auto_scope_hint)) }
        }
        AndroidSystemCard {
            item { AndroidSystemAction(Res.string.asp_cu_save, onSave, ready && Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(draft.systemText("time")) &&
                accounts.all { it.systemText("gap").toIntOrNull()?.let { gap -> gap in 0..60000 } == true }) }
            item { BasicComponent(title = stringResource(Res.string.asp_cu_auto_last), summary = systemTime(draft.systemLong("lastAt")) + "\n" + draft.systemText("lastResult")) }
        }
    }
}

@Composable
private fun SystemLogDetailSection(title: String, raw: String, pretty: Boolean, truncated: Boolean = false, copyable: Boolean = false) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val shown = if (pretty) systemLogFormat(raw) else raw
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                if (copyable) TextButton(text = stringResource(Res.string.sys_panel_log_copy), onClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(raw))
                })
            }
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().background(COUITheme.colorScheme.container8, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(12.dp)) {
                Text(shown, Modifier.horizontalScroll(rememberScrollState()), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelPrimary, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            if (truncated) Text(stringResource(Res.string.sys_panel_log_truncated), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
        }
    }
}

private val systemLogFormatter = Json { prettyPrint = true }
private fun systemLogFormat(raw: String): String = runCatching {
    systemLogFormatter.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), Json.parseToJsonElement(raw))
}.getOrDefault(raw)

@Composable
internal fun AndroidSystemAction(text: StringResource, onClick: () -> Unit, enabled: Boolean = true) {
    LoadingButton(text = stringResource(text), onClick = onClick, isLoading = false, enabled = enabled,
        colors = ButtonDefaults.textButtonColorsPrimary(), modifier = Modifier.fillMaxWidth().padding(16.dp))
}

@Composable
internal fun AndroidSystemDropdown(title: StringResource, items: List<String>, selected: Int, onSelected: (Int) -> Unit, enabled: Boolean = true) {
    CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(title), items = items, selectedIndex = selected.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
        enabled = enabled && items.isNotEmpty(), onSelectedIndexChange = onSelected) }
}

@Composable
internal fun AndroidSystemHint(text: StringResource) {
    Text(stringResource(text), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 8.dp))
}
