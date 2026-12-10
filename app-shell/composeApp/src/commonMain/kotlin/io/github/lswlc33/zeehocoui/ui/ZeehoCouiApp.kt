package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import io.github.lswlc33.zeehocoui.navigation.openCouiRoute
import io.github.lswlc33.zeehocoui.navigation.parseCouiRoute
import io.github.lswlc33.zeehocoui.platform.PlatformFileExchange
import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.PendingHostRequest
import io.github.lswlc33.zeehocoui.platform.AppHostRequestKind
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.lswlc33.zeehocoui.theme.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.nav.core.NavDisplay
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
public fun ZeehoCouiApp(
    repository: AppRepository,
    files: PlatformFileExchange,
    modifier: Modifier = Modifier,
    surfaces: SystemSurfacesController? = null,
    openCarPlay: ((Boolean, Map<String, String>) -> Unit)? = null,
    onDarkChanged: ((Boolean) -> Unit)? = null,
    /** Diagnostics are an explicit destination; the Android dashboard remains the launch page. */
    iosDiagnosticsEnabled: Boolean = false,
    capabilities: AppHostCapabilities = AppHostCapabilities(diagnostics = iosDiagnosticsEnabled),
    hostRequest: PendingHostRequest? = null,
    hostRequestCurrent: (PendingHostRequest) -> Boolean = { true },
    consumeHostControl: (PendingHostRequest, String) -> String? = { _, action -> action },
    onDismissHostRequest: (String) -> Unit = {},
    onBackHandler: (Boolean, () -> Unit) -> Unit = { _, _ -> },
    onActiveRouteChanged: (String) -> Unit = {},
) {
    val state by repository.state.collectAsState()
    val surfaceTicket = if (surfaces != null) surfaces.pendingControl.collectAsState().value else null
    val surfaceError = if (surfaces != null) surfaces.state.collectAsState().value.errorCode else ""
    val initialTask = rememberUiTask()
    val stack = rememberAppBackStack()
    SideEffect { onActiveRouteChanged((stack.lastOrNull() as? AppRoute)?.path.orEmpty()) }
    val themeStore = rememberCouiThemePreferenceStore()
    val preferences by themeStore.preferences.collectAsState()
    val theme = rememberSharedCouiThemeController(preferences)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var appSettingsModal by remember { mutableStateOf(false) }
    var appSettingsVisible by remember { mutableStateOf(false) }
    var rideBackHandler by remember { mutableStateOf<(() -> Unit)?>(null) }
    val registerRideBackHandler = remember { { handler: (() -> Unit)? -> rideBackHandler = handler } }
    fun back() {
        if (appSettingsVisible) { appSettingsModal = false; return }
        val nestedBack = rideBackHandler
        if (nestedBack != null) nestedBack() else if (stack.size > 1) stack.removeLastOrNull()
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
    var hostBusy by remember { mutableStateOf(false) }
    var hostError by remember { mutableStateOf("") }
    SideEffect { onBackHandler(hostRequest != null || appSettingsVisible || rideBackHandler != null || stack.size > 1) {
        if (hostRequest != null) onDismissHostRequest(hostRequest.id) else back()
    } }
    LaunchedEffect(hostRequest?.id) {
        val request = hostRequest ?: return@LaunchedEffect
        hostError = ""
        if (!hostRequestCurrent(request)) { onDismissHostRequest(request.id); return@LaunchedEffect }
        if (request.kind == AppHostRequestKind.OpenRoute && request.route.isNotBlank()) {
            openPath(request.route); onDismissHostRequest(request.id)
        }
    }
    fun confirmHost(request: PendingHostRequest, action: String) {
        if (hostBusy || !hostRequestCurrent(request)) { onDismissHostRequest(request.id); return }
        hostBusy = true; hostError = ""
        scope.launch {
            try {
                val verified = consumeHostControl(request, action) ?: throw AppFailure("HOST_REQUEST_STALE")
                val ticket = repository.prepareControl(verified)
                repository.confirmControl(ticket.id)
                onDismissHostRequest(request.id)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: AppFailure) { hostError = failure.code }
            finally { hostBusy = false }
        }
    }
    LaunchedEffect(repository) { initialTask.run { repository.loadAndRefresh() } }
    LaunchedEffect(surfaceTicket?.id) {
        if (surfaceTicket != null) while (stack.size > 1) stack.removeLastOrNull()
    }
    COUITheme(controller = theme) {
        val dark = COUITheme.colorScheme.isDark
        DisposableEffect(theme, onDarkChanged, dark) {
            onDarkChanged?.invoke(dark)
            onDispose {}
        }
        val unavailable = stringResource(Res.string.shell_action_unavailable)
        val unsupported: (String) -> Unit = { scope.launch { snackbar.showSnackbar(unavailable) }; Unit }
        CompositionLocalProvider(
            LocalAppHostCapabilities provides capabilities,
            LocalRideBackHandler provides registerRideBackHandler,
            LocalCouiBlurEnabled provides true,
            LocalCouiAppFeedback provides snackbar,
            io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled provides true,
            io.github.suqi8.coui.kmp.squircle.LocalSquircleEnabled provides true,
        ) {
            Scaffold(modifier = modifier.fillMaxSize(), snackbarHost = { SnackbarHost(snackbar) }) {
                Box(Modifier.fillMaxSize()) {
                    NavDisplay(backStack = stack, onBack = ::back, modifier = Modifier.fillMaxSize()) {
                    appEntry(AppRoute.Home) {
                        io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort.current.HomeWallpaper(Modifier.fillMaxSize()) {
                            DashboardPage(repository, state, initialTask, surfaceTicket, surfaceError,
                                onDismissPending = { surfaces?.dismissPendingControl() }, onOpen = ::open,
                                openCarPlay = openCarPlay, widgetsAvailable = capabilities.widgets,
                                iosDiagnosticsEnabled = capabilities.diagnostics, androidFeaturesAvailable = capabilities.androidSystem, preferences = preferences, onThemeChange = themeStore::update)
                        }
                    }
                    for (route in sharedAndroidDestinations) {
                        appRouteEntry(route) { actual ->
                            SharedAndroidRoutePage(actual, repository, state, files, preferences, themeStore::update,
                                surfaces, openCarPlay, capabilities.diagnostics, ::back, ::openPath, unsupported)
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
                            SharedNativeSettingsEntries(capabilities.widgets, openCarPlay != null, openAfterDismiss)
                        },
                    )
                    val request = hostRequest
                    CouiOverlayDialog(
                        show = request != null && request.kind != AppHostRequestKind.OpenRoute,
                        title = request?.title?.ifBlank { stringResource(Res.string.ios_control_review) } ?: stringResource(Res.string.ios_control_review),
                        summary = when {
                            hostError.isNotBlank() -> stringResource(errorResource(hostError))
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
internal fun accountLabel(accounts: List<AppAccount>, id: String): String {
    val index = accounts.indexOfFirst { it.id == id }
    val account = accounts.getOrNull(index)
    return account?.name?.takeIf { it.isNotBlank() } ?: account?.confirmedName?.takeIf { it.isNotBlank() }
        ?: stringResource(Res.string.ios_account_fallback, index + 1)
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