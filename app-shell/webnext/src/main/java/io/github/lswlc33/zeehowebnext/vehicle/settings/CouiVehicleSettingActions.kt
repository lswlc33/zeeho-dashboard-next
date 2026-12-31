package io.github.lswlc33.zeehowebnext

import org.json.JSONObject
import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingActions as SharedActions

internal data class VehicleSettingRequest(val endpoint:String,val body:JSONObject)
internal object CouiVehicleSettingActions {
    fun requests(spec:VehicleSetting,value:String,vin:String,before:JSONObject) = SharedActions.requests(spec.shared(),value,vin,checkNotNull(before.settingsJson())).map { VehicleSettingRequest(it.endpoint,JSONObject(it.body.toString())) }
    fun comparisonValue(root:JSONObject?,spec:VehicleSetting) = SharedActions.comparisonValue(root.settingsJson(),spec.shared())
    fun verifyTargets(spec:VehicleSetting,value:String) = SharedActions.verifyTargets(spec.shared(),value)
    fun observedFields(spec:VehicleSetting) = SharedActions.observedFields(spec.shared())
    fun confirmationFields(spec:VehicleSetting) = SharedActions.confirmationFields(spec.shared()).map(::vehicleSettingsAndroidResource)
}
internal fun specValueOf(info:JSONObject?,spec:VehicleSetting) = io.github.lswlc33.zeehocoui.vehicle.settings.specValueOf(info.settingsJson(),spec.shared())
internal fun settingFieldTitle(key:String) = vehicleSettingsAndroidResource(io.github.lswlc33.zeehocoui.vehicle.settings.settingFieldTitle(key))

/** 保持车辆设置 JSON 取值口径：点路径、数值去 .0、布尔转 1/0，未知值保持空串。 */
internal fun JSONObject?.vehicleSettingValue(key: String): String {
    var value: Any? = this
    for (part in key.split('.')) value = (value as? JSONObject)?.opt(part)
    return when (value) {
        is String -> value.takeUnless { it == "null" }.orEmpty()
        is Number -> value.toString().removeSuffix(".0")
        is Boolean -> if (value) "1" else "0"
        else -> ""
    }
}