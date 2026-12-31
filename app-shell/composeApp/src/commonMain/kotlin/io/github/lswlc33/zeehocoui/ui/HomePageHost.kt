package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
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
import io.github.lswlc33.zeehocoui.platform.DeviceExternalSnapshot
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalDeviceHostPort
import io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.home.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import kotlin.time.Clock

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import org.jetbrains.compose.resources.stringResource

/** Debug host only. Time the draw of the actual page, including the skeleton when present. */
public val LocalStartupTiming = staticCompositionLocalOf<StartupTiming?> { null }

/** Use the selected local range readout only for its captured account, owner, VIN and epochs. */
internal fun homeRangeKmForHero(readout: BatteryRangeReadout?, identity: AppFeatureIdentity?): Double? {
    if (identity == null || readout == null || readout.identity != identity || !readout.preferences.valid) return null
    return readout.remainingKm?.takeIf { it.isFinite() && it >= 0.0 }
}

/** Empty, retained or unrelated replies can advance updatedAt without putting data on the dashboard. */
internal fun AppState.externalHomeReady(identity: AppFeatureIdentity): Boolean {
    if (!accountsLoaded || busy || vehicleListRefreshing || updatedAt <= 0 || !androidDeviceIdentityAvailable(this, identity)) return false
    val selected = vehicle ?: return false
    if (selected.retained || selected.stale || identity.accountId in failedAccountIds || identity.ownerAccountId in failedAccountIds) return false
    val home = responses["vehicle_home"]?.takeIf { it.live }?.obj()
    val battery = responses["battery_info"]?.takeIf { it.live }?.obj()
    if (home == null && battery == null) return false
    if (!home?.text("onlineStatus", "chargeState", "headLock", "headLockState", "seatLockState", "seatLock",
            "signalLevel", "signal").isNullOrBlank()) return true
    if (home?.number("voltage", "bmsVoltage")?.let { it > 0 && it <= 300 } == true ||
        battery?.number("voltage", "bmsVoltage")?.let { it > 0 && it <= 300 } == true) return true
    // SOC, mileage and nested-pack voltage reach the hero only through the normalized status.
    val displayed = status?.takeUnless { it.stale } ?: return false
    val pack = (battery?.get("batteryInfoList") as? JsonArray)?.firstOrNull() as? JsonObject
    return (displayed.mileageKm != null && home?.number("totalRideMile", "totalMileage", "mileage") == displayed.mileageKm) ||
        (displayed.voltage != null && pack?.number("voltage") == displayed.voltage) ||
        (displayed.soc != null && displayed.soc in listOf(home?.number("bmssoc"), battery?.number("bmssoc", "soc"), pack?.number("soc")))
}

