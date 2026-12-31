package io.github.lswlc33.zeehocoui.vehicle.settings


/** 车辆设置的离线策略；不依赖 Android、账号存储或网络，页面直接使用这些决策。 */
object CouiVehicleSettingPolicy {
    enum class SeatVisibility(val key: String, val hidesStatus: Boolean, val hidesOpenAction: Boolean) {
        ShowAll("off", false, false), HideStatus("status", true, false),
        HideOpenAction("cushion", false, true), HideAll("all", true, true);

        companion object {
            fun fromKey(key: String): SeatVisibility = entries.firstOrNull { it.key == key } ?: ShowAll
        }
    }

    private fun normalizedModel(model: String): String = model.filterNot(Char::isWhitespace).uppercase()

    fun isAe5(model: String): Boolean = normalizedModel(model) == "AE5"

    /** Custom mode is exposed only for known non-i vehicle models. */
    fun customDriveModeSupported(model: String): Boolean {
        val normalized = model.filter(Char::isLetterOrDigit).uppercase().removePrefix("ZEEHO")
        if (normalized.isBlank() || normalized.contains("I")) return false
        return (normalized.startsWith("AE") && normalized.getOrNull(2)?.isDigit() == true) || normalized.startsWith("SEPLUS")
    }

    fun isAe5Family(model: String): Boolean = normalizedModel(model).startsWith("AE5")

    fun isAe7(model: String): Boolean = normalizedModel(model).startsWith("AE7")

    /** Joystick 车型（AE7 / AE4 MY25）：自定义按键走「独立/组合」模式行，不是 AE5i 的单键入口。 */
    fun isJoystick(model: String): Boolean {
        val normalized = normalizedModel(model)
        return normalized.startsWith("AE7") || normalized.startsWith("AE4MY25")
    }

    /** 独立/组合只是本页显示口径（车机没有模式字段，原版 local_ck_mode 同口径），按 VIN 存本机、不下发。 */
    enum class CkMode(val key: String) {
        Independent("independent"), Combo("combo");

        companion object {
            fun fromKey(key: String?): CkMode = if (key == Combo.key) Combo else Independent
        }
    }

    /**
     * Joystick 自定义按键的显示口径（复刻原版 ckVisible + 2026-11-28 车主验收）：
     * 模式行只属于 Joystick 车型；组合模式只显示组合键，独立模式只显示左/右；
     * 单键行只属于非 Joystick 车型——AE7 实测 136 一次写 left/single/longPress，同一颗键不再单列；
     * 非 Joystick 车型直接隐藏左/右/组合键入口（2026-11-28 车主令，不再置灰展示）。
     * 演示模式保留全部行供查看。
     */
    fun customKeyRowVisible(rowKey: String, joystick: Boolean, combo: Boolean, demo: Boolean): Boolean {
        if (demo) return true
        return when (rowKey) {
            "ckMode" -> joystick
            "customButtonSingle" -> !joystick
            "customButtonLeft", "customButtonRight" -> joystick && !combo
            "customButtonCombination" -> joystick && combo
            else -> true
        }
    }

    /** 三档仅允许非空且不含 i（忽略大小写）的车型；仍要求明确支持及本档成功回读，不能借用其它档。 */
    fun modeTopSpeedSupported(model: String, capabilitySupported: Boolean, current: String): Boolean =
        model.isNotBlank() && !model.contains('i', ignoreCase = true) &&
            capabilitySupported && canEditValue(current, "speed:")

    fun ae4ControllerSupported(model: String): Boolean = when (normalizedModel(model)) {
        "AE4MAX2+", "AE4SE+" -> true
        else -> false
    }

    /** 用户指定开放 AE6 昔涟系列；这只控制入口样式，不代表实车兼容性已验证。 */
    fun controllerSupported(model: String): Boolean {
        val normalized = normalizedModel(model)
        return ae4ControllerSupported(model) || normalized.startsWith("AE6") || normalized.startsWith("昔涟")
    }

    // 旧版可选档位，不是设备当前参数；null 代表原厂档。
    val ae4VoltageOptions = listOf(48, 60, 72)
    val ae4CurrentOptions = (50..120 step 10).toList() + listOf(null)

    /** code 成功仍可能明确回 data=false；多步中断与最终受理必须使用同一口径。 */
    fun writeAccepted(ok: Boolean, data: Any?): Boolean = ok && data != false

    /** 管理入口不要求能力表完整；明确不支持仍禁用，共享车始终只读。 */
    fun managementPanelSupported(shared: Boolean, reportedSupport: List<Boolean?>): Boolean =
        !shared && (reportedSupport.isEmpty() || reportedSupport.any { it != false })

    /** 功率可从已确认能力/档位选择首个值；普通有状态设置仍需当前值作比较。 */
    fun canEditValue(current: String, kind: String, noState: Boolean = false): Boolean =
        if (kind.startsWith("speed:")) customValue(current, speed = true) != null
        else current.isNotBlank() || noState || kind == "chargePower" || kind == "button_test"

