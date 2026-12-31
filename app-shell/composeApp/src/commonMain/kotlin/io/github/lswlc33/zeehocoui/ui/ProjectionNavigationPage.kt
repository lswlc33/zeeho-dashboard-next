package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.TextUnit
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.MediaCapability
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.sanitizeProjectionLog
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.math.atan2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
internal fun ProjectionNavigationPage(repository: AppRepository, state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val historyHost = LocalHistoryHostPort.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val identity = state.historyIdentity()
    val savedPreferences = remember(identity, historyHost) { historyHost?.projectionNavigationPreferences() ?: ProjectionNavigationPreferences() }
    var deviceOrigin by remember(identity) { mutableStateOf<HistoryMapPoint?>(null) }
    var positionLoading by remember(identity) { mutableStateOf(identity != null) }
    var returningFromSettings by remember(identity) { mutableStateOf(false) }
    var positionRefresh by remember(identity) { mutableIntStateOf(0) }
    val mediaSession = rememberAndroidMediaSession(repository)
    val media = mediaSession.host
    val mediaSnapshot by media.snapshot.collectAsState()
    val carLifeStatus = mediaSnapshot.carLife
    val carLifeAvailable = MediaCapability.CarLife in media.capabilities && identity != null
    val carConnected = carLifeStatus.text("connected") == "true"
    val carConnecting = carLifeStatus.text("connecting") == "true"
    val navigationRunning = carLifeStatus.text("navigationRunning") == "true"
    val canStopNavigation = navigationRunning || mediaSession.isBusy("navigation-start")
    val carLifeBlocked = carLifeStatus.text("carLifeRunning") == "true" ||
        carLifeStatus.text("outputRunning") == "true"
    val logs = (carLifeStatus["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    var pageLogs by remember(identity) { mutableStateOf(emptyList<String>()) }
    var city by remember(identity) { mutableStateOf<ProjectionNavCity?>(null) }
    var cityLoading by remember(identity) { mutableStateOf(false) }
    val placeCache = remember(identity) { ProjectionPlaceCache() }
    var traffic by remember(identity) { mutableStateOf<ProjectionNavTraffic?>(null) }
    var trafficLoading by remember(identity) { mutableStateOf(false) }
    var query by rememberSaveable(identity) { mutableStateOf("") }
    var searching by rememberSaveable(identity) { mutableStateOf(false) }
    // Navigation has two deliberately separate entry points. Destination mode
    // owns search and route planning; cruise mode shows the live map preview
    // without carrying destination controls into that flow.
    var navigationTab by rememberSaveable(identity) { mutableIntStateOf(0) }
    val destinationMode = navigationTab == 0
    var submittedQuery by rememberSaveable(identity) { mutableStateOf("") }
    var searchNonce by rememberSaveable(identity) { mutableIntStateOf(0) }
    var searchHistoryRaw by rememberSaveable(identity) { mutableStateOf("[]") }
    val searchHistory = remember(searchHistoryRaw) { decodeProjectionHistory(searchHistoryRaw) }
    var searchResults by remember(identity) { mutableStateOf<List<ProjectionNavPlace>?>(null) }
    var searchFailed by remember(identity) { mutableStateOf(false) }
    var searchLoading by remember(identity) { mutableStateOf(false) }
    var selectedPlaceRaw by rememberSaveable(identity) { mutableStateOf("") }
    val selectedPlace = remember(selectedPlaceRaw) { decodeProjectionPlace(selectedPlaceRaw) }
    val track = remember(identity) { ProjectionNavigationTrack() }
    var routeFailed by remember(identity) { mutableStateOf(false) }
    var routeLoading by remember(identity) { mutableStateOf(false) }
    var routeRetry by remember(identity) { mutableIntStateOf(0) }
    var modeIndex by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.mode.ordinal) }
    val mode = ProjectionNavMode.entries.getOrElse(modeIndex) { ProjectionNavMode.Driving }
    var themeIndex by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.theme) }
    var orientationIndex by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.orientation.ordinal) }
    var fullscreen by rememberSaveable(identity) { mutableStateOf(false) }
    val previewFix by rememberUpdatedState(if (fullscreen && !navigationRunning && identity != null) media.navigationFix(identity) else null)
    val fix = if (navigationRunning) mediaSnapshot.navigationFix else previewFix
    var lastPosition by remember(identity, positionRefresh) { mutableStateOf<HistoryMapPoint?>(null) }
    val origin = fix?.point ?: lastPosition ?: deviceOrigin
    val currentRoute = track.remaining
    var mapBearing by remember(identity) { mutableStateOf<Double?>(null) }
    var mapOverview by remember(identity) { mutableStateOf(false) }
    var mapDetached by remember(identity) { mutableStateOf(false) }
    var cameraActionId by remember(identity) { mutableIntStateOf(0) }
    var headingModeIndex by rememberSaveable(identity) { mutableIntStateOf(1) }
    var originScreenX by remember(identity) { mutableStateOf<Float?>(null) }
    var originScreenY by remember(identity) { mutableStateOf<Float?>(null) }
    val headingModes = listOf(ProjectionMapHeadingMode.Phone, ProjectionMapHeadingMode.Route, ProjectionMapHeadingMode.North)
    val headingMode = headingModes.getOrElse(headingModeIndex) { ProjectionMapHeadingMode.Route }

    var width by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.width) }
    var height by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.height) }
    val dark = when (themeIndex) { 0 -> true; 1 -> false; else -> COUITheme.colorScheme.background.luminance() < 0.5f }
    val navigationTabLabels = listOf(
        stringResource(Res.string.proj_nav_destination_tab),
        stringResource(Res.string.proj_nav_cruise_tab),
    )
    // Display labels come from resources; the search keyword stays a stable map query term
    // (the destination service is queried in the app's map locale).
    val quickFilters = listOf(
        stringResource(Res.string.proj_nav_quick_charging) to "充电站",
        stringResource(Res.string.proj_nav_quick_parking) to "停车场",
        stringResource(Res.string.proj_nav_quick_food) to "餐厅",
        stringResource(Res.string.proj_nav_quick_hotel) to "酒店",
        stringResource(Res.string.proj_nav_quick_pharmacy) to "药店",
    )
    val quickScroll = rememberScrollState()
    val outputRoute = currentRoute.takeIf { destinationMode }
    val outputPlace = selectedPlace.takeIf { destinationMode }
    val bearing = projectionBearing(outputRoute?.points?.firstOrNull() ?: origin, outputRoute?.points?.getOrNull(1) ?: outputPlace?.point)
    val reportTarget: (HistoryMapPoint?) -> Unit = remember(placeCache) { { placeCache.target = it } }
    fun mapLabels() = ProjectionMapLabels(placeCache.places, track.route.takeIf { destinationMode },
        outputPlace?.name.orEmpty(), reportTarget)
    // Engine logs are raw native lines stored newest-first (they can name the instrument MAC
    // or a link address): sanitize before display/copy, stamp them, then show oldest-first
    // so the newest event is last, matching the page's own timestamped log lines.
    val visibleLogs = (logs.reversed().map { entry ->
        formatHomeLocalDateTime(kotlin.time.Clock.System.now().toEpochMilliseconds(), "yyyy-MM-dd HH:mm:ss.SSS") + " " + sanitizeProjectionLog(entry)
    } + pageLogs).takeLast(30)

    fun saveNavigationSettings(orientationValue: Int = orientationIndex, themeValue: Int = themeIndex, modeValue: Int = modeIndex, widthValue: Int = width, heightValue: Int = height) {
        historyHost?.saveProjectionNavigationPreferences(ProjectionNavigationPreferences(
            orientation = ProjectionFullscreenOrientation.entries.getOrElse(orientationValue) { ProjectionFullscreenOrientation.Landscape },
            theme = themeValue.coerceIn(0, 2),
            mode = ProjectionNavMode.entries.getOrElse(modeValue) { ProjectionNavMode.Driving },
            width = widthValue.coerceIn(320, 3840), height = heightValue.coerceIn(240, 2160),
        ))
    }
    fun logProjection(event: String, result: String) {
        val stamp = formatHomeLocalDateTime(kotlin.time.Clock.System.now().toEpochMilliseconds(), "yyyy-MM-dd HH:mm:ss.SSS")
        pageLogs = (pageLogs + "$stamp ${event.take(40)} · ${result.take(40)}").takeLast(30)
        historyHost?.logProjectionNavigation(event, result)
    }
    fun navigationArgs(hudTexts: ProjectionHudTexts): JsonObject = buildJsonObject {
        put("width", width)
        put("height", height)
        put("dark", dark)
        put("mode", mode.name)
        put("heading", bearing ?: 0.0)
        put("distanceMeters", outputRoute?.distanceMeters ?: 0L)
        put("durationSeconds", outputRoute?.durationSeconds ?: 0L)
        origin?.let { point -> put("origin", buildJsonObject { put("lat", point.latitude); put("lon", point.longitude) }) }
        outputPlace?.let { place -> put("destination", buildJsonObject { put("lat", place.point.latitude); put("lon", place.point.longitude); put("name", place.name) }) }
        put("route", buildJsonArray { outputRoute?.points.orEmpty().forEach { point -> add(buildJsonObject { put("lat", point.latitude); put("lon", point.longitude) }) } })
        put("cruise", !destinationMode)
        put("mapVisible", origin != null)
        outputRoute?.steps?.firstOrNull()?.let { step -> put("instruction", step.instruction); put("instructionDistance", step.distanceMeters); put("road", step.road) }
        put("action", hudTexts.maneuver.name)
        put("guidanceDistance", hudTexts.guidanceDistance)
        put("guidanceTitle", hudTexts.guidanceTitle)
        put("tripTitle", hudTexts.tripTitle)
        put("tripDetail", hudTexts.tripDetail)
        put("speedUnit", hudTexts.speedUnit)
        put("headingMode", headingMode.name)
    }
    /** The map kind chosen in the projection settings page (defaults to driving). */
    fun selectedMapKind(): ProjectionMapKind = when (media.castSettings()["mapKind"]?.lowercase()) {
        "motorcycle" -> ProjectionMapKind.Motorcycle
        "walking" -> ProjectionMapKind.Walking
        "electric" -> ProjectionMapKind.Electric
        else -> ProjectionMapKind.Driving
    }

    fun startNavigation(hudTexts: ProjectionHudTexts) {
        if (!carLifeAvailable || mediaSession.busy) return
        val currentIdentity = identity ?: return
        if (origin == null || (destinationMode && (track.route == null || selectedPlace == null))) { logProjection("cast-start", "route-missing"); return }
        mediaSession.launch("navigation-start") {
            if (carLifeBlocked) {
                logProjection("cast-start", "blocked")
                return@launch
            }
            if (!carConnected) {
                logProjection("cast-connect", "requested")
                if (!host.connectProjection(currentIdentity, manual = false)) {
                    logProjection("cast-connect", "failed")
                    return@launch
                }
                logProjection("cast-connect", "ready")
            }
            logProjection("cast-start", "requested")
            val args = navigationArgs(hudTexts)
            val content = ProjectionContent.NavigationMap(
                mapKind = selectedMapKind(),
                routeReady = destinationMode && track.route != null,
                cruise = !destinationMode,
                frameArgs = args,
            )
            val started = host.project(currentIdentity, "start", content, args)
            logProjection("cast-start", if (started) "started" else "rejected")
            check(started)
        }
    }
    fun stopNavigation() {
        val currentIdentity = identity ?: return
        mediaSession.launch("navigation-stop") {
            logProjection("cast-stop", "requested")
            cancelOperation("navigation-start")
            requireCurrent()
            val stopped = host.snapshot.value.carLife.text("navigationRunning") != "true" ||
                host.project(currentIdentity, "stop")
            logProjection("cast-stop", if (stopped) "stopped" else "rejected")
            if (!stopped) feedback(Res.string.proj_log_stop_rejected)
        }
    }
    fun choosePlace(place: ProjectionNavPlace) {
        selectedPlaceRaw = encodeProjectionPlace(place)
        track.setPlan(null)
        routeLoading = true
        routeFailed = false
        routeRetry++
        searchResults = null
        submittedQuery = ""
        searchNonce = 0
        searchLoading = false
        query = place.name
        keyboardController?.hide()
        logProjection("destination", "selected")
    }
    fun clearDestination() {
        selectedPlaceRaw = ""
        track.setPlan(null)
        routeFailed = false
        routeLoading = false
        query = ""
        submittedQuery = ""
        searchResults = null
        searchFailed = false
        searchLoading = false
        searchNonce = 0
        logProjection("destination", "cleared")
    }
    fun submitSearch(value: String = query) {
        val text = value.trim().take(100)
        if (text.isBlank()) return
        query = text
        if (identity == null || city == null || origin == null || historyHost == null) {
            logProjection("search-blocked", "data-missing")
            return
        }
        submittedQuery = text
        searchResults = null
        searchFailed = false
        searchLoading = true
        val history = (listOf(text) + searchHistory.filterNot { it.equals(text, ignoreCase = true) }).take(8)
        searchHistoryRaw = JsonArray(history.map { JsonPrimitive(it) }).toString()
        searchNonce++
        logProjection("search-start", "requested")
    }

    LaunchedEffect(Unit) { logProjection("page-open", "opened") }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (focused && returningFromSettings) {
            returningFromSettings = false
            positionRefresh++
        }
    }
    LaunchedEffect(identity, historyHost, media, positionRefresh) {
        if (identity == null || historyHost == null) { positionLoading = false; return@LaunchedEffect }
        positionLoading = true
        val point = if (media.requestNavigationLocation(identity)) historyHost.locateDevice() else null
        if (!repository.featureIdentityCurrent(identity)) return@LaunchedEffect
        deviceOrigin = point
        positionLoading = false
        logProjection("device-position", if (point == null) "missing" else "ready")
    }
    LaunchedEffect(identity, deviceOrigin, historyHost) {
        cityLoading = false
        if (identity == null || origin == null || historyHost == null) {
            city = null; return@LaunchedEffect
        }
        city = null
        cityLoading = true
        val resolved = historyHost.projectionCity(identity, origin)
        if (!repository.featureIdentityCurrent(identity)) return@LaunchedEffect
        city = resolved
        cityLoading = false
        logProjection("city-result", if (resolved == null) "failed" else "ready")
    }
    LaunchedEffect(identity, historyHost, placeCache, destinationMode) {
        if (identity == null || historyHost == null) return@LaunchedEffect
        suspend fun fill(point: HistoryMapPoint) {
            if (!placeCache.needsQuery(point)) return
            val result = historyHost.nearbyProjectionPlaces(identity, point)
            if (!repository.featureIdentityCurrent(identity)) return
            placeCache.record(point, result)
            logProjection("nearby-result", if (result == null) "failed" else "ready")
        }
        snapshotFlow { placeCache.target to track.route }.debounce(300L).collect { (center, plan) ->
            if (center == null) return@collect
            fill(center)
            if (!destinationMode || placeCache.target != center || track.route !== plan) return@collect
            val remaining = track.remaining ?: return@collect
            placeCache.ahead(center, remaining)?.let { fill(it) }
        }
    }
    LaunchedEffect(identity, city, submittedQuery, searchNonce, historyHost) {
        val keyword = submittedQuery
        val request = searchNonce
        val scrollOnResult = searchLoading
        if (request == 0 || keyword.isBlank() || identity == null || city == null || historyHost == null) {
            searchLoading = false
            return@LaunchedEffect
        }
        val currentCity = city ?: return@LaunchedEffect
        searchLoading = true
        searchFailed = false
        val result = historyHost.searchProjectionPlaces(identity, currentCity, keyword)
        if (repository.featureIdentityCurrent(identity) && city == currentCity && submittedQuery == keyword && searchNonce == request) {
            searchResults = result
            searchFailed = result == null
            searchLoading = false
            logProjection("search-result", if (result == null) "failed" else "ready")
            if (scrollOnResult && result != null && navigationTab == 0) listState.animateScrollToItem(1)
        }
    }
    LaunchedEffect(identity, deviceOrigin, selectedPlace, mode, historyHost, routeRetry, destinationMode) {
        if (!destinationMode) {
            routeLoading = false
            routeFailed = false
            return@LaunchedEffect
        }
        val destination = selectedPlace
        val scrollOnResult = routeLoading
        val request = routeRetry
        routeLoading = false
        routeFailed = false
        if (destination == null) { track.setPlan(null); return@LaunchedEffect }
        if (identity == null || origin == null || historyHost == null) { track.setPlan(null); return@LaunchedEffect }
        track.setPlan(null)
        routeLoading = true
        val capturedMode = mode
        logProjection("route-start", "requested")
        val result = historyHost.planProjectionRoute(identity, origin, destination.point, capturedMode)
        if (repository.featureIdentityCurrent(identity) && selectedPlace == destination && mode == capturedMode && routeRetry == request) {
            track.setPlan(result)
            if (result != null && result.usedMode != capturedMode) logProjection("route-mode", "fallback")
            routeFailed = result == null
            routeLoading = false
            logProjection("route-result", if (result == null) "failed" else "ready")
            if (scrollOnResult && result != null && navigationTab == 0 && submittedQuery.isBlank()) listState.animateScrollToItem(1)
        }
    }
    // These collectors stay installed before casting starts. GPS and replans must not wait
    // for a phone frame (the window recomposer pauses when the display sleeps).
    LaunchedEffect(identity, media, destinationMode, selectedPlace, mode, fullscreen, positionRefresh) {
        snapshotFlow {
            val casting = mediaSnapshot.carLife.text("navigationRunning") == "true"
            (casting || fullscreen) to if (casting) mediaSnapshot.navigationFix else previewFix
        }.collect { (tracking, fix) ->
            if (!tracking) track.resetReplan()
            if (fix == null || identity == null || !repository.featureIdentityCurrent(identity)) return@collect
            lastPosition = fix.point
            if (destinationMode) track.advance(fix)
        }
    }
    // Only a different replan start (including returning to the route) cancels a pending request.
    LaunchedEffect(identity, selectedPlace, mode, historyHost, destinationMode) {
        if (!destinationMode || identity == null || selectedPlace == null || historyHost == null) return@LaunchedEffect
        snapshotFlow { track.replanStart }.collectLatest { start ->
            if (start == null) return@collectLatest
            logProjection("reroute", "requested")
            val activeRoute = track.route
            val result = historyHost.planProjectionRoute(identity, start, selectedPlace.point, mode)
            if (!repository.featureIdentityCurrent(identity) || track.route !== activeRoute || track.replanStart != start) return@collectLatest
            track.completeReplan(result)
            if (result != null && result.usedMode != mode) logProjection("route-mode", "fallback")
            logProjection("reroute", if (result == null) "failed" else "ready")
        }
    }
    LaunchedEffect(identity, historyHost) {
        snapshotFlow { track.route }.collectLatest { currentRoute ->
            traffic = null
            trafficLoading = false
            if (identity == null || historyHost == null || currentRoute == null || currentRoute.points.size < 2) return@collectLatest
            trafficLoading = true
            val result = historyHost.projectionTraffic(identity, currentRoute.points)
            if (repository.featureIdentityCurrent(identity) && track.route == currentRoute) {
                traffic = result
                trafficLoading = false
                logProjection("traffic-result", if (result == null) "failed" else "ready")
            }
        }
    }
    val currentCityName = city?.name
    val mapPlaceholder = stringResource(if (positionLoading) Res.string.proj_nav_locating else Res.string.proj_nav_data_unavailable)
    val cityStatus = when {
        identity == null -> stringResource(Res.string.proj_nav_data_unavailable)
        positionLoading || cityLoading -> stringResource(Res.string.proj_nav_city_loading)
        currentCityName != null -> stringResource(Res.string.proj_nav_current_city) + ": " + currentCityName
        origin == null -> stringResource(Res.string.proj_nav_location_missing)
        else -> stringResource(Res.string.proj_nav_city_unavailable)
    }
    val castStatus = when {
        !carLifeAvailable -> stringResource(Res.string.proj_nav_cast_unavailable)
        navigationRunning -> stringResource(Res.string.proj_nav_cast_active)
        carConnecting -> stringResource(Res.string.proj_nav_loading)
        !carConnected -> stringResource(Res.string.proj_nav_cast_connect_hint)
        carLifeBlocked -> stringResource(Res.string.proj_nav_cast_blocked)
        else -> stringResource(Res.string.proj_nav_cast_ready)
    }
    val searchReady = identity != null && city != null && origin != null && historyHost != null
    val canStartNavigation = carLifeAvailable && !mediaSession.busy && origin != null &&
        if (destinationMode) selectedPlace != null && currentRoute != null && !routeLoading else true
    val rerouting = stringResource(Res.string.proj_nav_rerouting)
    val rerouteFailed = stringResource(Res.string.proj_nav_reroute_failed)
    fun routeNotice() = when {
        track.replanStart != null -> rerouting
        track.replanFailed -> rerouteFailed
        else -> null
    }
    val hudTexts = projectionHudTexts(
        destinationMode, currentRoute, selectedPlace, routeLoading, routeFailed, cityStatus, routeNotice(),
        text = { stringResource(it) }, format = { id, value -> stringResource(id, value) },
        meters = { id, value -> stringResource(id, value) },
        summary = { minutes, tripDistance -> stringResource(Res.string.proj_nav_hud_trip_summary, minutes, tripDistance) },
    )

    LaunchedEffect(navigationTab) {
        if (!destinationMode) {
            searching = false
            keyboardController?.hide()
        }
    }
    val previewReady = identity != null && historyHost != null && origin != null
    val registerBack = LocalRideBackHandler.current
    val closeFullscreen = rememberUpdatedState { fullscreen = false }
    DisposableEffect(fullscreen, registerBack) {
        if (fullscreen) registerBack { closeFullscreen.value() }
        // 退出全屏时无条件释放返回处理；onDispose 读到的已是新状态，不能用它判断。
        onDispose { registerBack(null) }
    }
    val speedText = fix?.speedText()
    val deviceHeading = if ((fullscreen || navigationRunning) && headingMode == ProjectionMapHeadingMode.Phone && !mapOverview) {
        historyHost?.rememberDeviceHeading()?.value
    } else null
    val mapHeading = when {
        mapOverview || headingMode == ProjectionMapHeadingMode.North -> 0.0
        headingMode == ProjectionMapHeadingMode.Phone -> deviceHeading ?: bearing ?: 0.0
        else -> bearing ?: 0.0
    }
    val phoneHeading by rememberUpdatedState(deviceHeading)
    LaunchedEffect(identity, media, destinationMode, outputPlace, cityStatus, dark, headingMode) {
        if (identity == null) return@LaunchedEffect
        snapshotFlow {
            if (mediaSnapshot.carLife.text("navigationRunning") != "true") return@snapshotFlow null
            val sample = mediaSnapshot.navigationFix
            val position = sample?.point ?: lastPosition ?: deviceOrigin ?: return@snapshotFlow null
            ProjectionFrameData(position, sample?.speedText(), track.remaining.takeIf { destinationMode },
                routeNotice(), phoneHeading, mapOverview, if (destinationMode) traffic?.roads.orEmpty() else emptyList(),
                mapLabels(), cameraActionId)
        }.collectLatest { frame ->
            if (frame == null) return@collectLatest
            val outputRoute = frame.route
            val hudTexts = projectionHudTexts(
                destinationMode, outputRoute, outputPlace, routeLoading, routeFailed, cityStatus, frame.notice,
                text = { getString(it) }, format = { id, value -> getString(id, value) },
                meters = { id, value -> getString(id, value) },
                summary = { minutes, distance -> getString(Res.string.proj_nav_hud_trip_summary, minutes, distance) },
            )
            val bearing = projectionBearing(outputRoute?.points?.firstOrNull() ?: frame.origin, outputRoute?.points?.getOrNull(1) ?: outputPlace?.point)
            val view = ProjectionHudState(
                headingMode, frame.phoneHeading, frame.overview, frame.speedText, frame.origin, outputPlace?.point,
                outputRoute?.points.orEmpty(), bearing ?: 0.0, hudTexts.maneuver.name,
                hudTexts.guidanceDistance, hudTexts.guidanceTitle, hudTexts.tripTitle, hudTexts.tripDetail,
                dark = dark, traffic = frame.traffic, labels = frame.labels, cameraActionId = frame.cameraActionId,
            )
            media.updateNavigationHud(identity, view)
        }
    }
    LaunchedEffect(fullscreen) {
        mapBearing = null
        mapOverview = false
        mapDetached = false
        cameraActionId++
        originScreenX = null
        originScreenY = null
    }
    if (fullscreen) {
        DisposableEffect(historyHost, savedPreferences.orientation) {
            historyHost?.setProjectionFullscreen(true, savedPreferences.orientation.name.lowercase())
            onDispose { historyHost?.setProjectionFullscreen(false) }
        }
        val hudSurface = if (dark) Color(0xF5091626) else Color(0xF9FFFFFF)
        val hudForeground = if (dark) Color.White else Color(0xFF0B1520)
        val hudMuted = if (dark) Color(0xFFB5C7DE) else Color(0xFF475569)
        val accent = if (dark) Color(0xFF58E4FD) else Color(0xFF006AB5)
        BoxWithConstraints(Modifier.fillMaxSize().background(if (dark) Color(0xFF07131F) else Color(0xFFE5EFF2))) {
            val hud = remember(maxWidth, maxHeight) { ProjectionHudLayout(maxWidth.value, maxHeight.value, 48f) }
            if (navigationRunning && identity != null) {
                media.ProjectionNavigationPreview(identity, Modifier.fillMaxSize(), interactive = true)
            } else ProjectionMapCanvas(
                historyHost, identity, origin, selectedPlace.takeIf { destinationMode }, currentRoute.takeIf { destinationMode },
                mapLabels(), if (destinationMode) traffic?.roads.orEmpty() else emptyList(), mapPlaceholder, dark,
                18.2, mapHeading, headingMode, true,
                if (mapOverview) ProjectionMapCameraAction.Overview else ProjectionMapCameraAction.Follow,
                cameraActionId, false, Modifier.fillMaxSize(),
                onCameraIdle = { value, _ -> mapBearing = value },
                targetScreenX = hud.anchorX, targetScreenY = hud.anchorY,
                cameraPaused = mapDetached,
                onUserGesture = { mapDetached = true },
                onOriginPosition = { x, y -> originScreenX = x; originScreenY = y },
            )
            val cutoutInGap = hud.landscape && historyHost?.projectionCutoutInGap(hud.gapTop, hud.gapBottom) == true
            val safe = if (cutoutInGap) WindowInsets.systemBars else WindowInsets.safeDrawing
            if (!navigationRunning) {
                val x = originScreenX ?: hud.anchorX
                val y = originScreenY ?: hud.anchorY
                if (previewReady && !mapOverview && x in 0f..1f && y in 0f..1f) {
                    val radius = (91f * hud.scale).dp
                    ProjectionHudOriginCompass(mapBearing ?: mapHeading, hud.scale, hudForeground,
                        Modifier.offset(x = maxWidth * x - radius, y = maxHeight * y - radius))
                }
                Box(Modifier.matchParentSize().windowInsetsPadding(safe).padding(hud.inset.dp)) {
                    ProjectionHudGuidanceCard(hudTexts, hud, hudForeground, accent, hudSurface,
                        Modifier.align(Alignment.TopStart).size(hud.cardWidth.dp, hud.guidanceHeight.dp))
                    ProjectionHudTripCard(hudTexts, hud, hudForeground, hudMuted, hudSurface, { fullscreen = false },
                        Modifier.align(Alignment.BottomStart).size(hud.cardWidth.dp, hud.tripHeight.dp))
                    ProjectionHudSpeedBubble(speedText, hudTexts.speedUnit, hud.scale, hudForeground, hudMuted, hudSurface,
                        Modifier.align(Alignment.TopEnd).size(hud.speedSize.dp))
                    Column(Modifier.align(Alignment.BottomEnd), verticalArrangement = Arrangement.spacedBy(hud.buttonGap.dp)) {
                        ProjectionHudButton(if (mapOverview) ProjectionHudIcon.Recenter else ProjectionHudIcon.Overview,
                            if (mapOverview) hudTexts.recenterLabel else hudTexts.overviewLabel, hud, accent, hudSurface) {
                            mapOverview = !mapOverview; mapDetached = false; cameraActionId++
                        }
                        val headingLabel = when (headingMode) {
                            ProjectionMapHeadingMode.Phone -> hudTexts.headingPhoneLabel
                            ProjectionMapHeadingMode.Route -> hudTexts.headingRouteLabel
                            ProjectionMapHeadingMode.North -> hudTexts.headingNorthLabel
                        }
                        ProjectionHudButton(ProjectionHudIcon.heading(headingMode), headingLabel, hud, accent, hudSurface) {
                            headingModeIndex = (headingModeIndex + 1) % headingModes.size
                            mapOverview = false; mapDetached = false; cameraActionId++
                        }
                    }
                }
            } else {
                Box(Modifier.matchParentSize().windowInsetsPadding(safe).padding(hud.inset.dp)) {
                    Box(Modifier.align(Alignment.BottomEnd).padding(bottom = (hud.buttonSize + hud.buttonGap).dp)
                        .size(hud.controlWidth.dp, hud.buttonSize.dp).clickable { mapOverview = !mapOverview; cameraActionId++ })
                    Box(Modifier.align(Alignment.BottomEnd).size(hud.controlWidth.dp, hud.buttonSize.dp)
                        .clickable { headingModeIndex = (headingModeIndex + 1) % headingModes.size; mapOverview = false; cameraActionId++ })
                    Box(Modifier.align(Alignment.BottomStart).padding(start = hud.cardInset.dp)
                        .size(hud.leadingSize.dp, hud.tripHeight.dp).clickable { fullscreen = false })
                }
            }
        }
        return
    }
    CouiPage(
        title = stringResource(Res.string.proj_nav_title),
        onBack = onBack,
        wide = isWideWindow(),
        snackbarHostState = mediaSession.snackbar,
        floatingToolbarScrim = true,
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true, defaultWindowInsetsPadding = false) {
                    FloatingEditToolbarItem(
                        onClick = { onOpen("vehicle_link/settings") },
                        icon = COUIIcons.Settings,
                        label = stringResource(Res.string.vp_cast_settings),
                        enabled = !mediaSession.busy,
                    )
                    FloatingEditToolbarItem(
                        onClick = { if (canStopNavigation) stopNavigation() else startNavigation(hudTexts) },
                        icon = COUIIcons.ScreenMirroring,
                        label = stringResource(if (canStopNavigation) Res.string.proj_nav_cast_stop else Res.string.vp_project_now),
                        enabled = carLifeAvailable && !mediaSession.isBusy("navigation-stop") && (canStartNavigation || canStopNavigation),
                    )
                }
        },
        overlays = {
            AndroidMediaSessionOverlays(mediaSession)
        },
        listState = listState,
    ) {
        item(key = "projection_preview") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), cornerRadius = 22.dp) {
                Column(Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))) {
                        if (navigationRunning && identity != null) {
                            media.ProjectionNavigationPreview(identity, Modifier.fillMaxSize())
                        } else ProjectionMapCanvas(
                            historyHost, identity, origin,
                            selectedPlace.takeIf { destinationMode },
                            currentRoute.takeIf { destinationMode },
                            mapLabels(),
                            if (destinationMode) traffic?.roads.orEmpty() else emptyList(),
                            mapPlaceholder, dark, 16.3, bearing, ProjectionMapHeadingMode.Route, false,
                            ProjectionMapCameraAction.None, 0, false, Modifier.fillMaxSize(),
                        )
                        if (previewReady || navigationRunning) {
                            Box(Modifier.matchParentSize().clickable { fullscreen = true })
                            Text(
                                stringResource(Res.string.proj_nav_preview_fullscreen),
                                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.58f)).padding(horizontal = 10.dp, vertical = 5.dp),
                                style = COUITheme.textStyles.bodyXS,
                                color = Color.White,
                            )
                        }
                        if (destinationMode && selectedPlace == null) {
                            Text(
                                stringResource(Res.string.proj_nav_preview_empty_hint),
                                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 48.dp, end = 48.dp, bottom = 20.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.58f)).padding(horizontal = 12.dp, vertical = 6.dp),
                                style = COUITheme.textStyles.bodyXS,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(cityStatus, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (!destinationMode) stringResource(Res.string.proj_nav_cruise_preview)
                            else selectedPlace?.name ?: stringResource(Res.string.proj_nav_preview_hint),
                            style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelTertiary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (origin == null && !positionLoading && identity != null) {
            item(key = "projection_location_retry") {
                PreferenceCategory(title = stringResource(Res.string.proj_nav_settings))
                RowsCard {
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.proj_nav_location_retry),
                            summary = stringResource(Res.string.proj_nav_location_missing),
                            onClick = { positionRefresh++ },
                            endActions = {
                                Text(
                                    stringResource(Res.string.proj_nav_location_settings),
                                    Modifier.clip(RoundedCornerShape(50)).clickable { returningFromSettings = historyHost?.openLocationSettings() == true }.padding(horizontal = 12.dp, vertical = 8.dp),
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.primary,
                                )
                            },
                        )
                    }
                }
            }
        }
        item(key = "projection_navigation_mode") {
            SegmentButton(
                items = navigationTabLabels,
                selectedIndex = navigationTab,
                onSelectedIndexChange = { navigationTab = it.coerceIn(0, 1) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            )
        }
        val results = searchResults.orEmpty().take(10)
        if (destinationMode) {
            item(key = "projection_search") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchBar(
                        inputField = {
                            InputField(
                                query = query,
                                onQueryChange = { query = it.take(100) },
                                onSearch = { value -> submitSearch(value); keyboardController?.hide() },
                                expanded = searching,
                                onExpandedChange = { expanded ->
                                    searching = expanded
                                    if (!expanded) {
                                        query = ""
                                        submittedQuery = ""
                                        searchResults = null
                                        searchFailed = false
                                        searchLoading = false
                                        searchNonce = 0
                                    }
                                },
                                label = stringResource(Res.string.proj_nav_search_hint),
                            )
                        },
                        expanded = searching,
                        onExpandedChange = { expanded ->
                            searching = expanded
                            if (!expanded) {
                                query = ""
                                submittedQuery = ""
                                searchResults = null
                                searchFailed = false
                                searchLoading = false
                                searchNonce = 0
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = DpSize(0.dp, 0.dp),
                    ) {}
                    Row(Modifier.fillMaxWidth().horizontalScroll(quickScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        quickFilters.forEach { (label, keyword) ->
                            Chip(selected = query == keyword, onClick = { query = keyword; submitSearch(keyword); keyboardController?.hide() }, label = label, enabled = searchReady)
                        }
                    }
                    if (searchHistory.isNotEmpty()) {
                        SearchHistory(
                            title = stringResource(Res.string.proj_nav_search_history),
                            items = searchHistory,
                            onItemClick = { old -> query = old; submitSearch(old); keyboardController?.hide() },
                            onClear = { searchHistoryRaw = "[]" },
                            modifier = Modifier.fillMaxWidth(),
                            clearContentDescription = stringResource(Res.string.proj_nav_clear_history),
                            insideMargin = PaddingValues(0.dp),
                        )
                    }
                }
            }
            if (searchLoading || searchFailed || results.isEmpty()) {
                item(key = "projection_search_state") {
                    when {
                        searchLoading -> Text(stringResource(Res.string.proj_nav_loading), Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        searchFailed -> Text(stringResource(Res.string.proj_nav_search_failed), Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.error)
                        // 没有提交过搜索时不显示“无结果”，避免空白页出现提示。
                        searchResults == null -> Unit
                        else -> EmptyState(title = stringResource(Res.string.proj_nav_search_empty), modifier = Modifier.fillMaxWidth())
                    }
                }
            } else {
                item(key = "projection_search_results") {
                    PreferenceCategory(title = stringResource(Res.string.proj_nav_search_results))
                    RowsCard {
                        results.forEach { place ->
                            item {
                                BasicComponent(
                                    title = place.name,
                                    summary = listOf(place.district, place.address).filter { it.isNotBlank() }.joinToString(" · "),
                                    endActions = { Text(projectionAwayText(origin, place.point), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelTertiary) },
                                    onClick = { choosePlace(place) },
                                )
                            }
                        }
                    }
                }
            }
            if (selectedPlace != null) {
                item(key = "projection_route") {
                    PreferenceCategory(title = stringResource(Res.string.proj_nav_destination_selected))
                    RowsCard {
                        item {
                            BasicComponent(
                                title = selectedPlace.name,
                                summary = listOf(selectedPlace.district, selectedPlace.address).filter { it.isNotBlank() }.joinToString(" · "),
                                endActions = {
                                    Text(
                                        stringResource(Res.string.proj_nav_clear_destination),
                                        Modifier.clip(RoundedCornerShape(50)).clickable(onClick = ::clearDestination).padding(horizontal = 12.dp, vertical = 8.dp),
                                        style = COUITheme.textStyles.bodyM,
                                        color = COUITheme.colorScheme.primary,
                                    )
                                },
                            )
                        }
                        when {
                            routeLoading -> item { BasicComponent(title = stringResource(Res.string.proj_nav_route), summary = stringResource(Res.string.proj_nav_loading)) }
                            routeFailed -> item {
                                BasicComponent(
                                    title = stringResource(Res.string.proj_nav_route),
                                    summary = stringResource(Res.string.proj_nav_route_failed),
                                    endActions = {
                                        Text(
                                            stringResource(Res.string.proj_nav_retry),
                                            Modifier.clip(RoundedCornerShape(50)).clickable { routeRetry++ }.padding(horizontal = 12.dp, vertical = 8.dp),
                                            style = COUITheme.textStyles.bodyM,
                                            color = COUITheme.colorScheme.primary,
                                        )
                                    },
                                )
                            }
                            currentRoute != null -> {
                                item {
                                    BasicComponent(
                                        title = routeNotice() ?: stringResource(Res.string.proj_nav_route_ready),
                                        endActions = {
                                            RollingMetric(stringResource(Res.string.proj_nav_route_distance, currentRoute.distanceMeters.toInt(),
                                                (currentRoute.durationSeconds / 60).toInt()), style = COUITheme.textStyles.bodyS,
                                                color = COUITheme.colorScheme.labelTertiary)
                                        },
                                    )
                                }
                                item {
                                    BasicComponent(
                                        title = stringResource(Res.string.proj_nav_traffic),
                                        summary = traffic?.summary?.takeIf { it.isNotBlank() } ?: stringResource(if (trafficLoading) Res.string.proj_nav_loading else Res.string.proj_nav_traffic_unavailable),
                                    )
                                }
                            }
                        }
                        item { BasicComponent(title = stringResource(Res.string.proj_nav_cast), summary = castStatus) }
                    }
                }
            } else if (results.isEmpty() && searchResults == null && !searching) {
                item(key = "projection_no_destination") {
                    EmptyState(title = stringResource(Res.string.proj_nav_no_destination), modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp))
                }
            }
        } else {
            item(key = "projection_cruise") {
                PreferenceCategory(title = navigationTabLabels[1])
                RowsCard {
                    item { BasicComponent(title = stringResource(if (origin != null) Res.string.proj_nav_cruise_ready else Res.string.proj_nav_cruise_unavailable), summary = castStatus) }
                }
            }
        }
        item(key = "projection_logs") {
            ProjectionLogCard(
                lines = visibleLogs,
                onCopy = {
                    scope.launch {
                        if (visibleLogs.isNotEmpty()) media.copyText(visibleLogs.joinToString("\n"))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item(key = "projection_tail") {
            Spacer(Modifier.height(96.dp))
        }
    }
}

@Composable
private fun ProjectionMapCanvas(
    historyHost: HistoryHostPort?, identity: AppFeatureIdentity?, origin: HistoryMapPoint?, destination: ProjectionNavPlace?,
    route: ProjectionNavRoute?, labels: ProjectionMapLabels, traffic: List<ProjectionNavTrafficRoad>,
    placeholder: String, dark: Boolean, zoom: Double, heading: Double?, headingMode: ProjectionMapHeadingMode = ProjectionMapHeadingMode.Route, interactive: Boolean,
    cameraAction: ProjectionMapCameraAction, cameraActionId: Int, rounded: Boolean, modifier: Modifier,
    onCameraIdle: (Double, Double) -> Unit = { _, _ -> },
    targetScreenX: Float = 0.5f,
    targetScreenY: Float = 0.5f,
    cameraPaused: Boolean = false,
    onUserGesture: (() -> Unit)? = null,
    onOriginPosition: ((Float, Float) -> Unit)? = null,
) {
    Box(modifier.then(if (rounded) Modifier.clip(RoundedCornerShape(14.dp)) else Modifier).background(if (dark) Color(0xFF07131F) else Color(0xFFE5EFF2))) {
        if (historyHost != null && identity != null && origin != null) {
            historyHost.ProjectionMap3D(
                ProjectionMapRequest(
                    identity = identity, visible = true, origin = origin, destination = destination,
                    route = route?.points.orEmpty(), labels = labels, dark = dark, interactive = interactive,
                    zoom = zoom, headingDegrees = heading, resetKey = 0, traffic = traffic,
                    cameraAction = cameraAction, cameraActionId = cameraActionId, headingMode = headingMode,
                    targetScreenX = targetScreenX, targetScreenY = targetScreenY, onCameraIdle = onCameraIdle,
                    cameraPaused = cameraPaused, onUserGesture = onUserGesture, onOriginPosition = onOriginPosition,
                ),
                Modifier.fillMaxSize(),
            )
        } else {
            Text(
                placeholder,
                Modifier.align(Alignment.Center).padding(16.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
            )
        }
    }
}

private enum class ProjectionManeuver { Straight, SlightLeft, Left, SharpLeft, SlightRight, Right, SharpRight, UTurn, Roundabout, Arrive, Unknown }

private fun projectionManeuver(action: String, instruction: String): ProjectionManeuver {
    val text = (action + " " + instruction).lowercase()
    return when {
        listOf("arrive", "到达", "抵达", "终点").any { it in text } -> ProjectionManeuver.Arrive
        listOf("roundabout", "环岛").any { it in text } -> ProjectionManeuver.Roundabout
        listOf("uturn", "u-turn", "u turn", "掉头", "调头").any { it in text } -> ProjectionManeuver.UTurn
        listOf("sharp_left", "sharp left", "急左").any { it in text } -> ProjectionManeuver.SharpLeft
        listOf("sharp_right", "sharp right", "急右").any { it in text } -> ProjectionManeuver.SharpRight
        listOf("slight_left", "slight left", "向左前方", "靠左", "稍向左").any { it in text } -> ProjectionManeuver.SlightLeft
        listOf("slight_right", "slight right", "向右前方", "靠右", "稍向右").any { it in text } -> ProjectionManeuver.SlightRight
        listOf("left", "左转", "向左").any { it in text } -> ProjectionManeuver.Left
        listOf("right", "右转", "向右").any { it in text } -> ProjectionManeuver.Right
        listOf("straight", "直行").any { it in text } -> ProjectionManeuver.Straight
        else -> ProjectionManeuver.Unknown
    }
}

private fun ProjectionNavFix.speedText() = speedKph?.let { if (it > 0.0 && it < 1.0) "<1" else it.roundToInt().toString() }

private data class ProjectionFrameData(
    val origin: HistoryMapPoint,
    val speedText: String?,
    val route: ProjectionNavRoute?,
    val notice: String?,
    val phoneHeading: Double?,
    val overview: Boolean,
    val traffic: List<ProjectionNavTrafficRoad>,
    val labels: ProjectionMapLabels,
    val cameraActionId: Int,
)

@Composable
private fun projectionDistanceLabel(meters: Long): String {
    if (meters <= 0L) return ""
    return if (meters < 1000L) stringResource(Res.string.proj_nav_distance_m, meters.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    else stringResource(Res.string.proj_nav_distance_km, projectionKilometers(meters))
}

private fun projectionDirectionName(degrees: Double): String {
    val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val normalized = ((degrees % 360.0) + 360.0) % 360.0
    return names[(((normalized + 22.5) / 45.0).toInt()) % 8]
}

private data class ProjectionHudTexts(
    val guidanceDistance: String,
    val guidanceTitle: String,
    val maneuver: ProjectionManeuver,
    val tripTitle: String,
    val tripDetail: String,
    val speedUnit: String,
    val overviewLabel: String,
    val recenterLabel: String,
    val headingPhoneLabel: String,
    val headingRouteLabel: String,
    val headingNorthLabel: String,
)

private inline fun projectionHudTexts(
    destinationMode: Boolean,
    route: ProjectionNavRoute?,
    selectedPlace: ProjectionNavPlace?,
    routeLoading: Boolean,
    routeFailed: Boolean,
    cityStatus: String,
    routeNotice: String?,
    text: (StringResource) -> String,
    format: (StringResource, String) -> String,
    meters: (StringResource, Int) -> String,
    summary: (Int, String) -> String,
): ProjectionHudTexts {
    val outputRoute = route.takeIf { destinationMode }
    val arrived = outputRoute?.distanceMeters == 0L
    val step = outputRoute?.steps?.firstOrNull()?.takeUnless { arrived || routeNotice != null }
    val maneuver = step?.let { projectionManeuver(it.action, it.instruction) }
        ?: when {
            arrived -> ProjectionManeuver.Arrive
            destinationMode -> ProjectionManeuver.Unknown
            else -> ProjectionManeuver.Straight
        }
    val guidanceDistance = step?.takeIf { it.distanceMeters > 0L }?.let { value ->
        if (value.distanceMeters >= 1000L) format(Res.string.proj_nav_hud_distance_km, projectionKilometers(value.distanceMeters))
        else meters(Res.string.proj_nav_hud_distance_m, value.distanceMeters.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }.orEmpty()
    val guidanceTitle = when {
        routeNotice != null -> routeNotice
        arrived -> text(Res.string.proj_nav_maneuver_arrive)
        step != null -> step.road.ifBlank { text(Res.string.proj_nav_hud_unnamed_road) }
        !destinationMode -> text(Res.string.proj_nav_cruise_tab)
        routeLoading -> text(Res.string.proj_nav_loading)
        routeFailed -> text(Res.string.proj_nav_route_failed)
        selectedPlace != null -> text(Res.string.proj_nav_route_ready)
        else -> text(Res.string.proj_nav_route_not_ready)
    }
    val minutes = outputRoute?.durationSeconds?.div(60L)?.coerceAtLeast(1L)?.toInt()
    val tripDistance = outputRoute?.let { value ->
        if (value.distanceMeters >= 1000L) format(Res.string.proj_nav_hud_trip_distance_km, projectionKilometers(value.distanceMeters))
        else meters(Res.string.proj_nav_hud_trip_distance_m, value.distanceMeters.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }.orEmpty()
    val tripTitle = when {
        arrived -> text(Res.string.proj_nav_maneuver_arrive)
        outputRoute != null && minutes != null -> summary(minutes, tripDistance)
        !destinationMode -> text(Res.string.proj_nav_cruise_tab)
        routeLoading -> text(Res.string.proj_nav_loading)
        routeFailed -> text(Res.string.proj_nav_route_failed)
        selectedPlace != null -> selectedPlace.name
        else -> text(Res.string.proj_nav_route_not_ready)
    }
    val tripDetail = if (outputRoute != null && minutes != null) {
        val clock = formatHomeLocalDateTime(kotlin.time.Clock.System.now().toEpochMilliseconds() + outputRoute.durationSeconds * 1000L, "HH:mm")
        val hour = clock.substring(0, 2).toIntOrNull() ?: 0
        val display = (((hour + 11) % 12) + 1).toString() + clock.substring(2)
        val period = when (hour) {
            in 5..11 -> format(Res.string.proj_nav_hud_arrival_morning, display)
            in 12..17 -> format(Res.string.proj_nav_hud_arrival_afternoon, display)
            in 18..23 -> format(Res.string.proj_nav_hud_arrival_evening, display)
            else -> format(Res.string.proj_nav_hud_arrival_night, display)
        }
        format(Res.string.proj_nav_hud_arrival_detail, period)
    } else when {
        !destinationMode -> cityStatus.ifBlank { text(Res.string.proj_nav_cruise_preview) }
        routeLoading -> selectedPlace?.name ?: text(Res.string.proj_nav_preview_empty_hint)
        routeFailed -> selectedPlace?.name ?: text(Res.string.proj_nav_route_failed)
        else -> selectedPlace?.name ?: text(Res.string.proj_nav_route_not_ready)
    }
    return ProjectionHudTexts(
        guidanceDistance = guidanceDistance,
        guidanceTitle = guidanceTitle,
        maneuver = maneuver,
        tripTitle = tripTitle,
        tripDetail = tripDetail,
        speedUnit = text(Res.string.proj_nav_speed_unit),
        overviewLabel = text(Res.string.proj_nav_overview),
        recenterLabel = text(Res.string.proj_nav_recenter),
        headingPhoneLabel = text(Res.string.proj_nav_heading_phone),
        headingRouteLabel = text(Res.string.proj_nav_heading_route),
        headingNorthLabel = text(Res.string.proj_nav_heading_north),
    )
}

@Composable
private fun ProjectionHudLine(
    text: String, size: Float, color: Color, modifier: Modifier,
    weight: FontWeight = FontWeight.Bold, align: TextAlign = TextAlign.Start, minimum: Float = 0.60f,
) {
    val maxSize = with(LocalDensity.current) { size.dp.toSp() }
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        BasicText(
            text, Modifier.fillMaxWidth(), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            style = COUITheme.textStyles.bodyM.copy(color = color, textAlign = align, fontWeight = weight, lineHeight = TextUnit.Unspecified),
            autoSize = TextAutoSize.StepBased(minFontSize = maxSize * minimum, maxFontSize = maxSize, stepSize = 1.sp),
        )
    }
}

@Composable
private fun ProjectionHudGuidanceCard(
    texts: ProjectionHudTexts, hud: ProjectionHudLayout, foreground: Color, accent: Color, surface: Color, modifier: Modifier,
) {
    val scale = hud.cardScale
    val shape = RoundedCornerShape(hud.corner.dp)
    Column(modifier.clip(shape).background(surface).border(hud.border.dp, foreground.copy(alpha = 0.13f), shape)
        .padding(horizontal = hud.cardInset.dp, vertical = (hud.cardInset / 2f).dp)) {
        Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(hud.cardInset.dp)) {
            if (texts.maneuver != ProjectionManeuver.Unknown) {
                ProjectionManeuverIcon(texts.maneuver, accent, Modifier.size(hud.leadingSize.dp))
            }
            val distance = texts.guidanceDistance
            ProjectionHudLine(distance.ifBlank { texts.guidanceTitle }, (if (distance.isBlank()) 46f else 92f) * scale,
                foreground, Modifier.weight(1f).fillMaxHeight(), minimum = 0.42f)
        }
        if (texts.guidanceDistance.isNotEmpty()) {
            ProjectionHudLine(texts.guidanceTitle, 44f * scale, foreground, Modifier.fillMaxWidth().height((60f * scale).dp), minimum = 0.74f)
        }
    }
}

@Composable
private fun ProjectionHudTripCard(
    texts: ProjectionHudTexts, hud: ProjectionHudLayout, foreground: Color, muted: Color, surface: Color,
    onExit: () -> Unit, modifier: Modifier,
) {
    val scale = hud.cardScale
    val shape = RoundedCornerShape(hud.corner.dp)
    val exitLabel = stringResource(Res.string.proj_nav_exit)
    Row(modifier.clip(shape).background(surface).border(hud.border.dp, foreground.copy(alpha = 0.13f), shape)
        .padding(horizontal = hud.cardInset.dp, vertical = (hud.cardInset / 2f).dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(hud.cardInset.dp)) {
        Box(Modifier.width(hud.leadingSize.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(maxOf(48.dp, (72f * scale).dp)).clip(shape).background(foreground.copy(alpha = 0.11f))
                .clickable(role = Role.Button, onClick = onExit), contentAlignment = Alignment.Center) {
                Icon(COUIIcons.Close, contentDescription = exitLabel, tint = foreground, modifier = Modifier.fillMaxSize(0.52f))
            }
        }
        Column(Modifier.weight(1f)) {
            ProjectionHudLine(texts.tripTitle, 46f * scale, foreground, Modifier.weight(0.56f).fillMaxWidth(), minimum = 0.52f)
            ProjectionHudLine(texts.tripDetail, 34f * scale, muted, Modifier.weight(0.44f).fillMaxWidth(), FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ProjectionHudSpeedBubble(
    speed: String?, unit: String, scale: Float, foreground: Color, muted: Color, surface: Color, modifier: Modifier,
) {
    val description = if (speed == null) stringResource(Res.string.proj_nav_speed_unavailable)
        else stringResource(Res.string.proj_nav_speed) + " $speed $unit"
    Column(modifier.clip(CircleShape).background(surface).border((4f * scale).dp, Color(0xFF328AFF), CircleShape)
        .clearAndSetSemantics { contentDescription = description }
        .padding(horizontal = (10f * scale).dp, vertical = (14f * scale).dp)) {
        ProjectionHudLine(speed ?: "--", 68f * scale, foreground, Modifier.fillMaxWidth().weight(0.72f), FontWeight.ExtraBold, TextAlign.Center)
        ProjectionHudLine(unit, 23f * scale, muted, Modifier.fillMaxWidth().weight(0.28f), FontWeight.SemiBold, TextAlign.Center)
    }
}

@Composable
private fun ProjectionHudButton(
    icon: ProjectionHudIcon, label: String, hud: ProjectionHudLayout, tint: Color, surface: Color, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(hud.corner.dp)
    Box(Modifier.size(hud.controlWidth.dp, hud.buttonSize.dp).clip(shape).background(surface)
        .border(hud.border.dp, tint.copy(alpha = 0.24f), shape)
        .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size((hud.buttonSize * ProjectionHudIcon.SIZE_FRACTION).dp)) {
            scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
                drawPath(icon.path, tint, style = Stroke(ProjectionHudIcon.STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

@Composable
private fun ProjectionHudOriginCompass(
    heading: Double,
    scale: Float,
    foreground: Color,
    modifier: Modifier,
) {
    val size = (182f * scale).dp
    val labelBoxSize = (36f * scale).dp
    val density = LocalDensity.current
    val fontSize = with(density) { (24f * scale).dp.toSp() }
    val boxPx = with(density) { size.toPx() }
    val labelBoxPx = with(density) { labelBoxSize.toPx() }
    val gapPx = with(density) { 2.dp.toPx() }
    val radiusPx = boxPx / 2f - labelBoxPx / 2f - gapPx
    Box(modifier.size(size)) {
        Canvas(Modifier.matchParentSize()) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val ringRadius = this.size.minDimension / 2f - labelBoxPx / 2f
            drawCircle(foreground.copy(alpha = 0.28f), radius = ringRadius, center = center, style = Stroke(width = 1.5.dp.toPx()))
        }
        listOf("N" to Color(0xFFFF5A5F), "E" to foreground, "S" to foreground, "W" to foreground).forEachIndexed { index, (label, color) ->
            val angle = (-heading + index * 90.0) * PI / 180.0
            val x = (boxPx / 2f + radiusPx * sin(angle)).toFloat() - labelBoxPx / 2f
            val y = (boxPx / 2f - radiusPx * cos(angle)).toFloat() - labelBoxPx / 2f
            Box(
                Modifier.align(Alignment.TopStart).offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(labelBoxSize),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = COUITheme.textStyles.bodyM.copy(fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.Bold),
                    color = color,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ProjectionManeuverIcon(maneuver: ProjectionManeuver, tint: Color, modifier: Modifier) {
    if (maneuver == ProjectionManeuver.Arrive) {
        Icon(COUIIcons.Location, contentDescription = null, tint = tint, modifier = modifier)
        return
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val strokeWidth = w * 0.1f
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun arrowHead(tip: Offset, dirX: Float, dirY: Float) {
            val length = w * 0.22f
            val perpX = -dirY
            val perpY = dirX
            val baseX = tip.x - dirX * length
            val baseY = tip.y - dirY * length
            drawLine(tint, tip, Offset(baseX + perpX * length * 0.65f, baseY + perpY * length * 0.65f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
            drawLine(tint, tip, Offset(baseX - perpX * length * 0.65f, baseY - perpY * length * 0.65f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
        }
        val path = Path()
        when (maneuver) {
            ProjectionManeuver.Straight, ProjectionManeuver.Unknown -> {
                path.moveTo(w * 0.5f, h * 0.88f)
                path.lineTo(w * 0.5f, h * 0.3f)
                drawPath(path, tint, style = stroke)
                arrowHead(Offset(w * 0.5f, h * 0.12f), 0f, -1f)
            }
            ProjectionManeuver.Left, ProjectionManeuver.SharpLeft -> {
                val turnY = if (maneuver == ProjectionManeuver.SharpLeft) h * 0.42f else h * 0.5f
                val endX = if (maneuver == ProjectionManeuver.SharpLeft) w * 0.24f else w * 0.3f
                path.moveTo(w * 0.58f, h * 0.88f)
                path.lineTo(w * 0.58f, turnY)
                path.lineTo(endX + w * 0.14f, turnY)
                drawPath(path, tint, style = stroke)
                arrowHead(Offset(endX, turnY), -1f, 0f)
            }
            ProjectionManeuver.Right, ProjectionManeuver.SharpRight -> {
                val turnY = if (maneuver == ProjectionManeuver.SharpRight) h * 0.42f else h * 0.5f
                val endX = if (maneuver == ProjectionManeuver.SharpRight) w * 0.76f else w * 0.7f
                path.moveTo(w * 0.42f, h * 0.88f)
                path.lineTo(w * 0.42f, turnY)
                path.lineTo(endX - w * 0.14f, turnY)
                drawPath(path, tint, style = stroke)
                arrowHead(Offset(endX, turnY), 1f, 0f)
            }
            ProjectionManeuver.SlightLeft -> {
                path.moveTo(w * 0.66f, h * 0.88f)
                path.lineTo(w * 0.66f, h * 0.58f)
                path.lineTo(w * 0.36f, h * 0.32f)
                drawPath(path, tint, style = stroke)
                arrowHead(Offset(w * 0.24f, h * 0.21f), -0.74f, -0.67f)
            }
            ProjectionManeuver.SlightRight -> {
                path.moveTo(w * 0.34f, h * 0.88f)
                path.lineTo(w * 0.34f, h * 0.58f)
                path.lineTo(w * 0.64f, h * 0.32f)
                drawPath(path, tint, style = stroke)
                arrowHead(Offset(w * 0.76f, h * 0.21f), 0.74f, -0.67f)
            }
            ProjectionManeuver.UTurn -> {
                path.moveTo(w * 0.3f, h * 0.88f)
                path.lineTo(w * 0.3f, h * 0.34f)
                path.lineTo(w * 0.7f, h * 0.34f)
                path.lineTo(w * 0.7f, h * 0.62f)
                drawPath(path, tint, style = stroke)
                arrowHead(Offset(w * 0.7f, h * 0.8f), 0f, 1f)
            }
            ProjectionManeuver.Roundabout -> {
                drawCircle(tint, radius = w * 0.28f, center = Offset(w * 0.5f, h * 0.56f), style = Stroke(width = strokeWidth))
                drawLine(tint, Offset(w * 0.5f, h * 0.88f), Offset(w * 0.5f, h * 0.72f), strokeWidth = strokeWidth, cap = StrokeCap.Round)
                arrowHead(Offset(w * 0.68f, h * 0.3f), 0.72f, -0.7f)
            }
            ProjectionManeuver.Arrive -> Unit
        }
    }
}

@Composable
private fun projectionAwayText(origin: HistoryMapPoint?, target: HistoryMapPoint): String {
    val meters = projectionDistanceMeters(origin, target)
    if (meters <= 0.0) return ""
    return if (meters < 1000.0) stringResource(Res.string.proj_nav_distance_m, meters.roundToInt())
        else stringResource(Res.string.proj_nav_distance_km, projectionKilometers(meters.toLong()))
}

internal fun projectionDistanceMeters(from: HistoryMapPoint?, to: HistoryMapPoint?): Double {
    if (from == null || to == null) return 0.0
    val lat1 = from.latitude * PI / 180.0
    val lat2 = to.latitude * PI / 180.0
    val dLat = lat2 - lat1
    val dLon = (to.longitude - from.longitude) * PI / 180.0
    val a = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
    return 6371000.0 * 2 * atan2(sqrt(a), sqrt(1 - a))
}

private fun projectionKilometers(distanceMeters: Long): String {
    val tenths = (distanceMeters / 100.0).roundToInt()
    return if (tenths % 10 == 0) (tenths / 10).toString() else (tenths / 10).toString() + "." + (tenths % 10)
}

private fun encodeProjectionPlace(place: ProjectionNavPlace): String = buildJsonObject {
    put("id", place.id)
    put("name", place.name)
    put("district", place.district)
    put("address", place.address)
    put("lat", place.point.latitude)
    put("lon", place.point.longitude)
    put("kind", place.kind.name)
}.toString()

private fun decodeProjectionPlace(raw: String): ProjectionNavPlace? {
    if (raw.isBlank()) return null
    val obj = try { Json.parseToJsonElement(raw) as? JsonObject } catch (_: Exception) { return null } ?: return null
    val id = (obj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val name = (obj["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val district = (obj["district"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val address = (obj["address"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val latitude = (obj["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
    val longitude = (obj["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null
    val kind = (obj["kind"] as? JsonPrimitive)?.contentOrNull
    return ProjectionNavPlace(id, name, district, address, HistoryMapPoint(latitude, longitude),
        ProjectionPlaceKind.entries.firstOrNull { it.name == kind } ?: ProjectionPlaceKind.Other)
}

private fun decodeProjectionHistory(raw: String): List<String> {
    val array = try { Json.parseToJsonElement(raw) as? JsonArray } catch (_: Exception) { return emptyList() } ?: return emptyList()
    return array.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { item -> item.isNotBlank() } }.take(8)
}

private fun projectionBearing(from: HistoryMapPoint?, to: HistoryMapPoint?): Double? {
    if (from == null || to == null) return null
    val lat1 = from.latitude * PI / 180.0
    val lat2 = to.latitude * PI / 180.0
    val deltaLon = (to.longitude - from.longitude) * PI / 180.0
    return (atan2(sin(deltaLon) * cos(lat2), cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(deltaLon)) * 180.0 / PI + 360.0) % 360.0
}
