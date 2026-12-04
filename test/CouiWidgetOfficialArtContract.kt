package io.github.lswlc33.zeehowebnext

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Synthetic values only. Real style resolution and projection run with Android IO boundaries. */
fun main() = runBlocking {
    val context = Context()
    var checks = 0
    fun verify(value: Boolean, reason: String) { checks++; check(value) { reason } }
    fun state(vin: String, image: String, model: String = "") = CouiState(
        accounts = listOf(CouiAccount("viewer", "viewer-token", "viewer-uid"), CouiAccount("owner", "owner-token", "owner-uid")),
        currentAccountId = "viewer", selectedVin = vin, vehicles = listOf(CouiVehicle(vin, "fixture", "owner")),
        responses = mapOf("vehicle_home" to CouiReply(ok = true, data = JSONObject().put("vinNo", vin)
            .put("vehicleScalePicUrl", image).put("vehiclePicUrl", "https://fixture.invalid/unscaled.png")
            .put("vehiclePic3dUrl", model))), accountEpoch = 7, vehicleEpoch = 8,
    )
    fun encodedImage() = String(java.util.Base64.getDecoder().decode(WidgetCar.data.substringAfter(',')), Charsets.UTF_8)
    val originalNative = NativeStore.active
    var current = state("VIN-A", "https://fixture.invalid/A.png")
    val choices = listOf(
        CouiVehicleStyle.Choice(),
        CouiVehicleStyle.Choice(channel = CouiVehicleStyle.Channel.Pic),
        CouiVehicleStyle.Choice(channel = CouiVehicleStyle.Channel.Model3d),
        CouiVehicleStyle.Choice(channel = CouiVehicleStyle.Channel.Model3d, kind = CouiVehicleStyle.Kind.Preset,
            presetId = "other-model", presetUrl = "https://fixture.invalid/other.glb"),
    )
    for (choice in choices) {
        verify(CouiVehicleStyle.write(context, current.selectedVin, choice), "synthetic style choice saved")
        val before = WidgetCar.writes
        syncCouiWidgetCar(context, current) { current }
        verify(WidgetCar.writes == before + 1 && WidgetCar.data.isNotEmpty(), "official 2D image reaches widget for "+choice)
        verify(HomeVehicleImageCache.lastUrl == "https://fixture.invalid/A.png" && encodedImage() == "https://fixture.invalid/A.png",
            "homepage image wins regardless of 3D preset")
    }
    // Switching the real vehicle must change both the requested URL and the encoded widget image.
    current = state("VIN-B", "https://fixture.invalid/B.png", "https://fixture.invalid/B.glb")
    NativeStore.active = originalNative.copy(vin = "VIN-B", vehicleEpoch = originalNative.vehicleEpoch + 1)
    syncCouiWidgetCar(context, current) { current }
    verify(encodedImage() == "https://fixture.invalid/B.png", "real vehicle A-to-B switch replaces widget artwork")
    val stable = current
    HomeVehicleImageCache.beforeLoad = { NativeStore.active = originalNative }
    val beforeStale = WidgetCar.writes
    syncCouiWidgetCar(context, stable) { current }
    verify(WidgetCar.writes == beforeStale, "late image is rejected after native vehicle switch")
    HomeVehicleImageCache.beforeLoad = null
    NativeStore.active = originalNative.copy(vin = "VIN-B", vehicleEpoch = originalNative.vehicleEpoch + 1)
    HomeVehicleImageCache.fail = true
    val previous = WidgetCar.data
    syncCouiWidgetCar(context, stable) { current }
    verify(WidgetCar.writes == beforeStale && WidgetCar.data == previous, "failed image refresh preserves previous projection")
    HomeVehicleImageCache.fail = false
    // Explicit picture-channel choices retain their existing meaning.
    verify(CouiVehicleStyle.write(context, "VIN-B", CouiVehicleStyle.Choice(channel = CouiVehicleStyle.Channel.Pic,
        kind = CouiVehicleStyle.Kind.Preset, presetUrl = "https://fixture.invalid/selected-picture.png")), "2D choice saved")
    syncCouiWidgetCar(context, current) { current }
    verify(encodedImage() == "https://fixture.invalid/selected-picture.png", "explicit 2D choice remains effective")
    NativeStore.active = originalNative
    println("PASS: $checks official widget artwork integration checks (synthetic IO, production resolver/projection)")
}
