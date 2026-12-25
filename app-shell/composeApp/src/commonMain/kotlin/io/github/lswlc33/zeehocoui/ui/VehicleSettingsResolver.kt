package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlinx.serialization.json.JsonObject as JSONObject
import kotlinx.serialization.json.JsonArray

/** Read evidence is explicit: retained values remain viewable but never grant write access. */
enum class VehicleSettingsFreshness { Unknown, Loading, Live, Retained, Failed }

data class VehicleSettingsSnapshot(
    val values: JSONObject? = null,
    val battery: JSONObject? = null,
    val capabilities: List<JSONObject> = emptyList(),
    val powers: List<CouiVehicleSettingPolicy.ChargePowerOption> = emptyList(),
    val inductiveGeneration: Int = 0,
    val speedReadValid: Boolean = false,
    val tireSettingsLoaded: Boolean = false,
    val meterBatteryConfirmed: Boolean = false,
    val itemsFreshness: VehicleSettingsFreshness = VehicleSettingsFreshness.Unknown,
    val infoFreshness: VehicleSettingsFreshness = VehicleSettingsFreshness.Unknown,
    val powersFreshness: VehicleSettingsFreshness = VehicleSettingsFreshness.Unknown,
) {
    val writeReady: Boolean get() = itemsFreshness == VehicleSettingsFreshness.Live &&
        infoFreshness == VehicleSettingsFreshness.Live
    val retained: Boolean get() = itemsFreshness == VehicleSettingsFreshness.Retained ||
        infoFreshness == VehicleSettingsFreshness.Retained || powersFreshness == VehicleSettingsFreshness.Retained
}

/** 页面会话的展示上下文；凭据和写入授权仍由 Guard/Repository 校验。 */
data class VehicleSettingsContext(
    val model: String = "",
    val demo: Boolean = false,
    val shared: Boolean = false,
    val loading: Boolean = false,
    val writing: Boolean = false,
    /** In-flight vehicle writes keyed by the setting row; an empty set keeps legacy global busy semantics. */
    val writingKeys: Set<String> = emptySet(),
    val hasVehicle: Boolean = true,
    val combo: Boolean = false,
    val seatLoaded: Boolean = false,
    val seatEditable: Boolean = false,
    val seatSaving: Boolean = false,
    val showUnavailable: Boolean = false,
    val wsFirmware: Boolean = false,
    val vehicleLinkAvailable: Boolean = false,
)

data class ResolvedVehicleSetting(
    val spec: VehicleSetting,
    val raw: String,
    val supported: Boolean,
    val visible: Boolean,
    val modelAllowed: Boolean,
    val issue: CouiSettingDisplayPolicy.Issue?,
    val explanation: String?,
    val canOpen: Boolean,
    val canEdit: Boolean,
)

data class ResolvedVehicleEntry(
    val definition: VehicleEntryDefinition,
    val setting: ResolvedVehicleSetting? = null,
    val enabled: Boolean,
    val canOpen: Boolean,
    val canEdit: Boolean,
)

data class VehicleSettingsPageModel(
    val groups: Map<VehicleGroup, List<ResolvedVehicleEntry>>,
    val independent: List<ResolvedVehicleEntry>,
) {
    val visibleCount: Int get() = groups.values.sumOf { it.size } + independent.size
    val openableCount: Int get() = groups.values.flatten().count { it.canOpen } + independent.count { it.canOpen }
    val editableCount: Int get() = groups.values.flatten().count { it.canEdit } + independent.count { it.canEdit }
}

/** 目录 → 一次解析 → 页面与计数共用结果。无 Compose、存储或网络调用。 */
object CouiVehicleSettingResolver {
    private fun displayPriority(row: ResolvedVehicleEntry): Int {
        // 感应解锁入口固定排在感应解锁距离上方（遵循 Catalog 顺序），不被其它下拉项挤到下方。
        if (row.definition.id == "inductive-unlock" || row.definition.id == "inductive-unlock-3") return 0
        val spec = row.setting?.spec ?: return 2
        return when {
            spec.bodyKind == "ck_mode" -> 0
            spec.bodyKind in setOf("nfc", "share", "tire_band", "button_test") || spec.bodyKind.startsWith("speed:") ||
                spec.bodyKind == "phoneReminder" || spec.noState || spec.control == VehicleControl.Palette ||
                spec.rowKey == "batteryInfo" && row.canOpen -> 2
            spec.noWrite || spec.control == VehicleControl.Value -> 1
            spec.control in setOf(VehicleControl.Switch, VehicleControl.Choice, VehicleControl.Slider) -> 0
            else -> 2
        }
    }

