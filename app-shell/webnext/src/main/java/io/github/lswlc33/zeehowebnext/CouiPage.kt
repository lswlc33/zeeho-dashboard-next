// COUI page recipe: suqi8/coui 550c1c5, Apache-2.0.
@file:OptIn(ExperimentalScrollBarApi::class)

package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.COUIScrollBehavior
import io.github.suqi8.coui.kmp.basic.FabPosition
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.ScrollBehavior
import io.github.suqi8.coui.kmp.basic.SmallTopAppBar
import io.github.suqi8.coui.kmp.basic.SnackbarHost
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.ToolbarPosition
import io.github.suqi8.coui.kmp.basic.TopAppBar
import io.github.suqi8.coui.kmp.basic.TopAppBarDefaults
import io.github.suqi8.coui.kmp.basic.TopAppBarSearchState
import io.github.suqi8.coui.kmp.basic.VerticalScrollBar
import io.github.suqi8.coui.kmp.basic.glowScrollOffsetPx
import io.github.suqi8.coui.kmp.basic.rememberScrollBarAdapter
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.TopAppBarGlow
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Back
import io.github.suqi8.coui.kmp.interfaces.ExperimentalScrollBarApi
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.overScrollVertical
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import io.github.suqi8.coui.kmp.utils.scrollEndHaptic
import io.github.lswlc33.zeehocoui.ui.LocalMediaRootWallpaper
import io.github.suqi8.coui.kmp.basic.PullToRefresh
import io.github.suqi8.coui.kmp.basic.RefreshState
import io.github.suqi8.coui.kmp.basic.rememberPullToRefreshState

/** The top bar layouts a [CouiPageScaffold] can use. */
enum class CouiTopBarStyle {
    /** A collapsing large title; with `wide = true` the pinned small bar of wide windows. */
    Large,

    /** Always the pinned small bar. */
    Small,

    /** The ColorOS Settings home bar: 116dp tall, 40sp title, 24dp / 18dp margins. */
    SettingsHome,
}

/** What page content needs to lay out under the page chrome. */
@Stable
class CouiPageContentScope(
    val contentPadding: PaddingValues,
    val scrollBehavior: ScrollBehavior,
    val backdrop: LayerBackdrop?,
)

/** The scroll modifiers every page list uses: scroll-end haptic, COUI over-scroll, top bar nested scroll. */
fun Modifier.couiPageScroll(scope: CouiPageContentScope): Modifier = this
    .scrollEndHaptic()
    .overScrollVertical()
    .nestedScroll(scope.scrollBehavior.nestedScrollConnection)
    .fillMaxHeight()

/** Whether the window is wide enough for the pinned small top bar: 840dp, or 600dp in landscape. */
@Composable
fun isWideWindow(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) {
        val width = size.width.toDp()
        val height = size.height.toDp()
        width >= 840.dp || (width >= 600.dp && height < width)
    }
}

/**
 * A COUI page: top bar with the COUI 17 glow, the page recorded into [LocalPageBackdrop] (so
 * overlays blur it), and bar / FAB / toolbar slots that get the page as their material backdrop.
 */
