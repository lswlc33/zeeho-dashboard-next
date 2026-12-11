package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*
import kotlin.time.Instant

internal data class AppFeatureRequestSpec(val path: String, val query: Map<String, String>, val body: JsonObject?)

/** Resolve only registered templates. Credentials and VIN/UID always come from the captured Frame. */
internal fun appFeatureRequestSpec(
    endpoint: AppFeatureEndpoint, params: Map<String, String>, body: JsonObject?, state: AppState, now: Long,
): AppFeatureRequestSpec {
    if (params.size > 32 || params.any { (k,v) -> k.length !in 1..128 || v.length > 8192 || (k+v).any { it.code < 32 || it.code == 127 } })
        fail("FEATURE_PARAMS_INVALID")
    val vehicle = state.vehicle
    val account = if (endpoint.vehicle) state.accounts.firstOrNull { it.id == vehicle?.ownerAccountId } else state.account
    val vin = vehicle?.vin.orEmpty()
    val uid = account?.userid.orEmpty()
    val bound = mapOf("vin" to vin, "vinNo" to vin, "vcu" to vin, "uid" to uid, "userId" to uid, "userid" to uid)
    if (params.any { (k,v) -> k in bound && v.isNotEmpty() && v != bound[k] }) fail("FEATURE_IDENTITY_MISMATCH")
    val variables = Regex("[{]([A-Za-z_][A-Za-z0-9_]*)[}]")
    val used = variables.findAll(endpoint.path + endpoint.query.values.joinToString()).map { it.groupValues[1] }.toSet()
    val aliases = setOf("month", "month_dot", "month_dash", "date", "date_dash")
    if (params.keys.any { it !in endpoint.query.keys && it !in used && it !in aliases && it !in bound }) fail("FEATURE_PARAMS_INVALID")
    // Vendor calendar defaults use China Standard Time; screens may supply a selected date/month.
    val day = Instant.fromEpochMilliseconds(now + 8 * 60 * 60 * 1000L).toString().take(10)
    val values = params.toMutableMap()
    values.putAll(bound)
    values["month_dot"] = (params["month_dot"] ?: params["month"] ?: day.take(7)).replace('-', '.')
    values["month_dash"] = (params["month_dash"] ?: params["month"] ?: day.take(7)).replace('.', '-')
    values["date_dash"] = (params["date_dash"] ?: params["date"] ?: day).replace('.', '-')
    values["integralId"] = params["integralId"] ?: state.responses["integral_total"]?.takeIf { it.ok }?.obj()?.text("uuid").orEmpty()
    fun fill(template: String, path: Boolean): String = variables.replace(template) {
        val value = values[it.groupValues[1]]?.takeIf(String::isNotBlank) ?: fail("FEATURE_PARAM_REQUIRED")
        if (path && (value in setOf(".", "..") || !Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}").matches(value))) fail("FEATURE_PATH_INVALID")
        value
    }
    val query = linkedMapOf<String, String>()
    for ((key, template) in endpoint.query) {
        val value = when {
            key in bound -> bound.getValue(key)
            key == "month" && template in setOf("{month_dot}", "{month_dash}") -> fill(template, false)
            params.containsKey(key) -> params.getValue(key)
            else -> fill(template, false)
        }
        if (value.isNotEmpty()) query[key] = value
    }
    if (endpoint.id == "wallpaper_save") query["vinNo"] = vin
    if (body != null && !endpoint.write && !endpoint.readBody) fail("FEATURE_BODY_INVALID")
    if (endpoint.id == "signin_prize" && query["supplementDate"]?.let { !Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(it) } == true) fail("FEATURE_PARAMS_INVALID")
    val effectiveBody = if (endpoint.id == "signin" && body == null) JsonObject(emptyMap()) else body
    val safeBody = effectiveBody?.let { StrictJson.parse(it.toString(), 64 * 1024) as? JsonObject ?: fail("FEATURE_BODY_INVALID") }
    if (safeBody != null) {
        for ((key, value) in bound) if (key in safeBody) {
            val given = safeBody[key] as? JsonPrimitive ?: fail("FEATURE_IDENTITY_MISMATCH")
            if (!given.isString || given.content != value) fail("FEATURE_IDENTITY_MISMATCH")
        }
    }
    if (endpoint.readBody && safeBody == null) fail("FEATURE_BODY_REQUIRED")
    if (endpoint.write) appFeatureValidateWrite(endpoint.id, safeBody, state)
    return AppFeatureRequestSpec(fill(endpoint.path, true), query, safeBody)
}

internal fun appFeatureValidateWrite(id: String, body: JsonObject?, state: AppState) {
    val vin = state.vehicle?.vin.orEmpty()
    fun required(): JsonObject = body ?: fail("FEATURE_BODY_REQUIRED")
    fun string(row: JsonObject, key: String): String = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("FEATURE_BODY_INVALID")
    fun token(value: String): Boolean = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}").matches(value)
    when (id) {
        "signin" -> if (required().isNotEmpty()) fail("FEATURE_BODY_INVALID")
        "set_charge_power" -> fail("UNVERIFIED_WRITE")
        "car_cmd", "net_unlock", "car_horn", "car_ctrl_v2" -> fail("CONTROL_CONFIRMATION_REQUIRED")
        "auth_captcha", "auth_sms", "auth_login" -> fail("AUTH_FLOW_REQUIRED")
        "set_property" -> {
            val row = required()
            val command = string(row, "commond")
            if (command in setOf("91", "92", "101")) {
                if (row.keys != setOf("commond", "commondParam", "relatedFunctions", "vcu", "version") ||
                    string(row, "vcu") != vin || row["relatedFunctions"] !is JsonNull || string(row, "version") != "v2") fail("FEATURE_BODY_INVALID")
                val parameter = string(row, "commondParam")
                when (command) {
                    "91" -> if (parameter !in setOf("0", "1")) fail("FEATURE_BODY_INVALID")
                    "92" -> if (!Regex("[1-9][0-9]{0,8}").matches(parameter)) fail("FEATURE_BODY_INVALID")
                    "101" -> {
                        val audio = StrictJson.parse(parameter, 1024) as? JsonObject ?: fail("FEATURE_BODY_INVALID")
                        val slot = audio["soundType"] as? JsonPrimitive ?: fail("FEATURE_BODY_INVALID")
                        val nr = audio["nr"] as? JsonPrimitive ?: fail("FEATURE_BODY_INVALID")
                        if (audio.keys != setOf("soundType", "nr") || slot.isString || slot.intOrNull !in 1..4 || !nr.isString ||
                            !Regex("[1-9][0-9]{0,2}").matches(nr.content) || nr.intOrNull !in 1..255) fail("FEATURE_BODY_INVALID")
                    }
                }
            } else AppVehicleSettingsBody.validate(id, row, vin, state)
        }
        "set_property2", "set_sound_size", "set_lowpower", "set_motoPlay", "set_low_power_phone_remind" ->
            AppVehicleSettingsBody.validate(id, required(), vin, state)
        "nfc_rename" -> {
            val row = required()
            if (row.keys != setOf("vinNo", "nfcId", "nfcName") || string(row, "vinNo") != vin || !token(string(row, "nfcId")) ||
                string(row, "nfcName").trim().length !in 1..20 || string(row, "nfcName").any { it.code < 32 || it.code == 127 }) fail("FEATURE_BODY_INVALID")
        }
        "car_share_save" -> {
            val row = required()
            if (string(row, "vinNo") != vin || !Regex("[0-9]{11}").matches(string(row, "sharePhone")) ||
                string(row, "shareType") != "permanent") fail("FEATURE_BODY_INVALID")
        }
        "wallpaper_use" -> {
            val row = required()
            if (string(row, "vinNo") != vin || !token(string(row, "wallpaperId"))) fail("FEATURE_BODY_INVALID")
        }
        "wallpaper_bt_report" -> {
            val row = required()
            val success = row["success"] as? JsonPrimitive ?: fail("FEATURE_BODY_INVALID")
            if (!token(string(row, "jobId")) || success.isString || success.booleanOrNull == null) fail("FEATURE_BODY_INVALID")
        }
        "custom_audio_delete" -> {
            val row = required()
            if (string(row, "vinNo") != vin || !Regex("[1-9][0-9]{0,29}").matches(string(row, "audioId"))) fail("FEATURE_BODY_INVALID")
        }
        "set_tire_sensor_setting" -> AppFeatureTirePolicy.validate(required(), state)
        "set_custom_driving_mode_enable" -> if (!CustomDriveModePolicy.validEnableBody(required(), vin)) fail("FEATURE_BODY_INVALID")
        "set_custom_driving_mode_setting" -> if (!CustomDriveModePolicy.validSettingBody(required(), vin)) fail("FEATURE_BODY_INVALID")
        else -> if (id.startsWith("mall_") && id !in setOf("mall_address_delete")) required()
    }
}
