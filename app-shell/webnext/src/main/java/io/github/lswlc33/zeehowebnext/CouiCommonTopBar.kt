package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BadgeDefaults
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Theme
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.Locale
import kotlinx.coroutines.CancellationException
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
    val unread = state.obj("msg_unread").optInt("noRead", 0).coerceAtLeast(0)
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
        onOpenHistory = { onOpen("notification_history") },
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
    onOpenHistory: () -> Unit,
    pageFeedback: SnackbarHostState? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val feedback = LocalCouiAppFeedback.current ?: pageFeedback
    val identity = state.messageIdentity()
    val isCurrent = { repository.state.value.messageIdentity() == identity }
    var detail by remember(repository, identity) { mutableStateOf<JSONObject?>(null) }
    var pendingHistory by remember { mutableStateOf(false) }
    LaunchedEffect(repository, show, identity) {
        if (show) refreshTopBarMessages(repository, isCurrent)
    }
    val reply = state.obj("msg_list")
    val rows = reply.optJSONArray("list")?.couiObjects().orEmpty()
    CouiBottomSheet(
        show = show,
        title = stringResource(R.string.home_topbar_messages),
        subtitle = messageSubtitle(state, reply, rows.size),
        onDismiss = onDismiss,
        onDismissFinished = {
            if (pendingHistory) {
                pendingHistory = false
                onOpenHistory()
            }
        },
        heightFraction = TopBarMessageHeightFraction,
    ) {
        ArrowPreference(title = stringResource(R.string.cs_notify_history), onClick = {
            pendingHistory = true
            onDismiss()
        })
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (rows.isNotEmpty()) {
                SmallSecondaryButton(text = stringResource(R.string.home_msg_read_all), onClick = {
                    onDismiss()
                    scope.launch {
                        val result = topBarMessageCall(repository, "msg_read_all", isCurrent)
                        refreshTopBarMessages(repository, isCurrent, unreadFirst = true)
                        if (isCurrent()) feedback?.showSnackbar(context.getString(
                            if (result?.ok == true && result.data != false) R.string.chf_messages_read
                            else R.string.chf_messages_read_failed,
                        ))
                    }
                })
            }
            SmallSecondaryButton(text = stringResource(R.string.home_msg_refresh), onClick = {
                scope.launch { refreshTopBarMessages(repository, isCurrent) }
            })
        }
        if (rows.isEmpty()) {
            Text(
                text = if (reply.length() == 0) stringResource(R.string.home_msg_not_loaded)
                else stringResource(R.string.home_msg_empty),
                style = COUITheme.textStyles.bodyM,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
            )
        } else {
            Text(
                text = stringResource(R.string.home_msg_section),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 4.dp),
            )
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    rows.forEach { row ->
                        item {
                            val unread = row.opt("unread") == true ||
                                row.couiText("unread").lowercase(Locale.ROOT) in setOf("1", "true")
                            BasicComponent(
                                title = row.couiText("title", "msgTitle", fallback = stringResource(R.string.home_msg_untitled)),
                                summary = row.couiText("time", "createDate", fallback = ""),
                                startBadge = unread,
                                endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary) },
                                onClick = { detail = row },
                            )
                        }
                    }
                }
            }
        }
    }
    val shown = detail
    CouiOverlayDialog(
        show = show && shown != null,
        title = shown?.couiText("title", "msgTitle", fallback = stringResource(R.string.home_msg_untitled)),
        summary = shown?.couiText("detail", "content", "msgContent", "body", fallback = ""),
        onDismissRequest = { detail = null },
    ) {
        DialogButtonBar(
            negative = null,
            positive = DialogButtonBarAction(stringResource(R.string.cv_confirm)) { detail = null },
        )
    }
}

private fun CouiState.messageIdentity() = listOf(currentAccountId, account?.token.orEmpty(), account?.userid.orEmpty())

private suspend fun refreshTopBarMessages(
    repository: CouiRepository,
    isCurrent: () -> Boolean,
    unreadFirst: Boolean = false,
) {
    val endpoints = if (unreadFirst) listOf("msg_unread", "msg_list") else listOf("msg_list", "msg_unread")
    endpoints.forEach { topBarMessageCall(repository, it, isCurrent) }
}

private suspend fun topBarMessageCall(repository: CouiRepository, endpoint: String, isCurrent: () -> Boolean): CouiReply? =
    try {
        repository.call(endpoint, isCurrent = isCurrent)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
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

/** 与爱车页相同的消息口径；用资源区分未加载、未读以及最近条数。 */
@Composable
private fun messageSubtitle(state: CouiState, reply: JSONObject, messageCount: Int): String {
    val unread = state.obj("msg_unread").optInt("noRead", -1)
    return when {
        messageCount == 0 && reply.length() == 0 -> stringResource(R.string.chf_messages_pending)
        messageCount == 0 && unread > 0 -> stringResource(R.string.chf_messages_pending_unread, unread)
        unread > 0 -> stringResource(R.string.chf_messages_unread, unread)
        else -> stringResource(R.string.chf_messages_recent, messageCount)
    }
}
