package io.github.lswlc33.zeehowebnext

/** 使用生产页注册表及原函数编译出的离线夹具；不复刻排序或文案逻辑。 */
fun main() {
    val policy = CouiSettingDisplayPolicy
    val context = android.content.Context()
    var assertions = 0
    fun expect(value: Boolean, message: String) { assertions++; check(value) { message } }
    fun <T> equal(actual: T, expected: T, message: String) = expect(actual == expected, "$message: $actual != $expected")
    fun row(id: String) = vehicleSettings.single { it.rowKey == id }
    fun ids(group: String, input: List<VehicleSetting> = vehicleSettings) =
        policy.vehicleRows(group, input.filter { it.group.name == group }, VehicleSetting::rowKey).map { it.rowKey }
    fun adjacent(group: String, parent: String, child: String) {
        val ordered = ids(group, vehicleSettings.reversed())
        equal(ordered.indexOf(child), ordered.indexOf(parent) + 1, "$group 子项跟随父功能")
    }

    val groupOrder = listOf("Key", "Ride", "Assist", "Safety", "Sensor", "Meter", "Sound", "Light", "Battery", "Smart", "Shortcut", "Recorder")
    equal(policy.vehicleGroups(VehicleGroup.entries.reversed(), VehicleGroup::name).map { it.name }, groupOrder, "固定分组顺序不依赖枚举声明")
    for (group in groupOrder) {
        val original = vehicleSettings.filter { it.group.name == group }
        val ordered = policy.vehicleRows(group, original, VehicleSetting::rowKey)
        equal(ordered.map { it.rowKey }.toSet(), original.map { it.rowKey }.toSet(), "$group 不丢功能")
        equal(ordered.size, original.size, "$group 不合并同字段的不同功能")
        equal(policy.vehicleRows(group, ordered, VehicleSetting::rowKey), ordered, "$group 重排幂等")
        for (seed in 0..15) {
            equal(policy.vehicleRows(group, original.shuffled(kotlin.random.Random(seed)), VehicleSetting::rowKey), ordered,
                "$group 不因能力返回或注册顺序而跳动，seed=$seed")
        }
    }
    equal(ids("Sensor").take(2), listOf("easyReadyGo", "easyReadyGoV2"), "两条简易骑行均保留并固定在前")
    equal(ids("Sound").first(), "soundEffectSetting.soundSize", "音量在只读音效前")
    equal(ids("Light").first(), "lightEffectSetting.lowBeamLight", "常用灯光开关优先")
    equal(ids("Battery").take(2), listOf("chargePower", "batteryInfo"), "调节充电功率在只读信息前，保留同字段两行")
    equal(ids("Shortcut").first(), "ckMode", "独立/组合模式行在自定义按键组首行")
    equal(ids("Shortcut").last(), "buttonTest", "试验入口在正式按键之后")
    equal(ids("Ride").takeLast(2), listOf("maximumSpeed", "nitro"), "性能相关项目后置")
    equal(row("automaticParking").group.name, "Assist", "自动驻车与辅助驾驶同组")
    adjacent("Safety", "automaticShutdown", "leaveOffTime")
    adjacent("Safety", "automaticShutdownSwitch", "automaticShutdownTimeout")
    adjacent("Light", "comeHomeWithYou", "comeHomeWithYouTime")
    adjacent("Ride", "dualPower", "ecoMaxSpeed")
    adjacent("Ride", "ecoMaxSpeed", "streetMaxSpeed")
    adjacent("Ride", "streetMaxSpeed", "sportMaxSpeed")
    val unknown = mutableListOf("buttonTest", "futureB", "customButtonRight", "futureA", "customButtonSingle")
    val before = unknown.toList()
    equal(policy.vehicleRows("Shortcut", unknown) { it }, listOf("customButtonSingle", "customButtonRight", "futureB", "futureA", "buttonTest"), "未来功能稳定保留在试验前")
    equal(unknown, before, "不修改共享输入集合")
    equal(policy.vehicleRows("Future", listOf("B", "A", "A")) { it }, listOf("B", "A", "A"), "未知组不排序也不去重")
    equal(policy.vehicleGroups(listOf("Recorder", "FutureB", "Ride", "FutureA", "Shortcut")) { it },
        listOf("Ride", "FutureB", "FutureA", "Shortcut", "Recorder"), "未来组不丢失")
    equal(policy.featureEntries(listOf("logs", "battery_history", "charge", "battery", "cache")) { it },
        listOf("battery", "battery_history", "charge", "cache", "logs"), "功能入口与搜索统一排序")
    println("PASS 生产注册表稳定排序、父子邻接与功能完整性")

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
    println("PASS 生产格式化函数不泄露内部值，保留读数、自定义与联动含义")
    println("PASS $assertions setting display assertions")
}
