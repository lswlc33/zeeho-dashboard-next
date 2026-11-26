package io.github.lswlc33.zeehowebnext

/** 只决定展示顺序与摘要；车型、权限、可选值及写入确认仍由车辆设置页控制。 */
internal object CouiSettingDisplayPolicy {
    private data class Order(val primary: List<String>, val trailing: List<String> = emptyList())

    // 参考旧面板精选页；试验按键与只读记录仪放在常用功能之后。
    private val groups = Order(
        listOf("Key", "Ride", "Assist", "Safety", "Sensor", "Meter", "Sound", "Light", "Battery", "Smart"),
        listOf("Shortcut", "Recorder"),
    )
    private val rows = mapOf(
        "Key" to Order(listOf("inductiveDistance", "passwordUnlocking", "originNfc", "vehicleShare")),
        "Ride" to Order(
            listOf("cruiseControlHold", "etcsTractionControl", "barkePower", "steepSlopeDescent",
                "kineticEnergyRecovery", "precisionEndurance", "extendedRange", "dualPower",
                "ecoMaxSpeed", "streetMaxSpeed", "sportMaxSpeed"),
            listOf("maximumSpeed", "nitro"),
        ),
        "Assist" to Order(listOf("radarBsd", "radarRcw", "driverAssistSetting.laneAssist",
            "driverAssistSetting.reverseImage", "automaticParking")),
        "Safety" to Order(listOf("inducedVibration", "automaticShutdown", "leaveOffTime",
            "automaticShutdownSwitch", "automaticShutdownTimeout")),
        "Sensor" to Order(listOf("easyReadyGo", "easyReadyGoV2", "cushionSensor", "edgeSupportSensing")),
        "Meter" to Order(listOf("mileageUnit", "temperatureUnit", "timeFormat")),
        "Sound" to Order(listOf("soundEffectSetting.soundSize", "mediaBluetoothMusicChannel", "easterEggSwitch")),
        "Light" to Order(listOf("lightEffectSetting.lowBeamLight", "emergencyBrakeFlash",
            "comeHomeWithYou", "comeHomeWithYouTime", "lightEffectSetting.parkingDynamicEffect",
            "lightEffectSetting.cyclingDynamicEffect", "lightEffectSetting.chargingDynamicEffect",
            "lightEffectSetting.ecoColor", "lightEffectSetting.streetColor", "lightEffectSetting.sportColor")),
        "Battery" to Order(listOf("chargePower", "batteryInfo", "current", "lowPower", "lowPowerPhoneReminder")),
        "Smart" to Order(listOf("tireBand")),
        "Shortcut" to Order(listOf("customButtonSingle", "customButtonLeft", "customButtonRight",
            "customButtonCombination"), listOf("buttonTest")),
        "Recorder" to Order(listOf("drivingRecorderSetting.privacyMode")),
    )
    private val features = Order(
        listOf("vehicle_share", "vehicle_nfc", "battery", "battery_history", "charge", "tire", "ride",
            "vehicle_props", "messages", "tasks", "inductive", "cast", "wallpapers", "audio", "services",
            "ota", "settings", "background", "notifications", "widgets"),
        listOf("cache", "logs"),
    )

    fun <T> vehicleGroups(entries: List<T>, id: (T) -> String): List<T> = ordered(entries, groups, id)
    fun <T> vehicleRows(group: String, entries: List<T>, id: (T) -> String): List<T> =
        ordered(entries, rows[group] ?: Order(emptyList()), id)
    fun <T> featureEntries(entries: List<T>, id: (T) -> String): List<T> = ordered(entries, features, id)

    /** 未登记项保留原相对顺序，不删除、不按状态/语言重排，也不挤到危险或试验项之后。 */
    private fun <T> ordered(entries: List<T>, order: Order, id: (T) -> String): List<T> {
        val ranks = order.primary.withIndex().associate { it.value to it.index } +
            order.trailing.withIndex().associate { it.value to order.primary.size + 1 + it.index }
        return entries.sortedBy { ranks[id(it)] ?: order.primary.size }
    }

    enum class Issue { SharedVehicle, NotLoaded, UnsupportedModel, Unsupported, MissingValue, InvalidValue, UnknownOption, ReadOnly }

    /** 诊断提示优先于普通说明；这里只解释既有门禁，不授予任何写权限。 */
    fun issue(
        shared: Boolean = false,
        loaded: Boolean = true,
        modelAllowed: Boolean = true,
        supported: Boolean = true,
        missingValue: Boolean = false,
        invalidValue: Boolean = false,
        unknownOption: Boolean = false,
        readOnly: Boolean = false,
    ): Issue? = when {
        shared -> Issue.SharedVehicle
        !loaded -> Issue.NotLoaded
        !modelAllowed -> Issue.UnsupportedModel
        !supported -> Issue.Unsupported
        missingValue -> Issue.MissingValue
        invalidValue -> Issue.InvalidValue
        unknownOption -> Issue.UnknownOption
        readOnly -> Issue.ReadOnly
        else -> null
    }

    /** 选项组件已显示的值不再进摘要；保留完整原因/说明，绝不按“错误关键词”过滤。 */
    fun summary(current: String?, issue: String?, explanation: String?, controlShowsValue: Boolean): String? =
        listOfNotNull(current.takeUnless { controlShowsValue }, issue, explanation)
            .map(String::trim).filter(String::isNotEmpty).distinct().joinToString(" · ").ifEmpty { null }

    fun distinctSummary(title: String, summary: String): String? =
        summary.trim().takeIf { it.isNotEmpty() && it != title.trim() }
}
