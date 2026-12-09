package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

/** Same parking content as the native root; only map rendering and OS intents cross the host port. */
@Composable
internal fun AndroidRideLocationPage(source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val host = LocalHistoryHostPort.current
    val repository = LocalAndroidRideRepository.current
    val task = rememberUiTask()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val identity = source.historyIdentity()
    val window = LocalWindowInfo.current
    val visibleSession = source.mapVisible && window.isWindowFocused && identity != null &&
        (repository == null || repository.featureIdentityCurrent(identity))
    // Parking consumes the current shared reply; a page-local snapshot must not mask future refreshes.
    val position = parkingPositionForDisplay(visibleSession, source.responses["vehicle_home"]?.takeIf { it.ok }?.obj())
    val car = position?.let { HistoryMapPoint(it.latitude, it.longitude) }
    val carAddress = rememberParkingAddress(source, position, host, visibleSession)
    var modeIndex by rememberSaveable { mutableIntStateOf(HistoryMapMode.Vehicle.ordinal) }
    val mode = HistoryMapMode.entries[modeIndex.coerceIn(0, HistoryMapMode.entries.lastIndex)]
    var device by remember(identity, visibleSession) { mutableStateOf(HistoryMapLocationState()) }
    var deviceAt by remember(identity, visibleSession) { mutableLongStateOf(0L) }
    val deviceAddress = rememberParkingPointAddress(source, device.point, host, visibleSession)
    var locate by remember(identity, source.mapVisible) { mutableIntStateOf(0) }
    var recenter by remember(identity, source.mapVisible) { mutableIntStateOf(0) }
    var viewportAction by remember(identity) { mutableStateOf("") }
    var viewportActionId by remember(identity) { mutableIntStateOf(0) }
    var satellite by rememberSaveable { mutableStateOf(false) }
    var layers by remember(identity, visibleSession) { mutableStateOf(false) }
    var navigation by remember(identity, visibleSession) { mutableStateOf<ParkingNavigationTarget?>(null) }
    val unavailableMessage = stringResource(Res.string.parking_navigation_unavailable)
    fun unavailable() { scope.launch { snackbar.showSnackbar(unavailableMessage) } }
    fun requestLocate() { if (visibleSession && host != null && identity != null && !device.locating) locate++ }
    fun camera(action: String) { viewportAction = action; viewportActionId++ }
    fun navigate(point: HistoryMapPoint?, address: String) {
        if (visibleSession && identity != null && point != null) navigation = ParkingNavigationTarget(identity, point, address)
    }
    LaunchedEffect(repository, identity, source.mapVisible) {
        if (repository != null && identity != null && source.mapVisible) task.run { repository.callFeature(identity, "vehicle_home", emptyMap()) }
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
                TabRowWithContour(
                    tabs = listOf(stringResource(Res.string.parking_mode_car), stringResource(Res.string.parking_mode_me), stringResource(Res.string.parking_mode_both)),
                    selectedTabIndex = modeIndex,
                    onTabSelected = { index ->
                        modeIndex = index; recenter++
                        if (index != HistoryMapMode.Vehicle.ordinal && (device.point == null || Clock.System.now().toEpochMilliseconds() - deviceAt >= 5 * 60_000L)) requestLocate()
                    }, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { if (repository != null) scope.launch {
                    try {
                        repository.setMapVisible(!source.mapVisible)
                        if (repository.state.value.mapVisible && mode != HistoryMapMode.Vehicle && device.point == null) locate++
                    } catch (_: Exception) { unavailable() }
                } else unavailable() }, modifier = Modifier.size(36.dp), material = false) {
                    Icon(if (source.mapVisible) COUIIcons.Hide else COUIIcons.Show,
                        stringResource(if (source.mapVisible) Res.string.parking_hide else Res.string.parking_show))
                }
            }
        },
        snackbarHost = { SnackbarHost(state = snackbar, modifier = Modifier.navigationBarsPadding()) },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).navigationBarsPadding()
            .padding(horizontal = 12.dp).padding(bottom = 8.dp)
            .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)) {
            if (!source.mapVisible) {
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
                        if (identity != null && host != null) host.MapSurface(
                            HistoryMapRequest(identity, visible = true, latitude = car?.latitude, longitude = car?.longitude,
                                recenter = recenter, locate = locate, satellite = satellite, mode = mode, zoom = 16.0,
                                onLocation = { readout ->
                                    val currentSession = window.isWindowFocused && source.mapVisible &&
                                        (repository == null || repository.featureIdentityCurrent(identity))
                                    device = if (currentSession) readout else HistoryMapLocationState()
                                    deviceAt = if (currentSession && readout.point != null && !readout.locating && readout.error == null)
                                        Clock.System.now().toEpochMilliseconds() else 0L
                                }, viewportAction = viewportAction, viewportActionId = viewportActionId), Modifier.fillMaxSize())
                        else Text(stringResource(Res.string.ride_parity_map_unavailable), Modifier.align(Alignment.Center), style = COUITheme.textStyles.bodyM)
                        Card(Modifier.align(Alignment.TopEnd).padding(8.dp), cornerRadius = 20.dp, insideMargin = PaddingValues(2.dp)) {
                            Row {
                                IconButton(onClick = { layers = true }, modifier = Modifier.size(36.dp)) {
                                    Icon(COUIIcons.Layers, stringResource(Res.string.parking_layers))
                                }
                                IconButton(onClick = { if (repository != null) task.run { repository.refresh() } else unavailable() },
                                    modifier = Modifier.size(36.dp), enabled = !task.busy && !source.busy) {
                                    Icon(COUIIcons.Refresh, stringResource(Res.string.parking_refresh))
                                }
                            }
                        }
                    }
                    Column(Modifier.fillMaxWidth().heightIn(max = panelMaxHeight).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OperationNotice(task.error.ifBlank { source.error })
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
            CouiBottomSheet(show = layers && visibleSession, title = stringResource(Res.string.parking_layers), onDismiss = { layers = false }) {
                ChipTabRow(tabs = listOf(stringResource(Res.string.parking_standard), stringResource(Res.string.parking_satellite)),
                    selectedTabIndex = if (satellite) 1 else 0, onTabSelected = { satellite = it == 1 },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp))
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { CardListGroup {
                    item { ParkingMapProviderPreference { unavailable() } }
                } }
            }
            val target = navigation?.takeIf { visibleSession && source.matchesHistory(it.identity) }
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
                            if (target != null && source.mapVisible && source.matchesHistory(target.identity) &&
                                host?.navigate(target.identity, target.point.latitude, target.point.longitude, target.address, provider) != true) unavailable()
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
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = onRecenter, enabled = canRecenter, modifier = Modifier.size(44.dp)
                    .background(COUITheme.colorScheme.secondaryContainer, androidx.compose.foundation.shape.CircleShape)) {
                    Icon(COUIIcons.Location, recenterLabel, tint = COUITheme.colorScheme.primary)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                    Text(address, style = COUITheme.textStyles.headlineXS, maxLines = 2)
                }
                IconButton(onClick = onNavigate, enabled = canNavigate, modifier = Modifier.size(44.dp)) {
                    Icon(COUIIcons.Send, stringResource(Res.string.parking_navigate), tint = COUITheme.colorScheme.primary)
                }
            }
            Text(detail, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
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
