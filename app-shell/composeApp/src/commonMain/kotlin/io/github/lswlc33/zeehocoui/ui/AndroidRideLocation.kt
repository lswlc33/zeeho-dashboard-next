package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidRideLocationPage(source: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val load = rememberAndroidRideLoad(source, if (source.mapVisible) listOf(AndroidRideRequest("vehicle_home", "vehicle_home")) else emptyList())
    val state = load.state
    val feedback = rememberAndroidRideFeedback(load)
    val historyHost = LocalHistoryHostPort.current
    val repository = LocalAndroidRideRepository.current
    val scope = rememberCoroutineScope()
    val identity = state.historyIdentity()
    var recenter by remember(identity) { mutableIntStateOf(0) }
    var locate by remember(identity, state.mapVisible) { mutableIntStateOf(0) }
    var layer by remember { mutableIntStateOf(0) }
    // Privacy guard precedes both coordinates and reported address access.
    val position = if (state.mapVisible) androidRidePosition(state) else null
    var address by remember(identity, state.mapVisible, position) { mutableStateOf("") }
    val current = rememberUpdatedState(state)
    LaunchedEffect(identity, state.mapVisible, position, historyHost) {
        if (!state.mapVisible || identity == null || position == null || historyHost == null || position.address.isNotBlank()) return@LaunchedEffect
        val result = historyHost.address(identity, position.latitude, position.longitude)
        if (current.value.mapVisible && current.value.matchesHistory(identity)) address = result.orEmpty()
    }
    AndroidRideScaffold(stringResource(Res.string.ride_parity_location), state, onBack, modifier, feedback) {
        item("map_surface") {
            AndroidRideCard {
                if (state.mapVisible && position != null && identity != null && historyHost != null) {
                    historyHost.MapSurface(HistoryMapRequest(identity, visible = true, latitude = position.latitude,
                        longitude = position.longitude, recenter = recenter, locate = locate), Modifier.fillMaxWidth().height(300.dp))
                } else Box(Modifier.fillMaxWidth().height(300.dp).padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(if (!state.mapVisible) Res.string.ride_parity_location_hidden else Res.string.ride_parity_map_unavailable),
                            style = COUITheme.textStyles.headlineS)
                        Text(stringResource(if (!state.mapVisible) Res.string.ride_parity_location_hidden_hint else Res.string.ride_parity_map_unavailable_hint),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    }
                }
                ChipTabRow(tabs = listOf(stringResource(Res.string.ride_parity_standard_map), stringResource(Res.string.ride_parity_satellite_map)),
                    selectedTabIndex = layer, onTabSelected = { if (it == 0) layer = it else feedback.unavailable() })
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_layers), summary = stringResource(Res.string.ride_parity_action_unavailable), onClick = feedback.unavailable) }
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_recenter), enabled = state.mapVisible && historyHost != null && position != null, onClick = { recenter++ }) }
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_my_location),
                        enabled = state.mapVisible && historyHost != null && position != null, onClick = { locate++ }) }
                }
            }
        }
        item("map_vehicle_panel") {
            AndroidRideSection(stringResource(Res.string.ride_parity_vehicle_position))
            AndroidRideCard { CardListGroup {
                item { BasicComponent(title = state.vehicle?.name.orEmpty().ifBlank { stringResource(Res.string.ride_parity_need_vehicle) },
                    summary = if (!state.mapVisible) stringResource(Res.string.ride_parity_location_hidden) else position?.address?.ifBlank { address.ifBlank { "—" } } ?: "—") }
                if (state.mapVisible) {
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_coordinates),
                        summary = position?.let { it.latitude.toString() + ", " + it.longitude.toString() } ?: "—") }
                }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_navigate),
                    enabled = state.mapVisible && position != null && identity != null && historyHost != null, onClick = {
                        if (state.mapVisible && position != null && identity != null && historyHost != null &&
                            !historyHost.navigate(identity, position.latitude, position.longitude, position.address.ifBlank { address })) feedback.unavailable()
                    }) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_find_vehicle),
                    summary = stringResource(Res.string.ride_parity_action_unavailable), onClick = feedback.unavailable) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_location_visibility),
                    summary = stringResource(if (state.mapVisible) Res.string.ride_parity_location_shown_hint else Res.string.ride_parity_location_hidden_hint),
                    onClick = { if (repository != null) scope.launch { repository.setMapVisible(!state.mapVisible) } else feedback.unavailable() }) }
            } }
        }
    }
}
