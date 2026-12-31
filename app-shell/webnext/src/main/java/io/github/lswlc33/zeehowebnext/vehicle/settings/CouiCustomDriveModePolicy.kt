package io.github.lswlc33.zeehowebnext.vehicle.settings

import org.json.JSONArray
import org.json.JSONObject

/**
 * 自定义驾驶模式与各模式极速的纯离线策略与协议模型。
 * 不依赖 Android、账号存储或网络，供 Service、UI、Repository 校验与离线契约测试共享。
 */
object CouiCustomDriveModePolicy {
    enum class DrivingModeCode(
        val wire: String,
        val speedField: String?,
        val rideModel: String?,
        val itemCode: String,
        val toggleable: Boolean,
        val custom: Boolean,
    ) {
        ASSIST("ASSIST", null, null, "ASSIST_MODE", toggleable = false, custom = false),
        ECO("ECO", "ecoMaxSpeed", "eco", "ECO_ECONOMIC_MODE", toggleable = true, custom = false),
        STREET("STREET", "streetMaxSpeed", "street", "STREET_STREET_MODE", toggleable = true, custom = false),
        SPORT("SPORT", "sportMaxSpeed", "sport", "SPORT_SPORT_MODE", toggleable = true, custom = false),
        CUSTOM_M1("CUSTOM_M1", null, null, "CUSTOM_DRIVING_MODE", toggleable = true, custom = true),
        CUSTOM_M2("CUSTOM_M2", null, null, "CUSTOM_DRIVING_MODE", toggleable = true, custom = true);

        companion object {
            fun fromWire(value: String?): DrivingModeCode? =
                entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) }
        }
    }

    data class PowerCurvePoint(val throttle: Int, val output: Int)

    data class SpeedRange(val min: Int, val max: Int) {
        fun clamp(speed: Int): Int = speed.coerceIn(min, max)
    }

    data class CustomDriveModeParam(
        val modeName: String,
        val energyRecLevel: Int,
        val powerCurve: List<PowerCurvePoint>,
        val maxSpeed: Int,
        val maxSpeedPercent: Int = 100,
        val throttleSen: Int = 3,
        val eleBrake: Int = 1,
        val tcs: Int = 1,
        val eleTcs: Int = 1,
        val abs: Int = 1,
        val isSetParam: Int = 1,
    ) {
        fun effectiveMaxSpeed(range: SpeedRange): Int =
            if (maxSpeed in range.min..range.max) maxSpeed else range.max
    }

    data class DrivingModeItem(
        val id: String?,
        val mode: DrivingModeCode,
        val enabled: Boolean,
        val param: CustomDriveModeParam?,
    )

    data class Capabilities(
        val hasItemsEvidence: Boolean = false,
        val supportsDrivingModeSetting: Boolean = false,
        val supportsCustomDrivingMode: Boolean = false,
        val supportsCustomizeMaxSpeed: Boolean = false,
        val supportedModes: Set<DrivingModeCode> = emptySet(),
        val customFeatures: Set<String> = DEFAULT_CUSTOM_FEATURES,
        val customSpeedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE,
        val modeSpeedRanges: Map<DrivingModeCode, SpeedRange> = DEFAULT_MODE_SPEED_RANGES,
    ) {
        val supportsAny: Boolean
            get() = supportsDrivingModeSetting || supportsCustomDrivingMode || supportsCustomizeMaxSpeed

        fun supportsCustomFeature(code: String): Boolean =
            customFeatures.isEmpty() || code in customFeatures
    }

    const val FEATURE_ENERGY_RECOVERY = "ENERGY_RECOVERY"
    const val FEATURE_POWER_CURVE = "POWER_CURVE"
    const val FEATURE_THROTTLE_SENSITIVITY = "THROTTLE_SENSITIVITY"
    const val FEATURE_ELECTRONIC_BRAKE = "ELECTRONIC_BRAKE"
    const val FEATURE_E_TCS = "E_TCS_TRACTION_CONTROL_SYSTEM"
    const val FEATURE_EXTREME_SPEED = "EXTREME_SPEED_SETTING_BY_SPEED"

    val DEFAULT_CUSTOM_FEATURES: Set<String> = setOf(
        FEATURE_ENERGY_RECOVERY,
        FEATURE_POWER_CURVE,
        FEATURE_THROTTLE_SENSITIVITY,
        FEATURE_ELECTRONIC_BRAKE,
        FEATURE_E_TCS,
        FEATURE_EXTREME_SPEED,
    )

    val DEFAULT_CUSTOM_SPEED_RANGE = SpeedRange(15, 60)

    val DEFAULT_MODE_SPEED_RANGES: Map<DrivingModeCode, SpeedRange> = mapOf(
        DrivingModeCode.ECO to SpeedRange(15, 38),
        DrivingModeCode.STREET to SpeedRange(35, 50),
        DrivingModeCode.SPORT to SpeedRange(40, 60),
    )

    val THROTTLE_SENSITIVITY_VALUES = listOf(1, 3, 5)
    val ENERGY_RECOVERY_LEVELS = 0..4
    const val SPEED_UNLIMITED_WIRE = 999
    const val MIN_ENABLED_TOGGLEABLE_MODES = 1
    const val MAX_ENABLED_TOGGLEABLE_MODES = 5

    fun defaultLinearCurve(): List<PowerCurvePoint> =
        (1..10).map { PowerCurvePoint(throttle = it, output = it * 10) }

    fun defaultCustomParam(mode: DrivingModeCode, speedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE): CustomDriveModeParam =
        CustomDriveModeParam(
            modeName = if (mode == DrivingModeCode.CUSTOM_M1) "M1" else "M2",
            energyRecLevel = 2,
            powerCurve = defaultLinearCurve(),
            maxSpeed = speedRange.max,
            maxSpeedPercent = 100,
            throttleSen = 3,
            eleBrake = 1,
            tcs = 1,
            eleTcs = 1,
            abs = 1,
            isSetParam = 0,
        )

    /** 拖拽第 index 个点（0..9）时，量化到 0..100（步进 10）并自动维持单调非递减曲线。 */
    fun updatePowerCurvePoint(
        points: List<PowerCurvePoint>,
        index: Int,
        rawOutput: Int,
        step: Int = 10,
    ): List<PowerCurvePoint> {
        val base = normalizedCurve(points).toMutableList()
        if (index !in base.indices) return base
        val snapped = (((rawOutput.coerceIn(0, 100) + step / 2) / step) * step).coerceIn(0, 100)
        base[index] = base[index].copy(output = snapped)
        for (i in 0 until index) {
            if (base[i].output > snapped) base[i] = base[i].copy(output = snapped)
        }
        for (i in (index + 1) until base.size) {
            if (base[i].output < snapped) base[i] = base[i].copy(output = snapped)
        }
        return base
    }

    fun normalizedCurve(points: List<PowerCurvePoint>?): List<PowerCurvePoint> {
        if (points.isNullOrEmpty()) return defaultLinearCurve()
        val byThrottle = points.associateBy { it.throttle }
        return (1..10).map { t ->
            val v = byThrottle[t]?.output ?: (t * 10)
            PowerCurvePoint(t, v.coerceIn(0, 100))
        }
    }

    /** 校验模式开关是否允许变更；助力模式不可关闭，可开关模式最少开启 1 个、最多开启 5 个。 */
    enum class ToggleDecision { ALLOWED, ASSIST_LOCKED, MIN_ONE_REQUIRED, MAX_FIVE_REACHED }

    fun evaluateToggle(
        items: List<DrivingModeItem>,
        targetMode: DrivingModeCode,
        targetEnabled: Boolean,
    ): ToggleDecision {
        if (!targetMode.toggleable) return ToggleDecision.ASSIST_LOCKED
        val currentEnabledCount = items.count { it.mode.toggleable && it.enabled }
        val currentlyEnabled = items.firstOrNull { it.mode == targetMode }?.enabled ?: false
        if (currentlyEnabled == targetEnabled) return ToggleDecision.ALLOWED
        if (!targetEnabled && currentEnabledCount <= MIN_ENABLED_TOGGLEABLE_MODES) {
            return ToggleDecision.MIN_ONE_REQUIRED
        }
        if (targetEnabled && currentEnabledCount >= MAX_ENABLED_TOGGLEABLE_MODES) {
            return ToggleDecision.MAX_FIVE_REACHED
        }
        return ToggleDecision.ALLOWED
    }

    fun parseCapabilities(itemsPayload: Any?): Capabilities {
        val array = when (itemsPayload) {
            is JSONArray -> itemsPayload
            is JSONObject -> itemsPayload.optJSONArray("vehicleTypeDetailFunctionVOList")
                ?: itemsPayload.optJSONArray("data")
            else -> null
        } ?: return Capabilities(hasItemsEvidence = false)

        val byCode = LinkedHashMap<String, JSONObject>()
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val code = row.optString("functionCode").trim()
            if (code.isNotEmpty()) byCode[code] = row
        }

        fun supported(code: String): Boolean {
            val row = byCode[code] ?: return false
            val sup = row.opt("isSupport")
            val supSet = row.opt("isSupportSetting")
            val okSup = sup == true || sup == 1 || sup.toString().equals("true", true)
            val okSet = supSet == null || supSet == JSONObject.NULL || supSet == true || supSet == 1 || supSet.toString().equals("true", true)
            return okSup && okSet
        }

        val supportsDrivingModeSetting = supported("DRIVING_MODE_SETTING")
        val supportsCustomDrivingMode = supported("CUSTOM_DRIVING_MODE")
        val supportsCustomizeMaxSpeed = supported("CUSTOMIZE_MAX_SPEED") || supported("CUSTOMIZE_MAXIMUM_SPEED")

        val modes = LinkedHashSet<DrivingModeCode>()
        if (supported("ASSIST_MODE")) modes += DrivingModeCode.ASSIST
        if (supported("ECO_ECONOMIC_MODE")) modes += DrivingModeCode.ECO
        if (supported("STREET_STREET_MODE")) modes += DrivingModeCode.STREET
        if (supported("SPORT_SPORT_MODE")) modes += DrivingModeCode.SPORT
        if (supportsCustomDrivingMode) {
            modes += DrivingModeCode.CUSTOM_M1
            modes += DrivingModeCode.CUSTOM_M2
        }

        val customFeatures = LinkedHashSet<String>()
        var customSpeedRange = DEFAULT_CUSTOM_SPEED_RANGE
        byCode["CUSTOM_DRIVING_MODE"]?.optJSONArray("functionConfig")?.let { cfg ->
            for (i in 0 until cfg.length()) {
                val item = cfg.optJSONObject(i) ?: continue
                val fc = item.optString("functionCode").trim()
                if (fc.isNotEmpty()) customFeatures += fc
                if (fc == FEATURE_EXTREME_SPEED) {
                    val speedCfg = item.optJSONObject("config")
                    val min = speedCfg?.optString("minSpeed")?.toIntOrNull()
                    val max = speedCfg?.optString("maxSpeed")?.toIntOrNull()
                    if (min != null && max != null && min in 5..max && max <= 200) {
                        customSpeedRange = SpeedRange(min, max)
                    }
                }
            }
        }

        val modeSpeedRanges = LinkedHashMap(DEFAULT_MODE_SPEED_RANGES)
        val speedNode = byCode["CUSTOMIZE_MAX_SPEED"] ?: byCode["CUSTOMIZE_MAXIMUM_SPEED"]
        speedNode?.optJSONArray("functionConfig")?.let { cfg ->
            for (i in 0 until cfg.length()) {
                val item = cfg.optJSONObject(i) ?: continue
                val dm = DrivingModeCode.fromWire(item.optString("driveMode")) ?: continue
                val min = item.optString("minSpeed").toIntOrNull()
                val max = item.optString("maxSpeed").toIntOrNull()
                if (min != null && max != null && min in 5..max && max <= 200) {
                    modeSpeedRanges[dm] = SpeedRange(min, max)
                }
            }
        }

        return Capabilities(
            hasItemsEvidence = true,
            supportsDrivingModeSetting = supportsDrivingModeSetting,
            supportsCustomDrivingMode = supportsCustomDrivingMode,
            supportsCustomizeMaxSpeed = supportsCustomizeMaxSpeed,
            supportedModes = modes,
            customFeatures = if (customFeatures.isEmpty()) DEFAULT_CUSTOM_FEATURES else customFeatures,
            customSpeedRange = customSpeedRange,
            modeSpeedRanges = modeSpeedRanges,
        )
    }

    fun parseModes(dataPayload: Any?, speedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE): List<DrivingModeItem> {
        val array = dataPayload as? JSONArray ?: return emptyList()
        val parsed = ArrayList<DrivingModeItem>(array.length())
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val mode = DrivingModeCode.fromWire(row.optString("drivingMode")) ?: continue
            val switchVal = row.optInt("drivingModeSwitch", if (mode == DrivingModeCode.ASSIST) 1 else 0)
            val paramObj = row.optJSONObject("appCustomDrivingModeParamVO")
            val param = if (mode.custom) {
                parseCustomParam(paramObj, mode, speedRange)
            } else null
            parsed += DrivingModeItem(
                id = row.optString("id").takeIf { it.isNotBlank() && it != "null" },
                mode = mode,
                enabled = if (mode == DrivingModeCode.ASSIST) true else switchVal == 1,
                param = param,
            )
        }
        val order = DrivingModeCode.entries.withIndex().associate { it.value to it.index }
        return parsed.sortedBy { order[it.mode] ?: Int.MAX_VALUE }
    }

    private fun parseCustomParam(
        obj: JSONObject?,
        mode: DrivingModeCode,
        speedRange: SpeedRange,
    ): CustomDriveModeParam {
        val fallback = defaultCustomParam(mode, speedRange)
        if (obj == null) return fallback
        val curveArray = obj.optJSONArray("powerCurve")
        val points = ArrayList<PowerCurvePoint>()
        if (curveArray != null) {
            for (i in 0 until curveArray.length()) {
                val p = curveArray.optJSONObject(i) ?: continue
                val t = p.optInt("throttle", -1)
                val o = p.optInt("output", -1)
                if (t in 1..10 && o in 0..100) {
                    points += PowerCurvePoint(t, o)
                }
            }
        }
        val rawSen = obj.optInt("throttleSen", fallback.throttleSen)
        val normalizedSen = if (rawSen in THROTTLE_SENSITIVITY_VALUES) rawSen else fallback.throttleSen
        return CustomDriveModeParam(
            modeName = obj.optString("modeName").trim().ifEmpty { fallback.modeName },
            energyRecLevel = obj.optInt("energyRecLevel", fallback.energyRecLevel).coerceIn(0, 4),
            powerCurve = normalizedCurve(points.takeIf { it.isNotEmpty() }),
            maxSpeed = obj.optInt("maxSpeed", fallback.maxSpeed),
            maxSpeedPercent = obj.optInt("maxSpeedPercent", fallback.maxSpeedPercent).coerceIn(0, 100),
            throttleSen = normalizedSen,
            eleBrake = obj.optInt("eleBrake", fallback.eleBrake).coerceIn(0, 1),
            tcs = obj.optInt("tcs", fallback.tcs).coerceIn(0, 1),
            eleTcs = obj.optInt("eleTcs", fallback.eleTcs).coerceIn(0, 1),
            abs = obj.optInt("abs", fallback.abs).coerceIn(0, 1),
            isSetParam = obj.optInt("isSetParam", 1).coerceIn(0, 1),
        )
    }

    /** 解析 vehicleSetInfo 中的 ECO / STREET / SPORT 当前极速值。 */
    fun parseModeSpeeds(info: JSONObject?): Map<DrivingModeCode, Int?> {
        if (info == null) return emptyMap()
        val result = LinkedHashMap<DrivingModeCode, Int?>()
        for (mode in listOf(DrivingModeCode.ECO, DrivingModeCode.STREET, DrivingModeCode.SPORT)) {
            val key = mode.speedField ?: continue
            val raw = info.opt(key)
            val parsed = when (raw) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull()
                else -> null
            }
            result[mode] = parsed
        }
        return result
    }

    fun enableBody(
        vin: String,
        item: DrivingModeItem,
        targetEnabled: Boolean,
        speedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE,
    ): JSONObject {
        val body = JSONObject()
            .put("drivingMode", item.mode.wire)
            .put("drivingModeSwitch", if (targetEnabled) 1 else 0)
            .put("vin", vin)
        if (item.mode.custom) {
            val p = item.param ?: defaultCustomParam(item.mode, speedRange)
            body.put("appCustomDrivingModeParamBO", buildParamJson(p, speedRange, includeExtended = true))
        } else {
            body.put("appCustomDrivingModeParamBO", JSONObject.NULL)
        }
        return body
    }

    fun settingBody(
        vin: String,
        item: DrivingModeItem,
        editedParam: CustomDriveModeParam,
        speedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE,
    ): JSONObject {
        return JSONObject()
            .put("appCustomDrivingModeParamBO", buildParamJson(editedParam, speedRange, includeExtended = false))
            .put("drivingMode", item.mode.wire)
            .put("drivingModeSwitch", if (item.enabled) 1 else 0)
            .put("vin", vin)
    }

    private fun buildParamJson(
        param: CustomDriveModeParam,
        speedRange: SpeedRange,
        includeExtended: Boolean,
    ): JSONObject {
        val curve = JSONArray()
        for (pt in normalizedCurve(param.powerCurve)) {
            curve.put(JSONObject().put("output", pt.output).put("throttle", pt.throttle))
        }
        val obj = JSONObject()
            .put("eleBrake", param.eleBrake.coerceIn(0, 1))
            .put("eleTcs", param.eleTcs.coerceIn(0, 1))
            .put("energyRecLevel", param.energyRecLevel.coerceIn(0, 4))
            .put("maxSpeed", param.effectiveMaxSpeed(speedRange))
            .put("modeName", param.modeName.trim().take(16).ifEmpty { "M1" })
            .put("powerCurve", curve)
            .put("throttleSen", if (param.throttleSen in THROTTLE_SENSITIVITY_VALUES) param.throttleSen else 3)
        if (includeExtended) {
            obj.put("abs", param.abs.coerceIn(0, 1))
            obj.put("maxSpeedPercent", param.maxSpeedPercent.coerceIn(0, 100))
            obj.put("tcs", param.tcs.coerceIn(0, 1))
        }
        return obj
    }

    /** 供 CouiRepository.validateBody 调用，确保写入字段与值域合法。 */
    fun validEnableBody(body: JSONObject, vin: String): Boolean {
        if (body.optString("vin") != vin) return false
        val mode = DrivingModeCode.fromWire(body.optString("drivingMode")) ?: return false
        if (!mode.toggleable) return false
        val sw = body.opt("drivingModeSwitch")
        if (sw !is Number || sw.toInt().toDouble() != sw.toDouble() || sw.toInt() !in 0..1) return false
        val bo = body.opt("appCustomDrivingModeParamBO")
        return if (mode.custom) {
            bo is JSONObject && validParamBo(bo)
        } else {
            bo == null || bo == JSONObject.NULL
        }
    }

    fun validSettingBody(body: JSONObject, vin: String): Boolean {
        if (body.optString("vin") != vin) return false
        val mode = DrivingModeCode.fromWire(body.optString("drivingMode")) ?: return false
        if (!mode.custom) return false
        val sw = body.opt("drivingModeSwitch")
        if (sw !is Number || sw.toInt().toDouble() != sw.toDouble() || sw.toInt() !in 0..1) return false
        val bo = body.optJSONObject("appCustomDrivingModeParamBO") ?: return false
        return validParamBo(bo)
    }

    private fun validParamBo(bo: JSONObject): Boolean {
        val name = bo.optString("modeName").trim()
        if (name.isEmpty() || name.length > 16) return false
        val energy = bo.opt("energyRecLevel")
        if (energy !is Number || energy.toInt() !in 0..4) return false
        val speed = bo.opt("maxSpeed")
        if (speed !is Number || speed.toInt() !in 5..200) return false
        val sen = bo.opt("throttleSen")
        if (sen !is Number || sen.toInt() !in THROTTLE_SENSITIVITY_VALUES) return false
        val eleBrake = bo.opt("eleBrake")
        if (eleBrake !is Number || eleBrake.toInt() !in 0..1) return false
        val eleTcs = bo.opt("eleTcs")
        if (eleTcs !is Number || eleTcs.toInt() !in 0..1) return false
        val curve = bo.optJSONArray("powerCurve") ?: return false
        if (curve.length() != 10) return false
        for (i in 0 until 10) {
            val pt = curve.optJSONObject(i) ?: return false
            val t = pt.optInt("throttle", -1)
            val o = pt.optInt("output", -1)
            if (t != i + 1 || o !in 0..100) return false
        }
        return true
    }

    /** 只读样例模式数据（用于无车/预览场景展示）。 */
    fun sampleModes(): List<DrivingModeItem> = listOf(
        DrivingModeItem(null, DrivingModeCode.ASSIST, true, null),
        DrivingModeItem(null, DrivingModeCode.ECO, true, null),
        DrivingModeItem(null, DrivingModeCode.STREET, true, null),
        DrivingModeItem(null, DrivingModeCode.SPORT, true, null),
        DrivingModeItem(
            null,
            DrivingModeCode.CUSTOM_M1,
            true,
            CustomDriveModeParam(
                modeName = "M1",
                energyRecLevel = 0,
                powerCurve = listOf(
                    PowerCurvePoint(1, 10), PowerCurvePoint(2, 20), PowerCurvePoint(3, 40),
                    PowerCurvePoint(4, 60), PowerCurvePoint(5, 80), PowerCurvePoint(6, 100),
                    PowerCurvePoint(7, 100), PowerCurvePoint(8, 100), PowerCurvePoint(9, 100),
                    PowerCurvePoint(10, 100),
                ),
                maxSpeed = 60,
                throttleSen = 1,
                eleBrake = 1,
                eleTcs = 1,
            ),
        ),
        DrivingModeItem(
            null,
            DrivingModeCode.CUSTOM_M2,
            false,
            CustomDriveModeParam(
                modeName = "M2",
                energyRecLevel = 2,
                powerCurve = defaultLinearCurve(),
                maxSpeed = 60,
                throttleSen = 3,
                eleBrake = 1,
                eleTcs = 1,
            ),
        ),
    )
}
