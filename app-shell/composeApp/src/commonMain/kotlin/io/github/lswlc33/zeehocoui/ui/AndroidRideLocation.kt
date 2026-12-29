package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import kotlin.time.Clock

private data class ParkingNavigationTarget(val identity: AppFeatureIdentity, val point: HistoryMapPoint, val address: String)

val HistoryMapVehicleMarkerColor = Color(0xFFFF9500)
val HistoryMapUserMarkerColor = Color(0xFFAF52DE)

internal const val PARKING_ADDRESS_LINE_MIN_HEIGHT_DP = 24f

internal data class ParkingAddressPresentation(
    val maxLines: Int,
    val textAlign: TextAlign,
    val softWrap: Boolean,
    val leadingFade: Boolean,
)

internal fun parkingAddressPresentation(hasVisualOverflow: Boolean): ParkingAddressPresentation =
    ParkingAddressPresentation(maxLines = 1, textAlign = TextAlign.End, softWrap = false, leadingFade = hasVisualOverflow)

internal fun parkingAddressLeadingFadeWidth(widthPx: Float, requestedPx: Float): Float =
    if (!widthPx.isFinite() || !requestedPx.isFinite() || widthPx <= 0f || requestedPx <= 0f) 0f
    else minOf(widthPx, requestedPx)

internal fun parkingAddressTrailingOffset(availableWidth: Int, contentWidth: Int): Int =
    if (availableWidth < 0 || contentWidth < 0) 0 else availableWidth - contentWidth

@Composable
internal fun ParkingAddressLine(
    address: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    var viewportWidth by remember { mutableIntStateOf(0) }
    var contentWidth by remember(address) { mutableIntStateOf(0) }
    val presentation = parkingAddressPresentation(viewportWidth > 0 && contentWidth > viewportWidth)
    val fadeWidthPx = with(LocalDensity.current) { 18.dp.toPx() }
    val fade = if (presentation.leadingFade) {
        Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
            drawContent()
            val fadeEnd = parkingAddressLeadingFadeWidth(size.width, fadeWidthPx)
            if (fadeEnd > 0f) drawRect(
                brush = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = fadeEnd),
                blendMode = BlendMode.DstIn,
            )
        }
    } else Modifier
    Layout(
        content = {
            Text(
                address,
                style = style,
                color = color,
                textAlign = presentation.textAlign,
                maxLines = presentation.maxLines,
                softWrap = presentation.softWrap,
                overflow = TextOverflow.Clip,
                onTextLayout = { result ->
                    contentWidth = if (result.lineCount > 0) (result.getLineRight(0) - result.getLineLeft(0)).roundToInt() else 0
                },
            )
        },
        modifier = modifier.fillMaxWidth().heightIn(min = PARKING_ADDRESS_LINE_MIN_HEIGHT_DP.dp)
            .clipToBounds().onSizeChanged { viewportWidth = it.width }.then(fade),
    ) { measurables, constraints ->
        val content = measurables.single().measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        val requestedWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else content.width
        val width = maxOf(constraints.minWidth, minOf(constraints.maxWidth, requestedWidth))
        val height = content.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            content.placeRelative(parkingAddressTrailingOffset(width, content.width), 0)
        }
    }
}