    fun orderForDisplay(rows: List<ResolvedVehicleEntry>): List<ResolvedVehicleEntry> = rows.sortedBy(::displayPriority)

    private fun modelAllowed(spec: VehicleSetting, model: String): Boolean =
        (spec.rowKey != "custom-drive-mode" || CouiVehicleSettingPolicy.customDriveModeSupported(model)) &&
        (!spec.modelAe7 || CouiVehicleSettingPolicy.isAe7(model)) &&
            (!spec.modelJoystick || CouiVehicleSettingPolicy.isJoystick(model)) &&
            (spec.key != "radarRcw" || !CouiVehicleSettingPolicy.isAe5(model))

    private fun radarRcwSupported(capabilities: List<JSONObject>): Boolean {
        val direct = capabilities.firstOrNull { it.optString("functionCode") == "RADAR_RCW" }
        if (direct != null) return direct.opt("isSupport") == true && direct.opt("isSupportSetting") != false
        return capabilities.any { cap ->
            cap.optString("functionCode") == "RADAR_BLIND_MONITOR" && cap.opt("isSupport") == true &&
                cap.opt("isSupportSetting") != false &&
                cap.optJSONArray("blueToothServiceCodeList")?.couiObjects()?.any {
                    it.optString("functionName") == "RADAR_RCW" && it.opt("isSupport") != false &&
                        it.opt("isSupportSetting") != false
                } == true
        }
    }

    private fun visibleForAe5(spec: VehicleSetting, model: String, capabilities: List<JSONObject>): Boolean {
        if (!modelAllowed(spec, model)) return false
        // 共用设置回执可能包含 0 等默认值；选装雷达和摄像头必须由这辆车的能力表确认。
        return when (spec.key) {
            "radarRcw" -> radarRcwSupported(capabilities)
            "radarBsd", "driverAssistSetting.laneAssist", "driverAssistSetting.reverseImage" ->
                capabilities.any { it.optString("functionCode") in spec.capabilities &&
                    it.opt("isSupport") == true && it.opt("isSupportSetting") != false }
            else -> true
        }
    }

    fun withReadbackField(spec: VehicleSetting, values: JSONObject?): VehicleSetting {
        if (spec.rowKey != "cushionSensor") return spec
        val electronic = values?.optJSONArray("rideFunctionVOList")?.couiObjects()?.any {
            it.optString("parentCode") == "E_CUSHION_SENSOR" && it.optString("functionCode") == "2.0"
        } == true
        val key = if (electronic) "ecushionSensor" else "cushionSensor"
        return if (spec.key == key) spec else spec.copy(key = key, dedupeKey = "cushionSensor")
    }

    fun vehicleNotes(spec: VehicleSetting, values: JSONObject?): List<String> =
        values?.optJSONArray("disabledContent")?.couiObjects().orEmpty().mapNotNull { item ->
            item.optString("content").trim().takeIf {
                item.optString("functionName").substringBefore('_') == spec.key.substringBefore('.') && it.isNotBlank()
            }
        }.distinct()

    fun valueOf(spec: VehicleSetting, snapshot: VehicleSettingsSnapshot): String {
        val values = snapshot.values
        val speedReadValid = snapshot.speedReadValid
        if (spec.bodyKind.startsWith("speed:")) return if (speedReadValid)
            CouiTireSpeedPolicy.currentSpeed(values?.opt(spec.key)).orEmpty() else ""
        if (spec.gateKey != null) return specValueOf(values, spec)
        if (spec.fromBattery) return couiBatteryNativeNumber(snapshot.battery, spec.key)?.toString()?.removeSuffix(".0").orEmpty()
        return values.vehicleSettingValue(spec.key)
    }

