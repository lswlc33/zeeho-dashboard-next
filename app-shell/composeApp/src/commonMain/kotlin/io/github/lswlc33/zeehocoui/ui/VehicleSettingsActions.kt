package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlinx.serialization.json.JsonObject as JSONObject

/** 一步云端写入；执行方须在每一步发送前后重新核对捕获的身份，并按应答决定是否继续。 */
data class VehicleSettingRequest(val endpoint: String, val body: JSONObject)

/**
 * 设置行的生产动作：只生成请求与核对字段，不访问网络、账号或本机存储。
 * propertyOne 的协议和值域仍由 CouiVehicleSettingPolicy 决定，避免另维护一份指令表。
 */
object CouiVehicleSettingActions {
    fun requests(spec: VehicleSetting, value: String, vin: String, before: JSONObject): List<VehicleSettingRequest> {
        if (spec.noWrite) return emptyList()
        return when (spec.bodyKind) {
            // 胎压由 CouiTirePressureService 逐轮读写；本机偏好和管理入口也不走通用指令。
            "tire_band", "ck_mode", "nfc", "share" -> emptyList()
            "volume" -> listOf(VehicleSettingRequest("set_sound_size",
                vehicleSettingsJson(mapOf("size" to value.toInt(), "vcu" to vin))))
            "lowpower" -> listOf(VehicleSettingRequest("set_lowpower",
                vehicleSettingsJson(mapOf("ruleId" to "", "value" to value, "vcu" to vin))))
            "motoplay" -> listOf(VehicleSettingRequest("set_motoPlay",
                vehicleSettingsJson(mapOf("vinNo" to vin, "motoPlay" to value.toInt()))))
            "phoneReminder" -> listOf(VehicleSettingRequest("set_low_power_phone_remind",
                settingBody(CouiVehicleSettingPolicy.phoneReminderBody(
                    value == "1", vin, before.vehicleSettingValue("withdrawalStartTime"),
                    before.vehicleSettingValue("withdrawalEndTime")))))
            else -> CouiVehicleSettingPolicy.propertyWrites(spec.command, value, spec.bodyKind,
                spec.version, spec.valueCommand.ifBlank { "69" }).map { step ->
                VehicleSettingRequest("set_property", settingBody(step.body(vin)))
            }
        }
    }

    fun comparisonValue(root: JSONObject?, spec: VehicleSetting): String = if (spec.noState) {
        // 冻结整份接口会一同发送的时段，防止确认期间覆盖别处修改；不从时段猜开关状态。
        vehicleSettingsJson(mapOf("start" to root.vehicleSettingValue("withdrawalStartTime"),
            "end" to root.vehicleSettingValue("withdrawalEndTime"))).toString()
    } else specValueOf(root, spec)

    /** 必须命中的回读目标；只观察的副作用字段不参与成功判定。 */
    fun verifyTargets(spec: VehicleSetting, value: String): List<Pair<String, String>> = when {
        spec.bodyKind == "maxspeed" -> if (value == "0") listOf((spec.gateKey ?: spec.key) to "0")
            else listOf((spec.gateKey ?: spec.key) to "1", (spec.displayKey ?: spec.key) to value)
        spec.command == "136" -> listOf("customButtonLeft", "customButtonSingle", "customButtonLongPress").map { it to value }
        else -> listOf(spec.key to value)
    }

    fun observedFields(spec: VehicleSetting): List<String> = when {
        spec.key == "easyReadyGo" -> listOf("kineticEnergyRecovery", "barkePower", "cruiseControlHold", "steepSlopeDescent")
        spec.command == "149" -> listOf("passwordUnlockSwitch", "lightEffectSetting.pixelLight")
        else -> emptyList()
    }

    /** 确认提示关联字段的资源 ID；显示格式与选项文字仍由页面负责。 */
    fun confirmationFields(spec: VehicleSetting): List<Int> = when {
        spec.key == "easyReadyGo" -> listOf(VehicleSettingsText.cv_kinetic, VehicleSettingsText.cv_brake, VehicleSettingsText.cv_cruise, VehicleSettingsText.cv_steep_descent)
        spec.command == "136" -> listOf(VehicleSettingsText.cv_custom_left, VehicleSettingsText.cv_custom_single)
        spec.command == "149" -> listOf(VehicleSettingsText.csd_password_switch, VehicleSettingsText.csd_pixel_light)
        else -> emptyList()
    }

    private fun settingBody(fields: Map<String, Any?>): JSONObject = vehicleSettingsJson(fields)

}

/** 展示和写前比较共用；门控缺失或非法时为未知，不能冒充关闭。 */
fun specValueOf(info: JSONObject?, spec: VehicleSetting): String {
    val gate = spec.gateKey
    if (gate != null) return when (info.vehicleSettingValue(gate).lowercase()) {
        "0", "false" -> "0"
        "1", "true" -> info.vehicleSettingValue(spec.displayKey ?: spec.key)
        else -> ""
    }
    if (spec.bodyKind.startsWith("speed:")) return CouiTireSpeedPolicy.currentSpeed(info?.opt(spec.key)).orEmpty()
    return info.vehicleSettingValue(spec.key)
}

/** 只观察的副作用字段名称；确认文案与回读结果共用原资源，不引入新文案。 */
fun settingFieldTitle(key: String): Int = when (key) {
    "kineticEnergyRecovery" -> VehicleSettingsText.cv_kinetic
    "barkePower" -> VehicleSettingsText.cv_brake
    "cruiseControlHold" -> VehicleSettingsText.cv_cruise
    "steepSlopeDescent" -> VehicleSettingsText.cv_steep_descent
    "passwordUnlockSwitch" -> VehicleSettingsText.csd_password_switch
    "lightEffectSetting.pixelLight" -> VehicleSettingsText.csd_pixel_light
    else -> VehicleSettingsText.csd_related_setting
}


