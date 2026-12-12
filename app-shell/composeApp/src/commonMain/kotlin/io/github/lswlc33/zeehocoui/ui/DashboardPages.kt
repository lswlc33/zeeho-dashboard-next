package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import io.github.lswlc33.zeehocoui.navigation.parseCouiRoute
import io.github.lswlc33.zeehocoui.profile.SharedProfileHost
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferences
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPage
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** The Android root pager and sibling floating navigation, shared by both hosts. */
@Composable
internal fun DashboardPage(
    repository: AppRepository,
    state: AppState,
    initialTask: UiTask,
    pendingControl: AppControlTicket?,
    surfaceError: String,
    onDismissPending: () -> Unit,
    onOpen: (AppRoute) -> Unit,
    openCarPlay: ((Boolean, Map<String, String>) -> Unit)?,
    widgetsAvailable: Boolean,
    iosDiagnosticsEnabled: Boolean = false,
    androidFeaturesAvailable: Boolean = false,
    preferences: CouiThemePreferences,
    onThemeChange: (CouiThemePreferences) -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val pagerState = rememberPagerState(initialPage = tab) { 3 }
    var programmaticTarget by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val task = rememberUiTask(replies = state.responses)
    val currentOpen by rememberUpdatedState(onOpen)
    val settingsPort = remember(repository, scope) {
        repository.vehicleSettingsPort(scope) { currentOpen(parseCouiRoute(it)) }
    }
    val settingsState by settingsPort.state.collectAsState()
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val platformSettings = io.github.lswlc33.zeehocoui.platform.LocalVehicleSettingsPlatformPort.current
    val prefetchReady = windowFocused && state.accountsLoaded && state.account != null && state.vehicle != null &&
        !state.busy && !state.vehicleListRefreshing && !initialTask.busy && !task.busy && pendingControl == null &&
        tab == 0 && !pagerState.isScrollInProgress && settingsState.model.isNotBlank()
    val currentPrefetchReady by rememberUpdatedState(prefetchReady)
    // Focus gates work, but is not part of the request identity. A focus bounce therefore
    // cannot create a second read for the same vehicle/settings frame.
    LaunchedEffect(settingsPort, platformSettings, settingsState.identity, settingsState.model, tab) {
        snapshotFlow { currentPrefetchReady }.distinctUntilChanged().collectLatest { ready ->
            if (!ready) return@collectLatest
            kotlinx.coroutines.delay(450)
            if (!currentPrefetchReady) return@collectLatest
            try {
                settingsPort.read(settingsState.identity)
                if (currentPrefetchReady && !settingsPort.cachedPlatformReadback(settingsState.identity).localPreferencesSupported) {
                    val identity = settingsState.identity
                    val model = settingsState.model
                    val native = platformSettings?.open(identity, model) { currentPrefetchReady && settingsPort.state.value.identity == identity }
                    try {
                        native?.refresh()
                        native?.state?.value?.let(settingsPort::cachePlatformReadback)
                    } finally { native?.close() }
                }
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Page entry can retry; prefetch never changes the current screen. */ }
        }
    }

    fun open(path: String) = onOpen(parseCouiRoute(path))
    LaunchedEffect(pendingControl?.id) { if (pendingControl != null) tab = 0 }
    LaunchedEffect(tab) {
        if (pagerState.currentPage != tab) {
            programmaticTarget = tab
            try { pagerState.animateScrollToPage(tab) }
            finally { programmaticTarget = null }
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { Triple(pagerState.settledPage, pagerState.isScrollInProgress, programmaticTarget) }
            .collect { (settled, scrolling, target) ->
                if (target == null && !scrolling && settled != tab) tab = settled
            }
    }
    CouiNavigationMaterialHost(navigationBar = {
        val colors = FloatingNavigationBarDefaults.itemColors(selectedColor = COUITheme.colorScheme.primary)
        FloatingNavigationBar(Modifier.align(Alignment.BottomCenter)) {
            FloatingNavigationBarItem(tab == 0, { tab = 0 }, CouiMaterialSymbols.VehicleScooter,
                stringResource(Res.string.ios_home), colors = colors)
            FloatingNavigationBarItem(tab == 1, { tab = 1 }, CouiMaterialSymbols.Settings,
                stringResource(Res.string.ios_vehicle_settings), colors = colors)
            FloatingNavigationBarItem(tab == 2, { tab = 2 }, COUIIcons.Contacts,
                stringResource(Res.string.ios_profile), colors = colors)
        }
    }) {
        CompositionLocalProvider(LocalCouiBottomBarClearance provides 86.dp) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize(), key = { it }) { page ->
                val bar = rememberSharedCommonTopBarState()
                val emptyAccount = state.accountsLoaded && state.accounts.isEmpty()
                val onProfileIconClick = rememberProfileTopBarIconClick()
                val profileTrailing: @Composable RowScope.() -> Unit = {
                    if (page == 2) {
                        IconButton(onClick = onProfileIconClick) {
                            Icon(ProfileTopBarIcon, contentDescription = null)
                        }
                    }
                }
                val header: @Composable RowScope.() -> Unit = {
                    if (emptyAccount) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = { bar.settings = true }) {
                                Icon(COUIIcons.Settings, stringResource(Res.string.secondary_home_topbar_settings))
                            }
                            profileTrailing()
                        }
                    } else SharedCommonTopBarActions(bar, trailing = profileTrailing)
                }
                val overlays: @Composable () -> Unit = {
                    SharedCommonTopBarSheets(repository, state, bar, preferences, onThemeChange, ::open,
                        nativeEntries = { openAfterDismiss -> SharedNativeSettingsEntries(widgetsAvailable, openCarPlay != null, openAfterDismiss) })
                }
                when {
                    // A fresh install has no account data. Keep first-run fixtures out of all production root tabs.
                    emptyAccount -> {
                        val title = when (page) {
                            0 -> Res.string.ios_home
                            1 -> Res.string.ios_vehicle_settings
                            else -> Res.string.ios_profile
                        }
                        CouiPage(title = stringResource(title), modifier = Modifier.fillMaxSize(),
                            actions = header, overlays = overlays) {
                            item(key = "home_no_accounts") {
                                EmptyState(title = stringResource(Res.string.dashboard_empty_no_accounts),
                                    subtitle = stringResource(Res.string.dashboard_empty_no_accounts_hint),
                                    actionText = stringResource(Res.string.ios_accounts), onActionClick = { open("accounts") },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 260.dp).padding(horizontal = 16.dp))
                            }
                            item(key = "home_empty_settings") {
                                RowsCard { item { BasicComponent(title = stringResource(Res.string.dashboard_empty_settings),
                                    summary = stringResource(Res.string.dashboard_empty_settings_hint),
                                    onClick = { bar.settings = true }) } }
                            }
                        }
                    }
                    page == 0 -> HomePage(repository, state, initialTask, pendingControl, surfaceError, onDismissPending,
                        modifier = Modifier.fillMaxSize(), onOpen = onOpen, iosDiagnosticsEnabled = iosDiagnosticsEnabled,
                        actions = header, overlays = overlays)
                    page == 1 -> VehicleSettingsPage(settingsPort, modifier = Modifier.fillMaxSize(), actions = header,
                        pageActive = tab == 1 && pagerState.currentPage == 1 && pagerState.settledPage == 1 && !pagerState.isScrollInProgress,
                        onOpen = ::open, overlays = overlays)
                    else -> SharedProfileHost(state = state, onOpen = ::open, modifier = Modifier.fillMaxSize(),
                        refreshing = task.busy || state.busy,
                        onRefresh = { task.run { repository.refreshForUi() } }, actions = header, overlays = overlays,
                        onAppSettings = { bar.settings = true },
                        androidFeaturesAvailable = androidFeaturesAvailable,
                        iosDiagnosticsEnabled = iosDiagnosticsEnabled,
                        onOpenDiagnostics = { onOpen(AppRoute.IosDiagnostics) })
                }
            }
        }
    }
}
