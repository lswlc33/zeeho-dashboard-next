package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BadgeDefaults
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CircularProgressIndicator
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Theme
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 车辆设置页 / 我的页共用的顶栏右侧按钮与弹层（用户要求：只保留三颗，不做全量）。
 *
 * 三颗依次是「消息通知（有未读才出现）」「主题」「APP 设置」，与「爱车」页同一套含义；
 * 弹层也用同一批组件，避免三处行为不一致。
 */
class CouiCommonTopBarState {
    var messages by mutableStateOf(false)
    var theme by mutableStateOf(false)
    var settings by mutableStateOf(false)
}

@Composable
fun rememberCouiCommonTopBarState(): CouiCommonTopBarState = remember { CouiCommonTopBarState() }

/** 顶栏右侧按钮。extra 用来预留别页想追加的按钮（本任务里没有）。 */
@Composable
fun RowScope.CouiCommonTopBarActions(
    state: CouiState,
    bar: CouiCommonTopBarState,
    extra: @Composable RowScope.() -> Unit = {},
) {
    val unread = couiVisibleMessageUnread(state)
    // 消息通知没有未读就整颗不画（与爱车页同一规则）。
    if (unread > 0) {
        Box {
            IconButton(onClick = { bar.messages = true }) {
                Icon(COUIIcons.Email, stringResource(R.string.home_topbar_messages))
            }
            // 与爱车页同样在右上角显示数量，颜色由 COUI 的角标语义槽位提供。
            val badgeColors = BadgeDefaults.badgeColors()
            Box(
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp)
                    .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                    .clip(CircleShape).background(badgeColors.containerColor).padding(horizontal = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (unread > 99) "99+" else unread.toString(),
                    style = COUITheme.textStyles.bodyXS,
                    color = badgeColors.contentColor,
                    maxLines = 1,
                )
            }
        }
    }
    IconButton(onClick = { bar.theme = true }) {
        Icon(COUIIcons.Theme, stringResource(R.string.home_topbar_theme))
    }
    IconButton(onClick = { bar.settings = true }) {
        Icon(COUIIcons.Settings, stringResource(R.string.home_topbar_settings))
    }
    extra()
}

/** 三颗按钮对应的底部面板（消息 / 主题 / APP 设置）+ 消息正文对话框。 */
@Composable
fun CouiCommonTopBarSheets(
    state: CouiState,
    repository: CouiRepository,
    bar: CouiCommonTopBarState,
    themeMode: String,
    accentKey: String,
    onThemeModeChanged: (String) -> Unit,
    onAccentChanged: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    var pendingThemeRoute by remember { mutableStateOf<String?>(null) }
    CouiTopBarMessageSheet(
        show = bar.messages,
        state = state,
        repository = repository,
        onDismiss = { bar.messages = false },
    )
    CouiBottomSheet(
        show = bar.theme,
        title = stringResource(R.string.home_topbar_theme),
        // 用户要求：去掉「深浅模式 · 主题色」这个多余副标题（下面已经有标题了）。
        onDismiss = { bar.theme = false },
        onDismissFinished = {
            val route = pendingThemeRoute
            pendingThemeRoute = null
            if (route != null) onOpen(route)
        },
    ) {
        PreferenceCategory(title = stringResource(R.string.home_theme_mode))
        SegmentButton(
            items = listOf(
                stringResource(R.string.home_theme_system),
                stringResource(R.string.home_theme_light),
                stringResource(R.string.home_theme_dark),
            ),
            selectedIndex = when (themeMode) { "light" -> 1; "dark" -> 2; else -> 0 },
            onSelectedIndexChange = { index ->
                onThemeModeChanged(listOf("system", "light", "dark")[index])
            },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        )
        PreferenceCategory(title = stringResource(R.string.home_theme_color))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup {
                item {
                    CouiAccentDropdown(accentKey, onAccentChanged)
                }
            }
        }
        PreferenceCategory(title = stringResource(R.string.home_theme_personal))
        ArrowPreferenceCompat(
            title = stringResource(R.string.home_theme_vehicle_art),
            summary = stringResource(R.string.home_theme_vehicle_art_hint),
            onClick = { pendingThemeRoute = "vehicle_model"; bar.theme = false },
        )
    }
    // APP 设置：直接复用统一组件（与爱车页齿轮完全同一份）。
    CouiAppSettingsSheet(
        show = bar.settings,
        state = state,
        repository = repository,
        onDismiss = { bar.settings = false },
        onOpen = onOpen,
    )
}

