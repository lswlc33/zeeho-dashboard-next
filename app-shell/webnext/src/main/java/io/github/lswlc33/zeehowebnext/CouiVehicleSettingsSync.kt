package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/** 仅同步已经完成的读快照；不发请求，不在用户编辑/写入时覆盖页面值。 */
@Composable
internal fun CouiVehicleSettingsSync(
    state: CouiState,
    blocked: Boolean,
    onSnapshot: (CouiReply, CouiReply, CouiReply?, CouiReply?) -> Unit,
) {
    LaunchedEffect(state.accountEpoch, state.vehicleEpoch, state.updatedAt, blocked) {
        if (blocked || state.updatedAt <= 0 || state.vehicle == null) return@LaunchedEffect
        val items = state.responses["vehicle_set_items"] ?: return@LaunchedEffect
        val info = state.responses["vehicle_set_info"] ?: return@LaunchedEffect
        onSnapshot(items, info, state.responses["vehicle_home"], state.responses["charge_power_options"])
    }
}
