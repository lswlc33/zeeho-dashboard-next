package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

private fun modelGlb(json: String): ByteArray {
    val raw = json.toByteArray(); val padded = raw + ByteArray((4 - raw.size % 4) % 4) { 32 }
    return ByteBuffer.allocate(32 + padded.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0x46546c67); putInt(2); putInt(capacity()); putInt(padded.size); putInt(0x4e4f534a)
        put(padded); putInt(4); putInt(0x004e4942); putInt(0x12345678)
    }.array()
}
internal fun bodyContracts(context: Context) {
    // Synthetic official structure, no real account, VIN or downloaded vehicle data.
    val json = """{"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0,4]}],"nodes":[{"name":"ZEEHO","children":[1,2,3,5]},{"name":"Paint","mesh":0,"children":[6]},{"name":"Frame","mesh":1},{"name":"Body","mesh":2},{"name":"C-Plug"},{"name":"C-Plug2"},{"name":"C-LightPoint"}],"meshes":[{"primitives":[{"material":0}]},{"primitives":[{"material":1}]},{"primitives":[{"material":2}]}],"materials":[{"name":"A-Paint","pbrMetallicRoughness":{"baseColorFactor":[0.1,0.2,0.3,1]}},{"name":"A-Metal"},{"name":"A-ABS"}]}"""
    val source = File(context.filesDir, "official.glb").apply { writeBytes(modelGlb(json)) }
    val original = source.readBytes()
    val url = "https://official.example.org/vehicle.glb"
    CouiVehicleAssetCache.files[url] = source
    val vin = "SYNTHETIC_BODY"
    fun render(address: String): ByteArray = CouiVehicleViewerRequests(context, address, vin) { true }.use { viewer ->
        val response = viewer.intercept(object : WebResourceRequest {
            override val url = Uri.parse(address); override val method = "GET"; override val isForMainFrame = false
        })
        check(response.statusCode == 200 && response.mimeType == "model/gltf-binary")
        response.data.use { it.readBytes() }
    }
    val rendered = render(url)
    check(CouiVehicleAssetCache.presets.getValue(url).readBytes().contentEquals(rendered))
    CouiVehicleAssetCache.calls.clear()
    CouiVehicleAssetCache.presets[url] = source
    CouiVehicleArtStore.saved = source
    check(render(url).contentEquals(rendered)) { "old preset must strip charging attachments" }
    check(render(CouiVehicleArtStore.localUrlFor(vin, true)).contentEquals(rendered)) { "local GLB must show the same body" }
    check(CouiVehicleAssetCache.calls.isEmpty()) { "neither disk path should fetch the model" }
    check(!rendered.contentEquals(original)) { "official default and repository viewer must serve a body-only derivative" }
    check(source.readBytes().contentEquals(original)) { "raw GLB and source hash input must never change" }
    check(rendered.takeLast(12) == original.takeLast(12)) { "BIN bytes must be preserved exactly" }
    val length = ByteBuffer.wrap(rendered, 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
    val body = String(rendered, 20, length)
    check(body.contains("\"nodes\":[0]") && body.contains("\"children\":[1,2,3]") && body.contains("\"children\":[]")) { "root and nested accessory references must be removed" }
    check(body.contains("0.1,0.2,0.3,1")) { "paint and body materials must remain unchanged" }
    val derivedDirectory = File(context.filesDir, "vehicle-model-derived")
    val prepared = checkNotNull(CouiVehicleModelBody.prepare(source, true, derivedDirectory))
    check(prepared != source && prepared.readBytes().contentEquals(rendered)) { "derived cache must reuse verified bytes" }
    prepared.writeText("corrupt derived cache")
    val repaired = checkNotNull(CouiVehicleModelBody.prepare(source, true, derivedDirectory))
    check(repaired.readBytes().contentEquals(rendered)) { "derived hash mismatch must regenerate from original" }
    val metadata = checkNotNull(repaired.parentFile.listFiles()?.firstOrNull { it.extension == "meta" })
    metadata.writeText("corrupt derived metadata")
    check(checkNotNull(CouiVehicleModelBody.prepare(source, true, derivedDirectory)).readBytes().contentEquals(rendered)) {
        "invalid derived metadata must never authorize corrupted data"
    }
    val unknown = File(context.filesDir, "unknown.glb").apply { writeBytes(modelGlb(json.replace("ZEEHO", "Third-party"))) }
    check(CouiVehicleModelBody.prepare(unknown, true, derivedDirectory) == unknown) {
        "same accessory names without the official body signature must remain untouched"
    }
    val incomplete = File(context.filesDir, "incomplete-signature.glb").apply { writeBytes(modelGlb(json.replace("A-Metal", "Other"))) }
    check(CouiVehicleModelBody.prepare(incomplete, true, derivedDirectory) == incomplete) {
        "incomplete body signature must not trigger stripping"
    }
    val unfamiliar = File(context.filesDir, "unknown-accessory.glb").apply {
        writeBytes(modelGlb(json.replace("C-Plug", "Custom-Plug").replace("C-LightPoint", "Custom-LightPoint")))
    }
    check(CouiVehicleModelBody.prepare(unfamiliar, true, derivedDirectory) == unfamiliar) {
        "unknown attachments must never be guessed from partial names"
    }
    val textModel = File(context.filesDir, "official.gltf").apply { writeText(json) }
    val textBody = checkNotNull(CouiVehicleModelBody.prepare(textModel, false, derivedDirectory)).readText()
    check(textBody.contains("\"nodes\":[0]") && textBody.contains("0.1,0.2,0.3,1")) { "glTF keeps safe body and materials" }
    check(source.readBytes().contentEquals(original)) { "all regeneration paths preserve the original source" }
    println("Remote, cached and local body derivative scene+nested stripping, raw/material/BIN preservation, cache repair and unknown-model safety: OK")
}