    /** 云端候选只展示本机已确认可下发的值域，避免出现可选但仓库必拒的动作。 */
    fun validButtonCode(command: String, value: Int): Boolean = when (command) {
        "142" -> value in 0..9999
        "136", "137", "149" -> value in 0..999
        else -> false
    }

    data class ButtonAction(
        val value: Int,
        val label: String,
        val fromCloud: Boolean = false,
        val functionCode: String? = null,
    )
    data class ChargePowerOption(val watts: Int, val gear: String)
    data class PropertyWrite(val command: String, val parameter: String, val version: String = "v2") {
        fun body(vin: String): Map<String, Any?> = linkedMapOf(
            "commond" to command, "commondParam" to parameter,
            "relatedFunctions" to null, "vcu" to vin, "version" to version,
        )
    }

    // 中文名称仅作云端 functionName 的跨语言去重标识；本地项的显示文字由页面资源提供。
    // 2026-11-28 车主给定的 23 项功能码表（与官方 App/AE4 MY25 一致）：1/2 拆分 Hello、
    // 新增 4 截图、6 ACC、8 解锁坐垫、15 导航、16 录屏、17 极速限制、18 熄屏、21 切换曲目；
    // 3 与 8 都是「解锁坐垫」，官方码表本来就两码同名，照单保留。
    // 车主验收补充：组合键也按同一份 23 项表展示（2026-11-28 原版 4 项组合表的口径作废）。
    private val legacyButtonActions = listOf(
        1 to "Hello音效1", 2 to "Hello音效2", 3 to "解锁坐垫", 4 to "截图", 5 to "TCS设置",
        6 to "ACC车距调节", 7 to "切换信息组", 8 to "解锁坐垫", 9 to "车辆音效静音", 10 to "媒体音量静音",
        11 to "动能回收设置", 12 to "BSD灵敏度", 13 to "FCW前方碰撞预警灵敏度", 14 to "RCW后方碰撞预警灵敏度",
        15 to "导航", 16 to "录屏", 17 to "极速限制", 18 to "熄屏", 19 to "陡坡缓降强度",
        20 to "媒体音量调节", 21 to "切换曲目", 28 to "音乐播放/暂停", 31 to "无操作",
    ).map { (value, label) -> ButtonAction(value, label) }

    // 感应解锁 3.0 的相同数字可能对应旧表的另一项功能，不能混用两份本地表。
    private val generation3ButtonActions = listOf(
        ButtonAction(0, "无操作", functionCode = "NO_OPERATION"),
        ButtonAction(1, "Hello 音效", functionCode = "SAY_HELLO"),
        ButtonAction(7, "TCS 设置", functionCode = "TCS_SWITCH"),
        ButtonAction(11, "媒体音量静音", functionCode = "MEDIA_MUTE"),
        ButtonAction(12, "车辆音效静音", functionCode = "VEHICLE_SOUND_EFFECT_MUTE"),
        ButtonAction(13, "动能回收设置", functionCode = "ENERGY_RECOVERY_ADJUST"),
        ButtonAction(18, "解锁座垫", functionCode = "CUSHION_UNLOCK"),
        ButtonAction(19, "陡坡缓降设置", functionCode = "STEEP_SLOPE_DESCENT"),
    )

    /** 云端保留顺序、码值和名称；单键/组合键共用对应代际的本地补全表。 */
    fun buttonActions(cloud: List<ButtonAction>, inductiveGeneration: Int): List<ButtonAction> {
        fun normalized(label: String) = label.filterNot(Char::isWhitespace).replace("坐垫", "座垫")
        val unique = cloud.filter { it.value >= 0 }.distinctBy { it.value }.map { it.copy(fromCloud = true) }
        val codes = unique.map { it.value }.toSet()
        val names = unique.map { normalized(it.label) }.toSet()
        val functions = unique.mapNotNull { it.functionCode }.toSet()
        val local = if (inductiveGeneration == 3) generation3ButtonActions else legacyButtonActions
        return unique + local.filter {
            it.value !in codes && normalized(it.label) !in names && it.functionCode !in functions
        }
    }

    /**
     * 车主指定的功率滑块档位：350–1750 W 每 100 W 一档，末档 1900 W 标「无限制」。
     * 只用于滑块刻度；本车 options 仍优先，避免用固定档位覆盖车辆实际能力。
     */
    val chargePowerSlideWatts: List<Int> = (350..1750 step 100).toList() + 1900

    fun chargePowerStepText(watts: Int): String = if (watts == 1900) "无限制" else "$watts W"

    /**
     * 滑块松手时只做一次「下标 → 瓦数」换算，返回的就是 45 的 commondParam。
     * 绝不能再拿瓦数当 options 下标查第二遍——那会让写入值永远为 null。
     */
    fun chargePowerWriteValue(index: Int, watts: List<Int>): String? =
        watts.getOrNull(index)?.takeIf { it > 0 }?.toString()

