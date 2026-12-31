package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val ORIGIN = "https://coui-vehicle-art.local"
private const val VIN = "SYNTHETIC_VIN_01"
private val PINNED = listOf("vehicle-viewer/model-viewer-umd.min.js",
    "vehicle-viewer/draco/1.5.6/draco_wasm_wrapper.js", "vehicle-viewer/draco/1.5.6/draco_decoder.wasm",
    "vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js")
private fun request(raw: String, method: String = "GET", main: Boolean = false) = object : WebResourceRequest {
    override val url = Uri.parse(raw)
    override val method = method
    override val isForMainFrame = main
}
private fun ok(response: WebResourceResponse, mime: String): ByteArray {
    check(response.statusCode == 200) { "Expected 200, got " + response.statusCode }
    check(response.mimeType == mime)
    check(response.responseHeaders["Access-Control-Allow-Origin"] == ORIGIN)
    check(response.responseHeaders["X-Content-Type-Options"] == "nosniff")
    check(response.encoding == if (mime == "application/javascript") "UTF-8" else null)
    return response.data.use { it.readBytes() }
}
private fun denied(response: WebResourceResponse) {
    check(response.statusCode == 403)
    check(response.mimeType == "text/plain")
    check(response.data.use { it.readBytes().toString(Charsets.UTF_8) } == "vehicle resource blocked")
}
private inline fun readDenied(read: () -> Unit) {
    try { read(); error("Revoked stream remained readable") } catch (_: IOException) { }
}
private fun glb(json: String, bin: Boolean = true): ByteArray {
    val raw = json.toByteArray(Charsets.UTF_8)
    val padded = raw + ByteArray((4 - raw.size % 4) % 4) { 0x20 }
    val result = ByteBuffer.allocate(20 + padded.size + if (bin) 12 else 0).order(ByteOrder.LITTLE_ENDIAN)
    result.put("glTF".toByteArray()); result.putInt(2); result.putInt(result.capacity())
    result.putInt(padded.size); result.put("JSON".toByteArray()); result.put(padded)
    if (bin) { result.putInt(4); result.put(byteArrayOf(66,73,78,0)); result.putInt(7) }
    return result.array()
}
private fun reset() {
    CouiVehicleAssetCache.presets.clear()
    CouiVehicleAssetCache.files.clear(); CouiVehicleAssetCache.calls.clear(); CouiVehicleAssetCache.before = null
    CouiVehicleArtStore.saved = null; CouiVehicleArtStore.before = null; CouiVehicleArtStore.reads.set(0)
    CouiAccountRetention.owner = "synthetic-owner"; CouiAccountRetention.lookups.set(0)
}

