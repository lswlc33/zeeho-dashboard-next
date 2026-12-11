package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.BasicComponentDefaults
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.ChipTabRow
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Messages
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 每日签到与任务（原版 public/js/tasks.js 的原生重排）。
 *
 * 数据口径（全部来自真实接口，缺数据一律「—」，不拿样例冒充）：
 *   · 签到状态  GET tapi /v1.0/mine/cfmotoservermine/signin/count → {count 连签天数, signStatus}
 *     `signStatus == 1` 才是「今日已签」；其余值都不是已签证据（CouiTaskService.signed）。
 *   · 任务列表  GET tapi .../integral/getByUserId?userId= → data.ps0003_01_002_VOList[]
 *     每项 {code,name,integralNumber,integralType,remarks,completeFlag}，completeFlag "0" = 已完成。
 *   · 当前积分  integralTotal（任务接口自带；缺失回退 totalIntegral 的 integralTotal / availableIntegralTotal）。
 *   · 连签盲盒  count 的 count 天数 + 本地记账 NativeStore.prizeOn（"最近一次处理盲盒的日期"）。
 *     卡片候选状态沿用 blindboxRow；真正领取另核对 signin/info.signPrizeDate 等于北京当天。
 *
 * 分组排序（用户口径：主动未完成 → 主动已完成 → 被动未完成 → 被动已完成）：
 *   原版 tasks.js 的 bodyHtml() 并没有做这种排序——它按服务端返回顺序整列渲染，
 *   只用 stateChip() 标注「可完成 / 已完成 / 被动」，被动项还要 cfg.showPassive 打开才显示。
 *   本页按用户要求显式分组，并把已完成的组整体靠后、置灰；任务码分类仍用原版 ACTION 表。
 *   原版隐藏的三项（推荐注册 1012 / 优质图文 1017 / 注册 1001）这里同样不渲染。
 *
 * 页面账号范围（2026-12 用户口径）：顶部账号胶囊只切换**本页**的查看与操作目标，
 *   不切换全局当前账号／当前车辆，因为本页用途是逐个账号核对签到与任务，而不是换账户。
 *   其余页面（首页、爱车、我的）的账号切换仍然走 repository.selectAccount。
 *
 * 任务日志：只记本次会话（按账号分开）里真正发生过的刷新与执行结果，结构对齐原版
 *   log(msg, kind) → {t: HH:mm:ss, msg, kind}，条目上限同为 300；不伪造云端日志。
 *   展示按时间倒序（原版 paintLog 是正序，这里按用户要求倒序）。
 */