    /** options 的 key 是瓦数，value 是可能不连续的档位（包括 0）；不根据位置重算档位。 */
    fun chargePowerOptions(raw: List<Pair<String, String>>): List<ChargePowerOption> {
        val valid = raw.mapNotNull { (key, gear) ->
            val watts = key.toDoubleOrNull()
            if (watts == null || !watts.isFinite() || watts <= 0 || watts > Int.MAX_VALUE || watts % 1.0 != 0.0) null
            else ChargePowerOption(watts.toInt(), gear)
        }.distinctBy { it.watts }
        return valid.sortedBy { it.watts }.ifEmpty {
            chargePowerSlideWatts.mapIndexed { index, watt ->
                ChargePowerOption(watt, if (watt == 1900) "0" else (index + 1).toString())
            }
        }
    }

    /**
     * 锂电池以原生报文为准：电池温度（排除 0/越界）或 SOH（0–100）任一存在有效读数即按锂电展示。
     * 不用车型白名单——同一系列存在电池类型差异，车型名不能替代报文证据。
     */
    fun isLithiumBattery(tempC: Double?, soh: Double?): Boolean {
        val temp = tempC?.takeIf { it.isFinite() && it != 0.0 && it in -50.0..150.0 }
        val health = soh?.takeIf { it.isFinite() && it > 0.0 && it <= 100.0 }
        return temp != null || health != null
    }

    /** 电池信息里的温度/SOH 可能在 battery_info 顶层，也可能只在 batteryInfoList 首项。 */
    fun batteryInfoNumber(root: Map<String, Any?>, key: String): Double? {
        fun value(value: Any?): Double? = when (value) {
            is Number -> value.toDouble().takeIf { it.isFinite() }
            is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
        value(root[key])?.let { return it }
        @Suppress("UNCHECKED_CAST")
        val first = (root["batteryInfoList"] as? List<Map<String, Any?>>)?.firstOrNull()
        return first?.let { value(it[key]) }
    }

    /** 本地电压/温度历史的采样门禁；0 ℃ 与越界值不当有效读数。 */
    fun telemetryVoltage(value: Double?): Double? = value?.takeIf { it.isFinite() && it in 1.0..160.0 }
    fun telemetryTemperature(value: Double?): Double? =
        value?.takeIf { it.isFinite() && it != 0.0 && it in -50.0..150.0 }
    fun telemetrySame(a: Double?, b: Double?, eps: Double): Boolean =
        a == null && b == null || a != null && b != null && kotlin.math.abs(a - b) <= eps

    /** min/max 随车能力表变化；仅缺失/非法时沿用旧版已知范围。 */
    fun speedPresets(mode: String, minimum: String?, maximum: String?): List<Int> {
        val fallback = when (mode.lowercase()) {
            "eco" -> 35..49
            "street" -> 50..65
            "sport" -> 70..86
            else -> return emptyList()
        }
        fun integer(raw: String?) = raw?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..999.0 && it % 1.0 == 0.0 }?.toInt()
        val min = integer(minimum)
        val max = integer(maximum)
        val range = if (min != null && max != null && min in 0..999 && max in 0..999 && max > min) min..max else fallback
        val values = range.toList()
        return if (mode.equals("sport", true) && 999 !in values) values + 999 else values
    }

    /** 旧版极速入口接受 0..999，按键测试接受 0..9999；拒绝小数、符号和指数写法。 */
    fun customValue(raw: String, speed: Boolean): String? {
        val text = raw.trim()
        val digits = if (speed) 3 else 4
        return text.takeIf { it.matches(Regex("[0-9]{1,$digits}")) }?.toIntOrNull()?.toString()
    }

    /** 真实 propertyOne 请求计划：顺序由调用方逐步发送，每一步均须重新检查捕获的身份。 */
    fun propertyWrites(command: String, value: String, kind: String, version: String = "v2", valueCommand: String = "69"): List<PropertyWrite> {
        return when {
            kind == "easy" -> if (value in listOf("0", "1")) listOf(PropertyWrite(if (value == "1") "63" else "62", "1")) else emptyList()
            kind == "maxspeed" -> when (value) {
                "0" -> listOf(PropertyWrite("71", "0", version))
                "10", "15", "20", "25" -> listOf(PropertyWrite("71", "1", version), PropertyWrite(valueCommand, value, version))
                else -> emptyList()
            }
            kind.startsWith("speed:") -> {
                val mode = kind.substringAfter(':')
                val speed = customValue(value, speed = true)
                if (mode !in listOf("eco", "street", "sport") || speed == null) emptyList()
                else listOf(PropertyWrite("63", "{\"rideModel\":\"$mode\",\"speed\":$speed}"))
            }
            kind == "chargePower" -> if (value.toIntOrNull()?.let { it > 0 } == true) listOf(PropertyWrite("45", value, "")) else emptyList()
            command.isNotBlank() -> listOf(PropertyWrite(command, value, version))
            else -> emptyList()
        }
    }

    fun phoneReminderBody(enabled: Boolean, vin: String, start: String, end: String): Map<String, Any?> {
        fun time(raw: String, fallback: String) = raw.takeIf { it.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9])?")) } ?: fallback
        return linkedMapOf(
            "lowPowerPhoneReminder" to if (enabled) 1 else 0,
            "lowPowerPhoneReminderEndTime" to time(end, "21:00:00"),
            "lowPowerPhoneReminderStartTime" to time(start, "07:00:00"),
            "vinNo" to vin,
        )
    }
}
