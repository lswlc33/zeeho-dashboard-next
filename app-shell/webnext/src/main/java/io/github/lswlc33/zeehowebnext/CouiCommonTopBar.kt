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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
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
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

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
    // extra 是当前页面的专属入口，必须排在右侧通用按钮最左边。
    extra()
    val unread = couiVisibleMessageUnread(state)
    // 与爱车页共用入口与总数，核对中仍可打开消息面板重试。
    Box {
        HomeSurfaceIconButton(onClick = { bar.messages = true }) {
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
    HomeSurfaceIconButton(onClick = { bar.theme = true }) {
        Icon(COUIIcons.Theme, stringResource(R.string.home_topbar_theme))
    }
    HomeSurfaceIconButton(onClick = { bar.settings = true }) {
        Icon(COUIIcons.Settings, stringResource(R.string.home_topbar_settings))
    }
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
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup { item {
                ArrowPreference(
                    title = stringResource(R.string.home_theme_vehicle_art),
                    summary = stringResource(R.string.home_theme_vehicle_art_hint),
                    onClick = { pendingThemeRoute = "vehicle_model"; bar.theme = false },
                )
            } }
        }
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp)) {
            CardListGroup { item {
                ArrowPreference(
                    title = stringResource(R.string.app_custom_wallpaper_title),
                    summary = stringResource(R.string.app_custom_wallpaper_summary),
                    onClick = { pendingThemeRoute = HOME_WALLPAPER_ROUTE; bar.theme = false },
                )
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

@Composable
internal fun CouiTopBarMessageSheet(
    show: Boolean,
    state: CouiState,
    repository: CouiRepository,
    onDismiss: () -> Unit,
) {
    // 入口与角标保持不变；面板内部升级为车辆/系统/互动/交易/私聊五个 chip 分类。
    CouiMessageCenterSheet(show = show, state = state, repository = repository, onDismiss = onDismiss)
}
