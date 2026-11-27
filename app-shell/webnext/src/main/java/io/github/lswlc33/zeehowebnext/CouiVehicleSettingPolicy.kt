package io.github.lswlc33.zeehowebnext

import java.util.Locale

/** 车辆设置的离线策略；不依赖 Android、账号存储或网络，页面直接使用这些决策。 */
internal object CouiVehicleSettingPolicy {
    enum class SeatVisibility(val key: String, val hidesStatus: Boolean, val hidesOpenAction: Boolean) {
        ShowAll("off", false, false), HideStatus("status", true, false),
        HideOpenAction("cushion", false, true), HideAll("all", true, true);

        companion object {
            fun fromKey(key: String): SeatVisibility = entries.firstOrNull { it.key == key } ?: ShowAll
        }
    }

    private fun normalizedModel(model: String): String = model.filterNot(Char::isWhitespace).uppercase(Locale.ROOT)

    fun isAe7(model: String): Boolean = normalizedModel(model).startsWith("AE7")

    /** 三档分别要求车型、明确支持及本档成功回读；一个有效档位不能放行其它档。 */
    fun modeTopSpeedSupported(model: String, capabilitySupported: Boolean, current: String): Boolean =
        isAe7(model) && capabilitySupported && canEditValue(current, "speed:")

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

    data class ButtonAction(val value: Int, val label: String, val fromCloud: Boolean = false)
    data class ChargePowerOption(val watts: Int, val gear: String)
    data class PropertyWrite(val command: String, val parameter: String, val version: String = "v2") {
        fun body(vin: String): Map<String, Any?> = linkedMapOf(
            "commond" to command, "commondParam" to parameter,
            "relatedFunctions" to null, "vcu" to vin, "version" to version,
        )
    }

    // 中文名称仅作云端 functionName 的跨语言去重标识；本地项的显示文字由页面资源提供。
    val singleButtonActions = listOf(
        7 to "切换信息组", 1 to "Hello 音效", 3 to "解锁坐垫", 19 to "陡坡缓降",
        10 to "媒体音量静音", 20 to "音量增减", 31 to "无操作", 5 to "TCS 设置",
        9 to "车辆音效静音", 11 to "动能回收设置", 12 to "BSD 设置", 13 to "FCW 设置",
        14 to "RCW 设置", 28 to "音乐播放",
    ).map { (value, label) -> ButtonAction(value, label) }
    val comboButtonActions = listOf(20 to "媒体音量调节", 21 to "音乐切歌", 6 to "ACC 车距调节", 31 to "无操作")
        .map { (value, label) -> ButtonAction(value, label) }

    /** 云端保留顺序与码值；single/longPress 重复的码只取首项，本地同时按码和名字避重。 */
    fun buttonActions(cloud: List<ButtonAction>, combination: Boolean): List<ButtonAction> {
        fun normalized(label: String) = label.filterNot(Char::isWhitespace).replace("坐垫", "座垫")
        val unique = cloud.filter { it.value >= 0 }.distinctBy { it.value }.map { it.copy(fromCloud = true) }
        val local = if (combination) comboButtonActions else singleButtonActions
        val codes = unique.map { it.value }.toSet()
        val names = unique.map { normalized(it.label) }.toSet()
        return unique + local.filter { it.value !in codes && normalized(it.label) !in names }
    }

    /** options 的 key 是瓦数，value 是可能不连续的档位（包括 0）；不根据位置重算档位。 */
    fun chargePowerOptions(raw: List<Pair<String, String>>): List<ChargePowerOption> {
        val valid = raw.mapNotNull { (key, gear) ->
            val watts = key.toDoubleOrNull()
            if (watts == null || !watts.isFinite() || watts <= 0 || watts > Int.MAX_VALUE || watts % 1.0 != 0.0) null
            else ChargePowerOption(watts.toInt(), gear)
        }.distinctBy { it.watts }
        return valid.sortedBy { it.watts }.ifEmpty {
            listOf(350, 450, 550, 650, 750, 1900).mapIndexed { index, watt -> ChargePowerOption(watt, (index + 1).toString()) }
        }
    }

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
