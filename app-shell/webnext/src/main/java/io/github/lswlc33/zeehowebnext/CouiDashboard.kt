package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Home
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.preference.MarkWithDividerPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.ButtonPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Timer
import io.github.suqi8.coui.kmp.icon.extended.Tune
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import io.github.suqi8.coui.kmp.theme.ThemeColorSpec
import io.github.suqi8.coui.kmp.theme.ThemePaletteStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import io.github.suqi8.coui.kmp.icon.extended.All
import io.github.suqi8.coui.kmp.basic.Button
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import io.github.suqi8.coui.kmp.icon.extended.Lock
import io.github.suqi8.coui.kmp.icon.extended.Email
import androidx.compose.runtime.snapshotFlow
import io.github.suqi8.coui.kmp.icon.extended.Layers
import androidx.compose.animation.togetherWith

@Composable
fun CouiDashboard(
    repository: CouiRepository,
    backgroundRequest: Int = 0,
    foregroundOpen: Int = 0,
    onDarkChanged: (Boolean) -> Unit,
) {
    val state by repository.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // 「我的」页要显示骑行分析；它不在默认刷新批次里，切到该页且有车时单独拉一次。
    LaunchedEffect(tab, state.selectedVin, state.currentAccountId) {
        if (tab == 2 && state.vehicle != null && !state.demo) {
            // 我的页需要骑行分析与账号档案；两者都不在默认刷新批次里，进页时按当前帧补拉。
            // month_dot / vin 由 repository 自动补全，这里不自己拼。
            runCatching { repository.call("analyse") }
            runCatching { repository.call("account_uid_like") }
            runCatching { repository.call("integral_total") }
            // 智能服务到期信息来自 service_recharge，也不在默认刷新批次里。
            runCatching { repository.call("service_recharge") }
        }
    }
    var routeHistory by rememberSaveable { mutableStateOf(listOf("")) }
    val route = routeHistory.last()
    fun openRoute(id: String) { routeHistory = CouiRoutePolicy.open(routeHistory, id) }
    fun popRoute() { routeHistory = CouiRoutePolicy.back(routeHistory) }
    LaunchedEffect(backgroundRequest) { if (backgroundRequest > 0) openRoute("background") }
    val context = LocalContext.current
    val updates = remember(context) { updateActivity(context)?.let(::CouiUpdateDialogsState) }
    val updateTip = rememberCouiStartupUpdateTip(foregroundOpen, updates)
    val preferences = remember { context.getSharedPreferences("coui_ui", 0) }
    var dark by remember { mutableStateOf(preferences.getBoolean("dark", false)) }
    // 普通明暗模式通过 COUI 的 themeColor 设强调色，保留官方的页面与卡片底色。
    var themeMode by remember { mutableStateOf(preferences.getString("theme_mode", "system").orEmpty()) }
    var accentKey by remember { mutableStateOf(preferences.getString("accent", "blue").orEmpty()) }
    // 设置可能由迁移事务写入；监听持久层让迁移后的主题立即生效。
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            when (key) {
                "theme_mode" -> themeMode = prefs.getString("theme_mode", "system").orEmpty()
                "accent" -> accentKey = prefs.getString("accent", "blue").orEmpty()
                "dark" -> dark = prefs.getBoolean("dark", false)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val controller = rememberCouiThemeController(themeMode, accentColor(accentKey))
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    BackHandler(route.isNotEmpty()) { popRoute() }
    LaunchedEffect(repository) { repository.initialize() }
    LaunchedEffect(repository, state.currentAccountId, state.selectedVin) {
        // 前台自动刷新（用户指定：30 秒、静默、成功后再更新界面、不置灰当前页）：
        //  · 只在 App 处于前台时跑；后台不刷（省电，回来后下一轮会自然补上）。
        //  · silent = true：不切加载态、失败不弹错；整轮取数完成后一次性替换快照，
        //    所以用户看不到半更新的界面。
        //  · 子页面的自动刷新挂在同一个 updatedAt 上（见各页的 LaunchedEffect），
        //    离开子页时那个效果随组合销毁自动暂停。
        if (state.account != null) while (true) {
            delay(30_000)
            if (AppState.foreground) runCatching { repository.refresh(silent = true) }
        }
    }
    LaunchedEffect(state.error) { if (state.error.isNotBlank()) snackbar.showSnackbar(state.error) }
    // 字体：按系统字体名（mipro → miui → misans）解析 MiSans，零 APK 体积；
    // 非 HyperOS 机型自动回退系统默认字体（不打包字体文件，也不违反 MiSans 许可）。
    COUITheme(controller = controller, textStyles = CouiFonts.textStyles()) {
        // 全局特性：平滑圆角（COUI 17 squircle）、材质效果与模糊，三者在组合根一次性打开。
        // LocalCouiBlurEnabled 控制页面 backdrop/对话框毛玻璃；LocalCOUIMaterialEffectEnabled
        // 控制按钮/浮动栏的材质层；LocalSquircleEnabled 让圆角走超椭圆而非普通圆弧。
        CompositionLocalProvider(
            LocalCouiBlurEnabled provides true,
            LocalCouiUpdateDialogs provides updates,
            io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled provides true,
            io.github.suqi8.coui.kmp.squircle.LocalSquircleEnabled provides true,
        ) {
        val isDark = COUITheme.colorScheme.isDark
        DisposableEffect(isDark) { onDarkChanged(isDark); onDispose {} }
        // 沉浸式底栏：底栏不再作为 Scaffold 的 bottomBar（那会给内容留一条实心占位），
        // 改成叠在内容之上的悬浮胶囊，页面列表滚到它下面透出内容（与原网页 .tabbar 一致）。
        Scaffold(snackbarHost = { SnackbarHost(state = snackbar) }) { padding ->
            CouiSystemDialogs(updates, foregroundOpen)
            val modifier = Modifier.fillMaxSize()
            // 每次从子页打开另一页都压栈；返回只弹一层，保留原来的入口页和标签页。
            val navStack = routeHistory.map { CouiRoute(it) }
            val routeContent: @Composable (String) -> Unit = { id ->
            androidx.compose.runtime.CompositionLocalProvider(LocalCouiBottomBarClearance provides if (id.isEmpty()) 86.dp else 0.dp) {
            when {
                // 「登录与账号」整页已移除：这里只剩「添加账号」（token / 手机号 两个页签）。
                id == "accounts" -> CouiAddAccountPage(repository, onBack = { popRoute() }, modifier = modifier,
                    onCapture = { openRoute("capture") })
                // 原版点「停车位置」打开的是全屏大地图（#/map），不是列表页；这里保持同一落点。
                id == "big_map" -> CouiBigMapPage(state, repository, onBack = { popRoute() }, modifier = modifier)
                id == "location" -> CouiLocationPage(state, onBack = { popRoute() }, modifier = modifier)
                id == "audio_market" -> CouiAudioMarketPage(repository, { popRoute() }, modifier)
                id == "audio" -> CouiMediaFeaturePage(id, repository, { popRoute() }, modifier, onOpenMarket = { openRoute("audio_market") })
                id == "cast" -> CouiMediaFeaturePage(id, repository, { popRoute() }, modifier)
                id == "notification_history" -> CouiNotificationHistoryPage(state.demo, { popRoute() }, modifier)
                id in setOf("background", "notifications", "widgets") -> CouiSystemPage(id, repository, { popRoute() }, modifier)
                id == "vehicle_share" -> CouiVehicleSharePage(repository, { popRoute() }, modifier)
                id == "vehicle_nfc" -> CouiNfcPage(repository, { popRoute() }, modifier)
                id == "wallpapers" -> CouiWallpaperPage(repository, { popRoute() }, modifier,
                    onOpenExperimental = { openRoute("wallpaper_experimental") })
                id == "wallpaper_experimental" -> CouiWallpaperExperimentalPage(repository, { popRoute() }, modifier)
                // 车辆立绘 / 3D 模型（原版 app/vehicle-style.js）：数据全来自 vehicle_home，
                // 只读不写，所以直接把当前 state 传进去，不额外拉接口。
                id == "vehicle_model" -> CouiVehicleModelPage(state, { popRoute() }, modifier,
                    widgetStateProvider = { repository.state.value })
                id in setOf("logs", "cache", "automation") -> CouiUtilityPage(id, repository, { popRoute() }, modifier)
                id == "tasks" -> CouiTasksPage(repository, { popRoute() }, modifier, onOpen = { openRoute(it) })
                // 抓取登录信息（旧网页 auth.js 的 capturepage 弹层）：原生 VPN 抓包页。
                id == "capture" -> CouiCapturePage(repository, { popRoute() }, modifier)
                id == "catalog" -> {
                    // 工具目录接 COUI 顶栏搜索：标题不移动，进搜索后内容淡出、结果淡入。
                    var searching by rememberSaveable { mutableStateOf(false) }
                    var query by rememberSaveable { mutableStateOf("") }
                    val searchState = rememberTopAppBarSearchState(active = searching)
                    CouiPageScaffold(
                        title = stringResource(R.string.coui_settings),
                        modifier = modifier,
                        onBack = { popRoute() },
                        topBarSearchState = searchState,
                        topBarBottomContent = {
                            TopAppBarSearchBar(
                                query = query,
                                onQueryChange = { query = it },
                                expanded = searching,
                                onExpandedChange = { searching = it; if (!it) query = "" },
                                cancelText = stringResource(R.string.coui_cancel),
                                label = stringResource(R.string.cf_search_hint),
                            )
                        },
                    ) { page ->
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                            if (searchState.isContentVisible) {
                                CouiSettingsContent(state, { openRoute(it) },
                                    Modifier.couiPageScroll(page).topAppBarSearchContent(searchState), page.contentPadding)
                            }
                            if (searchState.isResultsVisible) {
                                CouiSettingsResults(state, query, { openRoute(it) },
                                    Modifier.couiPageScroll(page).topAppBarSearchResults(searchState), page.contentPadding)
                            }
                        }
                    }
                }
                id == "settings" -> CouiVehicleSettingsPage(repository, { popRoute() }, modifier, onOpen = { openRoute(it) },
                    themeMode = themeMode, accentKey = accentKey,
                    onThemeModeChanged = { themeMode = it; preferences.edit().putString("theme_mode", it).apply() },
                    onAccentChanged = { accentKey = it; preferences.edit().putString("accent", it).apply() })
                id in setOf("battery", "battery_history") -> CouiBatteryPage(repository, { popRoute() }, modifier)
                id in setOf("charge", "ride", "tire") -> CouiHistoryPage(id, repository, { popRoute() }, modifier)
                // COUI 的恢复入口直接承接旧版账号、设置与历史迁移。
                id == "recovery" -> CouiMigrationPage(repository, { popRoute() }, modifier)
                id.isNotEmpty() -> CouiFeaturePage(id, repository, { popRoute() }, modifier)
                // 三页放进横向 Pager：左右滑动即可切换（原版 U.bindHorizontalPages 的行为），
                // 点底栏时通过 animateScrollToPage 同步过去，两种操作共用同一个 pagerState。
                else -> {
                    val pagerState = rememberPagerState(initialPage = tab) { 3 }
                    // 程序动画的目标页。动画期间 settledPage 会短暂报出中间页，
                    // 若直接把 settledPage 回写 tab，会反向触发动画、两边互相拉锯，
                    // 页面就卡在两页之间（实测就是这么卡住的）。
                    var programmaticTarget by remember { mutableStateOf<Int?>(null) }
                    // 底栏点击 → 平滑滚到目标页。
                    LaunchedEffect(tab) {
                        if (pagerState.currentPage != tab) {
                            programmaticTarget = tab
                            try { pagerState.animateScrollToPage(tab) }
                            finally { programmaticTarget = null }
                        }
                    }
                    // 只有「非程序动画」的滚动结束才回写 tab（即用户横滑）。
                    LaunchedEffect(pagerState) {
                        snapshotFlow { pagerState.settledPage }.collect { settled ->
                            if (programmaticTarget == null && settled != tab) tab = settled
                        }
                    }
                    androidx.compose.foundation.pager.HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        key = { it },
                    ) { page ->
                        when (page) {
                            0 -> CouiHomePage(state, repository, { openRoute(it) }, Modifier.fillMaxSize(),
                                active = route.isEmpty() && pagerState.settledPage == 0 && !pagerState.isScrollInProgress,
                                topTip = updateTip,
                                onDemoChanged = { enabled -> scope.launch { repository.demoMode(enabled) } },
                                onDarkChanged = { dark = it; preferences.edit().putBoolean("dark", it).apply() },
                                themeMode = themeMode,
                                accentKey = accentKey,
                                onThemeModeChanged = {
                                    themeMode = it
                                    preferences.edit().putString("theme_mode", it).apply()
                                },
                                onAccentChanged = {
                                    accentKey = it
                                    preferences.edit().putString("accent", it).apply()
                                })
                            1 -> CouiVehicleSettingsPage(repository, onBack = null, modifier = Modifier.fillMaxSize(), onOpen = { openRoute(it) },
                                themeMode = themeMode, accentKey = accentKey,
                                onThemeModeChanged = { themeMode = it; preferences.edit().putString("theme_mode", it).apply() },
                                onAccentChanged = { accentKey = it; preferences.edit().putString("accent", it).apply() })
                            else -> CouiProfileContent(state, repository, { openRoute(it) }, dark, {
                                dark = it
                                preferences.edit().putBoolean("dark", it).apply()
                            }, onDemoChange = { enabled -> scope.launch { repository.demoMode(enabled) } },
                                modifier = Modifier.fillMaxSize(),
                                onSelectAccount = { id -> scope.launch { runCatching {
                                    repository.selectAccount(id,
                                        followVehicle = preferences.getString("acc_mode", "separate") != "aggregate")
                                } } },
                                themeMode = themeMode, accentKey = accentKey,
                                onThemeModeChanged = { themeMode = it; preferences.edit().putString("theme_mode", it).apply() },
                                onAccentChanged = { accentKey = it; preferences.edit().putString("accent", it).apply() })
                        }
                    }
                }
            }
            }
            }
            val navProvider = androidx.navigation3.runtime.entryProvider<androidx.navigation3.runtime.NavKey> {
                entry<CouiRoute> { key -> routeContent(key.id) }
            }
            val navEntries = androidx.navigation3.runtime.rememberDecoratedNavEntries(
                backStack = navStack,
                entryDecorators = listOf(
                    androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator(),
                ),
                entryProvider = navProvider,
            )
            CouiNavigationMaterialHost(navigationBar = {
                // 只有三 Tab 主界面显示悬浮底栏；作为录制层的同级，从背后页面取样。
                if (route.isEmpty()) {
                    val itemColors = FloatingNavigationBarDefaults.itemColors(selectedColor = COUITheme.colorScheme.primary)
                    FloatingNavigationBar(Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) {
                        FloatingNavigationBarItem(tab == 0, { tab = 0 }, COUIIcons.Home, stringResource(R.string.coui_home), colors = itemColors)
                        FloatingNavigationBarItem(tab == 1, { tab = 1 }, COUIIcons.Settings, stringResource(R.string.coui_settings), colors = itemColors)
                        FloatingNavigationBarItem(tab == 2, { tab = 2 }, COUIIcons.Contacts, stringResource(R.string.coui_me), colors = itemColors)
                    }
                }
            }) {
                androidx.navigation3.ui.NavDisplay(
                    entries = navEntries,
                    onBack = { popRoute() },
                    modifier = Modifier.fillMaxSize(),
                    // 转场必须显式给：不给就只有默认淡入，看着像"闪一下"。
                    // 进入：右侧滑入 + 旧页轻微左移淡出；返回：反方向滑出。
                    transitionSpec = {
                        (androidx.compose.animation.slideInHorizontally(
                            animationSpec = androidx.compose.animation.core.tween(280),
                        ) { it / 6 } + androidx.compose.animation.fadeIn(
                            androidx.compose.animation.core.tween(220),
                        )) togetherWith (androidx.compose.animation.fadeOut(
                            androidx.compose.animation.core.tween(180),
                        ) + androidx.compose.animation.slideOutHorizontally(
                            animationSpec = androidx.compose.animation.core.tween(280),
                        ) { -it / 12 })
                    },
                    popTransitionSpec = {
                        (androidx.compose.animation.slideInHorizontally(
                            animationSpec = androidx.compose.animation.core.tween(260),
                        ) { -it / 6 } + androidx.compose.animation.fadeIn(
                            androidx.compose.animation.core.tween(200),
                        )) togetherWith (androidx.compose.animation.fadeOut(
                            androidx.compose.animation.core.tween(180),
                        ) + androidx.compose.animation.slideOutHorizontally(
                            animationSpec = androidx.compose.animation.core.tween(260),
                        ) { it / 8 })
                    },
                )
            }

        }
        }
    }
}

