package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPage
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.DrivingModeCode
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import io.github.lswlc33.zeehocoui.platform.PlatformFileExchange
import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferences
import io.github.suqi8.coui.kmp.basic.BasicComponent
import org.jetbrains.compose.resources.stringResource

/** Android system routes stay in the shared catalog for Android, but are capability-gated on iOS. */
internal val androidOnlyRouteRoots: Set<String> = (androidSystemRoutes - setOf("widgets", "notifications", "logs")) + androidSystemFeatureRoutes

internal fun sharedAndroidDestinationAvailable(route: AppRoute, capabilities: AppHostCapabilities): Boolean =
    capabilities.allowsRoute(route.path)

/** One registration per route class. Dynamic entries render the actual restored key. */
internal val sharedAndroidDestinations: List<AppRoute> = listOf(
    AppRoute.Accounts,
    AppRoute.AddToken,
    AppRoute.Vehicles,
    AppRoute.History,
    AppRoute.Settings, AppRoute.VehicleSettingsFocus("focus"),
    AppRoute.Appearance,
    AppRoute.SystemSurfaces,
    AppRoute.Capabilities,
    AppRoute.IosDiagnostics,
    AppRoute.Ride,
    AppRoute.Charge,
    AppRoute.Tire,
    AppRoute.Audio,
    AppRoute.AudioMarket,
    AppRoute.SoundApplyLocal,
    AppRoute.Battery,
    AppRoute.BatteryHistory,
    AppRoute.BatteryTelemetryHistory,
    AppRoute.BigMap,
    AppRoute.Location,
    AppRoute.Mall,
    AppRoute.Cast,
    AppRoute.ProjectionMirror,
    AppRoute.ProjectionCarLink,
    AppRoute.ProjectionNavigation,
    AppRoute.ProjectionSettings,
    AppRoute.CarLife,
    AppRoute.CarPlay,
    AppRoute.VehicleLink,
    AppRoute.VehicleLinkSettings,
    AppRoute.NotificationHistory,
    AppRoute.Background,
    AppRoute.Notifications,
    AppRoute.Widgets,
    AppRoute.VehicleShare,
    AppRoute.VehicleNfc,
    AppRoute.Wallpapers,
    AppRoute.WallpaperExperimental,
    AppRoute.Themes,
    AppRoute.ThemeDetail("1", 1),
    AppRoute.HomeWallpaper,
    AppRoute.VehicleModel,
    AppRoute.VehicleModelPaint,
    AppRoute.Logs,
    AppRoute.Cache,
    AppRoute.Automation,
    AppRoute.Tasks,
    AppRoute.AppCenter,
    AppRoute.Ota,
    AppRoute.OtaPush,
    AppRoute.OtaSettings,
    AppRoute.CustomDriveMode,
    AppRoute.Controller,
    AppRoute.ExternalDevices,
    AppRoute.Inductive,
    AppRoute.Gauge,
    AppRoute.Catalog,
    AppRoute.VehicleBind, AppRoute.VehicleDetail("synthetic_owner", "SYNTHETIC_VIN"),
    AppRoute.RideDay("2000-01-01"), AppRoute.RideTrip("2000-01-01", "entry"), AppRoute.RideReplay("2000-01-01", "entry"),
    AppRoute.CustomDriveModeDetail("CUSTOM_M1"),
    AppRoute.SoundApply("1"), AppRoute.Feature("unregistered"),
)

