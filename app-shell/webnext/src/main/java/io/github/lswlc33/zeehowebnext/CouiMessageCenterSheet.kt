package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.ChipTabRow
import io.github.suqi8.coui.kmp.basic.CircularProgressIndicator
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.Check
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONObject

private val MessageCenterSheetHeight = 0.8f

/**
 * 消息中心：chip tab 切换五个分类。车辆消息排第一并默认选中；私聊没有 SDK 时只说明缺口。
 * 所有服务端读写仍走 CouiRepository 的账号身份捕获与可取消边界。
 */
@Composable
internal fun CouiMessageCenterSheet(
    show: Boolean,
    state: CouiState,
    repository: CouiRepository,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val inbox = LocalCouiMessageInbox.current ?: rememberCouiMessageInbox(repository, state)
    val channels = LocalCouiMessageChannels.current ?: rememberCouiMessageChannels(repository, state, inbox)
    val identity = state.messageReadIdentity()
    val (_, markRead) = rememberCouiMessageReads(state)
    val session = remember(repository, identity, show) { CouiMessageReadSession(identity) }
    val selected = channels.selected
    val active = remember(channels, selected) { channels.controller(selected) }
    var detail by remember(session, selected) { mutableStateOf<JSONObject?>(null) }
    var confirmReadAll by remember(session, selected) { mutableStateOf(false) }
    var confirmClear by remember(session, selected) { mutableStateOf(false) }
    var deleteTarget by remember(session, selected) { mutableStateOf<JSONObject?>(null) }
    var busy by remember(session, selected) { mutableStateOf(false) }
    var feedback by remember(session, selected) { mutableStateOf<Int?>(null) }
    val scroll = rememberScrollState()
    val rows = active?.rows.orEmpty()
    val read = active?.localReadIds.orEmpty()
    val totalUnread = channels.totalUnread
    val subtitle = when {
        totalUnread != null -> stringResource(R.string.cmc_total_unread, totalUnread)
        else -> stringResource(R.string.cmc_total_pending)
    }

    fun isCurrent() = show && !session.closed && repository.state.value.messageReadIdentity() == identity

    if (show) session.acceptRows(rows, repository.state.value.messageReadIdentity())
    DisposableEffect(session) {
        onDispose { session.close(repository.state.value.messageReadIdentity(), markRead) }
    }
    LaunchedEffect(show, identity) {
        if (show) channels.refreshTotal()
    }
    LaunchedEffect(show, identity, selected) {
        if (!show) {
            detail = null
            return@LaunchedEffect
        }
        feedback = null
        detail = null
        channels.controller(selected)?.let {
            if (!it.loaded) {
                if (!it.loading && !it.refreshing) it.refresh()
            } else it.reconcileUnread()
        }
        scroll.scrollTo(0)
    }
    LaunchedEffect(show, active, scroll, session) {
        if (!show || active == null) return@LaunchedEffect
        snapshotFlow {
            scroll.maxValue != Int.MAX_VALUE && scroll.value >= scroll.maxValue && active.loaded &&
                !active.loading && !active.markingRead && !active.deleting && active.hasMore &&
                active.issue == CouiMessageInboxIssue.NONE
        }.collect { bottom -> if (bottom && isCurrent()) active.loadMore() }
    }

    fun refresh() {
        if (!isCurrent() || busy) return
        feedback = null
        active?.refresh()
        channels.refreshTotal()
    }

    CouiBottomSheet(
        show = show,
        title = stringResource(R.string.cmi_title),
        subtitle = subtitle,
        scrollState = scroll,
        onDismiss = {
            if (isCurrent()) {
                if (detail != null) detail = null
                else {
                    session.close(repository.state.value.messageReadIdentity(), markRead)
                    onDismiss()
                }
            }
        },
        heightFraction = MessageCenterSheetHeight,
        startAction = if (active == null) null else {{
            val label = stringResource(R.string.cms_read_all)
            IconButton(
                onClick = { confirmReadAll = true },
                enabled = isCurrent() && !busy && !active.markingRead && !active.deleting && active.available,
                modifier = Modifier.semantics { contentDescription = label },
            ) {
                if (busy || active.markingRead) CircularProgressIndicator(size = 24.dp)
                else Icon(COUIIcons.Basic.Check, null, Modifier.size(24.dp))
            }
        }},
        endAction = if (active == null) null else {{
            val refreshLabel = stringResource(R.string.cms_refresh)
            val refreshingLabel = stringResource(R.string.cms_refreshing)
            IconButton(
                onClick = ::refresh,
                enabled = !active.refreshing && !busy && !active.markingRead && !active.deleting,
                modifier = Modifier.semantics {
                    contentDescription = refreshLabel
                    if (active.refreshing) stateDescription = refreshingLabel
                },
            ) {
                if (active.refreshing) CircularProgressIndicator(size = 24.dp)
                else Icon(COUIIcons.Refresh, null, Modifier.size(24.dp))
            }
        }},
    ) {
        ChipTabRow(
            tabs = CouiMessageChannel.ordered.map { stringResource(it.labelRes) },
            selectedTabIndex = CouiMessageChannel.ordered.indexOf(selected).coerceAtLeast(0),
            onTabSelected = { index ->
                CouiMessageChannel.ordered.getOrNull(index)?.let(channels::select)
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        )
        feedback?.let { message ->
            Text(
                stringResource(message),
                style = COUITheme.textStyles.bodyM,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
            )
        }
        if (selected.chat) {
            ChatGapPanel()
        } else {
            PreferenceCategory(title = stringResource(selected.labelRes))
            if (rows.isEmpty()) {
                Text(
                    text = stringResource(if (active?.loaded == true) R.string.cmc_empty else R.string.cmc_not_loaded),
                    style = COUITheme.textStyles.bodyM,
                    color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            } else {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    CardListGroup {
                        rows.forEach { row ->
                            item {
                                val id = row.vehicleMessageId()
                                val pending = id.isNotBlank() && row.vehicleMessageUnread() && id !in read
                                val status = stringResource(if (pending) R.string.cmc_unread_row else R.string.cmc_read_row)
                                val time = row.couiText("time", "timeShort", "messageTime", "createDate", fallback = "")
                                BasicComponent(
                                    title = row.messageDisplayTitle().ifBlank { stringResource(R.string.cmc_message_fallback) },
                                    summary = listOf(status, time).filter(String::isNotBlank).joinToString(" · "),
                                    startAction = {
                                        Icon(
                                            COUIIcons.Email, null, Modifier.size(24.dp),
                                            tint = if (pending) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary,
                                        )
                                    },
                                    startBadge = pending,
                                    endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary) },
                                    onClick = if (id.isBlank()) null else ({
                                        if (isCurrent() && !busy) {
                                            active?.markOne(id)
                                            feedback = null
                                            detail = row
                                        }
                                    }),
                                )
                            }
                        }
                    }
                }
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp)) {
                    CardListGroup { item {
                        BasicComponent(
                            title = stringResource(R.string.cmc_clear_all),
                            onClick = if (isCurrent() && !busy && active?.deleting != true) ({
                                confirmClear = true
                            }) else null,
                            endIcon = { Icon(COUIIcons.Delete, null, Modifier.size(20.dp), tint = COUITheme.colorScheme.error) },
                        )
                    } }
                }
            }
            if (active?.loading == true && active?.refreshing != true) {
                androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxWidth().padding(16.dp),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) { CircularProgressIndicator(size = 24.dp) }
            }
            val issue = active?.issue
            if (issue != null && issue != CouiMessageInboxIssue.NONE) {
                BasicComponent(
                    title = stringResource(if (issue == CouiMessageInboxIssue.REPEATED_PAGE) R.string.cmi_repeated_page else R.string.cmc_load_failed),
                    summary = stringResource(R.string.cmc_retry_hint),
                    onClick = ::refresh,
                )
            } else if (active?.loaded == true && active?.hasMore != true) {
                Text(
                    stringResource(R.string.cmc_end),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
        }
    }

    CouiOverlayDialog(
        show = show && confirmReadAll,
        title = stringResource(R.string.cms_read_all),
        summary = stringResource(R.string.cmc_read_all_confirm),
        onDismissRequest = { confirmReadAll = false },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cf_cancel)) { confirmReadAll = false },
            positive = DialogButtonBarAction(stringResource(R.string.cf_confirm), recommended = true, enabled = !busy) {
                confirmReadAll = false
                val target = active ?: return@DialogButtonBarAction
                if (!isCurrent() || busy) return@DialogButtonBarAction
                scope.launch {
                    busy = true
                    feedback = null
                    try {
                        val ok = target.markAllRead()
                        channels.refreshTotal()
                        feedback = when {
                            ok -> R.string.cmc_read_all_ok
                            target.readAllResult == CouiMessageReadAllResult.FAILED -> R.string.cmc_read_all_failed
                            else -> R.string.cmc_read_all_unconfirmed
                        }
                    } finally { busy = false }
                }
            },
        )
    }

    CouiOverlayDialog(
        show = show && confirmClear,
        title = stringResource(R.string.cmc_clear_all),
        summary = stringResource(R.string.cmc_clear_confirm),
        onDismissRequest = { confirmClear = false },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cf_cancel)) { confirmClear = false },
            positive = DialogButtonBarAction(stringResource(R.string.cf_confirm), recommended = true, enabled = !busy) {
                confirmClear = false
                val target = active ?: return@DialogButtonBarAction
                if (!isCurrent() || busy) return@DialogButtonBarAction
                scope.launch {
                    busy = true
                    feedback = null
                    try {
                        val ok = target.deleteAll()
                        channels.refreshTotal()
                        feedback = when {
                            ok -> R.string.cmc_clear_ok
                            target.writeResult == CouiMessageWriteResult.FAILED -> R.string.cmc_clear_failed
                            else -> R.string.cmc_clear_failed
                        }
                    } finally { busy = false }
                }
            },
        )
    }

    val deleting = deleteTarget
    CouiOverlayDialog(
        show = show && deleting != null,
        title = stringResource(R.string.cmc_delete),
        summary = stringResource(R.string.cmc_delete_confirm),
        onDismissRequest = { if (!busy) deleteTarget = null },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cf_cancel), enabled = !busy) { deleteTarget = null },
            positive = DialogButtonBarAction(stringResource(R.string.cmc_delete), recommended = true, enabled = !busy) {
                val row = deleting ?: return@DialogButtonBarAction
                val id = row.vehicleMessageId()
                deleteTarget = null
                detail = null
                val target = active ?: return@DialogButtonBarAction
                if (!isCurrent() || busy || id.isBlank()) return@DialogButtonBarAction
                scope.launch {
                    busy = true
                    feedback = null
                    try {
                        val ok = target.deleteOne(id)
                        channels.refreshTotal()
                        feedback = if (ok) R.string.cmc_delete_ok else R.string.cmc_delete_failed
                    } finally { busy = false }
                }
            },
        )
    }

    detail?.let { row ->
        MessageDetailDialog(
            row = row,
            show = show && deleting == null,
            busy = busy,
            onClose = { detail = null },
            onMarkRead = {
                val target = active ?: return@MessageDetailDialog
                val id = row.vehicleMessageId()
                if (!isCurrent() || busy || id.isBlank()) return@MessageDetailDialog
                detail = null
                scope.launch {
                    busy = true
                    feedback = null
                    try {
                        val ok = target.markOneServer(id)
                        channels.refreshTotal()
                        feedback = if (ok) R.string.cmc_mark_read_ok else R.string.cmc_mark_read_failed
                    } finally { busy = false }
                }
            },
            onDelete = { deleteTarget = row },
        )
    }
}

