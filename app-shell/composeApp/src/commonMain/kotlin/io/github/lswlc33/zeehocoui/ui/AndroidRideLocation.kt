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
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidRideLocationPage(state: AppState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberAndroidRideFeedback()
    var layer by remember { mutableIntStateOf(0) }
    // Privacy guard precedes both coordinates and reported address access.
    val position = if (state.mapVisible) androidRidePosition(state) else null
    AndroidRideScaffold(stringResource(Res.string.ride_parity_location), state, onBack, modifier, feedback) {
        item("map_surface") {
            AndroidRideCard {
                Box(Modifier.fillMaxWidth().height(300.dp).padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(if (!state.mapVisible) Res.string.ride_parity_location_hidden else Res.string.ride_parity_map_unavailable),
                            style = COUITheme.textStyles.headlineS)
                        Text(stringResource(if (!state.mapVisible) Res.string.ride_parity_location_hidden_hint else Res.string.ride_parity_map_unavailable_hint),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    }
                }
                ChipTabRow(tabs = listOf(stringResource(Res.string.ride_parity_standard_map), stringResource(Res.string.ride_parity_satellite_map)),
                    selectedTabIndex = layer, onTabSelected = { layer = it; feedback.unavailable() })
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_layers), summary = stringResource(Res.string.ride_parity_action_unavailable), onClick = feedback.unavailable) }
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_recenter), onClick = feedback.unavailable) }
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_my_location), onClick = feedback.unavailable) }
                }
            }
        }
        item("map_vehicle_panel") {
            AndroidRideSection(stringResource(Res.string.ride_parity_vehicle_position))
            AndroidRideCard { CardListGroup {
                item { BasicComponent(title = state.vehicle?.name.orEmpty().ifBlank { stringResource(Res.string.ride_parity_need_vehicle) },
                    summary = if (!state.mapVisible) stringResource(Res.string.ride_parity_location_hidden) else position?.address?.ifBlank { "—" } ?: "—") }
                if (state.mapVisible) {
                    item { BasicComponent(title = stringResource(Res.string.ride_parity_coordinates),
                        summary = position?.let { it.latitude.toString() + ", " + it.longitude.toString() } ?: "—") }
                }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_navigate),
                    summary = stringResource(Res.string.ride_parity_action_unavailable), onClick = feedback.unavailable) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_find_vehicle),
                    summary = stringResource(Res.string.ride_parity_action_unavailable), onClick = feedback.unavailable) }
                item { BasicComponent(title = stringResource(Res.string.ride_parity_location_visibility),
                    summary = stringResource(if (state.mapVisible) Res.string.ride_parity_location_shown_hint else Res.string.ride_parity_location_hidden_hint),
                    onClick = feedback.unavailable) }
            } }
        }
    }
}
