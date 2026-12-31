package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.*

/** Only a successful, currently selected account/vehicle response can supply media records. */
internal fun androidMediaRows(state: AppState, operation: String): List<JsonObject> {
    if (state.account == null || state.vehicle == null) return emptyList()
    val reply = state.responses[operation]?.takeIf { it.ok } ?: return emptyList()
    return androidMediaRows(reply.data)
}

internal fun androidMediaRows(value: JsonElement?): List<JsonObject> {
    val rows = when (value) {
        is JsonArray -> value
        is JsonObject -> listOf("audioList", "list", "records", "rows", "items", "productList", "orderDetail", "voList").firstNotNullOfOrNull { value[it] as? JsonArray }
        else -> null
    }
    return rows?.take(200)?.mapNotNull { it as? JsonObject }.orEmpty()
}

internal fun androidMediaAudioRows(state: AppState): List<JsonObject> =
    androidMediaRows(state, "custom_audio_list").filter { it.text("id", "audioId").isNotBlank() }
        .distinctBy { it.text("id", "audioId") }

internal fun androidMediaAudioActions(state: AppState): List<JsonObject> {
    if (state.account == null || state.vehicle == null) return emptyList()
    val root = state.responses["custom_audio_list"]?.takeIf { it.ok }?.obj() ?: return emptyList()
    return (root["actions"] as? JsonArray)?.take(200)?.mapNotNull { it as? JsonObject }
        ?.filter { it.text("code").toIntOrNull() in 1..4 }?.distinctBy { it.text("code") }.orEmpty()
}

/** Android's model page uses only vehicle_home from this selected VIN, then actual vehicle fields. */
internal fun androidMediaVehicleHome(state: AppState): JsonObject {
    val vehicle = state.vehicle ?: return JsonObject(emptyMap())
    if (state.account == null) return JsonObject(emptyMap())
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    return home?.takeIf { it.text("vinNo", "vin") == vehicle.vin } ?: vehicle.raw
}

internal fun androidMediaOfficialType(home: JsonObject): String =
    home.text("vehicleTypeName", "typeName", "vehicleType", "type", "vehicleName")

internal fun androidMediaUsableArtwork(raw: String, model: Boolean = false): Boolean {
    val value = raw.trim()
    if (value.isEmpty() || value.length > 8192 || value.any { it.isWhitespace() || it < ' ' }) return false
    val match = Regex("https://([^/?#]+)([^?#]*)(?:[?#].*)?", RegexOption.IGNORE_CASE).matchEntire(value) ?: return false
    val authority = match.groupValues[1]
    if ('@' in authority || '[' in authority || ']' in authority) return false
    val parts = authority.split(':')
    if (parts.size > 2 || parts.size == 2 && parts[1] != "443") return false
    val host = parts[0].lowercase()
    if ('.' !in host || host == "localhost" || !host.matches(Regex("[a-z0-9.-]+"))) return false
    val path = match.groupValues[2].lowercase()
    return if (model) path.endsWith(".glb") || path.endsWith(".gltf") else !path.endsWith(".svg")
}

internal fun androidMediaOfficialPic(home: JsonObject): String =
    listOf("vehicleScalePicUrl", "scalePic", "vehiclePicUrl").map { home.text(it).trim() }
        .firstOrNull { androidMediaUsableArtwork(it) }.orEmpty()
