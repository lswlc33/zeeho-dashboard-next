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
import io.github.lswlc33.zeehocoui.resources.*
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
    /** Diagnostics are an explicit destination; the Android dashboard remains the launch page. */
    iosDiagnosticsEnabled: Boolean = false,
) {
    val state by repository.state.collectAsState()
    val surfaceTicket = if (surfaces != null) surfaces.pendingControl.collectAsState().value else null
    val surfaceError = if (surfaces != null) surfaces.state.collectAsState().value.errorCode else ""
    val initialTask = rememberUiTask()
    val stack = rememberAppBackStack()
    val themeStore = rememberCouiThemePreferenceStore()
    val preferences by themeStore.preferences.collectAsState()
    val theme = rememberSharedCouiThemeController(preferences)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun back() { if (stack.size > 1) stack.removeLastOrNull() }
    fun open(route: AppRoute) {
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
    LaunchedEffect(repository) { initialTask.run { repository.load() } }
    LaunchedEffect(surfaceTicket?.id) {
        if (surfaceTicket != null) while (stack.size > 1) stack.removeLastOrNull()
    }
    COUITheme(controller = theme) {
        val unavailable = stringResource(Res.string.shell_action_unavailable)
        val unsupported: (String) -> Unit = { scope.launch { snackbar.showSnackbar(unavailable) }; Unit }
        CompositionLocalProvider(
            LocalCouiBlurEnabled provides true,
            LocalCouiAppFeedback provides snackbar,
            io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled provides true,
            io.github.suqi8.coui.kmp.squircle.LocalSquircleEnabled provides true,
        ) {
            Scaffold(modifier = modifier.fillMaxSize(), snackbarHost = { SnackbarHost(snackbar) }) {
                NavDisplay(backStack = stack, onBack = ::back, modifier = Modifier.fillMaxSize()) {
                    appEntry(AppRoute.Home) {
                        DashboardPage(repository, state, initialTask, surfaceTicket, surfaceError,
                            onDismissPending = { surfaces?.dismissPendingControl() }, onOpen = ::open,
                            openCarPlay = openCarPlay, widgetsAvailable = surfaces != null,
                            iosDiagnosticsEnabled = iosDiagnosticsEnabled, preferences = preferences, onThemeChange = themeStore::update)
                    }
                    for (route in sharedAndroidDestinations) {
                        appRouteEntry(route) { actual ->
                            SharedAndroidRoutePage(actual, repository, state, files, preferences, themeStore::update,
                                surfaces, openCarPlay, iosDiagnosticsEnabled, ::back, ::openPath, unsupported)
                        }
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
    else -> Res.string.ios_horn
}