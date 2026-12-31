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
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Download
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
import kotlin.math.roundToInt

@Composable
internal fun AndroidSystemUtilityPage(route: String, state: AppState, onBack: () -> Unit, modifier: Modifier, onOpen: (String) -> Unit = {}) {
    if (route == "automation") {
        AutomationSettingsPage(state, onBack, onOpen, modifier)
        return
    }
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
    var detail by remember { mutableStateOf<JsonObject?>(null) }
    val searchState = rememberToolbarSearchState()
    val detailedNetworkLogs = "logs.detail" in session.port.capabilities
    val title = stringResource(when (route) { "logs" -> Res.string.asp_cu_logs; "cache" -> Res.string.asp_cu_cache; else -> Res.string.asp_cu_automation })
    LaunchedEffect(session.data, session.readArgs) {
        if (route == "logs") {
            val generation = session.data.systemLong("generation")
            val page = session.data.systemRows("rows")
            logRows = if (session.readArgs.systemText("after").isBlank() || generation != logGeneration) page
                else (logRows + page).distinctBy { it.systemText("id") }
            logGeneration = generation
        }
    }
    LaunchedEffect(search) {
        if (route == "logs") {
            delay(250)
            session.refresh(systemArgs("search" to JsonPrimitive(search)))
        }
    }
    fun refresh() { session.refresh(systemArgs("search" to JsonPrimitive(search))) }
    val (pulling, pullRefresh) = rememberCouiPullRefresh(session.refreshing, ::refresh)
    CouiPage(title = title, modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar,
        actions = {
            if (route == "logs") IconButton(onClick = { searchState.expand() }, modifier = Modifier.toolbarSearchEntry(searchState)) { Icon(COUIIcons.Search, stringResource(Res.string.asp_cu_search_hint)) }
            IconButton(onClick = { refresh() }, modifier = if (route == "logs") Modifier.toolbarSearchItem(searchState) else Modifier) { Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cu_refresh)) }
            if (route == "logs") IconButton(onClick = { session.run("logs.export") }, enabled = !session.busy,
                modifier = Modifier.toolbarSearchItem(searchState)) {
                Icon(COUIIcons.Download, stringResource(Res.string.asp_cu_export))
            }
        }, refreshing = pulling, onRefresh = pullRefresh, topBarContainer = { topBar ->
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
                    else -> Res.string.sys_clear_body
                }), onDismissRequest = { confirmation = "" }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { confirmation = "" },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm)) {
                        val action = confirmation; confirmation = ""
                        val args = when (action) {
                            "cache.clear" -> systemArgs("ids" to JsonArray(selected.map(::JsonPrimitive)))
                            "logs.detail" -> systemArgs("enabled" to JsonPrimitive(true))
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
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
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
        if (!session.loaded) {
            item("utility_initial") { SystemInitialRead(session, ::refresh) }
            return@CouiPage
        }
        item("status") { PreferenceCategory(title = title) }
        when (route) {
            "logs" -> {
                item("log_filters") {
                    val labels = listOf(stringResource(Res.string.asp_cu_all_accounts)) + state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } }
                    AndroidSystemCard {
                        item { AndroidSystemDropdown(Res.string.asp_cu_account, labels, accountIndex, { accountIndex = it }) }
                    }
                    ChipTabRow(tabs = listOf(Res.string.asp_cu_all_logs, Res.string.asp_cu_requests, Res.string.asp_cu_events, Res.string.asp_cu_errors).map { stringResource(it) },
                        selectedTabIndex = kind, onTabSelected = { kind = it }, modifier = Modifier.padding(bottom = 4.dp))
                    ChipTabRow(tabs = listOf(Res.string.asp_cu_all_logs, Res.string.asp_cu_category_network, Res.string.asp_cu_category_task, Res.string.asp_cu_category_action,
                        Res.string.asp_cu_category_background, Res.string.asp_cu_category_notification, Res.string.asp_cu_category_battery, Res.string.asp_cu_category_lifecycle).map { stringResource(it) },
                        selectedTabIndex = category, onTabSelected = { category = it }, modifier = Modifier.padding(bottom = 16.dp))
                    DashboardCardVisibility(visible = detailedNetworkLogs) {
                        AndroidSystemCard {
                            item { SwitchPreference(title = stringResource(Res.string.asp_cu_log_current_session), checked = currentSession, onCheckedChange = { currentSession = it }) }
                            item { SwitchPreference(title = stringResource(Res.string.asp_clog_detail_title),
                                summary = stringResource(if (session.data.systemFlag("detail")) Res.string.asp_clog_detail_on else Res.string.asp_clog_detail_off),
                                checked = session.data.systemFlag("detail"), enabled = !session.busy, onCheckedChange = {
                                    if (it) confirmation = "logs.detail" else session.run("logs.detail", systemArgs("enabled" to JsonPrimitive(false)))
                                }) }
                        }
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
                rows.forEach { row -> item("log_" + row.systemText("id").ifBlank { row.systemText("at") + ":" + row.systemText("title") }) {
                    Box(Modifier.animateItem()) {
                        AndroidSystemCard { item { BasicComponent(title = row.systemText("title"), summary = listOf(systemTime(row.systemLong("at")), row.systemText("category"),
                            row.systemText("level"), row.systemText("detail")).filter(String::isNotBlank).joinToString(" · "), onClick = { detail = row }) } }
                    }
                } }
                if (rows.isEmpty()) item("log_empty") { EmptyState(title = stringResource(Res.string.asp_cu_empty), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                item("log_more") { AndroidSystemCard {
                    if (session.data.systemText("next").isNotEmpty()) item { AndroidSystemAction(Res.string.sys_load_more,
                        { session.refresh(systemArgs("after" to JsonPrimitive(session.data.systemText("next")), "search" to JsonPrimitive(search))) }, !session.refreshing) }
                    item { AndroidSystemAction(Res.string.asp_cu_clear_logs, { confirmation = "logs.clear" }, !session.busy) }
                } }
            }
            "cache" -> {
                val rows = session.data.systemRows("categories")
                val complete = rows.isNotEmpty() && rows.all { it["bytes"] is JsonPrimitive && it["bytes"] != JsonNull }
                item("cache_overview") { AndroidSystemCard {
                    item { BasicComponent(title = stringResource(Res.string.asp_cu_cache_total), summary = if (complete) systemByteSize(rows.sumOf { it.systemLong("bytes") }) else stringResource(Res.string.asp_unknown)) }
                    item { AndroidSystemAction(Res.string.asp_cu_cache_recount, { session.refresh() }, !session.refreshing) }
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
                        stringResource(Res.string.sys_cache_size, systemByteSize(row.systemLong("bytes")), row.systemText("files")) else stringResource(Res.string.asp_cu_storage_incomplete)
                    AndroidSystemCard { item { CheckboxPreference(title = stringResource(label), summary = size + "\n" + stringResource(hint),
                        checked = id in selected, enabled = row?.systemFlag("clearable") == true && !session.busy,
                        onCheckedChange = { selected = if (it) selected + id else selected - id }) } }
                } }
                item("cache_clear") { AndroidSystemCard { item { AndroidSystemAction(Res.string.asp_cu_cache_clear_selected,
                    { confirmation = "cache.clear" }, selected.isNotEmpty() && !session.busy) } } }
            }
        }
    }
}



private fun systemByteSize(bytes: Long): String {
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val shown = if (unit == 0) value.toLong().toString() else (((value * 10.0).roundToInt() / 10.0).toString().removeSuffix(".0"))
    return "$shown ${units[unit]}"
}


@Composable
private fun SystemLogDetailSection(title: String, raw: String, pretty: Boolean, truncated: Boolean = false, copyable: Boolean = false) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val shown = if (pretty) systemLogFormat(raw) else raw
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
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
