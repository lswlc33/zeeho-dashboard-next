package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppVehicle
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.MarkPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import org.jetbrains.compose.resources.stringResource

/** Shared by the home sheet and the existing vehicles route; selection is owner + VIN. */
@Composable
internal fun VehiclePickerContent(state: AppState, busy: Boolean, onSelect: (AppVehicle) -> Unit,
    onRefresh: () -> Unit, modifier: Modifier = Modifier,
) {
    val vehicles = state.vehiclePickerVehicles(aggregate = io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort.current.aggregateVehicles())
    Column(modifier.fillMaxWidth()) {
        if (vehicles.isEmpty()) {
            EmptyState(title = stringResource(Res.string.ios_no_vehicle), subtitle = stringResource(Res.string.ios_no_vehicle_hint),
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp).padding(horizontal = 16.dp))
        }
        listOf(false, true).forEach { shared ->
            val group = vehicles.filter { it.shared == shared }
            if (group.isNotEmpty()) {
                PreferenceCategory(title = stringResource(if (shared) Res.string.parity_shared_vehicles else Res.string.parity_own_vehicles))
                RowsCard {
                    group.forEach { vehicle ->
                        item(key = vehicle.ownerAccountId to vehicle.vin) {
                            MarkPreference(
                                title = vehicle.name.ifBlank { stringResource(Res.string.ios_vehicle_fallback) },
                                summary = stringResource(Res.string.parity_vehicle_summary,
                                    stringResource(Res.string.ios_vehicle_id, vehicle.vin),
                                    stringResource(Res.string.ios_owner, accountLabel(state.accounts, vehicle.ownerAccountId))),
                                checked = vehicle.ownerAccountId == state.selectedVehicleAccountId && vehicle.vin == state.selectedVin,
                                enabled = !busy && !vehicle.retained && !vehicle.stale,
                                onClick = { onSelect(vehicle) },
                            )
                        }
                    }
                }
            }
        }
        LoadingButton(text = stringResource(Res.string.ios_refresh), isLoading = busy || state.vehicleListRefreshing,
            loadingText = stringResource(Res.string.ios_working), enabled = state.account != null && !busy && !state.vehicleListRefreshing,
            onClick = onRefresh, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
            colors = ButtonDefaults.textButtonColorsPrimary())
        state.vehicle?.let { vehicle ->
            PreferenceCategory(title = stringResource(Res.string.parity_current_vehicle))
            // 车辆型号 merges the explicit type name with the 车型 field the vehicle-art page
            // shows (shared vehicle_home/row reader).
            val model = vehicle.raw.text("vehicleTypeName", "typeName", "vehicleType", "type")
            val code = androidMediaOfficialType(androidMediaVehicleHome(state))
            RowsCard {
                item { BasicComponent(title = vehicle.name.ifBlank { stringResource(Res.string.ios_vehicle_fallback) }, summary = stringResource(Res.string.ios_vehicle_id, vehicle.vin)) }
                // One row: "model · code". Identical values collapse so the line never repeats itself.
                val typeLine = listOf(model, code).map(String::trim).filter(String::isNotEmpty).distinct().joinToString(" · ")
                item { BasicComponent(title = stringResource(Res.string.parity_vehicle_model), summary = typeLine.ifBlank { "—" }) }
                item { BasicComponent(title = stringResource(Res.string.ios_accounts), summary = accountLabel(state.accounts, vehicle.ownerAccountId)) }
                item { BasicComponent(title = stringResource(Res.string.parity_total_mileage), summary = reading(state.status?.mileageKm, " km")) }
            }
        }
    }
}
