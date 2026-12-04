package io.github.lswlc33.zeehocoui.vehicle.settings

fun optionLabel(spec: VehicleSetting, value: String, text: (Int, List<Any>) -> String): String {
    fun string(id: Int, vararg args: Any) = text(id, args.toList())
    spec.optionLabels[value]?.let { return it }
    val declared = spec.options.firstOrNull { it.first == value }?.second ?: 0
    if (declared != 0) return string(declared)
    val number = value.toIntOrNull() ?: return string(VehicleSettingsText.csd_unknown_value)
    return when {
        // 官方 App 选色页没有色名，只按色板格子的色号展示，不把协议内部值编造成颜色名称。
        spec.key.endsWith("Color") -> string(VehicleSettingsText.cv_color_id, number)
        spec.key == "automaticShutdownTimeout" -> string(VehicleSettingsText.cv_minutes, number)
        spec.key.contains("Speed") && number in 0..999 -> if (value == "999") string(VehicleSettingsText.cv_unlimited)
            else string(VehicleSettingsText.cv_speed, number)
        spec.key.contains("Time") -> string(VehicleSettingsText.cv_seconds, number)
        else -> string(VehicleSettingsText.csd_unknown_value)
    }
}

fun settingValueLabel(spec: VehicleSetting, raw: String, text: (Int, List<Any>) -> String): String {
    fun string(id: Int, vararg args: Any) = text(id, args.toList())
    return when {
    raw.isBlank() -> string(VehicleSettingsText.cv_not_available)
    // 按键测试就是用户主动输入的试验值，确认框必须如实保留它，不能替换成另一个动作名称。
    spec.bodyKind == "button_test" -> raw
    spec.noState || spec.control == VehicleControl.Switch -> when (raw) {
        "1" -> string(VehicleSettingsText.cv_switch_on)
        "0" -> string(VehicleSettingsText.cv_switch_off)
        else -> string(VehicleSettingsText.csd_unknown_value)
    }
    spec.control == VehicleControl.Value -> when {
        spec.unit.isNotBlank() && raw.toDoubleOrNull()?.isFinite() == true -> "$raw ${spec.unit}"
        spec.key == "mediaBluetoothMusicChannel" -> string(VehicleSettingsText.csd_channel_unrecognized)
        else -> string(VehicleSettingsText.csd_unknown_value)
    }
    spec.bodyKind == "chargePower" -> optionLabel(spec, raw, text)
    spec.control == VehicleControl.Slider && raw.toFloatOrNull()?.isFinite() == true -> "$raw%"
    spec.options.any { it.first == raw } || spec.bodyKind.startsWith("speed:") -> optionLabel(spec, raw, text)
    else -> string(VehicleSettingsText.csd_unknown_value)
}

}

fun settingIssueTitle(issue: CouiSettingDisplayPolicy.Issue): Int = when (issue) {
    CouiSettingDisplayPolicy.Issue.SharedVehicle -> VehicleSettingsText.cv_shared_readonly
    CouiSettingDisplayPolicy.Issue.NotLoaded -> VehicleSettingsText.csd_not_loaded
    CouiSettingDisplayPolicy.Issue.UnsupportedModel -> VehicleSettingsText.csd_model_unavailable
    CouiSettingDisplayPolicy.Issue.Unsupported -> VehicleSettingsText.csd_unsupported
    CouiSettingDisplayPolicy.Issue.MissingValue -> VehicleSettingsText.csd_missing_value
    CouiSettingDisplayPolicy.Issue.InvalidValue -> VehicleSettingsText.csd_invalid_value
    CouiSettingDisplayPolicy.Issue.UnknownOption -> VehicleSettingsText.csd_unknown_option
    CouiSettingDisplayPolicy.Issue.ReadOnly -> VehicleSettingsText.csd_read_only
}

fun settingDescriptor(
    spec: VehicleSetting,
    raw: String,
    issue: CouiSettingDisplayPolicy.Issue?,
    explanation: String?,
    text: (Int, List<Any>) -> String,
): String? {
    fun string(id: Int, vararg args: Any) = text(id, args.toList())
    val actionOnly = spec.noState || spec.bodyKind in setOf("nfc", "share", "tire_band", "button_test")
    val controlShowsValue = !spec.noWrite && !actionOnly && !spec.bodyKind.startsWith("speed:") &&
        spec.control in setOf(VehicleControl.Switch, VehicleControl.Choice, VehicleControl.Slider, VehicleControl.Palette)
    return CouiSettingDisplayPolicy.summary(
        current = if (actionOnly) null else settingValueLabel(spec, raw, text),
        issue = issue?.let { string(settingIssueTitle(it)) },
        explanation = explanation,
        controlShowsValue = controlShowsValue,
    )
}

