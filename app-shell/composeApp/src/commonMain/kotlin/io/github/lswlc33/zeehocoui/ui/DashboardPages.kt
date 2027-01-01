package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import io.github.suqi8.coui.kmp.effect.COUIMaterialEffect.materialPanel
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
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
import io.github.lswlc33.zeehocoui.platform.LocalCurrentMediaHostPort
import io.github.lswlc33.zeehocoui.profile.SharedProfileHost
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferences
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPage
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Recording
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Tasks
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** The Android root pager and sibling floating navigation, shared by both hosts. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DashboardPage(
    repository: AppRepository,
    state: AppState,
    initialTask: UiTask,
    pendingControl: AppControlTicket?,
    onDismissPending: () -> Unit,
    onOpen: (AppRoute) -> Unit,
    vehicleRequestId: String?,
    consumeLiveCharge: () -> Boolean,
    widgetsAvailable: Boolean,
    iosDiagnosticsEnabled: Boolean = false,
    androidFeaturesAvailable: Boolean = false,
    tasksAvailable: Boolean = androidFeaturesAvailable,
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
    LaunchedEffect(pendingControl?.id, vehicleRequestId) {
        if (pendingControl != null || vehicleRequestId != null) tab = 0
        if (vehicleRequestId != null) pagerState.requestScrollToPage(0)
    }
    LaunchedEffect(tab, vehicleRequestId) {
        if (vehicleRequestId != null) return@LaunchedEffect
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
    val currentMediaPort = LocalCurrentMediaHostPort.current
    // Position and spectrum updates must not invalidate the whole pager.
    val mediaSnapshot = if (preferences.currentMediaArtworkBackgroundEnabled) currentMediaPort.snapshot.collectAsState() else null
    val (artwork, playing) = remember(mediaSnapshot) {
        derivedStateOf {
            val media = mediaSnapshot?.value
            media?.artwork to (media?.playing == true)
        }
    }.value
    LaunchedEffect(currentMediaPort) {
        while (true) {
            currentMediaPort.refresh()
            kotlinx.coroutines.delay(900)
        }
    }
    CurrentMediaArtworkBackgroundHost(
        enabled = preferences.currentMediaArtworkBackgroundEnabled,
        artwork = artwork,
        playing = playing,
    ) {
        val twinGaugeSupported = remember(state.vehicle?.raw) {
            meterInductiveGeneration(null, state.vehicle?.raw) != 3
        }
        var firmwareChange by remember { mutableIntStateOf(0) }
        CouiNavigationMaterialHost(modifier = firmwareTransition(firmwareChange), navigationBar = {
            val colors = FloatingNavigationBarDefaults.itemColors(selectedColor = COUITheme.colorScheme.primary)
            FloatingAccessoryNavigationBar(
                Modifier.align(Alignment.BottomCenter),
                startAccessory = {
                    FloatingNavigationBarAccessory(
                        onClick = { onOpen(AppRoute.RideDay(androidRideToday(state))) },
                        icon = COUIIcons.Recording,
                        contentDescription = stringResource(Res.string.secondary_cf_ride),
                    )
                },
                endAccessory = {
                    FloatingNavigationBarAccessory(
                        onClick = { onOpen(if (twinGaugeSupported) AppRoute.Gauge else AppRoute.Tasks) },
                        icon = if (twinGaugeSupported) COUIIcons.ScreenMirroring else COUIIcons.Tasks,
                        contentDescription = stringResource(
                            if (twinGaugeSupported) Res.string.device_parity_cg_title else Res.string.profile_shared_tasks,
                        ),
                    )
                },
            ) {
                FloatingNavigationBarItem(tab == 0, { tab = 0 }, CouiMaterialSymbols.VehicleScooter,
                    stringResource(Res.string.ios_home), colors = colors)
                FloatingNavigationBarItem(tab == 1, { tab = 1 }, CouiMaterialSymbols.Settings,
                    stringResource(Res.string.ios_vehicle_settings), colors = colors)
                FloatingNavigationBarItem(tab == 2, { tab = 2 }, COUIIcons.Contacts,
                    stringResource(Res.string.ios_profile), colors = colors)
            }
        }) {
            CompositionLocalProvider(LocalCouiBottomBarClearance provides 86.dp) {
                Box(Modifier.fillMaxSize()) {
                    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 2, key = { it }) { page ->
                        val bar = rememberSharedCommonTopBarState()
                        LaunchedEffect(vehicleRequestId) {
                            if (vehicleRequestId == null) return@LaunchedEffect
                            bar.settings = false
                            bar.messages = false
                            bar.theme = false
                        }
                        val emptyAccount = state.accountsLoaded && state.accounts.isEmpty()
                        val onProfileIconClick = rememberProfileTopBarIconClick()
                        val profileTrailing: @Composable RowScope.() -> Unit = {
                            if (page == 2) {
                                val interactionSource = remember { MutableInteractionSource() }
                                val material = LocalCOUIMaterialEffectEnabled.current
                                val indication = if (material) null else LocalIndication.current
                                var isCapsule by remember { mutableStateOf(false) }
                                Box(
                                    Modifier
                                        .defaultMinSize(minWidth = IconButtonDefaults.MinWidth, minHeight = IconButtonDefaults.MinHeight)
                                        .onSizeChanged { isCapsule = it.width != it.height }
                                        .materialPanel(
                                            interactionSource = interactionSource,
                                            cornerRadius = IconButtonDefaults.CornerRadius,
                                            enabled = material,
                                            motionEnabled = true,
                                        )
                                        .squircleSurface(
                                            color = Color.Unspecified,
                                            cornerRadius = IconButtonDefaults.CornerRadius,
                                            weight = if (isCapsule) COUIRoundCorner.UnspecifiedWeight else COUIRoundCorner.CircularWeight,
                                        )
                                        .combinedClickable(
                                            interactionSource = interactionSource,
                                            indication = indication,
                                            role = Role.Button,
                                            onClick = onProfileIconClick,
                                            onLongClick = { open("projection_navigation") },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) { Icon(ProfileTopBarIcon, contentDescription = null) }
                            }
                        }
                        val header: @Composable RowScope.() -> Unit = {
                            if (emptyAccount) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(onClick = { bar.settings = true }, material = true) {
                                        Icon(COUIIcons.Settings, stringResource(Res.string.secondary_home_topbar_settings))
                                    }
                                    profileTrailing()
                                }
                            } else SharedCommonTopBarActions(bar, trailing = profileTrailing)
                        }
                        val overlays: @Composable () -> Unit = {
                            SharedCommonTopBarSheets(repository, state, bar, preferences, onThemeChange, ::open,
                                nativeEntries = { openAfterDismiss -> SharedNativeSettingsEntries(widgetsAvailable, openAfterDismiss) })
                        }
                        when {
                            page == 0 -> HomePage(repository, state, initialTask, pendingControl, onDismissPending,
                                modifier = Modifier.fillMaxSize(), onOpen = onOpen, iosDiagnosticsEnabled = iosDiagnosticsEnabled,
                                vehicleRequestId = vehicleRequestId, consumeLiveCharge = consumeLiveCharge,
                                pageActive = tab == 0 && pagerState.currentPage == 0 && pagerState.settledPage == 0 && !pagerState.isScrollInProgress,
                                onFirmwareChanged = { firmwareChange++ }, actions = header, overlays = overlays)
                            page == 1 -> VehicleSettingsPage(settingsPort, modifier = Modifier.fillMaxSize(), actions = header,
                                wsFirmware = usesWsFirmware(state, repository),
                                pageActive = tab == 1 && pagerState.currentPage == 1 && pagerState.settledPage == 1 && !pagerState.isScrollInProgress,
                                onOpen = ::open, overlays = overlays)
                            else -> SharedProfileHost(state = state, onOpen = ::open, modifier = Modifier.fillMaxSize(),
                                refreshing = task.busy || state.busy,
                                onRefresh = { task.run { repository.refreshForUi() } }, actions = header, overlays = overlays,
                                onAppSettings = { bar.settings = true },
                                androidFeaturesAvailable = androidFeaturesAvailable,
                                tasksAvailable = tasksAvailable,
                                iosDiagnosticsEnabled = iosDiagnosticsEnabled,
                                onOpenDiagnostics = { onOpen(AppRoute.IosDiagnostics) })
                        }
                    }
                    if (!LocalMediaRootWallpaper.current && (!LocalCouiBlurEnabled.current || !isRuntimeShaderSupported())) {
                        FloatingNavigationBarScrim(Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }
}