private const val TopBarMessageHeightFraction = 0.75f

@Composable
internal fun CouiTopBarMessageSheet(
    show: Boolean,
    state: CouiState,
    repository: CouiRepository,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val identity = state.messageReadIdentity()
    val (read, markRead) = rememberCouiMessageReads(state)
    val session = remember(repository, identity, show) { CouiMessageReadSession(identity) }
    var reply by remember(session) { mutableStateOf(JSONObject()) }
    var detail by remember(session) { mutableStateOf<JSONObject?>(null) }
    var detailShown by remember(session) { mutableStateOf(false) }
    var refreshing by remember(session) { mutableStateOf(false) }
    fun isCurrent() = show && !session.closed && repository.state.value.messageReadIdentity() == identity
    // 也覆盖父层直接收起和导航卸载；详情对话框的关闭不等于退出消息面板。
    DisposableEffect(session) {
        onDispose { session.close(repository.state.value.messageReadIdentity(), markRead) }
    }
    fun refresh() {
        if (refreshing || !isCurrent()) return
        refreshing = true
        scope.launch {
            try {
                kotlinx.coroutines.withTimeoutOrNull(15_000) {
                    kotlinx.coroutines.coroutineScope {
                        launch {
                            val loaded = repository.call("msg_list", isCurrent = ::isCurrent)
                            if (session.accept(loaded, repository.state.value.messageReadIdentity())) reply = loaded.obj()
                        }
                        launch { repository.call("msg_unread", isCurrent = ::isCurrent) }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 保留已有消息；允许用户再次刷新。
            } finally { refreshing = false }
        }
    }
    LaunchedEffect(repository, show, identity) {
        if (show) refresh() else detailShown = false
    }
    // 后台响应可能先写入仓库再完成面板重组；首帧优先显示同一身份的已归一化缓存。
    val cachedReply = state.obj("msg_list")
    val visibleReply = if (reply.optJSONArray("list") == null && cachedReply.optJSONArray("list") != null) cachedReply else reply
    val rows = visibleReply.optJSONArray("list")?.couiObjects().orEmpty()
    val unread = vehicleUnreadCount(state.obj("msg_unread").optInt("noRead", visibleReply.optInt("noRead", -1)), rows, read)
    CouiBottomSheet(
        show = show,
        title = stringResource(R.string.cms_title),
        subtitle = messageSubtitle(visibleReply, rows.size, unread),
        onDismiss = {
            if (isCurrent()) {
                if (detailShown) detailShown = false
                else {
                    session.close(repository.state.value.messageReadIdentity(), markRead)
                    onDismiss()
                }
            }
        },
        heightFraction = TopBarMessageHeightFraction,
        startAction = {
            TextButton(
                text = stringResource(R.string.cms_read_all),
                onClick = { session.markAll(repository.state.value.messageReadIdentity(), markRead) },
                enabled = show && !session.closed && rows.any { it.vehicleMessageUnread() && it.vehicleMessageId() !in read },
                minWidth = 0.dp,
                minHeight = ButtonDefaults.MinHeightSmall,
                insideMargin = ButtonDefaults.InsideMarginSmall,
                textStyle = ButtonDefaults.textStyleSmall(),
            )
        },
        endAction = {
            val refreshLabel = stringResource(R.string.cms_refresh)
            val refreshingLabel = stringResource(R.string.cms_refreshing)
            IconButton(
                onClick = ::refresh,
                enabled = !refreshing,
                modifier = Modifier.semantics {
                    contentDescription = refreshLabel
                    if (refreshing) stateDescription = refreshingLabel
                },
            ) {
                if (refreshing) CircularProgressIndicator(size = 24.dp)
                else Icon(COUIIcons.Refresh, null, Modifier.size(24.dp))
            }
        },
    ) {
        if (rows.isEmpty()) {
            Text(
                text = if (visibleReply.length() == 0) stringResource(R.string.home_msg_not_loaded)
                else stringResource(R.string.home_msg_empty),
                style = COUITheme.textStyles.bodyM,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        } else {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                CardListGroup {
                    rows.forEach { row ->
                        item {
                            val pending = row.vehicleMessageUnread() && row.vehicleMessageId() !in read
                            val status = stringResource(if (pending) R.string.home_msg_unread_row else R.string.home_msg_read_row)
                            BasicComponent(
                                title = row.couiText("title", "msgTitle", fallback = stringResource(R.string.home_msg_untitled)),
                                summary = listOf(status, row.couiText("time", "createDate", fallback = "")).filter(String::isNotBlank).joinToString(" · "),
                                startAction = {
                                    Icon(COUIIcons.Email, null, Modifier.size(24.dp),
                                        tint = if (pending) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary)
                                },
                                startBadge = pending,
                                endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary) },
                                onClick = {
                                    if (isCurrent()) {
                                        session.markOne(row.vehicleMessageId(), repository.state.value.messageReadIdentity(), markRead)
                                        detail = row
                                        detailShown = true
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    detail?.let { VehicleMessageDialog(it, show && detailShown) { detailShown = false } }
}

@Composable
private fun VehicleMessageDialog(row: JSONObject, show: Boolean, onClose: () -> Unit) {
    val title = row.couiText("title", "msgTitle", fallback = stringResource(R.string.home_msg_untitled))
    val body = row.couiText("detail", "content", "msgContent", "body", fallback = "").takeUnless { it.isBlank() || it == title }
    val imageUrl = row.couiText("thumb", "imageUrl", "addressThumbnail").takeIf { it.startsWith("https://", ignoreCase = true) }
    if (imageUrl == null) {
        CouiOverlayDialog(show = show, title = title, summary = body, onDismissRequest = onClose) {
            DialogButtonBar(negative = null, positive = DialogButtonBarAction(stringResource(R.string.coui_confirm), onClick = onClose))
        }
    } else {
        val image by androidx.compose.runtime.produceState(HomeVehicleImageCache.peek(imageUrl), imageUrl, show) {
            if (show) value = HomeVehicleImageCache.load(imageUrl)
        }
        val blur = panelBlur(io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults::dialog)
        CouiOverlayLifetime {
            io.github.suqi8.coui.kmp.overlay.OverlayGuideDialog(
                show = show,
                pages = listOf(io.github.suqi8.coui.kmp.layout.GuideDialogPage(title, body,
                    image?.let { androidx.compose.ui.graphics.painter.BitmapPainter(it.asImageBitmap()) }, title)),
                onStart = onClose,
                onDismissRequest = onClose,
                startText = stringResource(R.string.coui_confirm),
                backgroundModifier = blur?.backgroundModifier ?: Modifier,
                backgroundColor = blur?.backgroundColor ?: io.github.suqi8.coui.kmp.layout.DialogDefaults.backgroundColor(),
                materialStroke = blur != null,
            )
        }
    }
}

/** 主题面板里那行「车辆立绘 / 3D 模型」入口（与爱车页同一样式）。 */
@Composable
private fun ArrowPreferenceCompat(title: String, summary: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            CardListGroup {
                item {
                    BasicComponent(
                        title = title,
                        summary = summary,
                        endIcon = {
                            Icon(COUIIcons.ChevronForward, null, tint = COUITheme.colorScheme.labelTertiary)
                        },
                        onClick = onClick,
                    )
                }
            }
        }
    }
}

/** 标题已说明最近条数；这里只补充未加载与未读状态。 */
@Composable
private fun messageSubtitle(reply: JSONObject, messageCount: Int, unread: Int): String? {
    return when {
        messageCount == 0 && reply.length() == 0 -> stringResource(R.string.chf_messages_pending)
        messageCount == 0 && unread > 0 -> stringResource(R.string.chf_messages_pending_unread, unread)
        unread > 0 -> stringResource(R.string.chf_messages_unread, unread)
        else -> null
    }
}