    fun supported(spec: VehicleSetting, context: VehicleSettingsContext, snapshot: VehicleSettingsSnapshot): Boolean {
        val capabilities = snapshot.capabilities
        if (spec.bodyKind == "tire_band") return !context.demo && snapshot.tireSettingsLoaded
        if (spec.bodyKind.startsWith("speed:")) return !context.demo && !context.shared &&
            CouiVehicleSettingPolicy.modeTopSpeedSupported(context.model, capabilities.any { cap ->
                cap.optString("functionCode") in spec.capabilities && cap.opt("isSupport") == true &&
                    cap.opt("isSupportSetting") != false
            }, valueOf(spec, snapshot))
        // 演示模式保留全部行供查看，实际写入仍由确认与仓库门禁拒绝。
        if (context.demo) return true
        if (!modelAllowed(spec, context.model)) return false
        if (CouiVehicleSettingPolicy.isAe5Family(context.model) && !visibleForAe5(spec, context.model, capabilities)) return false
        if (withReadbackField(spec, snapshot.values).key != spec.key) return false
        // 管理面板没有单独的开关回读；由导航目标负责自己的接口和二次确认。
        if (spec.bodyKind in setOf("share", "nfc")) {
            val reportedSupport = capabilities.filter { it.optString("functionCode") in spec.capabilities }
                .map { it.opt("isSupport") as? Boolean }
            return CouiVehicleSettingPolicy.managementPanelSupported(context.shared, reportedSupport)
        }
        // Shared rows are never granted write access merely because another row was supported.
        if (spec.key == "radarRcw") return radarRcwSupported(capabilities)
        // 只读行只看「这辆车的能力表/回读里有没有这个值」：
        // 没有值就不算支持（否则列表里会有一堆恒为「—」的空开关）。
        if (spec.rowKey == "batteryInfo" && hasLithiumReadings(snapshot)) return true
        if (spec.noWrite) {
            if (spec.capabilities.isNotEmpty()) {
                return capabilities.any { cap -> cap.optString("functionCode") in spec.capabilities &&
                    cap.opt("isSupport") != false && cap.opt("isSupportSetting") != false }
            }
            // EXTRA_ROWS 那类没有能力码的行：看回读字段有没有值。
            return valueOf(spec, snapshot).isNotBlank()
        }
        // 固定写法已知的行：能力缺项只代表未知，不据此误判不支持；明确拒绝的能力仍置灰。
        if (spec.bodyKind == "chargePower") {
            val reported = capabilities.filter { it.optString("functionCode") in spec.capabilities }
            if (reported.isNotEmpty() && reported.all { it.opt("isSupport") == false || it.opt("isSupportSetting") == false }) return false
            return valueOf(spec, snapshot).isNotBlank() || reported.any { it.opt("isSupport") == true && it.opt("isSupportSetting") != false }
        }
        if (spec.key == "nitro" && capabilities.none { it.optString("functionCode") == "NITRO" }) return valueOf(spec, snapshot).isNotBlank()
        if (spec.capabilities.isEmpty()) return true
        val reported = capabilities.filter { it.optString("functionCode") in spec.capabilities }
        val capable = reported.isEmpty() || reported.any { it.opt("isSupport") != false && it.opt("isSupportSetting") != false }
        return capable && (spec.noState || valueOf(spec, snapshot).isNotBlank())
    }

