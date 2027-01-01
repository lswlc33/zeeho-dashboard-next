package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import io.github.lswlc33.zeehocoui.navigation.openCouiRoute
import io.github.lswlc33.zeehocoui.navigation.parseCouiRoute
import io.github.lswlc33.zeehocoui.platform.PlatformFileExchange
import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.NoProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.ProjectionHostPort
import io.github.lswlc33.zeehocoui.platform.PendingHostRequest
import io.github.lswlc33.zeehocoui.platform.AppHostRequestKind
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.lswlc33.zeehocoui.theme.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.nav.core.NavDisplay
import io.github.suqi8.coui.kmp.nav.core.NavKey
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.COUIPopupUtils.Companion.COUIPopupHost
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal val LocalGaugeVisit = compositionLocalOf<String?> { null }

@Composable
public fun ZeehoCouiApp(
    repository: AppRepository,
    files: PlatformFileExchange,
    modifier: Modifier = Modifier,
    surfaces: SystemSurfacesController? = null,
    onDarkChanged: ((Boolean) -> Unit)? = null,
    /** Diagnostics are an explicit destination; the Android dashboard remains the launch page. */
    iosDiagnosticsEnabled: Boolean = false,
    capabilities: AppHostCapabilities = AppHostCapabilities(diagnostics = iosDiagnosticsEnabled),
    projectionHost: ProjectionHostPort = NoProjectionHostPort,
    hostRequest: PendingHostRequest? = null,
    hostRequestCurrent: (PendingHostRequest) -> Boolean = { true },
    consumeHostControl: (PendingHostRequest, String) -> String? = { _, action -> action },
    onDismissHostRequest: (String) -> Unit = {},
    onBackHandler: (Boolean, () -> Unit) -> Unit = { _, _ -> },
    onActiveRouteChanged: (String) -> Unit = {},
    initialRefresh: Deferred<Unit>? = null,
) {
    val state by repository.state.collectAsState()
    val surfaceTicket = if (surfaces != null) surfaces.pendingControl.collectAsState().value else null
    val surfaceError = if (surfaces != null) surfaces.state.collectAsState().value.errorCode else ""
    val snackbar = remember(state.accountEpoch, state.vehicleEpoch) { SnackbarHostState() }
    val currentSnackbar by rememberUpdatedState(snackbar)
    val initialTask = rememberUiTask(snackbar, state.responses)
    val stack = rememberAppBackStack()
    val firmwareCenter = remember(files, stack) { FirmwareCenter(files) { (stack.lastOrNull() as? AppRoute)?.path.orEmpty() } }
    val activeRoute = stack.lastOrNull()
    var gaugeVisit by remember { mutableStateOf<String?>(null) }
    DisposableEffect(projectionHost) { onDispose { projectionHost.close() } }
    DisposableEffect(firmwareCenter, state.accountEpoch, state.vehicleEpoch) { onDispose { firmwareCenter.clear() } }
    LaunchedEffect(activeRoute) {
        if (activeRoute != AppRoute.OtaPush) firmwareCenter.clear()
        if (activeRoute != AppRoute.Gauge) gaugeVisit = null
    }
    var firmwareBackHandler by remember { mutableStateOf<(() -> Unit)?>(null) }
    val registerFirmwareBackHandler = remember { { handler: (() -> Unit)? -> firmwareBackHandler = handler } }
    fun popRoute() {
        if (stack.size > 1) stack.removeLastOrNull()
    }
    SideEffect { onActiveRouteChanged((stack.lastOrNull() as? AppRoute)?.path.orEmpty()) }
    val themeStore = rememberCouiThemePreferenceStore()
    val preferences by themeStore.preferences.collectAsState()
    val theme = rememberSharedCouiThemeController(preferences)
    val scope = rememberCoroutineScope()
    var appSettingsModal by remember { mutableStateOf(false) }
    var appSettingsVisible by remember { mutableStateOf(false) }
    val pageBackHandlers = remember { mutableMapOf<NavKey, () -> Unit>() }
    fun back() {
        if (appSettingsVisible) { appSettingsModal = false; return }
        // NavDisplay can keep covered pages composed. Only the top entry may intercept back.
        val top = stack.lastOrNull()
        val nestedBack = if (top == AppRoute.OtaPush) firmwareBackHandler else top?.let(pageBackHandlers::get)
        if (nestedBack != null) nestedBack() else popRoute()
    }
    fun open(route: AppRoute) {
        // APP settings is always the originating surface's modal; never push a route and lose its scroll position.
        if (route.path.substringBefore('/').substringBefore('?') == "app_settings") {
            appSettingsVisible = true
            appSettingsModal = true
            return
        }
        if (!sharedAndroidDestinationAvailable(route, capabilities)) return
        val current = stack.map { it as AppRoute }
        val next = openCouiRoute(current, route)
        if (next == current) return
        // Preserve the common prefix so NavDisplay can animate one destination.
        var common = 0
        while (common < current.size && common < next.size && current[common] == next[common]) common++
        while (stack.size > common) stack.removeLastOrNull()
        next.drop(common).forEach(stack::add)
    }
    fun openPath(path: String) = open(parseCouiRoute(path))
    if (surfaces != null) {
        val history by surfaces.pendingChargeHistory.collectAsState()
        LaunchedEffect(history) {
            val request = history ?: return@LaunchedEffect
            if (surfaces.takeChargeHistory(request)) {
                appSettingsModal = false
                open(AppRoute.Charge)
            }
        }
    }
    var hostBusy by remember { mutableStateOf(false) }
    var vehicleRequest by remember(hostRequest?.id) { mutableStateOf<PendingHostRequest?>(null) }
    val latestHostRequest by rememberUpdatedState(hostRequest)
    SideEffect { onBackHandler(hostRequest != null || appSettingsVisible || stack.size > 1) {
        if (hostRequest != null) onDismissHostRequest(hostRequest.id) else back()
    } }
    LaunchedEffect(hostRequest?.id, state.accountsLoaded, state.accountEpoch, state.vehicleEpoch) {
        val request = hostRequest ?: return@LaunchedEffect
        if (!hostRequestCurrent(request)) { onDismissHostRequest(request.id); return@LaunchedEffect }
        if (request.identity?.matches(state) == false) return@LaunchedEffect
        when (request.kind) {
            AppHostRequestKind.OpenRoute -> {
                appSettingsModal = false
                if (request.route == AppRoute.Gauge.path) gaugeVisit = request.id
                openPath(request.route)
                onDismissHostRequest(request.id)
            }
            AppHostRequestKind.MonitorVehicle -> {
                appSettingsModal = false
                open(AppRoute.Home)
                vehicleRequest = request
            }
            AppHostRequestKind.MonitorMessage, AppHostRequestKind.ShortcutControl -> Unit
        }
    }
    fun confirmHost(request: PendingHostRequest, action: String) {
        if (hostBusy || !hostRequestCurrent(request)) { onDismissHostRequest(request.id); return }
        hostBusy = true
        scope.launch {
            try {
                val verified = consumeHostControl(request, action) ?: throw AppFailure("HOST_REQUEST_STALE")
                val ticket = repository.prepareControl(verified)
                repository.confirmControl(ticket.id)
                onDismissHostRequest(request.id)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: AppFailure) {
                if (latestHostRequest?.id == request.id) {
                    if (request.identity?.matches(repository.state.value) != false) {
                        scope.launch { snackbar.showSnackbar(operationErrorMessage(failure.code)) }
                    }
                    onDismissHostRequest(request.id)
                }
            }
            finally { hostBusy = false }
        }
    }
    LaunchedEffect(repository, initialRefresh) {
        initialTask.run {
            if (initialRefresh == null) repository.loadAndRefresh() else initialRefresh.await()
            val loaded = repository.state.value
            if (loaded.error.isNotBlank() && !loaded.error.startsWith("STORAGE_READ") && loaded.error !in setOf("CANCELLED", "STALE_RESULT")) {
                val message = operationErrorMessage(loaded.error, loaded.responses)
                if (repository.state.value.accountEpoch == loaded.accountEpoch &&
                    repository.state.value.vehicleEpoch == loaded.vehicleEpoch) {
                    scope.launch {
                        val current = repository.state.value
                        if (current.accountEpoch == loaded.accountEpoch && current.vehicleEpoch == loaded.vehicleEpoch)
                            currentSnackbar.showSnackbar(message)
                    }
                }
            }
        }
    }
    // Dismissing the account sheet must not cancel verification. A later switch owns a new task.
    key(repository, state.accountEpoch) {
        val switchTask = rememberUiTask(snackbar, state.responses)
        val epoch = state.accountEpoch
        LaunchedEffect(Unit) {
            if (state.accountRefreshPending) switchTask.run {
                repository.refreshAfterAccountSwitch(epoch)
                repository.requireUiSuccess()
            }
        }
    }
    LaunchedEffect(snackbar, state.control) {
        val result = state.control ?: return@LaunchedEffect
        val message = when (result.phase) {
            "ACKNOWLEDGED" -> Res.string.ios_control_accepted
            "FAILED" -> Res.string.ios_control_failed
            "OUTCOME_UNKNOWN" -> Res.string.ios_control_unknown
            else -> return@LaunchedEffect
        }
        snackbar.showSnackbar(getString(message))
    }
    // Surface sync errors are displayed inside the Widgets & Live Activities page instead of
    // popping an anonymous generic error snackbar on the Home screen during cold start.
    LaunchedEffect(surfaceTicket?.id) {
        if (surfaceTicket != null) while (stack.size > 1) popRoute()
    }
    COUITheme(controller = theme) {
        val dark = COUITheme.colorScheme.isDark
        // Hosts pass a method reference (new identity on every recomposition of the host content).
        // Keying this effect on that parameter re-ran the host's window/system-bar reconfigure on
        // unrelated recompositions; only the resolved lightness may reselect the bar style.
        val latestDarkChanged by rememberUpdatedState(onDarkChanged)
        DisposableEffect(theme, dark) {
            latestDarkChanged?.invoke(dark)
            onDispose {}
        }
        val unavailable = stringResource(Res.string.shell_action_unavailable)
        val unsupported: (String) -> Unit = { scope.launch { snackbar.showSnackbar(unavailable) }; Unit }
        CompositionLocalProvider(
            io.github.lswlc33.zeehocoui.platform.LocalFirmwareFiles provides files,
            LocalAppHostCapabilities provides capabilities,
            LocalGaugeVisit provides gaugeVisit,
            LocalProjectionHostPort provides projectionHost,
            LocalFirmwareCenter provides firmwareCenter,
            LocalFirmwareBackHandler provides registerFirmwareBackHandler,
            LocalCouiBlurEnabled provides true,
            LocalCouiAppFeedback provides snackbar,
            LocalCouiThemePreferences provides preferences,
            LocalCouiThemePreferencesUpdater provides themeStore::update,
            io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled provides true,
            io.github.suqi8.coui.kmp.squircle.LocalSquircleEnabled provides true,
        ) {
            Scaffold(modifier = modifier.fillMaxSize(), popupHost = {
                Box(Modifier.fillMaxSize()) {
                    COUIPopupHost()
                    // 根反馈位于弹层之上，并为首页浮动导航及系统导航栏留出空间。
                    val clearance = if (stack.lastOrNull() == AppRoute.Home && !appSettingsVisible) 86.dp else 0.dp
                    SnackbarHost(snackbar, modifier = Modifier.align(Alignment.BottomCenter)
                        .imePadding().navigationBarsPadding().padding(bottom = clearance))
                }
            }) {
                Box(Modifier.fillMaxSize()) {
                    NavDisplay(backStack = stack, onBack = ::back, modifier = Modifier.fillMaxSize()) {
                    appEntry(AppRoute.Home) {
                        io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort.current.HomeWallpaper(Modifier.fillMaxSize()) {
                            DashboardPage(repository, state, initialTask, surfaceTicket, surfaceError,
                                onDismissPending = { surfaces?.dismissPendingControl() }, onOpen = ::open,
                                vehicleRequestId = vehicleRequest?.id,
                                consumeLiveCharge = {
                                    val pending = vehicleRequest
                                    val live = pending != null && pending.openLiveCharge && hostRequestCurrent(pending)
                                    if (pending != null) onDismissHostRequest(pending.id)
                                    live
                                },
                                widgetsAvailable = capabilities.widgets,
                                iosDiagnosticsEnabled = capabilities.diagnostics, androidFeaturesAvailable = capabilities.androidSystem, tasksAvailable = capabilities.tasks, preferences = preferences, onThemeChange = themeStore::update)
                        }
                    }
                    for (route in sharedAndroidDestinations) {
                        appRouteEntry(route) { actual ->
                            val registerPageBack: ((() -> Unit)?) -> Unit = remember(actual) {
                                { handler: (() -> Unit)? ->
                                    if (handler == null) pageBackHandlers.remove(actual)
                                    if (handler != null) pageBackHandlers[actual] = handler
                                }
                            }
                            fun pageBack() {
                                if (stack.lastOrNull() != actual) return
                                if (actual == AppRoute.OtaPush || (actual == AppRoute.Gauge && capabilities.androidSystem)) {
                                    popRoute()
                                    return
                                }
                                back()
                            }
                            CompositionLocalProvider(LocalRideBackHandler provides registerPageBack) {
                                SharedAndroidRoutePage(actual, repository, state, files, preferences, themeStore::update,
                                    surfaces, capabilities.diagnostics, ::pageBack, ::openPath, unsupported)
                            }
                        }
                    }
                    }
                    SharedCommonTopBarAppSettingsSheet(
                        show = appSettingsModal,
                        repository = repository,
                        state = state,
                        onDismiss = { appSettingsModal = false },
                        onDismissFinished = { appSettingsVisible = false },
                        onOpen = ::openPath,
                        nativeEntries = { openAfterDismiss ->
                            SharedNativeSettingsEntries(capabilities.widgets, openAfterDismiss)
                        },
                    )
                    val request = hostRequest
                    CouiOverlayDialog(
                        show = request?.kind == AppHostRequestKind.ShortcutControl ||
                            request?.kind == AppHostRequestKind.MonitorMessage,
                        title = request?.title?.ifBlank { stringResource(Res.string.ios_control_review) } ?: stringResource(Res.string.ios_control_review),
                        summary = when {
                            request?.kind == AppHostRequestKind.ShortcutControl -> stringResource(Res.string.ios_control_review_body, stringResource(controlResource(request.command)))
                            request?.body?.isNotBlank() == true -> request.body
                            else -> stringResource(Res.string.ios_control_review_body, stringResource(Res.string.ios_confirm))
                        },
                        onDismissRequest = { request?.let { onDismissHostRequest(it.id) } },
                    ) {
                        DialogButtonBar(
                            negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { request?.let { onDismissHostRequest(it.id) } },
                            positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm), recommended = true, enabled = !hostBusy) {
                                request?.let { current ->
                                    if (current.kind == AppHostRequestKind.ShortcutControl) confirmHost(current, current.command)
                                    else { if (current.route.isNotBlank()) openPath(current.route); onDismissHostRequest(current.id) }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun RowsCard(modifier: Modifier = Modifier, content: io.github.suqi8.coui.kmp.basic.CardListGroupScope.() -> Unit) {
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        CardListGroup(content = content)
    }
}

@Composable
internal fun accountLabel(state: AppState, id: String): String {
    val account = state.accounts.firstOrNull { it.id == id }
    return accountNameForLabel(state, id)
        ?: stringResource(Res.string.ios_account_fallback, stableAccountFallbackNumber(account?.id ?: id))
}

@Composable
internal fun reading(value: Double?, unit: String = ""): String = value?.takeIf { it.isFinite() }?.let {
    val rounded = kotlin.math.round(it * 100.0) / 100.0
    rounded.toString() + unit
} ?: stringResource(Res.string.ios_unknown)

internal fun controlResource(action: String): StringResource = when (action) {
    "seat" -> Res.string.ios_seat
    "loud" -> Res.string.ios_loud
    "unlock" -> Res.string.home_dashboard_unlock
    "lock" -> Res.string.home_dashboard_lock
    else -> Res.string.ios_horn
}