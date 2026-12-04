package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Settings
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.ui.home.*
import io.github.lswlc33.zeehocoui.platform.PlatformFileExchange
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.nav.core.NavDisplay
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import io.github.lswlc33.zeehocoui.theme.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource



@Composable
public fun ZeehoCouiApp(
    repository: AppRepository,
    files: PlatformFileExchange,
    modifier: Modifier = Modifier,
    surfaces: SystemSurfacesController? = null,
    openCarPlay: ((Boolean, Map<String, String>) -> Unit)? = null,
    /** Only the iOS host enables this route; Home remains the default on every platform. */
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
    fun back() { if (stack.size > 1) stack.removeLastOrNull() }
    fun open(route: AppRoute) { if (stack.lastOrNull() != route) stack.add(route) }
    LaunchedEffect(repository) { initialTask.run { repository.load() } }
    LaunchedEffect(surfaceTicket?.id) {
        if (surfaceTicket != null) {
            // Return to the existing dashboard. Pushing Home again duplicates its NavEntry key.
            while (stack.size > 1) stack.removeLastOrNull()
        }
    }

    COUITheme(controller = theme) {
        Scaffold(modifier = modifier.fillMaxSize()) {
            NavDisplay(backStack = stack, onBack = ::back, modifier = Modifier.fillMaxSize()) {
                appEntry(AppRoute.Home) {
                    DashboardPage(repository, state, initialTask, surfaceTicket, surfaceError,
                        onDismissPending = { surfaces?.dismissPendingControl() },
                        onOpen = ::open, openCarPlay = openCarPlay, widgetsAvailable = surfaces != null,
                        iosDiagnosticsEnabled = iosDiagnosticsEnabled)
                }
                appEntry(AppRoute.Accounts) {
                    AccountsPage(repository, state, files, onBack = ::back, onAdd = { open(AppRoute.AddToken) })
                }
                appEntry(AppRoute.AddToken) { AddTokenPage(repository, onBack = ::back) }
                appEntry(AppRoute.Vehicles) { VehiclesPage(repository, state, onBack = ::back) }
                appEntry(AppRoute.History) { HistoryPage(repository, state, onBack = ::back) }
                appEntry(AppRoute.Settings) {
                    SettingsPage(repository, state, onBack = ::back, onCapabilities = { open(AppRoute.Capabilities) }, onWidgets = surfaces?.let { { open(AppRoute.SystemSurfaces) } },
                        openCarPlay = openCarPlay, onAppearance = { open(AppRoute.Appearance) })
                }
                appEntry(AppRoute.Appearance) {
                    AppearancePage(preferences, themeStore::update, onBack = ::back)
                }
                appEntry(AppRoute.SystemSurfaces) {
                    if (surfaces != null) SystemSurfacesPage(surfaces, state, onBack = ::back)
                    else CapabilitiesPage(onBack = ::back)
                }
                appEntry(AppRoute.Capabilities) { CapabilitiesPage(onBack = ::back) }
                appEntry(AppRoute.IosDiagnostics) {
                    if (iosDiagnosticsEnabled) IosDiagnosticsPage(state, onBack = ::back)
                    else HomePage(repository, state, initialTask, onOpen = ::open)
                }
            }
        }
    }
}

