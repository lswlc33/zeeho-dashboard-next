package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.serialization.json.*

/** Synthetic memory fixtures only; no account token, VIN or media URL is persisted. */
fun main() {
    val account = AppAccount("fixture-account", "", "fixture-user")
    val vehicle = AppVehicle("fixture-vehicle", "Fixture vehicle", account.id,
        buildJsonObject { put("vehicleTypeName", "Original fixture type") })
    val rows = buildJsonObject {
        putJsonArray("audioList") {
            addJsonObject { put("id", "7"); put("showName", "Returned sound") }
            addJsonObject { put("id", "7"); put("showName", "Duplicate") }
            addJsonObject { put("showName", "Missing ID") }
            addJsonObject { put("id", "0"); put("showName", "Built-in") }
        }
        putJsonArray("actions") {
            addJsonObject { put("code", 1); put("name", "Returned action"); put("audioId", "7") }
            addJsonObject { put("code", 1); put("name", "Duplicate action") }
            addJsonObject { put("code", 5); put("name", "Unsupported slot") }
        }
    }
    val state = AppState(accounts = listOf(account), currentAccountId = account.id,
        vehicles = listOf(vehicle), selectedVin = vehicle.vin, selectedVehicleAccountId = account.id,
        responses = mapOf("custom_audio_list" to AppReply(ok = true, data = rows)))
    check(androidMediaAudioRows(state).map { it.text("id") } == listOf("7", "0"))
    check(androidMediaAudioRows(state).first().text("showName") == "Returned sound")
    check(androidMediaAudioActions(state).map { it.text("code") } == listOf("1"))
    for (absent in listOf(AppState(), state.copy(currentAccountId = "missing"),
        state.copy(selectedVehicleAccountId = "another-owner"), state.copy(selectedVin = "another-vehicle"),
        state.copy(responses = mapOf("custom_audio_list" to AppReply(ok = false, data = rows))))) {
        check(androidMediaAudioRows(absent).isEmpty())
        check(androidMediaAudioActions(absent).isEmpty())
    }
    val large = JsonArray(List(250) { buildJsonObject { put("id", it) } })
    check(androidMediaRows(large).size == 200)
    check(androidMediaRows(JsonNull).isEmpty())
    check(androidMediaRows(buildJsonObject { put("list", large) }).size == 200)
    check(androidMediaOfficialType(androidMediaVehicleHome(state)) == "Original fixture type")
    val wrongHome = state.copy(responses = state.responses + ("vehicle_home" to AppReply(ok = true,
        data = buildJsonObject { put("vinNo", "other-vehicle"); put("vehicleTypeName", "Unrelated") })))
    check(androidMediaOfficialType(androidMediaVehicleHome(wrongHome)) == "Original fixture type")
    val matchingHome = state.copy(responses = state.responses + ("vehicle_home" to AppReply(ok = true,
        data = buildJsonObject { put("vinNo", vehicle.vin); put("vehicleTypeName", "Current type") })))
    check(androidMediaOfficialType(androidMediaVehicleHome(matchingHome)) == "Current type")
    check(androidMediaVehicleHome(state.copy(currentAccountId = "missing")).isEmpty())
    check(androidMediaUsableArtwork("https://example.invalid/model.glb", model = true))
    check(androidMediaUsableArtwork("https://example.invalid/model.gltf?revision=1", model = true))
    check(!androidMediaUsableArtwork("https://example.invalid/picture.png", model = true))
    for (bad in listOf("http://example.invalid/picture.png", "https://user@example.invalid/picture.png",
        "https://example.invalid:444/picture.png", "https://localhost/picture.png", "https://example.invalid/picture.svg")) {
        check(!androidMediaUsableArtwork(bad))
    }
    check(androidMediaOfficialPic(buildJsonObject {
        put("vehicleScalePicUrl", "http://example.invalid/ignored.png")
        put("vehiclePicUrl", "https://example.invalid/actual.png")
    }) == "https://example.invalid/actual.png")
    check(AndroidMediaWallpaperCanvasPolicy.resolve("AE7", null, null)?.let { it.width == 1024 && it.height == 600 } == true)
    check(AndroidMediaWallpaperCanvasPolicy.resolve("AE5i 26", null, null)?.let { it.width == 1024 && it.height == 600 } == true)
    check(AndroidMediaWallpaperCanvasPolicy.resolve("AE5I26", null, null)?.let { it.width == 1024 && it.height == 600 } == true)
    check(AndroidMediaWallpaperCanvasPolicy.resolve("AE6", null, null) == null)
    check(AndroidMediaWallpaperCanvasPolicy.resolve("AE8S+", null, null) == null)
    check(AndroidMediaWallpaperCanvasPolicy.resolve("unknown", null, null) == null)
    check(AndroidMediaWallpaperCanvasPolicy.resolve("AE7", null, null, supported = false) == null)
    check(androidMediaExperimentalWallpaperCanvas(AppState()) == null)
    val knownModel = state.copy(vehicles = listOf(vehicle.copy(raw = buildJsonObject { put("vehicleType", "AE7") })))
    check(androidMediaExperimentalWallpaperCanvas(knownModel)?.width == 1024)
    check(androidMediaExperimentalWallpaperCanvas(knownModel.copy(responses = mapOf("vehicle_home" to AppReply(ok = true,
        data = buildJsonObject { put("vinNo", "other-vehicle"); put("vehicleType", "AE3PRO") }))))?.width == 1024)
    println("PASS production shared media projections: real rows/actions, empty identity guards, bounded lists, matching vehicle metadata, original canvas policy")
}