fun main(args: Array<String>) {
    val root = Files.createTempDirectory("viewer-boundary-contract-").toFile()
    val assets = AssetManager(File(args.single()))
    val context = Context(root, assets)
    var sequence = 0
    fun fixture(bytes: ByteArray): File = File(root, "fixture-" + (++sequence)).also { it.writeBytes(bytes) }
    fun remote(url: String, bytes: ByteArray): File = fixture(bytes).also { CouiVehicleAssetCache.files[url] = it }
    try {
        modelRepoContracts(context)
        bodyContracts(context)
        reset()
        val base = "https://cdn.example.org/models/car.gltf?signature=synthetic"
        val requests = CouiVehicleViewerRequests(context, base, VIN) { true }
        check(CouiVehicleAssetCache.calls.isEmpty() && CouiVehicleArtStore.reads.get() == 0 &&
            CouiAccountRetention.lookups.get() == 0 && assets.opens.get() == 0)
        PINNED.forEach { path ->
            val bytes = ok(requests.intercept(request(ORIGIN + "/" + path)),
                if (path.endsWith(".wasm")) "application/wasm" else "application/javascript")
            check(bytes.isNotEmpty())
            if (path.endsWith(".wasm")) check(bytes.take(4) == listOf<Byte>(0,97,115,109))
        }
        val opened = assets.opens.get()
        check(opened == PINNED.size && assets.closes.get() == opened)
        listOf(ORIGIN + "/vehicle-viewer/draco/1.5.6/draco_decoder.js",
            ORIGIN + "/vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.js",
            ORIGIN + "/vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.wasm",
            ORIGIN + "/vehicle-viewer/unknown.js", ORIGIN + "/vehicle-viewer/../vehicle-viewer/model-viewer-umd.min.js",
            ORIGIN + "/vehicle-viewer/model-viewer-umd.min.js?x=1", ORIGIN + "/vehicle-viewer/%6dodel-viewer-umd.min.js",
            "http://coui-vehicle-art.local/" + PINNED[0], "https://coui-vehicle-art.local:443/" + PINNED[0],
            "https://user@coui-vehicle-art.local/" + PINNED[0], "https://cdn.example.org/" + PINNED[0],
            "file:///android_asset/" + PINNED[0], "content://synthetic/asset", "javascript:synthetic()")
            .forEach { denied(requests.intercept(request(it))) }
        denied(requests.intercept(request(ORIGIN + "/" + PINNED[0], method = "POST")))
        denied(requests.intercept(request(ORIGIN + "/" + PINNED[0], main = true)))
        check(assets.opens.get() == opened && CouiVehicleAssetCache.calls.isEmpty())
        requests.close()
        listOf("http://cdn.example.org/a.glb", "https://cdn.example.org/a.js",
            "https://user@cdn.example.org/a.glb", "https://cdn.example.org:444/a.glb",
            "https://localhost/a.glb", "https://127.0.0.1/a.glb").forEach { invalid ->
            CouiVehicleViewerRequests(context, invalid, VIN) { true }.use { denied(it.intercept(request(invalid))) }
        }
        check(CouiVehicleAssetCache.calls.isEmpty())
        println("Constructor performs no IO; exact four packaged viewer assets, MIME and no passthrough: OK")

        reset()
        val json = """{"asset":{"version":"2.0"},"buffers":[{"uri":"./mesh.bin?part=1","byteLength":4}],"images":[{"uri":"../textures/paint.png?t=2"},{"uri":"https://texture.example.org/paint.ktx2?part=3"},{"uri":"data:image/png;base64,c3ludGhldGlj"}],"extras":{"uri":"https://evil.example.org/not-declared.png"}}"""
        remote(base, json.toByteArray())
        val deps = mapOf("https://cdn.example.org/models/mesh.bin?part=1" to "application/octet-stream",
            "https://cdn.example.org/textures/paint.png?t=2" to "image/png",
            "https://texture.example.org/paint.ktx2?part=3" to "image/ktx2")
        deps.keys.forEach { remote(it, "synthetic-resource".toByteArray()) }
        CouiVehicleViewerRequests(context, base, VIN) { true }.use { adapter ->
            denied(adapter.intercept(request(deps.keys.first())))
            check(CouiVehicleAssetCache.calls.isEmpty())
            check(ok(adapter.intercept(request(base)), "model/gltf+json").contentEquals(json.toByteArray()))
            deps.forEach { (url, mime) -> check(ok(adapter.intercept(request(url)), mime).isNotEmpty()) }
            check(CouiVehicleAssetCache.calls.first().second == CouiVehicleAssetCache.Kind.Model)
            check(CouiVehicleAssetCache.calls.drop(1).all { it.second == CouiVehicleAssetCache.Kind.Resource })
            val count = CouiVehicleAssetCache.calls.size
            listOf(base + "&extra=1", "https://cdn.example.org/models/mesh.bin?part=2", ORIGIN + "/model.glb",
                "https://evil.example.org/script.js", "https://evil.example.org/not-declared.png",
                "https://127.0.0.1/private.bin", "file:///private.png", "https://cdn.example.org/other.png")
                .forEach { denied(adapter.intercept(request(it))) }
            check(CouiVehicleAssetCache.calls.size == count)
            denied(adapter.intercept(request(base, method = "HEAD")))
            denied(adapter.intercept(request(base, main = true)))
            // Simulate the cache LRU replacing the prior path while this viewer remains alive.
            val oldFile = CouiVehicleAssetCache.files.getValue(base)
            oldFile.delete()
            val updated = "{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":\"new.bin\"}]}"
            remote(base, updated.toByteArray())
            remote("https://cdn.example.org/models/new.bin", byteArrayOf(8))
            check(ok(adapter.intercept(request(base)), "model/gltf+json").contentEquals(updated.toByteArray()))
            denied(adapter.intercept(request(deps.keys.first())))
            check(ok(adapter.intercept(request("https://cdn.example.org/models/new.bin")), "application/octet-stream").contentEquals(byteArrayOf(8)))
        }
        println("Original signed model URL; exact resolved buffer/image dependencies; script and private URL rejection: OK")

        reset()
        val binaryUrl = "https://cdn.example.org/cars/model.glb"
        val binary = glb("""{"asset":{"version":"2.0"},"images":[{"uri":"textures/paint.webp"}]}""")
        remote(binaryUrl, binary)
        val texture = "https://cdn.example.org/cars/textures/paint.webp"
        remote(texture, byteArrayOf(4,5,6))
        CouiVehicleViewerRequests(context, binaryUrl, VIN) { true }.use { adapter ->
            check(ok(adapter.intercept(request(binaryUrl)), "model/gltf-binary").contentEquals(binary))
            check(ok(adapter.intercept(request(texture)), "image/webp").contentEquals(byteArrayOf(4,5,6)))
        }
        check(binaryUrl !in CouiVehicleAssetCache.presets.keys) { "a preset must be self-contained" }
        val jsonOnly = glb("""{"asset":{"version":"2.0"}}""", bin = false)
        remote(binaryUrl, jsonOnly)
        CouiVehicleViewerRequests(context, binaryUrl, VIN) { true }.use {
            check(ok(it.intercept(request(binaryUrl)), "model/gltf-binary").contentEquals(jsonOnly))
        }
        println("GLB JSON/BIN chunk and external texture; JSON-only GLB compatibility: OK")

        reset()
        val badJson = listOf("[]", "{}", "{\"asset\":{\"version\":\"1.0\"}}", "{\"asset\":{\"version\":\"2.0\"},}",
            "{\"asset\":{\"version\":\"2.0\"},\"asset\":{\"version\":\"2.0\"}}",
            "{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"uri\":7}]}",
            "{\"asset\":{\"version\":\"2.0\"},\"images\":[{\"uri\":\"a.png\",\"uri\":\"b.png\"}]}",
            "{\"asset\":{\"version\":\"2.0\"},\"buffers\":[],\"buffers\":[]}",
            "{\"asset\":{\"version\":\"2.0\"},\"images\":[{\"uri\":\"" + "a".repeat(16_385) + "\"}]}",
            "{\"asset\":{\"version\":\"2.0\"},\"images\":[" + List(1025) { "{}" }.joinToString(",") + "]}")
        badJson.forEach { bad ->
            remote(base, bad.toByteArray())
            CouiVehicleViewerRequests(context, base, VIN) { true }.use { denied(it.intercept(request(base))) }
        }
        val corruptions = listOf(binary.copyOf(binary.size - 1), binary.copyOf().also { it[8] = 0 },
            binary.copyOf().also { it[16] = 0 }, binary.copyOf().also { it[it.size - 8] = 0 })
        corruptions.forEach { bad ->
            remote(binaryUrl, bad)
            CouiVehicleViewerRequests(context, binaryUrl, VIN) { true }.use { denied(it.intercept(request(binaryUrl))) }
        }
        remote(base, ByteArray(8 * 1024 * 1024 + 1) { 0x20 })
        CouiVehicleViewerRequests(context, base, VIN) { true }.use { denied(it.intercept(request(base))) }
        remote(base, byteArrayOf(0xc0.toByte(), 0x80.toByte()))
        CouiVehicleViewerRequests(context, base, VIN) { true }.use { denied(it.intercept(request(base))) }
        println("Malformed/duplicate JSON, wrong GLB lengths/chunks, invalid UTF-8 and dependency/JSON limits: OK")

        reset()
        val local = CouiVehicleArtStore.localUrlFor(VIN, true)
        CouiVehicleArtStore.saved = fixture(glb("""{"asset":{"version":"2.0"}}"""))
        CouiAccountRetention.owner = null
        CouiVehicleViewerRequests(context, local, VIN) { true }.use { denied(it.intercept(request(local))) }
        check(CouiVehicleArtStore.reads.get() == 0)
        CouiAccountRetention.owner = "synthetic-owner"
        check(CouiVehicleModelAsset.dependencies(CouiVehicleArtStore.saved!!, local, true) != null) { "local dependency parse failed" }
        CouiVehicleArtStore.before = { CouiAccountRetention.owner = "different-owner" }
        CouiVehicleViewerRequests(context, local, VIN) { true }.use { denied(it.intercept(request(local))) }
        CouiVehicleArtStore.before = null
        CouiAccountRetention.owner = "synthetic-owner"
        CouiVehicleViewerRequests(context, local, VIN) { true }.use { adapter ->
            ok(adapter.intercept(request(local)), "model/gltf-binary")
            denied(adapter.intercept(request(CouiVehicleArtStore.localUrlFor("OTHER_SYNTHETIC_VIN", true))))
            denied(adapter.intercept(request(CouiVehicleArtStore.localUrlFor(VIN, false))))
        }
        check(CouiVehicleAssetCache.calls.isEmpty())
        println("Exact local VIN model only; null owner and owner switch during file resolution denied: OK")

        reset()
        val active = AtomicBoolean(true)
        val revocable = CouiVehicleViewerRequests(context, base, VIN, active::get)
        val open = revocable.intercept(request(ORIGIN + "/" + PINNED[0]))
        check(open.statusCode == 200 && open.data.read() >= 0)
        active.set(false)
        readDenied { open.data.read() }
        denied(revocable.intercept(request(ORIGIN + "/" + PINNED[0])))
        revocable.close()
        val closable = CouiVehicleViewerRequests(context, base, VIN) { true }
        val beforeClose = assets.closes.get()
        val streams = List(3) { closable.intercept(request(ORIGIN + "/" + PINNED[0])).data }
        closable.close(); closable.close()
        check(assets.opens.get() == opened && assets.closes.get() == beforeClose) { "cached scripts must not reopen APK assets" }
        streams.forEach { stream -> readDenied { stream.read() } }
        denied(closable.intercept(request(ORIGIN + "/" + PINNED[0])))
        CouiVehicleViewerRequests(context, base, VIN) { error("synthetic callback failure") }.use {
            denied(it.intercept(request(ORIGIN + "/" + PINNED[0])))
        }
        println("Thread-safe owner revocation and idempotent close revoke delivered streams; callback errors fail closed: OK")

        reset()
        remote(base, "{\"asset\":{\"version\":\"2.0\"}}".toByteArray())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        CouiVehicleAssetCache.before = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val closing = CouiVehicleViewerRequests(context, base, VIN) { true }
            val pending = pool.submit<WebResourceResponse> { closing.intercept(request(base)) }
            check(entered.await(5, TimeUnit.SECONDS)); closing.close(); release.countDown()
            denied(pending.get(5, TimeUnit.SECONDS))
            CouiVehicleAssetCache.before = null
            CouiVehicleAssetCache.calls.clear()
            CouiVehicleViewerRequests(context, base, VIN) { true }.use { adapter ->
                val start = CountDownLatch(1)
                val concurrent = List(2) { pool.submit<ByteArray> { check(start.await(5, TimeUnit.SECONDS)); ok(adapter.intercept(request(base)), "model/gltf+json") } }
                start.countDown(); concurrent.forEach { check(it.get(5, TimeUnit.SECONDS).isNotEmpty()) }
                check(CouiVehicleAssetCache.calls.size == 2) // each delivery re-enters the validated cache API
            }
        } finally { release.countDown(); pool.shutdownNow() }
        println("Close during model IO blocks delivery; concurrent model deliveries revalidate cache and dependency snapshots: OK")
    } finally { root.deleteRecursively() }
}
