package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 自定义驾驶模式与各模式极速的纯离线策略与协议模型（KMP 共享层）。
 */
public object CustomDriveModePolicy {
    public enum class DrivingModeCode(
        public val wire: String,
        public val speedField: String?,
        public val rideModel: String?,
        public val itemCode: String,
        public val toggleable: Boolean,
        public val custom: Boolean,
    ) {
        ASSIST("ASSIST", null, null, "ASSIST_MODE", toggleable = false, custom = false),
        ECO("ECO", "ecoMaxSpeed", "eco", "ECO_ECONOMIC_MODE", toggleable = true, custom = false),
        STREET("STREET", "streetMaxSpeed", "street", "STREET_STREET_MODE", toggleable = true, custom = false),
        SPORT("SPORT", "sportMaxSpeed", "sport", "SPORT_SPORT_MODE", toggleable = true, custom = false),
        CUSTOM_M1("CUSTOM_M1", null, null, "CUSTOM_DRIVING_MODE", toggleable = true, custom = true),
        CUSTOM_M2("CUSTOM_M2", null, null, "CUSTOM_DRIVING_MODE", toggleable = true, custom = true);

        public companion object {
            public fun fromWire(value: String?): DrivingModeCode? =
                entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) }
        }
    }

    public data class PowerCurvePoint(public val throttle: Int, public val output: Int)

    public data class SpeedRange(public val min: Int, public val max: Int) {
        public fun clamp(speed: Int): Int = speed.coerceIn(min, max)
    }

    public data class CustomDriveModeParam(
        public val modeName: String,
        public val energyRecLevel: Int,
        public val powerCurve: List<PowerCurvePoint>,
        public val maxSpeed: Int,
        public val maxSpeedPercent: Int? = null,
        public val throttleSen: Int = 3,
        public val eleBrake: Int = 1,
        public val tcs: Int? = null,
        public val eleTcs: Int = 1,
        public val abs: Int? = null,
        public val isSetParam: Int = 1,
    ) {
        public val canToggle: Boolean get() = maxSpeedPercent != null && tcs != null && abs != null
    }

    public data class DrivingModeItem(
        public val id: String?,
        public val mode: DrivingModeCode,
        public val enabled: Boolean,
        public val param: CustomDriveModeParam?,
        public val switchReported: Boolean = false,
    ) {
        public val canToggle: Boolean get() = mode.toggleable && switchReported && (!mode.custom || param?.canToggle == true)
    }

    public enum class CapabilityState { True, False, Unknown }

    public data class Capabilities(
        public val supportsDrivingModeSetting: Boolean = false,
        public val supportedModes: Set<DrivingModeCode> = emptySet(),
        public val customFeatures: Set<String> = emptySet(),
        public val customSpeedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE,
        public val modeSpeedRanges: Map<DrivingModeCode, SpeedRange> = emptyMap(),
        public val customFeatureEvidence: Boolean = false,
    ) {
        public fun supportsCustomFeature(code: String): Boolean = customFeatureEvidence && code in customFeatures
        public fun speedEditorRange(mode: DrivingModeCode, current: Int): SpeedRange {
            modeSpeedRanges[mode]?.let { return it }
            val defaults = DEFAULT_MODE_SPEED_RANGES.getValue(mode)
            if (current !in 5..200) return defaults
            return SpeedRange(minOf(defaults.min, current), maxOf(defaults.max, current))
        }
    }

    public enum class ToggleDecision { ALLOWED, ASSIST_LOCKED, MIN_ONE_REQUIRED, MAX_FIVE_REACHED }

    public const val FEATURE_ENERGY_RECOVERY: String = "ENERGY_RECOVERY"
    public const val FEATURE_POWER_CURVE: String = "POWER_CURVE"
    public const val FEATURE_THROTTLE_SENSITIVITY: String = "THROTTLE_SENSITIVITY"
    public const val FEATURE_ELECTRONIC_BRAKE: String = "ELECTRONIC_BRAKE"
    public const val FEATURE_E_TCS: String = "E_TCS_TRACTION_CONTROL_SYSTEM"
    public const val FEATURE_EXTREME_SPEED: String = "EXTREME_SPEED_SETTING_BY_SPEED"

    public val DEFAULT_CUSTOM_FEATURES: Set<String> = setOf(
        FEATURE_ENERGY_RECOVERY,
        FEATURE_POWER_CURVE,
        FEATURE_THROTTLE_SENSITIVITY,
        FEATURE_ELECTRONIC_BRAKE,
        FEATURE_E_TCS,
        FEATURE_EXTREME_SPEED,
    )

    public val DEFAULT_CUSTOM_SPEED_RANGE: SpeedRange = SpeedRange(15, 60)

    public val DEFAULT_MODE_SPEED_RANGES: Map<DrivingModeCode, SpeedRange> = mapOf(
        DrivingModeCode.ECO to SpeedRange(15, 38),
        DrivingModeCode.STREET to SpeedRange(35, 50),
        DrivingModeCode.SPORT to SpeedRange(40, 60),
    )

    public val THROTTLE_SENSITIVITY_VALUES: List<Int> = listOf(1, 3, 5)
    public const val SPEED_UNLIMITED_WIRE: Int = 999
    public const val MIN_ENABLED_TOGGLEABLE_MODES: Int = 1
    public const val MAX_ENABLED_TOGGLEABLE_MODES: Int = 5

    public fun defaultLinearCurve(): List<PowerCurvePoint> =
        (1..10).map { PowerCurvePoint(throttle = it, output = it * 10) }

    public fun normalizedCurve(points: List<PowerCurvePoint>?): List<PowerCurvePoint> {
        if (points.isNullOrEmpty()) return defaultLinearCurve()
        val byThrottle = points.associateBy { it.throttle }
        return (1..10).map { t ->
            PowerCurvePoint(t, (byThrottle[t]?.output ?: (t * 10)).coerceIn(0, 100))
        }
    }

    public fun updatePowerCurvePoint(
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

    public fun evaluateToggle(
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

    public fun parseCapabilities(itemsPayload: JsonElement?): Capabilities {
        val array = when (itemsPayload) {
            is JsonArray -> itemsPayload
            is JsonObject -> (itemsPayload["vehicleTypeDetailFunctionVOList"] as? JsonArray)
                ?: (itemsPayload["data"] as? JsonArray)
            else -> null
        } ?: return Capabilities()

        val byCode = LinkedHashMap<String, List<JsonObject>>()
        for (el in array) {
            val row = el as? JsonObject ?: continue
            val code = row.str("functionCode").trim().uppercase()
            if (code.isNotEmpty()) byCode[code] = byCode[code].orEmpty() + row
        }

        fun state(value: JsonElement?): CapabilityState = when (value) {
            is JsonPrimitive -> when (value.content.trim().lowercase()) {
                "true", "1" -> CapabilityState.True
                "false", "0" -> CapabilityState.False
                else -> CapabilityState.Unknown
            }
            else -> CapabilityState.Unknown
        }
        fun merged(rows: List<JsonObject>, key: String): CapabilityState {
            val states = rows.map { state(it[key]) }
            return when {
                CapabilityState.False in states -> CapabilityState.False
                CapabilityState.True in states -> CapabilityState.True
                else -> CapabilityState.Unknown
            }
        }
        fun supported(code: String): Boolean = byCode[code]?.let { rows ->
            merged(rows, "isSupport") == CapabilityState.True &&
                merged(rows, "isSupportSetting") == CapabilityState.True
        } == true

        val supportsDrivingModeSetting = supported("DRIVING_MODE_SETTING")
        val supportsCustomDrivingMode = supported("CUSTOM_DRIVING_MODE")

        val modes = LinkedHashSet<DrivingModeCode>()
        if (supported("ASSIST_MODE")) modes += DrivingModeCode.ASSIST
        if (supported("ECO_ECONOMIC_MODE")) modes += DrivingModeCode.ECO
        if (supported("STREET_STREET_MODE")) modes += DrivingModeCode.STREET
        if (supported("SPORT_SPORT_MODE")) modes += DrivingModeCode.SPORT
        if (supportsCustomDrivingMode) {
            modes += DrivingModeCode.CUSTOM_M1
            modes += DrivingModeCode.CUSTOM_M2
        }

        var customSpeedRange = DEFAULT_CUSTOM_SPEED_RANGE
        val customFeatures = LinkedHashSet<String>()
        val customConfig = byCode["CUSTOM_DRIVING_MODE"]?.firstNotNullOfOrNull { it["functionConfig"] as? JsonArray }
        customConfig?.forEach { el ->
            val item = el as? JsonObject ?: return@forEach
            val fc = item.str("functionCode").trim()
            if (fc.isNotEmpty()) customFeatures += fc
            if (fc == FEATURE_EXTREME_SPEED) {
                val cfg = item["config"] as? JsonObject
                val min = cfg?.str("minSpeed")?.toIntOrNull()
                val max = cfg?.str("maxSpeed")?.toIntOrNull()
                if (min != null && max != null && min in 5..max && max <= 200) {
                    customSpeedRange = SpeedRange(min, max)
                }
            }
        }

        val modeSpeedRanges = LinkedHashMap<DrivingModeCode, SpeedRange>()
        val speedNode = byCode["CUSTOMIZE_MAX_SPEED"]?.firstOrNull() ?: byCode["CUSTOMIZE_MAXIMUM_SPEED"]?.firstOrNull()
        (speedNode?.get("functionConfig") as? JsonArray)?.forEach { el ->
            val item = el as? JsonObject ?: return@forEach
            val dm = DrivingModeCode.fromWire(item.str("driveMode")) ?: return@forEach
            val min = item.str("minSpeed").toIntOrNull()
            val max = item.str("maxSpeed").toIntOrNull()
            if (min != null && max != null && min in 5..max && max <= 200) {
                modeSpeedRanges[dm] = SpeedRange(min, max)
            }
        }

        return Capabilities(
            supportsDrivingModeSetting = supportsDrivingModeSetting,
            supportedModes = modes,
            customFeatures = customFeatures,
            customSpeedRange = customSpeedRange,
            modeSpeedRanges = modeSpeedRanges,
            customFeatureEvidence = customConfig != null,
        )
    }

    public fun parseModes(dataPayload: JsonElement?): List<DrivingModeItem> {
        val array = dataPayload as? JsonArray ?: return emptyList()
        val parsed = ArrayList<DrivingModeItem>(array.size)
        for (el in array) {
            val row = el as? JsonObject ?: continue
            val mode = DrivingModeCode.fromWire(row.str("drivingMode")) ?: continue
            val sw = row.int("drivingModeSwitch", -1)
            val paramObj = row["appCustomDrivingModeParamVO"] as? JsonObject
            val param = if (mode.custom && paramObj != null) parseCustomParam(paramObj) else null
            parsed += DrivingModeItem(
                id = row.str("id").takeIf { it.isNotBlank() && it != "null" },
                mode = mode,
                enabled = mode == DrivingModeCode.ASSIST || sw == 1,
                switchReported = sw in 0..1,
                param = param,
            )
        }
        val order = DrivingModeCode.entries.withIndex().associate { it.value to it.index }
        return parsed.sortedBy { order[it.mode] ?: Int.MAX_VALUE }
    }

    /** Missing modes remain visible, but only reported fields may authorize a write. */
    public fun displayModes(reported: List<DrivingModeItem>): List<DrivingModeItem> {
        val byCode = reported.associateBy { it.mode }
        return DrivingModeCode.entries.filter { it.toggleable }.map { code ->
            byCode[code] ?: DrivingModeItem(id = null, mode = code, enabled = false, param = null)
        }
    }

    private fun parseCustomParam(obj: JsonObject): CustomDriveModeParam? {
        if (!validParamBo(obj)) return null
        return CustomDriveModeParam(
            modeName = obj.str("modeName").trim(),
            energyRecLevel = obj.getValue("energyRecLevel").jsonPrimitive.int,
            powerCurve = obj.getValue("powerCurve").jsonArray.map { point ->
                val p = point.jsonObject
                PowerCurvePoint(p.getValue("throttle").jsonPrimitive.int, p.getValue("output").jsonPrimitive.int)
            },
            maxSpeed = obj.getValue("maxSpeed").jsonPrimitive.int,
            maxSpeedPercent = obj.exactInt("maxSpeedPercent")?.takeIf { it in 0..100 },
            throttleSen = obj.getValue("throttleSen").jsonPrimitive.int,
            eleBrake = obj.getValue("eleBrake").jsonPrimitive.int,
            tcs = obj.exactInt("tcs")?.takeIf { it in 0..1 },
            eleTcs = obj.getValue("eleTcs").jsonPrimitive.int,
            abs = obj.exactInt("abs")?.takeIf { it in 0..1 },
            isSetParam = obj.int("isSetParam", 0),
        )
    }

    public fun parseModeSpeeds(info: JsonObject?): Map<DrivingModeCode, Int?> {
        if (info == null) return emptyMap()
        val result = LinkedHashMap<DrivingModeCode, Int?>()
        for (mode in listOf(DrivingModeCode.ECO, DrivingModeCode.STREET, DrivingModeCode.SPORT)) {
            val key = mode.speedField ?: continue
            val prim = info[key] as? JsonPrimitive
            val speed = prim?.intOrNull ?: prim?.content?.trim()?.toIntOrNull()
            result[mode] = speed?.takeIf { it in 0..999 }
        }
        return result
    }

    public fun enableBody(
        vin: String,
        item: DrivingModeItem,
        targetEnabled: Boolean,
        speedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE,
    ): JsonObject = buildJsonObject {
        require(item.canToggle)
        if (item.mode.custom) {
            val p = requireNotNull(item.param)
            put("appCustomDrivingModeParamBO", buildParamJson(p, speedRange, includeExtended = true))
        } else {
            put("appCustomDrivingModeParamBO", JsonNull)
        }
        put("drivingMode", item.mode.wire)
        put("drivingModeSwitch", if (targetEnabled) 1 else 0)
        put("vin", vin)
    }

    public fun settingBody(
        vin: String,
        item: DrivingModeItem,
        editedParam: CustomDriveModeParam,
        speedRange: SpeedRange = DEFAULT_CUSTOM_SPEED_RANGE,
    ): JsonObject = buildJsonObject {
        require(item.mode.custom && item.param != null)
        put("appCustomDrivingModeParamBO", buildParamJson(editedParam, speedRange, includeExtended = false))
        put("drivingMode", item.mode.wire)
        if (item.switchReported) put("drivingModeSwitch", if (item.enabled) 1 else 0)
        put("vin", vin)
    }

    internal fun validSpeedPropertyBody(body: JsonObject, vin: String, info: JsonObject, items: JsonArray?): Boolean {
        val raw = (body["commondParam"] as? JsonPrimitive)?.content ?: return false
        val parameter = try {
            kotlinx.serialization.json.Json.parseToJsonElement(raw) as? JsonObject
        } catch (_: IllegalArgumentException) {
            return false
        }
        val target = (parameter?.get("speed") as? JsonPrimitive)?.intOrNull ?: return false
        val capabilities = parseCapabilities(items)
        return parseModeSpeeds(info).any { (mode, current) ->
            if (current == null || body != speedPropertyBody(vin, mode, target)) return@any false
            val range = capabilities.speedEditorRange(mode, current)
            target in range.min..range.max || (mode == DrivingModeCode.SPORT && target == SPEED_UNLIMITED_WIRE)
        }
    }

    public fun speedPropertyBody(vin: String, mode: DrivingModeCode, targetSpeed: Int): JsonObject {
        val rideModel = requireNotNull(mode.rideModel)
        val paramStr = "{\"rideModel\":\"$rideModel\",\"speed\":$targetSpeed}"
        return buildJsonObject {
            put("commond", "63")
            put("commondParam", paramStr)
            put("relatedFunctions", JsonNull)
            put("vcu", vin)
            put("version", "v2")
        }
    }

    private fun buildParamJson(
        param: CustomDriveModeParam,
        speedRange: SpeedRange,
        includeExtended: Boolean,
    ): JsonObject = buildJsonObject {
        require(param.maxSpeed in speedRange.min..speedRange.max)
        if (includeExtended) put("abs", requireNotNull(param.abs).coerceIn(0, 1))
        put("eleBrake", param.eleBrake.coerceIn(0, 1))
        put("eleTcs", param.eleTcs.coerceIn(0, 1))
        put("energyRecLevel", param.energyRecLevel.coerceIn(0, 4))
        put("maxSpeed", param.maxSpeed)
        if (includeExtended) put("maxSpeedPercent", requireNotNull(param.maxSpeedPercent).coerceIn(0, 100))
        put("modeName", param.modeName.trim().take(16))
        put("powerCurve", buildJsonArray {
            for (pt in param.powerCurve) {
                add(buildJsonObject {
                    put("output", pt.output)
                    put("throttle", pt.throttle)
                })
            }
        })
        if (includeExtended) put("tcs", requireNotNull(param.tcs).coerceIn(0, 1))
        put("throttleSen", param.throttleSen)
    }

    public fun validEnableBody(body: JsonObject, vin: String): Boolean {
        if (body.str("vin") != vin) return false
        val mode = DrivingModeCode.fromWire(body.str("drivingMode")) ?: return false
        if (!mode.toggleable) return false
        val sw = body.exactInt("drivingModeSwitch") ?: return false
        if (sw !in 0..1) return false
        val bo = body["appCustomDrivingModeParamBO"]
        return if (mode.custom) bo is JsonObject && validParamBo(bo) else bo == null || bo is JsonNull
    }

    public fun validSettingBody(body: JsonObject, vin: String): Boolean {
        if (body.str("vin") != vin) return false
        val mode = DrivingModeCode.fromWire(body.str("drivingMode")) ?: return false
        if (!mode.custom) return false
        if ("drivingModeSwitch" in body) {
            val sw = body.exactInt("drivingModeSwitch") ?: return false
            if (sw !in 0..1) return false
        }
        val bo = body["appCustomDrivingModeParamBO"] as? JsonObject ?: return false
        return validParamBo(bo)
    }

    private fun validParamBo(bo: JsonObject): Boolean {
        val name = (bo["modeName"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return false
        if (name.isEmpty() || name.length > 16) return false
        if ((bo.exactInt("energyRecLevel") ?: return false) !in 0..4) return false
        if ((bo.exactInt("maxSpeed") ?: return false) !in 5..200) return false
        if ((bo.exactInt("throttleSen") ?: return false) !in THROTTLE_SENSITIVITY_VALUES) return false
        if ((bo.exactInt("eleBrake") ?: return false) !in 0..1) return false
        if ((bo.exactInt("eleTcs") ?: return false) !in 0..1) return false
        val curve = bo["powerCurve"] as? JsonArray ?: return false
        if (curve.size != 10) return false
        for (i in 0 until 10) {
            val pt = curve[i] as? JsonObject ?: return false
            if (pt.exactInt("throttle") != i + 1) return false
            if ((pt.exactInt("output") ?: return false) !in 0..100) return false
        }
        return true
    }

    public fun sampleModes(): List<DrivingModeItem> = listOf(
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

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty()

    private fun JsonObject.int(key: String, fallback: Int): Int =
        (this[key] as? JsonPrimitive)?.intOrNull ?: fallback

    private fun JsonObject.exactInt(key: String): Int? {
        val p = this[key] as? JsonPrimitive ?: return null
        if (p.isString) return null
        val i = p.intOrNull ?: return null
        val d = p.doubleOrNull ?: return null
        return if (d == i.toDouble()) i else null
    }
}
