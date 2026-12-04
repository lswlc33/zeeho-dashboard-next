package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlinx.serialization.json.JsonObject
import kotlin.math.roundToLong

/** Only the Android resource format vocabulary used by settings; independent of JVM Locale. */
fun vehicleSettingsFormat(template: String, args: List<Any>): String {
    var sequential = 0
    return Regex("%(?:(\\d+)\\$)?(?:\\.(\\d+))?([sdf%])").replace(template) { match ->
        if (match.groupValues[3] == "%") "%" else {
            val index = match.groupValues[1].toIntOrNull()?.minus(1) ?: sequential++
            val value = args.getOrNull(index) ?: return@replace match.value
            when (match.groupValues[3]) {
                "d" -> (value as? Number)?.toLong()?.toString() ?: value.toString()
                "f" -> {
                    val digits = match.groupValues[2].toIntOrNull() ?: 6
                    val number = (value as? Number)?.toDouble()
                    if (number == null || !number.isFinite() || digits !in 0..6) value.toString() else {
                        var scale = 1L; repeat(digits) { scale *= 10 }
                        val scaled = (number * scale).roundToLong()
                        val absolute = kotlin.math.abs(scaled)
                        (if (scaled < 0) "-" else "") + (absolute / scale) +
                            if (digits == 0) "" else "." + (absolute % scale).toString().padStart(digits, '0')
                    }
                }
                else -> value.toString()
            }
        }
    }.replace("\\n", "\n")
}

fun vehicleSettingsInductiveGeneration(home: JsonObject?, settings: JsonObject?): Int {
    fun flag(value: Any?): Int = when (value) {
        is Boolean -> if (value) 1 else 0
        is Number -> when (value.toDouble()) { 1.0 -> 1; 0.0 -> 0; else -> -1 }
        is String -> when (value.trim().lowercase()) { "1", "true" -> 1; "0", "false" -> 0; else -> -1 }
        else -> -1
    }
    fun merged(a: JsonObject?, b: JsonObject?, key: String): Int {
        val left = flag(a?.opt(key)); val right = flag(b?.opt(key))
        if (left == 1 || right == 1) return 1
        if (a?.has(key) == true && left == -1 || b?.has(key) == true && right == -1) return -1
        return if (left == 0 || right == 0) 0 else -1
    }
    val v3 = merged(home, settings, "inductiveUnlocking3Flag")
    val v2 = merged(home, settings, "inductiveUnlocking2")
    val v1 = merged(home, settings, "inductiveUnlocking")
    val hmi = merged(home?.optJSONObject("bleStatusVO"), settings?.optJSONObject("bleStatusVO"), "hmiBleMacEnable")
    return if (v3 == 1 && hmi == 1) 3 else if (v2 == 1) 2 else if (v1 == 1) 1 else if (v3 == 0 && v2 == 0 && v1 == 0) 0 else -1
}

fun vehicleSettingsConfirmation(write: PendingVehicleWrite, values: JsonObject?, text: (Int, List<Any>) -> String): String {
    fun string(key: Int, vararg args: Any) = text(key, args.toList())
    val spec = write.setting
    val linked = CouiVehicleSettingActions.confirmationFields(spec)
    val notes = CouiVehicleSettingResolver.vehicleNotes(spec, values)
    return string(if (spec.noState) VehicleSettingsText.cvp_phone_confirm else VehicleSettingsText.cv_confirm_body,
        write.vin, string(spec.title),
        if (spec.noState || write.before.isBlank()) string(VehicleSettingsText.cv_not_available) else settingValueLabel(spec, write.before, text),
        settingValueLabel(spec, write.value, text)) +
        (if (spec.bodyKind == "button_test") "\n\n" + string(VehicleSettingsText.cvp_button_test_warning) else "") +
        (if (linked.isEmpty()) "" else "\n\n" + string(VehicleSettingsText.cv_side_effects, linked.joinToString("、") { string(it) })) +
        (if (notes.isEmpty()) "" else "\n\n" + notes.joinToString("\n"))
}