@Composable
fun CouiTasksPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier, onOpen: (String) -> Unit = {}) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    // 本页的「查看目标」只影响这一页：账号胶囊改 viewingId，不调用 repository.selectAccount，
    // 所以全局当前账号、车辆路由、其它页面和后台同步都保持不变。默认跟随全局当前账号。
    var viewingId by remember { mutableStateOf("") }
    val account = remember(viewingId, state.accounts, state.account) {
        state.accounts.firstOrNull { it.id == viewingId } ?: state.account
    }
    val accountEpoch = state.accountEpoch
    val identity = remember(account?.id, account?.token, account?.userid, accountEpoch) { account }
    val service = remember(repository) { CouiTaskService(context, repository) }
    val single = remember(repository) { CouiTaskSingleRunner(context, repository) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    var content by remember { mutableStateOf("") }
    var snapshot by remember(identity, accountEpoch) { mutableStateOf<CouiTaskService.Snapshot?>(null) }
    var claimedToday by remember(identity, accountEpoch) { mutableStateOf(false) }
    var prizeMessage by remember(identity, accountEpoch) { mutableStateOf<String?>(null) }
    var reading by remember(identity, accountEpoch) { mutableStateOf(false) }
    var running by remember(identity, accountEpoch) { mutableStateOf(false) }
    var runningCode by remember(identity, accountEpoch) { mutableStateOf("") }
    var refresh by remember(identity, accountEpoch) { mutableIntStateOf(0) }
    var confirmSign by remember(identity, accountEpoch) { mutableStateOf(false) }
    var confirmQuick by remember(identity, accountEpoch) { mutableStateOf(false) }
    var revealLog by remember(identity, accountEpoch) { mutableIntStateOf(0) }
    var runner by remember(identity, accountEpoch) { mutableStateOf<Job?>(null) }
    val noticeJob = remember(identity, accountEpoch) { Job(scope.coroutineContext[Job]) }
    // 日志按账号分开保存（原版每个账号一个 view.log），切账号不会串台。
    var logs by remember { mutableStateOf<Map<String, List<TaskLogLine>>>(emptyMap()) }
    DisposableEffect(identity, accountEpoch) {
        onDispose {
            runner?.cancel()
            noticeJob.cancel()
        }
    }

    // 结果只认「仍在账号列表里的同一目标」：目标正好是全局当前账号时再绑定当前会话代次，
    // 只是本页浏览的其它账号没有会话代次，改比账号条目（id/token/uid）。
    fun isCurrent(): Boolean = repository.state.value.let { live -> identity != null && !live.demo && CouiAccountNamePolicy.sameIdentity(live.accounts.firstOrNull { it.id == identity.id }, identity) && (!CouiAccountNamePolicy.sameIdentity(live.account, identity) || live.accountEpoch == accountEpoch) }
    val busy = reading || running || runningCode.isNotEmpty()

    fun append(key: String?, ids: List<Int>) {
        if (key == null) return
        val lines = ids.map { id ->
            TaskLogLine(LocalTime.now(), context.getString(id), noteKind(id))
        }
        if (lines.isEmpty()) return
        val old = logs[key].orEmpty() + lines
        // 原版 log(msg) 同样只保留最近 300 条。
        logs = logs + (key to if (old.size > 300) old.takeLast(300) else old)
    }

    LaunchedEffect(state.demo, identity, accountEpoch, refresh) {
        if (state.demo || identity == null || reading || running || runningCode.isNotEmpty()) return@LaunchedEffect
        reading = true
        try {
            val read = service.read(identity)
            if (isCurrent()) {
                snapshot = read
                claimedToday = withContext(Dispatchers.IO) {
                    NativeStore.prizeOn(context.applicationContext, identity.id, beijingDay())
                }
                if (!isCurrent()) return@LaunchedEffect
                append(identity.id, listOf(R.string.cat_task_log_read))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            snackbar.showSnackbar(context.getString(R.string.cat_task_read_failed))
            if (isCurrent()) append(identity.id, listOf(R.string.cat_task_read_failed))
        } finally {
            reading = false
        }
    }

    // 日志始终是列表最后一个业务项；共享 CouiPage 仅在其后补一个尾部留白项。
    LaunchedEffect(identity, accountEpoch, revealLog) {
        if (revealLog == 0) return@LaunchedEffect
        withFrameNanos { }
        if (isCurrent()) {
            listState.scrollToItem((listState.layoutInfo.totalItemsCount - 2).coerceAtLeast(0))
        }
    }

    fun runSignIn() {
        if (busy || runner?.isActive == true || identity == null || repository.state.value.demo ||
            !isCurrent() || CouiTaskService.signed(snapshot?.signin?.takeIf { it.ok }?.obj())) return
        runningCode = "signin"
        runner = scope.launch {
            try {
                // 只签到与回读，不执行发帖、点赞、分享或盲盒领取。
                val outcome = service.signIn(identity)
                if (!isCurrent()) return@launch
                snapshot = outcome.snapshot
                append(identity.id, outcome.notes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) append(identity.id, listOf(R.string.cat_task_sign_failed))
            } finally {
                if (isCurrent()) runningCode = ""
            }
        }
    }

    fun runQuick() {
        if (busy || runner?.isActive == true || identity == null || repository.state.value.demo ||
            !isCurrent()) return
        running = true
        revealLog++
        val actualContent = content
        runner = scope.launch {
            try {
                // 一键完成 = 签到 + 未完成主动任务 + 收尾复核 + 符合资格时领取盲盒。
                val outcome = service.runDaily(actualContent, identity)
                if (!isCurrent()) return@launch
                snapshot = outcome.snapshot
                claimedToday = withContext(Dispatchers.IO) {
                    NativeStore.prizeOn(context.applicationContext, identity.id, beijingDay())
                }
                if (!isCurrent()) return@launch
                append(identity.id, outcome.notes)
                prizeMessage = outcome.prizeMessage
                outcome.prizeMessage?.let { message ->
                    scope.launch(noticeJob) { if (isCurrent()) snackbar.showSnackbar(message) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) append(identity.id, listOf(R.string.cat_task_failed))
            } finally {
                if (isCurrent()) {
                    running = false
                    revealLog++
                }
            }
        }
    }

    fun runPrize() {
        if (busy || runner?.isActive == true || identity == null || repository.state.value.demo ||
            !isCurrent()) return
        runningCode = "prize"
        runner = scope.launch {
            try {
                val outcome = service.claimPrize(identity)
                if (!isCurrent()) return@launch
                snapshot = outcome.snapshot
                claimedToday = withContext(Dispatchers.IO) {
                    NativeStore.prizeOn(context.applicationContext, identity.id, beijingDay())
                }
                if (!isCurrent()) return@launch
                append(identity.id, outcome.notes)
                prizeMessage = outcome.prizeMessage
                outcome.prizeMessage?.let { message ->
                    scope.launch(noticeJob) { if (isCurrent()) snackbar.showSnackbar(message) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) {
                    append(identity.id, listOf(R.string.cfr_task_prize_failed))
                    prizeMessage = context.getString(R.string.cfr_task_prize_failed)
                    scope.launch(noticeJob) { if (isCurrent()) snackbar.showSnackbar(context.getString(R.string.cfr_task_prize_failed)) }
                }
            } finally {
                if (isCurrent()) runningCode = ""
            }
        }
    }

    fun runOne(code: String) {
        if (busy || runner?.isActive == true || identity == null || repository.state.value.demo ||
            !isCurrent()) return
        runningCode = code
        val actualContent = content
        runner = scope.launch {
            try {
                val notes = single.complete(code, actualContent, identity)
                if (!isCurrent()) return@launch
                append(identity.id, notes)
                // 复核读数失败只影响展示，不把本轮结果改写成失败。
                val read = try {
                    service.read(identity)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (isCurrent() && read != null) snapshot = read
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent()) append(identity.id, listOf(R.string.cat_task_failed))
            } finally {
                if (isCurrent()) runningCode = ""
            }
        }
    }

    val accounts = state.accounts
    // 账号胶囊用统一显示名（用户名优先，不显示「测试账号」或账号 ID）。
    val labels = accounts.mapIndexed { index, account -> homeAccountLabel(account, state, index) }

    // 下拉刷新令牌：isRefreshing 一定能翻转，不会把页面卡在 Refreshing。
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(busy) { refresh++ }

    CouiPage(
        title = stringResource(R.string.cat_task_title),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        listState = listState,
        actions = {
            // 用户要求：设置与通知从页面正文挪到顶栏右上角的小图标。
            // 允许只读刷新期间打开设置；写操作执行中仍禁止离页按钮。
            val canOpenSettings = !running && runningCode.isEmpty()
            IconButton(onClick = { onOpen("automation") }, enabled = canOpenSettings) {
                Icon(COUIIcons.Settings, stringResource(R.string.me_bg_tasks))
            }
            IconButton(onClick = { onOpen("notifications") }, enabled = canOpenSettings) {
                Icon(COUIIcons.Messages, stringResource(R.string.me_bg_notify))
            }
        },
        // 下拉刷新只重读本机任务快照；执行中不放开，避免读与写抢同一份状态。
        // 下拉刷新：用共享令牌封装，避免「加载中下拉一次 → isRefreshing 无法翻转 → 永久吞滚动」。
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            CouiOverlayDialog(
                show = confirmSign,
                title = stringResource(R.string.ctp_sign),
                summary = stringResource(R.string.cat_task_signin_confirm),
                onDismissRequest = { confirmSign = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cat_cancel), onClick = { confirmSign = false }),
                    positive = DialogButtonBarAction(
                        stringResource(R.string.cat_confirm),
                        enabled = !busy && !state.demo && identity != null,
                        recommended = true,
                        onClick = { confirmSign = false; runSignIn() },
                    ),
                )
            }
            QuickDialog(
                show = confirmQuick,
                content = content,
                onContentChange = { content = it },
                busy = busy || state.demo,
                onDismiss = { if (!busy) confirmQuick = false },
                onConfirm = { confirmQuick = false; runQuick() },
            )
        },
    ) {
        if (accounts.size >= 1) item(key = "accounts") {
            // 这里的胶囊只切换本页的查看与操作目标，不调用 repository.selectAccount：
            // 全局当前账号、当前车辆、其它页面与后台同步都保持原样。
            ChipTabRow(
                tabs = labels,
                selectedTabIndex = accounts.indexOfFirst { it.id == account?.id }.coerceAtLeast(0),
                onTabSelected = { index ->
                    val target = accounts.getOrNull(index) ?: return@ChipTabRow
                    if (busy || target.id == account?.id) return@ChipTabRow
                    viewingId = target.id
                    // 日志本来就按账号分开记，这一条写在目标账号自己的日志里。
                    append(target.id, listOf(R.string.cat_task_log_switch))
                },
                enabled = !busy,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Text(
                stringResource(R.string.cat_task_scope_hint),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelTertiary,
                modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp).padding(bottom = 12.dp),
            )
        }

        val signData = snapshot?.signin?.takeIf { it.ok }?.obj()
        val signed = CouiTaskService.signed(signData)
        val days = signData?.let { ApiClient.nonNegativeInt(it, "count") } ?: -1
        // 当前积分：任务接口自带的 integralTotal 优先，缺失回退 integral_total 的总分。
        // 注意 LazyListScope 里不是 @Composable，所以文案一律在 item { } 内部用 stringResource 取。
        val taskPoints = snapshot?.tasks?.takeIf { it.ok }?.obj()
            ?.couiText("integralTotal", fallback = "")?.takeIf { it.isNotBlank() }
        val totalPoints = snapshot?.integral?.takeIf { it.ok }?.obj()
            ?.couiText("integralTotal", "availableIntegralTotal", fallback = "")?.takeIf { it.isNotBlank() }
        val points = taskPoints ?: totalPoints

        // 1. 签到状态 + 连签天数 + 当前积分，右侧仅执行「签到」。
        item(key = "signin") {
            val known = when {
                identity == null -> stringResource(R.string.cat_task_none_short)
                signData == null -> stringResource(R.string.cat_task_unknown)
                signed -> stringResource(R.string.cat_task_signed)
                else -> stringResource(R.string.cat_task_unsigned)
            }
            val unknown = stringResource(R.string.cat_task_unknown)
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.cat_task_sign_status), style = COUITheme.textStyles.headlineS)
                            Spacer(Modifier.width(8.dp))
                            Text(known, style = COUITheme.textStyles.bodyM,
                                color = if (signed) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelSecondary)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.cat_task_continue, if (days >= 0) days.toString() else unknown),
                            style = COUITheme.textStyles.bodyM,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.cat_task_integral, points ?: unknown),
                            style = COUITheme.textStyles.bodyM,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    LoadingButton(
                        text = stringResource(if (signed) R.string.cat_task_signed else R.string.ctp_sign),
                        onClick = { confirmSign = true },
                        isLoading = runningCode == "signin",
                        loadingText = stringResource(R.string.ctp_signing),
                        enabled = identity != null && !state.demo && !signed && (!busy || runningCode == "signin"),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        minWidth = ButtonDefaults.MinWidthSmall,
                        minHeight = ButtonDefaults.MinHeightSmall,
                        insideMargin = ButtonDefaults.InsideMarginSmall,
                        textStyle = ButtonDefaults.textStyleSmall(),
                    )
                }
            }
        }

        // 2. 连签盲盒：状态（可领取 / 已领取 / 还需几天）放第一位。
        item(key = "blindbox") {
            val blind = blindKind(days, signed, claimedToday)
            val title = when (blind) {
                BlindState.Waiting -> {
                    val remaining = if (days > 0 && days % 30 != 0) 30 - days % 30 else 30
                    stringResource(blind.title, remaining)
                }
                else -> stringResource(blind.title)
            }
            // 原版 blindboxRow 的预计日期：北京日 +（30 的余数差 + 未签到再顺延一天）。
            val summary = if (blind == BlindState.Waiting) {
                val remaining = if (days > 0 && days % 30 != 0) 30 - days % 30 else 30
                val offset = remaining - if (signed) 0 else 1
                val date = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(offset.toLong()).toString()
                stringResource(blind.summary, days, date)
            } else {
                stringResource(blind.summary)
            }
            PreferenceCategory(title = stringResource(R.string.cat_task_blind_title))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = title,
                            titleColor = BasicComponentDefaults.titleColor(
                                color = if (blind.ready) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary,
                            ),
                            summary = prizeMessage ?: summary,
                            endActions = {
                                if (blind.ready || runningCode == "prize") LoadingButton(
                                    text = stringResource(R.string.cfr_task_prize_claim),
                                    onClick = { runPrize() },
                                    isLoading = runningCode == "prize",
                                    loadingText = stringResource(R.string.cfr_task_prize_claiming),
                                    enabled = !state.demo && (!busy || runningCode == "prize"),
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    minWidth = ButtonDefaults.MinWidthSmall,
                                    minHeight = ButtonDefaults.MinHeightSmall,
                                    insideMargin = ButtonDefaults.InsideMarginSmall,
                                    textStyle = ButtonDefaults.textStyleSmall(),
                                )
                            },
                        )
                    }
                }
            }
        }

        val rows = snapshot?.tasks?.takeIf { it.ok }?.obj()?.optJSONArray("ps0003_01_002_VOList") ?: JSONArray()
        val tasks = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { it.optString("code") !in HIDDEN_TASK_CODES }
        // 排序口径见文件头：主动未完成 → 主动已完成 → 被动未完成 → 被动已完成。
        val active = tasks.filter { it.optString("code") in ACTION_TASK_CODES }
        val passive = tasks.filter { it.optString("code") !in ACTION_TASK_CODES }
        val groups = listOf(
            R.string.cat_task_section_active to active.filter { !isDone(it) },
            R.string.cat_task_section_active_done to active.filter { isDone(it) },
            R.string.cat_task_section_passive to passive.filter { !isDone(it) },
            R.string.cat_task_section_passive_done to passive.filter { isDone(it) },
        )
        if (tasks.isEmpty()) item(key = "tasks_empty") {
            PreferenceCategory(title = stringResource(R.string.cat_task_list))
            EmptyState(
                title = stringResource(R.string.cat_task_empty),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        groups.forEachIndexed { groupIndex, (title, group) ->
            if (group.isEmpty()) return@forEachIndexed
            item(key = "tasks-$groupIndex") {
                PreferenceCategory(title = stringResource(title))
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        group.forEach { task ->
                            val code = task.optString("code")
                            val done = isDone(task)
                            val actionable = code in ACTION_TASK_CODES
                            val name = task.couiText("name", fallback = code)
                            val pts = task.couiText("integralNumber", fallback = "0")
                            item(key = "task-$code") {
                                // stringResource 只能在组合作用域里调用，buildString 的 lambda 不是，
                                // 所以先把三段文案取好再拼。
                                val stateText = stringResource(if (done) R.string.cat_task_complete else R.string.cat_task_incomplete)
                                val pointsText = stringResource(R.string.cat_task_points, pts)
                                val remarks = task.couiText("remarks", fallback = "")
                                BasicComponent(
                                    title = name,
                                    // 已完成项整体置灰（用户要求），颜色走语义槽位而非自定义灰。
                                    titleColor = BasicComponentDefaults.titleColor(
                                        color = if (done) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelPrimary,
                                    ),
                                    summaryColor = BasicComponentDefaults.summaryColor(
                                        color = if (done) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelSecondary,
                                    ),
                                    summary = listOf(stateText, pointsText, remarks)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    // 只有未完成的主动任务给「完成」；被动任务没有可调用的完成接口。
                                    endActions = if (actionable && !done) {
                                        {
                                            LoadingButton(
                                                text = stringResource(R.string.cat_task_action_complete),
                                                onClick = { runOne(code) },
                                                isLoading = runningCode == code,
                                                loadingText = stringResource(R.string.cat_busy),
                                                enabled = identity != null && !state.demo && (!busy || runningCode == code),
                                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                                minWidth = ButtonDefaults.MinWidthSmall,
                                                minHeight = ButtonDefaults.MinHeightSmall,
                                                insideMargin = ButtonDefaults.InsideMarginSmall,
                                                textStyle = ButtonDefaults.textStyleSmall(),
                                            )
                                        }
                                    } else null,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. 任务日志：时间倒序，每条「时间 + 描述」。
        item(key = "log") {
            // 只保留一个 LazyColumn item 承载日志卡；会话内最多 300 条，展示取最近 60 条即可。
            val lines = identity?.let { logs[it.id] }.orEmpty().asReversed().take(LOG_DISPLAY_MAX)
            val accountId = identity?.id
            // 一键流程保留原确认与真实请求；标准大号 COUI 按钮紧邻日志。
            LoadingButton(
                text = stringResource(R.string.cat_task_quick),
                onClick = { confirmQuick = true },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                isLoading = running,
                loadingText = stringResource(R.string.ctp_running),
                enabled = identity != null && !state.demo && (!busy || running),
                colors = ButtonDefaults.textButtonColorsPrimary(),
                materialBackdrop = false,
            )
            PreferenceCategory(title = stringResource(R.string.cat_task_log_title))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    if (lines.isEmpty()) {
                        item { BasicComponent(summary = stringResource(R.string.cat_task_log_empty)) }
                    } else {
                        lines.forEachIndexed { index, line ->
                            item(key = "log-$index") {
                                BasicComponent(
                                    title = line.text,
                                    titleColor = BasicComponentDefaults.titleColor(color = when (line.kind) {
                                        TaskLogKind.Ok -> COUITheme.colorScheme.labelPrimary
                                        TaskLogKind.Err -> COUITheme.colorScheme.error
                                        TaskLogKind.Info -> COUITheme.colorScheme.labelSecondary
                                    }),
                                    endActions = {
                                        Text(
                                            line.at.format(CLOCK),
                                            style = COUITheme.textStyles.bodyS,
                                            color = COUITheme.colorScheme.labelTertiary,
                                        )
                                    },
                                )
                            }
                        }
                        if (identity != null) item(key = "log-clear") {
                            BasicComponent(
                                title = stringResource(R.string.cat_task_log_clear),
                                titleColor = BasicComponentDefaults.titleColor(color = COUITheme.colorScheme.primary),
                                enabled = !busy,
                                onClick = { if (accountId != null) logs = logs + (accountId to emptyList()) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 一键完成的确认框：内容（发帖正文）+ 风险说明 + 取消/确认，长文不再占页面。 */
@Composable
private fun QuickDialog(
    show: Boolean,
    content: String,
    onContentChange: (String) -> Unit,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    CouiOverlayDialog(
        show = show,
        title = stringResource(R.string.cat_task_quick),
        summary = stringResource(R.string.cat_task_quick_confirm),
        onDismissRequest = { if (!busy) onDismiss() },
        customContent = {
            InputPreference(
                value = content,
                onValueChange = { onContentChange(it.take(2000)) },
                title = stringResource(R.string.cat_task_content_optional),
                hint = stringResource(R.string.cat_task_default_post),
                enabled = !busy,
                maxCount = 2000,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp),
            )
        },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cat_cancel), enabled = !busy, onClick = onDismiss),
            positive = DialogButtonBarAction(stringResource(R.string.cat_confirm), enabled = !busy, recommended = true, onClick = onConfirm),
        )
    }
}

private enum class TaskLogKind { Info, Ok, Err }

private data class TaskLogLine(val at: LocalTime, val text: String, val kind: TaskLogKind)

/** 盲盒卡片：状态（title）放第一位，说明（summary）在后；kind 决定标题色，不透传任意字符串。 */
private enum class BlindState(val title: Int, val summary: Int, val ready: Boolean = false) {
    Unknown(R.string.cat_task_blind_unknown, R.string.cat_task_blind_unknown_hint),
    Claimed(R.string.cat_task_blind_claimed, R.string.cat_task_blind_claimed_hint),
    Ready(R.string.cat_task_blind_ready, R.string.cat_task_blind_ready_hint, ready = true),
    Waiting(R.string.cat_task_blind_remaining, R.string.cat_task_blind_remaining_hint),
}

private fun blindKind(days: Int, signed: Boolean, claimed: Boolean): BlindState = when {
    // count 读不到：状态未知，不猜天数、不编日期。
    days < 0 -> BlindState.Unknown
    days > 0 && days % 30 == 0 && signed -> if (claimed) BlindState.Claimed else BlindState.Ready
    // 原版 blindboxRow：remaining = n % 30 ? 30 - n % 30 : 30；未签到时预计日期再顺延一天。
    else -> BlindState.Waiting
}

/** 原版 tasks.js：completeFlag 为数字 0 或字符串 "0" 都算已完成。 */
private fun isDone(task: JSONObject): Boolean {
    val value = task.opt("completeFlag") ?: return false
    return when (value) {
        is Number -> value.toDouble() == 0.0
        is String -> value.trim() == "0"
        else -> false
    }
}

/** 原版 ACTION 表：1023 发帖 / 1026 点赞 / 1024 分享；其余都是被动任务。 */
private val ACTION_TASK_CODES = setOf("1023", "1026", "1024")

/** 原版 HIDDEN：推荐注册 / 优质图文 / 注册，任务面板不展示。 */
private val HIDDEN_TASK_CODES = setOf("1012", "1017", "1001")

private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

/** 日志卡的展示上限：会话内最多记 300 条（同原版），但不必把 300 行都塞进同一个 LazyColumn item。 */
private const val LOG_DISPLAY_MAX = 60

/** 与原版 log() 的 kind 对齐：成功类 ok、失败类 err、其余 info。 */
private val OK_NOTES = setOf(
    R.string.cat_task_signed, R.string.cat_task_sign_ok, R.string.cat_task_like_ok,
    R.string.cat_task_share_ok, R.string.cat_task_post_ok, R.string.cat_task_post_deleted,
    R.string.cat_task_post_skipped, R.string.cat_task_verified,
    R.string.cfr_task_prize_claimed, R.string.cfr_task_prize_already,
)

private val ERR_NOTES = setOf(
    R.string.cat_task_read_failed, R.string.cat_task_failed, R.string.cat_task_sign_failed,
    R.string.cat_task_like_failed, R.string.cat_task_share_failed, R.string.cat_task_post_failed,
    R.string.cat_task_post_baseline_failed, R.string.cat_task_post_retained, R.string.cat_task_square_failed,
    R.string.cat_task_verify_failed, R.string.cat_task_gate_failed, R.string.cat_task_auth,
    R.string.cat_task_stale, R.string.cat_task_none,
    R.string.cfr_task_prize_failed, R.string.cfr_task_prize_unavailable, R.string.cfr_task_prize_day_changed,
)

private fun noteKind(id: Int): TaskLogKind = when {
    id in OK_NOTES -> TaskLogKind.Ok
    id in ERR_NOTES -> TaskLogKind.Err
    else -> TaskLogKind.Info
}

private fun beijingDay(): String = AutoTaskRunner.beijingDay(System.currentTimeMillis())