package io.github.lswlc33.zeehowebnext

import io.github.suqi8.coui.kmp.icon.extended.Search
import io.github.suqi8.coui.kmp.basic.toolbarSearchItem
import io.github.suqi8.coui.kmp.basic.toolbarSearchEntry
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.ChipTabRow
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TimePicker
import io.github.suqi8.coui.kmp.basic.TimeValue
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.LoadingPreferenceCategory
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.preference.CheckboxPreference
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh

/** 独立原生工具页；只有确认回调会写设置/清理/导出，读取不运行自动任务。 */
@Composable
fun CouiUtilityPage(
    id: String,
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    if (state.demo) {
        CouiPage(title = stringResource(when (id) { "cache" -> R.string.cu_cache; "automation" -> R.string.cu_automation; else -> R.string.cu_logs }),
            onBack = onBack, modifier = modifier) {
            item(key = "demo_native_blocked") {
                EmptyState(title = stringResource(R.string.cu_demo_native_blocked), modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
        }
        return
    }
    val identity = utilityIdentity(state)
    val secrets = state.accounts.map { it.token }
    val scope = rememberCoroutineScope()
    var busy by remember(id, identity) { mutableStateOf(false) }
    var refresh by remember(id, identity) { mutableIntStateOf(0) }
    var feedback by remember(id, identity) { mutableIntStateOf(0) }
    var rows by remember(id, identity) { mutableStateOf<List<CouiJournalRow>>(emptyList()) }
    var filtered by remember(id, identity) { mutableStateOf<List<CouiJournalRow>>(emptyList()) }
    var filteredQuery by remember(id, identity) { mutableStateOf("") }
    var cursor by remember(id, identity) { mutableStateOf("") }
    var generation by remember(id, identity) { mutableStateOf(-1L) }
    var loadingOlder by remember(id, identity) { mutableStateOf(false) }
    var logPageRun by remember(id, identity) { mutableIntStateOf(0) }
    var search by remember(id, identity) { mutableStateOf("") }
    // 搜索单独持有结果，退出搜索恢复用户原来加载到的位置，不把6000条塞进正常分页。
    var logSearchRows by remember(id, identity) { mutableStateOf<List<CouiJournalRow>>(emptyList()) }
    var logSearchQuery by remember(id, identity) { mutableStateOf("") }
    var logSearchScanned by remember(id, identity) { mutableIntStateOf(0) }
    var logSearching by remember(id, identity) { mutableStateOf(false) }
    var logSearchLimited by remember(id, identity) { mutableStateOf(false) }
    var logSearchFailure by remember(id, identity) { mutableIntStateOf(0) }
    val logSearchRun = listOf(id, identity, refresh, search.trim())
    val latestLogSearchRun by rememberUpdatedState(logSearchRun)
    // 用户要求：日志全文筛选改成 COUI 的「工具栏搜索」——搜索框从顶栏搜索图标里长出来，
    // 展开时工具栏其它图标缩小淡出（与 ColorOS 设置页一致），不再占用标题栏下方的固定位置。
    val logSearchState = io.github.suqi8.coui.kmp.basic.rememberToolbarSearchState()
    var logAccount by remember(id, identity) { mutableStateOf("*") }
    var logKind by remember(id, identity) { mutableIntStateOf(0) }
    var logCategory by remember(id, identity) { mutableStateOf("") }
    var logCurrentSession by remember(id, identity) { mutableStateOf(false) }
    // 详细模式是显式开关：读的是带 24 小时有效期的偏好，过期后这里也要显示为关。
    var logDetail by remember(id, identity) { mutableStateOf(AppLog.detailEnabled(context)) }
    // 当前启动会话取自 AppLog 的内存桥（sessionJson），随每次刷新重读，clear 换代后也不会拿旧 id 去比。
    var logSession by remember(id, identity) { mutableStateOf("") }
    var detail by remember(id, identity) { mutableStateOf<CouiJournalRow?>(null) }
    var pretty by remember(id, identity) { mutableStateOf(true) }
    // 请求体与返回体各自格式化：旧写法把整条日志 JSON 塞进「返回体」，
    // 于是「返回体」里同时有请求信息、请求体和响应，四段互相重复（用户指出的问题）。
    var prettyReq by remember(detail, pretty) { mutableStateOf<String?>(null) }
    var prettyResp by remember(detail, pretty) { mutableStateOf<String?>(null) }
    var sizes by remember(id, identity) { mutableStateOf<List<CouiStorageSize>>(emptyList()) }
    // 缓存页多选：只存分类 id，执行时再回到 sizes 里取，避免勾选态和重新统计后的新对象错位。
    var picked by remember(id, identity) { mutableStateOf<Set<String>>(emptySet()) }
    // 原版只在首次展示时默认勾选「建议清理」，之后的重新统计/清理不改变用户的选择。
    var pickedInitialized by remember(id, identity) { mutableStateOf(false) }
    var background by remember(id, identity) { mutableStateOf(false) }
    // 确认框弹出后就该记住用户要的是「开」还是「关」，不能在确认回调里硬编码 true。
    var backgroundWant by remember(id, identity) { mutableStateOf(true) }
    var baseline by remember(id, identity) { mutableStateOf<CouiAutoSnapshot?>(null) }
    var draft by remember(id, identity) { mutableStateOf<CouiAutoSnapshot?>(null) }
    var selectedAccount by remember(id, identity) { mutableStateOf(state.currentAccountId) }
    var confirmAction by remember(id, identity) { mutableStateOf("") }
    var timeDialog by remember(id, identity) { mutableStateOf(false) }
    var timeDraft by remember(id, identity) { mutableStateOf(TimeValue(9, 0)) }

    fun current() = utilityIdentity(repository.state.value) == identity
    LaunchedEffect(id, identity, refresh) {
        busy = true
        try {
            when (id) {
                "logs" -> {
                    logPageRun++
                    loadingOlder = false
                    val page = CouiLogReader.read(context, "", secrets)
                    // 会话 id 走 AppLog 的内存元数据：读日志的同一时刻取，避免和磁盘那页代次错开。
                    val session = withContext(Dispatchers.IO) { runCatching { JSONObject(AppLog.sessionJson(context)).optString("sessionId") }.getOrDefault("") }
                    if (!current()) return@LaunchedEffect
                    rows = page.rows; cursor = page.next; generation = page.generation
                    logSession = session
                }
                "cache" -> {
                    val found = CouiUtilityStorage.measure(context)
                    if (!current()) return@LaunchedEffect
                    sizes = found
                    // 重新统计后丢掉已不存在的可清理项：选中集不能包含一张不存在的卡片。
                    picked = picked.filterTo(linkedSetOf()) { selectedId -> selectedId in utilityClearableIds && found.any { size -> size.id == selectedId } }
                    // 首次展示默认勾选建议清理里大小已知的项（对齐原版 defaultsApplied）。
                    if (!pickedInitialized) {
                        picked = picked + found.filter { it.id in utilityRecommendedIds && it.id in utilityClearableIds && it.bytes != null }.map { it.id }
                        pickedInitialized = true
                    }
                }
                "automation" -> {
                    if (state.demo) {
                        baseline = null
                        draft = null
                    } else if (state.account != null) {
                        val found = CouiUtilityAutomation.read(context, state)
                        val backgroundOn = withContext(Dispatchers.IO) { NativeStore.backgroundEnabled(context) }
                        if (!current()) return@LaunchedEffect
                        baseline = found; draft = found
                        background = backgroundOn
                        if (found.accounts.none { it.id == selectedAccount }) selectedAccount = found.accounts.firstOrNull()?.id.orEmpty()
                    }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) feedback = R.string.cu_failed }
        finally { busy = false }
    }
    LaunchedEffect(logSearchRun) {
        if (id != "logs") return@LaunchedEffect
        val run = logSearchRun
        val query = search.trim()
        logSearchRows = emptyList(); logSearchQuery = query; logSearchScanned = 0
        logSearchLimited = false; logSearchFailure = 0; logSearching = query.isNotEmpty()
        if (query.isEmpty()) return@LaunchedEffect
        fun searchCurrent() = current() && latestLogSearchRun == run
        try {
            delay(150)
            CouiLogReader.search(context, query, secrets, current = ::searchCurrent) { progress ->
                currentCoroutineContext().ensureActive()
                if (!searchCurrent()) return@search
                logSearchRows = progress.matches
                logSearchScanned = progress.scanned
                logSearchLimited = progress.limited
                logSearching = !progress.complete
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: CouiLogSearch.Invalidated) {
            if (searchCurrent()) {
                // 清空日志/游标过期后不混合两代结果，提示用户刷新重搜。
                logSearchRows = emptyList(); logSearchScanned = 0
                logSearchFailure = R.string.clog_search_changed
            }
        } catch (_: Exception) {
            if (searchCurrent()) logSearchFailure = R.string.clog_search_failed
        } finally { if (searchCurrent()) logSearching = false }
    }
    LaunchedEffect(rows, search, logSearchRows, logSearchQuery, logAccount, logKind, logCategory, logCurrentSession, logSession) {
        if (id != "logs") return@LaunchedEffect
        val query = search.trim()
        val source = if (query.isEmpty()) rows else if (query == logSearchQuery) logSearchRows else emptyList()
        val visible = withContext(Dispatchers.Default) {
            val coroutine = currentCoroutineContext()
            source.filterIndexed { index, row ->
                if (index % 64 == 0) coroutine.ensureActive()
                (logAccount == "*" || row.accountId == logAccount || row.accountId == AppLog.networkAccountAlias(row.json.optString("sessionId"), logAccount)) &&
                    (logKind == 0 || logKind == 1 && row.kind == "request" || logKind == 2 && row.kind == "event" || logKind == 3 && row.level in listOf("err", "error", "warn")) &&
                    utilityLogCategoryMatches(logCategory, row.category, row.kind) &&
                    (!logCurrentSession || logSession.isNotEmpty() && row.json.optString("sessionId") == logSession)
            }
        }
        currentCoroutineContext().ensureActive()
        if (current()) { filtered = visible; filteredQuery = query }
    }
    LaunchedEffect(detail, pretty) {
        // 只取这一条日志自己的字段，分别格式化；请求体/返回体必须各自独立，
        // 不能把整条 journal 行（含 method/url/status）当返回体显示，
        // 否则四段内容互相重复（用户指出的问题）。
        val row = detail
        if (row == null || !pretty) return@LaunchedEffect
        val (req, resp) = withContext(Dispatchers.Default) {
            utilityFormatBody(row.json.optString("reqBody"), pretty) to
                utilityFormatBody(utilityResponseBody(row.json), pretty)
        }
        prettyReq = req
        prettyResp = resp
    }
    fun updateAccount(edit: (CouiAutoAccount) -> CouiAutoAccount) {
        draft = draft?.let { value -> value.copy(accounts = value.accounts.map { if (it.id == selectedAccount) edit(it) else it }) }
    }
    // 每账号 chip 直接改该账号的范围，不经过 selectedAccount：这让一屏内所有账号都能就地切换。
    fun updateAccountById(accountId: String, edit: (CouiAutoAccount) -> CouiAutoAccount) {
        draft = draft?.let { value -> value.copy(accounts = value.accounts.map { if (it.id == accountId) edit(it) else it }) }
    }
    /**
     * 后台同步写入的唯一点：调原生 NativeStore.setBackgroundEnabled + 启停已有轮询服务，
     * 写完立刻回读；回读不到目标值就只报「未完全确认」，不伪造成功。
     * 在协程里调用；返回 true 表示回读确认。身份失效时写入 R.string.cu_stale 并返回 false。
     */
    suspend fun writeBackground(want: Boolean): Boolean {
        val applied = withContext(Dispatchers.IO) {
            NativeStore.setBackgroundEnabled(context, want)
            if (NativeStore.backgroundEnabled(context) != want) return@withContext false
            if (want) { MonitorScheduler.ensure(context); MonitorService.start(context) }
            else { MonitorScheduler.cancel(context); MonitorService.stop(context) }
            NativeStore.backgroundEnabled(context) == want
        }
        if (!current()) { feedback = R.string.cu_stale; return false }
        if (applied) background = want
        feedback = if (!applied) R.string.cu_partial else if (want) R.string.cu_auto_background_on else R.string.cu_auto_background_off
        return applied
    }
    fun applyBackground(want: Boolean) {
        if (busy || repository.state.value.demo) return
        busy = true
        feedback = 0
        scope.launch {
            try { writeBackground(want) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current()) feedback = R.string.cu_partial }
            finally { busy = false }
        }
    }
    val accountDraft = draft?.accounts?.firstOrNull { it.id == selectedAccount }
    val accountLabels = listOf(stringResource(R.string.cu_all_accounts), stringResource(R.string.cu_application)) +
        state.accounts.map { CouiLogReader.safeText(context, it.name.ifBlank { it.userid }, secrets) }
    val accountIds = listOf("*", "") + state.accounts.map { it.id }
    val title = stringResource(when (id) { "cache" -> R.string.cu_cache; "automation" -> R.string.cu_automation; else -> R.string.cu_logs })
    val automationSummary = draft?.accounts?.joinToString("\n") { account ->
        val label = context.getString(if (!account.available || !account.participating) R.string.cu_auto_scope_off else utilityScopeLabel(account.sign, account.tasks))
        context.getString(R.string.cu_auto_scope_line, account.label, label)
    }.orEmpty()
    // 三段分组对齐原版 cache.js：建议清理默认勾选、按需清理默认不勾、受保护类别只能看。
    // webcache 只统计不清理（CouiUtilityStorage.clear 没有这个动作），所以单独走只读卡片。
    val recommended = sizes.filter { it.id in utilityRecommendedIds && it.id in utilityClearableIds }
    val optional = sizes.filter { it.id in utilityOptionalIds && it.id in utilityClearableIds }
    val measureOnly = sizes.filter { (it.id in utilityRecommendedIds || it.id in utilityOptionalIds) && it.id !in utilityClearableIds }
    val protectedSizes = sizes.filter { it.id !in utilityRecommendedIds && it.id !in utilityOptionalIds }
    val clearable = sizes.filter { it.id in utilityClearableIds && it.bytes != null }
    val pickedClearable = clearable.filter { it.id in picked }
    // bytes 为 null 的类别统计失败、救援归档与账号偏好本身不参与清理：都计入「另有部分未计入」。
    val totalBytes = sizes.mapNotNull { it.bytes }.sum()
    val totalPartial = sizes.any { it.bytes == null }
    val irreversiblePick = pickedClearable.any { it.id in utilityIrreversibleIds }

    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(busy) { refresh++ }
    CouiPage(
        title = title,
        modifier = modifier,
        onBack = onBack,
        actions = {
            if (id == "logs") {
                IconButton(
                    onClick = { logSearchState.expand() },
                    modifier = Modifier.toolbarSearchEntry(logSearchState),
                ) {
                    Icon(COUIIcons.Search, stringResource(R.string.cu_search_hint))
                }
            }
            // 刷新统一放顶栏（用户要求取消按钮式刷新），整页同时支持下拉刷新。
            IconButton(
                onClick = { refresh++ },
                enabled = !busy,
                modifier = if (id == "logs") Modifier.toolbarSearchItem(logSearchState) else Modifier,
            ) {
                Icon(COUIIcons.Refresh, stringResource(R.string.cu_refresh))
            }
        },
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        topBarContainer = if (id == "logs") {
            { topBar ->
                androidx.compose.foundation.layout.Box {
                    io.github.suqi8.coui.kmp.basic.ToolbarSearchAnchor(state = logSearchState) { topBar() }
                    io.github.suqi8.coui.kmp.basic.ToolbarFloatingSearchBar(
                        state = logSearchState,
                        modifier = Modifier.padding(top = androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()),
                    ) {
                        io.github.suqi8.coui.kmp.basic.SearchBar(
                            inputField = {
                                io.github.suqi8.coui.kmp.basic.InputField(
                                    query = search,
                                    onQueryChange = { search = it },
                                    onSearch = { logSearchState.collapse() },
                                    expanded = logSearchState.expanded,
                                    onExpandedChange = { if (it) logSearchState.expand() else logSearchState.collapse() },
                                    label = stringResource(R.string.cu_search_hint),
                                )
                            },
                            onExpandedChange = { if (it) logSearchState.expand() else logSearchState.collapse() },
                            expanded = logSearchState.expanded,
                            modifier = Modifier.fillMaxWidth(),
                            outsideEndAction = {
                                io.github.suqi8.coui.kmp.basic.CancelButton(
                                    onClick = { search = ""; logSearchState.collapse() },
                                    text = stringResource(R.string.coui_cancel),
                                )
                            },
                        ) {}
                    }
                }
            }
        } else {
            { topBar -> topBar() }
        },
        overlays = {
            // 用户要求：单条日志详情改底部面板，请求信息 / 返回信息 / 请求体 / 返回体分开展示，
            // 而不是把整条 JSON 一股脑塞进对话框。
            val open = detail
            CouiBottomSheet(
                show = open != null,
                title = stringResource(R.string.cu_log_details),
                subtitle = open?.let { utilityTime(it.at) + " · " + it.level },
                onDismiss = { detail = null },
            ) {
                val json = open?.json ?: JSONObject()
                if (open != null) {
                    // 按日志类型决定展示哪几段（用户要求）：
                    //  · 网络请求：请求信息 / 返回信息 / 请求体(有才显) / 返回体(有才显)
                    //  · 非请求(事件类)：只展示「结果」(detail/extra)，不显示请求信息与请求体
                    val isRequest = json.optString("kind") == "request" ||
                        (json.optString("method").isNotBlank() && json.optString("url").isNotBlank())
                    val reqRaw = json.optString("reqBody")
                    // 请求行只认 respBody：detail/extra 是事件类字段，混进来会盖住「空返回」的事实。
                    val respRaw = if (isRequest) json.optString("respBody") else utilityResponseBody(json)
                    val metadataOnly = isRequest && respRaw.trimStart().startsWith("{\"metadataOnly\"")
                    val responseTruncated = json.optBoolean("respTruncated")
                    val responseOmitted = remember(respRaw) {
                        respRaw.length in 1..512 && runCatching { JSONObject(respRaw).optBoolean("logBodyOmitted") }.getOrDefault(false)
                    }
                    val requestInfo = listOfNotNull(
                        json.optString("method").takeIf { it.isNotBlank() },
                        json.optString("api").takeIf { it.isNotBlank() },
                        json.optString("url").takeIf { it.isNotBlank() },
                        json.optString("reqHeaders").takeIf { it.isNotBlank() }?.let { stringResource(R.string.cu_log_headers) + "\n" + it },
                    ).joinToString("\n")
                    val responseInfo = listOfNotNull(
                        json.opt("status")?.takeUnless { it == JSONObject.NULL }?.let { stringResource(R.string.cu_log_status, it.toString()) },
                        json.optString("code").takeIf { it.isNotBlank() }?.let { stringResource(R.string.cu_log_code, it) },
                        json.optString("message").takeIf { it.isNotBlank() },
                        json.optString("transport").takeIf { it.isNotBlank() },
                    ).joinToString("\n")
                    // 顶部「格式化 JSON」单独一张卡：和下面正文分开，开关不会挤进日志内容里。
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
                        CardListGroup {
                            item {
                                SwitchPreference(checked = pretty, onCheckedChange = { pretty = it },
                                    title = stringResource(R.string.cu_format_json))
                            }
                        }
                    }
                    if (isRequest) {
                        if (requestInfo.isNotBlank()) LogDetailSection(stringResource(R.string.cu_log_request_info), requestInfo)
                        if (responseInfo.isNotBlank()) LogDetailSection(stringResource(R.string.cu_log_response_info), responseInfo)
                        if (reqRaw.isNotBlank()) LogDetailSection(stringResource(R.string.cu_log_request_body), prettyReq ?: reqRaw, code = true,
                        copyValue = reqRaw, truncated = json.optBoolean("reqTruncated"))
                        val shownResponse = when {
                            metadataOnly -> stringResource(R.string.cu_log_metadata_only)
                            respRaw.isBlank() -> stringResource(R.string.cu_log_empty_body)
                            else -> prettyResp ?: respRaw
                        }
                        if (shownResponse.isNotBlank()) LogDetailSection(stringResource(R.string.cu_log_response_body), shownResponse, code = true,
                            copyValue = respRaw.takeIf { !metadataOnly }, omittedByJournal = responseOmitted,
                            truncated = responseTruncated)
                    } else {
                        val body = prettyResp ?: respRaw
                        if (body.isNotBlank()) LogDetailSection(stringResource(R.string.cu_log_result), body,
                            code = body.trimStart().let { it.startsWith("{") || it.startsWith("[") })
                    }
                }
            }
            CouiOverlayDialog(
                show = timeDialog,
                title = stringResource(R.string.cu_auto_choose_time),
                onDismissRequest = { timeDialog = false },
                customContent = { TimePicker(value = timeDraft, onValueChange = { timeDraft = it }, is24Hour = true,
                    hourUnit = stringResource(R.string.cu_hour), minuteUnit = stringResource(R.string.cu_minute)) },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cu_cancel)) { timeDialog = false },
                    positive = DialogButtonBarAction(stringResource(R.string.cu_confirm), recommended = true) {
                        draft = draft?.copy(time = String.format(Locale.ROOT, "%02d:%02d", timeDraft.hour, timeDraft.minute)); timeDialog = false
                    },
                )
            }
            val confirmText = when (confirmAction) {
                "automation" -> draft?.let {
                    if (it.enabled) {
                        val time = if (it.randomEnabled) {
                            stringResource(R.string.cu_auto_random_time, it.time, it.randomRangeMinutes)
                        } else it.time
                        stringResource(R.string.cu_auto_confirm_enabled, time, automationSummary)
                    } else stringResource(R.string.cu_auto_confirm_disabled, automationSummary)
                }.orEmpty()
                "export" -> context.getString(R.string.cu_export_body)
                "temporary" -> context.getString(R.string.cu_clear_temp_body)
                "battery" -> context.getString(R.string.cu_clear_battery_body)
                "charge" -> context.getString(R.string.cu_clear_charge_body)
                "estimate" -> context.getString(R.string.cu_clear_estimate_body)
                "logs" -> context.getString(R.string.cu_clear_logs_body)
                // 批量清理把「不可逆项」单独写一行警告，与原版 cache-confirm 的 danger 提示一致。
                "cache_selected" -> context.getString(R.string.cu_cache_confirm_body,
                    pickedClearable.joinToString("\n") { context.getString(it.title) },
                    context.getString(if (irreversiblePick) R.string.cu_cache_confirm_irreversible else R.string.cu_cache_confirm_safe))
                "background" -> context.getString(R.string.cu_auto_background_confirm_body)
                else -> ""
            }
            CouiOverlayDialog(
                show = confirmAction.isNotEmpty(),
                title = stringResource(when (confirmAction) {
                    "automation" -> R.string.cu_auto_confirm_title; "export" -> R.string.cu_export_title
                    "cache_selected" -> R.string.cu_cache_confirm_title; "background" -> R.string.cu_auto_background_confirm_title
                    else -> R.string.cu_clear_title
                }),
                summary = confirmText,
                onDismissRequest = { if (!busy) confirmAction = "" },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cu_cancel), enabled = !busy) {
                        // 取消自动任务确认时把草稿还原成原生现值，避免「界面已开/关但没写进去」的错觉。
                        if (confirmAction == "automation") draft = baseline
                        confirmAction = ""
                    },
                    positive = DialogButtonBarAction(stringResource(R.string.cu_confirm), enabled = !busy, recommended = true) {
                        val action = confirmAction
                        val frozenBaseline = baseline
                        val frozenDraft = draft
                        // 批量清理的目标集合在确认时就冻结：确认框背后再勾选/取消不再影响这次执行。
                        val frozenPicks = pickedClearable.map { it.id }
                        confirmAction = ""
                        busy = true
                        feedback = 0
                        scope.launch {
                            var cleaned = false
                            try {
                                if (!current()) { feedback = R.string.cu_stale; return@launch }
                                when (action) {
                                    "automation" -> {
                                        if (repository.state.value.demo || frozenBaseline == null || frozenDraft == null) return@launch
                                        val saved = CouiUtilityAutomation.save(context, frozenBaseline, frozenDraft) { current() && !repository.state.value.demo }
                                        if (!current()) { feedback = R.string.cu_stale; return@launch }
                                        feedback = if (saved) R.string.cu_saved else R.string.cu_partial
                                        refresh++
                                    }
                                    "export" -> {
                                        val receipt = withContext(Dispatchers.IO) { AppLogExport.export(context) }
                                        if (current()) feedback = if (receipt.isNotBlank()) R.string.cu_exported else R.string.cu_failed
                                    }
                                    "background" -> {
                                        // 后台同步是全局原生开关：写前用 current() 冻结本页身份，写后回读到目标值才算成功。
                                        writeBackground(backgroundWant)
                                    }
                                    "cache_selected" -> {
                                        val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                                        if (!current()) { feedback = R.string.cu_stale; return@launch }
                                        val done = mutableListOf<String>()
                                        for (target in frozenPicks) {
                                            if (!current()) { feedback = R.string.cu_stale; return@launch }
                                            // 单项失败不终止其余分类：原版也是逐项执行后汇总 done/failed。
                                            try { CouiUtilityStorage.clear(context, target, captured); done += target }
                                            catch (cancelled: CancellationException) { throw cancelled }
                                            catch (_: Exception) { }
                                        }
                                        cleaned = done.isNotEmpty()
                                        if (!current()) { feedback = R.string.cu_stale; return@launch }
                                        picked = picked - done.toSet()
                                        sizes = CouiUtilityStorage.measure(context)
                                        if (done.size == frozenPicks.size) feedback = R.string.cu_cleared
                                        else if (cleaned) feedback = R.string.cu_cache_cleared_partial
                                        else feedback = R.string.cu_partial
                                        // 清空日志会换 sessionId，日志页必须重读；批量里也可能包含 logs。
                                        if ("logs" in done) refresh++
                                    }
                                    else -> {
                                        val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                                        if (!current()) { feedback = R.string.cu_stale; return@launch }
                                        CouiUtilityStorage.clear(context, action, captured)
                                        cleaned = true
                                        if (!current()) { feedback = R.string.cu_stale; return@launch }
                                        sizes = CouiUtilityStorage.measure(context)
                                        // 在日志页清空后必须重读一次：AppLog.clear 会换 sessionId，旧页和新会话不可混在同一列表里。
                                        if (action == "logs") refresh++
                                        feedback = R.string.cu_cleared
                                    }
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { if (current()) feedback = if (cleaned) R.string.cu_cleared_unmeasured else R.string.cu_partial }
                            finally { busy = false }
                        }
                    },
                )
            }
        },
    ) {
        item(key = "status") {
            LoadingPreferenceCategory(title = title, loading = busy, loadingText = if (busy) stringResource(R.string.cu_loading) else null)
            UtilityCard {
                // 刷新已统一到顶栏 + 下拉刷新；缓存页保留自己那颗「重新统计」（它带统计语义）。
                if (feedback != 0) item { BasicComponent(summary = stringResource(feedback)) }
            }
        }
        when (id) {
            "logs" -> {
                val visibleLogs = if (filteredQuery == search.trim()) filtered else emptyList()
                item(key = "log_filters") {
                    UtilityCard {
                        item { OverlayDropdownPreference(items = accountLabels, selectedIndex = accountIds.indexOf(logAccount).coerceAtLeast(0),
                            title = stringResource(R.string.cu_account), onSelectedIndexChange = { accountIds.getOrNull(it)?.let { value -> logAccount = value } }) }
                        item { BasicComponent(summary = stringResource(R.string.cu_log_notice)) }
                        item { BasicComponent(summary = stringResource(R.string.clog_search_syntax)) }
                    }
                    ChipTabRow(tabs = listOf(stringResource(R.string.cu_all_logs), stringResource(R.string.cu_requests), stringResource(R.string.cu_events), stringResource(R.string.cu_errors)),
                        selectedTabIndex = logKind, onTabSelected = { logKind = it }, modifier = Modifier.padding(bottom = 16.dp))
                    // 类别筛选对齐原版 DIAG_FILTERS：全部（空串）表示不按 category 收窄。
                    ChipTabRow(
                        tabs = utilityLogCategories.map { stringResource(it.second) },
                        selectedTabIndex = utilityLogCategories.indexOfFirst { it.first == logCategory }.coerceAtLeast(0),
                        onTabSelected = { logCategory = utilityLogCategories[it].first },
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                    // 「仅本次启动」是独立开关而不是第三个 chips：它和类别是叠加关系，原版也是两个分组。
                    UtilityCard {
                        item { SwitchPreference(checked = logCurrentSession, onCheckedChange = { logCurrentSession = it },
                            title = stringResource(R.string.cu_log_current_session),
                            summary = if (logSession.isEmpty()) stringResource(R.string.cu_log_current_session_missing) else stringResource(R.string.cu_log_current_session_hint),
                            enabled = logSession.isNotEmpty()) }
                        item { SwitchPreference(checked = logDetail, onCheckedChange = { on ->
                            AppLog.setDetailEnabled(context, on); logDetail = AppLog.detailEnabled(context) },
                            title = stringResource(R.string.clog_detail_title),
                            summary = stringResource(if (logDetail) R.string.clog_detail_on else R.string.clog_detail_off)) }
                    }
                }
                item(key = "log_count") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
                        Text(if (search.isBlank()) stringResource(R.string.cu_log_count, rows.size, visibleLogs.size)
                            else stringResource(if (logSearching) R.string.clog_search_progress else R.string.clog_search_count, visibleLogs.size, logSearchScanned),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        // 头部给时间窗口与请求/告警数量：6000 条被容量挤到不足一天时，用户要能看出来。
                        val window = remember(visibleLogs) { utilityLogWindow(visibleLogs) }
                        if (visibleLogs.isNotEmpty()) Text(
                            stringResource(R.string.clog_window, window.minutes, window.requests, window.warnings, window.errors),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        if (search.isNotBlank() && logSearchLimited) Text(stringResource(R.string.clog_search_limit, CouiLogSearch.MAX_ROWS),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        if (search.isNotBlank() && logSearchFailure != 0) Text(stringResource(logSearchFailure),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    }
                }
                visibleLogs.forEach { row -> item(key = row.id) {
                    UtilityCard {
                        item {
                            val requestTitle = CouiLogReader.requestSummary(row)
                            val status = row.json.optInt("status", 0)
                            val duration = row.json.optLong("durMs", 0)
                            val repeat = row.json.optLong("repeat", 0)
                            val repeatLabel = if (repeat > 0) stringResource(R.string.clog_repeat, repeat.toInt()) else null
                            // 行尾直接给状态码、耗时、合并次数：不点详情也能判断成功/慢/重复。
                            val tail = listOfNotNull(
                                status.takeIf { row.kind == "request" && it > 0 }?.toString(),
                                duration.takeIf { it > 0 }?.let { "$it ms" },
                                repeatLabel,
                            ).joinToString(" · ")
                            BasicComponent(title = requestTitle ?: row.title.ifBlank { row.category },
                                summary = listOfNotNull(
                                    requestTitle?.let { row.title.takeIf { it.isNotBlank() } },
                                    tail.takeIf { it.isNotEmpty() },
                                    utilityTime(row.at),
                                    stringResource(R.string.cu_level, row.level, row.category),
                                    row.account.ifBlank { stringResource(R.string.cu_application) },
                                ).joinToString("\n"), onClick = { detail = row })
                        }
                    }
                } }
                if (visibleLogs.isEmpty() && !busy && !logSearching && logSearchFailure == 0) item(key = "no_logs") { EmptyState(title = stringResource(R.string.cu_empty), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                item(key = "log_more") {
                    UtilityCard {
                        if (search.isBlank() && rows.size >= CouiLogSearch.MAX_ROWS && cursor.isNotBlank()) item { BasicComponent(summary = stringResource(R.string.clog_search_limit, CouiLogSearch.MAX_ROWS)) }
                        if (search.isBlank() && cursor.isNotBlank() && rows.size < CouiLogSearch.MAX_ROWS) item {
                            LoadingButton(text = stringResource(R.string.cu_load_more), isLoading = loadingOlder, enabled = !busy,
                                modifier = Modifier.fillMaxWidth().padding(16.dp), onClick = {
                                    if (!loadingOlder) {
                                        loadingOlder = true
                                        logPageRun++
                                        val pageRun = logPageRun
                                        val expectedRun = logSearchRun
                                        val expectedCursor = cursor
                                        val expectedGeneration = generation
                                        scope.launch {
                                            fun pageCurrent() = current() && logPageRun == pageRun && latestLogSearchRun == expectedRun && cursor == expectedCursor && generation == expectedGeneration
                                            try {
                                                val older = CouiLogReader.read(context, expectedCursor, secrets, minOf(120, CouiLogSearch.MAX_ROWS - rows.size))
                                                if (pageCurrent()) {
                                                    if (expectedGeneration == older.generation && (older.next.isEmpty() || older.next != expectedCursor && older.scanned > 0)) {
                                                        rows = (rows + older.rows).distinctBy { it.id }.take(CouiLogSearch.MAX_ROWS); cursor = older.next
                                                    } else refresh++
                                                }
                                            } catch (cancelled: CancellationException) { throw cancelled }
                                            catch (_: CouiLogSearch.Invalidated) { if (pageCurrent()) refresh++ }
                                            catch (_: Exception) { if (pageCurrent()) feedback = R.string.cu_failed }
                                            finally { if (current() && logPageRun == pageRun) loadingOlder = false }
                                        }
                                    }
                                })
                        }
                        item { LoadingButton(text = stringResource(R.string.cu_export), onClick = { confirmAction = "export" }, enabled = !busy && Build.VERSION.SDK_INT >= 29,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                        if (Build.VERSION.SDK_INT < 29) item { BasicComponent(summary = stringResource(R.string.cu_export_old_android)) }
                        // 页内清空走和缓存页同一条 confirmAction 通道（action = "logs"），确认框、忙碌锁和清理逻辑都不另起一套。
                        item { LoadingButton(text = stringResource(R.string.cu_clear_logs), onClick = { confirmAction = "logs" },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            enabled = !busy && rows.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                    }
                }
            }
            "cache" -> {
                // 顶部总览 + 重新统计（原版 cache-overview）：总大小只累计成功统计到的类别。
                item(key = "cache_overview") {
                    UtilityCard {
                        item { BasicComponent(title = stringResource(R.string.cu_cache_total),
                            // 对齐原版：全部类别都统计失败时给「—」，0 B 会被误读成真的没占用；
                            // 部分失败且有其余大小时，末尾补一行「另有部分数据未计入」。
                            summary = when {
                                busy -> stringResource(R.string.cu_loading)
                                totalBytes == 0L && totalPartial -> "\u2014"
                                totalPartial -> utilityBytes(totalBytes) + " · " + stringResource(R.string.cu_cache_total_partial)
                                else -> utilityBytes(totalBytes)
                            }) }
                        item { LoadingButton(text = stringResource(R.string.cu_cache_recount), onClick = { refresh++ }, isLoading = busy,
                            modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                    }
                }
                item(key = "cache_notice") { UtilityCard { item { BasicComponent(summary = stringResource(R.string.cu_storage_notice)) } } }
                // 三段分组与顺序对齐原版：建议清理 → 按需清理 → 不会清理（受保护类别只展示不勾选）。
                if (recommended.isNotEmpty()) item(key = "cache_recommended") {
                    PreferenceCategory(title = stringResource(R.string.cu_cache_section_recommended))
                    UtilitySectionHint(R.string.cu_cache_section_recommended_hint)
                }
                recommended.forEach { category -> item(key = category.id) { CachePickCard(category, busy, state, picked) { value ->
                    picked = if (value) picked + category.id else picked - category.id
                } } }
                if (optional.isNotEmpty()) item(key = "cache_optional") {
                    PreferenceCategory(title = stringResource(R.string.cu_cache_section_optional))
                    UtilitySectionHint(R.string.cu_cache_section_optional_hint)
                }
                optional.forEach { category -> item(key = category.id) { CachePickCard(category, busy, state, picked) { value ->
                    picked = if (value) picked + category.id else picked - category.id
                } } }
                // 只统计不清理的类别（网页快照）排在按需清理后，避免用户以为它也能在这里删。
                measureOnly.forEach { category -> item(key = category.id) {
                    UtilityCard {
                        item { BasicComponent(title = stringResource(category.title), enabled = false,
                            summary = (if (category.bytes == null || category.files == null) stringResource(R.string.cu_storage_incomplete)
                            else stringResource(R.string.cu_storage_size, utilityBytes(category.bytes), category.files)) +
                                "\n" + stringResource(utilityCategoryHint(category.id))) }
                    }
                } }
                if (protectedSizes.isNotEmpty()) item(key = "cache_protected") {
                    PreferenceCategory(title = stringResource(R.string.cu_cache_section_protected))
                    UtilitySectionHint(R.string.cu_cache_section_protected_hint)
                }
                protectedSizes.forEach { category -> item(key = category.id) {
                    UtilityCard {
                        // 受保护类别：不显示复选框，也不给清理入口，只能看大小。
                        item { BasicComponent(title = stringResource(category.title), enabled = false,
                            summary = if (category.bytes == null || category.files == null) stringResource(R.string.cu_storage_incomplete)
                            else stringResource(R.string.cu_storage_size, utilityBytes(category.bytes), category.files)) }
                    }
                } }
                item(key = "cache_clear_selected") {
                    UtilityCard {
                        item { BasicComponent(summary = if (pickedClearable.isEmpty()) stringResource(R.string.cu_cache_none_selected)
                            else stringResource(R.string.cu_cache_selected_count, pickedClearable.size)) }
                        item { LoadingButton(text = stringResource(R.string.cu_cache_clear_selected), isLoading = busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            // charge 类别要绑定当前车辆才有意义，未绑定车辆时不能勾选，也不能批量提交。
                            enabled = !busy && pickedClearable.isNotEmpty() && pickedClearable.none { it.id == "charge" && state.vehicle == null },
                            modifier = Modifier.fillMaxWidth().padding(16.dp), onClick = { confirmAction = "cache_selected" }) }
                    }
                }
            }
            "automation" -> {
                val config = draft
                item(key = "auto_notice") { UtilityCard { item { BasicComponent(summary = stringResource(R.string.cu_auto_notice)) } } }
                if (config == null) item(key = "auto_no_account") { EmptyState(title = stringResource(R.string.cu_need_account), modifier = Modifier.fillMaxWidth().padding(16.dp)) }
                else {
                    item(key = "auto_global") {
                        PreferenceCategory(title = stringResource(R.string.cu_auto_global))
                        UtilityCard {
                            item { SwitchPreference(checked = config.enabled, onCheckedChange = { on ->
                                // 用户反馈：这个开关点了没反应。它原先只改草稿，要再滚到下面点「保存」才生效。
                                // 原版切开关就去安排/取消计划，所以这里改成立刻进入确认流程（确认后即写原生）。
                                draft = draft?.copy(enabled = on)
                                confirmAction = "automation"
                            }, title = stringResource(R.string.cu_auto_enabled),
                                summary = stringResource(R.string.cu_auto_enabled_hint), enabled = !busy) }
                            item { BasicComponent(title = stringResource(R.string.cu_auto_time), summary = config.time + " · " + stringResource(R.string.cu_auto_time_hint),
                                enabled = !busy, onClick = { val values = config.time.split(':'); timeDraft = TimeValue(values[0].toInt(), values[1].toInt()); timeDialog = true }) }
                            item {
                                SwitchPreference(
                                    title = stringResource(R.string.cu_auto_random_enabled),
                                    checked = config.randomEnabled,
                                    enabled = !busy,
                                    onCheckedChange = { on -> draft = draft?.copy(randomEnabled = on) },
                                )
                            }
                            if (config.randomEnabled) item {
                                val ranges = listOf(NativeStore.AUTO_RANDOM_RANGE_SHORT, NativeStore.AUTO_RANDOM_RANGE_LONG)
                                CouiOverlayLifetime {
                                    OverlayDropdownPreference(
                                        title = stringResource(R.string.cu_auto_random_range),
                                        items = ranges.map { stringResource(R.string.cu_auto_random_minutes, it) },
                                        selectedIndex = ranges.indexOf(config.randomRangeMinutes),
                                        enabled = !busy,
                                        onSelectedIndexChange = { index -> draft = draft?.copy(randomRangeMinutes = ranges[index]) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "auto_scope") {
                        // 原版 autoScopeBlock：每账号一行、行尾两个 chip，一屏就能看到所有账号的范围，
                        // 不必先选中账号再拨开关。保存与回读仍走 CouiUtilityAutomation.save，逻辑不变。
                        PreferenceCategory(title = stringResource(R.string.cu_auto_scope_title))
                        UtilitySectionHint(R.string.cu_auto_chip_hint)
                        UtilityCard {
                            config.accounts.forEach { account ->
                                item(key = "scope_${account.id}") {
                                    BasicComponent(
                                        title = account.label,
                                        summary = if (!account.available || !account.participating) stringResource(R.string.cu_auto_scope_off)
                                        else stringResource(utilityScopeLabel(account.sign, account.tasks)),
                                        enabled = !busy && account.available,
                                        // chip 自身也要跟着 available 变灰：BasicComponent 的 enabled 只作用于整行点按。
                                        endActions = { AutoScopeChips(account, !busy && account.available) { sign, tasks ->
                                            updateAccountById(account.id) { it.copy(sign = sign, tasks = tasks) }
                                        } },
                                    )
                                }
                            }
                            // 公开风险说明放在卡片末尾：chips 只剩两个字，别把「可能自动发帖」藏起来。
                            item { BasicComponent(summary = stringResource(R.string.cu_auto_tasks_hint)) }
                        }
                    }
                    item(key = "auto_background") {
                        // 后台同步（原版 bgTaskSheet 的「后台」段，紧跟账号范围）：原生 NativeStore 全局开关 + 已有轮询服务。
                        // 开启需要在确认框里二次确认，关闭直接生效（与系统页一致）。
                        PreferenceCategory(title = stringResource(R.string.cu_auto_background_section))
                        UtilityCard {
                            item { SwitchPreference(checked = background, title = stringResource(R.string.cu_auto_background),
                                summary = stringResource(R.string.cu_auto_background_hint), enabled = !busy,
                                onCheckedChange = { on -> backgroundWant = on; feedback = 0; if (on) confirmAction = "background" else applyBackground(false) }) }
                        }
                    }
                    item(key = "auto_account") {
                        PreferenceCategory(title = stringResource(R.string.cu_auto_accounts))
                        UtilityCard {
                            item { OverlayDropdownPreference(items = config.accounts.map { it.label },
                                selectedIndex = config.accounts.indexOfFirst { it.id == selectedAccount }.coerceAtLeast(0), title = stringResource(R.string.cu_auto_current_account),
                                enabled = !busy, onSelectedIndexChange = { config.accounts.getOrNull(it)?.let { target -> selectedAccount = target.id } }) }
                            if (accountDraft?.available != true) item { BasicComponent(summary = stringResource(R.string.cu_auto_pool_unavailable)) }
                            else {
                                if (!accountDraft.participating) item { BasicComponent(summary = stringResource(R.string.cu_auto_pool_excluded)) }
                                item { InputPreference(value = accountDraft.content, onValueChange = { value -> updateAccount { it.copy(content = value.take(2000)) } },
                                    title = stringResource(R.string.cu_auto_content), hint = stringResource(R.string.cu_auto_content_hint), maxCount = 2000, enabled = !busy) }
                                item { SwitchPreference(checked = accountDraft.deleteAfterPost, onCheckedChange = { value -> updateAccount { it.copy(deleteAfterPost = value) } },
                                    title = stringResource(R.string.cu_auto_delete), enabled = !busy) }
                                item { InputPreference(value = accountDraft.gapMs, onValueChange = { value -> updateAccount { it.copy(gapMs = value.filter { char -> char in '0'..'9' }.take(5)) } },
                                    title = stringResource(R.string.cu_auto_gap), hint = stringResource(R.string.cu_auto_gap_hint), maxCount = 5, enabled = !busy) }
                                item { BasicComponent(summary = stringResource(R.string.cu_auto_scope_hint)) }
                            }
                        }
                    }
                    item(key = "auto_save") {
                        UtilityCard {
                            item { LoadingButton(text = stringResource(R.string.cu_save), isLoading = busy,
                                colors = ButtonDefaults.textButtonColorsPrimary(), modifier = Modifier.fillMaxWidth().padding(16.dp), onClick = {
                                val now = draft
                                if (now == null || now.accounts.any { it.available && (it.content.length > 2000 || it.gapMs.toIntOrNull()?.let { number -> number in 0..60000 } != true) })
                                    feedback = R.string.cu_auto_validation
                                else confirmAction = "automation"
                            }) }
                            item { BasicComponent(title = stringResource(R.string.cu_auto_last), summary = config.lastResult.ifBlank { stringResource(R.string.cu_auto_not_run) }) }
                            if (config.lastAt > 0) item { BasicComponent(summary = utilityTime(config.lastAt)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UtilityCard(content: CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

/** 当前这页日志覆盖的时间窗口和请求/告警数量；不足一天说明容量已经把更早的记录挤掉了。 */
private data class LogWindow(val minutes: Int, val requests: Int, val warnings: Int, val errors: Int)

private fun utilityLogWindow(rows: List<CouiJournalRow>): LogWindow {
    if (rows.isEmpty()) return LogWindow(0, 0, 0, 0)
    var newest = 0L
    var oldest = Long.MAX_VALUE
    var requests = 0
    var warnings = 0
    var errors = 0
    for (row in rows) {
        if (row.at > newest) newest = row.at
        if (row.at in 1 until oldest) oldest = row.at
        when (row.level) {
            "err", "error" -> errors++
            "warn" -> warnings++
        }
        if (row.kind == "request") requests++
    }
    val minutes = if (newest > oldest) ((newest - oldest) / 60_000L).toInt() else 0
    return LogWindow(minutes, requests, warnings, errors)
}

private const val LOG_PREVIEW_CHARS = 64_000

private fun utilityResponseBody(json: JSONObject): String = listOf("respBody", "detail", "extra")
    .firstNotNullOfOrNull { key -> json.optString(key).takeIf { it.isNotBlank() } }.orEmpty()

/** 只美化「一段正文」：能解析成 JSON 就缩进，否则原样返回（纯文本日志保持可读）。 */
private fun utilityFormatBody(raw: String, pretty: Boolean): String {
    if (!pretty || raw.length > LOG_PREVIEW_CHARS) return raw
    val text = raw.trim()
    if (text.isEmpty()) return ""
    return try {
        when {
            text.startsWith("{") -> JSONObject(text).toString(2)
            text.startsWith("[") -> JSONArray(text).toString(2)
            else -> raw
        }
    } catch (_: Exception) { raw }
}

/**
 * 日志详情面板里的一段：小标题 + 可选中的等宽正文。
 *
 * 排版统一走 Card + CardListGroup（和页面其它 COUI 卡片同一套圆角/分隔）；
 * 段内 16dp 内边距、段间 14dp 外边距，正文 14dp 宽度留白不贴边。
 * 正文若是 JSON（请求体 / 返回体）就做语法高亮，纯文本段保持单色。
 */
@Composable
private fun LogDetailSection(title: String, fullBody: String, code: Boolean = false, copyValue: String? = null, omittedByJournal: Boolean = false, truncated: Boolean = false) {
    // 正文一次性全量展示：不截预览、不做卡片内翻页；长度由页面滚动承担。
    val body = fullBody
    val trimmed = body.trimStart()
    val json = trimmed.startsWith("{") || trimmed.startsWith("[")
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
        CardListGroup {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 标题行右侧放复制：复制入口在顶部，正文全量展示、长就随页面滚。
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        if (copyValue != null) {
                            // 复制的是脱敏后的账本原文，不是页面预览。
                            SmallSecondaryButton(text = stringResource(R.string.cu_copy_all)) {
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                val clip = android.content.ClipData.newPlainText("log", copyValue)
                                if (Build.VERSION.SDK_INT >= 33) clip.description.extras = android.os.PersistableBundle().apply {
                                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                                cm?.setPrimaryClip(clip)
                                android.widget.Toast.makeText(context, R.string.cu_copied, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    // 正文区给一块带底色的「代码块」：深色主题下正文和高亮色同为浅色，
                    // 若与卡片背景同色会糊在一起（用户反馈看不清），所以垫一层 container8 + 圆角。
                    // 全量展示、不换行，长行横向滚动；纵向不做卡片内翻页，交给整页滚动。
                    val hScroll = rememberScrollState()
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(COUITheme.colorScheme.container8)
                            .padding(10.dp),
                    ) {
                        Box(Modifier.fillMaxWidth().horizontalScroll(hScroll)) {
                            SelectionContainer {
                                when {
                                    json -> Text(utilityJsonHighlighted(body), style = utilityMonoStyle(), softWrap = false)
                                    code -> Text(body, style = utilityMonoStyle(), softWrap = false)
                                    else -> Text(body, style = utilityMonoStyle(), softWrap = false)
                                }
                            }
                        }
                    }
                    if (omittedByJournal) {
                        Text(stringResource(R.string.cld_response_omitted), style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                    }
                    if (truncated) {
                        Text(stringResource(R.string.cu_log_truncated), style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                    }
                }
            }
        }
    }
}

/** 正文统一等宽字体：JSON 缩进与请求头对齐才看得清。 */
@Composable
private fun utilityMonoStyle() = COUITheme.textStyles.bodyXS.copy(fontFamily = FontFamily.Monospace)

/**
 * JSON 语法高亮：键 / 字符串值 / 数字与布尔各用一种颜色。
 *
 * 为什么手写扫描而不是引入第三方高亮库：日志正文最大 64KB，简单状态机足够，
 * 而且颜色必须取自 COUI 主题槽位（深色下 primary/secondary 会自动换成高对比配色）。
 */
@Composable
private fun utilityJsonHighlighted(text: String): AnnotatedString {
    val colors = COUITheme.colorScheme
    // 高对比配色（用户反馈部分字段看不清）：键用主题色、字符串用主文字色（近白），
    // 数字/布尔/null 用主题色，标点用次级文字。全部比之前更亮，深色下也不会和代码块底色糊在一起。
    val keyStyle = SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium)
    val stringStyle = SpanStyle(color = colors.labelPrimary)
    val numberStyle = SpanStyle(color = colors.primary)
    val punctStyle = SpanStyle(color = colors.labelSecondary)
    return remember(text, colors.isDark, colors.primary, colors.secondary, colors.labelPrimary, colors.labelTertiary) {
        buildAnnotatedString {
            var i = 0
            val n = text.length
            while (i < n) {
                val c = text[i]
                when {
                    // 字符串：向后找未转义的结束引号，再看后面是不是 ':' 判断键还是值。
                    c == '"' -> {
                        var j = i + 1
                        while (j < n && text[j] != '"') {
                            if (text[j] == '\\') j += 1
                            j += 1
                        }
                        val end = minOf(j + 1, n)
                        var k = end
                        while (k < n && text[k].isWhitespace()) k++
                        val isKey = k < n && text[k] == ':'
                        withStyle(if (isKey) keyStyle else stringStyle) { append(text.substring(i, end)) }
                        i = end
                    }
                    c.isDigit() || c == '-' -> {
                        var j = i + 1
                        while (j < n && (text[j].isDigit() || text[j] in ".eE+-")) j++
                        withStyle(numberStyle) { append(text.substring(i, j)) }
                        i = j
                    }
                    text.startsWith("true", i) -> { withStyle(numberStyle) { append("true") }; i += 4 }
                    text.startsWith("false", i) -> { withStyle(numberStyle) { append("false") }; i += 5 }
                    text.startsWith("null", i) -> { withStyle(numberStyle) { append("null") }; i += 4 }
                    c == '{' || c == '}' || c == '[' || c == ']' || c == ',' || c == ':' -> {
                        withStyle(punctStyle) { append(c) }
                        i += 1
                    }
                    else -> { append(c); i += 1 }
                }
            }
        }
    }
}

/** 分组小标题：PreferenceCategory 本身只有标题，说明行单独放，不塞进卡片。 */
@Composable
private fun UtilitySectionHint(text: Int) {
    Text(stringResource(text), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp).padding(bottom = 12.dp))
}

/** 每账号的两个范围 chip：对齐原版 autoScopeBlock 的 chip-btn，点哪个只切哪个。 */
@Composable
private fun AutoScopeChips(account: CouiAutoAccount, enabled: Boolean, onChange: (Boolean, Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip(selected = account.sign, onClick = { if (enabled) onChange(!account.sign, account.tasks) },
            label = stringResource(R.string.cu_auto_chip_sign), enabled = enabled)
        Chip(selected = account.tasks, onClick = { if (enabled) onChange(account.sign, !account.tasks) },
            label = stringResource(R.string.cu_auto_chip_tasks), enabled = enabled)
    }
}

/**
 * 缓存页的一张可勾选类别卡：标题 + 大小/说明 + 复选框。
 * bytes 为 null（统计失败）的类别不给勾选入口——宁可少清也不清一个大小未知的分类。
 */
@Composable
private fun CachePickCard(
    category: CouiStorageSize,
    busy: Boolean,
    state: CouiState,
    picked: Set<String>,
    onPicked: (Boolean) -> Unit,
) {
    val chargeBlocked = category.id == "charge" && state.vehicle == null
    UtilityCard {
        item {
            CheckboxPreference(
                title = stringResource(category.title),
                summary = (if (category.bytes == null || category.files == null) stringResource(R.string.cu_storage_incomplete)
                    else stringResource(R.string.cu_storage_size, utilityBytes(category.bytes), category.files)) +
                    "\n" + stringResource(utilityCategoryHint(category.id)),
                checked = category.id in picked,
                enabled = !busy && !chargeBlocked && category.bytes != null,
                onCheckedChange = { onPicked(it) },
            )
        }
        if (chargeBlocked) item { BasicComponent(summary = stringResource(R.string.cu_need_vehicle)) }
    }
}

/** 建议清理 / 按需清理的类别 id，对齐原版 cache.js 的 RECOMMENDED / OPTIONAL（webcache 对应 pageSnapshots）。 */
private val utilityRecommendedIds = setOf("temporary")
private val utilityOptionalIds = setOf("webcache", "battery", "charge", "estimate", "logs")
/** 真正有原生清理入口的类别；webcache 只统计（CouiUtilityStorage.clear 里没有这个动作），不能勾选。 */
private val utilityClearableIds = setOf("temporary", "battery", "charge", "estimate", "logs")
/** 删除后无法恢复的类别：原版把按需清理（除页面更新文件外）都算不可逆，确认框额外给警告。 */
private val utilityIrreversibleIds = utilityOptionalIds

/** 每类别的说明文案：原版 cache.js 的 LABELS[id][1] 对应项。 */
private fun utilityCategoryHint(id: String): Int = when (id) {
    "temporary" -> R.string.cu_cache_temporary_hint
    "webcache" -> R.string.cu_cache_webcache_hint
    "battery" -> R.string.cu_cache_battery_hint
    "archives" -> R.string.cu_cache_archives_hint
    "charge" -> R.string.cu_cache_charge_hint
    "estimate" -> R.string.cu_cache_estimate_hint
    "logs" -> R.string.cu_cache_logs_hint
    else -> R.string.cu_cache_protected_hint
}
private fun utilityIdentity(state: CouiState): List<String> = listOf(state.currentAccountId, state.selectedVin,
    state.accountEpoch.toString(), state.vehicleEpoch.toString(), state.demo.toString()) + state.accounts.flatMap { listOf(it.id, it.token, it.userid) }
private fun utilityScopeLabel(sign: Boolean, tasks: Boolean): Int = when {
    sign && tasks -> R.string.cu_auto_scope_both; sign -> R.string.cu_auto_scope_sign
    tasks -> R.string.cu_auto_scope_tasks; else -> R.string.cu_auto_scope_off
}

/**
 * 类别筛选项与原版 DIAG_FILTERS 一一对应：空串 = 全部。
 * 原版把 settings 并进「用户操作」、charge 并进「电量与充电」，这里用同一套复合规则，
 * 不是把两个 category 拆成两个 chip——日志页 chip 行已经够长，拆开只会让用户多点一次。
 */
private val utilityLogCategories: List<Pair<String, Int>> = listOf(
    "" to R.string.cu_all_logs,
    "network" to R.string.cu_category_network,
    "task" to R.string.cu_category_task,
    "action" to R.string.cu_category_action,
    "background" to R.string.cu_category_background,
    "notification" to R.string.cu_category_notification,
    "battery" to R.string.cu_category_battery,
    "lifecycle" to R.string.cu_category_lifecycle,
)

/** 旧记录可能没有 category；原版对这类行按 kind 回退（请求算网络），其余类别一律不匹配，避免整页乱入。 */
private fun utilityLogCategoryMatches(selected: String, category: String, kind: String): Boolean = when (selected) {
    "" -> true
    "action" -> category == "action" || category == "settings"
    "battery" -> category == "battery" || category == "charge"
    "network" -> if (category.isEmpty()) kind == "request" else category == "network"
    else -> category == selected
}

private fun utilityTime(at: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(at))
@Composable
private fun utilityBytes(bytes: Long): String {
    val units = listOf(R.string.cu_bytes, R.string.cu_kib, R.string.cu_mib, R.string.cu_gib)
    var value = bytes.coerceAtLeast(0).toDouble(); var index = 0
    while (value >= 1024 && index < units.lastIndex) { value /= 1024; index++ }
    return stringResource(R.string.cu_number_unit, NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(value), stringResource(units[index]))
}
