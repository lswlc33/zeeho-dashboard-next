package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.home.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import kotlinx.serialization.json.*
import kotlin.time.Clock
import org.jetbrains.compose.resources.stringResource

/** Shared host wiring; preview values never enter repository state or persistent history. */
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
    actions: @Composable RowScope.() -> Unit = {},
    overlays: @Composable () -> Unit = {},
) {
    val task = rememberUiTask()
    val controlTask = rememberUiTask()
    val selectionTask = rememberUiTask()
    val previewMode = couiPreviewMode(state.accountsLoaded, state.accounts.size)
    val readOnlyPreview = previewMode == CouiPreviewMode.FirstRun
    var control by remember { mutableStateOf<AppControlTicket?>(null) }
    var vehiclePicker by remember { mutableStateOf(false) }
    var chargeSheet by remember(state.historyIdentity()) { mutableStateOf(false) }
    var chargeRecords by remember(state.historyIdentity()) { mutableStateOf(false) }
    var primaryMetric by remember(readOnlyPreview) { mutableStateOf(if (readOnlyPreview) "range" else "voltage") }
    val previewStartedAt = remember(readOnlyPreview) { Clock.System.now().toEpochMilliseconds() }
    val displayUpdatedAt = if (readOnlyPreview) previewStartedAt else state.updatedAt.takeIf { it > 0 }
    val updatedClock = displayUpdatedAt?.let { formatHomeLocalDateTime(it, "HH:mm") }
    LaunchedEffect(state.accountEpoch, state.vehicleEpoch) { control = null; vehiclePicker = false }
    val busy = task.busy || state.busy || initialTask.busy
    val currentTicket = (if (readOnlyPreview) null else control ?: pendingControl)?.takeIf { ticket ->
        ticket.accountEpoch == state.accountEpoch && ticket.vehicleEpoch == state.vehicleEpoch &&
            ticket.ownerAccountId == state.selectedVehicleAccountId && ticket.vin == state.selectedVin
    }
    val (pulling, pull) = rememberCouiPullRefresh(busy) {
        if (!readOnlyPreview) task.run { repository.refresh() }
    }
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    val historyHost = LocalHistoryHostPort.current
    val parkingIdentity = state.historyIdentity()
    val parkingSession = parkingSessionPolicy(
        mapVisible = !readOnlyPreview && state.mapVisible,
        identityCurrent = parkingIdentity != null && repository.featureIdentityCurrent(parkingIdentity),
        windowFocused = LocalWindowInfo.current.isWindowFocused,
    )
    val parkingDisplay = parkingSession.display
    val parking = parkingPositionForDisplay(parkingDisplay, home)
    val parkingAddress = rememberParkingAddress(state, parking, historyHost, parkingDisplay, parkingSession.requestsActive)
    val locationText = if (!parkingDisplay) "" else
        parking?.let { point -> parkingAddress.ifBlank {
            stringResource(Res.string.home_dashboard_location_coordinates, parkingCoordinate(point.longitude), parkingCoordinate(point.latitude))
        } } ?: serverAddressForDisplay(true, state.status).orEmpty()
    val locationMeta = parking?.let { position -> listOfNotNull(
        position.reportedAt?.let { stringResource(Res.string.home_dashboard_location_reported_at, it.substringAfterLast(' ')) },
        position.altitudeMeters?.let { stringResource(Res.string.home_dashboard_location_altitude, reading(it)) },
    ).joinToString(" · ").takeIf { it.isNotBlank() } }
    val parkingPreview: (@Composable BoxScope.() -> Unit)? = if (parking != null && parkingIdentity != null && historyHost != null) ({
        historyHost.MapSurface(HistoryMapRequest(parkingIdentity, visible = true, latitude = parking.latitude,
            longitude = parking.longitude, interactive = false, zoom = 18.0), Modifier.fillMaxSize())
        Icon(COUIIcons.Location, null, Modifier.size(26.dp).align(Alignment.Center), tint = COUITheme.colorScheme.primary)
    }) else null
    val battery = state.responses["battery_info"]?.takeIf { it.ok }?.obj()
    val ride = state.responses["ride_home"]?.takeIf { it.ok }?.obj()
    val rideToday = formatHomeLocalDateTime(Clock.System.now().toEpochMilliseconds(), "yyyy-MM-dd")
    LaunchedEffect(state.accountEpoch, state.vehicleEpoch, state.updatedAt, rideToday) {
        if (!readOnlyPreview && state.vehicle != null && state.updatedAt > 0) {
            try { repository.refreshHomeRideMonths(rideToday) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Unavailable months remain missing, never fabricated zeroes. */ }
        }
    }
    val rideSamples = homeRideRequiredMonths(rideToday).flatMap { month ->
        val rows = state.responses[homeRideMonthResponseKey(month)]?.takeIf { it.ok }?.obj()?.get("rideRecordList") as? JsonArray
        rows.orEmpty().filterIsInstance<JsonObject>().map { row ->
            HomeRideDay(row.text("date"), row.number("rideMileage"))
        }
    }
    val display = if (readOnlyPreview) firstRunPreviewDisplay() else homeVehicleDisplay(state)
    val voltage = if (readOnlyPreview) 71.6 else battery?.number("voltage", "bmsVoltage")?.takeIf { it > 0 }
        ?: home?.number("voltage", "bmsVoltage")?.takeIf { it > 0 } ?: display.voltage
    val shownPrimary = if (primaryMetric == "range") {
        if (readOnlyPreview) 76.0 else home?.number("remainingMileage", "remainingRange", "range")
    } else voltage
    val vehicleName = if (readOnlyPreview) stringResource(Res.string.home_dashboard_preview_vehicle)
        else state.vehicle?.name?.ifBlank { null } ?: stringResource(Res.string.ios_no_vehicle)
    val vehicleModel = HomePageModel(
        identity = if (readOnlyPreview) null else state.vehicle?.let {
            HomePageIdentity(state.currentAccountId, it.ownerAccountId, it.vin)
        },
        accountEpoch = state.accountEpoch, vehicleEpoch = state.vehicleEpoch,
        busy = controlTask.busy, readOnly = readOnlyPreview, locationVisible = !readOnlyPreview && state.mapVisible,
        onlineStatus = display.onlineStatus, chargeState = display.chargeState,
        headLock = display.headLock, seatLock = display.seatLock, soc = display.soc,
        primaryMetricTitle = stringResource(if (primaryMetric == "range") Res.string.home_dashboard_range else Res.string.home_dashboard_voltage),
        primaryMetricValue = if (readOnlyPreview) "76" else reading(shownPrimary), primaryMetricUnit = if (shownPrimary == null) "" else if (primaryMetric == "range") "km" else "V",
        primaryMetricHidden = primaryMetric == "hidden", primaryMetricKnown = shownPrimary != null,
        totalMileage = if (readOnlyPreview) "1,286.4 km" else reading(display.mileageKm, " km"),
        syncedAt = updatedClock?.let { stringResource(Res.string.home_dashboard_synced_at, it) }, signal = home?.text("signalLevel", "signal")?.takeIf { it.isNotBlank() },
        todayMileageKm = if (readOnlyPreview) 18.6 else ride?.number("rideMileageDay") ?: home?.number("rideMileageDay", "todayMile", "todayKm"),
        monthMileageKm = if (readOnlyPreview) 186.5 else home?.number("rideMileageMonth", "monthMile", "monthKm"),
        monthRideMinutes = if (readOnlyPreview) 426.0 else home?.number("ridingTimeMonthUnitMinute", "monthMinutes", "rideMinutes") ?: ride?.number("ridingTimeMonthUnitMinute"),
        averageSpeed = if (readOnlyPreview) 26.3 else home?.number("avgVelocityMonth", "avgSpeed"),
        rideDays = if (readOnlyPreview) homeRideDays(emptyList(), rideToday).mapIndexed { index, day ->
            day.copy(mileageKm = listOf(4, 9, 7, 0, 11, 14, 19)[index].toDouble())
        } else homeRideDays(rideSamples, rideToday),
    )
    fun tire(position: Int): HomeTireReading? {
        if (readOnlyPreview) return if (position == 1) HomeTireReading(2.3, 25.0) else HomeTireReading(2.5, 26.0)
        val raw = state.responses["tire_monitor"]?.takeIf { it.ok }?.data
        val rows = if (raw is JsonArray) raw else (raw as? JsonObject)?.let {
            it["realTimeData"] as? JsonArray ?: it["wheels"] as? JsonArray ?: it["tireList"] as? JsonArray
        }
        val row = rows?.filterIsInstance<JsonObject>()?.firstOrNull { it.number("sensorPosition")?.toInt() == position } ?: return null
        return HomeTireReading(row.number("tirePressure", "pressure") ?: return null,
            row.number("tireTemp", "temp", "temperature"), (row.number("warningType") ?: 0.0) >= 1.0)
    }
    val charging = if (!vehicleModel.charging) null else if (readOnlyPreview) HomeChargingModel(
        title = stringResource(Res.string.home_dashboard_preview_eta, formatHomeLocalDateTime(previewStartedAt + 88 * 60_000L, "HH:mm")),
        subtitle = stringResource(Res.string.home_dashboard_charging_duration),
        powerW = 702.0, temperatureC = 30.5, currentA = 9.8,
    ) else rememberBatteryChargeHomeModel(repository, state)
    val dashboard = HomeDashboardModel(
        vehicle = vehicleModel, vehicleName = vehicleName,
        previewNotice = if (readOnlyPreview) stringResource(Res.string.home_dashboard_preview_notice) else null,
        frontTire = tire(1), rearTire = tire(2), charging = charging,
        locationTitle = stringResource(Res.string.home_dashboard_location),
        footer = updatedClock?.let { stringResource(Res.string.home_dashboard_updated_at, it) },
        locationText = locationText, locationMeta = locationMeta,
    )
    fun request(action: String) {
        if (readOnlyPreview || controlTask.busy) return
        val capture = vehicleModel
        val identity = capture.identity ?: return
        controlTask.run {
            val ticket = repository.prepareControlForUser(action)
            val current = repository.state.value
            if (current.currentAccountId == identity.accountId &&
                current.selectedVehicleAccountId == identity.vehicleOwnerAccountId && current.selectedVin == identity.vin &&
                current.accountEpoch == capture.accountEpoch && current.vehicleEpoch == capture.vehicleEpoch) control = ticket
        }
    }
    val lockAction = if (display.headLock?.lowercase() in listOf("1", "true")) "unlock" else "lock"
    val dashboardActions = HomeDashboardActions(
        onPrimaryMetric = if (readOnlyPreview) null else ({ primaryMetric = when (primaryMetric) { "voltage" -> "range"; "range" -> "hidden"; else -> "voltage" } }),
        onHorn = if (readOnlyPreview) null else ({ request("horn") }),
        onLoudHorn = if (readOnlyPreview) null else ({ request("loud") }),
        onLock = if (readOnlyPreview) null else ({ request(lockAction) }),
        onSeat = if (readOnlyPreview) null else ({ request("seat") }),
        onLocation = if (readOnlyPreview) null else ({ if (state.mapVisible) onOpen(AppRoute.BigMap) else task.run { repository.setMapVisible(true) } }),
        onToggleLocation = if (readOnlyPreview) null else ({ task.run { repository.setMapVisible(!state.mapVisible) } }),
        onRide = if (readOnlyPreview) null else ({ onOpen(AppRoute.Ride) }),
        onCharging = if (readOnlyPreview) null else ({ chargeRecords = false; chargeSheet = true }),
        onTire = if (readOnlyPreview) null else ({ onOpen(AppRoute.Tire) }),
    )
    HomeSharedPage(
        title = "", modifier = modifier, topBarStyle = CouiTopBarStyle.Small,
        topBarContainer = { topBar -> Box(Modifier.fillMaxWidth()) {
            topBar()
            if (readOnlyPreview) Box(Modifier.statusBarsPadding().height(56.dp).fillMaxWidth()
                .padding(start = 22.dp, end = 160.dp).align(Alignment.TopStart), contentAlignment = Alignment.CenterStart) {
                Text(vehicleName, style = io.github.suqi8.coui.kmp.theme.COUITheme.textStyles.headlineS, maxLines = 1)
            } else HomeVehicleSelector(vehicleName, enabled = true,
                onClick = { vehiclePicker = true },
                modifier = Modifier.statusBarsPadding().height(56.dp).fillMaxWidth()
                    .padding(start = 22.dp, end = 160.dp).align(Alignment.TopStart))
        } },
        actions = { actions() }, bottomBar = bottomBar,
        refreshing = pulling && !readOnlyPreview, onRefresh = pull.takeUnless { readOnlyPreview },
        overlays = {
            overlays()
            HomeChargePanels(repository, state, chargeSheet && !readOnlyPreview, initialRecords = chargeRecords) { chargeSheet = false }
            CouiBottomSheet(show = vehiclePicker && !readOnlyPreview, title = stringResource(Res.string.ios_vehicles), onDismiss = { vehiclePicker = false }) {
                VehiclePickerContent(state, selectionTask.busy, onSelect = { vehicle ->
                    vehiclePicker = false; control = null
                    if (vehicle.ownerAccountId != state.selectedVehicleAccountId || vehicle.vin != state.selectedVin)
                        selectionTask.run { repository.selectVehicle(vehicle.ownerAccountId, vehicle.vin) }
                }, onRefresh = { task.run { repository.refresh() } })
            }
            CouiOverlayDialog(show = currentTicket != null, title = stringResource(Res.string.ios_control_review),
                summary = stringResource(Res.string.ios_control_review_body, stringResource(controlResource(currentTicket?.action.orEmpty()))),
                onDismissRequest = { control = null; onDismissPending() }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { control = null; onDismissPending() },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm), recommended = true) {
                        val ticket = currentTicket ?: return@DialogButtonBarAction
                        control = null; onDismissPending()
                        controlTask.run { repository.confirmControl(ticket.id) }
                    },
                )
            }
        },
    ) {
        if (!state.accountsLoaded) item(key = "home_loading") {
            EmptyState(title = stringResource(if (busy) Res.string.ios_working else errorResource(state.error)),
                actionText = stringResource(Res.string.ios_retry), onActionClick = { initialTask.run { repository.refresh() } },
                modifier = Modifier.fillMaxWidth().height(260.dp))
        } else if (!readOnlyPreview && state.vehicle == null) item(key = "vehicle_empty") {
            EmptyState(title = stringResource(Res.string.ios_no_vehicle), subtitle = stringResource(Res.string.ios_no_vehicle_hint),
                actionText = stringResource(Res.string.ios_refresh), onActionClick = { task.run { repository.refresh() } },
                modifier = Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 16.dp))
        } else HomeDashboardSections(dashboard, dashboardActions, mapPreview = parkingPreview, heroArt = {
            io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort.current.VehicleArtwork(
                state.historyIdentity(), Modifier.fillMaxSize(),
            ) { fallback -> HomeOriginalVehicleArtwork(fallback, contentDescription = dashboard.vehicleName) }
        }, platform = HomeDashboardPlatformSlots(afterDuo = {
            if (!readOnlyPreview && !vehicleModel.charging && state.vehicle != null) item(key = "last_charge") {
                HomeRecentChargeCard(repository, state, onOpenHistory = { chargeRecords = true; chargeSheet = true })
            }
        }))
        item(key = "vehicle_control_result") {
            state.control?.takeIf { !readOnlyPreview && it.phase in setOf("ACKNOWLEDGED", "FAILED", "OUTCOME_UNKNOWN") }?.let { result ->
                RowsCard { item { BasicComponent(title = stringResource(when {
                    result.phase == "OUTCOME_UNKNOWN" -> Res.string.ios_control_unknown
                    result.accepted -> Res.string.ios_control_accepted
                    else -> Res.string.ios_control_failed
                })) } }
            }
        }
        item(key = "home_error") { OperationNotice(controlTask.error.ifBlank { selectionTask.error.ifBlank { task.error.ifBlank { initialTask.error.ifBlank { state.error.ifBlank { surfaceError } } } } }, replies = state.responses) }
    }
}
