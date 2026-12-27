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
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import io.github.lswlc33.zeehocoui.platform.MediaCapability
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionMapKind
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.sanitizeProjectionLog
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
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
    var pendingAutoStart by remember(identity) { mutableStateOf(false) }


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
        stringResource(Res.string.proj_nav_quick_fuel) to "加油站",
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
        formatHomeLocalDateTime(System.currentTimeMillis(), "yyyy-MM-dd HH:mm:ss.SSS") + " " + sanitizeProjectionLog(entry)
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
        val stamp = formatHomeLocalDateTime(System.currentTimeMillis(), "yyyy-MM-dd HH:mm:ss.SSS")
        pageLogs = (pageLogs + stamp + " " + event.take(40) + " · " + result.take(40)).takeLast(30)
        historyHost?.logProjectionNavigation(event, result)
    }
    fun navigationArgs(): JsonObject = buildJsonObject {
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
        outputRoute?.steps?.firstOrNull()?.let { step -> put("instruction", step.instruction); put("instructionDistance", step.distanceMeters) }
    }
    /** The map kind chosen in the projection settings page (defaults to driving). */
    fun selectedMapKind(): ProjectionMapKind = when (media.castSettings()["mapKind"]?.lowercase()) {
        "motorcycle" -> ProjectionMapKind.Motorcycle
        "walking" -> ProjectionMapKind.Walking
        "electric" -> ProjectionMapKind.Electric
        else -> ProjectionMapKind.Driving
    }

    fun startNavigation() {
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
            val args = navigationArgs()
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
    fun beginProjection() {
        if (!carLifeAvailable || mediaSession.busy) return
        when {
            navigationRunning -> stopNavigation()
            else -> startNavigation()
        }
    }
    fun choosePlace(place: ProjectionNavPlace) {
        selectedPlaceRaw = encodeProjectionPlace(place)
        pendingAutoStart = true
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
        pendingAutoStart = false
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

    LaunchedEffect(pendingAutoStart, currentRoute, destinationMode, selectedPlace, routeLoading, routeFailed, mediaSession.busy, carLifeAvailable, origin, state.mapVisible) {
        if (!pendingAutoStart || !destinationMode) return@LaunchedEffect
        if (routeFailed) { pendingAutoStart = false; return@LaunchedEffect }
        if (currentRoute == null || selectedPlace == null || routeLoading) return@LaunchedEffect
        if (!carLifeAvailable || mediaSession.busy || origin == null || !state.mapVisible) return@LaunchedEffect
        pendingAutoStart = false
        startNavigation()
    }

    LaunchedEffect(navigationTab) {
        if (!destinationMode) {
            searching = false
            keyboardController?.hide()
        }
    }

    CouiPage(
        title = stringResource(Res.string.proj_nav_title),
        onBack = onBack,
        wide = isWideWindow(),
        actions = {
            IconButton(onClick = { onOpen("vehicle_link/settings") }) { Text("⚙", style = COUITheme.textStyles.bodyM) }
        },
        snackbarHostState = mediaSession.snackbar,
        floatingToolbar = {
            Box(Modifier.navigationBarsPadding()) {
                FloatingNavigationBarScrim(Modifier.align(Alignment.BottomCenter))
                FloatingEditToolbar(visible = true, materialEffect = true) {
                    FloatingEditToolbarItem(
                        onClick = { onOpen("vehicle_link/settings") },
                        icon = COUIIcons.Settings,
                        label = stringResource(Res.string.vp_cast_settings),
                        enabled = !mediaSession.busy,
                    )
                    FloatingEditToolbarItem(
                        onClick = ::beginProjection,
                        icon = COUIIcons.ScreenMirroring,
                        label = stringResource(Res.string.vp_project_now),
                        enabled = canStartNavigation || navigationRunning,
                    )
                }
            }
        },
        overlays = {
            AndroidMediaSessionOverlays(mediaSession)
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
                        if (!destinationMode) stringResource(Res.string.proj_nav_cruise_preview)
                        else selectedPlace?.name?.let { name -> stringResource(Res.string.proj_nav_destination_selected) + " · " + name }
                            ?: stringResource(Res.string.proj_nav_preview_hint),
                        style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelSecondary,
                        maxLines = 2,
                    )
                }
            }
        }
        item(key = "projection_preview") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp), cornerRadius = 22.dp) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(22.dp))) {
                    ProjectionMapCanvas(
                        historyHost,
                        identity,
                        origin,
                        selectedPlace.takeIf { destinationMode },
                        currentRoute.takeIf { destinationMode },
                        if (destinationMode) nearby.orEmpty() else emptyList(),
                        if (destinationMode) traffic?.roads.orEmpty() else emptyList(),
                        state.mapVisible,
                        dark,
                        16.3,
                        bearing,
                        ProjectionMapHeadingMode.Route,
                        false,
                        ProjectionMapCameraAction.None,
                        0,
                        false,
                        Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val needsMapSettings = !state.mapVisible
        val needsLocationRetry = origin == null && !positionLoading && state.mapVisible && identity != null
        if (needsMapSettings || needsLocationRetry) {
            item(key = "projection_navigation_settings") {
                ProjectionNavSection(stringResource(Res.string.proj_nav_settings)) {
                    if (needsMapSettings) ProjectionNavAction(
                        title = stringResource(Res.string.proj_nav_open_map_settings),
                        summary = stringResource(Res.string.proj_nav_open_map_settings_hint),
                        onClick = { scope.launch { repository.setMapVisible(true) } },
                    )
                    if (needsLocationRetry) ProjectionNavAction(
                        title = stringResource(Res.string.proj_nav_location_retry),
                        summary = if (positionFailed) stringResource(Res.string.proj_nav_location_missing) else "",
                        onClick = { positionRefresh++ },
                    )
                }
            }
        }
        item(key = "projection_navigation_mode") {
            SegmentButton(
                items = navigationTabLabels,
                selectedIndex = navigationTab,
                onSelectedIndexChange = { navigationTab = it.coerceIn(0, 1) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            )
        }
        item(key = "projection_controls") {
            if (destinationMode) {
                ProjectionNavSection(navigationTabLabels[0]) {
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
                    ) {}
                    Row(Modifier.fillMaxWidth().horizontalScroll(quickScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        quickFilters.forEach { (label, keyword) -> Chip(selected = query == keyword, onClick = { query = keyword; submitSearch(keyword); keyboardController?.hide() }, label = label, enabled = searchReady) }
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
                    if (searchLoading) Text(stringResource(Res.string.proj_nav_loading), style = COUITheme.textStyles.bodyXS)
                    if (searchFailed) Text(stringResource(Res.string.proj_nav_search_failed), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.error)
                    if (searchResults?.isEmpty() == true) Text(stringResource(Res.string.proj_nav_search_empty), style = COUITheme.textStyles.bodyXS)
                    searchResults.orEmpty().take(10).forEach { place ->
                        val away = projectionAwayText(origin, place.point)
                        Card(Modifier.fillMaxWidth()) {
                            BasicComponent(
                                title = place.name,
                                summary = listOf(place.district, place.address, away).filter { it.isNotBlank() }.joinToString(" · "),
                                onClick = { choosePlace(place) },
                            )
                        }
                    }
                    if (state.mapVisible && selectedPlace != null) {
                        Text(stringResource(Res.string.proj_nav_destination_selected), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                        Text(selectedPlace.name, style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val destinationSummary = listOf(selectedPlace.district, selectedPlace.address).filter { it.isNotBlank() }.joinToString(" · ")
                        if (destinationSummary.isNotBlank()) Text(destinationSummary, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        ProjectionNavAction(title = stringResource(Res.string.proj_nav_clear_destination), onClick = ::clearDestination)
                    } else if (state.mapVisible) {
                        Text(stringResource(Res.string.proj_nav_no_destination), style = COUITheme.textStyles.bodyM)
                    }
                    if (state.mapVisible) {
                        when {
                            routeLoading -> Text(stringResource(Res.string.proj_nav_loading), style = COUITheme.textStyles.bodyXS)
                            routeFailed -> Text(stringResource(Res.string.proj_nav_route_failed), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.error)
                            currentRoute != null -> {
                                Text(stringResource(Res.string.proj_nav_route_distance, currentRoute.distanceMeters.toInt(), (currentRoute.durationSeconds / 60).toInt()), style = COUITheme.textStyles.bodyS)
                                Text(stringResource(Res.string.proj_nav_route_ready_hint), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                                Text(traffic?.summary?.takeIf { it.isNotBlank() }?.let { stringResource(Res.string.proj_nav_traffic) + ": " + it } ?: stringResource(if (trafficLoading) Res.string.proj_nav_loading else Res.string.proj_nav_traffic_unavailable), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (routeFailed) ProjectionNavAction(title = stringResource(Res.string.proj_nav_retry), onClick = { routeRetry++ })
                    }
                    Text(castStatus, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                    if (navigationRunning) ProjectionNavAction(title = stringResource(Res.string.proj_nav_cast_stop), enabled = carLifeAvailable && !mediaSession.busy, onClick = ::beginProjection)
                    else if (currentRoute != null && !routeLoading) ProjectionNavAction(title = stringResource(Res.string.proj_nav_cast_fullscreen), enabled = canStartNavigation, onClick = ::beginProjection)
                }
                if (state.mapVisible) ProjectionNavSection(stringResource(Res.string.proj_nav_nearby)) {
                    when {
                        nearbyLoading -> Text(stringResource(Res.string.proj_nav_loading), style = COUITheme.textStyles.bodyXS)
                        nearby == null -> Text(stringResource(Res.string.proj_nav_data_unavailable), style = COUITheme.textStyles.bodyXS)
                        nearby.isNullOrEmpty() -> Text(stringResource(Res.string.proj_nav_nearby_empty), style = COUITheme.textStyles.bodyXS)
                        else -> nearby.orEmpty().take(8).forEach { place ->
                            Card(Modifier.fillMaxWidth()) {
                                BasicComponent(
                                    title = place.name,
                                    summary = listOf(place.district, place.address, projectionAwayText(origin, place.point)).filter { it.isNotBlank() }.joinToString(" · "),
                                    onClick = { choosePlace(place) },
                                )
                            }
                        }
                    }
                }
            } else {
                ProjectionNavSection(navigationTabLabels[1]) {
                    Text(stringResource(if (origin != null) Res.string.proj_nav_cruise_ready else Res.string.proj_nav_cruise_unavailable), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Text(castStatus, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                    ProjectionNavAction(
                        title = if (navigationRunning) stringResource(Res.string.proj_nav_cast_stop) else stringResource(Res.string.proj_nav_cast_fullscreen),
                        enabled = canStartNavigation || navigationRunning,
                        onClick = ::beginProjection,
                    )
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
private fun ProjectionNavAction(
    title: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    summary: String = "",
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            title,
            style = COUITheme.textStyles.bodyM,
            color = if (enabled) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary,
        )
        if (summary.isNotBlank()) Text(summary, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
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
