package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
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
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.stringResource

/** Use the selected local range readout only for its captured account, owner, VIN and epochs. */
internal fun homeRangeKmForHero(readout: BatteryRangeReadout?, identity: AppFeatureIdentity?): Double? {
    if (identity == null || readout == null || readout.identity != identity || !readout.preferences.valid) return null
    return readout.remainingKm?.takeIf { it.isFinite() && it >= 0.0 }
}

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
    val task = rememberUiTask(replies = state.responses)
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
        if (!readOnlyPreview) task.run { repository.refreshForUi() }
    }
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    val historyHost = LocalHistoryHostPort.current
    val parkingIdentity = state.historyIdentity()
    val homeWindowFocused = LocalWindowInfo.current.isWindowFocused
    val currentHomeWindowFocused = rememberUpdatedState(homeWindowFocused)
    val latestHomeState = rememberUpdatedState(state)
    var heroRangeReadout by remember(parkingIdentity) { mutableStateOf<BatteryRangeReadout?>(null) }
    // Window focus gates the read, but does not define the retained range snapshot's identity.
    LaunchedEffect(repository, historyHost, parkingIdentity, state.updatedAt, primaryMetric, readOnlyPreview) {
        snapshotFlow { currentHomeWindowFocused.value }.distinctUntilChanged().collectLatest { focused ->
            val capture = parkingIdentity ?: return@collectLatest
            if (primaryMetric != "range" || readOnlyPreview || !focused || historyHost == null ||
                !repository.featureIdentityCurrent(capture)) return@collectLatest
            val updatedAt = state.updatedAt
            try {
                val read = historyHost.batteryRange(capture)
                currentCoroutineContext().ensureActive()
                val current = repository.state.value
                if (repository.featureIdentityCurrent(capture) && current.historyIdentity() == capture &&
                    current.updatedAt == updatedAt && latestHomeState.value.historyIdentity() == capture &&
                    latestHomeState.value.updatedAt == updatedAt) {
                    heroRangeReadout = read?.takeIf { it.identity == capture }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Missing or insufficient local range remains unknown. */ }
        }
    }
    val parkingSession = parkingSessionPolicy(
        mapVisible = !readOnlyPreview && state.mapVisible,
        identityCurrent = parkingIdentity != null && repository.featureIdentityCurrent(parkingIdentity),
        windowFocused = homeWindowFocused,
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
        if (readOnlyPreview) null else homeRangeKmForHero(heroRangeReadout, parkingIdentity)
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
        primaryMetricValue = reading(shownPrimary), primaryMetricUnit = if (primaryMetric == "range") "km" else if (shownPrimary == null) "" else "V",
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
    val platformSettings = io.github.lswlc33.zeehocoui.platform.LocalVehicleSettingsPlatformPort.current
    val settingsIdentity = remember(state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin, state.accountEpoch, state.vehicleEpoch) {
        io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsIdentity(
            state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin, state.accountEpoch, state.vehicleEpoch,
        )
    }
    val seatSession = remember(platformSettings, settingsIdentity, readOnlyPreview) {
        if (readOnlyPreview || platformSettings == null || state.selectedVin.isBlank()) null
        else platformSettings.open(settingsIdentity, state.vehicle?.raw?.text("vehicleType").orEmpty()) {
            val cur = repository.state.value
            cur.currentAccountId == settingsIdentity.accountId &&
                cur.selectedVehicleAccountId == settingsIdentity.ownerId &&
                cur.selectedVin == settingsIdentity.vin &&
                cur.accountEpoch == settingsIdentity.accountEpoch &&
                cur.vehicleEpoch == settingsIdentity.vehicleEpoch
        }
    }
    DisposableEffect(seatSession) {
        onDispose { seatSession?.close() }
    }
    LaunchedEffect(seatSession, homeWindowFocused) {
        val session = seatSession ?: return@LaunchedEffect
        if (!homeWindowFocused) return@LaunchedEffect
        try { session.refresh() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
    }
    val seatSnapshot = seatSession?.state?.collectAsState()?.value
    val seatVisibilityKey = if (readOnlyPreview || seatSnapshot == null) "off"
        else seatSnapshot.local["local-seat-visibility"].orEmpty()
    val seatVisibility = io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy.SeatVisibility.fromKey(seatVisibilityKey)
    val dashboard = HomeDashboardModel(
        vehicle = vehicleModel, vehicleName = vehicleName,
        hideSeatStatus = seatVisibility.hidesStatus,
        hideSeatAction = seatVisibility.hidesOpenAction,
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
    val latestArtActive = rememberUpdatedState(homeWindowFocused && !readOnlyPreview &&
        parkingIdentity != null && repository.featureIdentityCurrent(parkingIdentity))
    val latestArtBusy = rememberUpdatedState(busy || selectionTask.busy || controlTask.busy)
    val latestArtReadOnly = rememberUpdatedState(readOnlyPreview)
    val haptic = rememberCouiHaptic()
    val homeArtGestureIdentity = listOf(parkingIdentity, state.accountEpoch, state.vehicleEpoch)
    val openGaugeFromArt: (() -> Unit)? = if (latestArtActive.value && !latestArtBusy.value && state.vehicle != null) {
        {
            val current = repository.state.value
            if (homeGaugeArtDoubleTapAllowed(
                    isDoubleTap = true, capturedIdentity = parkingIdentity, currentIdentity = current.historyIdentity(),
                    active = latestArtActive.value, busy = latestArtBusy.value, currentBusy = current.busy,
                    demo = couiPreviewMode(current.accountsLoaded, current.accounts.size) == CouiPreviewMode.FirstRun, readOnly = latestArtReadOnly.value,
                )) {
                haptic(CouiHapticEffect.Switch)
                onOpen(AppRoute.Gauge)
            }
        }
    } else null
    var topBarActionsWidthPx by remember { mutableIntStateOf(0) }
    var topBarActionsHeightPx by remember { mutableIntStateOf(0) }
    var topBarActionsLeftPx by remember { mutableIntStateOf(0) }
    var topBarActionsTopPx by remember { mutableIntStateOf(0) }
    var topBarLeftPx by remember { mutableIntStateOf(0) }
    var topBarTopPx by remember { mutableIntStateOf(0) }
    var topBarActionsMeasured by remember { mutableStateOf(false) }
    val startupUpdate = rememberHomeStartupUpdate(homeWindowFocused)
    HomeSharedPage(
        title = "", modifier = modifier, topBarStyle = CouiTopBarStyle.Small,
        topBarContainer = { topBar -> BoxWithConstraints(Modifier.fillMaxWidth().onGloballyPositioned { coordinates ->
            val origin = coordinates.positionInRoot()
            topBarLeftPx = origin.x.roundToInt()
            topBarTopPx = origin.y.roundToInt()
        }) {
            topBar()
            val density = LocalDensity.current
            val startInsetPx = with(density) { 22.dp.roundToPx() }
            val actionGapPx = with(density) { 16.dp.roundToPx() }
            val availableWidthPx = with(density) { maxWidth.roundToPx() }
            val actionReservedWidthPx = maxOf(topBarActionsWidthPx,
                availableWidthPx - (topBarActionsLeftPx - topBarLeftPx))
            val titleContentWidthPx = if (topBarActionsMeasured) homeVehicleHeaderTitleWidthPx(
                availableWidthPx = availableWidthPx,
                windowWidthPx = LocalWindowInfo.current.containerSize.width,
                actionWidthPx = actionReservedWidthPx,
                startInsetPx = startInsetPx,
                actionGapPx = actionGapPx,
            ) else 0
            val titleWidth = with(density) { (titleContentWidthPx + startInsetPx).toDp() }
            val titleHeight = with(density) { topBarActionsHeightPx.toDp() }
            // Match-parent overlay cannot increase bar height; its title follows the action row's real position.
            Box(Modifier.matchParentSize()) {
                if (topBarActionsMeasured && titleContentWidthPx >= with(density) { 24.dp.roundToPx() }) {
                    val titleModifier = Modifier.offset {
                        IntOffset(0, (topBarActionsTopPx - topBarTopPx).coerceAtLeast(0))
                    }.height(titleHeight).widthIn(max = titleWidth).padding(start = 22.dp)
                    if (readOnlyPreview) Box(titleModifier, contentAlignment = Alignment.CenterStart) {
                        Text(vehicleName, style = COUITheme.textStyles.headlineS, maxLines = 1,
                            softWrap = false, overflow = TextOverflow.Ellipsis)
                    } else HomeVehicleSelector(vehicleName, enabled = true,
                        onClick = { vehiclePicker = true }, modifier = titleModifier)
                }
            }
        } },
        actions = {
            Row(Modifier.onSizeChanged { size ->
                topBarActionsWidthPx = size.width
                topBarActionsHeightPx = size.height
            }.onGloballyPositioned { coordinates ->
                val origin = coordinates.positionInRoot()
                topBarActionsLeftPx = origin.x.roundToInt()
                topBarActionsTopPx = origin.y.roundToInt()
                topBarActionsMeasured = true
            }, verticalAlignment = Alignment.CenterVertically) { actions() }
        }, bottomBar = bottomBar,
        refreshing = pulling && !readOnlyPreview, onRefresh = pull.takeUnless { readOnlyPreview },
        overlays = {
            overlays()
            HomeChargePanels(repository, state, chargeSheet && !readOnlyPreview, initialRecords = chargeRecords) { chargeSheet = false }
            CouiBottomSheet(show = vehiclePicker && !readOnlyPreview, title = stringResource(Res.string.ios_vehicles), onDismiss = { vehiclePicker = false }) {
                VehiclePickerContent(state, selectionTask.busy, onSelect = { vehicle ->
                    vehiclePicker = false; control = null
                    if (vehicle.ownerAccountId != state.selectedVehicleAccountId || vehicle.vin != state.selectedVin)
                        selectionTask.run { repository.selectVehicle(vehicle.ownerAccountId, vehicle.vin) }
                }, onRefresh = { task.run { repository.refreshForUi() } })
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
        item(key = "home_startup_update_banner") {
            HomeStartupUpdateBanner(
                state = startupUpdate,
                onDismiss = { version -> startupUpdate.dismissedVersion = version },
            )
        }
        if (!state.accountsLoaded) {
            if (!busy && state.error.isNotBlank()) item(key = "home_loading_error") {
                EmptyState(title = stringResource(errorResource(state.error)),
                    actionText = stringResource(Res.string.ios_retry), onActionClick = { initialTask.run { repository.refreshForUi() } },
                    modifier = Modifier.fillMaxWidth().height(260.dp))
            } else item(key = "home_loading_skeleton") {
                HomeLoadingSkeleton()
            }
        } else if (!readOnlyPreview && state.vehicle == null) item(key = "vehicle_empty") {
            EmptyState(title = stringResource(Res.string.ios_no_vehicle), subtitle = stringResource(Res.string.ios_no_vehicle_hint),
                actionText = stringResource(Res.string.ios_refresh), onActionClick = { task.run { repository.refreshForUi() } },
                modifier = Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 16.dp))
        } else HomeDashboardSections(dashboard, dashboardActions, mapPreview = parkingPreview, heroArt = {
            io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort.current.VehicleArtwork(
                parkingIdentity, Modifier.fillMaxSize(), onDoubleTap = openGaugeFromArt,
            ) { fallback -> HomeOriginalVehicleArtwork(
                fallback.homeArtworkDoubleTap(homeArtGestureIdentity, openGaugeFromArt), contentDescription = dashboard.vehicleName) }
        }, platform = HomeDashboardPlatformSlots(afterDuo = {
            if (!readOnlyPreview && !vehicleModel.charging && state.vehicle != null) item(key = "last_charge") {
                HomeRecentChargeCard(repository, state, onOpenHistory = { chargeRecords = true; chargeSheet = true })
            }
        }))
        if (state.control?.phase == "OUTCOME_UNKNOWN" && !readOnlyPreview) item(key = "vehicle_control_result") {
            RowsCard { item { BasicComponent(title = stringResource(Res.string.ios_control_unknown)) } }
        }
    }
}

@Composable
private fun HomeLoadingSkeleton() {
    val transition = rememberInfiniteTransition(label = "home_skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.20f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "home_skeleton_alpha",
    )
    val shimmer = COUITheme.colorScheme.labelTertiary.copy(alpha = alpha)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Vehicle hero stage placeholder
        Card(Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(92.dp).height(18.dp).clip(RoundedCornerShape(9.dp)).background(shimmer))
                    Box(Modifier.width(68.dp).height(24.dp).clip(RoundedCornerShape(12.dp)).background(shimmer))
                }
                Box(Modifier.fillMaxWidth(0.72f).height(124.dp).clip(RoundedCornerShape(20.dp)).background(shimmer))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.width(64.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(shimmer))
                    Box(Modifier.width(64.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(shimmer))
                    Box(Modifier.width(64.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(shimmer))
                }
            }
        }
        // Quick control action row placeholder
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(3) {
                Card(Modifier.weight(1f), cornerRadius = 16.dp) {
                    Box(Modifier.fillMaxWidth().height(54.dp).padding(14.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxWidth(0.65f).height(14.dp).clip(RoundedCornerShape(7.dp)).background(shimmer))
                    }
                }
            }
        }
        // Dual status cards placeholder
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(2) {
                Card(Modifier.weight(1f), cornerRadius = 18.dp) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.width(56.dp).height(12.dp).clip(RoundedCornerShape(6.dp)).background(shimmer))
                        Box(Modifier.width(88.dp).height(22.dp).clip(RoundedCornerShape(8.dp)).background(shimmer))
                        Box(Modifier.fillMaxWidth(0.8f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(shimmer))
                    }
                }
            }
        }
        // Location / recent card placeholder
        Card(Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.width(72.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(shimmer))
                Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(12.dp)).background(shimmer))
            }
        }
    }
}