@Composable
internal fun HomePage(
    repository: AppRepository,
    state: AppState,
    initialTask: UiTask,
    pendingControl: AppControlTicket? = null,
    surfaceError: String = "",
    onDismissPending: () -> Unit = {},
    modifier: Modifier = Modifier,
    bottomBar: @Composable () -> Unit = {},
    onOpen: (AppRoute) -> Unit,
    iosDiagnosticsEnabled: Boolean = false,
) {
    val task = rememberUiTask()
    val previewMode = couiPreviewMode(state.accountsLoaded, state.accounts.size)
    val readOnlyPreview = previewMode == CouiPreviewMode.FirstRun
    val display = if (readOnlyPreview) firstRunPreviewDisplay() else homeVehicleDisplay(state)
    var control by remember { mutableStateOf<AppControlTicket?>(null) }
    var vehiclePicker by remember { mutableStateOf(false) }
    LaunchedEffect(state.accountEpoch, state.vehicleEpoch) { control = null; vehiclePicker = false }
    val busy = task.busy || state.busy || initialTask.busy
    val currentTicket = if (readOnlyPreview) null else control ?: pendingControl
    val (pulling, pull) = rememberCouiPullRefresh(busy) {
        if (!readOnlyPreview) task.run { repository.refresh() }
    }
    HomeSharedPage(
        title = "",
        modifier = modifier,
        topBarStyle = CouiTopBarStyle.Small,
        topBarContainer = { topBar ->
            Box {
                topBar()
                HomeVehicleSelector(
                    name = if (readOnlyPreview) stringResource(Res.string.ios_preview_vehicle)
                    else state.vehicle?.name?.ifBlank { null } ?: stringResource(Res.string.ios_no_vehicle),
                    enabled = state.account != null && !busy && !readOnlyPreview,
                    onClick = { vehiclePicker = true },
                    modifier = Modifier.statusBarsPadding().height(56.dp).fillMaxWidth()
                        .padding(start = 20.dp, end = if (iosDiagnosticsEnabled) 120.dp else 72.dp)
                        .align(Alignment.TopStart),
                )
            }
        },
        actions = {
            if (iosDiagnosticsEnabled) {
                IconButton(onClick = { onOpen(AppRoute.IosDiagnostics) }) {
                    Icon(COUIIcons.Info, stringResource(Res.string.ios_diagnostics))
                }
            }
            IconButton(onClick = { onOpen(if (readOnlyPreview) AppRoute.Accounts else AppRoute.Settings) }) {
                Icon(COUIIcons.Settings, stringResource(Res.string.ios_settings))
            }
        },
        bottomBar = bottomBar,
        refreshing = pulling && !readOnlyPreview,
        onRefresh = pull.takeUnless { readOnlyPreview },
        overlays = {
            CouiBottomSheet(show = vehiclePicker && !readOnlyPreview, title = stringResource(Res.string.ios_vehicles), onDismiss = { vehiclePicker = false }) {
                VehiclePickerContent(state, busy,
                    onSelect = { vehicle ->
                        vehiclePicker = false
                        control = null
                        if (vehicle.ownerAccountId != state.selectedVehicleAccountId || vehicle.vin != state.selectedVin) {
                            task.run { repository.selectVehicle(vehicle.ownerAccountId, vehicle.vin) }
                        }
                    },
                    onRefresh = { task.run { repository.refresh() } })
            }
            CouiOverlayDialog(
                show = currentTicket != null,
                title = stringResource(Res.string.ios_control_review),
                summary = stringResource(Res.string.ios_control_review_body, stringResource(controlResource(currentTicket?.action.orEmpty()))),
                onDismissRequest = { control = null; onDismissPending() },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { control = null; onDismissPending() },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm), recommended = true) {
                        val ticket = currentTicket ?: return@DialogButtonBarAction
                        control = null
                        onDismissPending()
                        task.run { repository.confirmControl(ticket.id) }
                    },
                )
            }
        },
    ) {
        item { OperationNotice(task.error.ifBlank { initialTask.error.ifBlank { state.error.ifBlank { surfaceError } } }, replies = state.responses) }
        if (!state.accountsLoaded) {
            item {
                EmptyState(
                    title = stringResource(if (busy) Res.string.ios_working else errorResource(state.error)),
                    actionText = stringResource(Res.string.ios_retry),
                    onActionClick = { initialTask.run { repository.load() } },
                    modifier = Modifier.fillMaxWidth().height(260.dp),
                )
            }
        } else if (readOnlyPreview) {
            item(key = "preview_notice") {
                RowsCard {
                    item { BasicComponent(title = stringResource(Res.string.ios_preview_title), summary = stringResource(Res.string.ios_preview_hint)) }
                }
            }
            item(key = "preview_vehicle_hero") { HomeVehicleHero(firstRunPreviewDisplay()) }
            item(key = "preview_add_account") {
                RowsCard {
                    item { BasicComponent(title = stringResource(Res.string.ios_preview_add_account), onClick = { onOpen(AppRoute.Accounts) }) }
                    item { BasicComponent(title = stringResource(Res.string.ios_preview_settings), onClick = { onOpen(AppRoute.Settings) }) }
                }
            }
        } else if (state.account == null) {
            item {
                EmptyState(
                    title = stringResource(Res.string.ios_no_account),
                    subtitle = stringResource(Res.string.ios_no_account_hint),
                    actionText = stringResource(Res.string.ios_add_account),
                    onActionClick = { onOpen(AppRoute.Accounts) },
                    modifier = Modifier.fillMaxWidth().height(280.dp).padding(horizontal = 16.dp),
                )
            }
        } else {
            if (state.vehicle == null) {
                item {
                    EmptyState(title = stringResource(Res.string.ios_no_vehicle), subtitle = stringResource(Res.string.ios_no_vehicle_hint),
                        actionText = stringResource(Res.string.ios_refresh), onActionClick = { task.run { repository.refresh() } },
                        modifier = Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 16.dp))
                }
            } else {
                item(key = "vehicle_hero") { HomeVehicleHero(display) }
                item(key = "vehicle_controls") {
                    Column {
                        HomeVehicleControls(enabled = !busy, onRequest = { action -> task.run { control = repository.prepareControl(action) } })
                        Text(stringResource(Res.string.parity_horn_long_press), Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
                            style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                    }
                }
                item(key = "vehicle_control_result") {
                    state.control?.takeIf { it.phase in setOf("ACKNOWLEDGED", "FAILED", "OUTCOME_UNKNOWN") }?.let { result ->
                        RowsCard {
                            item { BasicComponent(title = stringResource(when {
                                result.phase == "OUTCOME_UNKNOWN" -> Res.string.ios_control_unknown
                                result.accepted -> Res.string.ios_control_accepted
                                else -> Res.string.ios_control_failed
                            })) }
                        }
                    }
                }
                item(key = "location_observations") {
                    HomeObservationCards(state, enabled = !busy,
                        onToggleLocation = { task.run { repository.setMapVisible(!state.mapVisible) } },
                        onHistory = { onOpen(AppRoute.History) })
                }
                item(key = "ride_statistics") {
                    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
                    val ride = state.responses["ride_home"]?.takeIf { it.ok }?.obj()
                    fun value(obj: kotlinx.serialization.json.JsonObject?, vararg keys: String) = obj?.number(*keys)
                    HomeRideStatisticsCard(
                        HomePageModel(
                            identity = HomePageIdentity(state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin),
                            accountEpoch = state.accountEpoch, vehicleEpoch = state.vehicleEpoch,
                            todayMileageKm = value(ride, "rideMileageDay") ?: value(home, "rideMileageDay", "todayMile", "todayKm"),
                            monthMileageKm = value(home, "rideMileageMonth", "monthMile", "monthKm"),
                            monthRideMinutes = value(home, "ridingTimeMonthUnitMinute", "monthMinutes", "rideMinutes")
                                ?: value(ride, "ridingTimeMonthUnitMinute"),
                            averageSpeed = value(home, "avgVelocityMonth", "avgSpeed"),
                            rideDays = ride?.get("mileages")?.let { raw ->
                                (raw as? kotlinx.serialization.json.JsonArray)?.mapNotNull { item ->
                                    val km = (item as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim()?.toDoubleOrNull()
                                        ?.takeIf { it.isFinite() } ?: return@mapNotNull null
                                    HomeRideDay("", km)
                                }?.takeLast(7).orEmpty()
                            }.orEmpty(),
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp))
                }
                item(key = "home_refresh") {
                    Column {
                        Text(stringResource(Res.string.ios_refresh_hint), Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
                            style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                        LoadingButton(text = stringResource(Res.string.ios_refresh), isLoading = busy,
                            loadingText = stringResource(Res.string.ios_working), enabled = !busy,
                            onClick = { task.run { repository.refresh() } }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                            colors = ButtonDefaults.textButtonColorsPrimary())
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