/** Same parking content as the native root; only map rendering and OS intents cross the host port. */
@Composable
internal fun AndroidRideLocationPage(source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val host = LocalHistoryHostPort.current
    val repository = LocalAndroidRideRepository.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val identity = source.historyIdentity()
    val window = LocalWindowInfo.current
    val visit = LocalParkingMapVisit.current
    val mapVisible = source.mapVisible || visit?.allows(identity) == true
    val parkingSession = parkingSessionPolicy(
        mapVisible = mapVisible,
        identityCurrent = identity != null && (repository == null || repository.featureIdentityCurrent(identity)),
        windowFocused = window.isWindowFocused,
    )
    val displaySession = parkingSession.display
    val requestActive = parkingSession.requestsActive
    // Parking consumes the current shared reply; a page-local snapshot must not mask future refreshes.
    val position = parkingPositionForDisplay(displaySession, source.responses["vehicle_home"]?.takeIf { it.ok }?.obj())
    val car = position?.let { HistoryMapPoint(it.latitude, it.longitude) }
    val carAddress = rememberParkingAddress(source, position, host, displaySession, requestActive, visit)
    val modes = listOf(HistoryMapMode.Both, HistoryMapMode.Vehicle, HistoryMapMode.Me)
    var modeIndex by rememberSaveable { mutableIntStateOf(0) }
    val mode = modes[modeIndex]
    var device by remember(identity, displaySession) { mutableStateOf(HistoryMapLocationState()) }
    var deviceAt by remember(identity, displaySession) { mutableLongStateOf(0L) }
    val deviceAddress = rememberParkingPointAddress(source, device.point, host, displaySession, requestActive, visit)
    // Request the first device fix when the visible parking session enters the map.
    var locate by remember(identity, mapVisible) { mutableIntStateOf(1) }
    var recenter by remember(identity, mapVisible) { mutableIntStateOf(0) }
    var viewportAction by remember(identity) { mutableStateOf("") }
    var viewportActionId by remember(identity) { mutableIntStateOf(0) }
    var satellite by rememberSaveable { mutableStateOf(false) }
    var layers by remember(identity, displaySession) { mutableStateOf(false) }
    var navigation by remember(identity, displaySession) { mutableStateOf<ParkingNavigationTarget?>(null) }
    val unavailableMessage = stringResource(Res.string.parking_navigation_unavailable)
    fun unavailable() { scope.launch { snackbar.showSnackbar(unavailableMessage) } }
    fun requestLocate() { if (requestActive && host != null && identity != null && !device.locating) locate++ }
    fun camera(action: String) { if (requestActive) { viewportAction = action; viewportActionId++ } }
    fun navigate(point: HistoryMapPoint?, address: String) {
        if (requestActive && identity != null && point != null) navigation = ParkingNavigationTarget(identity, point, address)
    }
    LaunchedEffect(repository, identity, requestActive, visit) {
        if (!requestActive || repository == null || identity == null) return@LaunchedEffect
        pollParkingPosition(
            isCurrent = { window.isWindowFocused && repository.state.value.parkingVisible(identity, visit) && repository.featureIdentityCurrent(identity) },
            refresh = { repository.refreshParkingPosition(identity, visit) },
        )
    }
    val description = stringResource(Res.string.parking_map_description)
    val backdrop = rememberPageBackdrop()
    val popupBlur = rememberPopupMaterialBlur(backdrop)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = COUITheme.colorScheme.background,
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                    Icon(COUIIcons.Back, stringResource(Res.string.parking_back))
                }
                SegmentButton(
                    items = listOf(stringResource(Res.string.parking_mode_both), stringResource(Res.string.parking_mode_car), stringResource(Res.string.parking_mode_me)),
                    selectedIndex = modeIndex,
                    onSelectedIndexChange = { index ->
                        modeIndex = index; recenter++
                        if (modes[index] != HistoryMapMode.Vehicle && (device.point == null || Clock.System.now().toEpochMilliseconds() - deviceAt >= 5 * 60_000L)) requestLocate()
                    }, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { if (requestActive) layers = true }, enabled = displaySession, modifier = Modifier.size(36.dp), material = false,
                    backgroundColor = androidx.compose.ui.graphics.Color.Transparent) {
                    Icon(COUIIcons.Layers, stringResource(Res.string.parking_layers))
                }
            }
        },
        snackbarHost = { SnackbarHost(state = snackbar, modifier = Modifier.navigationBarsPadding()) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).navigationBarsPadding()
            .padding(horizontal = 12.dp).padding(bottom = 8.dp)
            .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)) {
            if (!mapVisible) {
                Column(Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)).background(COUITheme.colorScheme.card).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                    Text(stringResource(Res.string.parking_hidden), style = COUITheme.textStyles.headlineS)
                    Text(stringResource(Res.string.parking_hidden_hint), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                }
            } else {
                val panelMaxHeight = (maxHeight / 2).coerceAtMost(280.dp)
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(COUITheme.colorScheme.card)
                        .semantics { contentDescription = description }) {
                        if (displaySession && identity != null && host != null) {
                            host.MapSurface(
                                HistoryMapRequest(identity, visible = true, latitude = car?.latitude, longitude = car?.longitude,
                                    recenter = recenter, locate = locate, locationActive = requestActive && mode != HistoryMapMode.Vehicle,
                                    satellite = satellite, mode = mode, zoom = 19.0,
                                    preserveViewportOnPositionUpdate = true, parkingVisit = visit,
                                    onLocation = { readout ->
                                        val latest = repository?.state?.value ?: source
                                        val currentSession = displaySession && latest.parkingVisible(identity, visit) && latest.matchesHistory(identity) &&
                                            (repository == null || repository.featureIdentityCurrent(identity))
                                        if (currentSession && requestActive && window.isWindowFocused) {
                                            device = readout
                                            deviceAt = if (readout.point != null && !readout.locating && readout.error == null)
                                                Clock.System.now().toEpochMilliseconds() else 0L
                                        }
                                    }, viewportAction = viewportAction, viewportActionId = viewportActionId), Modifier.fillMaxSize(),
                            )
                            Row(
                                Modifier.align(Alignment.TopEnd).padding(top = 48.dp, end = 10.dp)
                                    .background(COUITheme.colorScheme.card, RoundedCornerShape(50))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (mode != HistoryMapMode.Me) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(14.dp).background(HistoryMapVehicleMarkerColor, CircleShape))
                                    Text(stringResource(Res.string.parking_mode_car), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelPrimary)
                                }
                                if (mode != HistoryMapMode.Vehicle) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(14.dp).background(HistoryMapUserMarkerColor, CircleShape))
                                    Text(stringResource(Res.string.parking_mode_me), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelPrimary)
                                }
                            }
                        } else Text(stringResource(Res.string.ride_parity_map_unavailable), Modifier.align(Alignment.Center), style = COUITheme.textStyles.bodyM)
                    }
                    Column(Modifier.fillMaxWidth().heightIn(max = panelMaxHeight).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (mode != HistoryMapMode.Vehicle && (device.locating || device.error != null)) {
                            ParkingLocateNotice(device, onRetry = { requestLocate() }, onSettings = { if (host?.openLocationSettings() != true) unavailable() })
                        } else if (car == null && mode != HistoryMapMode.Me) {
                            Card(Modifier.fillMaxWidth()) { Text(stringResource(Res.string.parking_no_points), Modifier.padding(12.dp), style = COUITheme.textStyles.bodyS) }
                        }
                        if (mode != HistoryMapMode.Me) ParkingPositionPanel(
                            label = stringResource(Res.string.parking_mode_car),
                            address = carAddress.ifBlank { stringResource(Res.string.parking_return_vehicle) },
                            detail = car?.let { stringResource(Res.string.parking_coordinates, parkingCoordinate(it.longitude), parkingCoordinate(it.latitude)) } ?: "—",
                            canRecenter = car != null, canNavigate = car != null && host != null,
                            onRecenter = { camera("recenter_vehicle") }, onNavigate = { navigate(car, carAddress) },
                            recenterLabel = stringResource(Res.string.parking_recenter_car),
                        )
                        if (mode != HistoryMapMode.Vehicle) {
                            val distance = if (car != null && device.point != null) parkingDistanceMeters(car, checkNotNull(device.point)) else null
                            val distanceText = when {
                                distance == null -> stringResource(Res.string.parking_distance_unknown)
                                distance < 1000 -> stringResource(Res.string.parking_distance_m, distance.roundToInt().toString())
                                else -> stringResource(Res.string.parking_distance_km, androidRideNumber(distance / 1000.0))
                            }
                            ParkingPositionPanel(
                                label = stringResource(Res.string.parking_mode_me),
                                address = deviceAddress.ifBlank { stringResource(if (device.locating) Res.string.parking_locating else Res.string.parking_address_missing) },
                                detail = distanceText, canRecenter = host != null && !device.locating, canNavigate = device.point != null && host != null,
                                onRecenter = { if (device.point == null) requestLocate() else camera("recenter_me") }, onNavigate = { navigate(device.point, deviceAddress) },
                                recenterLabel = stringResource(Res.string.parking_recenter_me),
                            )
                        }
                    }
                }
            }
        }
        // Modal content stays outside the recorded page and belongs to the root COUI popup host.
        CompositionLocalProvider(LocalPageBackdrop provides backdrop, LocalPopupMaterialBlur provides popupBlur) {
            CouiBottomSheet(show = layers && displaySession, title = stringResource(Res.string.parking_layers), onDismiss = { layers = false }) {
                SegmentButton(items = listOf(stringResource(Res.string.parking_standard), stringResource(Res.string.parking_satellite)),
                    selectedIndex = if (satellite) 1 else 0, onSelectedIndexChange = { satellite = it == 1 },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp))
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { CardListGroup {
                    item { ParkingMapProviderPreference { unavailable() } }
                } }
            }
            val target = navigation?.takeIf { displaySession && source.matchesHistory(it.identity) }
            CouiBottomSheet(show = target != null, title = stringResource(Res.string.parking_navigation_title), onDismiss = { navigation = null }) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { CardListGroup {
                    HistoryMapNavigationProvider.entries.forEach { provider -> item {
                        BasicComponent(title = stringResource(when (provider) {
                            HistoryMapNavigationProvider.Amap -> Res.string.parking_nav_amap
                            HistoryMapNavigationProvider.Baidu -> Res.string.parking_nav_baidu
                            HistoryMapNavigationProvider.Tencent -> Res.string.parking_nav_tencent
                            HistoryMapNavigationProvider.Google -> Res.string.parking_nav_google
                        }), onClick = {
                            navigation = null
                            if (target != null && requestActive && source.parkingVisible(target.identity, visit) && source.matchesHistory(target.identity) &&
                                host?.navigate(target.identity, target.point.latitude, target.point.longitude, target.address, provider, visit) != true) unavailable()
                        })
                    } }
                } }
            }
        }
    }
}

