package io.github.lswlc33.zeehocoui.vehicle.settings

/**
 * 车辆设置的唯一行目录：协议构造、分组/行顺序、附加入口及命名口径由此导出。
 * 可用性、身份、确认和写后回读仍由既有策略与操作层决定。
 */
object CouiVehicleSettingCatalog {
    const val meterBatteryId = "local-meter-battery"

    /** 原页面的 60 个构造按原始声明顺序保留；生产 [settings] 从最终目录投影。 */
    private val protocolSettings = listOf(
        // ---- 骑行偏好 ----
        // 最高车速限制：一个下拉合成两个车机字段（原版 SET_ROWS 的 gate/displayKey 写法）——
        // 开关位 maximumSpeed（0 关 / 1 开）+ 限速值 maximumSpeedLimit（10/15/20/25 km/h）。
        // 写入按目标值拆两条：0 → 只发 commond 71/0；其它 → 先 71/1 打开，再 69/<速度>。
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_max_speed, "maximumSpeed", setOf("MAXIMUM_SPEED"),
            "71", VehicleControl.Choice,
            listOf("0" to VehicleSettingsText.cv_switch_off, "10" to 0, "15" to 0, "20" to 0, "25" to 0),
            gateKey = "maximumSpeed", displayKey = "maximumSpeedLimit",
            valueCommand = "69", bodyKind = "maxspeed"),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_kinetic, "kineticEnergyRecovery", setOf("KINETIC_ENERGY_RECOVERY"), "62", VehicleControl.Choice, listOf("0" to VehicleSettingsText.cv_switch_off, "1" to VehicleSettingsText.cv_standard, "2" to VehicleSettingsText.cv_enhanced)),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_cruise, "cruiseControlHold", setOf("CRUISE_CONTROL_HOLD"), "64", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_etcs, "etcsTractionControl", setOf("E_TCS_TRACTION_CONTROL", "TCS_TRACTION_CONTROL"), "59", VehicleControl.Switch),
        // 保留 SET_ROWS 的协议项；常用功能优先的顺序统一交给展示策略。
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_extended, "extendedRange", setOf("LOW_BATTERY_LONG_RANGE", "EXTENDED_RANGE"), "72", VehicleControl.Switch, version = ""),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_precision, "precisionEndurance", setOf("PRECISION_ENDURANCE"), "55", VehicleControl.Switch, version = ""),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_brake, "barkePower", setOf("BRAKE_POWER"), "57", VehicleControl.Switch),
        // 2026-11-25 官方请求确认为 109，写后继续核对本次回读。
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_steep_descent, "steepSlopeDescent", setOf("STEEP_SLOPE_DESCENT"), "109", VehicleControl.Switch),
        // AE7 双电动力模式（160，powerMode 0/1）；驾驶模式汇总已按旧版移除，不复用这条写码。
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_dual_power, "powerMode", setOf("DRIVING_MODE_SETTING", "POWER_MODE"), "160", VehicleControl.Switch, modelAe7 = true, dedupeKey = "dualPower"),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_eco_speed, "ecoMaxSpeed", setOf("CUSTOMIZE_MAX_SPEED", "CUSTOMIZE_MAXIMUM_SPEED"), "63", VehicleControl.Choice, bodyKind = "speed:eco"),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_street_speed, "streetMaxSpeed", setOf("CUSTOMIZE_MAX_SPEED", "CUSTOMIZE_MAXIMUM_SPEED"), "63", VehicleControl.Choice, bodyKind = "speed:street"),
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_sport_speed, "sportMaxSpeed", setOf("CUSTOMIZE_MAX_SPEED", "CUSTOMIZE_MAXIMUM_SPEED"), "63", VehicleControl.Choice, bodyKind = "speed:sport"),
        // NITRO 能力项与补充字段合为一行，避免重复占位；官方写码 161。
        VehicleSetting(VehicleGroup.Ride, VehicleSettingsText.cv_nitro, "nitro", setOf("NITRO"), "161", VehicleControl.Switch),

        // ---- 辅助驾驶 ----
        VehicleSetting(VehicleGroup.Assist, VehicleSettingsText.cv_bsd, "radarBsd", setOf("RADAR_BLIND_MONITOR"), "81", VehicleControl.Choice, listOf("0" to VehicleSettingsText.cv_switch_off, "1" to VehicleSettingsText.cv_standard, "2" to VehicleSettingsText.cv_sensitive)),
        VehicleSetting(VehicleGroup.Assist, VehicleSettingsText.cvp_lane_assist, "driverAssistSetting.laneAssist", setOf("VISUAL_ASSIST_DRIVING"), "180", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Assist, VehicleSettingsText.cvp_reverse_image, "driverAssistSetting.reverseImage", setOf("REVERSE_IMAGING"), "181", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Assist, VehicleSettingsText.cv_rcw, "radarRcw", setOf("RADAR_RCW", "RADAR_BLIND_MONITOR"), "82", VehicleControl.Choice, listOf("0" to VehicleSettingsText.cv_switch_off, "1" to VehicleSettingsText.cv_standard, "2" to VehicleSettingsText.cv_sensitive), supportParents = setOf("RADAR_BLIND_MONITOR")),
        VehicleSetting(VehicleGroup.Assist, VehicleSettingsText.cv_parking, "automaticParking", setOf("AUTOMATIC_PARKING_GO"), "51", VehicleControl.Switch),

        // ---- 解锁与钥匙 ----
        VehicleSetting(VehicleGroup.Key, VehicleSettingsText.cv_inductive_distance, "inductiveDistance", setOf("INDUCTIVE_UNLOCKING_2", "INDUCTIVE_UNLOCKING"), "54", VehicleControl.Choice, listOf("1" to VehicleSettingsText.cv_near, "3" to VehicleSettingsText.cv_default, "5" to VehicleSettingsText.cv_far)),
        VehicleSetting(VehicleGroup.Key, VehicleSettingsText.cv_password, "passwordUnlocking", setOf("PASSWORD_UNLOCKING"), "74", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Key, VehicleSettingsText.cv_nfc, "originNfc", setOf("CUSTOM_NFC", "CUSTOM_NFC_SETTING"), "", VehicleControl.Value, bodyKind = "nfc"),
        // 车辆分享与 NFC 都保留管理页导航入口，面板的接口由主代理接入。
        VehicleSetting(VehicleGroup.Key, VehicleSettingsText.cv_share, "vehicleShare", setOf("SHARE"), "", VehicleControl.Value, bodyKind = "share"),

        // ---- 安防设置：保留原读写通道；主开关与对应时长由展示策略相邻排列。----
        VehicleSetting(VehicleGroup.Safety, VehicleSettingsText.cv_vibration, "inducedVibration", setOf("INDUCED_VIBRATION_GO"), "61", VehicleControl.Choice, listOf("0" to VehicleSettingsText.cv_weak, "1" to VehicleSettingsText.cv_standard, "2" to VehicleSettingsText.cv_sensitive, "3" to VehicleSettingsText.cv_switch_off)),
        VehicleSetting(VehicleGroup.Safety, VehicleSettingsText.cv_timeout, "automaticShutdownSwitch", setOf("AUTOMATIC_SHUTDOWN_TIMEOUT"), "103", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Safety, VehicleSettingsText.cv_timeout_time, "automaticShutdownTimeout", setOf("AUTOMATIC_SHUTDOWN_TIMEOUT"), "108", VehicleControl.Choice, listOf(5, 10, 20, 30, 60).map { it.toString() to 0 }, supportParents = setOf("AUTOMATIC_SHUTDOWN_TIMEOUT")),
        VehicleSetting(VehicleGroup.Safety, VehicleSettingsText.cv_shutdown, "automaticShutdown", setOf("AUTO_SHUTDOWN_TIME_GO"), "32", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Safety, VehicleSettingsText.cv_shutdown_time, "leaveOffTime", setOf("AUTO_SHUTDOWN_TIME_GO"), "33", VehicleControl.Choice, listOf(3, 5, 10, 30, 60, 120, 180).map { it.toString() to 0 }, supportParents = setOf("AUTO_SHUTDOWN_TIME_GO")),

        // ---- 便捷骑行 ----
        // 两条通道共用 easyReadyGo 回读，行 key 分开；63/62 组合预设与 38 独立开关并存。
        VehicleSetting(VehicleGroup.Sensor, VehicleSettingsText.cv_easy, "easyReadyGo", setOf("EASY_RIDE", "QUICK_RIDE"), "63", VehicleControl.Switch, bodyKind = "easy"),
        VehicleSetting(VehicleGroup.Sensor, VehicleSettingsText.cvp_easy_two, "easyReadyGo", setOf("EASY_RIDE", "QUICK_RIDE"), "38", VehicleControl.Switch, dedupeKey = "easyReadyGoV2"),
        VehicleSetting(VehicleGroup.Sensor, VehicleSettingsText.cv_cushion, "cushionSensor", setOf("E_CUSHION_SENSOR"), "66", VehicleControl.Switch, supportParents = setOf("E_CUSHION_SENSOR")),
        VehicleSetting(VehicleGroup.Sensor, VehicleSettingsText.cv_edge, "edgeSupportSensing", setOf("EDGE_SUPPORT_SENSING"), "73", VehicleControl.Switch),

        // ---- 仪表设置（EXTRA_ROWS：2 里程单位 / 3 温度单位 / 5 时间格式，各是独立 commond） ----
        VehicleSetting(VehicleGroup.Meter, VehicleSettingsText.cv_mileage, "mileageUnit", setOf("INSTRUMENT_SETTING", "MILEAGE_UNIT"), "2", VehicleControl.Choice, listOf("1" to VehicleSettingsText.cv_metric, "2" to VehicleSettingsText.cv_imperial)),
        VehicleSetting(VehicleGroup.Meter, VehicleSettingsText.cv_temperature, "temperatureUnit", setOf("INSTRUMENT_SETTING", "TEMPERATURE_UNIT"), "3", VehicleControl.Choice, listOf("1" to VehicleSettingsText.cv_celsius, "2" to VehicleSettingsText.cv_fahrenheit)),
        VehicleSetting(VehicleGroup.Meter, VehicleSettingsText.cv_time, "timeFormat", setOf("INSTRUMENT_SETTING", "TIME_FORMAT"), "5", VehicleControl.Choice, listOf("1" to VehicleSettingsText.cv_12hour, "2" to VehicleSettingsText.cv_24hour)),

        // ---- 音效 ----
        // 蓝牙音乐声音通道：只有回读值，没有实测写入码（原版 kind=value）。
        VehicleSetting(VehicleGroup.Sound, VehicleSettingsText.cv_audio_channel, "mediaBluetoothMusicChannel", setOf("AUDIO_SET"), "", VehicleControl.Value, noWrite = true),
        // 节日音效（EXTRA_ROWS，能力表里没有对应的可写通道）。
        VehicleSetting(VehicleGroup.Sound, VehicleSettingsText.cv_easter_egg, "easterEggSwitch", emptySet(), "", VehicleControl.Switch, noWrite = true),
        // 音量：走 soundSize 专属接口（0-100，按 10 一档），原版是 EXTRA_ROWS（不靠能力表门禁）。
        // 只有一条：之前按 SOUND_EFFECT / SOUND_SIZE 写了两条，靠去重合并，反而能被「被移除的能力码」误判成置灰。
        VehicleSetting(VehicleGroup.Sound, VehicleSettingsText.cv_volume, "soundEffectSetting.soundSize", emptySet(), "", VehicleControl.Slider, range = 0f..100f, steps = 9, endpoint = "set_sound_size", bodyKind = "volume"),

        // ---- 灯效设置（顺序同 SET_ROWS：紧急制动提示 → 伴我回家(含时长) → AE7 灯效各项 → 自动近光灯）----
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_emergency, "emergencyBrakeFlash", setOf("EMERGENCY_BRAKE_FLASH"), "107", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_comehome, "comeHomeWithYou", setOf("COME_HOME_WITH_YOU"), "56", VehicleControl.Switch),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_comehome_time, "comeHomeWithYouTime", setOf("COME_HOME_WITH_YOU"), "58", VehicleControl.Choice, listOf(3, 10, 30, 60, 120, 180).map { it.toString() to 0 }, supportParents = setOf("COME_HOME_WITH_YOU")),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_park_effect, "lightEffectSetting.parkingDynamicEffect", setOf("LIGHTING_EFFECT"), "150", VehicleControl.Choice, listOf("1" to VehicleSettingsText.cv_switch_off, "2" to VehicleSettingsText.cv_solid, "3" to VehicleSettingsText.cv_flow, "4" to VehicleSettingsText.cv_breathing), modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_ride_effect, "lightEffectSetting.cyclingDynamicEffect", setOf("LIGHTING_EFFECT"), "151", VehicleControl.Choice, listOf("1" to VehicleSettingsText.cv_switch_off, "2" to VehicleSettingsText.cv_solid, "3" to VehicleSettingsText.cv_flow, "4" to VehicleSettingsText.cv_breathing), modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_charge_effect, "lightEffectSetting.chargingDynamicEffect", setOf("LIGHTING_EFFECT"), "158", VehicleControl.Choice, listOf("1" to VehicleSettingsText.cv_switch_off, "2" to VehicleSettingsText.cv_solid, "3" to VehicleSettingsText.cv_breathing), modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_eco_color, "lightEffectSetting.ecoColor", setOf("LIGHTING_EFFECT"), "152", VehicleControl.Palette, (1..24).map { it.toString() to 0 }, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_street_color, "lightEffectSetting.streetColor", setOf("LIGHTING_EFFECT"), "153", VehicleControl.Palette, (1..24).map { it.toString() to 0 }, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_sport_color, "lightEffectSetting.sportColor", setOf("LIGHTING_EFFECT"), "154", VehicleControl.Palette, (1..24).map { it.toString() to 0 }, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),
        VehicleSetting(VehicleGroup.Light, VehicleSettingsText.cv_lowbeam, "lightEffectSetting.lowBeamLight", setOf("LIGHTING_EFFECT"), "156", VehicleControl.Switch, modelAe7 = true, supportParents = setOf("LIGHTING_EFFECT")),

        // ---- 快捷方式设置（原版 CUSTOM_KEY_SET 与 AE7 的 CUSTOM_BUTTON_* 同属 `shortcut` 组） ----
        VehicleSetting(VehicleGroup.Shortcut, VehicleSettingsText.cv_custom_single, "customButtonSingle", setOf("CUSTOM_KEY_SET"), "142", VehicleControl.Choice, supportParents = setOf("CUSTOM_KEY_SET")),
        // Joystick 车型（AE7 / AE4 MY25）按官方 App 流程：先选独立/组合——独立设左/右，组合设一个组合键。
        VehicleSetting(VehicleGroup.Shortcut, VehicleSettingsText.cv_ck_mode, "ckMode", emptySet(), "", VehicleControl.Choice, bodyKind = "ck_mode", dedupeKey = "ckMode"),
        VehicleSetting(VehicleGroup.Shortcut, VehicleSettingsText.cv_custom_left, "customButtonLeft", setOf("CUSTOM_BUTTON_LEFT", "CUSTOM_BUTTON_HIGH"), "136", VehicleControl.Choice, modelJoystick = true),
        VehicleSetting(VehicleGroup.Shortcut, VehicleSettingsText.cv_custom_right, "customButtonRight", setOf("CUSTOM_BUTTON_RIGHT", "CUSTOM_BUTTON_HIGH"), "137", VehicleControl.Choice, modelJoystick = true),
        VehicleSetting(VehicleGroup.Shortcut, VehicleSettingsText.cv_custom_combo, "customButtonCombination", setOf("CUSTOM_BUTTON_COMBINATION", "CUSTOM_BUTTON_HIGH"), "149", VehicleControl.Choice, modelJoystick = true),
        VehicleSetting(VehicleGroup.Shortcut, VehicleSettingsText.cvp_button_test, "customButtonSingle", emptySet(), "142", VehicleControl.Choice, bodyKind = "button_test", dedupeKey = "buttonTest"),

        // ---- 电池与充电：读写行均保留，充电功率优先展示。----
        // 电池信息与设置为只读；锂电读数和本地历史复用这一行。
        VehicleSetting(VehicleGroup.Battery, VehicleSettingsText.cv_battery_info, "chargingPower", setOf("BATTERY_INFO_AND_SETTINGS"), "", VehicleControl.Value, noWrite = true, unit = "W", dedupeKey = "batteryInfo"),
        VehicleSetting(VehicleGroup.Battery, VehicleSettingsText.cv_lowpower, "lowPower", setOf("LOW_BATTERY_WARN"), "", VehicleControl.Slider, range = 10f..50f, steps = 7, endpoint = "set_lowpower", supportParents = setOf("LOW_BATTERY_WARN"), bodyKind = "lowpower"),
        // 档位来自本车 options；45 的参数只发瓦数，version 按官方实码为空串。
        VehicleSetting(VehicleGroup.Battery, VehicleSettingsText.cv_chargepower, "chargingPower", setOf("CHARGING_POWER_AE8", "CHARGING_POWER_STANDARD", "BATTERY_INFO_AND_SETTINGS"), "45", VehicleControl.Choice, bodyKind = "chargePower", version = "", dedupeKey = "chargePower"),
        VehicleSetting(VehicleGroup.Battery, VehicleSettingsText.cvp_phone_reminder, "lowPowerPhoneReminder", setOf("LOW_POWER_PHONE_REMIND"), "", VehicleControl.Switch, endpoint = "set_low_power_phone_remind", bodyKind = "phoneReminder", noState = true),
        // 只使用 battery_info 的真实充电读数，不发设置请求。
        VehicleSetting(VehicleGroup.Battery, VehicleSettingsText.cv_charge_info, "current", emptySet(), "", VehicleControl.Value, noWrite = true, unit = "A", fromBattery = true),

        // ---- 智能外设（胎压区间从云端逐轮读取/保存；投屏 Motoplay 已移除） ----
        VehicleSetting(VehicleGroup.Smart, VehicleSettingsText.cv_tire_band, "tireBand", emptySet(), "", VehicleControl.Choice, bodyKind = "tire_band", endpoint = "set_tire_sensor_setting"),

        // ---- 记录仪设置（EXTRA_ROWS：drivingRecorderSetting.*，云端没有写通道） ----
        VehicleSetting(VehicleGroup.Recorder, VehicleSettingsText.cv_recorder, "drivingRecorderSetting.privacyMode", emptySet(), "", VehicleControl.Switch, noWrite = true),
    )

    private data class Order(val primary: List<String>, val trailing: List<String> = emptyList())

    // 用户确认的展示布局；协议设置保留原业务分组，不能据展示位置改变车型或指令规则。
    private val groups = Order(listOf("Key", "Ride", "Assist", "Meter", "Battery", "Shortcut", "Sound", "Light", "Safety", "Smart"))
    private val rowOrder = mapOf(
        "Key" to Order(listOf(
            "inductive-unlock", "inductiveDistance", "passwordUnlocking", "originNfc", "vehicleShare",
            "easyReadyGo", "easyReadyGoV2", "cushionSensor", "edgeSupportSensing", "local-seat-visibility",
        )),
        "Ride" to Order(listOf(
            "custom-drive-mode", "etcsTractionControl", "barkePower", "kineticEnergyRecovery", "dualPower",
            "maximumSpeed", "nitro", "local-controller",
        )),
        "Assist" to Order(listOf(
            "radarBsd", "radarRcw", "cruiseControlHold", "automaticParking", "steepSlopeDescent",
            "driverAssistSetting.laneAssist", "driverAssistSetting.reverseImage",
        )),
        "Meter" to Order(listOf(
            "action-cast", "action-carlife", "action-wallpaper", "mileageUnit", "temperatureUnit", "timeFormat",
            "action-firmware",
        )),
        "Battery" to Order(listOf(
            "precisionEndurance", "batteryInfo", "chargePower", "current", "lowPower", "extendedRange", "lowPowerPhoneReminder", meterBatteryId,
        )),
        "Shortcut" to Order(listOf(
            "ckMode", "customButtonSingle", "customButtonLeft", "customButtonRight",
            "customButtonCombination",
        )),
        "Sound" to Order(listOf(
            "soundEffectSetting.soundSize", "action-audio", "mediaBluetoothMusicChannel", "easterEggSwitch",
        )),
        "Light" to Order(listOf(
            "lightEffectSetting.lowBeamLight", "emergencyBrakeFlash", "comeHomeWithYou", "comeHomeWithYouTime",
            "lightEffectSetting.parkingDynamicEffect", "lightEffectSetting.cyclingDynamicEffect",
            "lightEffectSetting.chargingDynamicEffect", "lightEffectSetting.ecoColor",
            "lightEffectSetting.streetColor", "lightEffectSetting.sportColor",
        )),
        "Safety" to Order(listOf(
            "inducedVibration", "automaticShutdown", "leaveOffTime", "automaticShutdownSwitch",
            "automaticShutdownTimeout",
        )),
        "Smart" to Order(listOf(
            "tireBand", "local-external-device",
        )),
    )

    /** 仅从设置页面移除；原协议定义与现有实现仍保留在完整目录中。 */
    private val hiddenEntryIds = setOf("ecoMaxSpeed", "streetMaxSpeed", "sportMaxSpeed", "buttonTest", "drivingRecorderSetting.privacyMode")

    val orderedGroups: List<VehicleGroup> = groups.primary.map(VehicleGroup::valueOf)

    private val additionalEntries = listOf(
        VehicleEntryDefinition(meterBatteryId, VehicleGroup.Battery, VehicleSettingsText.ae5i_battery_title,
            kind = VehicleEntryKind.LocalSetting, slot = VehicleEntrySlot.Append),
        VehicleEntryDefinition("inductive-unlock", VehicleGroup.Key, VehicleSettingsText.cf_inductive,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Prepend, destination = "inductive"),
        VehicleEntryDefinition("local-seat-visibility", VehicleGroup.Key, VehicleSettingsText.cvs_seat_title,
            kind = VehicleEntryKind.LocalSetting, slot = VehicleEntrySlot.Append,
            naming = VehicleEntryNaming(value = VehicleValueNaming.LocalChoice)),
        VehicleEntryDefinition("custom-drive-mode", VehicleGroup.Ride, VehicleSettingsText.cv_custom_drive_mode,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Prepend, destination = "custom_drive_mode"),
        VehicleEntryDefinition("local-controller", VehicleGroup.Ride, VehicleSettingsText.cc_title,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Append, destination = "controller"),
        VehicleEntryDefinition("action-cast", VehicleGroup.Meter, VehicleSettingsText.cm_cast_title,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Append, destination = "cast"),
        VehicleEntryDefinition("action-carlife", VehicleGroup.Meter, VehicleSettingsText.cl_title,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Append, destination = "carlife"),
        VehicleEntryDefinition("action-wallpaper", VehicleGroup.Meter, VehicleSettingsText.cv_tool_wallpaper,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Append, destination = "wallpapers"),
        VehicleEntryDefinition("action-firmware", VehicleGroup.Meter, VehicleSettingsText.cv_tool_firmware,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Append, destination = "ota"),
        VehicleEntryDefinition("action-audio", VehicleGroup.Sound, VehicleSettingsText.cv_tool_audio,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.AfterSetting, destination = "audio",
            afterId = "soundEffectSetting.soundSize"),
        VehicleEntryDefinition("local-external-device", VehicleGroup.Smart, VehicleSettingsText.cext_title,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Append, destination = "external_devices"),
        VehicleEntryDefinition("widget_entry", null, VehicleSettingsText.cf_widgets,
            kind = VehicleEntryKind.Navigation, slot = VehicleEntrySlot.Independent, destination = "widgets"),
    )

    /** 完整目录保留全部稳定 ID，展示删除不删除协议构造或改写业务分组。 */
    val entries: List<VehicleEntryDefinition> = run {
        val definitions = protocolSettings.map(::settingEntry) + additionalEntries
        val byId = definitions.associateBy(VehicleEntryDefinition::id)
        check(byId.size == definitions.size) { "Duplicate vehicle setting IDs" }
        val layoutIds = rowOrder.values.flatMap { it.primary + it.trailing }
        val independent = definitions.filter { it.slot == VehicleEntrySlot.Independent }
        val declaredIds = layoutIds + independent.map(VehicleEntryDefinition::id) + hiddenEntryIds
        check(declaredIds.size == declaredIds.toSet().size && declaredIds.toSet() == byId.keys) {
            "Every vehicle setting must occur once in the display layout or hidden inventory"
        }
        check(rowOrder.keys == orderedGroups.map(VehicleGroup::name).toSet())
        buildList {
            for (group in orderedGroups) {
                val order = checkNotNull(rowOrder[group.name])
                for (id in order.primary + order.trailing) {
                    // definition.group 只描述展示位置；setting.group 保留业务语义。
                    add(byId.getValue(id).copy(group = group))
                }
            }
            addAll(independent)
            addAll(definitions.filter { it.id in hiddenEntryIds }.map { it.copy(visibleInLayout = false) })
        }
    }

    /** 当前页面采用的静态布局；车型/状态等运行时显隐仍交给原策略。 */
    val visibleEntries: List<VehicleEntryDefinition> = entries.filter(VehicleEntryDefinition::visibleInLayout)

    /** 对外的协议清单使用目录展示顺序，不再保留另一份独立的生产排序。 */
    val settings: List<VehicleSetting> = entries.mapNotNull(VehicleEntryDefinition::setting)

    private val entriesByGroup = visibleEntries.filter { it.group != null }.groupBy { it.group }
    val independentEntries: List<VehicleEntryDefinition> = visibleEntries.filter { it.slot == VehicleEntrySlot.Independent }

    /** 只应用原有自定义按键显隐；其余不受支持/未加载行仍由 Resolver 置灰。 */
    fun rows(group: VehicleGroup, joystick: Boolean, combo: Boolean, demo: Boolean): List<VehicleEntryDefinition> =
        entriesByGroup[group].orEmpty().filter { CouiVehicleSettingPolicy.customKeyRowVisible(it.id, joystick, combo, demo) }

    /** 兼容旧展示策略调用方；未登记项保留原相对顺序，排在 trailing 项之前。 */
    fun <T> orderGroups(entries: List<T>, id: (T) -> String): List<T> = ordered(entries, groups, id)
    fun <T> orderRows(group: String, entries: List<T>, id: (T) -> String): List<T> =
        ordered(entries, rowOrder[group] ?: Order(emptyList()), id)

    private fun <T> ordered(entries: List<T>, order: Order, id: (T) -> String): List<T> {
        val ranks = order.primary.withIndex().associate { it.value to it.index } +
            order.trailing.withIndex().associate { it.value to order.primary.size + 1 + it.index }
        return entries.sortedBy { ranks[id(it)] ?: order.primary.size }
    }

    private fun settingEntry(setting: VehicleSetting): VehicleEntryDefinition = VehicleEntryDefinition(
        id = setting.rowKey,
        group = setting.group,
        title = setting.title,
        setting = setting,
        kind = when {
            setting.bodyKind in setOf("nfc", "share") -> VehicleEntryKind.Navigation
            setting.bodyKind == "ck_mode" -> VehicleEntryKind.LocalSetting
            setting.noWrite -> VehicleEntryKind.ReadOnly
            else -> VehicleEntryKind.CloudSetting
        },
        slot = VehicleEntrySlot.Setting,
        destination = when (setting.bodyKind) {
            "nfc" -> "vehicle_nfc"
            "share" -> "vehicle_share"
            else -> null
        },
        naming = naming(setting),
    )

    /** 从同一协议构造推导，不复制逐 ID 的值/选项行为表；已声明资源标签仍优先。 */
    private fun naming(setting: VehicleSetting): VehicleEntryNaming = VehicleEntryNaming(
        value = when {
            setting.bodyKind in setOf("nfc", "share") -> VehicleValueNaming.None
            setting.bodyKind == "tire_band" -> VehicleValueNaming.CloudRange
            setting.bodyKind == "ck_mode" -> VehicleValueNaming.LocalChoice
            setting.bodyKind == "button_test" -> VehicleValueNaming.RawTestValue
            setting.noState || setting.control == VehicleControl.Switch -> VehicleValueNaming.SwitchState
            setting.control == VehicleControl.Value -> VehicleValueNaming.ReadOnly
            setting.control == VehicleControl.Slider -> VehicleValueNaming.Percentage
            else -> VehicleValueNaming.Option
        },
        options = when {
            setting.bodyKind == "chargePower" -> VehicleOptionNaming.Watts
            setting.group == VehicleGroup.Shortcut && setting.bodyKind !in setOf("button_test", "ck_mode") -> VehicleOptionNaming.ButtonAction
            setting.key.endsWith("Color") -> VehicleOptionNaming.PaletteNumber
            setting.key == "automaticShutdownTimeout" -> VehicleOptionNaming.Minutes
            setting.key.contains("Speed") -> VehicleOptionNaming.Speed
            setting.key.contains("Time") -> VehicleOptionNaming.Seconds
            else -> VehicleOptionNaming.DeclaredResource
        },
    )
}