@Composable
internal fun CouiProfileContent(state: CouiState, repository: CouiRepository, onOpen: (String) -> Unit, dark: Boolean, onDarkChange: (Boolean) -> Unit, onDemoChange: (Boolean) -> Unit, modifier: Modifier = Modifier, onSelectAccount: (String) -> Unit = {},
    themeMode: String = "system",
    accentKey: String = "blue",
    onThemeModeChanged: (String) -> Unit = {},
    onAccentChanged: (String) -> Unit = {},
) {
    val account = state.account
    val context = LocalContext.current
    // 摘要按真实偏好和系统事实异步读取；切号、换车与返回系统授权页都会作废旧结果。
    var backgroundSummary by remember(state.demo, state.accountEpoch, state.vehicleEpoch, state.currentAccountId, state.selectedVin) {
        mutableStateOf(ProfileBackgroundSnapshot())
    }
    var profileStatusRevision by remember { mutableIntStateOf(0) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) profileStatusRevision++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.demo, state.accounts, state.accountEpoch, state.vehicleEpoch,
        state.currentAccountId, state.selectedVin, state.updatedAt, profileStatusRevision) {
        backgroundSummary = withContext(Dispatchers.IO) { readProfileBackgroundSnapshot(context, state) }
    }
    val showAppSettingsState = remember { mutableStateOf(false) }
    // 手势独立于业务请求，慢接口不再无限锁住页面滚动。
    var profileBusy by remember { mutableStateOf(false) }
    var profileRefreshToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(profileRefreshToken) {
        if (profileRefreshToken == 0) return@LaunchedEffect
        profileBusy = true
        try {
            runCatching { repository.refresh() }
            runCatching { repository.call("analyse") }
            runCatching { repository.call("account_uid_like") }
            runCatching { repository.call("integral_total") }
            runCatching { repository.call("service_recharge") }
        } finally { profileBusy = false }
    }
    val (profilePulling, onProfileRefresh) = rememberCouiPullRefresh(profileBusy) { profileRefreshToken++ }
    // 统计格明细：直接在当前「我的」页弹底部面板，不走路由（用户反馈：不要跳新页面再弹）。
    var socialKind by remember { mutableStateOf<String?>(null) }
    val home = state.obj("vehicle_home")
    val analyse = state.obj("analyse")
    val integral = state.obj("integral_total")
    val user = state.obj("user_info")
    // 顶栏右侧：用户要求只保留三颗（消息通知 / 主题 / APP 设置），消息仍然有未读才出现。
    val topBar = rememberCouiCommonTopBarState()
    CouiPage(title = stringResource(R.string.coui_me), modifier = modifier,
        refreshing = profilePulling,
        onRefresh = onProfileRefresh,
        actions = { CouiCommonTopBarActions(state = state, bar = topBar) },
        overlays = {
        CouiCommonTopBarSheets(
            state = state,
            repository = repository,
            bar = topBar,
            themeMode = themeMode,
            accentKey = accentKey,
            onThemeModeChanged = onThemeModeChanged,
            onAccentChanged = onAccentChanged,
            onOpen = onOpen,
        )
        // 用户要求：APP 设置走底部面板，不再跳整页（与顶部齿轮里的面板一致）。
        // 与「爱车」页齿轮打开的是同一个组件（用户要求统一）。
        CouiAppSettingsSheet(
            show = showAppSettingsState.value,
            state = state,
            repository = repository,
            onDismiss = { showAppSettingsState.value = false },
            onOpen = onOpen,
        )
        // 统计格明细：在本页直接弹，不跳路由。
        socialKind?.let { kind ->
            CouiSocialSheet(
                repository = repository,
                kind = kind,
                onDismiss = { socialKind = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }) {
        if (state.demo) item(key = "me_demo") {
            TagView(text = stringResource(R.string.coui_demo), modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp))
        }
        // ---- 用户属性卡（按实际页面 1:1）----
        // 结构：金色「智能服务」胶囊 + 到期天数 / 头像 + SVIP 昵称 + 签名 + 「任务」按钮 /
        //       3×2 统计格（积分·签到·碳贡献 / 发帖·关注·粉丝）/ 右下角皇冠水印。
        if (account != null) item("user_card") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // 金色服务条
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier.clip(RoundedCornerShape(50))
                                .background(Color(0xFFE8C25A)).padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(COUIIcons.All, null, Modifier.size(14.dp), tint = Color(0xFF3B2E00))
                            Text(stringResource(R.string.me_service), style = COUITheme.textStyles.bodyS,
                                color = Color(0xFF3B2E00))
                        }
                        Spacer(Modifier.weight(1f))
                        // 到期天数与日期取 service_recharge 的真实字段；取不到就如实显示「—」，
                        // 不再写死「剩 622 天 · 2028-08-04」这种样例值。
                        val service = state.obj("service_recharge")
                        // service_recharge 实测字段：serviceRechargeVehicleList[].rechargeEndDate
                        // 与 lastUseDate（剩余天数，服务端已算好）。取不到就显示「状态未知」。
                        val serviceVehicle = service.optJSONArray("serviceRechargeVehicleList")?.couiObjects()
                            ?.firstOrNull { it.optString("vinNo") == state.selectedVin }
                            ?: service.optJSONArray("serviceRechargeVehicleList")?.couiObjects()?.firstOrNull()
                        val endDate = serviceVehicle?.couiText("rechargeEndDate", "rechargeEndTime", fallback = "")
                            ?.take(10).orEmpty()
                        val daysLeft = historyNumber(serviceVehicle?.opt("lastUseDate"))?.toInt() ?: daysBetween(endDate)
                        Text(
                            text = if (endDate.isBlank()) stringResource(R.string.me_service_none)
                            else stringResource(R.string.me_service_expiry, daysLeft, endDate),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    }
                    // 账号档案：user_info（setting/other，原版 M.user 的来源）是本人档案的主来源，
                    // account_uid_like 的 ps0004_01_004_VO 只当兜底（头像/昵称/签名/发帖数都在前者）。
                    val statReply = state.obj("account_uid_like")
                    // optJSONObject 在 Kotlin 里是平台类型（可能为 null），显式补一个空对象兜底，
                    // 避免「接口还没回来」时这里直接 NPE。
                    val statProfile = statReply.optJSONObject("ps0004_01_004_VO") ?: org.json.JSONObject()
                    // 档案来源优先级：user_info（本人档案）→ 点赞接口里的资料 VO → 空对象。
                    // 三者都按「本人」取，缺哪个用哪个，绝不拿别人的档案兜底。
                    val social = user.takeIf { it.length() > 0 }
                        ?: statReply.optJSONObject("ps0004_01_002_VO")
                        ?: statProfile
                    // 头像 + 昵称 + 签名 + 任务按钮
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        // 用户反馈头像不展示：真实头像字段是 avatar（OSS 图）。之前只读 account_uid_like
                        // 档案，而那个 VO 里可能没有 avatar —— 先读 user_info，再退回档案 VO。
                        val avatarUrl = social.couiText("avatar", fallback = "").ifBlank {
                            statProfile.couiText("avatar", fallback = "")
                        }
                        ProfileAvatar(url = avatarUrl)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            // 昵称 / 签名同样先 user_info 再档案 VO。
                            val nick = social.couiText("nickName", "memoName", fallback = "").trim()
                                .ifBlank { statProfile.couiText("nickName", fallback = "").trim() }
                                .ifBlank { state.account?.let { it.name.ifBlank { it.userid } } ?: stringResource(R.string.me_current_account) }
                            Text(stringResource(R.string.me_svip_name, nick), style = COUITheme.textStyles.headlineS, maxLines = 1)
                            val signature = social.couiText("signature", fallback = "").trim()
                                .ifBlank { statProfile.couiText("signature", fallback = "").trim() }
                            if (signature.isNotBlank()) Text(signature, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
                        }
                        // 任务按钮用小号次要按钮（原版 .btn.tonal.small）：
                        // 之前用默认 Button，尺寸跟整行一样高、把昵称挤成一列（用户反馈太长）。
                        SmallSecondaryButton(
                            text = stringResource(R.string.me_tasks),
                            onClick = { onOpen("tasks") },
                        )
                    }
                    // 统计格 3×2
                    // 六格全部取真实响应：积分=integral_total.integralTotal，
                    // 签到=signin_count，碳贡献=vehicle_home.green，发帖/关注/粉丝=user_info。
                    // 缺字段显示「—」，不拿样例数冒充。
                    val stats = listOf(
                        ProfileStatCell(stringResource(R.string.coui_points),
                            social.couiText("score", fallback = "").ifBlank {
                                integral.couiText("integralTotal", "availableIntegralTotal", fallback = "—")
                            }, "", "integral"),
                        ProfileStatCell(stringResource(R.string.coui_sign_days),
                            state.obj("signin_count").couiText("signCount", "count", fallback = "—"),
                            stringResource(R.string.coui_unit_day), "signin"),
                        ProfileStatCell(stringResource(R.string.coui_green),
                            home.couiText("greenContribution", "green", fallback = "—"),
                            stringResource(R.string.coui_unit_kg), "green"),
                        ProfileStatCell(stringResource(R.string.me_posts),
                            // 发帖数在 user_info.postsNum；account_uid_like 的档案 VO 里没有这个字段，
                            // 之前读 statProfile 所以「发帖」恒为「—」。
                            social.couiText("postsNum", "postCount", fallback = "—").let { value ->
                                if (value == "—") statProfile.couiText("postsNum", "postCount", fallback = "—") else value
                            }, "", "posts"),
                        ProfileStatCell(stringResource(R.string.me_follows),
                            social.couiText("followCount", "followersNum", "attentionNum", fallback = "—").let { value ->
                                if (value == "—") statProfile.couiText("followersNum", "followCount", fallback = "—") else value
                            }, "", "follows"),
                        ProfileStatCell(stringResource(R.string.me_fans),
                            social.couiText("fansCount", "fansNum", "fans", fallback = "—").let { value ->
                                if (value == "—") statProfile.couiText("fansNum", "fansCount", fallback = "—") else value
                            }, "", "fans"),
                    )
                    // 原版统计格整格可点（`.stat-tap` → socialDetail）：点开就是该格的明细。
                    // 明细组（kind）直接绑在每一格上、按输出顺序写死；绝不按显示文案反查——
                    // 文案走 stringResource，英文 locale 下是 "Points / Sign-ins …"，
                    // 用中文字面量匹配会让六格全部落到详情组（social_profile）。
                    stats.chunked(3).forEach { rowStats ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            rowStats.forEach { cell ->
                                Column(
                                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                        .clickable { socialKind = cell.kind }
                                        .padding(vertical = 2.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(cell.label, style = COUITheme.textStyles.bodyS,
                                        color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                                    Row(verticalAlignment = Alignment.Bottom) {
                                        Text(cell.value, style = COUITheme.textStyles.headlineM, maxLines = 1)
                                        if (cell.unit.isNotBlank()) Text(cell.unit, style = COUITheme.textStyles.bodyS,
                                            color = COUITheme.colorScheme.labelSecondary,
                                            modifier = Modifier.padding(start = 1.dp, bottom = 3.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // ---- 骑行分析卡 ----
        item("ride_analyse") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.coui_ride_analyse), style = COUITheme.textStyles.headlineS)
                            Text(analyse.couiText("month", fallback = "").ifBlank {
                                java.time.YearMonth.now().toString()
                            }, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                        }
                        // 卡头右侧入口：原版是 .btn.text.sm —— 小号次要按钮，不是普通文字链。
                        SmallSecondaryButton(
                            text = stringResource(R.string.coui_ride_records),
                            onClick = { onOpen("ride") },
                        )
                    }
                    // analyse 的真实字段：rideMileage / ridingTimeUnitMinute / maxSpeed / accelerationTimes。
                    // 缺字段显示「—」，绝不拿样例数冒充真实数据。
                    val rideMinutes = analyse.optDouble("ridingTimeUnitMinute", analyse.optDouble("ridingTime", 0.0))
                    val baseCells = listOf(
                            Triple(stringResource(R.string.coui_month_mileage), analyse.couiText("rideMileage", fallback = "—"), "km"),
                            Triple(stringResource(R.string.coui_ride_minutes), if (rideMinutes > 0) homeDuration(rideMinutes) else "—", ""),
                            Triple(stringResource(R.string.coui_max_speed), analyse.couiText("maxSpeed", fallback = "—"), "km/h"),
                            Triple(stringResource(R.string.coui_accel), analyse.couiText("accelerationTimes", fallback = "—"), stringResource(R.string.coui_unit_times)),
                        )
                    // 用户要求：最后两个参数（急减速 / 超速）有值时展示 3×2，没有就保持 2×2。
                    // 「有值」按真实读数判：缺字段、空串、0 次都算没有（0 次不是值得占一格的统计）。
                    @Composable fun extraCell(key: String, title: Int): Triple<String, String, String>? {
                        val raw = analyse.opt(key)
                        val number = historyNumber(raw) ?: return null
                        if (number <= 0) return null
                        return Triple(stringResource(title), couiHistoryNumber(number, 0), stringResource(R.string.coui_unit_times))
                    }
                    val extraCells = listOfNotNull(
                        extraCell("brakesTimes", R.string.coui_brakes),
                        extraCell("extremeSpeedNumber", R.string.coui_overspeed),
                    )
                    val cells = baseCells + extraCells
                    val columns = if (extraCells.isNotEmpty()) 3 else 2
                    cells.chunked(columns).forEach { rowCells ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            rowCells.forEach { (label, value, unit) ->
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(label, style = COUITheme.textStyles.bodyS,
                                        color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                                    Row(verticalAlignment = Alignment.Bottom) {
                                        Text(value, style = COUITheme.textStyles.headlineM, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                        if (unit.isNotBlank()) Text(unit, style = COUITheme.textStyles.bodyS,
                                            color = COUITheme.colorScheme.labelSecondary,
                                            modifier = Modifier.padding(start = 1.dp, bottom = 3.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // ---- 电池信息卡 ----
        item("battery_card") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.me_battery_info), style = COUITheme.textStyles.headlineS)
                        }
                        SmallSecondaryButton(
                            text = stringResource(R.string.me_view_detail),
                            onClick = { onOpen("battery_history") },
                        )
                    }
                    // 与旧版 healthPair 一致：只展示本机历史反解容量与手填整包规格的成对结果。
                    CouiBatteryHealthPair(repository, state)
                }
            }
        }
        // ---- 后台任务卡（原版 bgCard）----
        // 卡头 副标题「后台保护 · 每日任务 · 消息通知」+ 三个入口行，每行右端状态 chip。
        // ---- 车辆属性卡（原版 carCard：车型 / VIN / 云盒版本 / 激活日期）----
        // 原版「我的」页没有快捷入口网格、也没有演示/深色/版本开关卡：那些入口本来就在
        // 「APP 设置」面板里（顶栏齿轮）。这里按原版顺序只留信息卡。
        state.vehicle?.let { vehicle ->
            val firmware = home.optJSONArray("iotProperties")?.couiObjects().orEmpty()
            fun fw(key: String) = firmware.firstOrNull { it.optString("identify") == key }?.optString("value").orEmpty()
            item("vehicle_props") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                            Text(stringResource(R.string.me_vehicle_props), style = COUITheme.textStyles.headlineS)
                            Text(
                                text = vehicle.name.ifBlank { vehicle.vin },
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // 用户要求：车辆属性卡只保留下面 4 项（电量/控制器/仪表/OTA 版本那组已移除）。
                        // 车型 / VIN / 云盒版本 / 激活日期：字段来源与车辆属性页一致
                        //（typeName/type 来自 vehicle_home，云盒读 iotProperties 的 TBOX_Firmware）。
                        CardListGroup {
                            item {
                                CouiPropertyValueRow(
                                    title = stringResource(R.string.coui_model),
                                    value = home.couiText("vehicleType", "type", "typeName", fallback = "—"),
                                    startAction = { Icon(COUIIcons.Tune, null, Modifier.size(24.dp)) },
                                    onClick = { onOpen("vehicle_props") },
                                )
                            }
                            item {
                                CouiPropertyValueRow(
                                    title = stringResource(R.string.coui_vin), value = vehicle.vin, showBelow = true,
                                    startAction = { Icon(COUIIcons.Contacts, null, Modifier.size(24.dp)) },
                                    onClick = { onOpen("vehicle_props") },
                                )
                            }
                            item {
                                CouiPropertyValueRow(
                                    title = stringResource(R.string.coui_cloud_box), value = fw("TBOX_Firmware"),
                                    startAction = { Icon(COUIIcons.Layers, null, Modifier.size(24.dp)) },
                                    onClick = { onOpen("vehicle_props") },
                                )
                            }
                            item {
                                CouiPropertyValueRow(
                                    title = stringResource(R.string.coui_activate_date),
                                    value = home.couiText("activationDate", fallback = "—"),
                                    startAction = { Icon(COUIIcons.Timer, null, Modifier.size(24.dp)) },
                                    onClick = { onOpen("vehicle_props") },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 用户要求：移除「车辆工具与记录」卡（电池/胎压/充电/骑行入口太旧，全部去掉）。
        item("background_card") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(stringResource(R.string.me_bg_title), style = COUITheme.textStyles.headlineS)
                        Text(stringResource(R.string.me_bg_sub), style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                    }
                    // 细节统一放入 COUI 行摘要，避免右端再重复「开启/未开启」。
                    CardListGroup {
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.me_bg_guard),
                                summary = profileGuardSummary(backgroundSummary.guard),
                                startAction = { Icon(COUIIcons.Lock, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.primary) },
                                onClick = { onOpen("background") },
                            )
                        }
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.me_bg_tasks),
                                summary = profileTasksSummary(backgroundSummary.tasks),
                                startAction = { Icon(COUIIcons.Timer, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.primary) },
                                onClick = { onOpen("automation") },
                            )
                        }
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.me_bg_notify),
                                summary = profileNotificationsSummary(backgroundSummary.notifications, backgroundSummary.notificationsAllowed),
                                startAction = { Icon(COUIIcons.Email, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.primary) },
                                onClick = { onOpen("notifications") },
                            )
                        }
                    }
                }
            }
        }
        // ---- 登录与账号卡（原版 devCard）----
        item("login_card") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 用户要求：大卡片标题不带图标（图标只留在子选项行）。
                    // 不能加 weight：外层是纵向 Column，LazyColumn 无界高度下会被压成 0 高。
                    Column(Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.me_login_title), style = COUITheme.textStyles.headlineS)
                        Text(
                            text = stringResource(
                                R.string.me_login_sub,
                                state.accounts.size,
                                // 显示名用用户名/昵称，不显示「测试账号」这类内部备注或账号 ID。
                                state.account?.let { homeAccountLabel(it, state) }
                                    ?: stringResource(R.string.home_settings_none),
                            ),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    // token / 账号 ID 两行（原版 U.kv）
                    // 「登录与账号」整页已移除：这两行改为打开 APP 设置面板（账号列表/选中/详情都在那里）。
                    BgEntryRow(
                        icon = COUIIcons.Lock,
                        title = "token",
                        summary = state.account?.let { maskToken(it.token) } ?: stringResource(R.string.me_token_missing),
                        chip = null,
                        onClick = { showAppSettingsState.value = true },
                    )
                    // 用户要求不显示账号 ID：这一行改成账号名（用户名）。
                    BgEntryRow(
                        icon = COUIIcons.Contacts,
                        title = stringResource(R.string.home_settings_account_name),
                        summary = state.account?.let { homeAccountLabel(it, state, state.accounts.indexOfFirst { a -> a.id == it.id }) }
                            ?: stringResource(R.string.home_settings_pending),
                        chip = null,
                        onClick = { showAppSettingsState.value = true },
                    )
                    Button(
                        // 用户要求：APP 设置改成底部面板，不再跳整页。
                        onClick = { showAppSettingsState.value = true },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp,
                        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(
                            color = COUITheme.colorScheme.secondaryButton,
                            contentColor = COUITheme.colorScheme.labelPrimary,
                        ),
                    ) { Text(stringResource(R.string.me_open_settings), style = COUITheme.textStyles.bodyM) }
                    Button(
                        onClick = { onOpen("cache") },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp,
                        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(
                            color = COUITheme.colorScheme.secondaryButton,
                            contentColor = COUITheme.colorScheme.labelPrimary,
                        ),
                    ) { Text(stringResource(R.string.me_cache_manager), style = COUITheme.textStyles.bodyM) }
                    // 原版 devCard 的第三颗按钮是「应用日志」（rawlist）。
                    Button(
                        onClick = { onOpen("logs") },
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp,
                        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(
                            color = COUITheme.colorScheme.secondaryButton,
                            contentColor = COUITheme.colorScheme.labelPrimary,
                        ),
                    ) { Text(stringResource(R.string.me_app_logs), style = COUITheme.textStyles.bodyM) }
                }
            }
        }
        item("app_update") { CouiUpdateCard() }
    }
}

