package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*
import kotlin.time.Instant

internal data class AppFeatureRequestSpec(val path: String, val query: Map<String, String>, val body: JsonObject?)

/** A per-action audio reply contains choices for that action, not the vehicle-wide sound list. */
internal fun isAudioChoiceRequest(endpointId: String, query: Map<String, String>): Boolean =
    endpointId == "custom_audio_list" && !query["vehicleAction"].isNullOrBlank()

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
    if (endpoint.id in setOf("msg_list", "msg_unread", "msg_read_all", "msg_read_one", "msg_del_all", "msg_del_one")) {
        val kind = query["messageKind"]?.toIntOrNull()
        if (kind !in 1..4) fail("FEATURE_PARAMS_INVALID")
        query["messageKind"] = kind.toString()
        query["messageId"]?.let { id -> if (id.isBlank() || id.length > 256 || id.any { it.code < 32 || it.code == 127 }) fail("FEATURE_PARAMS_INVALID") }
    }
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

/** Official bind page accepts 15- or 17-character frames (hint 请输入15或17位完整车架号, maxLength 17). */
internal fun appFeatureValidFrameNo(value: String): Boolean =
    (value.length == 15 || value.length == 17) && value.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }

/** Real name only: no digits, control characters or surrounding blanks; 2–20 characters covers 姓名与少数民族姓名. */
internal fun appFeatureValidRealName(value: String): Boolean =
    value.length in 2..20 && value == value.trim() && value.none { it.isDigit() || it.code < 32 || it.code == 127 }

/** 18-character resident ID: a plausible birth date plus the GB 11643 check digit (last character may be X). */
internal fun appFeatureValidIdNumber(value: String): Boolean {
    if (!Regex("[0-9]{17}[0-9X]").matches(value)) return false
    val year = value.substring(6, 10).toIntOrNull() ?: return false
    val month = value.substring(10, 12).toIntOrNull() ?: return false
    val day = value.substring(12, 14).toIntOrNull() ?: return false
    if (year !in 1900..2099 || month !in 1..12 || day !in 1..31) return false
    val weights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    val check = "10X98765432"
    var sum = 0
    for (index in weights.indices) sum += (value[index] - '0') * weights[index]
    return check[sum % 11] == value[17]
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
        "set_custom_driving_mode_speed" -> {
            if (state.vehicle?.shared != false) fail("FEATURE_BODY_INVALID")
            val info = state.responses["vehicle_set_info"]?.takeIf { it.live }?.data as? JsonObject
                ?: fail("SETTING_READ_REQUIRED")
            val items = state.responses["vehicle_set_items"]?.takeIf { it.live }?.data as? JsonArray
            if (!CustomDriveModePolicy.validSpeedPropertyBody(required(), vin, info, items)) fail("FEATURE_BODY_INVALID")
        }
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
            val id = row["wallpaperId"] as? JsonPrimitive ?: fail("FEATURE_BODY_INVALID")
            val value = id.content
            if (row.keys != setOf("vinNo", "wallpaperId") || string(row, "vinNo") != vin || id.isString ||
                !Regex("[0-9]{1,19}").matches(value) || value.toLongOrNull() == null) fail("FEATURE_BODY_INVALID")
        }
        "theme_use" -> {
            // 只允许下发仪表主题：themeId=0 表示恢复默认 [推断]；useScope 固定 1（只应用仪表，标 [推断]）。
            // 双主题（themeScope=3）同样只应用仪表侧，因此不传 3，也不允许调用方改成其它作用域。
            val row = required()
            fun numeric(key: String): Long? {
                val value = row[key] as? JsonPrimitive ?: return null
                if (!Regex("[0-9]{1,12}").matches(value.content)) return null
                return value.content.toLongOrNull()
            }
            val themeId = numeric("themeId") ?: fail("FEATURE_BODY_INVALID")
            val scopeValue = row["useScope"]
            val scope = (scopeValue as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()
            if (row.keys != setOf("themeId", "useScope", "vinNo") || string(row, "vinNo") != vin ||
                themeId !in 0L..9_999_999_999L || scope != 1) fail("FEATURE_BODY_INVALID")
        }
        "wallpaper_bt_report" -> {
            val row = required()
            val success = row["success"] as? JsonPrimitive ?: fail("FEATURE_BODY_INVALID")
            if (row.keys.any { it !in setOf("jobId", "success", "reason") } || !token(string(row, "jobId")) ||
                success.isString || success.booleanOrNull == null) fail("FEATURE_BODY_INVALID")
            row["reason"]?.let { reason ->
                val text = reason as? JsonPrimitive ?: fail("FEATURE_BODY_INVALID")
                if (!text.isString || text.content.length > 256 || text.content.any { it.code < 32 || it.code == 127 })
                    fail("FEATURE_BODY_INVALID")
            }
        }
        "custom_audio_delete" -> {
            val row = required()
            if (string(row, "vinNo") != vin || !Regex("[1-9][0-9]{0,29}").matches(string(row, "audioId"))) fail("FEATURE_BODY_INVALID")
        }
        "bind_vehicle" -> {
            // Official BindCarReq{frameNo, realName, idNumber, isUpdateUserInfo}; nothing else is sent.
            val row = required()
            if (row.keys != setOf("frameNo", "realName", "idNumber", "isUpdateUserInfo")) fail("FEATURE_BODY_INVALID")
            val frame = string(row, "frameNo")
            if (!appFeatureValidFrameNo(frame)) fail("FEATURE_FRAME_NO_INVALID")
            if (!appFeatureValidRealName(string(row, "realName"))) fail("FEATURE_REAL_NAME_INVALID")
            if (!appFeatureValidIdNumber(string(row, "idNumber"))) fail("FEATURE_ID_NUMBER_INVALID")
            if (string(row, "isUpdateUserInfo") !in setOf("0", "1")) fail("FEATURE_BODY_INVALID")
        }
        "car_set_save" -> {
            // Official CarInfoSettingReq{licensePlate, vehicleName, vinNo}; the VIN must be the current one.
            val row = required()
            if (row.keys != setOf("vinNo", "vehicleName", "licensePlate") || string(row, "vinNo") != vin) fail("FEATURE_BODY_INVALID")
            val name = string(row, "vehicleName")
            if (name.length !in 1..20 || name.any { it.code < 32 || it.code == 127 } || name != name.trim()) fail("FEATURE_BODY_INVALID")
            // The plate is only echoed back so an alias change cannot clear it; 16 characters covers
            // every plate the app has seen stored, while control characters and padding still fail.
            val plate = string(row, "licensePlate")
            if (plate.length > 16 || plate.any { it.code < 32 || it.code == 127 } || plate != plate.trim()) fail("FEATURE_BODY_INVALID")
        }
        "set_tire_sensor_setting" -> AppFeatureTirePolicy.validate(required(), state)
        "set_custom_driving_mode_enable" -> if (!CustomDriveModePolicy.validEnableBody(required(), vin)) fail("FEATURE_BODY_INVALID")
        "set_custom_driving_mode_setting" -> {
            val row = required()
            if (!CustomDriveModePolicy.validSettingBody(row, vin)) fail("FEATURE_BODY_INVALID")
            if ("drivingModeSwitch" !in row) {
                val modes = state.responses["custom_driving_mode"]?.takeIf { it.live }?.data
                val mode = string(row, "drivingMode")
                if (CustomDriveModePolicy.parseModes(modes).none {
                        it.mode.wire == mode && it.param != null && !it.switchReported
                    }) fail("SETTING_READ_REQUIRED")
            }
        }
        else -> if (id.startsWith("mall_") && id !in setOf("mall_address_delete")) required()
    }
}
