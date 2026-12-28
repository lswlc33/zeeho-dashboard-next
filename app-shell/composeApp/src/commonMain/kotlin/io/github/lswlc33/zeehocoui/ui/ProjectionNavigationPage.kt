package io.github.lswlc33.zeehocoui.ui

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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.platform.MediaCapability
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.sanitizeProjectionLog
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.icon.extended.Close
import io.github.suqi8.coui.kmp.icon.extended.Location
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.atan2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@Composable
internal fun ProjectionNavigationPage(repository: AppRepository, state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val historyHost = LocalHistoryHostPort.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val identity = state.historyIdentity()
    val savedPreferences = remember(identity, historyHost) { historyHost?.projectionNavigationPreferences() ?: ProjectionNavigationPreferences() }
    var deviceOrigin by remember(identity) { mutableStateOf<HistoryMapPoint?>(null) }
    var positionLoading by remember(identity) { mutableStateOf(false) }
    var positionFailed by remember(identity) { mutableStateOf(false) }
    var positionRefresh by remember(identity) { mutableIntStateOf(0) }
    val origin = if (state.mapVisible) deviceOrigin else null
    val mediaSession = rememberAndroidMediaSession(repository)
    val media = mediaSession.host
    val mediaSnapshot by media.snapshot.collectAsState()
    val carLifeStatus = mediaSnapshot.carLife
    val carLifeAvailable = MediaCapability.CarLife in media.capabilities && identity != null
    val carConnected = carLifeStatus.text("connected") == "true"
    val carConnecting = carLifeStatus.text("connecting") == "true"
    val navigationRunning = carLifeStatus.text("navigationRunning") == "true"
    val carLifeBlocked = carLifeStatus.text("carLifeRunning") == "true" ||
        carLifeStatus.text("outputRunning") == "true"
    val logs = (carLifeStatus["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    var pageLogs by remember(identity) { mutableStateOf(emptyList<String>()) }
    var city by remember(identity) { mutableStateOf<ProjectionNavCity?>(null) }
    var cityLoading by remember(identity) { mutableStateOf(false) }
    var nearby by remember(identity) { mutableStateOf<List<ProjectionNavPlace>?>(null) }
    var nearbyLoading by remember(identity) { mutableStateOf(false) }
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
    var route by remember(identity) { mutableStateOf<ProjectionNavRoute?>(null) }
    var routeFailed by remember(identity) { mutableStateOf(false) }
    var routeLoading by remember(identity) { mutableStateOf(false) }
    var routeRetry by remember(identity) { mutableIntStateOf(0) }
    var modeIndex by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.mode.ordinal) }
    val mode = ProjectionNavMode.entries.getOrElse(modeIndex) { ProjectionNavMode.Driving }
    var themeIndex by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.theme) }
    var orientationIndex by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.orientation.ordinal) }
    var fullscreen by rememberSaveable(identity) { mutableStateOf(false) }
    var mapBearing by remember(identity) { mutableStateOf<Double?>(null) }
    var mapOverview by remember(identity) { mutableStateOf(false) }
    var mapDetached by remember(identity) { mutableStateOf(false) }
    var cameraActionId by remember(identity) { mutableIntStateOf(0) }
    var headingModeIndex by rememberSaveable(identity) { mutableIntStateOf(1) }
    var originScreenX by remember(identity) { mutableFloatStateOf(0.72f) }
    var originScreenY by remember(identity) { mutableFloatStateOf(0.64f) }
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
    val bearing = if (destinationMode) projectionBearing(origin, route?.points?.getOrNull(1) ?: selectedPlace?.point) else null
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
        val outputRoute = route.takeIf { destinationMode }
        val outputPlace = selectedPlace.takeIf { destinationMode }
        put("heading", projectionBearing(origin, outputRoute?.points?.getOrNull(1) ?: outputPlace?.point) ?: 0.0)
        put("distanceMeters", outputRoute?.distanceMeters ?: 0L)
        put("durationSeconds", outputRoute?.durationSeconds ?: 0L)
        origin?.let { point -> put("origin", buildJsonObject { put("lat", point.latitude); put("lon", point.longitude) }) }
        outputPlace?.let { place -> put("destination", buildJsonObject { put("lat", place.point.latitude); put("lon", place.point.longitude); put("name", place.name) }) }
        put("route", buildJsonArray { outputRoute?.points.orEmpty().forEach { point -> add(buildJsonObject { put("lat", point.latitude); put("lon", point.longitude) }) } })
        put("places", buildJsonArray { if (destinationMode) nearby.orEmpty().take(5).forEach { place -> add(buildJsonObject { put("lat", place.point.latitude); put("lon", place.point.longitude); put("name", place.name) }) } })
        put("cruise", !destinationMode)
        // The privacy switch travels with the frame arguments so the engine can refuse to
        // build map geometry even if another caller forgot to check it.
        put("mapVisible", state.mapVisible)
        outputRoute?.steps?.firstOrNull()?.let { step -> put("instruction", step.instruction); put("instructionDistance", step.distanceMeters); put("road", step.road) }
        put("action", hudTexts.maneuver.name)
        put("guidanceDistance", hudTexts.guidanceDistance)
        put("guidanceTitle", hudTexts.guidanceTitle)
        put("tripTitle", hudTexts.tripTitle)
        put("tripDetail", hudTexts.tripDetail)
        put("speedUnit", hudTexts.speedUnit)
        put("overviewLabel", if (mapOverview || mapDetached) hudTexts.recenterLabel else hudTexts.overviewLabel)
        put("headingMode", headingMode.name)
        put("headingPhoneLabel", hudTexts.headingPhoneLabel)
        put("headingRouteLabel", hudTexts.headingRouteLabel)
        put("headingNorthLabel", hudTexts.headingNorthLabel)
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
        if (origin == null || (destinationMode && (route == null || selectedPlace == null))) { logProjection("cast-start", "route-missing"); return }
        mediaSession.launch {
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
                routeReady = destinationMode && route != null,
                cruise = !destinationMode,
                frameArgs = args,
            )
            val started = host.project(currentIdentity, "start", content, args)
            logProjection("cast-start", if (started) "started" else "rejected")
            check(started)
        }
    }
    fun stopNavigation() {
        if (!carLifeAvailable || mediaSession.busy) return
        val currentIdentity = identity ?: return
        mediaSession.launch {
            logProjection("cast-stop", "requested")
            val stopped = host.project(currentIdentity, "stop")
            logProjection("cast-stop", if (stopped) "stopped" else "rejected")
            check(stopped)
        }
    }
    fun beginProjection(hudTexts: ProjectionHudTexts) {
        if (!carLifeAvailable || mediaSession.busy) return
        when {
            navigationRunning -> stopNavigation()
            else -> startNavigation(hudTexts)
        }
    }
    fun choosePlace(place: ProjectionNavPlace) {
        selectedPlaceRaw = encodeProjectionPlace(place)
        route = null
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
        scope.launch { listState.animateScrollToItem(1) }
    }
    fun clearDestination() {
        selectedPlaceRaw = ""
        route = null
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
        if (identity == null || !state.mapVisible || city == null || origin == null || historyHost == null) {
            logProjection("search-blocked", if (!state.mapVisible) "map-hidden" else "data-missing")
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
        scope.launch { listState.animateScrollToItem(1) }
    }

    LaunchedEffect(Unit) { logProjection("page-open", "opened") }
    LaunchedEffect(identity, state.mapVisible, positionRefresh) {
        if (identity == null || !state.mapVisible) { positionLoading = false; return@LaunchedEffect }
        positionLoading = true
        positionFailed = false
        val point = historyHost?.locateDevice()
        if (point != null) deviceOrigin = point
        positionFailed = point == null
        logProjection("device-position", if (point == null) "missing" else "ready")
        positionLoading = false
    }
    LaunchedEffect(identity, origin, state.mapVisible, historyHost) {
        cityLoading = false
        nearbyLoading = false
        if (!state.mapVisible || identity == null || origin == null || historyHost == null) {
            city = null; nearby = null; return@LaunchedEffect
        }
        city = null; nearby = null
        cityLoading = true
        val resolved = historyHost.projectionCity(identity, origin)
        if (!repository.featureIdentityCurrent(identity) || !repository.state.value.mapVisible) return@LaunchedEffect
        city = resolved
        cityLoading = false
        logProjection("city-result", if (resolved == null) "failed" else "ready")
        if (resolved == null) return@LaunchedEffect
        nearbyLoading = true
        val places = historyHost.nearbyProjectionPlaces(identity, origin)
        if (repository.featureIdentityCurrent(identity) && repository.state.value.mapVisible) {
            nearby = places
            nearbyLoading = false
            logProjection("nearby-result", if (places == null) "failed" else "ready")
        }
    }
    LaunchedEffect(identity, city, submittedQuery, searchNonce, historyHost, state.mapVisible) {
        val keyword = submittedQuery
        if (searchNonce == 0 || keyword.isBlank() || identity == null || city == null || historyHost == null || !state.mapVisible) {
            searchLoading = false
            return@LaunchedEffect
        }
        val currentCity = city ?: return@LaunchedEffect
        searchLoading = true
        searchFailed = false
        val result = historyHost.searchProjectionPlaces(identity, currentCity, keyword)
        if (repository.featureIdentityCurrent(identity) && repository.state.value.mapVisible && city == currentCity && submittedQuery == keyword) {
            searchResults = result
            searchFailed = result == null
            searchLoading = false
            logProjection("search-result", if (result == null) "failed" else "ready")
        }
    }
    LaunchedEffect(identity, origin, selectedPlace, mode, historyHost, state.mapVisible, routeRetry, destinationMode) {
        if (!destinationMode) {
            routeLoading = false
            routeFailed = false
            return@LaunchedEffect
        }
        val destination = selectedPlace
        routeLoading = false
        routeFailed = false
        if (destination == null) { route = null; return@LaunchedEffect }
        if (identity == null || origin == null || historyHost == null || !state.mapVisible) { route = null; return@LaunchedEffect }
        route = null
        routeLoading = true
        val capturedMode = mode
        logProjection("route-start", "requested")
        val result = historyHost.planProjectionRoute(identity, origin, destination.point, capturedMode)
        if (repository.featureIdentityCurrent(identity) && repository.state.value.mapVisible && selectedPlace == destination && mode == capturedMode) {
            route = result
            if (result != null && result.usedMode != capturedMode) logProjection("route-mode", "fallback")
            routeFailed = result == null
            routeLoading = false
            logProjection("route-result", if (result == null) "failed" else "ready")
        }
    }
    LaunchedEffect(identity, route, historyHost, state.mapVisible) {
        val currentRoute = route
        traffic = null
        trafficLoading = false
        if (!state.mapVisible || identity == null || historyHost == null || currentRoute == null || currentRoute.points.size < 2) return@LaunchedEffect
        trafficLoading = true
        val result = historyHost.projectionTraffic(identity, currentRoute.points)
        if (repository.featureIdentityCurrent(identity) && repository.state.value.mapVisible && route == currentRoute) {
            traffic = result
            trafficLoading = false
            logProjection("traffic-result", if (result == null) "failed" else "ready")
        }
    }
    val currentRoute = route
    val currentCityName = city?.name
    val cityStatus = when {
        !state.mapVisible -> stringResource(Res.string.proj_nav_need_map_visible)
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
    val searchReady = state.mapVisible && identity != null && city != null && origin != null && historyHost != null
    val canStartNavigation = carLifeAvailable && !mediaSession.busy && state.mapVisible && origin != null &&
        if (destinationMode) selectedPlace != null && currentRoute != null && !routeLoading else true
    val hudTexts = projectionHudTexts(destinationMode, currentRoute, selectedPlace, routeLoading, routeFailed, cityStatus)

    LaunchedEffect(navigationTab) {
        if (!destinationMode) {
            searching = false
            keyboardController?.hide()
        }
    }
    val previewReady = state.mapVisible && identity != null && historyHost != null && origin != null
    val registerBack = LocalRideBackHandler.current
    val closeFullscreen = rememberUpdatedState { fullscreen = false }
    DisposableEffect(fullscreen, registerBack) {
        if (fullscreen) registerBack { closeFullscreen.value() }
        // 退出全屏时无条件释放返回处理；onDispose 读到的已是新状态，不能用它判断。
        onDispose { registerBack(null) }
    }
    LaunchedEffect(fullscreen) {
        if (fullscreen) {
            mapBearing = null
            mapOverview = false
            mapDetached = false
            cameraActionId++
            originScreenX = 0.72f
            originScreenY = 0.64f
        }
    }
    if (fullscreen) {
        DisposableEffect(historyHost, savedPreferences.orientation) {
            historyHost?.setProjectionFullscreen(true, savedPreferences.orientation.name.lowercase())
            onDispose { historyHost?.setProjectionFullscreen(false) }
        }
        val deviceHeading = historyHost?.rememberDeviceHeading()?.value
        val mapHeading = when (headingMode) {
            ProjectionMapHeadingMode.Phone -> deviceHeading ?: bearing ?: 0.0
            else -> bearing ?: 0.0
        }
        val heading = ((mapBearing ?: bearing ?: 0.0) % 360.0 + 360.0) % 360.0
        val hudSurface = if (dark) Color(0xF7070B12) else Color(0xF7FFFFFF)
        val hudForeground = if (dark) Color.White else Color(0xFF0B1520)
        val hudMuted = hudForeground.copy(alpha = 0.72f)
        Box(Modifier.fillMaxSize().background(if (dark) Color(0xFF07131F) else Color(0xFFE5EFF2))) {
            ProjectionMapCanvas(
                historyHost,
                identity,
                origin,
                selectedPlace.takeIf { destinationMode },
                currentRoute.takeIf { destinationMode },
                emptyList(),
                if (destinationMode) traffic?.roads.orEmpty() else emptyList(),
                state.mapVisible,
                dark,
                18.2,
                mapHeading,
                headingMode,
                true,
                if (mapOverview) ProjectionMapCameraAction.Overview else ProjectionMapCameraAction.Follow,
                cameraActionId,
                false,
                Modifier.fillMaxSize(),
                onCameraIdle = { value, _ -> mapBearing = value },
                targetScreenX = 0.72f,
                targetScreenY = 0.64f,
                cameraPaused = mapDetached,
                onUserGesture = { mapDetached = true },
                onOriginPosition = { x, y ->
                    originScreenX = x
                    originScreenY = y
                },
            )
            if (previewReady) {
                BoxWithConstraints(Modifier.matchParentSize()) {
                    val compact = maxHeight < 360.dp
                    val compassSize = if (compact) 128.dp else 156.dp
                    if (originScreenX in -0.05f..1.05f && originScreenY in -0.05f..1.05f) {
                        val x = (maxWidth * originScreenX - compassSize / 2f)
                            .coerceIn(0.dp, (maxWidth - compassSize).coerceAtLeast(0.dp))
                        val y = (maxHeight * originScreenY - compassSize / 2f)
                            .coerceIn(0.dp, (maxHeight - compassSize).coerceAtLeast(0.dp))
                        ProjectionHudOriginCompass(
                            heading = heading,
                            compact = compact,
                            foreground = hudForeground,
                            modifier = Modifier.offset(x = x, y = y),
                        )
                    }
                }
            }
            BoxWithConstraints(
                Modifier.matchParentSize().statusBarsPadding().navigationBarsPadding().padding(16.dp),
            ) {
                val compact = maxHeight < 360.dp
                val halfWidth = maxWidth * 0.5f
                ProjectionHudGuidanceCard(
                    texts = hudTexts,
                    compact = compact,
                    foreground = hudForeground,
                    surface = hudSurface,
                    modifier = Modifier.align(Alignment.TopStart).width(halfWidth),
                )
                ProjectionHudTripCard(
                    texts = hudTexts,
                    compact = compact,
                    foreground = hudForeground,
                    muted = hudMuted,
                    surface = hudSurface,
                    onExit = {
                        fullscreen = false
                        mapBearing = null
                        mapOverview = false
                        mapDetached = false
                    },
                    modifier = Modifier.align(Alignment.BottomStart).width(halfWidth),
                )
                Column(
                    modifier = Modifier.align(Alignment.TopEnd).width(if (compact) 136.dp else 160.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                ) {
                    ProjectionHudSpeedBubble(compact, hudSurface, hudForeground, hudMuted)
                    ProjectionHudOverviewButton(
                        label = if (mapOverview || mapDetached) hudTexts.recenterLabel else hudTexts.overviewLabel,
                        compact = compact,
                        foreground = hudForeground,
                        surface = hudSurface,
                        onClick = {
                            when {
                                mapOverview -> {
                                    mapOverview = false
                                    mapDetached = false
                                }
                                mapDetached -> mapDetached = false
                                else -> mapOverview = true
                            }
                            cameraActionId++
                        },
                    )
                    ProjectionHudHeadingSwitch(
                        labels = listOf(hudTexts.headingPhoneLabel, hudTexts.headingRouteLabel, hudTexts.headingNorthLabel),
                        selected = headingModeIndex,
                        compact = compact,
                        foreground = hudForeground,
                        muted = hudMuted,
                        surface = hudSurface,
                        onSelect = { index ->
                            headingModeIndex = index
                            mapOverview = false
                            mapDetached = false
                            cameraActionId++
                        },
                    )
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
                        onClick = { beginProjection(hudTexts) },
                        icon = COUIIcons.ScreenMirroring,
                        label = stringResource(if (navigationRunning) Res.string.proj_nav_cast_stop else Res.string.vp_project_now),
                        enabled = canStartNavigation || navigationRunning,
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
                        ProjectionMapCanvas(
                            historyHost, identity, origin,
                            selectedPlace.takeIf { destinationMode },
                            currentRoute.takeIf { destinationMode },
                            if (destinationMode) nearby.orEmpty() else emptyList(),
                            if (destinationMode) traffic?.roads.orEmpty() else emptyList(),
                            state.mapVisible, dark, 16.3, bearing, ProjectionMapHeadingMode.Route, false,
                            ProjectionMapCameraAction.None, 0, false, Modifier.fillMaxSize(),
                        )
                        if (previewReady) {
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
        val needsMapSettings = !state.mapVisible
        val needsLocationRetry = origin == null && !positionLoading && state.mapVisible && identity != null
        if (needsMapSettings || needsLocationRetry) {
            item(key = "projection_navigation_settings") {
                PreferenceCategory(title = stringResource(Res.string.proj_nav_settings))
                RowsCard {
                    if (needsMapSettings) item {
                        BasicComponent(
                            title = stringResource(Res.string.proj_nav_open_map_settings),
                            summary = stringResource(Res.string.proj_nav_open_map_settings_hint),
                            onClick = { scope.launch { repository.setMapVisible(true) } },
                        )
                    }
                    if (needsLocationRetry) item {
                        BasicComponent(
                            title = stringResource(Res.string.proj_nav_location_retry),
                            summary = stringResource(Res.string.proj_nav_location_missing),
                            onClick = { positionRefresh++ },
                            endActions = {
                                Text(
                                    stringResource(Res.string.proj_nav_location_settings),
                                    Modifier.clip(RoundedCornerShape(50)).clickable { historyHost?.openLocationSettings() }.padding(horizontal = 12.dp, vertical = 8.dp),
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
            if (state.mapVisible && selectedPlace != null) {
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
                                        title = stringResource(Res.string.proj_nav_route_ready),
                                        endActions = { Text(stringResource(Res.string.proj_nav_route_distance, currentRoute.distanceMeters.toInt(), (currentRoute.durationSeconds / 60).toInt()), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelTertiary) },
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
            } else if (state.mapVisible && results.isEmpty() && searchResults == null && !searching) {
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
    route: ProjectionNavRoute?, places: List<ProjectionNavPlace>, traffic: List<ProjectionNavTrafficRoad>,
    mapVisible: Boolean, dark: Boolean, zoom: Double, heading: Double?, headingMode: ProjectionMapHeadingMode = ProjectionMapHeadingMode.Route, interactive: Boolean,
    cameraAction: ProjectionMapCameraAction, cameraActionId: Int, rounded: Boolean, modifier: Modifier,
    onCameraIdle: (Double, Double) -> Unit = { _, _ -> },
    targetScreenX: Float = 0.5f,
    targetScreenY: Float = 0.5f,
    cameraPaused: Boolean = false,
    onUserGesture: (() -> Unit)? = null,
    onOriginPosition: ((Float, Float) -> Unit)? = null,
) {
    val mapped = mapVisible && historyHost != null && identity != null && origin != null
    Box(modifier.then(if (rounded) Modifier.clip(RoundedCornerShape(14.dp)) else Modifier).background(if (dark) Color(0xFF07131F) else Color(0xFFE5EFF2))) {
        if (mapped) {
            historyHost.ProjectionMap3D(
                ProjectionMapRequest(
                    identity = identity, visible = mapVisible, origin = origin, destination = destination,
                    route = route?.points.orEmpty(), places = places, dark = dark, interactive = interactive,
                    zoom = zoom, headingDegrees = heading, resetKey = 0, traffic = traffic,
                    cameraAction = cameraAction, cameraActionId = cameraActionId, headingMode = headingMode,
                    targetScreenX = targetScreenX, targetScreenY = targetScreenY, onCameraIdle = onCameraIdle,
                    cameraPaused = cameraPaused, onUserGesture = onUserGesture, onOriginPosition = onOriginPosition,
                ),
                Modifier.fillMaxSize(),
            )
            Text(
                "© OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors",
                Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 6.dp),
                style = COUITheme.textStyles.bodyXS.copy(fontSize = 8.sp),
                color = if (dark) Color.White.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.5f),
                maxLines = 1,
            )
        } else {
            Text(
                stringResource(if (mapVisible) Res.string.proj_nav_data_unavailable else Res.string.proj_nav_need_map_visible),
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

@Composable
private fun projectionManeuverTitle(maneuver: ProjectionManeuver): String = stringResource(
    when (maneuver) {
        ProjectionManeuver.Straight -> Res.string.proj_nav_maneuver_straight
        ProjectionManeuver.SlightLeft -> Res.string.proj_nav_maneuver_slight_left
        ProjectionManeuver.Left -> Res.string.proj_nav_maneuver_left
        ProjectionManeuver.SharpLeft -> Res.string.proj_nav_maneuver_sharp_left
        ProjectionManeuver.SlightRight -> Res.string.proj_nav_maneuver_slight_right
        ProjectionManeuver.Right -> Res.string.proj_nav_maneuver_right
        ProjectionManeuver.SharpRight -> Res.string.proj_nav_maneuver_sharp_right
        ProjectionManeuver.UTurn -> Res.string.proj_nav_maneuver_uturn
        ProjectionManeuver.Roundabout -> Res.string.proj_nav_maneuver_roundabout
        ProjectionManeuver.Arrive -> Res.string.proj_nav_maneuver_arrive
        ProjectionManeuver.Unknown -> Res.string.proj_nav_maneuver_unknown
    }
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

@Composable
private fun projectionHudTexts(
    destinationMode: Boolean,
    route: ProjectionNavRoute?,
    selectedPlace: ProjectionNavPlace?,
    routeLoading: Boolean,
    routeFailed: Boolean,
    cityStatus: String,
): ProjectionHudTexts {
    val outputRoute = route.takeIf { destinationMode }
    val step = outputRoute?.steps?.firstOrNull()
    val maneuver = step?.let { projectionManeuver(it.action, it.instruction) }
        ?: if (destinationMode) ProjectionManeuver.Unknown else ProjectionManeuver.Straight
    val guidanceDistance = step?.takeIf { it.distanceMeters > 0L }?.let { value ->
        if (value.distanceMeters >= 1000L) stringResource(Res.string.proj_nav_hud_distance_km, projectionKilometers(value.distanceMeters))
        else stringResource(Res.string.proj_nav_hud_distance_m, value.distanceMeters.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }.orEmpty()
    val guidanceTitle = when {
        step != null -> step.road.ifBlank { stringResource(Res.string.proj_nav_hud_unnamed_road) }
        !destinationMode -> stringResource(Res.string.proj_nav_cruise_tab)
        routeLoading -> stringResource(Res.string.proj_nav_loading)
        routeFailed -> stringResource(Res.string.proj_nav_route_failed)
        selectedPlace != null -> stringResource(Res.string.proj_nav_route_ready)
        else -> stringResource(Res.string.proj_nav_route_not_ready)
    }
    val minutes = outputRoute?.durationSeconds?.div(60L)?.coerceAtLeast(1L)?.toInt()
    val tripDistance = outputRoute?.let { value ->
        if (value.distanceMeters >= 1000L) stringResource(Res.string.proj_nav_hud_trip_distance_km, projectionKilometers(value.distanceMeters))
        else stringResource(Res.string.proj_nav_hud_trip_distance_m, value.distanceMeters.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }.orEmpty()
    val tripTitle = when {
        outputRoute != null && minutes != null -> stringResource(Res.string.proj_nav_hud_trip_summary, minutes, tripDistance)
        !destinationMode -> stringResource(Res.string.proj_nav_cruise_tab)
        routeLoading -> stringResource(Res.string.proj_nav_loading)
        routeFailed -> stringResource(Res.string.proj_nav_route_failed)
        selectedPlace != null -> selectedPlace.name
        else -> stringResource(Res.string.proj_nav_route_not_ready)
    }
    val tripDetail = if (outputRoute != null && minutes != null) {
        val clock = formatHomeLocalDateTime(kotlin.time.Clock.System.now().toEpochMilliseconds() + outputRoute.durationSeconds * 1000L, "HH:mm")
        val hour = clock.substring(0, 2).toIntOrNull() ?: 0
        val display = (((hour + 11) % 12) + 1).toString() + clock.substring(2)
        val period = when (hour) {
            in 5..11 -> stringResource(Res.string.proj_nav_hud_arrival_morning, display)
            in 12..17 -> stringResource(Res.string.proj_nav_hud_arrival_afternoon, display)
            in 18..23 -> stringResource(Res.string.proj_nav_hud_arrival_evening, display)
            else -> stringResource(Res.string.proj_nav_hud_arrival_night, display)
        }
        stringResource(Res.string.proj_nav_hud_arrival_detail, period)
    } else when {
        !destinationMode -> cityStatus.ifBlank { stringResource(Res.string.proj_nav_cruise_preview) }
        routeLoading -> selectedPlace?.name ?: stringResource(Res.string.proj_nav_preview_empty_hint)
        routeFailed -> selectedPlace?.name ?: stringResource(Res.string.proj_nav_route_failed)
        else -> selectedPlace?.name ?: stringResource(Res.string.proj_nav_route_not_ready)
    }
    return ProjectionHudTexts(
        guidanceDistance = guidanceDistance,
        guidanceTitle = guidanceTitle,
        maneuver = maneuver,
        tripTitle = tripTitle,
        tripDetail = tripDetail,
        speedUnit = stringResource(Res.string.proj_nav_speed_unit),
        overviewLabel = stringResource(Res.string.proj_nav_overview),
        recenterLabel = stringResource(Res.string.proj_nav_recenter),
        headingPhoneLabel = stringResource(Res.string.proj_nav_heading_phone),
        headingRouteLabel = stringResource(Res.string.proj_nav_heading_route),
        headingNorthLabel = stringResource(Res.string.proj_nav_heading_north),
    )
}

@Composable
private fun ProjectionHudGuidanceCard(
    texts: ProjectionHudTexts,
    compact: Boolean,
    foreground: Color,
    surface: Color,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(if (compact) 28.dp else 36.dp)
    val borderColor = if (foreground.luminance() > 0.5f) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.12f)
    Row(
        modifier.clip(shape).background(surface).border(1.5.dp, borderColor, shape)
            .padding(horizontal = if (compact) 18.dp else 24.dp, vertical = if (compact) 14.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 18.dp),
    ) {
        ProjectionManeuverIcon(texts.maneuver, foreground, Modifier.size(if (compact) 72.dp else 92.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
        ) {
            if (texts.guidanceDistance.isNotBlank()) {
                Text(
                    texts.guidanceDistance,
                    style = COUITheme.textStyles.headlineS.copy(
                        fontSize = if (compact) 56.sp else 72.sp,
                        lineHeight = if (compact) 60.sp else 76.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = foreground,
                    maxLines = 1,
                )
            }
            Text(
                texts.guidanceTitle,
                style = COUITheme.textStyles.headlineS.copy(
                    fontSize = if (compact) 32.sp else 40.sp,
                    lineHeight = if (compact) 36.sp else 46.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProjectionHudTripCard(
    texts: ProjectionHudTexts,
    compact: Boolean,
    foreground: Color,
    muted: Color,
    surface: Color,
    onExit: () -> Unit,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(if (compact) 28.dp else 36.dp)
    val borderColor = if (foreground.luminance() > 0.5f) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.12f)
    val exitLabel = stringResource(Res.string.proj_nav_exit)
    Row(
        modifier.clip(shape).background(surface).border(1.5.dp, borderColor, shape)
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 18.dp),
    ) {
        Box(
            Modifier.size(if (compact) 60.dp else 76.dp).clip(CircleShape)
                .background(foreground.copy(alpha = if (foreground.luminance() > 0.5f) 0.08f else 0.14f))
                .clickable(onClick = onExit)
                .semantics { contentDescription = exitLabel },
            contentAlignment = Alignment.Center,
        ) {
            Icon(COUIIcons.Close, contentDescription = null, tint = foreground, modifier = Modifier.size(if (compact) 28.dp else 36.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 2.dp),
        ) {
            Text(
                texts.tripTitle,
                style = COUITheme.textStyles.bodyM.copy(
                    fontSize = if (compact) 36.sp else 44.sp,
                    lineHeight = if (compact) 40.sp else 48.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                texts.tripDetail,
                style = COUITheme.textStyles.bodyXS.copy(
                    fontSize = if (compact) 20.sp else 26.sp,
                    lineHeight = if (compact) 24.sp else 30.sp,
                ),
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProjectionHudSpeedBubble(
    compact: Boolean,
    surface: Color,
    foreground: Color,
    muted: Color,
) {
    val description = stringResource(Res.string.proj_nav_speed_unavailable)
    Column(
        Modifier.size(if (compact) 80.dp else 92.dp).clip(CircleShape).background(surface)
            .border(1.dp, foreground.copy(alpha = 0.12f), CircleShape)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "--",
            style = COUITheme.textStyles.headlineM.copy(
                fontSize = if (compact) 34.sp else 40.sp,
                lineHeight = if (compact) 36.sp else 42.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = foreground,
            maxLines = 1,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            stringResource(Res.string.proj_nav_speed_unit),
            style = COUITheme.textStyles.bodyXS.copy(
                fontSize = if (compact) 10.sp else 12.sp,
                lineHeight = if (compact) 12.sp else 14.sp,
            ),
            color = muted,
            maxLines = 1,
        )
    }
}

@Composable
private fun ProjectionHudOverviewButton(
    label: String,
    compact: Boolean,
    foreground: Color,
    surface: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    val borderColor = if (foreground.luminance() > 0.5f) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.12f)
    Box(
        modifier.fillMaxWidth().clip(shape).background(surface).border(1.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(vertical = if (compact) 11.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = COUITheme.textStyles.bodyM.copy(
                fontSize = if (compact) 18.sp else 22.sp,
                lineHeight = if (compact) 22.sp else 26.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = foreground,
            maxLines = 1,
        )
    }
}

@Composable
private fun ProjectionHudHeadingSwitch(
    labels: List<String>,
    selected: Int,
    compact: Boolean,
    foreground: Color,
    muted: Color,
    surface: Color,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(if (compact) 22.dp else 28.dp)
    val borderColor = if (foreground.luminance() > 0.5f) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.12f)
    Column(
        modifier.fillMaxWidth().clip(shape).background(surface).border(1.dp, borderColor, shape).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val active = index == selected
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                    .background(if (active) Color(0xFF2B8CFF) else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = if (compact) 8.dp else 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = COUITheme.textStyles.bodyS.copy(
                        fontSize = if (compact) 16.sp else 18.sp,
                        lineHeight = if (compact) 20.sp else 22.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = if (active) Color.White else muted,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ProjectionHudOriginCompass(
    heading: Double,
    compact: Boolean,
    foreground: Color,
    modifier: Modifier,
) {
    val size = if (compact) 128.dp else 156.dp
    val labelBoxSize = if (compact) 22.dp else 26.dp
    val fontSize = if (compact) 15.sp else 18.sp
    val density = LocalDensity.current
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

private fun projectionDistanceMeters(from: HistoryMapPoint?, to: HistoryMapPoint?): Double {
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
    return ProjectionNavPlace(id, name, district, address, HistoryMapPoint(latitude, longitude))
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
