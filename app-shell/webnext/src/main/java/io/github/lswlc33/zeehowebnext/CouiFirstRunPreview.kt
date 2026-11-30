package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.json.JSONArray
import org.json.JSONObject

internal val CouiState.previewMode: CouiPreviewMode
    get() = couiPreviewMode(accountsLoaded, accounts.size, selectedVin)

@Composable
internal fun CouiPreviewNotice(mode: CouiPreviewMode) {
    if (mode == CouiPreviewMode.None) return
    val notice = stringResource(when (mode) {
        CouiPreviewMode.FirstRun -> R.string.coui_preview_no_account
        CouiPreviewMode.OfficialVehicle -> R.string.coui_preview_no_vehicle
        CouiPreviewMode.None -> return
    })
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Text(notice, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
            .basicMarquee(iterations = Int.MAX_VALUE), maxLines = 1, softWrap = false,
            color = COUITheme.colorScheme.primary, style = COUITheme.textStyles.bodyS)
    }
}

@Composable
internal fun CouiPreviewAccountAction(onAdd: () -> Unit) {
    IconButton(onClick = onAdd) {
        Icon(COUIIcons.Settings, stringResource(R.string.home_topbar_settings))
    }
}

@Composable
internal fun rememberCouiFirstRunPreview(state: CouiState): CouiFirstRunPreview? {
    if (state.previewMode == CouiPreviewMode.None) return null
    val context = LocalContext.current
    val official = state.previewMode == CouiPreviewMode.OfficialVehicle
    return remember(context, official) { CouiFirstRunPreview(
        vehicleName = context.getString(R.string.coui_preview_vehicle),
        userName = context.getString(R.string.coui_preview_user),
        signature = context.getString(R.string.coui_preview_signature),
        vehicleVin = if (official) "MNC00000" else "",
    ) }
}

/** 合成展示值：没有账号、VIN、凭据、坐标或持久化入口。 */
internal class CouiFirstRunPreview(vehicleName: String, userName: String, signature: String, vehicleVin: String = "") {
    val vehicle = CouiVehicle(vehicleVin, vehicleName, "", JSONObject().put("vehicleType", "AE5i"))
    val remainingKm = 76.0
    val updatedAt = System.currentTimeMillis()
    val home = JSONObject().put("vehicleName", vehicleName).put("typeName", "AE5i")
        .put("bmssoc", 72).put("chargeState", 1).put("chargeTimeString", "46 min")
        .put("onlineStatus", 1).put("headLock", 1).put("seatLockState", 1)
        .put("totalRideMile", 1286.4).put("rideMileageMonth", 186.5)
        .put("ridingTimeMonthUnitMinute", 426).put("avgVelocityMonth", 26.3).put("green", 36.4)
        .put("activationDate", "2025-09-16").put("iotProperties", JSONArray().put(
            JSONObject().put("identify", "TBOX_Firmware").put("value", "1.2.4")))
    val battery = JSONObject().put("voltage", 71.6).put("current", 9.8).put("power", 702).put("batteryTemp", 30.5)
    val ride = JSONObject().put("rideMileageDay", 18.6).put("lastRideMileage", 12.4)
        .put("lastRidingTimeUnitMinute", 28).put("mileages", JSONArray(listOf(4, 9, 7, 0, 11, 14, 19)))
    val tires = JSONArray().put(JSONObject().put("sensorPosition", 1).put("tirePressure", 2.3).put("tireTemp", 25))
        .put(JSONObject().put("sensorPosition", 2).put("tirePressure", 2.5).put("tireTemp", 26))
    val user = JSONObject().put("nickName", userName).put("signature", signature).put("score", 1280)
        .put("postsNum", 8).put("followCount", 26).put("fansCount", 19)
    val analyse = JSONObject().put("rideMileage", 186.5).put("maxSpeed", 52)
        .put("ridingTimeUnitMinute", 426).put("accelerationTimes", 24).put("brakesTimes", 32).put("extremeSpeedNumber", 2)
    val eta = updatedAt + 88 * 60_000L
}