@Composable
fun CouiPageScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    topBarStyle: CouiTopBarStyle = CouiTopBarStyle.Large,
    wide: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    topBarBottomContent: @Composable () -> Unit = {},
    topBarContainer: @Composable (topBar: @Composable () -> Unit) -> Unit = { topBar -> topBar() },
    topBarSearchState: TopAppBarSearchState? = null,
    snackbarHostState: SnackbarHostState? = null,
    bottomBar: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    floatingToolbar: @Composable () -> Unit = {},
    floatingToolbarPosition: ToolbarPosition = ToolbarPosition.BottomCenter,
    transparentBackground: Boolean = false,
    backgroundContent: @Composable BoxScope.() -> Unit = {},
    content: @Composable (CouiPageContentScope) -> Unit,
) {
    var pageCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val wallpaperUnderlay = if (transparentBackground && LocalRootWallpaper.current) LocalHomeWallpaperBackdrop.current else null
    val backdrop = rememberPageBackdrop(wallpaperUnderlay) { pageCoordinates }
    val scrollBehavior = COUIScrollBehavior()
    val materialBackdrop = rememberMaterialBackdropProvider(backdrop)
    val popupBlur = rememberPopupMaterialBlur(backdrop)
    Scaffold(
        modifier = modifier,
        containerColor = if (transparentBackground) Color.Transparent else COUITheme.colorScheme.background,
        topBar = {
            // 顶栏在录制层外；按钮、搜索框和锚定菜单都可采样页面。
            CompositionLocalProvider(
                LocalPageBackdrop provides backdrop,
                LocalMaterialBackdrop provides materialBackdrop,
                LocalPopupMaterialBlur provides popupBlur,
            ) {
                topBarContainer {
                    CouiPageTopBar(
                        title = title,
                        scrollBehavior = scrollBehavior,
                        backdrop = backdrop,
                        subtitle = subtitle,
                        onBack = onBack,
                        style = topBarStyle,
                        wide = wide,
                        actions = actions,
                        searchState = topBarSearchState,
                        bottomContent = topBarBottomContent,
                    )
                }
            }
        },
        // The slots sit outside the page recording, so their material can blur the page.
        bottomBar = {
            CompositionLocalProvider(
                LocalPageBackdrop provides backdrop,
                LocalMaterialBackdrop provides materialBackdrop,
            ) { bottomBar() }
        },
        floatingActionButton = {
            CompositionLocalProvider(
                LocalPageBackdrop provides backdrop,
                LocalMaterialBackdrop provides materialBackdrop,
            ) { floatingActionButton() }
        },
        floatingActionButtonPosition = floatingActionButtonPosition,
        floatingToolbar = {
            // 悬浮编辑栏按压时会缩放胶囊；若同时采样页面材质模糊，背后内容会随胶囊一起缩放透出。
            CompositionLocalProvider(
                LocalPageBackdrop provides backdrop,
                LocalMaterialBackdrop provides null,
            ) { floatingToolbar() }
        },
        floatingToolbarPosition = floatingToolbarPosition,
        snackbarHost = { if (snackbarHostState != null) SnackbarHost(state = snackbarHostState) },
    ) { innerPadding ->
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        // Read the scaffold padding while the list lays out, not here: reading it during
        // composition makes the list trail the collapsing top bar by one frame.
        val padding = remember(innerPadding, navBottom) { PageContentPadding(innerPadding, navBottom) }
        val scope = remember(padding, scrollBehavior, backdrop) {
            CouiPageContentScope(padding, scrollBehavior, backdrop)
        }
        Box(Modifier.fillMaxSize()
            .onGloballyPositioned { pageCoordinates = it }
            .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)) {
            backgroundContent()
            CompositionLocalProvider(
                LocalPageBackdrop provides backdrop,
                // 内容在录制层内，不能继承外壳/父页面的 view backdrop，防止自采样。
                LocalMaterialBackdrop provides null,
                LocalPopupMaterialBlur provides popupBlur,
            ) {
                content(scope)
            }
        }
    }
}

/** The page content padding: the scaffold padding plus a 12dp top gap, read lazily. */
@Stable
private class PageContentPadding(
    private val innerPadding: PaddingValues,
    private val navBottom: Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = innerPadding.calculateLeftPadding(layoutDirection)

    override fun calculateTopPadding(): Dp = innerPadding.calculateTopPadding() + 12.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = innerPadding.calculateRightPadding(layoutDirection)

    override fun calculateBottomPadding(): Dp = max(innerPadding.calculateBottomPadding(), navBottom)
}

/** 仅根页为实际悬浮导航预留空间，独立子页不留一整块空白。 */
internal val LocalCouiBottomBarClearance = androidx.compose.runtime.staticCompositionLocalOf { 0.dp }

internal val LocalCouiAppFeedback = androidx.compose.runtime.staticCompositionLocalOf<SnackbarHostState?> { null }

/**
 * A [CouiPageScaffold] whose content is a lazy list with the page scroll behaviour and a scroll bar.
 *
 * @param wide Use the pinned small bar of wide windows, e.g. `wide = isWideWindow()`.
 * @param overlays Dialogs and bottom sheets of the page. They live here, beside the list, so they
 *   keep the page backdrop and are not disposed when a lazy item scrolls out of view.
 */