@Composable
internal fun SharedAndroidRoutePage(
    route: AppRoute,
    repository: AppRepository,
    state: AppState,
    files: PlatformFileExchange,
    preferences: CouiThemePreferences,
    onThemeChange: (CouiThemePreferences) -> Unit,
    surfaces: SystemSurfacesController?,
    iosDiagnosticsEnabled: Boolean,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onUnsupported: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentOpen by rememberUpdatedState(onOpen)
    val settingsPort = remember(repository, scope) { repository.vehicleSettingsPort(scope) { currentOpen(it) } }
    val path = route.path
    // Route parameters stay in the path for destination pages; dispatch by the root before either slash or query.
    val root = path.substringBefore('/').substringBefore('?')
    if (!sharedAndroidDestinationAvailable(route, LocalAppHostCapabilities.current)) {
        SharedUnregisteredRoutePage(onBack)
        return
    }
    when {
        root in setOf("accounts", "add_token", "login", "token", "manual_token") ->
            AddTokenPage(repository, onBack, onCapture = { onOpen("capture") }, onUnsupported = onUnsupported)
        root == "account_management" -> AccountsPage(repository, state, files, onBack, { onOpen("accounts") })
        route is AppRoute.VehicleDetail -> VehicleDetailPage(repository, state, route.ownerAccountId, route.vin, onBack)
        root == "vehicle_bind" -> BindVehiclePage(repository, state, onBack)
        root == "vehicles" -> VehiclesPage(repository, state, onBack, onOpen)
        root == "settings" -> VehicleSettingsPage(settingsPort, onBack = onBack, onOpen = onOpen, wsFirmware = usesWsFirmware(state, repository), initialSearchFocus = (route as? AppRoute.VehicleSettingsFocus)?.focus)
        route is AppRoute.CustomDriveModeDetail -> CustomDriveModePage(
            repository, state, onBack,
            initialDetailMode = DrivingModeCode.fromWire(route.mode)?.takeIf { it.custom } ?: DrivingModeCode.CUSTOM_M1,
        )
        root == "custom_drive_mode" -> CustomDriveModePage(repository, state, onBack, onOpenMode = { onOpen("custom_drive_mode/" + it.wire) }, searchFocus = path.substringAfter("?focus=", "").takeIf(String::isNotBlank))
        root == "app_settings" ->
            AndroidSecondaryAppSettingsPage(repository, state, onBack, onOpen, onUnsupported = onUnsupported,
                nativeEntries = { openAfterDismiss -> SharedNativeSettingsEntries(LocalAppHostCapabilities.current.widgets, openAfterDismiss) })
        root in setOf("appearance", "theme") -> AppearancePage(preferences, onThemeChange, onBack, onOpen = onOpen)
        root == "catalog" -> AndroidSecondaryCatalogPage(state, onBack, onOpen)
        root in setOf("history", "battery", "battery_history") -> HistoryPage(repository, state, onBack, onOpen = onOpen)
        root == "notifications" && LocalAppHostCapabilities.current.iosSystemSurfaces && surfaces != null ->
            SystemSurfacesPage(surfaces, state, onBack, notifications = true)
        root == "system_surfaces" || (root == "widgets" && !LocalAppHostCapabilities.current.androidSystem && surfaces?.state?.value?.supported == true) -> {
            if (surfaces != null) SystemSurfacesPage(surfaces, state, onBack)
            else AndroidSystemPage("widgets", state, onBack, onOpen)
        }
        root == "ios_diagnostics" && iosDiagnosticsEnabled -> IosDiagnosticsPage(state, onBack)
        root == "capabilities" -> CapabilitiesPage(onBack)
        root in androidSystemFeatureRoutes -> AndroidSystemFeaturePage(root, state, onBack)
        root in androidSystemRoutes -> AndroidSystemPage(root, state, onBack, onOpen)
        root == "projection_mirror" -> ProjectionWorkspacePage(ProjectionMode.Mirror, state, onBack, { onOpen("projection_settings") })
        root == "projection_car_link" -> ProjectionWorkspacePage(ProjectionMode.CarLink, state, onBack, { onOpen("projection_settings") })
        root == "projection_navigation" -> ProjectionNavigationPage(repository, state, onBack, onOpen)
        root == "projection_settings" -> ProjectionSettingsPage(state, onBack)
        root == "cast" -> ProjectionWorkspacePage(ProjectionMode.Mirror, state, onBack, { onOpen("projection_settings") })
        root == "carlife" || root == "carplay" || root == "vehicle_link" -> {
            if (path.endsWith("/settings")) ProjectionSettingsPage(state, onBack)
            else ProjectionWorkspacePage(ProjectionMode.CarLink, state, onBack, { onOpen("projection_settings") })
        }
        root in AndroidMediaRoutes -> AndroidMediaPage(path, state, repository, onBack, onOpen)
        root in setOf("controller", "external_devices", "inductive", "inductive3", "gauge", "gauge_settings",
            "vehicle_share", "vehicle_nfc", "app_center", "ota", "ota_push", "ota_settings", "tire") ->
            AndroidDevicePage(root, onBack, onOpen, state = state, repository = repository, searchFocus = path.substringAfter("?focus=", "").takeIf(String::isNotBlank))
        root in setOf("ride", "ride_day", "ride_trip", "ride_replay", "charge", "big_map", "location", "battery_telemetry_history") ->
            AndroidRidePage(path, state, onBack, onOpen, repository = repository)
        else -> SharedUnregisteredRoutePage(onBack)
    }
}

/** Only unknown future route ids use this view; known Android destinations have their own tree. */
@Composable
private fun SharedUnregisteredRoutePage(onBack: () -> Unit) {
    CouiPage(title = stringResource(Res.string.shell_feature_title), onBack = onBack) {
        item { RowsCard { item { BasicComponent(title = stringResource(Res.string.shell_feature_unavailable),
            summary = stringResource(Res.string.shell_action_unavailable)) } } }
    }
}