@Composable
private fun ParkingPositionPanel(label: String, address: String, detail: String, canRecenter: Boolean, canNavigate: Boolean,
    onRecenter: () -> Unit, onNavigate: () -> Unit, recenterLabel: String, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth(), cornerRadius = 20.dp, insideMargin = PaddingValues(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onRecenter, enabled = canRecenter, modifier = Modifier.size(44.dp)
                .background(COUITheme.colorScheme.secondaryContainer, androidx.compose.foundation.shape.CircleShape)) {
                Icon(COUIIcons.Location, recenterLabel, tint = COUITheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, Modifier.fillMaxWidth(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary,
                    textAlign = TextAlign.Start, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ParkingAddressLine(address, style = COUITheme.textStyles.headlineXS, modifier = Modifier.fillMaxWidth())
                Text(detail, Modifier.fillMaxWidth(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary,
                    textAlign = TextAlign.Start, softWrap = true)
            }
            IconButton(onClick = onNavigate, enabled = canNavigate, modifier = Modifier.size(44.dp)) {
                Icon(COUIIcons.Send, stringResource(Res.string.parking_navigate), tint = COUITheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun ParkingLocateNotice(state: HistoryMapLocationState, onRetry: () -> Unit, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth(), cornerRadius = 16.dp, insideMargin = PaddingValues(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(when {
                state.locating -> Res.string.parking_locating
                state.error == HistoryMapLocationError.Permission -> Res.string.parking_location_permission
                state.error == HistoryMapLocationError.NoService -> Res.string.parking_location_no_service
                state.error == HistoryMapLocationError.Timeout -> Res.string.parking_location_timeout
                state.error == HistoryMapLocationError.Unsupported -> Res.string.parking_location_unsupported
                else -> Res.string.parking_location_failed
            }), style = COUITheme.textStyles.bodyS)
            if (!state.locating) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRetry) { Text(stringResource(Res.string.parking_locate)) }
                if (state.error == HistoryMapLocationError.Permission || state.error == HistoryMapLocationError.NoService)
                    Button(onClick = onSettings) { Text(stringResource(Res.string.parking_settings)) }
            }
        }
    }
}
