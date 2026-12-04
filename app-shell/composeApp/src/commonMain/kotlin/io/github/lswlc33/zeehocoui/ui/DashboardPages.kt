package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Home
import io.github.suqi8.coui.kmp.icon.extended.Settings
import org.jetbrains.compose.resources.stringResource

/** Same three destinations and COUI navigation components as the Android dashboard.
 * Only the page's platform-neutral actions are exposed here; Android services stay in webnext.
 */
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
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val pages = rememberSaveableStateHolder()
    // A system-surface action must show its vehicle confirmation even from another tab.
    LaunchedEffect(pendingControl?.id) { if (pendingControl != null) tab = 0 }
    val navigation: @Composable () -> Unit = {
        FloatingNavigationBar {
            val colors = FloatingNavigationBarDefaults.itemColors()
            FloatingNavigationBarItem(tab == 0, { tab = 0 }, COUIIcons.Home, stringResource(Res.string.ios_home), colors = colors)
            FloatingNavigationBarItem(tab == 1, { tab = 1 }, COUIIcons.Settings, stringResource(Res.string.ios_vehicle_settings), colors = colors)
            FloatingNavigationBarItem(tab == 2, { tab = 2 }, COUIIcons.Contacts, stringResource(Res.string.ios_profile), colors = colors)
        }
    }
    Box(Modifier.fillMaxSize()) {
        pages.SaveableStateProvider(tab) {
            when (tab) {
                0 -> HomePage(repository, state, initialTask, pendingControl, surfaceError, onDismissPending,
                    bottomBar = navigation, onOpen = onOpen, iosDiagnosticsEnabled = iosDiagnosticsEnabled)
                1 -> SettingsPage(repository, state, onBack = null,
                    onCapabilities = { onOpen(AppRoute.Capabilities) }, openCarPlay = openCarPlay,
                    bottomBar = navigation, onVehicles = { onOpen(AppRoute.Vehicles) })
                else -> ProfilePage(state, navigation, onOpen, widgetsAvailable)
            }
        }
    }
}

@Composable
private fun ProfilePage(
    state: AppState,
    navigation: @Composable () -> Unit,
    onOpen: (AppRoute) -> Unit,
    widgetsAvailable: Boolean,
) {
    CouiPage(title = stringResource(Res.string.ios_profile), bottomBar = navigation) {
        item { OperationNotice(state.error, replies = state.responses) }
        item {
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.ios_account_manage),
                    summary = if (state.account == null) stringResource(Res.string.ios_no_account)
                        else accountLabel(state.accounts, state.currentAccountId),
                    onClick = { onOpen(AppRoute.Accounts) }) }
                item { BasicComponent(title = stringResource(Res.string.ios_settings), onClick = { onOpen(AppRoute.Settings) }) }
                if (widgetsAvailable) item { BasicComponent(title = stringResource(Res.string.widget_title),
                    summary = stringResource(Res.string.widget_summary), onClick = { onOpen(AppRoute.SystemSurfaces) }) }
                item { BasicComponent(title = stringResource(Res.string.ios_capabilities), onClick = { onOpen(AppRoute.Capabilities) }) }
            }
        }
    }
}