@Composable
private fun ChatGapPanel() {
    PreferenceCategory(title = stringResource(R.string.cmc_chat_title))
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        CardListGroup { item {
            BasicComponent(
                title = stringResource(R.string.cmc_chat_gap),
                summary = stringResource(R.string.cmc_chat_gap_detail),
                startAction = { Icon(COUIIcons.Email, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelTertiary) },
            )
        } }
    }
    Text(
        stringResource(R.string.cmc_chat_levels),
        style = COUITheme.textStyles.bodyM,
        color = COUITheme.colorScheme.labelSecondary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp),
    )
    Text(
        stringResource(R.string.cmc_chat_requirements),
        style = COUITheme.textStyles.bodyS,
        color = COUITheme.colorScheme.labelSecondary,
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    )
}

@Composable
private fun MessageDetailDialog(
    row: JSONObject,
    show: Boolean,
    busy: Boolean,
    onClose: () -> Unit,
    onMarkRead: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val title = row.messageDisplayTitle().ifBlank { stringResource(R.string.cmc_message_fallback) }
    val body = row.messageDisplayBody()
    val extra = row.messageExtra()
    val time = row.couiText("time", "timeShort", "messageTime", "createDate", fallback = "")
    val details = buildList {
        time.takeIf(String::isNotBlank)?.let { add(stringResource(R.string.cmc_detail_time) + " · " + it) }
        listOf("postTitle", "comment", "orderStatus", "orderId", "activityTitle", "address", "storeName", "label")
            .forEach { key ->
                extra.optString(key).takeIf { it.isNotBlank() && it != body && it != title }?.let(::add)
            }
    }
    val imageUrl = row.couiText("thumb", "imageUrl", "addressThumbnail")
        .ifBlank { extra.couiText("addressThumbnail", "imageUrl", "img", fallback = "") }
        .takeIf { it.startsWith("https://", ignoreCase = true) }
    val image by produceState<android.graphics.Bitmap?>(null, imageUrl, show) {
        if (show && imageUrl != null) value = HomeVehicleImageCache.load(context, imageUrl)
    }
    CouiOverlayDialog(
        show = show,
        title = title,
        summary = body.takeIf(String::isNotBlank),
        onDismissRequest = onClose,
        customContent = if (image != null) ({
            Image(
                image!!.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp),
            )
        }) else null,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            details.forEach { line ->
                Text(
                    line,
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 6.dp),
                )
            }
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(R.string.cmc_delete), enabled = !busy, onClick = onDelete),
                positive = DialogButtonBarAction(
                    stringResource(R.string.cmc_mark_read),
                    recommended = true,
                    enabled = !busy && row.vehicleMessageId().isNotBlank(),
                    onClick = onMarkRead,
                ),
                neutral = DialogButtonBarAction(stringResource(R.string.coui_confirm), enabled = !busy, onClick = onClose),
            )
        }
    }
}
