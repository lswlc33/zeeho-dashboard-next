package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Messages
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** Status, blind box, task list, explicit actions and log share a single platform-neutral tree. */
@Composable
internal fun AndroidSystemTasksPage(state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("tasks", state, feedback.snackbar)
    val repository = session.port.repository
    val scope = rememberCoroutineScope()
    val native = "tasks_native" in session.port.capabilities
    var cloud by remember(session) { mutableStateOf(JsonObject(emptyMap())) }
    var busy by remember { mutableStateOf(false) }
    var actionBusy by remember { mutableStateOf<Set<String>>(emptySet()) }
    var claimedToday by remember(session) { mutableStateOf(false) }
    var confirmation by remember(session) { mutableStateOf("") }
    var taskCode by remember { mutableStateOf("") }
    var taskName by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var ticket by remember { mutableStateOf<AppFeatureWriteTicket?>(null) }
    var notes by remember(session) { mutableStateOf(emptyList<Pair<String, String>>()) }
    val identity = AppFeatureIdentity(state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin, state.accountEpoch, state.vehicleEpoch)
    fun log(lines: List<String>) {
        if (repository?.featureIdentityCurrent(identity) != true) return
        val time = formatHomeLocalDateTime(kotlin.time.Clock.System.now().toEpochMilliseconds(), "HH:mm:ss")
        notes = (notes + lines.map { time to it }).takeLast(300)
    }
    suspend fun loadCloud() {
        val repo = repository ?: return
        val captured = identity
        if (state.account == null) return
        val replies = listOf("signin_count", "integral_tasks", "integral_total").map { repo.callFeature(captured, it) }
        if (repo.featureIdentityCurrent(captured)) cloud = buildJsonObject {
            listOf("count", "tasks", "integral").forEachIndexed { index, key -> put(key, buildJsonObject {
                put("ok", replies[index].ok && !replies[index].auth); put("auth", replies[index].auth); put("data", replies[index].data ?: JsonNull)
            }) }
            // 仓库宿主没有原生奖品记账；本次会话领取成功后就保持「已领取」展示。
            put("claimed", claimedToday)
        }
    }
    fun refresh() {
        if (busy || session.busy) return
        scope.launch {
            busy = true
            try { session.protect { if (native) session.load() else loadCloud() } }
            finally { busy = false }
        }
    }
    LaunchedEffect(repository, state.accountEpoch, state.vehicleEpoch) { if (!native) session.protect { loadCloud() } }
    val pendingTicket = rememberUpdatedState(ticket)
    DisposableEffect(repository, identity) { onDispose { pendingTicket.value?.let { repository?.cancelFeatureWrite(it.id) } } }
    val data = if (native) session.data else cloud
    val snapshot = profileTaskSnapshot(data)
    val signed = snapshot.signStatus == 1
    LaunchedEffect(session, data) { if (data.isNotEmpty()) log(listOf(getString(Res.string.profile_feedback_task_read))) }
    val unknown = stringResource(Res.string.asp_cat_task_unknown)
    val defaultPost = stringResource(Res.string.asp_cat_task_default_post)
    val ready = state.account != null && repository?.featureIdentityCurrent(identity) == true && (if (native) session.loaded else cloud.isNotEmpty())
    val (pulling, pullRefresh) = rememberCouiPullRefresh(busy || session.busy) { refresh() }
    fun cancel() { ticket?.let { repository?.cancelFeatureWrite(it.id) }; ticket = null; confirmation = "" }
    fun ask(action: String) {
        if (!ready) return
        // 只有签到需要提前准备票据；单条/一键/盲盒在用户确认后由真实任务执行器
        // 逐次 prepare + confirm，不能偷偷降级成一次签到。
        if (action != "task.sign") { confirmation = action; return }
        if (native) { confirmation = action; return }
        if (repository != null) scope.launch {
            session.protect { ticket = repository.prepareFeatureWrite(identity, "signin"); confirmation = action }
        }
    }

    suspend fun noteText(note: TaskNote): String = getString(when (note) {
        TaskNote.Signed -> Res.string.asp_cat_task_note_signed
        TaskNote.SignFailed -> Res.string.asp_cat_task_note_sign_failed
        TaskNote.AlreadyDone -> Res.string.asp_cat_task_note_already
        TaskNote.NotListed -> Res.string.asp_cat_task_note_not_listed
        TaskNote.ReadFailed -> Res.string.asp_cat_task_note_read_failed
        TaskNote.AuthExpired -> Res.string.asp_cat_task_note_auth
        TaskNote.Stale -> Res.string.asp_cat_task_note_stale
        TaskNote.SquareUnavailable -> Res.string.asp_cat_task_note_square_failed
        TaskNote.WriteFailed -> Res.string.asp_cat_task_note_write_failed
        TaskNote.PostPublished -> Res.string.asp_cat_task_note_post_published
        TaskNote.PostDeleted -> Res.string.asp_cat_task_note_post_deleted
        TaskNote.PostRetained -> Res.string.asp_cat_task_note_post_retained
        TaskNote.PostBaselineFailed -> Res.string.asp_cat_task_note_post_baseline_failed
        TaskNote.Verified -> Res.string.asp_cat_task_note_verified
        TaskNote.VerifyFailed -> Res.string.asp_cat_task_note_verify_failed
        TaskNote.Claimed -> Res.string.asp_cat_task_note_claimed
        TaskNote.ClaimUnavailable -> Res.string.asp_cat_task_note_claim_failed
    })

    /** 没有原生任务宿主时（例如 iOS）走同一批真实端点；每条都回读任务表。 */
    suspend fun runRepositoryAction(action: String) {
        val repo = repository ?: return
        val operationKey = if (action == "task.single") "task.single:$taskCode" else action
        if (operationKey in actionBusy) return
        actionBusy = actionBusy + operationKey
        var failed = false
        try {
            val runner = TaskActionRunner(RepositoryTaskActionHost(repo, identity), repo.state.value.account?.userid.orEmpty())
            val result = when (action) {
                "task.sign" -> {
                    val pending = ticket
                    ticket = null
                    if (pending == null) listOf(TaskNote.WriteFailed) else {
                        val reply = repo.confirmFeatureWrite(pending.id)
                        listOf(when {
                            reply.auth -> TaskNote.AuthExpired
                            reply.live -> TaskNote.Signed
                            else -> TaskNote.SignFailed
                        })
                    }
                }
                "task.single" -> runner.complete(taskCode, content.ifBlank { defaultPost })
                "task.quick" -> runner.completeAll(content.ifBlank { defaultPost })
                "task.claim" -> runner.claimPrize()
                else -> emptyList()
            }
            if (!repo.featureIdentityCurrent(identity)) return
            if (TaskNote.Claimed in result) claimedToday = true
            log(result.map { noteText(it) })
            loadCloud()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: AppFailure) {
            if (repo.featureIdentityCurrent(identity)) {
                val note = if (failure.code == "STALE_RESULT") TaskNote.Stale else TaskNote.WriteFailed
                log(listOf(noteText(note)))
            }
        } catch (_: Exception) {
            failed = true
        } finally {
            actionBusy = actionBusy - operationKey
        }
        if (failed && repo.featureIdentityCurrent(identity)) feedback.snackbar.showSnackbar(getString(Res.string.sys_failed))
    }
    CouiPage(title = stringResource(Res.string.asp_cat_task_title), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, refreshing = pulling, onRefresh = pullRefresh, actions = {
            if ("automation" in session.port.capabilities) IconButton(onClick = { onOpen("automation") }) { Icon(COUIIcons.Settings, stringResource(Res.string.asp_me_bg_tasks)) }
            if ("notifications" in session.port.capabilities) IconButton(onClick = { onOpen("notifications") }) { Icon(COUIIcons.Messages, stringResource(Res.string.asp_me_bg_notify)) }
        }, overlays = {
            val confirmKind = taskConfirmKind(confirmation, taskCode)
            CouiOverlayDialog(show = confirmation.isNotEmpty(), title = when (confirmKind) {
                TaskConfirmKind.Sign -> stringResource(Res.string.asp_ctp_sign)
                TaskConfirmKind.Claim -> stringResource(Res.string.sys_task_claim)
                TaskConfirmKind.Quick -> stringResource(Res.string.asp_cat_task_quick)
                else -> stringResource(Res.string.asp_cat_task_single_title, taskName.ifBlank { taskCode })
            }, summary = when (confirmKind) {
                TaskConfirmKind.Sign -> stringResource(Res.string.asp_cat_task_signin_confirm)
                TaskConfirmKind.Claim -> stringResource(Res.string.sys_task_claim_body)
                TaskConfirmKind.Quick -> stringResource(Res.string.asp_cat_task_quick_confirm)
                TaskConfirmKind.SinglePost -> stringResource(Res.string.asp_cat_task_single_post_confirm)
                TaskConfirmKind.SingleLike -> stringResource(Res.string.asp_cat_task_single_like_confirm)
                TaskConfirmKind.SingleShare -> stringResource(Res.string.asp_cat_task_single_share_confirm)
                TaskConfirmKind.SingleUnsupported -> stringResource(Res.string.asp_cat_task_single_unsupported)
            }, onDismissRequest = { if (!busy) cancel() }, customContent = {
                if (confirmKind.showsContent) InputPreference(
                    value = content, onValueChange = { content = it.take(2000) }, title = stringResource(Res.string.asp_cat_task_content_optional),
                    hint = defaultPost, maxCount = 2000, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
            }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel), enabled = !busy) { cancel() },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), enabled = ready && confirmKind.supported && !busy, recommended = true) {
                        if (!ready || !confirmKind.supported) return@DialogButtonBarAction
                        val action = confirmation; confirmation = ""
                        if (native) session.run(action, systemArgs("content" to JsonPrimitive(content.ifBlank { defaultPost }), "code" to JsonPrimitive(taskCode)), operationKey = if (action == "task.single") "task.single:$taskCode" else action) { result ->
                            log((result["notes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
                        } else scope.launch { runRepositoryAction(action) }
                    })
            }
        }) {
        if (state.accounts.isNotEmpty()) item("accounts") {
            ChipTabRow(tabs = state.accounts.map { it.name.ifBlank { it.confirmedName }.ifBlank { stringResource(Res.string.asp_cu_account) } },
                selectedTabIndex = state.accounts.indexOfFirst { it.id == state.currentAccountId }.coerceAtLeast(0),
                onTabSelected = { index -> state.accounts.getOrNull(index)?.let { account -> scope.launch { session.protect { repository?.selectAccount(account.id) } } } },
                enabled = !busy && !session.busy, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp))
        }
        item("signin") { Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(Res.string.asp_cat_task_sign_status), style = COUITheme.textStyles.headlineS)
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.account == null) stringResource(Res.string.asp_cat_task_none_short) else if (snapshot.signStatus == null) unknown
                            else stringResource(if (signed) Res.string.profile_feedback_signed else Res.string.profile_feedback_unsigned),
                            style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(Res.string.asp_cat_task_continue, snapshot.days?.toString() ?: "—"), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                    Text(stringResource(Res.string.asp_cat_task_integral, snapshot.points),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                }
                LoadingButton(text = stringResource(Res.string.asp_ctp_sign), onClick = { ask("task.sign") }, isLoading = session.isBusy("task.sign") || "task.sign" in actionBusy, enabled = ready && !signed && "task.sign" !in actionBusy,
                    colors = ButtonDefaults.textButtonColorsPrimary(), minWidth = ButtonDefaults.MinWidthSmall, minHeight = ButtonDefaults.MinHeightSmall,
                    insideMargin = ButtonDefaults.InsideMarginSmall, textStyle = ButtonDefaults.textStyleSmall())
            }
        } }
        item("blindbox") {
            PreferenceCategory(title = stringResource(Res.string.asp_cat_task_blind_title))
            val title = when (snapshot.blind) {
                ProfileBlindState.Unknown -> stringResource(Res.string.asp_cat_task_blind_unknown)
                ProfileBlindState.Claimed -> stringResource(Res.string.profile_feedback_blind_claimed)
                ProfileBlindState.Ready -> stringResource(Res.string.profile_feedback_blind_ready)
                ProfileBlindState.Waiting -> stringResource(Res.string.profile_feedback_blind_remaining, snapshot.remaining ?: 30)
            }
            val summary = when (snapshot.blind) {
                ProfileBlindState.Unknown -> stringResource(Res.string.asp_cat_task_blind_unknown_hint)
                ProfileBlindState.Claimed -> stringResource(Res.string.profile_feedback_blind_claimed_hint)
                ProfileBlindState.Ready -> stringResource(Res.string.profile_feedback_blind_ready_hint)
                ProfileBlindState.Waiting -> data.systemText("blindExpectedDate").takeIf(String::isNotBlank)?.let {
                    stringResource(Res.string.profile_feedback_blind_estimate, snapshot.days ?: 0, it)
                } ?: stringResource(Res.string.profile_feedback_blind_waiting_hint)
            }
            AndroidSystemCard { item { BasicComponent(title = title, summary = summary, endActions = {
                if (snapshot.blind == ProfileBlindState.Ready) LoadingButton(text = stringResource(Res.string.sys_task_claim),
                    onClick = { ask("task.claim") }, enabled = ready && "task.claim" !in actionBusy, isLoading = session.isBusy("task.claim") || "task.claim" in actionBusy,
                    colors = ButtonDefaults.textButtonColorsPrimary(), minWidth = ButtonDefaults.MinWidthSmall,
                    minHeight = ButtonDefaults.MinHeightSmall, insideMargin = ButtonDefaults.InsideMarginSmall, textStyle = ButtonDefaults.textStyleSmall())
            }) } }
        }
        if (snapshot.groups.all { it.isEmpty() }) item("tasks_empty") {
            PreferenceCategory(title = stringResource(Res.string.asp_cat_task_list))
            EmptyState(title = stringResource(Res.string.asp_cat_task_empty), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
        val headings = listOf(Res.string.profile_feedback_active, Res.string.profile_feedback_active_done,
            Res.string.profile_feedback_passive, Res.string.profile_feedback_passive_done)
        snapshot.groups.forEachIndexed { groupIndex, rows -> if (rows.isNotEmpty()) item("tasks_$groupIndex") {
            PreferenceCategory(title = stringResource(headings[groupIndex]))
            AndroidSystemCard { rows.forEachIndexed { index, task -> item(key = index) {
                val stateText = stringResource(if (task.complete) Res.string.sys_task_complete else Res.string.sys_task_pending)
                val points = stringResource(Res.string.profile_feedback_points, task.points)
                BasicComponent(title = task.name,
                    titleColor = BasicComponentDefaults.titleColor(color = if (task.complete) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelPrimary),
                    summaryColor = BasicComponentDefaults.summaryColor(color = if (task.complete) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelSecondary),
                    summary = listOf(stateText, points, task.remarks).filter(String::isNotBlank).joinToString(" · "),
                    endActions = {
                        if (task.actionable && !task.complete) LoadingButton(text = stringResource(Res.string.profile_feedback_task_run),
                            onClick = { taskCode = task.code; taskName = task.name; ask("task.single") }, enabled = ready, isLoading = session.isBusy("task.single:${task.code}") || "task.single:${task.code}" in actionBusy,
                            colors = ButtonDefaults.textButtonColorsPrimary(), minWidth = ButtonDefaults.MinWidthSmall,
                            minHeight = ButtonDefaults.MinHeightSmall, insideMargin = ButtonDefaults.InsideMarginSmall, textStyle = ButtonDefaults.textStyleSmall())
                    })
            } } }
        } }
        item("log") {
            LoadingButton(text = stringResource(Res.string.asp_cat_task_quick), onClick = { ask("task.quick") }, isLoading = session.isBusy("task.quick") || "task.quick" in actionBusy, enabled = ready && "task.quick" !in actionBusy,
                colors = ButtonDefaults.textButtonColorsPrimary(), materialBackdrop = false, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp))
            PreferenceCategory(title = stringResource(Res.string.asp_cat_task_log_title))
            AndroidSystemCard {
                if (notes.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.asp_cat_task_log_empty)) }
                else {
                    notes.takeLast(60).asReversed().forEachIndexed { index, (time, note) -> item(key = index) {
                        BasicComponent(title = note, endActions = { Text(time, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelTertiary) })
                    } }
                    item { BasicComponent(title = stringResource(Res.string.profile_feedback_log_clear), enabled = ready, onClick = { notes = emptyList() }) }
                }
            }
        }
    }
}