@Composable
fun CouiPage(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    topBarStyle: CouiTopBarStyle = CouiTopBarStyle.Large,
    wide: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    topBarBottomContent: @Composable () -> Unit = {},
    topBarContainer: @Composable (topBar: @Composable () -> Unit) -> Unit = { topBar -> topBar() },
    topBarSearchState: TopAppBarSearchState? = null,
    snackbarHostState: SnackbarHostState? = null,
    listState: LazyListState = rememberLazyListState(),
    overlays: @Composable () -> Unit = {},
    floatingToolbar: @Composable () -> Unit = {},
    /** 下拉刷新：非空即启用，值表示「正在刷新」，回调触发重载。弹窗类页面不传。 */
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    transparentBackground: Boolean = false,
    backgroundContent: @Composable BoxScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val bottomClearance = LocalCouiBottomBarClearance.current
    CouiPageScaffold(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        onBack = onBack,
        topBarStyle = topBarStyle,
        wide = wide,
        actions = actions,
        topBarBottomContent = topBarBottomContent,
        topBarContainer = topBarContainer,
        snackbarHostState = snackbarHostState,
        topBarSearchState = topBarSearchState,
        transparentBackground = transparentBackground,
        backgroundContent = backgroundContent,
        floatingToolbar = floatingToolbar,
    ) { scope ->
        Box(Modifier.fillMaxSize()) {
            // 列表从窗口顶部开始录制，内容内边距随列表滚走，顶栏才有内容可以采样。
            // COUI 的 contentPadding 只把刷新指示器移到顶栏下，不移动或裁切列表视口。
            val cp = scope.contentPadding
            val list: @Composable () -> Unit = {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.couiPageScroll(scope),
                    contentPadding = cp,
                    // COUI lists fling through SpringOverScroller, longer than Compose's default spline.
                    flingBehavior = rememberCOUIFlingBehavior(),
                ) {
                    content()
                    // 根页避开实际悬浮导航；二级页保留24dp自然尾距。
                    item(key = "coui_page_tail") { Spacer(Modifier.height(24.dp + bottomClearance)) }
                }
            }
            if (onRefresh != null) {
                CouiPullToRefresh(isRefreshing = refreshing, onRefresh = onRefresh, indicatorPadding = cp) { list() }
            } else {
                list()
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                trackPadding = scope.contentPadding,
            )
            CompositionLocalProvider(
                LocalRootWallpaper provides false,
                LocalHomeWallpaperSurface provides CouiHomeWallpaperSurfaceConfig(),
                LocalHomeWallpaperBackdrop provides null,
            ) { overlays() }
        }
    }
}

/**
 * 下拉刷新的「令牌」封装：解决 isRefreshing 收不到 true→false 导致页面永久卡在 Refreshing 的问题。
 *
 * PullToRefresh 的复位条件是「state==Refreshing 且 isRefreshing 变成 false」。
 * 如果 isRefreshing 直接取「页面 busy」而 onRefresh 里又有 `if (busy) return` 早退，
 * 用户在加载中下拉一次就再也不会产生这个翻转 —— 状态机停在 Refreshing，
 * 之后 onPreScroll 吞掉全部滚动事件，表现就是「整页突然滑不动了」。
 *
 * 这里把两件事解耦：
 *  · refreshing 只取手势自己的 pulling，后台请求不能锁住整页滚动；
 *  · 已有读写先结束，再触发重读；跨帧提交状态，并在超时或取消时释放。
 *
 * @param busy 页面真实的取数/写入态
 * @param trigger 触发重读的动作（通常是 refresh++ 之类）
 */
@Composable
internal fun rememberCouiPullRefresh(
    busy: Boolean,
    trigger: () -> Unit,
): Pair<Boolean, () -> Unit> {
    val currentBusy by rememberUpdatedState(busy)
    val currentTrigger by rememberUpdatedState(trigger)
    var pulling by remember { mutableStateOf(false) }
    var token by remember { mutableIntStateOf(0) }
    LaunchedEffect(token) {
        if (token == 0) return@LaunchedEffect
        pulling = true
        try {
            withFrameNanos { }
            withFrameNanos { }
            // 写入或首屏加载尚未结束时排队，避免刷新取消写入回读。
            // 超时只结束手势，不取消实际业务请求；列表必须始终能恢复滚动。
            withTimeoutOrNull(15_000L) {
                while (currentBusy) withFrameNanos { }
                currentTrigger()
                // 触发值改变后，等取数 effect 真正启动再检查 busy。
                withFrameNanos { }
                withFrameNanos { }
                while (currentBusy) withFrameNanos { }
            }
            withFrameNanos { }
        } finally {
            pulling = false
        }
    }
    return pulling to { token++ }
}

/**
 * 全站统一的下拉刷新容器。
 *
 * 三处口径都收敛到这里，避免各页各写一遍：
 *  · 文案：COUI 默认是英文，这里换成「别拽啦！」「少女祈祷中 ...」；
 *  · 指示器：15dp、灰色（同说明文字色），不抢视线（用户要求「不要太显眼，包括文字」）；
 *  · 颜色同时传给文字样式，否则文字仍是主题色，和灰色圆圈对不上。
 */
