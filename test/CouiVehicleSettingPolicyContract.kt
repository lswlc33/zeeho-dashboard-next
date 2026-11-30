package io.github.lswlc33.zeehowebnext

/** 固定证据向量测试实际页面策略；不复制云端合并或请求拼装的实现。 */
fun main() {
    val policy = CouiVehicleSettingPolicy
    var assertions = 0
    fun expect(condition: Boolean, label: String) { assertions++; check(condition) { label } }
    fun <T> equal(actual: T, expected: T, label: String) = expect(actual == expected, "$label: $actual != $expected")

    val seatModes = CouiVehicleSettingPolicy.SeatVisibility.entries
    equal(seatModes.map { it.key }, listOf("off", "status", "cushion", "all"), "存储码与旧版坐垫档位一致")
    equal(seatModes.map { it.hidesStatus to it.hidesOpenAction },
        listOf(false to false, true to false, false to true, true to true), "坐垫状态与入口独立隐藏")
    for (mode in seatModes) equal(CouiVehicleSettingPolicy.SeatVisibility.fromKey(mode.key), mode, "坐垫档位回读")
    equal(CouiVehicleSettingPolicy.SeatVisibility.fromKey("unknown"), seatModes.first(), "未知值不隐藏")

    expect(policy.modeTopSpeedSupported(" AE7 pro ", true, "49"), "AE7 有能力和当前值时允许")
    for (model in listOf("AE4 SE+", "AE4 MY25", "AE5", "AE6 昔涟", " ae7 PRO ")) {
        expect(policy.modeTopSpeedSupported(model, true, "49"), "不含 i 的车型有能力和本档读数时允许：$model")
        expect(policy.modeTopSpeedSupported(model, true, "999"), "非 i 车型保留无限制档：$model")
    }
    for (model in listOf("AE5i Pro", "AE5I Pro", "ae5i pro", "AE7i", "i-AE4", " ", "\t\n")) {
        expect(!policy.modeTopSpeedSupported(model, true, "49"), "含 i 或空白车型不能放行：$model")
    }
    expect(!policy.modeTopSpeedSupported("", true, "49"), "缺车型证据时禁用")
    expect(!policy.modeTopSpeedSupported("AE7 Pro", false, "49"), "缺能力或明确不支持时禁用")
    for (value in listOf("", "NaN", "12.5", "1000")) {
        expect(!policy.modeTopSpeedSupported("AE7 Pro", true, value), "当前档读数无效则禁用：$value")
    }

    for (model in listOf(" ae4 Max2+ ", "AE4 SE +")) expect(policy.ae4ControllerSupported(model), "旧版精确型号：$model")
    for (model in listOf("", "AE4", "AE4MAX2", "AE4MAX2+ Pro", "AE4SE", "AE4PRO2+", "AE7")) {
        expect(!policy.ae4ControllerSupported(model), "不按 AE4 家族或近似型号放行：$model")
    }
    for (model in listOf("AE4 MAX2+", "AE4 SE+", "ae6", "AE6 2026", "AE6 昔涟", "昔涟")) {
        expect(policy.controllerSupported(model), "用户开放车型入口高亮：$model")
    }
    for (model in listOf("", "AE4", "AE7", "AE4MAX2", "AE4SE")) {
        expect(!policy.controllerSupported(model), "其他车型保持灰显调试入口：$model")
    }
    equal(policy.ae4VoltageOptions, listOf(48, 60, 72), "旧版电压平台")
    equal(policy.ae4CurrentOptions, listOf(50, 60, 70, 80, 90, 100, 110, 120, null), "旧版电流档位和单独的原厂档")
    println("PASS 四种坐垫显示档位、非 i 车型三档极速门禁及 AE4/AE6 控制器目标选项")

    // 2026-11-25 本车 7=TCS、13=动能回收，与本地 7=信息组、13=FCW 不同。
    val actions = policy.buttonActions(listOf(
        CouiVehicleSettingPolicy.ButtonAction(7, "TCS 设置"),
        CouiVehicleSettingPolicy.ButtonAction(13, "动能回收设置"),
        CouiVehicleSettingPolicy.ButtonAction(33, "解锁 座垫"),
        CouiVehicleSettingPolicy.ButtonAction(7, "长按重复项"),
    ), inductiveGeneration = 2)
    equal(actions.take(3).map { it.value to it.label }, listOf(7 to "TCS 设置", 13 to "动能回收设置", 33 to "解锁 座垫"), "云端顺序/标签/码值不可被本地覆盖")
    expect(actions.none { it.value in listOf(5, 11, 3) }, "同名异码与坐/座垫别名不得保留错误本地动作")
    equal(actions.count { it.value == 7 }, 1, "single/longPress 按码去重")
    expect(actions.filter { it.fromCloud }.size == 3 && actions.any { !it.fromCloud && it.value == 31 }, "云端之外仍补未覆盖本地候选")
    equal(policy.buttonActions(emptyList(), inductiveGeneration = 2).size, 23, "云端空表使用 2026-11-28 的 23 项功能码表")
    expect(policy.buttonActions(listOf(CouiVehicleSettingPolicy.ButtonAction(99, "解锁\u3000座垫")), inductiveGeneration = 1).none { it.value == 3 }, "中文全角空格也按旧版归一去重")
    // 2026-11-28 车主给定的 23 项功能码表：顺序与码值照单全收，3/8 两码同为「解锁坐垫」；单键与组合键共用。
    val local23 = policy.buttonActions(emptyList(), inductiveGeneration = 2)
    equal(local23.map { it.value },
        listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 28, 31), "本地码表顺序与车主列表一致")
    equal(local23.filter { it.value == 3 || it.value == 8 }.map { it.label }, listOf("解锁坐垫", "解锁坐垫"), "3 与 8 官方同为解锁坐垫")
    for (code in listOf(2, 4, 6, 8, 15, 16, 17, 18, 21)) expect(local23.any { it.value == code }, "新增功能码 $code 在表")
    for (generation in listOf(-1, 0, 1)) {
        equal(policy.buttonActions(emptyList(), generation), local23, "代际 $generation 保留 23 项旧表")
    }
    val local3 = policy.buttonActions(emptyList(), inductiveGeneration = 3)
    equal(local3.map { it.value to it.functionCode }, listOf(
        0 to "NO_OPERATION", 1 to "SAY_HELLO", 7 to "TCS_SWITCH", 11 to "MEDIA_MUTE",
        12 to "VEHICLE_SOUND_EFFECT_MUTE", 13 to "ENERGY_RECOVERY_ADJUST", 18 to "CUSHION_UNLOCK", 19 to "STEEP_SLOPE_DESCENT",
    ), "3.0 只使用新的 8 项本地码表，按数值升序")
    equal(local3.map { it.label }, listOf("无操作", "Hello 音效", "TCS 设置", "媒体音量静音",
        "车辆音效静音", "动能回收设置", "解锁座垫", "陡坡缓降设置"), "3.0 同码不沿用旧表含义")
    val cloud3 = listOf(
        CouiVehicleSettingPolicy.ButtonAction(42, "Mute media", functionCode = "MEDIA_MUTE"),
        CouiVehicleSettingPolicy.ButtonAction(7, "云端名称"),
        CouiVehicleSettingPolicy.ButtonAction(43, "解锁\u3000坐垫"),
        CouiVehicleSettingPolicy.ButtonAction(7, "重复码不覆盖首项"),
    )
    val merged3 = policy.buttonActions(cloud3, inductiveGeneration = 3)
    equal(merged3.take(3), cloud3.take(3).map { it.copy(fromCloud = true) }, "3.0 同样保留云端名称、码值和顺序")
    equal(merged3.drop(3).map { it.value }, listOf(0, 1, 12, 13, 19), "3.0 按数字码、功能码、归一名称去重，仅补未覆盖项")
    println("PASS 云端优先、感应解锁 3.0 码表及旧表兼容")

    // Joystick 车型（AE7 / AE4 MY25）判定与独立/组合显隐（原版 local_ck_mode 口径 + 2026-11-28 车主验收）。
    for (model in listOf("AE7 Pro", " ae7pro ", "AE7", "AE4MY25", "AE4 My25")) {
        expect(policy.isJoystick(model), "Joystick 车型：$model")
    }
    for (model in listOf("", "AE5i Pro", "AE4", "AE4MAX2+", "AE4SE+", "AE6", "AE4MY2")) {
        expect(!policy.isJoystick(model), "非 Joystick 车型：$model")
    }
    equal(CouiVehicleSettingPolicy.CkMode.fromKey("combo"), CouiVehicleSettingPolicy.CkMode.Combo, "组合存储码回读")
    equal(CouiVehicleSettingPolicy.CkMode.fromKey("independent"), CouiVehicleSettingPolicy.CkMode.Independent, "独立存储码回读")
    equal(CouiVehicleSettingPolicy.CkMode.fromKey(null), CouiVehicleSettingPolicy.CkMode.Independent, "缺省独立")
    equal(CouiVehicleSettingPolicy.CkMode.fromKey("junk"), CouiVehicleSettingPolicy.CkMode.Independent, "未知值不切组合")
    // AE7 独立：模式行 + 左/右 + 测试；组合：模式行 + 组合键 + 测试；单键行只属于非 Joystick；
    // 非 Joystick 直接隐藏左/右/组合键与模式行入口（车主 2026-11-28 令），演示模式保留全部行。
    equal(listOf("ckMode", "customButtonSingle", "customButtonLeft", "customButtonRight", "customButtonCombination", "buttonTest")
        .filter { policy.customKeyRowVisible(it, joystick = true, combo = false, demo = false) },
        listOf("ckMode", "customButtonLeft", "customButtonRight", "buttonTest"), "Joystick 独立模式显隐")
    equal(listOf("ckMode", "customButtonSingle", "customButtonLeft", "customButtonRight", "customButtonCombination", "buttonTest")
        .filter { policy.customKeyRowVisible(it, joystick = true, combo = true, demo = false) },
        listOf("ckMode", "customButtonCombination", "buttonTest"), "Joystick 组合模式显隐")
    equal(listOf("ckMode", "customButtonSingle", "customButtonLeft", "customButtonRight", "customButtonCombination", "buttonTest")
        .filter { policy.customKeyRowVisible(it, joystick = false, combo = false, demo = false) },
        listOf("customButtonSingle", "buttonTest"), "非 Joystick 隐藏左/右/组合键与模式行，只留单键与测试入口")
    expect(listOf("ckMode", "customButtonSingle", "customButtonLeft", "customButtonCombination")
        .all { policy.customKeyRowVisible(it, joystick = false, combo = true, demo = true) }, "演示模式保留全部行")
    println("PASS Joystick 车型判定与独立/组合显隐")

    val watts = policy.chargePowerOptions((200..1200 step 100).map { it.toString() to if (it == 1200) "0" else ((it-100)/100).toString() })
    equal(watts.map { it.watts }, (200..1200 step 100).toList(), "本车11档不能被AE7六档覆盖")
    equal(watts.last().gear, "0", "末档非连续编号保持原样")
    val charge = policy.propertyWrites("45", "1200", "chargePower").single().body("TEST-VIN")
    equal(charge, linkedMapOf<String, Any?>("commond" to "45", "commondParam" to "1200", "relatedFunctions" to null, "vcu" to "TEST-VIN", "version" to ""), "45只发瓦数字符串及空version")
    expect(charge["commondParam"] is String && "value" !in charge && "power" !in charge, "禁止把options形状或档位对象发给propertyOne")
    equal(policy.chargePowerOptions(listOf("NaN" to "1", "-200" to "2", "0" to "3")).map { it.watts },
        (350..1750 step 100).toList() + 1900, "仅无有效本车档位时回退车主指定滑块档位")
    equal(policy.chargePowerSlideWatts, (350..1750 step 100).toList() + 1900, "固定滑块档位：350 起每 100 W，末档 1900 W")
    equal(policy.chargePowerStepText(1900), "无限制", "1900 W 显示为无限制")
    equal(policy.chargePowerStepText(350), "350 W", "普通档位显示瓦数")
    equal(policy.chargePowerWriteValue(2, policy.chargePowerSlideWatts), "550", "滑块下标只换算一次，写入的是瓦数")
    equal(policy.chargePowerWriteValue(policy.chargePowerSlideWatts.lastIndex, policy.chargePowerSlideWatts), "1900", "末档写入 1900 W")
    expect(policy.chargePowerWriteValue(999, policy.chargePowerSlideWatts) == null, "越界下标不写入")
    expect(policy.isLithiumBattery(28.0, null), "原生电池温度证明锂电")
    expect(policy.isLithiumBattery(null, 92.0), "原生健康状态证明锂电")
    expect(!policy.isLithiumBattery(0.0, 0.0), "0 温度/健康不是有效报文")
    expect(!policy.isLithiumBattery(null, null), "没有原生读数不判锂电")
    val batteryPayload = mapOf<String, Any>("batteryInfoList" to listOf(
        mapOf<String, Any>("batteryTemp" to 31, "soh" to "88")))
    equal(policy.batteryInfoNumber(batteryPayload, "batteryTemp"), 31.0, "嵌套首项电池温度")
    equal(policy.batteryInfoNumber(batteryPayload, "soh"), 88.0, "嵌套首项健康状态")
    expect(policy.isLithiumBattery(policy.batteryInfoNumber(batteryPayload, "batteryTemp"),
        policy.batteryInfoNumber(batteryPayload, "soh")), "嵌套报文同样可判定锂电")
    equal(policy.chargePowerOptions(listOf("900" to "8", "900" to "9")).single().gear, "8", "重复档位保留首项")
    expect(policy.propertyWrites("45", "200.5", "chargePower").isEmpty(), "功率不接受小数或档位对象")
    equal(policy.chargePowerOptions(listOf("1200" to "0", "200" to "1")).map { it.watts to it.gear }, listOf(200 to "1", 1200 to "0"), "功率排序不改原始档位码")
    println("PASS 本车充电档位和45请求契约")

    equal(policy.speedPresets("eco", "15", "54"), (15..54).toList(), "另一车型ECO范围")
    equal(policy.speedPresets("street", "15", "79").last(), 79, "另一车型Street上限")
    equal(policy.speedPresets("sport", "15", "88").takeLast(2), listOf(88,999), "Sport最后追加官方无限制档")
    equal(policy.speedPresets("eco", null, null), (35..49).toList(), "冷启动能力缺失仍可见预设")
    equal(policy.speedPresets("street", "79", "15"), (50..65).toList(), "坏范围不能倒置或分配巨型列表")
    equal(policy.speedPresets("eco", "0", "999999999999"), (35..49).toList(), "异常巨大范围安全回退")
    equal(policy.propertyWrites("63", "54", "speed:eco").single().parameter, "{\"rideModel\":\"eco\",\"speed\":54}", "极速必须是JSON整数speed和对应模式")
    expect(policy.propertyWrites("63", "1000", "speed:eco").isEmpty(), "自定义极速上限999")
    expect(policy.propertyWrites("63", "20", "speed:unknown").isEmpty(), "未知模式拒绝拼装")
    equal(policy.speedPresets("eco", "15.0", "54.0"), (15..54).toList(), "JSON数值整型浮点写法仍识别本车范围")
    println("PASS 按车极速范围和预设/自定义值域")

    for (bad in listOf("", "-1", "+1", "1.5", "1e2", "0x10", "１２", "10000")) expect(policy.customValue(bad, false) == null, "测试值拒绝: $bad")
    equal(policy.customValue(" 0007 ", false), "7", "手填规范为十进制整数")
    equal(policy.customValue("9999", false), "9999", "按键测试最大值")
    equal(policy.customValue("999", true), "999", "极速允许官方无限制值")
    equal(policy.customValue("1000", true), null, "极速拒绝四位数")
    println("PASS 手填入口输入约束")

    equal(policy.propertyWrites("63", "1", "easy").map { it.command to it.parameter }, listOf("63" to "1"), "原简易骑行开")
    equal(policy.propertyWrites("63", "0", "easy").map { it.command to it.parameter }, listOf("62" to "1"), "原简易骑行关")
    equal(policy.propertyWrites("38", "0", "property").single().parameter, "0", "第二简易骑行独立0/1")
    equal(policy.propertyWrites("71", "20", "maxspeed").map { it.command to it.parameter }, listOf("71" to "1", "69" to "20"), "限速先打开再设值")
    equal(policy.propertyWrites("71", "0", "maxspeed").map { it.command to it.parameter }, listOf("71" to "0"), "限速关闭没有第二步")
    expect(policy.propertyWrites("71", "30", "maxspeed").isEmpty(), "限速不接受猜测档位")
    println("PASS 两简易骑行与多步限速计划")

    equal(policy.phoneReminderBody(true, "TEST-VIN", "08:30:00", "20:45:00"), linkedMapOf<String,Any?>(
        "lowPowerPhoneReminder" to 1, "lowPowerPhoneReminderEndTime" to "20:45:00", "lowPowerPhoneReminderStartTime" to "08:30:00", "vinNo" to "TEST-VIN"), "电话提醒整份发送并保留现有时间")
    val off = policy.phoneReminderBody(false, "TEST-VIN", "", "invalid")
    equal(off["lowPowerPhoneReminder"], 0, "电话提醒关闭值")
    equal(off["lowPowerPhoneReminderStartTime"], "07:00:00", "缺时间使用官方默认开始")
    equal(off["lowPowerPhoneReminderEndTime"], "21:00:00", "缺时间使用官方默认结束")
    expect("ultraLowBatteryReminder" !in off, "没有证据的字段不得作为电话开关")
    equal(policy.phoneReminderBody(true, "TEST-VIN", "25:00", "20:99")["lowPowerPhoneReminderStartTime"], "07:00:00", "坏时钟值安全回退，不能提交不合法时段")
    equal(policy.phoneReminderBody(true, "TEST-VIN", "08:30", "20:45")["lowPowerPhoneReminderStartTime"], "08:30", "原时段HH:mm保留不改")
    println("PASS 电话提醒真实请求体与默认时段")
    // 成功码与受理布尔值独立：必须让明确拒绝中断后续步骤，也不能报最终成功。
    expect(!policy.writeAccepted(true, false), "成功码携带data=false仍拒绝")
    expect(!policy.writeAccepted(false, true), "失败码不能因data=true变成受理")
    expect(!policy.writeAccepted(false, null), "失败码缺data仍拒绝")
    for (data in listOf<Any?>(null, true, 0, "false", emptyMap<String, Any>())) {
        expect(policy.writeAccepted(true, data), "保留旧版仅拒绝布尔false的口径: $data")
    }
    println("PASS 多步与最终写入共用明确拒绝判定")

    expect(policy.managementPanelSupported(false, emptyList()), "能力表缺项仍可进入管理页")
    expect(policy.managementPanelSupported(false, listOf(null)), "能力项缺支持标志不冒充明确拒绝")
    expect(policy.managementPanelSupported(false, listOf(true)), "明确支持可进入管理页")
    expect(!policy.managementPanelSupported(false, listOf(false)), "明确不支持仍禁用入口")
    expect(!policy.managementPanelSupported(false, listOf(false, false)), "全部别名明确拒绝不放行")
    expect(policy.managementPanelSupported(false, listOf(false, true)), "同功能别名有支持项即允许")
    for (support in listOf(emptyList(), listOf(null), listOf(true), listOf(false, true))) {
        expect(!policy.managementPanelSupported(true, support), "共享车不能因能力缺失或支持而获得管理写权限")
    }
    println("PASS 分享NFC缺项入口及共享只读")

    expect(policy.canEditValue("", "chargePower"), "功率当前值缺失仍可按能力和档位选择")
    expect(policy.canEditValue("  ", "chargePower"), "空白功率值不能阻断首个选项")
    expect(!policy.canEditValue("", "property"), "普通有状态属性不借功率例外放行")
    expect(policy.canEditValue("0", "property"), "普通属性零值是有效当前值")
    expect(policy.canEditValue("", "phoneReminder", noState = true), "电话提醒仍保持无状态入口")
    expect(policy.canEditValue("", "button_test"), "按键测试不被新判定阻断")
    expect(!policy.canEditValue("", "speed:eco"), "极速缺当前值必须禁用")
    expect(policy.canEditValue("49", "speed:eco"), "极速有真实有效当前值仍可编辑")
    equal(policy.propertyWrites("45", "1200", "chargePower").single().parameter, "1200", "首个功率选择仍直接发瓦数")
    println("PASS 支持功率但缺当前值时允许选择")

    for (command in listOf("136", "137", "149")) {
        expect(policy.validButtonCode(command, 999), "按键已确认上限可选：$command")
        expect(!policy.validButtonCode(command, 1000), "按键超界云端动作不显示也不发送：$command")
    }
    expect(policy.validButtonCode("142", 9999), "手填按键测试上限保留")
    expect(!policy.validButtonCode("142", 10000), "单键云端超界拒绝")
    println("PASS 云端按键候选与仓库值域共用生产策略")

    equal(policy.telemetryVoltage(52.4), 52.4, "本地电压历史接受真实电压")
    expect(policy.telemetryVoltage(0.0) == null, "零电压不是有效采样")
    expect(policy.telemetryVoltage(200.0) == null, "越界电压不是有效采样")
    equal(policy.telemetryTemperature(31.5), 31.5, "本地温度历史接受真实温度")
    expect(policy.telemetryTemperature(0.0) == null, "0 ℃ 是未上报，不进历史")
    expect(policy.telemetryTemperature(-60.0) == null, "越界温度不进历史")
    expect(policy.telemetrySame(52.40, 52.43, 0.05), "同一轮重组不重复落点")
    expect(!policy.telemetrySame(52.4, 53.2, 0.05), "读数真变化要更新采样")
    expect(policy.telemetrySame(null, null, 0.05), "双缺测也算无变化")
    println("PASS 本地电压/温度采样门禁")

    println("$assertions assertions passed; production Kotlin policy executed without Gradle/Android/network")
}
