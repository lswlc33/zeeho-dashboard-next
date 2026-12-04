package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlinx.serialization.json.*

/** JSON primitives retain their type: booleans must never become speed measurements. */
fun JsonObject.opt(key: String): Any? = get(key).settingPrimitive()
fun vehicleSettingsValue(value: JsonElement): Any? = value.settingPrimitive()
private fun JsonElement?.settingPrimitive(): Any? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: doubleOrNull
    else -> this
}
fun JsonObject.optString(key: String, fallback: String = ""): String = when (val value = get(key)) {
    null, JsonNull -> fallback
    is JsonPrimitive -> value.content
    else -> value.toString()
}
fun JsonObject.optJSONObject(key: String): JsonObject? = get(key) as? JsonObject
fun JsonObject.optJSONArray(key: String): JsonArray? = get(key) as? JsonArray
fun JsonObject.has(key: String): Boolean = containsKey(key)
fun JsonObject.isNull(key: String): Boolean = get(key) == null || get(key) == JsonNull
fun JsonArray.length(): Int = size
fun JsonArray.optJSONObject(index: Int): JsonObject? = getOrNull(index) as? JsonObject
fun JsonArray.couiObjects(): List<JsonObject> = mapNotNull { it as? JsonObject }
fun vehicleSettingsJson(fields: Map<String, Any?>): JsonObject = JsonObject(fields.mapValues { (_, value) ->
    when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }
})

fun JsonObject?.vehicleSettingValue(key: String): String {
    var value: JsonElement? = this
    for (part in key.split('.')) value = (value as? JsonObject)?.get(part)
    return when (value) {
        null, JsonNull -> ""
        is JsonPrimitive -> if (value.isString) value.content.takeUnless { it == "null" }.orEmpty()
            else value.booleanOrNull?.let { if (it) "1" else "0" } ?: value.content.removeSuffix(".0")
        else -> ""
    }
}
fun couiBatteryNativeNumber(battery: JsonObject?, key: String): Double? {
    fun number(value: Any?): Double? = when (value) {
        is Number -> value.toDouble().takeIf { it.isFinite() }
        is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
    return number(battery?.opt(key)) ?: battery?.optJSONArray("batteryInfoList")?.optJSONObject(0)?.let { number(it.opt(key)) }
}
fun couiBatteryNativeTempC(battery: JsonObject?): Double? = couiBatteryNativeNumber(battery, "batteryTemp")?.takeIf { it != 0.0 && it in -50.0..150.0 }
fun couiBatteryNativeSoh(battery: JsonObject?): Double? = couiBatteryNativeNumber(battery, "soh")?.takeIf { it > 0.0 && it <= 100.0 }