    fun resolve(
        original: VehicleSetting,
        context: VehicleSettingsContext,
        snapshot: VehicleSettingsSnapshot,
        text: (Int, List<Any>) -> String,
    ): ResolvedVehicleSetting {
        val spec = options(withReadbackField(original, snapshot.values), snapshot, text)
        val raw = valueOf(spec, snapshot)
        val usable = supported(spec, context, snapshot)
        val actionOnly = spec.noState || spec.bodyKind in setOf("nfc", "share", "tire_band", "button_test", "ck_mode")
        val missing = !actionOnly && !CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind)
        val reported = snapshot.capabilities.filter { it.optString("functionCode") in spec.capabilities }
        val denied = reported.isNotEmpty() && reported.all { it.opt("isSupport") == false || it.opt("isSupportSetting") == false }
        val modelAllowed = context.demo || modelAllowed(spec, context.model)
        val issue = CouiSettingDisplayPolicy.issue(
            shared = !context.demo && context.shared && spec.bodyKind in setOf("share", "nfc"),
            loaded = if (spec.bodyKind == "tire_band") snapshot.tireSettingsLoaded else snapshot.values != null,
            modelAllowed = modelAllowed,
            supported = usable || (missing && !denied),
            missingValue = missing,
            invalidValue = !actionOnly && raw.isNotBlank() && when (spec.control) {
                VehicleControl.Switch -> raw !in listOf("0", "1")
                VehicleControl.Slider -> if (spec.bodyKind == "chargePower") spec.options.none { it.first == raw }
                    else raw.toFloatOrNull()?.let { it.isFinite() && it in spec.range } != true
                VehicleControl.Palette -> raw.toIntOrNull() !in 1..24
                else -> spec.bodyKind.startsWith("speed:") && CouiVehicleSettingPolicy.customValue(raw, speed = true) == null
            },
            unknownOption = !actionOnly && spec.control in setOf(VehicleControl.Choice, VehicleControl.Palette) &&
                !spec.bodyKind.startsWith("speed:") && raw.isNotBlank() && spec.options.none { it.first == raw },
            readOnly = spec.noWrite || (spec.bodyKind == "tire_band" && context.shared),
        )
        fun string(id: Int, vararg args: Any) = text(id, args.toList())
        val explanation = when {
            spec.bodyKind == "nfc" -> string(VehicleSettingsText.cvs_list_nfc_hint)
            spec.bodyKind == "share" -> string(VehicleSettingsText.cvs_list_share_hint)
            spec.noState -> {
                val start = snapshot.values.vehicleSettingValue("withdrawalStartTime")
                val end = snapshot.values.vehicleSettingValue("withdrawalEndTime")
                if (start.isBlank() || end.isBlank()) string(VehicleSettingsText.csd_phone_hours_missing)
                else string(VehicleSettingsText.cvp_phone_state, start, end)
            }
            spec.bodyKind == "button_test" -> string(VehicleSettingsText.cvp_button_test_hint)
            spec.bodyKind == "easy" -> string(VehicleSettingsText.cvs_list_easy_hint)
            spec.rowKey == "easyReadyGoV2" -> string(VehicleSettingsText.cvs_list_easy_two_hint)
            spec.bodyKind == "chargePower" -> string(VehicleSettingsText.csd_charge_power_hint)
            else -> if (!usable) vehicleNotes(spec, snapshot.values).firstOrNull() else null
        }?.takeIf(String::isNotBlank)
        val writing = if (context.writingKeys.isNotEmpty()) spec.rowKey in context.writingKeys else context.writing
        val available = usable && !writing && !context.loading
        // Retained/failed evidence is viewable but never sufficient for a vehicle write.
        val writableEvidence = snapshot.writeReady &&
            (spec.bodyKind != "chargePower" || snapshot.powersFreshness == VehicleSettingsFreshness.Live)
        val canEdit = when {
            spec.bodyKind == "tire_band" -> available && writableEvidence && !context.demo && !context.shared
            spec.bodyKind == "ck_mode" -> writableEvidence && !context.loading && !writing
            spec.bodyKind in setOf("share", "nfc") -> false
            spec.noState || spec.bodyKind == "button_test" || spec.bodyKind.startsWith("speed:") ->
                available && writableEvidence && CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind, spec.noState)
            spec.noWrite -> false
            spec.control == VehicleControl.Switch -> available && writableEvidence && raw in listOf("0", "1")
            spec.control in setOf(VehicleControl.Choice, VehicleControl.Palette) ->
                available && writableEvidence && CouiVehicleSettingPolicy.canEditValue(raw, spec.bodyKind, spec.noState)
            spec.control == VehicleControl.Slider -> available && writableEvidence && if (spec.bodyKind == "chargePower")
                spec.options.any { it.first == raw } else raw.toFloatOrNull()?.let { it in spec.range } == true
            else -> false
        }
        val canOpen = when {
            spec.bodyKind == "tire_band" -> available
            spec.rowKey == "batteryInfo" && hasLithiumReadings(snapshot) -> available
            spec.bodyKind in setOf("share", "nfc") -> available
            else -> canEdit
        }
        val visible = context.hasVehicle &&
            (context.demo || !CouiVehicleSettingPolicy.isAe5Family(context.model) ||
                (if (spec.bodyKind.startsWith("speed:")) usable else visibleForAe5(spec, context.model, snapshot.capabilities))) &&
            CouiVehicleSettingPolicy.customKeyRowVisible(spec.rowKey,
            CouiVehicleSettingPolicy.isJoystick(context.model), context.combo, context.demo)
        return ResolvedVehicleSetting(spec, raw, usable, visible, modelAllowed, issue, explanation, canOpen, canEdit)
    }

    fun resolvePage(context: VehicleSettingsContext, snapshot: VehicleSettingsSnapshot,
        text: (Int, List<Any>) -> String): VehicleSettingsPageModel {
        if (!context.hasVehicle) return VehicleSettingsPageModel(emptyMap(), emptyList())
        // Evidence and option labels do not depend on transient request activity.
        val availabilityContext = context.copy(loading = false, writing = false, seatSaving = false)
        fun entry(definition: VehicleEntryDefinition): ResolvedVehicleEntry {
            val rowContext = availabilityContext
            val setting = definition.setting?.let { resolve(it, rowContext, snapshot, text) }
            val enabled = setting?.supported ?: when (definition.id) {
                "action-carlife" -> rowContext.vehicleLinkAvailable
                "inductive-unlock" -> !rowContext.demo && snapshot.inductiveGeneration != 3
                "inductive-unlock-3" -> !rowContext.demo && snapshot.inductiveGeneration == 3
                // 仪表主题只有新仪表（感应解锁 3.0）可用；旧仪表不可用，按面板约定置灰（眼睛开关关时隐藏）。
                "action-theme" -> !rowContext.demo && snapshot.inductiveGeneration == 3
                "local-seat-visibility" -> !rowContext.demo
                "custom-drive-mode" -> CouiVehicleSettingPolicy.customDriveModeSupported(rowContext.model)
                "local-controller" -> CouiVehicleSettingPolicy.controllerSupported(rowContext.model)
                else -> true
            }
            val open = setting?.canOpen ?: when (definition.id) {
                "action-carlife" -> rowContext.vehicleLinkAvailable
                // 控制器、自定义模式及感应解锁 2.0/3.0 入口可打开查看说明，目标页面仍执行自己的能力与写入门禁。
                "local-controller", "inductive-unlock", "inductive-unlock-3" -> !rowContext.demo
                "custom-drive-mode" -> !rowContext.demo && CouiVehicleSettingPolicy.customDriveModeSupported(rowContext.model)
                else -> enabled
            }
            return ResolvedVehicleEntry(definition, setting, enabled, open,
                setting?.canEdit ?: (definition.kind == VehicleEntryKind.LocalSetting && open))
        }
        // 加载/写入只是临时禁用，不应让原本可用的行在操作期间消失。
        fun visibleEntry(definition: VehicleEntryDefinition): ResolvedVehicleEntry? {
            if (definition.visibilityRule == VehicleVisibilityRule.WsFirmware &&
                (!context.wsFirmware || context.demo)) return null
            if (definition.visibilityRule == VehicleVisibilityRule.MeterBattery &&
                (!snapshot.meterBatteryConfirmed || context.demo || context.shared ||
                    !context.model.filterNot(Char::isWhitespace).uppercase().let {
                        it in setOf("AE5I", "AE3", "AE3PRO", "AE3I", "AE3IPRO")
                    })) return null
            val available = entry(definition)
            val row = when {
                available.setting != null && (context.loading ||
                    if (context.writingKeys.isNotEmpty()) available.setting.spec.rowKey in context.writingKeys else context.writing) -> available.copy(
                    setting = available.setting.copy(canOpen = false, canEdit = false),
                    canOpen = false, canEdit = false,
                )
                else -> available
            }
            // 用户规则（2026-12-03）：车型/能力表的「支持不支持」只能让行灰显，永远不许直接删行；
            // 列表里是否出现灰显行只由眼睛开关控制（默认关闭 = 隐藏灰显行）。
            // visible 本身就是支持性结论（车型匹配、AE5 可见项、组合键形态），所以它只参与灰显判定。
            val applicable = if (definition.id == "action-carlife") context.vehicleLinkAvailable else row.setting?.visible ?: true
            // 有有效读数的只读信息并未灰显；本机坐垫声明行在加载/焦点过渡期保持占位不跳动；控制器等灰显但可点击的入口仍受此开关控制。
            val keepLocalSeatStable = definition.id == "local-seat-visibility" && !context.demo
            val usable = keepLocalSeatStable || (applicable && available.enabled &&
                (available.setting?.spec?.noWrite == true || available.canOpen || snapshot.retained))
            if (!context.showUnavailable && !usable) return null
            return if (applicable) row else row.copy(enabled = false, canOpen = false, canEdit = false)
        }
        val groups = CouiVehicleSettingCatalog.orderedGroups.associateWith { group ->
            orderForDisplay(CouiVehicleSettingCatalog.rows(group, CouiVehicleSettingPolicy.isJoystick(context.model), context.combo, context.demo).mapNotNull(::visibleEntry))
        }.filterValues { it.isNotEmpty() }
        val independent = CouiVehicleSettingCatalog.independentEntries.mapNotNull(::visibleEntry)
        return VehicleSettingsPageModel(groups, independent)
    }

    fun parseChargePowerOptions(data: Any?): List<CouiVehicleSettingPolicy.ChargePowerOption> {
        val array = when (data) {
            is JsonArray -> data
            is JSONObject -> data.optJSONArray("data")
            else -> null
        }
        val pairs = if (array == null) emptyList() else (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { it.optString("key") to it.optString("value") }
        }
        return CouiVehicleSettingPolicy.chargePowerOptions(pairs)
    }

    fun hasLithiumReadings(snapshot: VehicleSettingsSnapshot): Boolean = CouiVehicleSettingPolicy.isLithiumBattery(
        couiBatteryNativeTempC(snapshot.battery), couiBatteryNativeSoh(snapshot.battery),
    )

    fun options(spec: VehicleSetting, snapshot: VehicleSettingsSnapshot,
        text: (Int, List<Any>) -> String): VehicleSetting {
        val capabilities = snapshot.capabilities
        val powers = snapshot.powers
        val inductiveGeneration = snapshot.inductiveGeneration
        fun string(id: Int, vararg args: Any) = text(id, args.toList())
    if (spec.bodyKind.startsWith("speed:")) {
        val mode = spec.bodyKind.substringAfter(':')
        val config = capabilities.firstOrNull { it.optString("functionCode") == "CUSTOMIZE_MAX_SPEED" }?.optJSONArray("functionConfig")
        val matching = config?.let { list -> (0 until list.length()).mapNotNull(list::optJSONObject)
            .firstOrNull { it.optString("driveMode").equals(mode, ignoreCase = true) } }
        return spec.copy(options = CouiVehicleSettingPolicy.speedPresets(mode, matching?.optString("minSpeed"), matching?.optString("maxSpeed"))
            .map { it.toString() to 0 })
    }
    if (spec.bodyKind == "chargePower") {
        val options = powers.ifEmpty { CouiVehicleSettingPolicy.chargePowerOptions(emptyList()) }
        val current = valueOf(spec, snapshot).toIntOrNull()?.takeIf { it > 0 }
        val slider = hasLithiumReadings(snapshot) && current != null
        val watts = if (slider) (CouiVehicleSettingPolicy.chargePowerSlideWatts + options.map { it.watts } + listOfNotNull(current))
            .distinct().sorted() else options.map { it.watts }
        return spec.copy(control = if (slider) VehicleControl.Slider else VehicleControl.Choice,
            range = if (slider) 0f..watts.lastIndex.toFloat() else spec.range,
            steps = if (slider) (watts.size - 2).coerceAtLeast(0) else spec.steps,
            options = watts.map { it.toString() to 0 }, optionLabels = watts.associate {
                it.toString() to if (slider && it == 1900) string(VehicleSettingsText.cv_unlimited) else string(VehicleSettingsText.cvp_watts, it)
            })
    }
    if (spec.group == VehicleGroup.Shortcut && spec.bodyKind !in setOf("button_test", "ck_mode")) {
        val combination = spec.command == "149"
        val table = capabilities.firstOrNull { it.optString("functionCode") == "CUSTOM_BUTTON_LOW" }?.optJSONObject("customButtonCodeList")
        // 组合键按原顺序合并云端三组，再用与单键相同的代际码表补全。
        val groups = if (combination) listOf("buttonTypeCombination", "customButtonSingle", "buttonTypeLongPress")
            else listOf("customButtonSingle", "buttonTypeLongPress")
        val cloud = groups.flatMap { group ->
            val items = table?.optJSONArray(group)
            if (items == null) emptyList() else (0 until items.length()).mapNotNull { index ->
                val item = items.optJSONObject(index) ?: return@mapNotNull null
                val raw = if (item.has("commandCode") && !item.isNull("commandCode")) item.optString("commandCode") else item.optString("value")
                val number = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it <= Int.MAX_VALUE && it % 1.0 == 0.0 }?.toInt()
                    ?: return@mapNotNull null
                val name = item.optString("functionName").ifBlank { item.optString("commandName").ifBlank { item.optString("label") } }
                if (!CouiVehicleSettingPolicy.validButtonCode(spec.command, number)) return@mapNotNull null
                CouiVehicleSettingPolicy.ButtonAction(number, name,
                    functionCode = item.optString("functionCode", "").takeIf { it.isNotBlank() })
            }
        }
        val actions = CouiVehicleSettingPolicy.buttonActions(cloud, inductiveGeneration)
        return spec.copy(options = actions.map { it.value.toString() to 0 }, optionLabels = actions.mapIndexed { index, action ->
            action.value.toString() to if (action.fromCloud) action.label.ifBlank {
                string(VehicleSettingsText.csd_unnamed_action, index + 1)
            } else string(buttonLabel(action))
        }.toMap())
    }
    return spec
}