@Composable
private fun rememberHomeExternal(
    repository: AppRepository, state: AppState, identity: AppFeatureIdentity?, active: Boolean, initialTask: UiTask,
): State<DeviceExternalSnapshot>? {
    val port = LocalDeviceHostPort.current ?: return null
    if (identity == null || !androidDeviceIdentityAvailable(state, identity)) return null
    val vehicle = state.vehicle ?: return null
    if (vehicle.stale || vehicle.retained || identity.accountId in state.failedAccountIds || identity.ownerAccountId in state.failedAccountIds) return null
    val ready = active && !initialTask.busy && state.externalHomeReady(identity)
    val latestReady by rememberUpdatedState(ready)
    val account = state.account
    val owner = state.accounts.firstOrNull { it.id == identity.ownerAccountId }
    val subscription = remember(port, identity, account, owner) { mutableStateOf<StateFlow<DeviceExternalSnapshot>?>(null) }
    var feed by subscription
    LaunchedEffect(subscription, ready) {
        if (!ready || feed != null) return@LaunchedEffect
        // Frame callbacks run before drawing. Cross a full frame with the real dashboard composed.
        withFrameNanos { }
        withFrameNanos { }
        val current = repository.state.value
        if (latestReady && !initialTask.busy && repository.featureIdentityCurrent(identity) && current.account == account &&
            current.accounts.firstOrNull { it.id == identity.ownerAccountId } == owner && current.externalHomeReady(identity)) {
            feed = port.homeExternal(identity)
        }
    }
    // Collection belongs to this page. BLE belongs to the host so navigation cannot restart it.
    return key(feed) { feed?.collectAsState() }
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
    vehicleRequestId: String?,
    consumeLiveCharge: () -> Boolean,
    pageActive: Boolean = true,
    onFirmwareChanged: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    overlays: @Composable () -> Unit = {},
) {
    val task = rememberUiTask(replies = state.responses)
    // Only a confirmed command in flight gates quick controls. Loading/refresh never touch it.
    val controlTask = rememberUiTask()
    // Preparing a review ticket is local and unsent; a newer control tap supersedes it.
    val prepareTask = rememberUiTask()
    val selectionTask = rememberUiTask()
    val previewMode = couiPreviewMode(state.accountsLoaded, state.accounts.size)
    val readOnlyPreview = previewMode == CouiPreviewMode.FirstRun
    var control by remember { mutableStateOf<AppControlTicket?>(null) }
    var vehiclePicker by remember { mutableStateOf(false) }
    var chargeSheet by remember(state.historyIdentity()) { mutableStateOf(false) }
    var chargeRecords by remember(state.historyIdentity()) { mutableStateOf(false) }
    var staleDataSheet by remember(state.historyIdentity()) { mutableStateOf(false) }
    var primaryMetric by remember(readOnlyPreview) { mutableStateOf(if (readOnlyPreview) "range" else "voltage") }
    val previewStartedAt = remember(readOnlyPreview) { Clock.System.now().toEpochMilliseconds() }
    val displayUpdatedAt = if (readOnlyPreview) previewStartedAt else state.updatedAt.takeIf { it > 0 }
    val updatedClock = displayUpdatedAt?.let { formatHomeLocalDateTime(it, "HH:mm") }
    LaunchedEffect(state.accountEpoch, state.vehicleEpoch) { prepareTask.cancel(); control = null; vehiclePicker = false }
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
    val nearbyRssi = LocalSystemHostPort.current.nearbyVehicleRssi(
        parkingIdentity,
        hidden = !readOnlyPreview && !state.mapVisible && pageActive && homeWindowFocused,
    )
    var nowMs by remember { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(homeWindowFocused, pageActive, readOnlyPreview) {
        if (!homeWindowFocused || !pageActive || readOnlyPreview) return@LaunchedEffect
        while (true) {
            nowMs = Clock.System.now().toEpochMilliseconds()
            delay(60_000L)
        }
    }
    val external = rememberHomeExternal(repository, state, parkingIdentity,
        active = pageActive && homeWindowFocused && !readOnlyPreview && !busy && !selectionTask.busy,
        initialTask = initialTask)
    // Only insert/remove the list item here. Read high-frequency metrics inside the visible card.
    val showExternal by remember(external) { derivedStateOf { external?.value?.hasHomeTelemetry == true } }
    val currentHomeWindowFocused = rememberUpdatedState(homeWindowFocused)
    val latestHomeState = rememberUpdatedState(state)
    var batterySettings by remember(parkingIdentity) { mutableStateOf(false) }
    var batteryRevision by remember(parkingIdentity) { mutableIntStateOf(0) }
    var heroRangeReadout by remember(parkingIdentity) { mutableStateOf<BatteryRangeReadout?>(null) }
    // Window focus gates the read, but does not define the retained range snapshot's identity.
    LaunchedEffect(repository, historyHost, parkingIdentity, state.updatedAt, primaryMetric, readOnlyPreview, batteryRevision) {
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
    val cardVisit = remember(repository, parkingIdentity, parkingDisplay) {
        if (parkingDisplay && parkingIdentity != null) repository.homeParkingVisit(parkingIdentity) else null
    }
    val parkingAddress = rememberParkingAddress(state, parking, historyHost, parkingDisplay, parkingSession.requestsActive, cardVisit)
    val nearbyText = if (nearbyRssi != null && !readOnlyPreview && parkingIdentity != null &&
        !state.mapVisible && pageActive && homeWindowFocused) {
        stringResource(Res.string.home_dashboard_nearby_present, nearbyRssi)
    } else null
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
            longitude = parking.longitude, interactive = false, zoom = 18.0, parkingVisit = cardVisit), Modifier.fillMaxSize())
        Icon(COUIIcons.Location, null, Modifier.size(26.dp).align(Alignment.Center), tint = COUITheme.colorScheme.primary)
    }) else null
    val battery = state.responses["battery_info"]?.takeIf { it.ok }?.obj()
    val ride = state.responses["ride_home"]?.takeIf { it.ok }?.obj()
    val rideToday = formatHomeLocalDateTime(Clock.System.now().toEpochMilliseconds(), "yyyy-MM-dd")
    // A cached time, then the home and battery responses, may all arrive during one refresh.
    // Request the chart once the core data is on screen. Silent updates retain the month cache.
    val rideRefreshAt = state.updatedAt.takeIf { it > 0 && !state.busy && !state.vehicleListRefreshing &&
        state.vehicle != null && !readOnlyPreview && pageActive && state.status?.stale == false }
    LaunchedEffect(state.accountEpoch, state.vehicleEpoch, rideRefreshAt, rideToday) {
        if (rideRefreshAt != null) {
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
    val vehicleName = when {
        readOnlyPreview -> stringResource(Res.string.home_dashboard_preview_vehicle)
        !state.accountsLoaded -> stringResource(Res.string.ios_app_name)
        else -> state.vehicle?.name?.ifBlank { null } ?: stringResource(Res.string.ios_no_vehicle)
    }
    val vehicleModel = HomePageModel(
        identity = if (readOnlyPreview) null else state.vehicle?.let {
            HomePageIdentity(state.currentAccountId, it.ownerAccountId, it.vin)
        },
        accountEpoch = state.accountEpoch, vehicleEpoch = state.vehicleEpoch,
        // Only a real command awaiting dispatch/readback sets busy; loading or refresh cannot disable controls.
        busy = controlTask.busy, readOnly = readOnlyPreview, locationVisible = !readOnlyPreview && state.mapVisible,
        onlineStatus = display.onlineStatus, chargeState = display.chargeState,
        headLock = display.headLock, seatLock = display.seatLock, soc = display.soc,
        primaryMetricTitle = stringResource(if (primaryMetric == "range") Res.string.home_dashboard_range else Res.string.home_dashboard_voltage),
        primaryMetricValue = reading(shownPrimary), primaryMetricUnit = if (primaryMetric == "range") "km" else if (shownPrimary == null) "" else "V",
        primaryMetricHidden = primaryMetric == "hidden", primaryMetricKnown = shownPrimary != null,
        totalMileage = if (readOnlyPreview) "1,286.4 km" else reading(display.mileageKm, " km"),
        syncedAt = if (!readOnlyPreview && parkingIdentity != null && initialTask.busy && state.busy &&
            state.responses["vehicle_home"]?.live != true && state.responses["battery_info"]?.live != true) {
            stringResource(Res.string.home_dashboard_syncing)
        } else updatedClock?.let { stringResource(Res.string.home_dashboard_synced_at, it) }, signal = home?.text("signalLevel", "signal")?.takeIf { it.isNotBlank() },
        todayMileageKm = if (readOnlyPreview) 18.6 else ride?.number("rideMileageDay") ?: home?.number("rideMileageDay", "todayMile", "todayKm"),
        monthMileageKm = if (readOnlyPreview) 186.5 else home?.number("rideMileageMonth", "monthMile", "monthKm"),
        monthRideMinutes = if (readOnlyPreview) 426.0 else home?.number("ridingTimeMonthUnitMinute", "monthMinutes", "rideMinutes") ?: ride?.number("ridingTimeMonthUnitMinute"),
        averageSpeed = if (readOnlyPreview) 26.3 else home?.number("avgVelocityMonth", "avgSpeed"),
        rideDays = if (readOnlyPreview) homeRideDays(emptyList(), rideToday).mapIndexed { index, day ->
            day.copy(mileageKm = listOf(4, 9, 7, 0, 11, 14, 19)[index].toDouble())
        } else homeRideDays(rideSamples, rideToday),
    )
    val tireReply = state.responses["tire_monitor"]
    val tires = remember(parkingIdentity, tireReply, nowMs, readOnlyPreview) {
        when {
            readOnlyPreview -> HomeTires(HomeTireReading(2.3, 25.0), HomeTireReading(2.5, 26.0))
            parkingIdentity == null -> HomeTires()
            else -> homeTires(tireReply, parkingIdentity.vin, Clock.System.now().toEpochMilliseconds())
        }
    }
    var tireQueue by remember(parkingIdentity) { mutableStateOf(HomeNoticeQueue()) }
    val notices = remember(tireQueue, tires.warnings) { tireQueue.observe(tires.warnings) }
    if (notices != tireQueue) SideEffect { tireQueue = notices }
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
    val lastVehicleDataAt = state.status?.observedAt?.takeIf { it > 0 } ?: state.updatedAt.takeIf { it > 0 }
    val retainedCloudData = listOf("vehicle_home", "battery_info").any { key ->
        state.responses[key]?.let { it.retained || it.stale } == true
    }
    // Fifteen minutes is the home page freshness policy for cloud vehicle data.
    val staleData = !readOnlyPreview && state.vehicle != null &&
        (state.status?.stale == true || retainedCloudData ||
            (lastVehicleDataAt != null && nowMs - lastVehicleDataAt >= HOME_DATA_STALE_AFTER_MS))
    val staleDataLabel = if (staleData) stringResource(Res.string.home_dashboard_data_stale_label) else null
    val capabilities = LocalAppHostCapabilities.current
    val tip = remember(capabilities) { homeDashboardTip(capabilities) }
    val footerTitle = listOfNotNull(
        LocalSystemHostPort.current.appVersionLabel,
        updatedClock?.let { stringResource(Res.string.home_dashboard_updated_at, it) },
    ).joinToString(" · ")
    val dashboard = HomeDashboardModel(
        vehicle = vehicleModel, vehicleName = vehicleName,
        hideSeatStatus = seatVisibility.hidesStatus,
        hideSeatAction = seatVisibility.hidesOpenAction,
        previewNotice = if (readOnlyPreview) stringResource(Res.string.home_dashboard_preview_notice) else null,
        anomalyLabel = staleDataLabel,
        frontTire = tires.front, rearTire = tires.rear, charging = charging,
        locationTitle = stringResource(Res.string.home_dashboard_location),
        footer = footerTitle + "\n\n" + stringResource(Res.string.home_dashboard_tip, stringResource(tip)),
        locationText = nearbyText ?: locationText, locationMeta = locationMeta,
        nearbyPresent = nearbyText != null,
    )
    fun request(action: String) {
        if (readOnlyPreview || controlTask.busy) return
        val capture = vehicleModel
        val identity = capture.identity ?: return
        // A newer click replaces an older unsent preparation. No write is sent before the
        // confirmation dialog, so cancelling preparation cannot leave a vehicle command half-sent.
        prepareTask.cancel()
        prepareTask.run {
            val ticket = repository.prepareControlForUser(action)
            currentCoroutineContext().ensureActive()
            val current = repository.state.value
            if (current.currentAccountId == identity.accountId &&
                current.selectedVehicleAccountId == identity.vehicleOwnerAccountId && current.selectedVin == identity.vin &&
                current.accountEpoch == capture.accountEpoch && current.vehicleEpoch == capture.vehicleEpoch) control = ticket
        }
    }
    val lockAction = if (display.headLock?.lowercase() in listOf("1", "true")) "unlock" else "lock"
    val shortcutIdentity = parkingIdentity?.takeIf {
        pageActive && homeWindowFocused && vehicleModel.canInteract && !selectionTask.busy && !vehiclePicker &&
            !batterySettings && !chargeSheet && currentTicket == null && repository.featureIdentityCurrent(it)
    }
    val latestShortcut = rememberUpdatedState(shortcutIdentity)
    val recentRide = key(shortcutIdentity) { rememberUiTask() }
    val feedback = LocalCouiAppFeedback.current
    val noRecentRide = stringResource(Res.string.home_shared_no_recent_ride)
    fun shortcutCurrent(capture: AppFeatureIdentity) =
        latestShortcut.value == capture && repository.featureIdentityCurrent(capture)
    fun shortcut(action: (AppFeatureIdentity) -> Unit): (() -> Unit)? {
        val capture = shortcutIdentity ?: return null
        return { if (shortcutCurrent(capture)) action(capture) }
    }
    val openParking = shortcut {
        recentRide.cancel()
        onOpen(AppRoute.BigMap)
    }
    val dashboardActions = HomeDashboardActions(
        onPrimaryMetric = if (readOnlyPreview) null else ({ primaryMetric = when (primaryMetric) { "voltage" -> "range"; "range" -> "hidden"; else -> "voltage" } }),
        onBatterySettings = if (historyHost == null) null else shortcut { batterySettings = true },
        onHorn = if (readOnlyPreview) null else ({ request("horn") }),
        onLoudHorn = if (readOnlyPreview) null else ({ request("loud") }),
        onLock = if (readOnlyPreview) null else ({ request(lockAction) }),
        onSeat = if (readOnlyPreview) null else ({ request("seat") }),
        onLocation = openParking,
        onParkingDetail = openParking,
        onToggleLocation = if (readOnlyPreview) null else ({ task.run { repository.setMapVisible(!state.mapVisible) } }),
        onRide = if (readOnlyPreview) null else ({ recentRide.cancel(); onOpen(AppRoute.Ride) }),
        onLatestRide = shortcut { capture ->
            recentRide.run {
                val trip = latestHomeRide(state, capture, androidRideToday(state), { shortcutCurrent(capture) }) { owner, endpoint, params ->
                    repository.callFeature(owner, endpoint, params)
                }
                if (!shortcutCurrent(capture)) return@run
                if (trip == null) {
                    feedback?.showSnackbar(noRecentRide)
                    return@run
                }
                onOpen(AppRoute.RideTrip(trip.first, androidRideEncode(trip.second)))
            }
        },
        onCharging = if (readOnlyPreview) null else ({ chargeRecords = false; chargeSheet = true }),
        onTire = if (readOnlyPreview) null else ({ onOpen(AppRoute.Tire) }),
        onAnomaly = if (staleData) ({ staleDataSheet = true }) else null,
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
    val startup = LocalStartupTiming.current
    val homeModifier = if (startup == null || !pageActive) modifier else {
        val actual = !readOnlyPreview && state.accountsLoaded && state.vehicle != null
        val liveHome = actual && state.responses["vehicle_home"]?.live == true
        val liveBattery = actual && state.responses["battery_info"]?.live == true
        val cached = actual && state.status?.stale == true
        modifier.drawWithContent {
            drawContent()
            startup.mark(StartupTiming.Stage.FIRST_DRAW)
            if (cached) startup.mark(StartupTiming.Stage.CACHE_DRAW)
            if (liveHome || liveBattery) startup.mark(StartupTiming.Stage.LIVE_DRAW)
            if (liveHome && liveBattery) startup.mark(StartupTiming.Stage.COMPLETE_DRAW)
        }
    }
    val preferences = LocalCouiThemePreferences.current
    val updatePreferences = LocalCouiThemePreferencesUpdater.current
    val order = remember(preferences.homeLayout) { homeOrder(preferences.homeLayout) }
    val vehicleKey = vehicleModeKey(repository, state.selectedVin)
    val wsKeys = preferences.wsVehicles.split(',').filter(String::isNotEmpty).toSet()
    val ws = vehicleKey in wsKeys
    var editing by remember(state.accountEpoch, state.vehicleEpoch) { mutableStateOf(false) }
    var modeChanged by remember(vehicleKey) { mutableStateOf(false) }
    LaunchedEffect(vehicleRequestId, pageActive) {
        if (vehicleRequestId == null || !pageActive || !consumeLiveCharge()) return@LaunchedEffect
        editing = false
        batterySettings = false
        staleDataSheet = false
        vehiclePicker = false
        prepareTask.cancel()
        control = null
        chargeRecords = false
        chargeSheet = true
    }
    HomeSharedPage(
        title = "", modifier = homeModifier, topBarStyle = CouiTopBarStyle.Small,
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
            CouiBottomSheet(
                show = staleDataSheet && staleData,
                title = stringResource(Res.string.home_dashboard_data_stale_title),
                onDismiss = { staleDataSheet = false },
            ) {
                Text(
                    stringResource(
                        Res.string.home_dashboard_data_stale_detail,
                        updatedClock ?: stringResource(Res.string.home_dashboard_data_time_unknown),
                    ),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    color = COUITheme.colorScheme.labelSecondary,
                )
                BasicComponent(
                    title = stringResource(Res.string.home_dashboard_data_stale_refresh),
                    enabled = !busy,
                    onClick = {
                        staleDataSheet = false
                        task.run { repository.refreshForUi() }
                    },
                )
            }
            HomeChargePanels(repository, state, chargeSheet && !readOnlyPreview, initialRecords = chargeRecords) { chargeSheet = false }
            HomeBatterySettings(batterySettings && !readOnlyPreview, state, repository, historyHost,
                onDismiss = { batterySettings = false }, onSaved = { batteryRevision++ })
            HomeEditor(editing, order, { editing = false }) {
                updatePreferences(preferences.copy(homeLayout = it.joinToString(",")))
            }
            CouiBottomSheet(show = vehiclePicker && !readOnlyPreview, title = stringResource(Res.string.ios_vehicles),
                onDismiss = { vehiclePicker = false },
                onDismissFinished = {
                    if (modeChanged) {
                        modeChanged = false
                        onFirmwareChanged()
                    }
                },
                // Match the compact vehicle picker toolbar: refresh left, add (+) right.
                startAction = {
                    IconButton(
                        enabled = !busy && !selectionTask.busy && !state.vehicleListRefreshing,
                        onClick = { task.run { repository.refreshForUi() } },
                    ) {
                        Icon(COUIIcons.Refresh, stringResource(Res.string.ios_refresh), Modifier.size(24.dp))
                    }
                },
                endAction = {
                    IconButton(
                        enabled = state.account != null && !busy && !selectionTask.busy,
                        onClick = { vehiclePicker = false; onOpen(AppRoute.VehicleBind) },
                    ) {
                        Icon(COUIIcons.Add, stringResource(Res.string.vman_add_vehicle), Modifier.size(24.dp))
                    }
                }) {
                if (vehicleKey != null && state.vehicle != null) {
                    // The mode is remembered per vehicle (wsVehicles), so it is presented as its own settings group.
                    Column(Modifier.fillMaxWidth()) {
                        PreferenceCategory(title = stringResource(Res.string.home_firmware_mode))
                        SegmentButton(items = listOf(stringResource(Res.string.home_stock), stringResource(Res.string.home_ws)),
                            selectedIndex = if (ws) 1 else 0, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                            onSelectedIndexChange = { index ->
                                if (!selectionTask.busy && (index == 1) != ws && repository.state.value.selectedVin == state.selectedVin) {
                                    val keys = if (index == 1) wsKeys + vehicleKey else wsKeys - vehicleKey
                                    updatePreferences(preferences.copy(wsVehicles = keys.joinToString(",")))
                                    haptic(CouiHapticEffect.Switch)
                                    modeChanged = true
                                    vehiclePicker = false
                                }
                            })
                        Text(stringResource(Res.string.home_ws_hint), Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyS)
                    }
                }
                VehiclePickerContent(state, selectionTask.busy, onSelect = { vehicle ->
                    vehiclePicker = false; control = null
                    if (vehicle.ownerAccountId != state.selectedVehicleAccountId || vehicle.vin != state.selectedVin)
                        selectionTask.run { repository.selectVehicle(vehicle.ownerAccountId, vehicle.vin) }
                }, onOpenDetail = { vehicle ->
                    vehiclePicker = false; control = null
                    onOpen(AppRoute.VehicleDetail(vehicle.ownerAccountId, vehicle.vin))
                })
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
            HomeNotices(
                state = startupUpdate, queue = notices,
                onViewTire = {
                    if (parkingIdentity != null && shortcutCurrent(parkingIdentity)) dashboardActions.onTire?.invoke()
                },
                onDismissTire = { tireQueue = tireQueue.dismissTire(it) },
            )
        }
        if (!state.accountsLoaded || (!readOnlyPreview && state.vehicle == null && state.vehicleListRefreshing)) {
            if (!busy && state.error.isNotBlank()) item(key = "home_loading_error") {
                val diagnostic = safeStorageDiagnostic(state.error)
                EmptyState(title = stringResource(errorResource(state.error)),
                    subtitle = diagnostic?.let { stringResource(Res.string.ios_storage_diagnostic, it) },
                    actionText = stringResource(Res.string.ios_retry), onActionClick = { initialTask.run { repository.refreshForUi() } },
                    modifier = Modifier.fillMaxWidth().height(260.dp))
            } else item(key = "home_loading_skeleton") {
                HomeLoadingSkeleton()
            }
        } else if (!readOnlyPreview && state.vehicle == null) item(key = "vehicle_empty") {
            // 空车库直接引导绑定；账号尚未就绪时仍然只能刷新（绑定需要账号身份）。
            val canBind = state.account != null
            EmptyState(title = stringResource(Res.string.ios_no_vehicle), subtitle = stringResource(Res.string.ios_no_vehicle_hint),
                actionText = stringResource(if (canBind) Res.string.vman_add_vehicle else Res.string.ios_refresh),
                onActionClick = if (canBind) ({ onOpen(AppRoute.VehicleBind) }) else ({ task.run { repository.refreshForUi() } }),
                modifier = Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 16.dp))
        } else HomeDashboardSections(dashboard, dashboardActions, mapPreview = parkingPreview, heroArt = {
            io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort.current.VehicleArtwork(
                parkingIdentity, Modifier.fillMaxSize(), onDoubleTap = openGaugeFromArt,
            ) { fallback -> HomeOriginalVehicleArtwork(
                fallback.homeArtworkDoubleTap(homeArtGestureIdentity, openGaugeFromArt), contentDescription = dashboard.vehicleName) }
        }, order = if (readOnlyPreview) homeOrder("default") else order.map {
            if (it == "charging" && !vehicleModel.charging) "last_charge" else it
        }, platform = HomeDashboardPlatformSlots(afterControls = {
            if (!readOnlyPreview && external != null && showExternal && parkingIdentity != null) item(key = "external_device") {
                val snapshot = external.value
                if (snapshot.hasHomeTelemetry) AndroidDeviceExternalTelemetry(snapshot, onClick = {
                    if (pageActive && currentHomeWindowFocused.value && repository.featureIdentityCurrent(parkingIdentity) &&
                        external.value.hasHomeTelemetry && external.value.telemetryDevice?.id == snapshot.telemetryDevice?.id) {
                        haptic(CouiHapticEffect.Switch)
                        onOpen(AppRoute.ExternalDevices)
                    }
                })
            }
        }, afterDuo = {
            if (!readOnlyPreview && !vehicleModel.charging && state.vehicle != null) item(key = "last_charge") {
                HomeRecentChargeCard(repository, state, onOpenHistory = { chargeRecords = true; chargeSheet = true })
            }
        }))
        if (!readOnlyPreview && state.vehicle != null) item("edit_home") {
            Box(Modifier.fillMaxWidth().padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
                Button(onClick = { editing = true }) { Text(stringResource(Res.string.home_edit_cards)) }
            }
        }
        if (state.control?.phase == "OUTCOME_UNKNOWN" && !readOnlyPreview) item(key = "vehicle_control_result") {
            RowsCard { item { BasicComponent(title = stringResource(Res.string.ios_control_unknown)) } }
        }
    }
}

/** 呼吸感在绘制阶段读取：在组合里读会让整块骨架每帧重组，首次加载反而更卡。 */
@Composable
private fun Modifier.skeletonFill(alpha: State<Float>): Modifier {
    val color = COUITheme.colorScheme.labelTertiary
    return drawBehind { drawRect(color.copy(alpha = alpha.value)) }
}

@Composable
private fun HomeLoadingSkeleton() {
    val artworkEntry = remember { Animatable(0f) }
    LaunchedEffect(Unit) { artworkEntry.animateTo(1f, tween(420, easing = FastOutSlowInEasing)) }
    val transition = rememberInfiniteTransition(label = "home_skeleton")
    val shimmerAlpha = transition.animateFloat(
        initialValue = 0.12f,
        targetValue = 0.32f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "home_skeleton_alpha",
    )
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
                    Box(Modifier.width(92.dp).height(18.dp).clip(RoundedCornerShape(9.dp)).skeletonFill(shimmerAlpha))
                    Box(Modifier.width(68.dp).height(24.dp).clip(RoundedCornerShape(12.dp)).skeletonFill(shimmerAlpha))
                }
                HomeOriginalVehicleArtwork(Modifier.fillMaxWidth(0.72f).height(124.dp).graphicsLayer {
                    alpha = 0.60f + 0.40f * artworkEntry.value
                    translationY = 22.dp.toPx() * (1f - artworkEntry.value)
                })
                Text(stringResource(Res.string.home_dashboard_loading),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.width(64.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).skeletonFill(shimmerAlpha))
                    Box(Modifier.width(64.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).skeletonFill(shimmerAlpha))
                    Box(Modifier.width(64.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).skeletonFill(shimmerAlpha))
                }
            }
        }
        // Quick control action row placeholder
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(3) {
                Card(Modifier.weight(1f), cornerRadius = 16.dp) {
                    Box(Modifier.fillMaxWidth().height(54.dp).padding(14.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxWidth(0.65f).height(14.dp).clip(RoundedCornerShape(7.dp)).skeletonFill(shimmerAlpha))
                    }
                }
            }
        }
        // Dual status cards placeholder
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(2) {
                Card(Modifier.weight(1f), cornerRadius = 18.dp) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.width(56.dp).height(12.dp).clip(RoundedCornerShape(6.dp)).skeletonFill(shimmerAlpha))
                        Box(Modifier.width(88.dp).height(22.dp).clip(RoundedCornerShape(8.dp)).skeletonFill(shimmerAlpha))
                        Box(Modifier.fillMaxWidth(0.8f).height(12.dp).clip(RoundedCornerShape(6.dp)).skeletonFill(shimmerAlpha))
                    }
                }
            }
        }
        // Location / recent card placeholder
        Card(Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.width(72.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).skeletonFill(shimmerAlpha))
                Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(12.dp)).skeletonFill(shimmerAlpha))
            }
        }
    }
}