/** 「我的」页底部的 APP 设置面板：账号勾选 + 添加 + 车辆显示/线路/地图 + 欢迎与恢复，全部底部面板。 */

/**
 * 「我的」页头像：真实头像 URL 画圆形；加载失败 / 无 URL 时退回联系人图标占位。
 *
 * 复用首页那套 [HomeVehicleImageCache]（HTTPS 校验、3MiB 上限、按需降采样、WebP 兜底、
 * 失败节流），不在这里再写一份网络代码——两份实现一定会漂（头像链路之前就没有 WebP 兜底）。
 * 无 URL 时直接画占位图标，不去发请求。
 */
@Composable
private fun ProfileAvatar(url: String, modifier: Modifier = Modifier) {
    // 用 peek 拿缓存命中，避免每次进页面头像先闪一下占位图标。
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    LaunchedEffect(url) {
        if (url.isBlank() || bitmap != null) return@LaunchedEffect
        bitmap = HomeVehicleImageCache.load(url)
    }
    Box(
        modifier = modifier.size(64.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(COUITheme.colorScheme.container8),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            androidx.compose.foundation.Image(
                bitmap = image.asImageBitmap(), contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(64.dp).clip(androidx.compose.foundation.shape.CircleShape),
            )
        } else {
            Icon(COUIIcons.Contacts, null, Modifier.size(32.dp), tint = COUITheme.colorScheme.labelSecondary)
        }
    }
}

