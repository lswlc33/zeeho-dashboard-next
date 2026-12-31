package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppVehicle
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.MarkWithDividerPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import org.jetbrains.compose.resources.stringResource

/** Shared vehicle list. The row text opens full vehicle details; only the trailing mark selects it. */
@Composable
internal fun VehiclePickerContent(state: AppState, busy: Boolean, onSelect: (AppVehicle) -> Unit,
    onOpenDetail: (AppVehicle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val vehicles = state.vehiclePickerVehicles(aggregate = io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort.current.aggregateVehicles())
    Column(modifier.fillMaxWidth()) {
        if (vehicles.isEmpty() && state.vehicleListRefreshing) {
            LoadingPlaceholder(height = 180.dp)
            return@Column
        }
        if (vehicles.isEmpty()) {
            // Binding is always available through the plus icon in the sheet/page header.
            EmptyState(title = stringResource(Res.string.ios_no_vehicle), subtitle = stringResource(Res.string.ios_no_vehicle_hint),
                modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp).padding(horizontal = 16.dp))
        }
        listOf(false, true).forEach { shared ->
            val group = vehicles.filter { it.shared == shared }
            if (group.isNotEmpty()) {
                PreferenceCategory(title = stringResource(if (shared) Res.string.parity_shared_vehicles else Res.string.parity_own_vehicles))
                RowsCard {
                    group.forEach { vehicle ->
                        item(key = vehicle.ownerAccountId to vehicle.vin) {
                            MarkWithDividerPreference(
                                checked = vehicle.ownerAccountId == state.selectedVehicleAccountId && vehicle.vin == state.selectedVin,
                                onCheckedChange = { checked -> if (checked) onSelect(vehicle) },
                                title = vehicle.name.ifBlank { stringResource(Res.string.ios_vehicle_fallback) },
                                summary = listOf(
                                    vehicle.raw.text("vehicleTypeName", "typeName", "vehicleType", "type", "vehicleName"),
                                    stringResource(Res.string.ios_vehicle_id, vehicle.vin),
                                    stringResource(Res.string.ios_owner, accountLabel(state, vehicle.ownerAccountId)),
                                ).filter(String::isNotBlank).joinToString(" · "),
                                enabled = !busy && !vehicle.retained && !vehicle.stale,
                                onClick = { onOpenDetail(vehicle) },
                            )
                        }
                    }
                }
            }
        }
        vehicles.firstOrNull { it.ownerAccountId == state.selectedVehicleAccountId && it.vin == state.selectedVin }
            ?.let { SelectedVehicleInfo(state, it) }
    }
}

@Composable
private fun SelectedVehicleInfo(state: AppState, vehicle: AppVehicle) {
    val home = state.responses["vehicle_home"]?.takeIf { it.live }?.obj()?.takeIf {
        val vin = it.text("vinNo", "vin")
        vin.isBlank() || vin == vehicle.vin
    }
    fun field(vararg keys: String) = home?.text(*keys).orEmpty().ifBlank { vehicle.raw.text(*keys) }.trim()
    val model = listOf(field("vehicleType", "type"), field("vehicleTypeName", "typeName"))
        .filter(String::isNotBlank).distinctBy { it.lowercase() }.joinToString("/")
    val mileage = home?.number("totalRideMile", "totalMileage", "mileage")?.takeIf { it >= 0 }
        ?: state.status?.takeUnless { it.stale }?.mileageKm?.takeIf { it >= 0 }
        ?: vehicle.raw.number("totalRideMile", "totalMileage", "mileage")?.takeIf { it >= 0 }
    val unknown = stringResource(Res.string.ios_unknown)
    val owner = if (vehicle.shared) field("shareNickName", "shareName").ifBlank { unknown }
        else accountLabel(state, vehicle.ownerAccountId)
    PreferenceCategory(title = stringResource(Res.string.vman_info_card))
    RowsCard {
        item { BasicComponent(title = stringResource(Res.string.vman_vehicle_alias), summary = vehicle.name.ifBlank { unknown }) }
        item { BasicComponent(title = stringResource(Res.string.vman_vehicle_model), summary = model.ifBlank { unknown }) }
        item { BasicComponent(title = stringResource(Res.string.vman_activation_time), summary = field("activationDate").ifBlank { unknown }) }
        item { BasicComponent(title = stringResource(Res.string.parity_total_mileage), summary = reading(mileage, " km")) }
        item { BasicComponent(title = stringResource(Res.string.vman_vehicle_owner), summary = owner) }
    }
}
