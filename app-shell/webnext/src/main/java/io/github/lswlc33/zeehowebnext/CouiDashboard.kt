package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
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
import io.github.lswlc33.zeehowebnext.HomeSurfaceCard as Card
import io.github.lswlc33.zeehowebnext.HomeSurfaceButton as Button
import io.github.suqi8.coui.kmp.utils.COUIPopupUtils.Companion.COUIPopupHost
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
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
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import io.github.suqi8.coui.kmp.icon.extended.Location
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
import androidx.compose.runtime.snapshotFlow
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
    LaunchedEffect(repository, tab, state.accountEpoch, state.vehicleEpoch, foregroundOpen) {
        if (tab == 2) {
            repository.refreshProfileSummary(state.accountEpoch, state.vehicleEpoch)
        }
    }
    var routeHistory by rememberSaveable { mutableStateOf(listOf("")) }
    val route = routeHistory.last()
    fun openRoute(id: String) { routeHistory = CouiRoutePolicy.open(routeHistory, id) }
    fun popRoute() { routeHistory = CouiRoutePolicy.back(routeHistory) }
    LaunchedEffect(backgroundRequest) { if (backgroundRequest > 0) openRoute("background") }
    val context = LocalContext.current
    // 电压/温度历史由本 App 逐包采样：只在 battery_info 收到新报文时落点，不跨账号/车辆。
    LaunchedEffect(state.selectedVin, state.demo, state.accountEpoch, state.vehicleEpoch,
        state.responses["battery_info"]?.receivedAt) {
        val frame = state
        withContext(Dispatchers.IO) { CouiBatteryTelemetryStore.record(context, frame) { repository.state.value } }
    }
    val externalController = rememberCouiExternalDeviceController(state, repository)
    val externalDevices by externalController.state.collectAsState()
    val updates = remember(context) { updateActivity(context)?.let(::CouiUpdateDialogsState) }
    val updateTip = rememberCouiStartupUpdateTip(foregroundOpen, updates)
    val preferences = remember { context.getSharedPreferences("coui_ui", 0) }
    var dark by remember { mutableStateOf(preferences.getBoolean("dark", false)) }
    // 普通明暗模式通过 COUI 的 themeColor 设强调色，保留官方的页面与卡片底色。
    var themeMode by remember { mutableStateOf(preferences.getString("theme_mode", "system").orEmpty()) }
    var accentKey by remember { mutableStateOf(preferences.getString("accent", DEFAULT_COUI_ACCENT).orEmpty()) }
    var monetEnabled by remember { mutableStateOf(preferences.getBoolean("monet_enabled", false)) }
    // 设置可能由迁移事务写入；监听持久层让迁移后的主题立即生效。
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            when (key) {
                "theme_mode" -> themeMode = prefs.getString("theme_mode", "system").orEmpty()
                "accent" -> accentKey = prefs.getString("accent", DEFAULT_COUI_ACCENT).orEmpty()
                "monet_enabled" -> monetEnabled = prefs.getBoolean("monet_enabled", false)
                "dark" -> dark = prefs.getBoolean("dark", false)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val controller = rememberCouiThemeController(themeMode, accentKey, monetEnabled)
    val homeViewerSession = rememberCouiVehicleViewerSession(
        listOf(state.modelIdentity(), state.previewMode, rememberVehicleStyleRevision()),
    )
    val snackbar = remember { SnackbarHostState() }
    // 账号级收件箱由 Dashboard 持有一次，首页、我的页和壁纸市场共用同一份快照。
    val messageInbox = rememberCouiMessageInbox(repository, state)
    val scope = rememberCoroutineScope()
    BackHandler(route.isNotEmpty()) { popRoute() }
    CouiForegroundRefresh(repository, state)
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
            LocalCouiAppFeedback provides snackbar,
            io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled provides true,
            io.github.suqi8.coui.kmp.squircle.LocalSquircleEnabled provides true,
            LocalHomeVehicleViewerSession provides homeViewerSession,
            LocalCouiMessageInbox provides messageInbox,
        ) {
        val isDark = COUITheme.colorScheme.isDark
        val wallpaperRevision = rememberUiPrefsRevision()
        val wallpaperSurfaces = remember(context, wallpaperRevision) { CouiHomeWallpaperStore.load(context) }
        val wallpaperBitmap = rememberHomeWallpaperBitmap(wallpaperSurfaces.enabled)
        val wallpaperActive = wallpaperSurfaces.enabled && wallpaperBitmap != null
        // Top bars and overlays need the wallpaper independently of card blur settings.
        val wallpaperBackdrop = if (wallpaperActive) rememberPageBackdrop() else null
        DisposableEffect(isDark) { onDarkChanged(isDark); onDispose {} }
        // 沉浸式底栏：底栏不再作为 Scaffold 的 bottomBar（那会给内容留一条实心占位），
        // 改成叠在内容之上的悬浮胶囊，页面列表滚到它下面透出内容（与原网页 .tabbar 一致）。
        Scaffold(popupHost = {
            Box(Modifier.fillMaxSize()) {
                Box { COUIPopupHost() }
                val navigationClearance = if (route.isEmpty()) {
                    FloatingNavigationBarDefaults.Height + FloatingNavigationBarDefaults.VerticalOutSidePadding
                } else 0.dp
                SnackbarHost(
                    state = snackbar,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(bottom = navigationClearance),
                    canSwipeToDismiss = false,
                )
            }
        }) {
            CouiSystemDialogs(updates, foregroundOpen)
            val modifier = Modifier.fillMaxSize()
            // 每次从子页打开另一页都压栈；返回只弹一层，保留原来的入口页和标签页。
            val navStack = routeHistory.map { CouiRoute(it) }
            val routeContent: @Composable (String) -> Unit = { id ->
            val rideDay = CouiRoutePolicy.rideDayArgs(id)
            val rideTrip = CouiRoutePolicy.rideTripArgs(id)
            val soundApplyAudioId = CouiRoutePolicy.soundApplyArgs(id)
            androidx.compose.runtime.CompositionLocalProvider(LocalCouiBottomBarClearance provides if (id.isEmpty()) 86.dp else 0.dp) {
            when {
                // 「登录与账号」整页已移除：这里只剩「添加账号」（token / 手机号 两个页签）。
                id == "accounts" -> CouiAddAccountPage(repository, onBack = { popRoute() }, modifier = modifier,
                    onCapture = { openRoute("capture") })
                // 原版点「停车位置」打开的是全屏大地图（#/map），不是列表页；这里保持同一落点。
                id == "big_map" -> CouiBigMapPage(state, repository, onBack = { popRoute() }, modifier = modifier)
                id == "location" -> CouiLocationPage(state, onBack = { popRoute() }, modifier = modifier)
                id == "mall" -> CouiMallPage(repository, { popRoute() }, modifier)
                id == "audio_market" -> CouiAudioMarketPage(repository, { popRoute() }, modifier)
                id == "audio" -> CouiMediaFeaturePage(id, repository, { popRoute() }, modifier,
                    onOpenMarket = { openRoute("audio_market") }, onOpenInstrument = { openRoute("ota_push") },
                    onOpenSoundApply = { audioId, slotCode -> openRoute(CouiRoutePolicy.soundApply(audioId, slotCode)) },
                    onOpenSoundApplyLocal = { openRoute("sound_apply") })
                // 默认入口只检查固件更新；本地推包工具从右上角设置进入。
                id == "ota" -> CouiFirmwareCheckPage(repository, onBack = { popRoute() }, modifier = modifier,
                    onOpen = { openRoute(it) })
                id == "ota_push" -> CouiMeterOtaPage(repository, onBack = { popRoute() }, modifier = modifier,
                    onOpen = { openRoute(it) })
                id == "ota_settings" -> CouiMeterOtaSettingsPage(onBack = { popRoute() }, modifier = modifier)
                id in setOf("cast", "carlife") -> CouiMediaFeaturePage(id, repository, { popRoute() }, modifier)
                id == "notification_history" -> CouiNotificationHistoryPage(state.demo, { popRoute() }, modifier)
                id in setOf("background", "notifications", "widgets") -> CouiSystemPage(id, repository, { popRoute() }, modifier)
                id == "vehicle_share" -> CouiVehicleSharePage(repository, { popRoute() }, modifier)
                id == "vehicle_nfc" -> CouiNfcPage(repository, { popRoute() }, modifier)
                id == "wallpapers" -> CouiWallpaperPage(repository, { popRoute() }, modifier,
                    onOpenExperimental = { openRoute("wallpaper_experimental") })
                id == "wallpaper_experimental" -> CouiWallpaperExperimentalPage(repository, { popRoute() }, modifier)
                id == HOME_WALLPAPER_ROUTE -> CouiHomeWallpaperPage({ popRoute() }, modifier)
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
                    val catalogScrollState = rememberScrollState()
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
                                    Modifier.couiPageScroll(page).topAppBarSearchContent(searchState), page.contentPadding,
                                    scrollState = catalogScrollState)
                            }
                            if (searchState.isResultsVisible) {
                                CouiSettingsResults(state, query, { openRoute(it) },
                                    Modifier.couiPageScroll(page).topAppBarSearchResults(searchState), page.contentPadding)
                            }
                        }
                    }
                }
                id == "settings" -> CouiVehicleSettingsPage(repository, { popRoute() }, modifier, onOpen = { openRoute(it) },
                    themeMode = themeMode, accentKey = accentKey, monetEnabled = monetEnabled,
                    onThemeModeChanged = { themeMode = it; preferences.edit().putString("theme_mode", it).apply() },
                    onMonetChanged = { monetEnabled = it; preferences.edit().putBoolean("monet_enabled", it).apply() },
                    onAccentChanged = { accentKey = it; preferences.edit().putString("accent", it).apply() })
                id == "controller" -> CouiControllerPage(repository, { popRoute() }, modifier)
                id == "external_devices" -> CouiExternalDevicesPage(externalController, { popRoute() }, modifier)
                id == "inductive" -> CouiInductiveUnlockPage(repository, { popRoute() },
                    onOpenGauge = { openRoute("gauge") }, modifier = modifier)
                id in setOf("battery", "battery_history") -> CouiBatteryPage(repository, { popRoute() }, modifier)
                id == "battery_telemetry_history" -> CouiBatteryTelemetryPage(repository, { popRoute() }, modifier)
                id == "ride" || rideDay != null -> CouiHistoryPage("ride", repository, { popRoute() }, modifier,
                    rideDate = rideDay,
                    onOpenRideDay = { openRoute(CouiRoutePolicy.rideDay(it)) },
                    onOpenRideTrip = { date, key -> openRoute(CouiRoutePolicy.rideTrip(date, key)) })
                rideTrip != null -> CouiRideDetailPage(rideTrip.first, rideTrip.second, repository, { popRoute() }, modifier)
                id in setOf("charge", "tire") -> CouiHistoryPage(id, repository, { popRoute() }, modifier)
                // COUI 的恢复入口直接承接旧版账号、设置与历史迁移。
                id == "recovery" -> CouiMigrationPage(repository, { popRoute() }, modifier)
                soundApplyAudioId != null -> CouiSoundSendPage(repository, { popRoute() }, modifier,
                    initialAudioId = soundApplyAudioId, initialSlotCode = CouiRoutePolicy.soundApplySlot(id))
                id == "sound_apply" -> CouiSoundSendPage(repository, { popRoute() }, modifier, initialMode = "local")
                id.isNotEmpty() -> CouiFeaturePage(id, repository, { popRoute() }, modifier, externalDevices,
                    onOpenExternalDevices = { openRoute("external_devices") })
                // 三页放进横向 Pager：左右滑动即可切换（原版 U.bindHorizontalPages 的行为），
                // 点底栏时通过 animateScrollToPage 同步过去，两种操作共用同一个 pagerState。
                else -> {
                    val pagerState = rememberPagerState(initialPage = tab) { 3 }
                    var heroPagerTouchLocked by remember { mutableStateOf(false) }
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
                    // 同时观察动画释放与滚动结束，避免中断动画后 settledPage 未变而漏掉同步。
                    LaunchedEffect(pagerState) {
                        snapshotFlow { Triple(pagerState.settledPage, pagerState.isScrollInProgress, programmaticTarget) }
                            .collect { (settled, scrolling, target) ->
                                if (target == null && !scrolling && settled != tab) tab = settled
                            }
                    }
                    CouiRootWallpaperHost(wallpaperSurfaces, wallpaperBitmap, wallpaperBackdrop) {
                    HorizontalPager(
                        state = pagerState,
                        userScrollEnabled = !heroPagerTouchLocked,
                        modifier = Modifier.fillMaxSize().horizontalPagerTouchLockBoundary { heroPagerTouchLocked },
                        key = { it },
                    ) { page ->
                        when (page) {
                            0 -> CouiHomePage(state, repository, { openRoute(it) }, Modifier.fillMaxSize(),
                                active = route.isEmpty() && pagerState.settledPage == 0 && !pagerState.isScrollInProgress,
                                topTip = updateTip,
                                externalDevices = externalDevices,
                                onHeroPagerTouchLockChanged = { heroPagerTouchLocked = it },
                                onDarkChanged = { dark = it; preferences.edit().putBoolean("dark", it).apply() },
                                themeMode = themeMode,
                                accentKey = accentKey,
                                monetEnabled = monetEnabled,
                                onMonetChanged = { monetEnabled = it; preferences.edit().putBoolean("monet_enabled", it).apply() },
                                onThemeModeChanged = {
                                    themeMode = it
                                    preferences.edit().putString("theme_mode", it).apply()
                                },
                                onAccentChanged = {
                                    accentKey = it
                                    preferences.edit().putString("accent", it).apply()
                                })
                            1 -> CouiVehicleSettingsPage(repository, onBack = null, modifier = Modifier.fillMaxSize(), onOpen = { openRoute(it) },
                                themeMode = themeMode, accentKey = accentKey, monetEnabled = monetEnabled,
                                onThemeModeChanged = { themeMode = it; preferences.edit().putString("theme_mode", it).apply() },
                                onMonetChanged = { monetEnabled = it; preferences.edit().putBoolean("monet_enabled", it).apply() },
                                onAccentChanged = { accentKey = it; preferences.edit().putString("accent", it).apply() })
                            else -> CouiProfileContent(state, repository, { openRoute(it) }, dark, {
                                dark = it
                                preferences.edit().putBoolean("dark", it).apply()
                            },
                                modifier = Modifier.fillMaxSize(),
                                onSelectAccount = { id -> scope.launch { runCatching {
                                    repository.selectAccount(id,
                                        followVehicle = preferences.getString("acc_mode", "separate") != "aggregate")
                                } } },
                                themeMode = themeMode, accentKey = accentKey, monetEnabled = monetEnabled,
                                onThemeModeChanged = { themeMode = it; preferences.edit().putString("theme_mode", it).apply() },
                                onMonetChanged = { monetEnabled = it; preferences.edit().putBoolean("monet_enabled", it).apply() },
                                onAccentChanged = { accentKey = it; preferences.edit().putString("accent", it).apply() })
                        }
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
                    val items: @Composable () -> Unit = {
                        // 底部导航图标 2026-11-28 起按车主指定换 Material Symbols（爱车=车踏板、车辆设置=齿轮）。
                        FloatingNavigationBarItem(tab == 0, { tab = 0 }, CouiMaterialSymbols.BikeScooter, stringResource(R.string.coui_home), colors = itemColors)
                        FloatingNavigationBarItem(tab == 1, { tab = 1 }, CouiMaterialSymbols.Settings, stringResource(R.string.coui_settings), colors = itemColors)
                        FloatingNavigationBarItem(tab == 2, { tab = 2 }, COUIIcons.Contacts, stringResource(R.string.coui_me), colors = itemColors)
                    }
                    val navModifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                    if (wallpaperActive && (wallpaperSurfaces.alpha < 1f || wallpaperSurfaces.blur)) {
                        CompositionLocalProvider(
                            LocalRootWallpaper provides wallpaperActive,
                            LocalHomeWallpaperSurface provides wallpaperSurfaces,
                            LocalHomeWallpaperBackdrop provides wallpaperBackdrop,
                        ) {
                            FloatingNavigationBar(
                                modifier = navModifier,
                                backgroundModifier = Modifier.homeSurfaceBackground(androidx.compose.foundation.shape.CircleShape),
                                materialEffect = false,
                                color = androidx.compose.ui.graphics.Color.Transparent,
                            ) { items() }
                        }
                    } else {
                        FloatingNavigationBar(navModifier) { items() }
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
internal fun CouiProfileContent(state: CouiState, repository: CouiRepository, onOpen: (String) -> Unit, dark: Boolean, onDarkChange: (Boolean) -> Unit, modifier: Modifier = Modifier, onSelectAccount: (String) -> Unit = {},
    themeMode: String = "system",
    accentKey: String = DEFAULT_COUI_ACCENT,
    monetEnabled: Boolean = false,
    onThemeModeChanged: (String) -> Unit = {},
    onAccentChanged: (String) -> Unit = {},
    onMonetChanged: (Boolean) -> Unit = {},
) {
    val account = state.account
    val previewMode = state.previewMode
    val preview = if (previewMode == CouiPreviewMode.FirstRun) rememberCouiFirstRunPreview(state) else null
    val readOnly = previewMode == CouiPreviewMode.FirstRun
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
        if (!readOnly) backgroundSummary = withContext(Dispatchers.IO) { readProfileBackgroundSnapshot(context, state) }
    }
    val showAppSettingsState = remember { mutableStateOf(false) }
    fun openAccountSettings() {
        showAppSettingsState.value = true
    }
    // 手势独立于业务请求，慢接口不再无限锁住页面滚动。
    var profileBusy by remember { mutableStateOf(false) }
    var profileRefreshToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(profileRefreshToken) {
        if (profileRefreshToken == 0) return@LaunchedEffect
        profileBusy = true
        try {
            repository.refresh()
            repository.refreshProfileSummary(state.accountEpoch, state.vehicleEpoch, includePoints = false)
        } finally { profileBusy = false }
    }
    val (profilePulling, onProfileRefresh) = rememberCouiPullRefresh(profileBusy) { profileRefreshToken++ }
    // 统计格明细：直接在当前「我的」页弹底部面板，不走路由（用户反馈：不要跳新页面再弹）。
    var socialKind by remember { mutableStateOf<String?>(null) }
    val home = preview?.home ?: state.obj("vehicle_home")
    val analyse = preview?.analyse ?: state.obj("analyse")
    val integral = state.obj("integral_total")
    val user = preview?.user ?: CouiProfilePolicy.parse(state.responses["user_info"], account?.userid.orEmpty())
    // 顶栏右侧：用户要求只保留三颗（消息通知 / 主题 / APP 设置），消息仍然有未读才出现。
    val topBar = rememberCouiCommonTopBarState()
    CouiPage(title = stringResource(R.string.coui_me), modifier = modifier,
        transparentBackground = LocalRootWallpaper.current,
        refreshing = profilePulling,
        onRefresh = onProfileRefresh.takeUnless { readOnly },
        actions = {
            if (readOnly) CouiPreviewAccountAction { onOpen("accounts") }
            else CouiCommonTopBarActions(state = state, bar = topBar)
        },
        overlays = {
        if (!readOnly) {
        CouiCommonTopBarSheets(
            state = state,
            repository = repository,
            bar = topBar,
            themeMode = themeMode,
            accentKey = accentKey,
            monetEnabled = monetEnabled,
            onThemeModeChanged = onThemeModeChanged,
            onAccentChanged = onAccentChanged,
            onMonetChanged = onMonetChanged,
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
        }
        // APP 本地设置在首次空账号状态也可打开，账号业务入口仍由面板自行约束。
        CouiAppSettingsSheet(
            show = showAppSettingsState.value,
            state = state,
            repository = repository,
            onDismiss = { showAppSettingsState.value = false },
            onOpen = onOpen,
        )
    }) {
        if (readOnly) item("preview_notice") { CouiPreviewNotice(previewMode) }
        if (state.demo) item(key = "me_demo") {
            TagView(text = stringResource(R.string.coui_demo), modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp))
        }
        // ---- 用户属性卡（按实际页面 1:1）----
        // 结构：主题浅色「智能服务」胶囊 + 到期天数 / 头像 + SVIP 昵称 + 签名 + 「任务」按钮 /
        //       3×2 统计格（积分·签到·碳贡献 / 发帖·关注·粉丝）/ 右下角皇冠水印。
        if (account != null || readOnly) item("user_card") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // 官方浅主题容器，文字跟随明暗色板
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            modifier = Modifier.clip(RoundedCornerShape(50))
                                .background(COUITheme.colorScheme.containerThemeHalftone).padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(COUIIcons.All, null, Modifier.size(14.dp), tint = COUITheme.colorScheme.labelPrimary)
                            Text(stringResource(R.string.me_service), style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelPrimary)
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
                        val endDate = if (readOnly) java.time.LocalDate.now().plusDays(180).toString() else serviceVehicle?.couiText("rechargeEndDate", "rechargeEndTime", fallback = "")
                            ?.take(10).orEmpty()
                        val daysLeft = if (readOnly) 180 else historyNumber(serviceVehicle?.opt("lastUseDate"))?.toInt() ?: daysBetween(endDate)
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
                    fun ownStatProfile(key: String) = CouiProfilePolicy.parse(
                        state.responses["account_uid_like"]?.copy(data = statReply.optJSONObject(key)),
                        account?.userid.orEmpty(),
                    )
                    val statProfile = ownStatProfile("ps0004_01_004_VO")
                    // 档案来源优先级：user_info（本人档案）→ 点赞接口里的资料 VO → 空对象。
                    // 三者都按「本人」取，缺哪个用哪个，绝不拿别人的档案兜底。
                    val social = user.takeIf { it.length() > 0 }
                        ?: ownStatProfile("ps0004_01_002_VO").takeIf { it.length() > 0 }
                        ?: statProfile
                    // 头像 + 昵称 + 签名 + 任务按钮
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        // 用户反馈头像不展示：真实头像字段是 avatar（OSS 图）。之前只读 account_uid_like
                        // 档案，而那个 VO 里可能没有 avatar —— 先读 user_info，再退回档案 VO。
                        val avatarUrl = social.couiText("avatar", fallback = "").ifBlank {
                            statProfile.couiText("avatar", fallback = "")
                        }
                        ProfileAvatar(
                            url = avatarUrl.takeUnless { readOnly }.orEmpty(),
                            identity = listOf(state.currentAccountId, state.accountEpoch, state.vehicleEpoch),
                            refreshSignal = listOf(profileRefreshToken, profileStatusRevision, state.responses["user_info"]?.receivedAt),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            // 昵称 / 签名同样先 user_info 再档案 VO。
                            val nick = social.couiText("nickName", fallback = "").trim()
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
                            enabled = !readOnly,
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
                            if (readOnly) "16" else state.obj("signin_count").couiText("signCount", "count", fallback = "—"),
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
                                        .clickable(enabled = !readOnly) { if (cell.kind == "integral") onOpen("mall") else socialKind = cell.kind }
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
                Column(Modifier.fillMaxWidth().clickable(enabled = !readOnly) { onOpen("ride") }.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.coui_ride_analyse), style = COUITheme.textStyles.headlineS)
                            Text(analyse.couiText("month", fallback = "").ifBlank {
                                java.time.YearMonth.now().toString()
                            }, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                        }
                        Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp),
                            tint = COUITheme.colorScheme.labelTertiary)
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
                Column(Modifier.fillMaxWidth().clickable(enabled = !readOnly) { onOpen("battery_history") }.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.me_battery_info), style = COUITheme.textStyles.headlineS)
                        }
                        Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp),
                            tint = COUITheme.colorScheme.labelTertiary)
                    }
                    // 与旧版 healthPair 一致：只展示本机历史反解容量与手填整包规格的成对结果。
                    if (readOnly) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        BatteryStat(stringResource(R.string.cb_health), "96.5", "%", Modifier.weight(1f))
                        BatteryStat(stringResource(R.string.cb_capacity), "38.6", "Ah", Modifier.weight(1f))
                    } else CouiBatteryHealthPair(repository, state)
                }
            }
        }
        (preview?.vehicle ?: state.vehicle)?.let { vehicle ->
            item("vehicle_props") { CouiVehiclePropertiesCard(vehicle, home) }
        }
        item("background_card") {
            CouiProfileBackgroundCard(
                guard = if (readOnly) CouiProfileSummary.guard(CouiProfileSummary.GuardFacts(background = true, scheduled = true)) else backgroundSummary.guard,
                tasks = if (readOnly) CouiProfileSummary.tasks(false) else backgroundSummary.tasks,
                notifications = if (readOnly) CouiProfileSummary.notifications(listOf(true, true, false)) else backgroundSummary.notifications,
                notificationsAllowed = if (readOnly) true else backgroundSummary.notificationsAllowed,
                onOpen = onOpen,
                interactive = !readOnly,
            )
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
                        title = stringResource(R.string.coui_login_credential),
                        summary = state.account?.let { maskToken(it.token) } ?: stringResource(R.string.me_token_missing),
                        chip = null,
                        onClick = ::openAccountSettings,
                    )
                    // 用户要求不显示账号 ID：这一行改成账号名（用户名）。
                    BgEntryRow(
                        icon = COUIIcons.Contacts,
                        title = stringResource(R.string.home_settings_account_name),
                        summary = state.account?.let { homeAccountLabel(it, state, state.accounts.indexOfFirst { a -> a.id == it.id }) }
                            ?: stringResource(R.string.home_settings_pending),
                        chip = null,
                        onClick = ::openAccountSettings,
                    )
                    Button(
                        // 用户要求：APP 设置改成底部面板，不再跳整页。
                        onClick = ::openAccountSettings,
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 44.dp,
                        colors = io.github.suqi8.coui.kmp.basic.ButtonDefaults.buttonColors(
                            color = COUITheme.colorScheme.secondaryButton,
                            contentColor = COUITheme.colorScheme.labelPrimary,
                        ),
                    ) { Text(stringResource(R.string.me_open_settings), style = COUITheme.textStyles.bodyM) }
                    Button(
                        onClick = { onOpen("cache") },
                        enabled = !readOnly,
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
                        enabled = !readOnly,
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
        item("app_update") { CouiUpdateCard(checkOnly = readOnly) }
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
private fun ProfileAvatar(url: String, identity: Any, refreshSignal: Any, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // 账号/车辆代次改变时换独立状态，迟到图片不能写进新账号的头像。
    var bitmap by remember(url, identity) { mutableStateOf(HomeVehicleImageCache.peekAvatar(url)) }
    LaunchedEffect(url, identity, refreshSignal, lifecycleOwner) {
        if (url.isBlank()) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            val loaded = CouiAvatarRecovery.load { HomeVehicleImageCache.loadAvatar(context, url) }
            if (loaded != null) bitmap = loaded
        }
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


/**
 * 卡头右侧的小号次要按钮（原版 `.btn.text.sm`）。
 *
 * COUI 的 Button 没有 text/sm 预设，这里用小 minWidth/minHeight + secondary 配色收敛到
 * 「次要、小尺寸」的视觉，避免卡头出现一颗和正文同级的实心主色大按钮。
 */
@Composable
internal fun SmallSecondaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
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
            // 正常状态用官方浅主题容器，需处理保留 error 文字，关闭使用中性色。
            val container = when (chipTone) {
                BgChipTone.Ok -> COUITheme.colorScheme.containerThemeHalftone
                BgChipTone.Warn -> COUITheme.colorScheme.container8
                BgChipTone.Off -> COUITheme.colorScheme.container8
            }
            val content = when (chipTone) {
                BgChipTone.Ok -> COUITheme.colorScheme.labelPrimary
                BgChipTone.Warn -> COUITheme.colorScheme.error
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
                val randomRangeMinutes = if (NativeStore.autoRandomEnabled(context)) NativeStore.autoRandomRangeMinutes(context) else null
                val pool = NativeStore.autoTaskPool(context)
                val scopes = pool.map { NativeStore.autoTaskSettings(context, it.id) }.toMutableList()
                // 与 AutoTaskJobService.controls 一致：未被账号池覆盖的当前登录态仍参与。
                if (session.signinReady() && pool.none { it.id == session.accountId }) {
                    scopes += NativeStore.autoTaskSettings(context, session) ?: error("account_changed")
                }
                CouiProfileSummary.tasks(enabled,
                    signTimes = if (scopes.any { it.sign }) presets else emptyList(),
                    taskTimes = if (scopes.any { it.tasks }) presets else emptyList(),
                    presetTimes = presets).copy(randomRangeMinutes = randomRangeMinutes)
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