/** 「我的」页的三格指标行：原网页 .grid3 的等价物。
 *
 * 为什么不用 CardButtonPreferenceGroup：那个组件的标题写死单行 + 省略号，
 * 「积分 / 1234」这种两行内容会被截成「积分…」，正是复刻时实测到的问题。
 * 这里按 COUI 卡片内的排版自己做：等宽三列、标题用小号次要色、数值单独一行。
 */
@Composable
private fun ProfileStatRow(
    first: Pair<String, String>,
    second: Pair<String, String>,
    third: Pair<String, String>,
    modifier: Modifier = Modifier,
) {
    androidx.compose.foundation.layout.Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        listOf(first, second, third).forEach { (title, value) ->
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            ) {
                Text(value, style = COUITheme.textStyles.headlineS, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(title, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
            }
        }
    }
}


/** 提供主题色预设；根层由 COUI 生成对应的强调色槽位。 */
internal fun accentColor(key: String): Color = when (key) {
    "cyan" -> Color(0xFF06B6D4)
    "teal" -> Color(0xFF14B8A6)
    "green" -> Color(0xFF22C55E)
    "lime" -> Color(0xFF84CC16)
    "yellow" -> Color(0xFFEAB308)
    "orange" -> Color(0xFFF97316)
    "red" -> Color(0xFFEF4444)
    "pink" -> Color(0xFFEC4899)
    "purple" -> Color(0xFF8B5CF6)
    else -> Color(0xFF3B82F6)
}


