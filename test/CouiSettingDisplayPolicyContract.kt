package io.github.lswlc33.zeehowebnext

/** 直接编译生产目录、解析器与动作；仅页面纯格式化函数使用原函数离线夹具。 */
fun main(args: Array<String>) {
    DisplayResources.language = args.firstOrNull() ?: "values"
    val catalog = CouiVehicleSettingCatalog
    val vehicleSettings = catalog.settings
    val policy = CouiSettingDisplayPolicy
    val context = android.content.Context()
    val text: (Int, List<Any>) -> String = { resource, values -> context.getString(resource, *values.toTypedArray()) }
    val sharedFormatter = args.getOrNull(1) == "shared"
    val commonText = settingsText(text)
    // Run the same independent expectations through both production formatter implementations.
    fun optionLabel(spec: VehicleSetting, value: String, context: android.content.Context): String =
        if (sharedFormatter) io.github.lswlc33.zeehocoui.vehicle.settings.optionLabel(spec.shared(), value, commonText)
        else io.github.lswlc33.zeehowebnext.optionLabel(spec, value, context)
    fun settingValueLabel(spec: VehicleSetting, raw: String, context: android.content.Context): String =
        if (sharedFormatter) io.github.lswlc33.zeehocoui.vehicle.settings.settingValueLabel(spec.shared(), raw, commonText)
        else io.github.lswlc33.zeehowebnext.settingValueLabel(spec, raw, context)
    fun settingDescriptor(spec: VehicleSetting, raw: String, issue: CouiSettingDisplayPolicy.Issue?, explanation: String?, context: android.content.Context): String? =
        if (sharedFormatter) io.github.lswlc33.zeehocoui.vehicle.settings.settingDescriptor(spec.shared(), raw,
            issue?.let { io.github.lswlc33.zeehocoui.vehicle.settings.CouiSettingDisplayPolicy.Issue.valueOf(it.name) }, explanation, commonText)
        else io.github.lswlc33.zeehowebnext.settingDescriptor(spec, raw, issue, explanation, context)
    var assertions = 0
    fun expect(value: Boolean, message: String) { assertions++; check(value) { message } }
    fun <T> equal(actual: T, expected: T, message: String) = expect(actual == expected, "$message: $actual != $expected")
    fun row(id: String) = vehicleSettings.single { it.rowKey == id }
    fun ids(group: String, input: List<VehicleEntryDefinition> = catalog.visibleEntries) =
        policy.vehicleRows(group, input.filter { it.group?.name == group }, VehicleEntryDefinition::id).map { it.id }
    fun adjacent(group: String, parent: String, child: String) {
        val ordered = ids(group, catalog.visibleEntries.reversed())
        equal(ordered.indexOf(child), ordered.indexOf(parent) + 1, "$group 子项跟随父功能")
    }

    val groupOrder = listOf("Key", "Ride", "Assist", "Meter", "Battery", "Shortcut", "Sound", "Light", "Safety", "Smart")
    val allOrderedGroups = policy.vehicleGroups(VehicleGroup.entries.reversed(), VehicleGroup::name)
    equal(allOrderedGroups.filter { it in catalog.orderedGroups }.map { it.name }, groupOrder, "固定展示分组顺序不依赖枚举声明")
    equal(allOrderedGroups.toSet(), VehicleGroup.entries.toSet(), "兼容排序保留业务枚举和未知展示组")
    equal(allOrderedGroups.size, VehicleGroup.entries.size, "兼容排序不删除业务组")
    equal(catalog.orderedGroups.map { it.name }, groupOrder, "生产目录与兼容显示策略使用相同分组顺序")
    val pageModel = CouiVehicleSettingResolver.resolvePage(VehicleSettingsContext(model = "AE7", demo = true, showUnavailable = true), VehicleSettingsSnapshot(), text)
    equal(pageModel.groups.keys.map { it.name }, groupOrder, "页面解析器保留生产目录分组顺序")
    equal(pageModel.groups.values.flatten().map { it.definition.id }.sorted(), catalog.visibleEntries.filter { it.group != null && it.id != "local-meter-battery" }.map { it.id }.sorted(), "页面渲染包含可见生产目录条目与附加入口")
    equal(pageModel.independent.map { it.definition.id }, listOf("widget_entry"), "小组件独立入口保留在分组之后")
    equal(pageModel.visibleCount, 68, "演示页面只统计68个可见条目")
    equal(pageModel.visibleCount, catalog.visibleEntries.size - 1, "显示计数来自与渲染相同的条目")
    equal(catalog.entries.size, 71, "完整目录保留71个定义")
    equal(vehicleSettings.size, 60, "完整业务设置保留60项")
    val hidden = catalog.entries.filterNot { it.visibleInLayout }
    equal(hidden.map { it.id }, listOf("buttonTest", "drivingRecorderSetting.privacyMode"), "测试入口和记录仪仅退出展示布局")
    for (entry in hidden) equal(entry.setting, row(entry.id), "隐藏定义仍可通过设置API取得 " + entry.id)
    expect(pageModel.groups.values.flatten().none { it.definition.id in hidden.map { it.id } }, "演示页面不渲染测试入口或记录仪")
    for (group in groupOrder) {
        val original = catalog.visibleEntries.filter { it.group?.name == group }
        val ordered = policy.vehicleRows(group, original, VehicleEntryDefinition::id)
        equal(ordered.map { it.id }.toSet(), original.map { it.id }.toSet(), "$group 不丢功能")
        equal(ordered.size, original.size, "$group 不合并同字段的不同功能")
        equal(policy.vehicleRows(group, ordered, VehicleEntryDefinition::id), ordered, "$group 重排幂等")
        for (seed in 0..15) {
            equal(policy.vehicleRows(group, original.shuffled(kotlin.random.Random(seed)), VehicleEntryDefinition::id), ordered,
                "$group 不因能力返回或注册顺序而跳动，seed=$seed")
        }
    }
    equal(ids("Key"), listOf("inductive-unlock", "inductiveDistance", "passwordUnlocking", "originNfc", "vehicleShare", "easyReadyGo", "easyReadyGoV2", "cushionSensor", "edgeSupportSensing", "local-seat-visibility"), "钥匙展示组包含原便捷骑行和本机座椅入口")
    equal(ids("Sensor"), emptyList(), "原便捷骑行业务组不再单独显示")
    for (id in listOf("easyReadyGo", "easyReadyGoV2", "cushionSensor", "edgeSupportSensing")) equal(row(id).group, VehicleGroup.Sensor, "便捷骑行保留原业务组 " + id)
    for (id in listOf("cruiseControlHold", "steepSlopeDescent", "extendedRange", "precisionEndurance")) equal(row(id).group, VehicleGroup.Ride, "移动展示位置不改骑行业务组 " + id)
    equal(ids("Sound").first(), "soundEffectSetting.soundSize", "音量在只读音效前")
    equal(ids("Light").first(), "lightEffectSetting.lowBeamLight", "常用灯光开关优先")
    equal(ids("Battery"), listOf("precisionEndurance", "batteryInfo", "chargePower", "current", "lowPower", "extendedRange", "lowPowerPhoneReminder", "local-meter-battery"), "精准续航在电池与充电首项，保留两条充电功率入口")
    equal(ids("Meter"), listOf("action-cast", "action-carlife", "action-wallpaper", "mileageUnit", "temperatureUnit", "timeFormat", "action-firmware"), "仪表组先显示投屏和壁纸入口")
    equal(ids("Shortcut").first(), "ckMode", "独立/组合模式行在自定义按键组首行")
    equal(ids("Shortcut"), listOf("ckMode", "customButtonSingle", "customButtonLeft", "customButtonRight", "customButtonCombination"), "正式按键顺序不含测试入口")
    equal(ids("Ride"), listOf("etcsTractionControl", "barkePower", "kineticEnergyRecovery", "dualPower", "maximumSpeed", "ecoMaxSpeed", "streetMaxSpeed", "sportMaxSpeed", "nitro", "local-controller"), "骑行组采用用户确认的完整顺序")
    equal(ids("Assist"), listOf("radarBsd", "radarRcw", "cruiseControlHold", "automaticParking", "steepSlopeDescent", "driverAssistSetting.laneAssist", "driverAssistSetting.reverseImage"), "辅助组保留移动后的完整顺序")
    equal(row("automaticParking").group.name, "Assist", "自动驻车与辅助驾驶同组")
    adjacent("Safety", "automaticShutdown", "leaveOffTime")
    adjacent("Safety", "automaticShutdownSwitch", "automaticShutdownTimeout")
    adjacent("Light", "comeHomeWithYou", "comeHomeWithYouTime")
    adjacent("Ride", "dualPower", "maximumSpeed")
    adjacent("Ride", "maximumSpeed", "ecoMaxSpeed")
    adjacent("Ride", "ecoMaxSpeed", "streetMaxSpeed")
    adjacent("Ride", "streetMaxSpeed", "sportMaxSpeed")
    val unknown = mutableListOf("buttonTest", "futureB", "customButtonRight", "futureA", "customButtonSingle")
    val before = unknown.toList()
    equal(policy.vehicleRows("Shortcut", unknown) { it }, listOf("customButtonSingle", "customButtonRight", "buttonTest", "futureB", "futureA"), "兼容排序保留未展示及未来条目的相对顺序")
    equal(unknown, before, "不修改共享输入集合")
    equal(policy.vehicleRows("Future", listOf("B", "A", "A")) { it }, listOf("B", "A", "A"), "未知组不排序也不去重")
    equal(policy.vehicleGroups(listOf("Recorder", "FutureB", "Ride", "FutureA", "Shortcut")) { it },
        listOf("Ride", "Shortcut", "Recorder", "FutureB", "FutureA"), "未来组不丢失并保留相对顺序")
    equal(policy.featureEntries(listOf("logs", "battery_history", "charge", "battery", "cache")) { it },
        listOf("battery", "battery_history", "charge", "cache", "logs"), "功能入口与搜索统一排序")
    val renamed = if (DisplayResources.language == "values") listOf("音效设置", "快捷按钮", "固件更新", "自定义单键测试")
        else listOf("Sound settings", "Shortcut buttons", "Firmware updates", "Custom button test")
    equal(listOf(context.getString(VehicleGroup.Sound.title), context.getString(VehicleGroup.Shortcut.title),
        context.getString(catalog.entries.single { it.id == "action-firmware" }.title), context.getString(row("buttonTest").title)), renamed, "用户确认的双语展示名称")
    println("PASS 生产注册表稳定排序、父子邻接与功能完整性")
    // The review exported Chinese usage-only edits. Do not erase shared text or untouched English.
    val chinese = DisplayResources.language == "values"
    val reviewedHints = listOf(
        R.string.cvs_list_inductive_hint to R.string.cf_inductive_hint,
        R.string.cvs_list_share_hint to R.string.cv_share_hint,
        R.string.cvs_list_nfc_hint to R.string.cvp_nfc_hint,
        R.string.cvs_list_easy_hint to R.string.csd_easy_hint,
        R.string.cvs_list_easy_two_hint to R.string.csd_easy_two_hint,
        R.string.cvs_list_cast_hint to R.string.cv_tool_cast_hint,
        R.string.cvs_list_wallpaper_hint to R.string.cv_tool_wallpaper_hint,
        R.string.cvs_list_firmware_hint to R.string.cv_tool_firmware_hint,
    )
    for ((scoped, shared) in reviewedHints) {
        equal(context.getString(scoped), if (chinese) "" else context.getString(shared), "Only reviewed Chinese usage is removed: $scoped")
        expect(context.getString(shared).isNotBlank(), "Original shared resource remains available: $shared")
    }
    val navigationHints = mapOf(
        "inductive-unlock" to R.string.cvs_list_inductive_hint,
        "action-cast" to R.string.cvs_list_cast_hint,
        "action-wallpaper" to R.string.cvs_list_wallpaper_hint,
        "action-firmware" to R.string.cvs_list_firmware_hint,
        "local-external-device" to R.string.cvs_list_external_hint,
    )
    for ((id, resource) in navigationHints) equal(vehicleEntryHint(id), resource, "Reviewed navigation usage resource: $id")
    equal(context.getString(vehicleEntryHint("local-external-device")!!),
        if (chinese) "连接电池外设蓝牙，展示在首页" else context.getString(R.string.cext_entry_hint), "External device reviewed copy")
    equal(vehicleEntryHint("action-audio"), R.string.cv_tool_audio_hint, "Untouched audio hint is unchanged")
    equal(vehicleEntryHint("action-carlife"), null, "CarLife row no longer borrows the widgets hint")
    equal(vehicleEntryHint("widget_entry"), null, "Widget entry renders its own card copy, not a row summary")
    val explanationHints = mapOf(
        "originNfc" to R.string.cvp_nfc_hint,
        "vehicleShare" to R.string.cv_share_hint,
        "easyReadyGo" to R.string.csd_easy_hint,
        "easyReadyGoV2" to R.string.csd_easy_two_hint,
    )
    for ((id, original) in explanationHints) {
        val resolved = CouiVehicleSettingResolver.resolve(row(id), VehicleSettingsContext(model = "AE7", shared = true), VehicleSettingsSnapshot(), text)
        equal(resolved.explanation, if (chinese) null else context.getString(original), "Reviewed explanation locale: $id")
        val expectedIssue = if (id in listOf("originNfc", "vehicleShare")) CouiSettingDisplayPolicy.Issue.SharedVehicle else CouiSettingDisplayPolicy.Issue.NotLoaded
        equal(resolved.issue, expectedIssue, "Removing fixed explanation retains status: $id")
        val summary = settingDescriptor(resolved.spec, resolved.raw, resolved.issue, resolved.explanation, context)
        expect(!summary.isNullOrBlank(), "Unloaded or shared status is still visible: $id")
    }
    println("PASS approved Chinese usage edits, preserved English/shared references, and retained status messages")


    equal(policy.summary("开启", null, null, true), null, "开关不重复状态")
    equal(policy.summary("1200 W", null, "可选档位随车辆配置", true), "可选档位随车辆配置", "下拉不重复当前选项")
    equal(policy.summary("50%", null, null, true), null, "滑块数值不重复到摘要")
    equal(policy.summary("200 W", "只读", null, false), "200 W · 只读", "只读行保留有效读数与原因")
    equal(policy.summary("65 km/h", null, null, false), "65 km/h", "打开编辑器的导航行保留当前速度")
    val realError = "读取失败：503，稍后重试；version 字段异常"
    equal(policy.summary("开启", realError, "有用说明", true), "$realError · 有用说明", "异常全文保留，不按技术关键词过滤")
    equal(policy.summary(null, "  未开放  ", "未开放", true), "未开放", "相同提示只展示一次")
    equal(policy.distinctSummary("车辆分享", "车辆分享"), null, "标题重复摘要移除")
    equal(policy.distinctSummary("诊断日志", realError), realError, "功能入口的真实错误不被隐藏")
    equal(policy.issue(shared = true, loaded = false, supported = false), CouiSettingDisplayPolicy.Issue.SharedVehicle, "共享车原因优先")
    equal(policy.issue(loaded = false, modelAllowed = false), CouiSettingDisplayPolicy.Issue.NotLoaded, "没加载不冒充车型不支持")
    equal(policy.issue(modelAllowed = false), CouiSettingDisplayPolicy.Issue.UnsupportedModel, "车型限制保留")
    equal(policy.issue(supported = false, missingValue = true), CouiSettingDisplayPolicy.Issue.Unsupported, "明确不支持不因空值被掩盖")
    equal(policy.issue(missingValue = true, readOnly = true), CouiSettingDisplayPolicy.Issue.MissingValue, "缺值原因优先于普通只读")
    equal(policy.issue(invalidValue = true), CouiSettingDisplayPolicy.Issue.InvalidValue, "异常状态必须有原因")
    equal(policy.issue(unknownOption = true), CouiSettingDisplayPolicy.Issue.UnknownOption, "未知选项有提示")
    equal(policy.issue(readOnly = true), CouiSettingDisplayPolicy.Issue.ReadOnly, "只读原因保留")
    equal(policy.issue(), null, "正常状态不加冗余提示")
    println("PASS 不重复控件状态、保留有效信息与异常原因")

    val switch = row("cruiseControlHold")
    equal(settingDescriptor(switch, "1", null, null, context), null, "生产开关摘要无状态/指令")
    equal(settingValueLabel(switch, "7", context), context.getString(R.string.csd_unknown_value), "未知开关不能伪装关闭或泄露裸值")
    val choice = row("kineticEnergyRecovery")
    equal(settingDescriptor(choice, "2", null, null, context), null, "生产下拉摘要无选项/指令")
    equal(settingValueLabel(choice, "777", context), context.getString(R.string.csd_unknown_value), "未登记选项不暴露内部值")
    equal(settingValueLabel(choice, "1", context), context.getString(R.string.cv_standard), "已知选项仍按功能名称显示")
    val readOnly = row("batteryInfo")
    equal(settingValueLabel(readOnly, "200", context), "200 W", "真实功率保留单位")
    equal(settingValueLabel(readOnly, "NaN", context), context.getString(R.string.csd_unknown_value), "非法读数不用裸字段兜底")
    expect(settingDescriptor(readOnly, "200", CouiSettingDisplayPolicy.Issue.ReadOnly, null, context)!!.startsWith("200 W"), "只读读数仍可见")
    val speed = row("ecoMaxSpeed").copy(options = listOf("35" to 0, "49" to 0))
    equal(settingValueLabel(speed, "54", context), "54 km/h", "真实自定义车速不因超出预设丢失")
    equal(settingValueLabel(speed, "999", context), context.getString(R.string.cv_unlimited), "无限制仍有用户文案")
    val color = row("lightEffectSetting.ecoColor").copy(options = listOf("7" to 0, "24" to 0))
    // 2026-11-27 灯色改为官方 6×4 色板后按格子色号展示（官方 App 无色名，页面注释明示不编造颜色名）。
    equal(optionLabel(color, "24", context), context.getString(R.string.cv_color_id, 24), "颜色按官方色板色号展示，不编造颜色名")
    equal(settingValueLabel(row("buttonTest"), "777", context), "777", "主动按键测试确认必须保留用户输入")
    equal(settingValueLabel(row("lowPowerPhoneReminder"), "1", context), context.getString(R.string.cv_switch_on), "无状态电话提醒的目标值仍明确")
    equal(settingValueLabel(row("soundEffectSetting.soundSize"), "50", context), "50%", "音量用用户单位")
    equal(context.getString(settingFieldTitle("passwordUnlockSwitch")), context.getString(R.string.csd_password_switch), "联动字段译成功能名")
    equal(context.getString(settingFieldTitle("lightEffectSetting.pixelLight")), context.getString(R.string.csd_pixel_light), "像素灯语联动保留")
    val easyFields = CouiVehicleSettingActions.observedFields(row("easyReadyGo"))
    equal(easyFields, listOf("kineticEnergyRecovery", "barkePower", "cruiseControlHold", "steepSlopeDescent"), "简易骑行副作用字段由生产动作提供")
    equal(easyFields.map(::settingFieldTitle), listOf(R.string.cv_kinetic, R.string.cv_brake, R.string.cv_cruise, R.string.cv_steep_descent), "全部简易骑行副作用显示为人文功能名")
    equal(CouiVehicleSettingActions.confirmationFields(row("easyReadyGo")), easyFields.map(::settingFieldTitle), "确认框与回读副作用共用相同功能名")
    val combination = vehicleSettings.single { it.command == "149" }
    val combinationFields = CouiVehicleSettingActions.observedFields(combination)
    equal(combinationFields, listOf("passwordUnlockSwitch", "lightEffectSetting.pixelLight"), "组合键副作用字段保留")
    equal(CouiVehicleSettingActions.confirmationFields(combination), combinationFields.map(::settingFieldTitle), "组合键确认与副作用名称一致")
    equal(settingFieldTitle("future.synthetic.field"), R.string.csd_related_setting, "未知联动字段使用人文兜底，不暴露原字段")

    val charge = CouiVehicleSettingResolver.options(row("chargePower"), VehicleSettingsSnapshot(), text)
    expect(charge.options.isNotEmpty(), "生产充电选项不得退回空表")
    for ((value, _) in charge.options) {
        val label = context.getString(R.string.cvp_watts, value.toInt())
        equal(optionLabel(charge, value, context), label, "解析器充电选项仅显示真实功率")
        equal(settingValueLabel(charge, value, context), label, "充电行值与选项共用生产格式化结果")
    }
    val customButton = CouiVehicleSettingResolver.options(row("customButtonSingle"), VehicleSettingsSnapshot(), text)
    expect(customButton.options.isNotEmpty(), "生产自定义按键保留命名选项")
    for ((value, _) in customButton.options) {
        val label = customButton.optionLabels.getValue(value)
        expect(label.isNotBlank() && label != value, "自定义按键选项使用动作名称，不展示裸协议值")
        equal(optionLabel(customButton, value, context), label, "生产解析器动作名保留到选项格式化")
        equal(settingValueLabel(customButton, value, context), label, "按键行值与选项共用人文动作名")
    }
    val timeout = row("automaticShutdownTimeout").copy(options = listOf("2" to 0))
    equal(optionLabel(timeout, "2", context), context.getString(R.string.cv_minutes, 2), "自动关机Timeout必须按分钟，不误标为秒")
    equal(optionLabel(row("leaveOffTime").copy(options = listOf("2" to 0)), "2", context), context.getString(R.string.cv_seconds, 2), "其他时长仍按秒")
    val explicitlyNamed = speed.copy(optionLabels = mapOf("35" to "Synthetic readable label"))
    equal(optionLabel(explicitlyNamed, "35", context), "Synthetic readable label", "生产解析器生成的选项名优先于数值兜底")
    equal(optionLabel(speed.copy(options = listOf("35" to R.string.cv_standard)), "35", context), context.getString(R.string.cv_standard), "声明资源优先于数值语义")
    println("PASS 生产格式化函数不泄露内部值，保留读数、自定义与联动含义")
    println("PASS $assertions setting display assertions")
}