/** VPN consent and account import occur only after their respective controls. */
@Composable
internal fun AndroidSystemCapturePage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val feedback = rememberAndroidSystemFeedback()
    val session = rememberAndroidSystemSession("capture", state, feedback.snackbar)
    val scope = rememberCoroutineScope()
    val native = "capture" in session.port.capabilities
    var pasted by remember { mutableStateOf("") }
    var diagnostics by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    val openBusy = session.isBusy("capture.open")
    val vpnBusy = session.isBusy("capture.vpn")
    val importBusy = session.isBusy("capture.import")
    val auxiliaryBusy = session.isBusy("capture.clear") || session.isBusy("capture.copy") || session.isBusy("settings.vpn")
    val ready = !session.busy && !importing && !openBusy && !vpnBusy && !importBusy && !auxiliaryBusy
    val captured = session.data.systemText("token").isNotBlank()
    CouiPage(title = stringResource(Res.string.asp_ccap_title), modifier = modifier, onBack = onBack, snackbarHostState = feedback.snackbar,
        overlays = {
            CouiOverlayDialog(show = diagnostics, title = stringResource(Res.string.asp_ccap_diag),
                summary = session.data.systemText("diagnostics").ifBlank { stringResource(Res.string.asp_ccap_diag_empty) },
                onDismissRequest = { diagnostics = false }, customContent = {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.End) {
                        Button(onClick = { session.run("capture.clear", operationKey = "capture.clear") }, enabled = ready) { Text(stringResource(Res.string.asp_ccap_diag_clear)) }
                    }
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { diagnostics = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_ccap_diag_copy)) { session.run("capture.copy", operationKey = "capture.copy") })
            }
        }) {
        item("intro") { Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text(stringResource(Res.string.asp_ccap_intro), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(16.dp))
        } }
        if (native) {
            item("step1") { AndroidCaptureStep(1, stringResource(Res.string.asp_ccap_step1_title)) {
                LoadingButton(text = stringResource(Res.string.asp_ccap_open_app), isLoading = false, enabled = ready, onClick = { session.run("capture.open", operationKey = "capture.open") }, modifier = Modifier.fillMaxWidth())
            } }
            item("step2") { AndroidCaptureStep(2, stringResource(Res.string.asp_ccap_step2_title), stringResource(Res.string.asp_ccap_step2_hint),
                if (session.data.systemFlag("running")) stringResource(Res.string.sys_active) else session.data.systemText("state").ifBlank { stringResource(Res.string.sys_ready) }) {
                LoadingButton(text = stringResource(if (session.data.systemFlag("running")) Res.string.sys_capture_stop else Res.string.asp_ccap_btn_start_vpn), isLoading = vpnBusy,
                    enabled = ready, colors = ButtonDefaults.textButtonColorsPrimary(), onClick = { session.run(if (session.data.systemFlag("running")) "capture.stop" else "capture.start", operationKey = "capture.vpn") }, modifier = Modifier.fillMaxWidth())
                if (session.data.systemText("error").isNotBlank()) Text(session.data.systemText("error"), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            } }
        }
        item("step3") { AndroidCaptureStep(3, stringResource(Res.string.asp_ccap_step3_title), stringResource(Res.string.asp_ccap_step3_hint)) {
            InputView(value = pasted, onValueChange = { pasted = it.take(100_000) }, title = stringResource(Res.string.asp_ccap_paste_title),
                label = stringResource(Res.string.asp_ccap_paste_placeholder), singleLine = false, maxLines = 4, showClearButton = true)
            Text(stringResource(if (captured) Res.string.sys_capture_found else if (pasted.isBlank()) Res.string.asp_ccap_parse_idle else Res.string.asp_capture_local_input),
                style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(top = 8.dp))
        } }
        item("step4") { AndroidCaptureStep(4, stringResource(Res.string.asp_ccap_step4_title), stringResource(Res.string.asp_ccap_step4_hint)) {
            LoadingButton(text = stringResource(Res.string.asp_ccap_confirm), isLoading = importing || importBusy, enabled = ready && (pasted.isNotBlank() || captured),
                colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                    if (native) session.run("capture.import", systemArgs("text" to JsonPrimitive(pasted)), operationKey = "capture.import")
                    else scope.launch {
                        importing = true
                        var imported = false
                        var failed = false
                        try {
                            session.port.repository?.addToken(pasted) ?: error("SYSTEM_REPOSITORY_UNAVAILABLE")
                            pasted = ""
                            imported = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally { importing = false }
                        if (failed) feedback.snackbar.showSnackbar(getString(Res.string.sys_failed))
                        if (imported) feedback.snackbar.showSnackbar(getString(Res.string.sys_done))
                    }
                }, modifier = Modifier.fillMaxWidth())
        } }
        if (native) {
            item("how") { AndroidSystemCard {
                item { BasicComponent(title = stringResource(Res.string.asp_ccap_how_title), summary = stringResource(Res.string.asp_ccap_how_body)) }
                item { BasicComponent(title = stringResource(Res.string.asp_ccap_vpn_settings), summary = stringResource(Res.string.asp_ccap_vpn_settings_hint), onClick = { session.run("settings.vpn", operationKey = "settings.vpn") }) }
            } }
            item("diag") { AndroidSystemCard { item { BasicComponent(title = stringResource(Res.string.asp_ccap_diag_view), summary = stringResource(Res.string.asp_ccap_diag_hint), onClick = { diagnostics = true }) } } }
        }
    }
}

@Composable
private fun AndroidCaptureStep(index: Int, title: String, hint: String? = null, badge: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(COUITheme.colorScheme.containerThemeHalftone), contentAlignment = Alignment.Center) {
                    Text(index.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelPrimary)
                }
                Text(title, style = COUITheme.textStyles.headlineS, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (badge != null) Text(badge, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.clip(CircleShape).background(COUITheme.colorScheme.container8).padding(horizontal = 8.dp, vertical = 3.dp))
            }
            if (hint != null) Text(hint, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            content()
        }
    }
}
