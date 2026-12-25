package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.MediaCapability
import io.github.lswlc33.zeehocoui.platform.UnifiedProjectionTarget
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.preference.InputPreference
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
    val cachedHome = state.responses["vehicle_home"]?.takeIf { it.live }?.obj()
    var fetchedHome by remember(identity) { mutableStateOf<JsonObject?>(null) }
    var positionLoading by remember(identity) { mutableStateOf(false) }
    var positionFailed by remember(identity) { mutableStateOf(false) }
    var positionRefresh by remember(identity) { mutableIntStateOf(0) }
    val home = cachedHome ?: fetchedHome
    val origin = if (state.mapVisible) parkingPositionForDisplay(true, home)?.let { HistoryMapPoint(it.latitude, it.longitude) } else null
    val mediaSession = rememberAndroidMediaSession(repository)
    val media = mediaSession.host
    val mediaSnapshot by media.snapshot.collectAsState()
    val carLifeStatus = mediaSnapshot.carLife
    val carLifeAvailable = MediaCapability.CarLife in media.capabilities && identity != null
    val carConnected = carLifeStatus.text("connected") == "true"
    val carConnecting = carLifeStatus.text("connecting") == "true"
    val navigationRunning = carLifeStatus.text("navigationRunning") == "true"
    val carLifeBlocked = carLifeStatus.text("carLifeRunning") == "true" ||
        carLifeStatus.text("outputRunning") == "true" || mediaSnapshot.cast.text("sessionActive") == "true"
    val logs = (carLifeStatus["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    var pageLogs by remember(identity) { mutableStateOf(emptyList<String>()) }
    var city by remember(identity) { mutableStateOf<ProjectionNavCity?>(null) }
    var cityLoading by remember(identity) { mutableStateOf(false) }
    var nearby by remember(identity) { mutableStateOf<List<ProjectionNavPlace>?>(null) }
    var nearbyLoading by remember(identity) { mutableStateOf(false) }
    var weather by remember(identity) { mutableStateOf<ProjectionNavWeather?>(null) }
    var weatherLoading by remember(identity) { mutableStateOf(false) }
    var traffic by remember(identity) { mutableStateOf<ProjectionNavTraffic?>(null) }
    var trafficLoading by remember(identity) { mutableStateOf(false) }
    var query by rememberSaveable(identity) { mutableStateOf("") }
    var searching by rememberSaveable(identity) { mutableStateOf(false) }
    val searchState = rememberTopAppBarSearchState(active = searching)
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
    var showResolution by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }


    var width by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.width) }
    var height by rememberSaveable(identity) { mutableIntStateOf(savedPreferences.height) }
    var widthDraft by remember(identity) { mutableStateOf(savedPreferences.width.toString()) }
    var heightDraft by remember(identity) { mutableStateOf(savedPreferences.height.toString()) }
    var resolutionError by remember { mutableStateOf(false) }
    var mapZoom by remember(identity) { mutableDoubleStateOf(16.3) }
    var cameraBearing by remember(identity) { mutableStateOf<Double?>(null) }
    var cameraAction by remember(identity) { mutableStateOf(ProjectionMapCameraAction.None) }
    var cameraActionId by remember { mutableIntStateOf(0) }
    // The map orientation is independent from the Android screen orientation.
    // Keep it in the navigation session so switching between the three modes does
    // not reset the route or the selected destination.
    var mapOrientationIndex by rememberSaveable(identity) { mutableIntStateOf(2) }
    val dark = when (themeIndex) { 0 -> true; 1 -> false; else -> COUITheme.colorScheme.background.luminance() < 0.5f }
    val modeLabels = listOf(stringResource(Res.string.proj_nav_drive), stringResource(Res.string.proj_nav_motorcycle), stringResource(Res.string.proj_nav_bicycle))
    val mapOrientationLabels = listOf(
        stringResource(Res.string.proj_nav_orientation_phone),
        stringResource(Res.string.proj_nav_orientation_north),
        stringResource(Res.string.proj_nav_orientation_route),
    )
    val themeLabels = listOf(stringResource(Res.string.proj_nav_night), stringResource(Res.string.proj_nav_day), stringResource(Res.string.proj_nav_auto))
    val orientationLabels = listOf(stringResource(Res.string.proj_nav_direction_landscape), stringResource(Res.string.proj_nav_direction_portrait), stringResource(Res.string.proj_nav_direction_auto))
    val orientationValue = when (orientationIndex) { 1 -> "portrait"; 2 -> "auto"; else -> "landscape" }
    val quickFilters = listOf(
        stringResource(Res.string.proj_nav_quick_fuel) to "加油站",
        stringResource(Res.string.proj_nav_quick_charging) to "充电站",
        stringResource(Res.string.proj_nav_quick_parking) to "停车场",
        stringResource(Res.string.proj_nav_quick_food) to "餐厅",
        stringResource(Res.string.proj_nav_quick_hotel) to "酒店",
        stringResource(Res.string.proj_nav_quick_pharmacy) to "药店",
    )
    val quickScroll = rememberScrollState()
    val bearing = projectionBearing(origin, route?.points?.getOrNull(1) ?: selectedPlace?.point)
    val visibleBearing = if (fullscreen) cameraBearing ?: bearing else bearing
    val mapHeading = if (!fullscreen) bearing else when (mapOrientationIndex) {
        0 -> cameraBearing ?: bearing
        1 -> 0.0
        else -> bearing
    }
    val visibleLogs = (logs + pageLogs).takeLast(30)

    fun saveNavigationSettings(orientationValue: Int = orientationIndex, themeValue: Int = themeIndex, modeValue: Int = modeIndex, widthValue: Int = width, heightValue: Int = height) {
        historyHost?.saveProjectionNavigationPreferences(ProjectionNavigationPreferences(
            orientation = ProjectionFullscreenOrientation.entries.getOrElse(orientationValue) { ProjectionFullscreenOrientation.Landscape },
            theme = themeValue.coerceIn(0, 2),
            mode = ProjectionNavMode.entries.getOrElse(modeValue) { ProjectionNavMode.Driving },
            width = widthValue.coerceIn(320, 3840), height = heightValue.coerceIn(240, 2160),
        ))
    }
    fun logProjection(event: String, result: String) {
        pageLogs = (pageLogs + event.take(40) + " · " + result.take(40)).takeLast(30)
        historyHost?.logProjectionNavigation(event, result)
    }
    fun navigationArgs(): JsonObject = buildJsonObject {
        put("width", width)
        put("height", height)
        put("dark", dark)
        put("mode", mode.name)
        put("heading", projectionBearing(origin, route?.points?.getOrNull(1) ?: selectedPlace?.point) ?: 0.0)
        put("distanceMeters", route?.distanceMeters ?: 0L)
        put("durationSeconds", route?.durationSeconds ?: 0L)
        origin?.let { point -> put("origin", buildJsonObject { put("lat", point.latitude); put("lon", point.longitude) }) }
        selectedPlace?.let { place -> put("destination", buildJsonObject { put("lat", place.point.latitude); put("lon", place.point.longitude); put("name", place.name) }) }
        put("route", buildJsonArray { route?.points.orEmpty().forEach { point -> add(buildJsonObject { put("lat", point.latitude); put("lon", point.longitude) }) } })
        put("places", buildJsonArray { nearby.orEmpty().take(5).forEach { place -> add(buildJsonObject { put("lat", place.point.latitude); put("lon", place.point.longitude); put("name", place.name) }) } })
        route?.steps?.firstOrNull()?.let { step -> put("instruction", step.instruction); put("instructionDistance", step.distanceMeters) }
    }
    fun startNavigation() {
        if (!carLifeAvailable || mediaSession.busy) return
        val currentIdentity = identity ?: return
        if (route == null || origin == null || selectedPlace == null) { logProjection("cast-start", "route-missing"); return }
        mediaSession.launch {
            if (carLifeBlocked) {
                logProjection("cast-start", "blocked")
                return@launch
            }
            if (!carConnected) {
                logProjection("cast-connect", "requested")
                if (!host.unifiedProjection(currentIdentity, UnifiedProjectionTarget.Navigation, "connect")) {
                    logProjection("cast-connect", "failed")
                    return@launch
                }
                logProjection("cast-connect", "ready")
            }
            logProjection("cast-start", "requested")
            val started = host.unifiedProjection(currentIdentity, UnifiedProjectionTarget.Navigation, "start", navigationArgs())
            logProjection("cast-start", if (started) "started" else "rejected")
            check(started)
        }
    }
    fun stopNavigation() {
        if (!carLifeAvailable || mediaSession.busy) return
        val currentIdentity = identity ?: return
        mediaSession.launch {
            logProjection("cast-stop", "requested")
            val stopped = host.unifiedProjection(currentIdentity, UnifiedProjectionTarget.Navigation, "stop")
            logProjection("cast-stop", if (stopped) "stopped" else "rejected")
            check(stopped)
        }
    }
    fun beginProjection() {
        if (!carLifeAvailable || mediaSession.busy) return
        when {
            navigationRunning -> stopNavigation()
            else -> startNavigation()
        }
    }
    fun fullscreenProjectionAction() {
        if (!carLifeAvailable || mediaSession.busy) return
        when {
            navigationRunning -> stopNavigation()
            else -> startNavigation()
        }
    }
    fun requestFullscreenExit() {
        cameraAction = ProjectionMapCameraAction.None
        showSettings = false
        fullscreen = false
    }
    fun openResolution() {
        widthDraft = width.toString()
        heightDraft = height.toString()
        resolutionError = false
        showResolution = true
    }
    fun applyResolution() {
        val newWidth = widthDraft.toIntOrNull() ?: 1280
        val newHeight = heightDraft.toIntOrNull() ?: 720
        if (newWidth in 320..3840 && newHeight in 240..2160) {
            width = newWidth
            height = newHeight
            saveNavigationSettings(widthValue = newWidth, heightValue = newHeight)
            showResolution = false
            logProjection("resolution", newWidth.toString() + "x" + newHeight)
        } else resolutionError = true
    }
    fun choosePlace(place: ProjectionNavPlace) {
        selectedPlaceRaw = encodeProjectionPlace(place)
        cameraAction = ProjectionMapCameraAction.None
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
        scope.launch { listState.animateScrollToItem(2) }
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
        cameraAction = ProjectionMapCameraAction.None
        cameraActionId++
        logProjection("destination", "cleared")
    }
    fun openFullscreen() {
        // A full-screen navigation surface is useful only after a destination has a
        // route. Opening it earlier produced an empty map and hid the search controls.
        if (state.mapVisible && selectedPlace != null && route != null && !routeLoading) {
            cameraAction = ProjectionMapCameraAction.Overview
            cameraActionId++
            fullscreen = true
        }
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
    fun recenterMap() {
        cameraAction = ProjectionMapCameraAction.Follow
        cameraActionId++
        logProjection("recenter", "requested")
    }
    fun overviewMap() {
        cameraAction = ProjectionMapCameraAction.Overview
        cameraActionId++
        logProjection("route-overview", "requested")
    }

    LaunchedEffect(Unit) { logProjection("page-open", "opened") }
    DisposableEffect(historyHost, fullscreen) {
        if (fullscreen) historyHost?.setProjectionFullscreen(true, orientationValue)
        onDispose { if (fullscreen) historyHost?.setProjectionFullscreen(false) }
    }
    LaunchedEffect(fullscreen, orientationValue) {
        if (fullscreen) historyHost?.setProjectionFullscreen(true, orientationValue)
    }
    val registerBack = LocalRideBackHandler.current
    val currentExit = rememberUpdatedState(newValue = { requestFullscreenExit() })
    DisposableEffect(fullscreen, registerBack) {
        if (fullscreen) registerBack { currentExit.value() }
        onDispose { if (fullscreen) registerBack(null) }
    }
    LaunchedEffect(identity, state.mapVisible, origin, positionRefresh) {
        if (origin != null || identity == null || !state.mapVisible) { positionLoading = false; return@LaunchedEffect }
        positionLoading = true
        positionFailed = false
        val reply = try { repository.callFeature(identity, "vehicle_home") }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        if (repository.featureIdentityCurrent(identity) && repository.state.value.mapVisible) {
            val live = reply?.takeIf { it.live }
            fetchedHome = live?.obj()
            positionFailed = live == null || parkingPositionForDisplay(true, live.obj()) == null
            logProjection("vehicle-position", if (positionFailed) "missing" else "ready")
        }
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
    LaunchedEffect(identity, city, historyHost, state.mapVisible) {
        val currentWeatherCity = city
        weather = null
        weatherLoading = false
        if (!state.mapVisible || identity == null || historyHost == null || currentWeatherCity == null) return@LaunchedEffect
        weatherLoading = true
        val result = historyHost.projectionWeather(identity, currentWeatherCity)
        if (repository.featureIdentityCurrent(identity) && repository.state.value.mapVisible && city == currentWeatherCity) {
            weather = result
            weatherLoading = false
            logProjection("weather-result", if (result == null) "failed" else "ready")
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
    LaunchedEffect(identity, origin, selectedPlace, mode, historyHost, state.mapVisible, routeRetry) {
        val destination = selectedPlace
        routeLoading = false
        routeFailed = false
        if (destination == null) { route = null; return@LaunchedEffect }
        if (identity == null || origin == null || historyHost == null || !state.mapVisible) { route = null; return@LaunchedEffect }
        route = null
        routeLoading = true
        cameraAction = ProjectionMapCameraAction.None
        mapZoom = 16.3
        cameraBearing = null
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
    LaunchedEffect(showResolution) { if (showResolution) showSettings = false }

    val currentRoute = route
    val currentCityName = city?.name
    val nextStep = currentRoute?.steps?.firstOrNull()
    val cityStatus = when {
        !state.mapVisible -> stringResource(Res.string.proj_nav_need_map_visible)
        identity == null -> stringResource(Res.string.proj_nav_data_unavailable)
        positionLoading || cityLoading -> stringResource(Res.string.proj_nav_city_loading)
        currentCityName != null -> stringResource(Res.string.proj_nav_current_city) + ": " + currentCityName
        origin == null -> stringResource(Res.string.proj_nav_location_missing)
        else -> stringResource(Res.string.proj_nav_city_unavailable)
    }
    val instructionTitle = when {
        !state.mapVisible -> stringResource(Res.string.proj_nav_need_map_visible)
        origin == null -> stringResource(Res.string.proj_nav_location_missing)
        selectedPlace == null -> stringResource(Res.string.proj_nav_no_destination)
        routeLoading -> stringResource(Res.string.proj_nav_loading)
        routeFailed -> stringResource(Res.string.proj_nav_route_failed)
        currentRoute != null -> nextStep?.instruction?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.proj_nav_route_ready)
        else -> stringResource(Res.string.proj_nav_loading)
    }
    val modeFallback = currentRoute?.takeIf { it.usedMode != mode }?.let { stringResource(Res.string.proj_nav_motor_fallback) }
    val instructionDetail = when {
        !state.mapVisible -> ""
        currentRoute != null && nextStep != null -> listOfNotNull(stringResource(Res.string.proj_nav_next_turn, nextStep.distanceMeters.toInt()), selectedPlace?.name, modeFallback).joinToString(" · ")
        currentRoute != null -> listOfNotNull(stringResource(Res.string.proj_nav_route_distance, currentRoute.distanceMeters.toInt(), (currentRoute.durationSeconds / 60).toInt()), modeFallback).joinToString(" · ")
        selectedPlace != null && !routeLoading && !routeFailed -> selectedPlace.name
        routeFailed || origin == null -> stringResource(Res.string.proj_nav_zoom_hint)
        else -> ""
    }
    val instructionError = routeFailed || (!state.mapVisible || origin == null) && !routeLoading
    val instructionRetry: (() -> Unit)? = when {
        routeFailed && selectedPlace != null -> { { routeRetry++ } }
        origin == null && state.mapVisible && !positionLoading && identity != null -> { { positionRefresh++ } }
        else -> null
    }
    val castStatus = when {
        !carLifeAvailable -> stringResource(Res.string.proj_nav_cast_unavailable)
        navigationRunning -> stringResource(Res.string.proj_nav_cast_active)
        carConnecting -> stringResource(Res.string.proj_nav_loading)
        !carConnected -> stringResource(Res.string.proj_nav_cast_connect_hint)
        carLifeBlocked -> stringResource(Res.string.proj_nav_cast_blocked)
        else -> stringResource(Res.string.proj_nav_cast_ready)
    }
    val overviewCastLabel = when {
        !carLifeAvailable -> stringResource(Res.string.proj_nav_cast_unavailable)
        navigationRunning -> stringResource(Res.string.proj_nav_cast_stop)
        !carConnected -> stringResource(Res.string.proj_nav_cast_connect)
        carLifeBlocked -> stringResource(Res.string.proj_nav_cast_manage)
        else -> stringResource(Res.string.proj_nav_cast_enter)
    }
    val fullscreenCastLabel = when {
        navigationRunning -> stringResource(Res.string.proj_nav_cast_stop)
        !carConnected -> stringResource(Res.string.proj_nav_cast_connect)
        carLifeBlocked -> stringResource(Res.string.proj_nav_cast_manage)
        else -> stringResource(Res.string.proj_nav_cast_short)
    }
    val headingLabel = visibleBearing?.let { stringResource(Res.string.proj_nav_heading, (((it % 360.0) + 360.0) % 360.0).toInt()) }
    val widthUpdate: (String) -> Unit = { widthDraft = it.filter(Char::isDigit).take(4); resolutionError = false }
    val heightUpdate: (String) -> Unit = { heightDraft = it.filter(Char::isDigit).take(4); resolutionError = false }
    val searchReady = state.mapVisible && identity != null && city != null && origin != null && historyHost != null

    if (showSettings && !fullscreen) {
        CouiPage(title = stringResource(Res.string.proj_nav_settings), onBack = { showSettings = false }, wide = isWideWindow(), snackbarHostState = mediaSession.snackbar, overlays = {
            AndroidMediaSessionOverlays(mediaSession)
            CouiBottomSheet(show = showResolution, onDismiss = { showResolution = false }, title = stringResource(Res.string.proj_nav_resolution), subtitle = stringResource(Res.string.proj_nav_resolution_range)) {
                ProjectionResolutionFields(widthDraft, heightDraft, widthUpdate, heightUpdate, resolutionError, ::applyResolution)
            }
        }) {
            item("projection_settings_direction") { ProjectionNavSection(stringResource(Res.string.proj_nav_direction)) { SegmentButton(items = orientationLabels, selectedIndex = orientationIndex, onSelectedIndexChange = { orientationIndex = it; saveNavigationSettings(orientationValue = it) }, modifier = Modifier.fillMaxWidth()) } }
            item("projection_settings_theme") { ProjectionNavSection(stringResource(Res.string.proj_nav_theme)) { SegmentButton(items = themeLabels, selectedIndex = themeIndex, onSelectedIndexChange = { themeIndex = it; saveNavigationSettings(themeValue = it) }, modifier = Modifier.fillMaxWidth()) } }
            item("projection_settings_mode") { ProjectionNavSection(stringResource(Res.string.proj_nav_mode)) { SegmentButton(items = modeLabels, selectedIndex = modeIndex, onSelectedIndexChange = { modeIndex = it; saveNavigationSettings(modeValue = it) }, modifier = Modifier.fillMaxWidth()) } }
            item("projection_settings_resolution") { ProjectionNavSection(stringResource(Res.string.proj_nav_resolution)) { BasicComponent(title = stringResource(Res.string.proj_nav_resolution), summary = width.toString() + " × " + height, onClick = ::openResolution) } }
            item("projection_settings_cast") { ProjectionNavSection(stringResource(Res.string.proj_nav_cast)) { Text(castStatus, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary); BasicComponent(title = overviewCastLabel, summary = stringResource(Res.string.proj_nav_cast_hint), enabled = carLifeAvailable && !mediaSession.busy && state.mapVisible && selectedPlace != null && currentRoute != null && !routeLoading, onClick = ::beginProjection) } }
            item("projection_settings_logs") { ProjectionNavSection(stringResource(Res.string.proj_nav_logs)) { ProjectionLogsCard(visibleLogs.takeLast(12), Modifier.fillMaxWidth()) } }
        }
    } else if (fullscreen) {
        // The map is the primary surface. A fixed opaque rail on the left keeps
        // navigation information readable while leaving the right side open for
        // the route and small map controls. Do not use disabled COUI Chips here:
        // their platform fallback is a white pill over a dark map.
        Box(Modifier.fillMaxSize().background(if (dark) Color(0xFF07131F) else Color(0xFFDDE9EC))) {
            ProjectionMapCanvas(
                historyHost = historyHost, identity = identity, origin = origin, destination = selectedPlace,
                route = currentRoute, places = nearby.orEmpty(), traffic = traffic?.roads.orEmpty(),
                mapVisible = state.mapVisible, dark = dark, zoom = mapZoom, heading = mapHeading, headingMode = ProjectionMapHeadingMode.entries.getOrElse(mapOrientationIndex) { ProjectionMapHeadingMode.Route }, interactive = true,
                cameraAction = cameraAction, cameraActionId = cameraActionId, rounded = false,
                modifier = Modifier.fillMaxSize(),
                onCameraIdle = { newBearing, newZoom -> cameraBearing = newBearing; mapZoom = newZoom },
            )
            Row(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(
                    Modifier.fillMaxHeight().widthIn(min = 280.dp, max = 360.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ProjectionHudIconButton("×", ::requestFullscreenExit, dark, contentDescription = stringResource(Res.string.proj_nav_exit))
                        ProjectionInstructionCard(
                            Modifier.fillMaxWidth(),
                            title = instructionTitle,
                            detail = instructionDetail,
                            error = instructionError,
                            onRetry = instructionRetry,
                            dark = dark,
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.mapVisible) ProjectionTripCard(
                            currentRoute,
                            routeLoading,
                            traffic,
                            trafficLoading,
                            destinationName = selectedPlace?.name,
                            dark = dark,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProjectionHudModeSwitcher(
                            items = modeLabels,
                            selectedIndex = modeIndex,
                            onSelectedIndexChange = { modeIndex = it; saveNavigationSettings(modeValue = it); cameraAction = ProjectionMapCameraAction.None },
                            dark = dark,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                Column(
                    Modifier.fillMaxHeight().widthIn(min = 156.dp, max = 190.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ProjectionHudAction(
                        icon = "↗",
                        label = stringResource(Res.string.proj_nav_route_overview),
                        onClick = ::overviewMap,
                        enabled = currentRoute != null,
                        selected = cameraAction == ProjectionMapCameraAction.Overview,
                        dark = dark,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ProjectionHudAction(
                        icon = "⌖",
                        label = stringResource(Res.string.proj_nav_recenter),
                        onClick = ::recenterMap,
                        enabled = origin != null || currentRoute != null,
                        selected = cameraAction == ProjectionMapCameraAction.Follow,
                        dark = dark,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ProjectionHudSpeedCard(dark = dark, modifier = Modifier.fillMaxWidth())
                    ProjectionCompass(bearing = visibleBearing ?: 0.0, onClick = ::recenterMap, dark = dark, modifier = Modifier.align(Alignment.End))
                    ProjectionHudOrientationControl(
                        title = stringResource(Res.string.proj_nav_heading_mode),
                        items = mapOrientationLabels,
                        selectedIndex = mapOrientationIndex,
                        onSelectedIndexChange = { mapOrientationIndex = it; cameraActionId++ },
                        dark = dark,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ProjectionHudAction(
                        icon = "⚙",
                        label = stringResource(Res.string.proj_nav_settings_short),
                        onClick = { showSettings = true },
                        enabled = true,
                        selected = false,
                        dark = dark,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ProjectionHudCastAction(
                        label = fullscreenCastLabel,
                        active = navigationRunning,
                        enabled = carLifeAvailable && !mediaSession.busy && state.mapVisible && selectedPlace != null && currentRoute != null && !routeLoading,
                        onClick = ::fullscreenProjectionAction,
                        dark = dark,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            AndroidMediaSessionOverlays(mediaSession)
            SnackbarHost(state = mediaSession.snackbar, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 112.dp))
            CouiBottomSheet(show = showSettings, onDismiss = { showSettings = false }, title = stringResource(Res.string.proj_nav_settings)) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(Res.string.proj_nav_direction), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    SegmentButton(items = orientationLabels, selectedIndex = orientationIndex, onSelectedIndexChange = { orientationIndex = it; saveNavigationSettings(orientationValue = it) }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(Res.string.proj_nav_mode), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    SegmentButton(items = modeLabels, selectedIndex = modeIndex, onSelectedIndexChange = { modeIndex = it; saveNavigationSettings(modeValue = it); cameraAction = ProjectionMapCameraAction.None }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(Res.string.proj_nav_theme), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    SegmentButton(items = themeLabels, selectedIndex = themeIndex, onSelectedIndexChange = { themeIndex = it; saveNavigationSettings(themeValue = it) }, modifier = Modifier.fillMaxWidth())
                    BasicComponent(title = stringResource(Res.string.proj_nav_resolution), summary = width.toString() + " × " + height, onClick = { showSettings = false; openResolution() })
                    Text(castStatus, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    BasicComponent(title = fullscreenCastLabel, summary = stringResource(Res.string.proj_nav_cast_hint), enabled = carLifeAvailable && !mediaSession.busy && state.mapVisible && selectedPlace != null && currentRoute != null && !routeLoading, onClick = ::fullscreenProjectionAction)
                    ProjectionLogsCard(visibleLogs.takeLast(12), Modifier.fillMaxWidth())
                }
            }
            CouiBottomSheet(show = showResolution, onDismiss = { showResolution = false }, title = stringResource(Res.string.proj_nav_resolution), subtitle = stringResource(Res.string.proj_nav_resolution_range)) {
                ProjectionResolutionFields(widthDraft, heightDraft, widthUpdate, heightUpdate, resolutionError, ::applyResolution)
            }
        }
    } else {
        CouiPage(
            title = stringResource(Res.string.proj_nav_title),
            onBack = onBack,
            wide = isWideWindow(),
            actions = {
                IconButton(onClick = { showSettings = true }) { Text("⚙", style = COUITheme.textStyles.bodyM) }
            },
            topBarBottomContent = {
                TopAppBarSearchBar(
                    query = query,
                    onQueryChange = { query = it.take(100) },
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
                    cancelText = stringResource(Res.string.proj_nav_search_cancel),
                    onSearch = { value -> submitSearch(value); keyboardController?.hide() },
                    label = stringResource(Res.string.proj_nav_search_hint),
                )
            },
            topBarSearchState = searchState,
            searchResults = {
                item(key = "projection_topbar_results") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(Res.string.proj_nav_search_results), style = COUITheme.textStyles.headlineXS)
                        if (searchLoading) Text(stringResource(Res.string.proj_nav_loading), style = COUITheme.textStyles.bodyXS)
                        if (searchFailed) Text(stringResource(Res.string.proj_nav_search_failed), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.error)
                        if (searchResults?.isEmpty() == true) Text(stringResource(Res.string.proj_nav_search_empty), style = COUITheme.textStyles.bodyXS)
                        searchResults.orEmpty().take(10).forEach { place ->
                            Card(Modifier.fillMaxWidth()) {
                                BasicComponent(
                                    title = place.name,
                                    summary = listOf(place.district, place.address, projectionAwayText(origin, place.point)).filter { it.isNotBlank() }.joinToString(" · "),
                                    onClick = { choosePlace(place); searching = false },
                                )
                            }
                        }
                    }
                }
            },
            snackbarHostState = mediaSession.snackbar,
            floatingToolbar = {
                FloatingEditToolbar(visible = true, materialEffect = true) {
                    FloatingEditToolbarItem(
                        onClick = { showSettings = true },
                        icon = COUIIcons.Settings,
                        label = stringResource(Res.string.proj_nav_settings_short),
                        enabled = !mediaSession.busy,
                    )
                    FloatingEditToolbarItem(
                        onClick = ::beginProjection,
                        icon = COUIIcons.ScreenMirroring,
                        label = stringResource(if (navigationRunning) Res.string.proj_nav_cast_stop else Res.string.proj_nav_cast_fullscreen),
                        enabled = carLifeAvailable && !mediaSession.busy && state.mapVisible && selectedPlace != null && currentRoute != null && !routeLoading,
                    )
                }
            },
            overlays = {
                AndroidMediaSessionOverlays(mediaSession)
                CouiBottomSheet(show = showResolution, onDismiss = { showResolution = false },
                    title = stringResource(Res.string.proj_nav_resolution), subtitle = stringResource(Res.string.proj_nav_resolution_range)) {
                    ProjectionResolutionFields(widthDraft, heightDraft, widthUpdate, heightUpdate, resolutionError, ::applyResolution)
                }
            },
            listState = listState,
        ) {
            item(key = "projection_hero") {
                MediaHomeSurfaceCard(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp),
                    cornerRadius = 24.dp,
                    insideMargin = PaddingValues(0.dp),
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(COUIIcons.ScreenMirroring, contentDescription = null, modifier = Modifier.size(32.dp), tint = COUITheme.colorScheme.primary)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(stringResource(Res.string.proj_nav_title), style = COUITheme.textStyles.headlineS)
                                Text(cityStatus, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                            }
                        }
                        Text(
                            selectedPlace?.name?.let { name -> stringResource(Res.string.proj_nav_destination_selected) + " · " + name }
                                ?: stringResource(Res.string.proj_nav_preview_hint),
                            style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelSecondary,
                            maxLines = 2,
                        )
                    }
                }
            }
            item(key = "projection_history") {
                if (state.mapVisible && searchHistory.isNotEmpty()) Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    SearchHistory(title = stringResource(Res.string.proj_nav_search_history), items = searchHistory, onItemClick = { old -> query = old; submitSearch(old); keyboardController?.hide() }, onClear = { searchHistoryRaw = "[]" }, modifier = Modifier.fillMaxWidth(), clearContentDescription = stringResource(Res.string.proj_nav_clear_history), insideMargin = PaddingValues(16.dp))
                }
            }
            item(key = "projection_search_results") {
                if (state.mapVisible && !searchState.isResultsVisible) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.proj_nav_search_results), Modifier.padding(horizontal = 2.dp), style = COUITheme.textStyles.headlineXS)
                    Row(Modifier.fillMaxWidth().horizontalScroll(quickScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        quickFilters.forEach { (label, keyword) -> Chip(selected = query == keyword, onClick = { query = keyword; submitSearch(keyword); keyboardController?.hide() }, label = label, enabled = searchReady) }
                    }
                    if (searchLoading) Text(stringResource(Res.string.proj_nav_loading), style = COUITheme.textStyles.bodyXS)
                    if (searchFailed) Text(stringResource(Res.string.proj_nav_search_failed), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.error)
                    if (searchResults?.isEmpty() == true) Text(stringResource(Res.string.proj_nav_search_empty), style = COUITheme.textStyles.bodyXS)
                    searchResults.orEmpty().take(10).forEach { place ->
                        val away = projectionAwayText(origin, place.point)
                        Card(Modifier.fillMaxWidth()) { BasicComponent(title = place.name, summary = listOf(place.district, place.address, away).filter { it.isNotBlank() }.joinToString(" · "), onClick = { choosePlace(place) }) }
                    }
                }
            }
            item(key = "projection_preview") {
                ProjectionNavSection(stringResource(Res.string.proj_nav_preview)) {
                    Text(cityStatus, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    if (!state.mapVisible) BasicComponent(
                        title = stringResource(Res.string.proj_nav_open_map_settings),
                        summary = stringResource(Res.string.proj_nav_open_map_settings_hint),
                        onClick = { scope.launch { repository.setMapVisible(true) } },
                    )
                    if (origin == null && !positionLoading && state.mapVisible && identity != null) BasicComponent(title = stringResource(Res.string.proj_nav_location_retry), summary = if (positionFailed) stringResource(Res.string.proj_nav_location_missing) else "", onClick = { positionRefresh++ })
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))) {
                        ProjectionMapCanvas(historyHost, identity, origin, selectedPlace, currentRoute, nearby.orEmpty(), traffic?.roads.orEmpty(), state.mapVisible, dark, 16.3, bearing, ProjectionMapHeadingMode.Route, false, ProjectionMapCameraAction.None, 0, false, Modifier.fillMaxSize())
                        if (state.mapVisible) ProjectionWeatherCard(weather, weatherLoading, Modifier.align(Alignment.TopStart).padding(10.dp))
                        if (state.mapVisible) Text(width.toString() + " × " + height, Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 3.dp), style = COUITheme.textStyles.bodyXS, color = Color.White)
                    }
                    if (state.mapVisible && selectedPlace != null) {
                        Text(stringResource(Res.string.proj_nav_destination_selected), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                        Text(selectedPlace.name, style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val destinationSummary = listOf(selectedPlace.district, selectedPlace.address)
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        if (destinationSummary.isNotBlank()) Text(destinationSummary, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        BasicComponent(title = stringResource(Res.string.proj_nav_clear_destination), onClick = ::clearDestination)
                    } else if (state.mapVisible) {
                        Text(stringResource(Res.string.proj_nav_no_destination), style = COUITheme.textStyles.bodyM)
                    }
                    Text(stringResource(Res.string.proj_nav_preview_hint), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                    when {
                        routeLoading -> Text(stringResource(Res.string.proj_nav_loading), style = COUITheme.textStyles.bodyXS)
                        routeFailed -> Text(stringResource(Res.string.proj_nav_route_failed), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.error)
                        currentRoute != null -> {
                            Text(stringResource(Res.string.proj_nav_route_distance, currentRoute.distanceMeters.toInt(), (currentRoute.durationSeconds / 60).toInt()), style = COUITheme.textStyles.bodyS)
                            Text(stringResource(Res.string.proj_nav_route_ready_hint), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                    if (state.mapVisible && currentRoute != null) Text(traffic?.summary?.takeIf { it.isNotBlank() }?.let { stringResource(Res.string.proj_nav_traffic) + ": " + it } ?: stringResource(if (trafficLoading) Res.string.proj_nav_loading else Res.string.proj_nav_traffic_unavailable), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (routeFailed) BasicComponent(title = stringResource(Res.string.proj_nav_retry), onClick = { routeRetry++ })
                    BasicComponent(
                        title = stringResource(Res.string.proj_nav_fullscreen_action),
                        enabled = state.mapVisible && selectedPlace != null && currentRoute != null && !routeLoading,
                        onClick = ::openFullscreen,
                    )
                    BasicComponent(
                        title = if (navigationRunning) stringResource(Res.string.proj_nav_cast_stop) else stringResource(Res.string.proj_nav_cast_fullscreen),
                        summary = castStatus,
                        enabled = carLifeAvailable && !mediaSession.busy && state.mapVisible && selectedPlace != null && currentRoute != null && !routeLoading,
                        onClick = ::beginProjection,
                    )
                }
            }
            item(key = "projection_nearby") {
                if (state.mapVisible) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.proj_nav_nearby), Modifier.padding(horizontal = 2.dp), style = COUITheme.textStyles.headlineXS)
                    when { nearbyLoading -> Text(stringResource(Res.string.proj_nav_loading), style = COUITheme.textStyles.bodyXS); nearby == null -> Text(stringResource(Res.string.proj_nav_data_unavailable), style = COUITheme.textStyles.bodyXS); nearby.isNullOrEmpty() -> Text(stringResource(Res.string.proj_nav_nearby_empty), style = COUITheme.textStyles.bodyXS); else -> nearby.orEmpty().take(8).forEach { place -> Card(Modifier.fillMaxWidth()) { BasicComponent(title = place.name, summary = listOf(place.district, place.address, projectionAwayText(origin, place.point)).filter { it.isNotBlank() }.joinToString(" · "), onClick = { choosePlace(place) }) } } }
                }
            }
            item(key = "projection_logs") { ProjectionNavSection(stringResource(Res.string.proj_nav_logs)) { ProjectionLogsCard(visibleLogs, Modifier.fillMaxWidth()) } }
        }
    }
}

@Composable
private fun ProjectionResolutionFields(widthDraft: String, heightDraft: String, onWidthChange: (String) -> Unit, onHeightChange: (String) -> Unit, error: Boolean, onApply: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        InputPreference(value = widthDraft, onValueChange = onWidthChange, title = stringResource(Res.string.proj_nav_width), hint = "1280")
        InputPreference(value = heightDraft, onValueChange = onHeightChange, title = stringResource(Res.string.proj_nav_height), hint = "720")
        if (error) Text(stringResource(Res.string.proj_nav_resolution_error), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.error)
        BasicComponent(title = stringResource(Res.string.proj_nav_resolution_save), onClick = onApply)
    }
}

@Composable
private fun ProjectionWeatherCard(weather: ProjectionNavWeather?, loading: Boolean, modifier: Modifier = Modifier) {
    Card(modifier) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (weather != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(weather.temperature + "°", style = COUITheme.textStyles.headlineS)
                    Text(weather.weather, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
                Text(listOf(weather.wind, stringResource(Res.string.proj_nav_humidity, weather.humidity)).filter { it.isNotBlank() }.joinToString(" · "), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
            } else {
                Text(stringResource(if (loading) Res.string.proj_nav_loading else Res.string.proj_nav_weather_unavailable), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
            }
        }
    }
}

@Composable
private fun ProjectionTripCard(
    route: ProjectionNavRoute?,
    loading: Boolean,
    traffic: ProjectionNavTraffic?,
    trafficLoading: Boolean,
    destinationName: String?,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier.clip(RoundedCornerShape(20.dp)).background(ProjectionHudSurface(dark))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (route != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(Res.string.proj_nav_trip_minutes, (route.durationSeconds / 60).toInt().coerceAtLeast(1)), style = COUITheme.textStyles.headlineS, color = COUITheme.colorScheme.primary)
                    Text(stringResource(Res.string.proj_nav_trip_km, projectionKilometers(route.distanceMeters)), style = COUITheme.textStyles.bodyS, color = ProjectionHudSecondary(dark), modifier = Modifier.padding(bottom = 2.dp))
                }
                if (!destinationName.isNullOrBlank()) {
                    Text(destinationName, style = COUITheme.textStyles.bodyS, color = ProjectionHudPrimary(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val trafficSummary = traffic?.summary?.takeIf { it.isNotBlank() }
                Text(trafficSummary?.let { stringResource(Res.string.proj_nav_traffic) + ": " + it } ?: stringResource(if (trafficLoading) Res.string.proj_nav_loading else Res.string.proj_nav_traffic_unavailable), style = COUITheme.textStyles.bodyXS, color = ProjectionHudSecondary(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Text(stringResource(if (loading) Res.string.proj_nav_loading else Res.string.proj_nav_no_destination), style = COUITheme.textStyles.bodyS, color = ProjectionHudSecondary(dark))
            }
        }
    }
}

@Composable
private fun ProjectionCompass(bearing: Double, onClick: () -> Unit, dark: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.size(52.dp).clip(CircleShape).background(ProjectionHudSurface(dark)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Column(Modifier.rotate((-bearing).toFloat()), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("N", style = COUITheme.textStyles.bodyXS, color = ProjectionHudSecondary(dark))
            Text("▲", style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.error)
        }
    }
}

@Composable
private fun ProjectionInstructionCard(modifier: Modifier, title: String, detail: String, error: Boolean, onRetry: (() -> Unit)?, dark: Boolean) {
    Box(modifier.clip(RoundedCornerShape(20.dp)).background(ProjectionHudSurface(dark))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = COUITheme.textStyles.headlineS, color = if (error) COUITheme.colorScheme.error else ProjectionHudPrimary(dark), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, style = COUITheme.textStyles.bodyS, color = ProjectionHudSecondary(dark), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (onRetry != null) ProjectionHudAction(
                icon = "↻",
                label = stringResource(Res.string.proj_nav_retry),
                onClick = onRetry,
                enabled = true,
                selected = true,
                dark = dark,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ProjectionHudIconButton(icon: String, onClick: () -> Unit, dark: Boolean, contentDescription: String, modifier: Modifier = Modifier) {
    Box(
        modifier.size(52.dp).clip(CircleShape).background(ProjectionHudSurface(dark)).semantics { this.contentDescription = contentDescription }.clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(icon, style = COUITheme.textStyles.headlineS, color = ProjectionHudPrimary(dark))
    }
}

@Composable
private fun ProjectionHudAction(icon: String, label: String, onClick: () -> Unit, enabled: Boolean, selected: Boolean, dark: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.widthIn(min = 116.dp).clip(RoundedCornerShape(16.dp))
            .background(if (selected) COUITheme.colorScheme.primary else ProjectionHudSurface(dark))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(icon, style = COUITheme.textStyles.bodyM, color = if (selected) Color.White else ProjectionHudPrimary(dark))
        Text(label, style = COUITheme.textStyles.bodyXS, color = if (selected) Color.White else ProjectionHudPrimary(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ProjectionHudModeSwitcher(items: List<String>, selectedIndex: Int, onSelectedIndexChange: (Int) -> Unit, dark: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(ProjectionHudSurface(dark))) {
        SegmentButton(items = items, selectedIndex = selectedIndex, onSelectedIndexChange = onSelectedIndexChange, modifier = Modifier.fillMaxWidth().padding(4.dp))
    }
}

@Composable
private fun ProjectionHudOrientationControl(title: String, items: List<String>, selectedIndex: Int, onSelectedIndexChange: (Int) -> Unit, dark: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(ProjectionHudSurface(dark)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = COUITheme.textStyles.bodyXS, color = ProjectionHudSecondary(dark))
        items.forEachIndexed { index, label ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(if (selectedIndex == index) COUITheme.colorScheme.primary else Color.Transparent)
                    .clickable { onSelectedIndexChange(index) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (selectedIndex == index) Color.White else ProjectionHudSecondary(dark)))
                Text(label, style = COUITheme.textStyles.bodyXS, color = if (selectedIndex == index) Color.White else ProjectionHudPrimary(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ProjectionHudSpeedCard(dark: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(ProjectionHudSurface(dark)).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(stringResource(Res.string.proj_nav_speed), style = COUITheme.textStyles.bodyXS, color = ProjectionHudSecondary(dark))
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            // Vehicle speed is not part of the navigation response yet. Keep the
            // value unknown instead of displaying a guessed zero.
            Text("--", style = COUITheme.textStyles.headlineS, color = ProjectionHudPrimary(dark))
            Text(stringResource(Res.string.proj_nav_speed_unit), style = COUITheme.textStyles.bodyXS, color = ProjectionHudSecondary(dark), modifier = Modifier.padding(bottom = 3.dp))
        }
        Text(stringResource(Res.string.proj_nav_speed_unavailable), style = COUITheme.textStyles.bodyXS, color = ProjectionHudSecondary(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ProjectionHudCastAction(label: String, active: Boolean, enabled: Boolean, onClick: () -> Unit, dark: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(16.dp))
            .background(if (active) COUITheme.colorScheme.primary else ProjectionHudSurface(dark))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(if (active) Color.White else ProjectionHudSecondary(dark)))
        Text(label, style = COUITheme.textStyles.bodyXS, color = if (active) Color.White else ProjectionHudPrimary(dark), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ProjectionHudSurface(dark: Boolean) = COUITheme.colorScheme.card.copy(alpha = 1f)

@Composable
private fun ProjectionHudPrimary(dark: Boolean) = COUITheme.colorScheme.labelPrimary

@Composable
private fun ProjectionHudSecondary(dark: Boolean) = COUITheme.colorScheme.labelSecondary

@Composable
private fun ProjectionLogsCard(lines: List<String>, modifier: Modifier = Modifier) {
    Card(modifier) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(Res.string.proj_nav_logs), style = COUITheme.textStyles.headlineXS)
            if (lines.isEmpty()) Text(stringResource(Res.string.proj_nav_logs_empty), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
            lines.forEach { line -> Text(line, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun ProjectionNavSection(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).then(modifier)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = COUITheme.textStyles.headlineXS)
            content()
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
) {
    Box(modifier.then(if (rounded) Modifier.clip(RoundedCornerShape(14.dp)) else Modifier).background(if (dark) Color(0xFF07131F) else Color(0xFFE5EFF2))) {
        if (mapVisible && historyHost != null && identity != null && origin != null) {
            historyHost.ProjectionMap3D(
                ProjectionMapRequest(
                    identity = identity, visible = mapVisible, origin = origin, destination = destination,
                    route = route?.points.orEmpty(), places = places, dark = dark, interactive = interactive,
                    zoom = zoom, headingDegrees = heading, resetKey = 0, traffic = traffic,
                    cameraAction = cameraAction, cameraActionId = cameraActionId, headingMode = headingMode, onCameraIdle = onCameraIdle,
                ),
                Modifier.fillMaxSize(),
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