private fun buttonLabel(action: CouiVehicleSettingPolicy.ButtonAction): Int = when (action.functionCode) {
    "NO_OPERATION" -> VehicleSettingsText.cv_button_31
    "SAY_HELLO" -> VehicleSettingsText.cv_button_hello
    "TCS_SWITCH" -> VehicleSettingsText.cv_button_5
    "MEDIA_MUTE" -> VehicleSettingsText.cv_button_10
    "VEHICLE_SOUND_EFFECT_MUTE" -> VehicleSettingsText.cv_button_9
    "ENERGY_RECOVERY_ADJUST" -> VehicleSettingsText.cv_button_11
    "CUSHION_UNLOCK" -> VehicleSettingsText.cv_button_cushion_unlock
    "STEEP_SLOPE_DESCENT" -> VehicleSettingsText.cv_button_steep_slope_descent
    else -> legacyButtonLabel(action.value)
}

private fun legacyButtonLabel(value: Int): Int = when (value) {
    1 -> VehicleSettingsText.cv_button_1; 2 -> VehicleSettingsText.cv_button_2; 3 -> VehicleSettingsText.cv_button_3; 4 -> VehicleSettingsText.cv_button_4
    5 -> VehicleSettingsText.cv_button_5; 6 -> VehicleSettingsText.cv_button_6; 7 -> VehicleSettingsText.cv_button_7; 8 -> VehicleSettingsText.cv_button_8
    9 -> VehicleSettingsText.cv_button_9; 10 -> VehicleSettingsText.cv_button_10; 11 -> VehicleSettingsText.cv_button_11; 12 -> VehicleSettingsText.cv_button_12
    13 -> VehicleSettingsText.cv_button_13; 14 -> VehicleSettingsText.cv_button_14; 15 -> VehicleSettingsText.cv_button_15; 16 -> VehicleSettingsText.cv_button_16
    17 -> VehicleSettingsText.cv_button_17; 18 -> VehicleSettingsText.cv_button_18; 19 -> VehicleSettingsText.cv_button_19; 20 -> VehicleSettingsText.cv_button_20
    21 -> VehicleSettingsText.cv_button_21; 28 -> VehicleSettingsText.cv_button_28; 31 -> VehicleSettingsText.cv_button_31; else -> VehicleSettingsText.cv_button_6
}
}