@Composable
internal fun CouiPullToRefresh(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    indicatorPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable () -> Unit,
) {
    // 说明文字的灰色：labelSecondary 比 labelTertiary 稳一点，深色下也不会糊进背景。
    val quiet = COUITheme.colorScheme.labelSecondary
    val pullState = rememberPullToRefreshState()
    val refreshTexts = listOf(
        androidx.compose.ui.res.stringResource(R.string.coui_pull_down),
        androidx.compose.ui.res.stringResource(R.string.coui_pull_release),
        androidx.compose.ui.res.stringResource(R.string.coui_pull_refreshing),
        androidx.compose.ui.res.stringResource(R.string.coui_pull_done),
    )
    PullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier.fillMaxSize(),
        contentPadding = indicatorPadding,
        pullToRefreshState = pullState,
        color = couiPullRefreshIndicatorColor(
            pullState.refreshState, quiet, COUITheme.colorScheme.backgroundWithCard,
        ),
        circleSize = 15.dp,
        refreshTexts = refreshTexts,
        refreshTextStyle = androidx.compose.ui.text.TextStyle(
            fontSize = 13.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
            color = quiet,
        ),
        content = content,
    )
}

/**
 * COUI 2.1.0 的胶囊用两段圆弧和两条圆头线分别绘制，半透明色会在四个接头重复叠加。
 * 先与 Scaffold 的实际底色合成，保留单次描边的观感；不透明色在接头重叠时不再增亮。
 * 仅适配拉过阈值的胶囊；其余阶段会自行覆盖 alpha，必须保留原始 RGB 和动画。
 */
internal fun couiPullRefreshIndicatorColor(
    state: RefreshState, color: Color, background: Color,
): Color = if (state == RefreshState.ThresholdReached) color.compositeOver(background) else color

/** The page top bar, with the COUI 17 condensed-light glow when the page is recorded into [backdrop]. */
@Composable
fun CouiPageTopBar(
    title: String,
    scrollBehavior: ScrollBehavior,
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    style: CouiTopBarStyle = CouiTopBarStyle.Large,
    wide: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    searchState: TopAppBarSearchState? = null,
    bottomContent: @Composable () -> Unit = {},
) {
    val colors = COUITheme.colorScheme
    val artworkBackgroundActive = LocalMediaRootWallpaper.current
    // Current artwork already supplies the page underlay; keep the COUI chrome transparent.
    val barColor = if (backdrop != null || artworkBackgroundActive) Color.Transparent else colors.backgroundWithCard
    val glow: (@Composable BoxScope.() -> Unit)? = if (backdrop != null && !artworkBackgroundActive) {
        {
            TopAppBarGlow(
                backdrop = backdrop,
                scrollOffsetPx = scrollBehavior.glowScrollOffsetPx(),
                isDark = colors.isDark,
                baseColor = colors.backgroundWithCard,
                enabled = true,
            )
        }
    } else {
        null
    }
    val navigationIcon: @Composable () -> Unit = {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = COUIIcons.Back,
                    contentDescription = stringResource(R.string.coui_back),
                    tint = colors.labelPrimary,
                )
            }
        }
    }
    if (style == CouiTopBarStyle.Small || (wide && style == CouiTopBarStyle.Large)) {
        SmallTopAppBar(
            title = title,
            modifier = modifier,
            subtitle = subtitle,
            color = barColor,
            scrollBehavior = scrollBehavior,
            glow = glow,
            navigationIcon = navigationIcon,
            actions = actions,
            bottomContent = bottomContent,
        )
    } else {
        // The settings home bar keeps the default title morph, so the small title stays pinned.
        val home = style == CouiTopBarStyle.SettingsHome
        TopAppBar(
            title = title,
            modifier = modifier,
            subtitle = subtitle,
            color = barColor,
            scrollBehavior = scrollBehavior,
            expandedHeight = if (home) 116.dp else TopAppBarDefaults.ExpandedHeight,
            largeTitleFontSize = if (home) 40.sp else TopAppBarDefaults.largeTitleFontSize(),
            titlePadding = if (home) 24.dp else Dp.Unspecified,
            largeTitleBottomMargin = if (home) 18.dp else Dp.Unspecified,
            glow = glow,
            navigationIcon = navigationIcon,
            actions = actions,
            searchState = searchState,
            bottomContent = bottomContent,
        )
    }
}
