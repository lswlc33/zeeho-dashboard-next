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
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CircularProgressIndicator
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.Check
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Theme
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 车辆设置页 / 我的页共用的顶栏右侧按钮与弹层（用户要求：只保留三颗，不做全量）。
 *
 * 三颗依次是「消息通知」「主题」「APP 设置」，与「爱车」页同一套含义；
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
    // 与爱车页共用入口与总数，核对中仍可打开消息面板重试。
    Box {
        IconButton(onClick = { bar.messages = true }) {
            Icon(COUIIcons.Email, stringResource(
                if (unread == null) R.string.cmi_messages_pending else R.string.home_topbar_messages))
        }
        if (unread != null && unread > 0) Box(
            modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp)
                .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                .clip(CircleShape).background(COUITheme.colorScheme.primary).padding(horizontal = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (unread > 99) "99+" else unread.toString(),
                style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.onPrimary,
                maxLines = 1,
            )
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
    monetEnabled: Boolean,
    onThemeModeChanged: (String) -> Unit,
    onAccentChanged: (String) -> Unit,
    onMonetChanged: (Boolean) -> Unit,
    onOpen: (String) -> Unit,
) {
    var pendingThemeRoute by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("coui_ui", 0) }
    val uiRevision = rememberUiPrefsRevision()
    val vehicleTheme = remember(preferences, uiRevision, state.selectedVin, state.currentAccountId) {
        preferences.getString("vehicle_theme", VEHICLE_THEME_GEOMETRY).orEmpty()
            .takeIf { it == VEHICLE_THEME_NINEBOT } ?: VEHICLE_THEME_GEOMETRY
    }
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
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup { item {
                SwitchPreference(
                    title = stringResource(R.string.home_theme_monet),
                    summary = stringResource(R.string.home_theme_monet_hint),
                    checked = monetEnabled,
                    onCheckedChange = onMonetChanged,
                )
            } }
        }
        PreferenceCategory(title = stringResource(R.string.home_theme_personal))
        ArrowPreferenceCompat(
            title = stringResource(R.string.home_theme_vehicle_art),
            summary = stringResource(R.string.home_theme_vehicle_art_hint),
            onClick = { pendingThemeRoute = "vehicle_model"; bar.theme = false },
        )
        PreferenceCategory(title = stringResource(R.string.home_theme_vehicle))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup { item {
                CouiVehicleThemeDropdown(vehicleTheme) { picked ->
                    saveCouiVehicleTheme(preferences, picked)
                }
            } }
        }
        PreferenceCategory(title = stringResource(R.string.home_theme_color))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup { item { CouiAccentDropdown(accentKey, onAccentChanged) } }
        }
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
    val inbox = LocalCouiMessageInbox.current ?: rememberCouiMessageInbox(repository, state)
    val market = LocalCouiMarketInbox.current
    val identity = state.messageReadIdentity()
    val (_, markRead) = rememberCouiMessageReads(state)
    val session = remember(repository, identity, show) { CouiMessageReadSession(identity) }
    var detail by remember(session) { mutableStateOf<JSONObject?>(null) }
    var detailShown by remember(session) { mutableStateOf(false) }
    var confirmReadAll by remember(session) { mutableStateOf(false) }
    var allReadBusy by remember(session) { mutableStateOf(false) }
    var allReadFeedback by remember(session) { mutableStateOf<Int?>(null) }
    val scroll = androidx.compose.foundation.rememberScrollState()
    val rows = inbox.rows
    val read = inbox.localReadIds
    val unread = couiVisibleMessageUnread(state, inbox)
    fun isCurrent() = show && !session.closed && repository.state.value.messageReadIdentity() == identity
    if (show) session.acceptRows(rows, repository.state.value.messageReadIdentity())
    DisposableEffect(session) {
        onDispose { session.close(repository.state.value.messageReadIdentity(), markRead) }
    }
    fun refresh() {
        if (!isCurrent() || allReadBusy) return
        allReadFeedback = null
        inbox.refresh()
        market?.refresh()
    }
    LaunchedEffect(repository, show, identity) {
        if (show) refresh() else detailShown = false
    }
    // The sheet owns one scroll container. Observe its actual bottom, including subsequent layout changes.
    LaunchedEffect(show, inbox, scroll, session) {
        if (show) androidx.compose.runtime.snapshotFlow {
            scroll.maxValue != Int.MAX_VALUE && scroll.value >= scroll.maxValue && inbox.loaded &&
                !inbox.loading && !inbox.markingRead && inbox.hasMore && inbox.issue == CouiMessageInboxIssue.NONE
        }.collect { bottom -> if (bottom && isCurrent()) inbox.loadMore() }
    }
    CouiBottomSheet(
        show = show,
        title = stringResource(R.string.cmi_title),
        subtitle = if (unread == null) stringResource(R.string.cmi_unread_pending)
            else stringResource(R.string.cmi_unread_total, unread),
        scrollState = scroll,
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
            val label = stringResource(R.string.cms_read_all)
            IconButton(
                onClick = { confirmReadAll = true },
                enabled = isCurrent() && !allReadBusy && !inbox.markingRead &&
                    (inbox.available || market?.available == true),
                modifier = Modifier.semantics { contentDescription = label },
            ) {
                if (allReadBusy || inbox.markingRead) CircularProgressIndicator(size = 24.dp)
                else Icon(COUIIcons.Basic.Check, null, Modifier.size(24.dp))
            }
        },
        endAction = {
            val refreshLabel = stringResource(R.string.cms_refresh)
            val refreshingLabel = stringResource(R.string.cms_refreshing)
            IconButton(
                onClick = ::refresh,
                enabled = !inbox.refreshing && !allReadBusy && !inbox.markingRead,
                modifier = Modifier.semantics {
                    contentDescription = refreshLabel
                    if (inbox.refreshing) stateDescription = refreshingLabel
                },
            ) {
                if (inbox.refreshing) CircularProgressIndicator(size = 24.dp)
                else Icon(COUIIcons.Refresh, null, Modifier.size(24.dp))
            }
        },
    ) {
        allReadFeedback?.let { message ->
            Text(stringResource(message), style = COUITheme.textStyles.bodyM,
                color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.fillMaxWidth().padding(16.dp))
        }
        PreferenceCategory(title = stringResource(R.string.cmi_vehicle_section))
        if (rows.isEmpty()) {
            Text(
                text = stringResource(if (inbox.loaded) R.string.home_msg_empty else R.string.home_msg_not_loaded),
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
        if (inbox.loading && !inbox.refreshing) {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(size = 24.dp)
            }
        }
        if (inbox.issue != CouiMessageInboxIssue.NONE) {
            BasicComponent(
                title = stringResource(if (inbox.issue == CouiMessageInboxIssue.REPEATED_PAGE)
                    R.string.cmi_repeated_page else R.string.cmi_load_failed),
                summary = stringResource(R.string.cmi_retry_hint),
                onClick = ::refresh,
            )
        } else if (inbox.loaded && !inbox.hasMore) {
            Text(stringResource(R.string.cmi_end), style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.fillMaxWidth().padding(16.dp))
        }
        CouiWallpaperRepliesSection()
    }
    CouiOverlayDialog(
        show = show && confirmReadAll,
        title = stringResource(R.string.cms_read_all),
        summary = stringResource(R.string.cmi_read_all_confirm),
        onDismissRequest = { confirmReadAll = false },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cf_cancel)) { confirmReadAll = false },
            positive = DialogButtonBarAction(stringResource(R.string.cf_confirm), recommended = true, enabled = !allReadBusy) {
                confirmReadAll = false
                if (isCurrent() && !allReadBusy) scope.launch {
                    allReadBusy = true
                    allReadFeedback = null
                    try {
                        // Both sources have independent readback; neither may mask the other's failure.
                        val vehicleOk = !inbox.available || inbox.markAllRead()
                        if (!isCurrent()) return@launch
                        val marketOk = market?.let { !it.available || it.markAllRead() } ?: true
                        if (!isCurrent()) return@launch
                        allReadFeedback = when {
                            vehicleOk && marketOk -> R.string.cmi_read_all_verified
                            inbox.readAllResult == CouiMessageReadAllResult.FAILED -> R.string.cmi_read_all_failed
                            else -> R.string.cmi_read_all_unconfirmed
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
                    } catch (_: Exception) {
                        if (isCurrent()) allReadFeedback = R.string.cmi_read_all_unconfirmed
                    } finally { allReadBusy = false }
                }
            },
        )
    }
    detail?.let { VehicleMessageDialog(it, show && detailShown) { detailShown = false } }
}

@Composable
private fun VehicleMessageDialog(row: JSONObject, show: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val title = row.couiText("title", "msgTitle", fallback = stringResource(R.string.home_msg_untitled))
    val body = row.couiText("detail", "content", "msgContent", "body", fallback = "").takeUnless { it.isBlank() || it == title }
    val imageUrl = row.couiText("thumb", "imageUrl", "addressThumbnail").takeIf { it.startsWith("https://", ignoreCase = true) }
    if (imageUrl == null) {
        CouiOverlayDialog(show = show, title = title, summary = body, onDismissRequest = onClose) {
            DialogButtonBar(negative = null, positive = DialogButtonBarAction(stringResource(R.string.coui_confirm), recommended = true, onClick = onClose))
        }
    } else {
        val image by androidx.compose.runtime.produceState(HomeVehicleImageCache.peek(imageUrl), imageUrl, show) {
            if (show) value = HomeVehicleImageCache.load(context, imageUrl)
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