/**
 * 卡头右侧的小号次要按钮（原版 `.btn.text.sm`）。
 *
 * COUI 的 Button 没有 text/sm 预设，这里用小 minWidth/minHeight + secondary 配色收敛到
 * 「次要、小尺寸」的视觉，避免卡头出现一颗和正文同级的实心主色大按钮。
 */
@Composable
internal fun SmallSecondaryButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        minWidth = 0.dp,
        minHeight = 32.dp,
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(text, style = COUITheme.textStyles.bodyS) }
}


/** 入口行：左图标 + 标题/说明 + 右端状态 chip（原版 bgEntryRow / U.kv 的等价物）。 */
@Composable
private fun BgEntryRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    summary: String?,
    chip: String?,
    onClick: () -> Unit,
    chipTone: BgChipTone = BgChipTone.Off,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = COUITheme.textStyles.bodyM, maxLines = 1)
            if (!summary.isNullOrBlank()) {
                Text(summary, style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
            }
        }
        if (!chip.isNullOrBlank()) {
            // 用户要求：状态指示器用彩色表达具体状态——正常走主题色、需处理走红色、关闭走灰。
            // 之前一律灰底灰字，三个 chip 长得完全一样，等于没显示状态。
            val warn = Color(0xFFE05B5B)
            val container = when (chipTone) {
                BgChipTone.Ok -> COUITheme.colorScheme.primary.copy(alpha = 0.16f)
                BgChipTone.Warn -> warn.copy(alpha = 0.16f)
                BgChipTone.Off -> COUITheme.colorScheme.divider.copy(alpha = 0.45f)
            }
            val content = when (chipTone) {
                BgChipTone.Ok -> COUITheme.colorScheme.primary
                BgChipTone.Warn -> warn
                BgChipTone.Off -> COUITheme.colorScheme.labelSecondary
            }
            Text(
                text = chip,
                style = COUITheme.textStyles.bodyXS,
                color = content,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .background(container)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

/** 后台任务三个状态 chip 的语义色。 */
private enum class BgChipTone { Ok, Warn, Off }

/** 全部字段初始为未知；演示模式和读取失败均不借用默认真值冒充实际权限。 */
private data class ProfileBackgroundSnapshot(
    val tasks: CouiProfileSummary.TaskSummary = CouiProfileSummary.tasks(null),
    val notifications: CouiProfileSummary.NotificationSummary? = null,
    val notificationsAllowed: Boolean? = null,
    val guard: CouiProfileSummary.GuardSummary = CouiProfileSummary.guard(CouiProfileSummary.GuardFacts()),
)

private fun readProfileBackgroundSnapshot(context: android.content.Context, state: CouiState): ProfileBackgroundSnapshot {
    if (state.demo) return ProfileBackgroundSnapshot()
    val session = runCatching { NativeStore.snapshot(context) }.getOrNull() ?: return ProfileBackgroundSnapshot()
    if (state.account != null && (session.accountId != state.currentAccountId || session.token != state.account?.token)) {
        return ProfileBackgroundSnapshot()
    }
    val tasks = runCatching {
        synchronized(NativeStore.LOCK) {
            val enabled = NativeStore.autoEnabled(context)
            if (!enabled) CouiProfileSummary.tasks(false) else {
                // 现有调度器只保存一份全局时间，两类范围各自展开；不读取虚构的多时间配置键。
                val presets = listOf(NativeStore.autoTime(context))
                val pool = NativeStore.autoTaskPool(context)
                val scopes = pool.map { NativeStore.autoTaskSettings(context, it.id) }.toMutableList()
                // 与 AutoTaskJobService.controls 一致：未被账号池覆盖的当前登录态仍参与。
                if (session.signinReady() && pool.none { it.id == session.accountId }) {
                    scopes += NativeStore.autoTaskSettings(context, session) ?: error("account_changed")
                }
                CouiProfileSummary.tasks(enabled,
                    signTimes = if (scopes.any { it.sign }) presets else emptyList(),
                    taskTimes = if (scopes.any { it.tasks }) presets else emptyList(),
                    presetTimes = presets)
            }
        }
    }.getOrElse { CouiProfileSummary.tasks(null) }
    val notifications = runCatching {
        CouiProfileSummary.notifications(NativeStore.notifyGroupIds().map { group ->
            runCatching { NativeStore.notifyOn(context, group) }.getOrNull()
        })
    }.getOrNull()
    val overlay = runCatching { BackgroundProtection.snapshot(context) }.getOrNull()
    val root = runCatching { org.json.JSONObject(RootSupervisor.status(context)) }.getOrNull()
    // checking 期间不沿用上次授权；running/enabled 或「设备有 su」都不能替代 rootGranted。
    val rootGranted = if (root?.optString("state") == "checking") null else root?.opt("rootGranted") as? Boolean
    val notificationsAllowed = runCatching { Notify.allowed(context) }.getOrNull()
    val facts = CouiProfileSummary.GuardFacts(
        background = runCatching { NativeStore.backgroundEnabled(context) }.getOrNull(),
        running = runCatching { MonitorService.isRunning() }.getOrNull(),
        scheduled = runCatching { MonitorScheduler.isScheduled(context) }.getOrNull(),
        rootGranted = rootGranted,
        notifications = notificationsAllowed,
        batteryIgnoring = runCatching {
            context.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrNull(),
        exactAlarm = runCatching { AlarmScheduler.exactAllowed(context) }.getOrNull(),
        overlayProtected = overlay?.let { it.enabled && it.granted && it.attached && it.state == "attached" },
    )
    // IO 期间凭据或车辆属主变化：整份快照丢弃，不在新账号下显示旧状态。
    val current = runCatching { NativeStore.sameAccount(context, session) && NativeStore.sameVehicle(context, session) }.getOrDefault(false)
    if (!current) return ProfileBackgroundSnapshot()
    return ProfileBackgroundSnapshot(tasks, notifications, notificationsAllowed, CouiProfileSummary.guard(facts))
}

@Composable
private fun profileGuardSummary(summary: CouiProfileSummary.GuardSummary): String {
    val status = stringResource(when (summary.status) {
        CouiProfileSummary.GuardStatus.UNKNOWN -> R.string.cps_guard_unknown
        CouiProfileSummary.GuardStatus.OFF -> R.string.cps_guard_off
        CouiProfileSummary.GuardStatus.STOPPED -> R.string.cps_guard_stopped
        CouiProfileSummary.GuardStatus.ROOT_ENHANCED -> R.string.cps_guard_root
        CouiProfileSummary.GuardStatus.OPTIMIZE -> R.string.cps_guard_optimize
        CouiProfileSummary.GuardStatus.ON -> R.string.cps_guard_on
    })
    val runtime = stringResource(when (summary.runtime) {
        CouiProfileSummary.Runtime.UNKNOWN -> R.string.cps_runtime_unknown
        CouiProfileSummary.Runtime.PAUSED -> R.string.cps_runtime_paused
        CouiProfileSummary.Runtime.RUNNING -> R.string.cps_runtime_running
        CouiProfileSummary.Runtime.SCHEDULED -> R.string.cps_runtime_scheduled
        CouiProfileSummary.Runtime.STOPPED -> R.string.cps_runtime_stopped
    })
    val protections = if (summary.unknown > 0) {
        stringResource(R.string.cps_protections_unknown, summary.optimized, summary.total, summary.unknown)
    } else stringResource(R.string.cps_protections, summary.optimized, summary.total)
    return status + "\n" + runtime + stringResource(R.string.cps_detail_separator) + protections
}

@Composable
private fun profileTasksSummary(summary: CouiProfileSummary.TaskSummary): String = when (summary.status) {
    CouiProfileSummary.TaskStatus.UNKNOWN -> stringResource(R.string.cps_tasks_unknown)
    CouiProfileSummary.TaskStatus.OFF -> stringResource(R.string.cps_tasks_off)
    CouiProfileSummary.TaskStatus.NO_SCOPE -> {
        val preset = summary.presetTimes.joinToString(stringResource(R.string.cps_time_separator))
        if (preset.isEmpty()) stringResource(R.string.cps_tasks_no_scope)
        else stringResource(R.string.cps_tasks_preset_no_scope, preset)
    }
    CouiProfileSummary.TaskStatus.SCHEDULED -> {
        val separator = stringResource(R.string.cps_time_separator)
        val lines = mutableListOf<String>()
        if (summary.signTimes.isNotEmpty()) lines += stringResource(R.string.cps_tasks_sign, summary.signTimes.joinToString(separator))
        if (summary.taskTimes.isNotEmpty()) lines += stringResource(R.string.cps_tasks_daily, summary.taskTimes.joinToString(separator))
        lines.joinToString("\n")
    }
}

@Composable
private fun profileNotificationsSummary(summary: CouiProfileSummary.NotificationSummary?, allowed: Boolean?): String {
    if (summary == null || summary.total == 0) return stringResource(R.string.cps_notifications_unknown)
    val count = if (summary.unknown > 0) {
        stringResource(R.string.cps_notifications_partial, summary.enabled, summary.total, summary.unknown)
    } else stringResource(R.string.cps_notifications_count, summary.enabled, summary.total)
    return if (allowed == false) count + "\n" + stringResource(R.string.cps_notifications_blocked) else count
}

/** 从服务到期日期算剩余天数；无法解析返回 0（界面只在有日期时调用）。 */
private fun daysBetween(endDate: String): Int {
    val patterns = listOf("yyyy-MM-dd", "yyyy.MM.dd", "yyyy-MM-dd HH:mm:ss", "yyyy/MM/dd")
    for (pattern in patterns) {
        val parsed = runCatching {
            java.time.LocalDate.parse(endDate.take(pattern.replace("'", "").length + 2).trim(),
                java.time.format.DateTimeFormatter.ofPattern(if (pattern.length > 10) pattern.substring(0, 10) else pattern))
        }.getOrNull() ?: continue
        return java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(), parsed).toInt().coerceAtLeast(0)
    }
    return 0
}
/**
 * 统计格一格的完整数据：显示文案（label/value/unit）与它的明细组 kind。
 *
 * 为什么把 kind 和文案绑在一起：明细组原先靠 `statTarget(label)` 用中文文案反查，
 * 而 label 走 stringResource,英文 locale 下是 "Points"/"Sign-ins"…，反查全部落到
 * 兜底的详情组。现在 kind 是显式字段，和 locale 无关。
 */
private data class ProfileStatCell(val label: String, val value: String, val unit: String, val kind: String)
