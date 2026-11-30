package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.URI
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Synchronous WebView-background-thread boundary. The caller captures a non-null account/vehicle
 * owner key and supplies a thread-safe [isCurrent] comparing it with the latest owner key.
 * Construction performs no disk/network IO. Call [close] when the retained viewer is invalidated.
 * No intercepted request falls through to WebView's authenticated/cookie-bearing network stack.
 */
internal class CouiVehicleViewerRequests(
    context: Context,
    private val url: String,
    private val vin: String,
    private val isCurrent: () -> Boolean,
) : Closeable {
    private val app = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val streamsLock = Any()
    private val streams = mutableSetOf<GuardedStream>()
    private val modelLock = Any()
    @Volatile private var model: Model? = null
    private data class Model(val file: File, val mime: String, val dependencies: Set<String>)

    fun intercept(request: WebResourceRequest): WebResourceResponse = try {
        if (!current() || request.isForMainFrame || request.method != "GET") blocked()
        else {
            val raw = request.url.toString()
            val asset = ASSETS[raw]
            when {
                asset != null -> response(app.assets.open(asset.first), asset.second,
                    if (asset.second == "application/javascript") "UTF-8" else null)
                raw == url -> {
                    val loaded = loadModel()
                    if (loaded == null || !current()) blocked()
                    else response(loaded.file.inputStream(), loaded.mime, null, loaded.file.length())
                }
                model?.dependencies?.contains(raw) == true -> {
                    val file = CouiVehicleAssetCache.file(app, raw, CouiVehicleAssetCache.Kind.Resource)
                    if (file == null || !current()) blocked()
                    else response(file.inputStream(), resourceMime(raw), null, file.length())
                }
                else -> blocked()
            }
        }
    } catch (_: Exception) { blocked() }

    /** Atomically invalidate new requests and revoke/close all streams already delivered. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val pending = synchronized(streamsLock) { streams.toList().also { streams.clear() } }
        pending.forEach { runCatching { it.close() } }
        model = null
    }

    private fun current(): Boolean = !closed.get() && runCatching(isCurrent).getOrDefault(false)

    private fun loadModel(): Model? = synchronized(modelLock) {
        if (!current()) return@synchronized null
        // A retained viewer can outlive the cache's File delivery pin. Re-enter the cache for
        // each actual model request; never reopen a long-retained path or reuse stale dependencies.
        model = null
        val local = url == CouiVehicleArtStore.localUrlFor(vin, true)
        val owner = if (local) CouiAccountRetention.vehicleKey(app, vin) ?: return@synchronized null else null
        if (!local && VehicleAssetUrls.parse(url) == null) return@synchronized null
        val binary = local || VehicleAssetUrls.extension(url) == "glb"
        if (!binary && VehicleAssetUrls.extension(url) != "gltf") return@synchronized null
        val file = if (local) CouiVehicleArtStore.stream(app, vin, true)
            else CouiVehicleAssetCache.file(app, url, CouiVehicleAssetCache.Kind.Model)
        if (file == null || !current() || local && CouiAccountRetention.vehicleKey(app, vin) != owner) {
            return@synchronized null
        }
        val dependencies = dependencies(file, binary) ?: return@synchronized null
        if (!current() || local && CouiAccountRetention.vehicleKey(app, vin) != owner) return@synchronized null
        Model(file, if (binary) "model/gltf-binary" else "model/gltf+json", dependencies)
            .also { model = it }
    }

    private fun dependencies(file: File, binary: Boolean): Set<String>? = try {
        require(file.length() in 1..MAX_MODEL_BYTES)
        val result = linkedSetOf<String>()
        file.inputStream().use { input ->
            val jsonLength = if (binary) {
                val head = ByteArray(20)
                readFully(input, head)
                require(String(head, 0, 4, Charsets.US_ASCII) == "glTF" && little(head, 4) == 2L &&
                    little(head, 8) == file.length() && String(head, 16, 4, Charsets.US_ASCII) == "JSON")
                little(head, 12).also { require(it in 4..MAX_JSON_BYTES && it % 4 == 0L && it + 20 <= file.length()) }
            } else file.length().also { require(it <= MAX_JSON_BYTES) }
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            JsonReader(InputStreamReader(LimitedInput(input, jsonLength), decoder)).use { json ->
                json.isLenient = false
                var asset = false
                var buffers = false
                var images = false
                json.beginObject()
                while (json.hasNext()) {
                    when (json.nextName()) {
                        "asset" -> {
                            require(!asset); asset = true
                            var version: String? = null
                            var minimum: String? = null
                            json.beginObject()
                            while (json.hasNext()) when (json.nextName()) {
                                "version" -> { require(version == null && json.peek() == JsonToken.STRING); version = json.nextString() }
                                "minVersion" -> { require(minimum == null && json.peek() == JsonToken.STRING); minimum = json.nextString() }
                                else -> json.skipValue()
                            }
                            json.endObject()
                            require(version == "2.0" && (minimum == null || minimum == "2.0"))
                        }
                        "buffers" -> { require(!buffers); buffers = true; readUris(json, result) }
                        "images" -> { require(!images); images = true; readUris(json, result) }
                        else -> json.skipValue()
                    }
                }
                json.endObject()
                require(asset && json.peek() == JsonToken.END_DOCUMENT)
            }
        }
        // Local imports previously checked only the GLB header. Reject invalid trailing chunks too.
        if (binary) RandomAccessFile(file, "r").use { input ->
            input.seek(12); val chunk = ByteArray(8); input.readFully(chunk)
            val end = 20 + little(chunk, 0)
            if (end != input.length()) {
                require(input.length() - end >= 8); input.seek(end); input.readFully(chunk)
                require(String(chunk, 4, 4, Charsets.US_ASCII) == "BIN\u0000" &&
                    little(chunk, 0) % 4 == 0L && end + 8 + little(chunk, 0) == input.length())
            }
        }
        result
    } catch (_: Exception) { null }

    private fun readUris(json: JsonReader, target: MutableSet<String>) {
        var count = 0
        json.beginArray()
        while (json.hasNext()) {
            require(++count <= MAX_DEPENDENCIES)
            var seenUri = false
            json.beginObject()
            while (json.hasNext()) {
                if (json.nextName() == "uri") {
                    require(!seenUri && json.peek() == JsonToken.STRING); seenUri = true
                    val value = json.nextString()
                    require(value.length <= 16_384)
                    val resolved = runCatching { URI(url).resolve(URI(value)).normalize().toASCIIString() }.getOrNull()
                    if (resolved != null && VehicleAssetUrls.parse(resolved) != null &&
                        VehicleAssetUrls.extension(resolved) in RESOURCE_MIMES) target.add(resolved)
                } else json.skipValue()
            }
            json.endObject()
        }
        json.endArray()
        require(target.size <= MAX_DEPENDENCIES)
    }

    private fun response(input: InputStream, mime: String, encoding: String?, length: Long? = null): WebResourceResponse {
        if (!current()) { input.close(); return blocked() }
        val guarded = GuardedStream(input)
        val accepted = synchronized(streamsLock) {
            if (closed.get()) false else { streams.add(guarded); true }
        }
        if (!accepted || !current()) { guarded.close(); return blocked() }
        val headers = mutableMapOf("Access-Control-Allow-Origin" to ORIGIN,
            "X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store")
        if (length != null) headers["Content-Length"] = length.toString()
        return WebResourceResponse(mime, encoding, 200, "OK", headers, guarded)
    }

    private inner class GuardedStream(private val source: InputStream) : FilterInputStream(source) {
        private val finished = AtomicBoolean(false)
        private fun checkCurrent() {
            if (finished.get() || !current()) { close(); throw IOException("vehicle_viewer_inactive") }
        }
        override fun read(): Int { checkCurrent(); return source.read().also { checkCurrent() } }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            checkCurrent(); return source.read(bytes, offset, length).also { checkCurrent() }
        }
        override fun skip(count: Long): Long { checkCurrent(); return source.skip(count).also { checkCurrent() } }
        override fun available(): Int { checkCurrent(); return source.available() }
        override fun close() {
            if (!finished.compareAndSet(false, true)) return
            synchronized(streamsLock) { streams.remove(this) }
            source.close()
        }
    }

    private class LimitedInput(private val source: InputStream, private var remaining: Long) : FilterInputStream(source) {
        override fun read(): Int {
            if (remaining == 0L) return -1
            return source.read().also { require(it >= 0); remaining-- }
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return -1
            return source.read(bytes, offset, minOf(remaining, length.toLong()).toInt()).also {
                require(it > 0); remaining -= it
            }
        }
    }

    private fun resourceMime(raw: String): String = RESOURCE_MIMES.getValue(VehicleAssetUrls.extension(raw))
    private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
        mapOf("X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store"),
        ByteArrayInputStream("vehicle resource blocked".toByteArray(Charsets.UTF_8)))

    companion object {
        private const val ORIGIN = "https://coui-vehicle-art.local"
        private const val MAX_MODEL_BYTES = 60L * 1024 * 1024
        private const val MAX_JSON_BYTES = 8L * 1024 * 1024
        private const val MAX_DEPENDENCIES = 1024
        private val RESOURCE_MIMES = mapOf("bin" to "application/octet-stream", "png" to "image/png",
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif",
            "ktx" to "image/ktx", "ktx2" to "image/ktx2")
        private val ASSETS = mapOf(
            "vehicle-viewer/model-viewer-umd.min.js" to "application/javascript",
            "vehicle-viewer/draco/1.5.6/draco_wasm_wrapper.js" to "application/javascript",
            "vehicle-viewer/draco/1.5.6/draco_decoder.wasm" to "application/wasm",
            "vehicle-viewer/draco/1.5.6/draco_decoder.js" to "application/javascript",
            "vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.js" to "application/javascript",
            "vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.wasm" to "application/wasm",
            "vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js" to "application/javascript",
        ).mapKeys { ORIGIN + "/" + it.key }.mapValues { (key, mime) -> key.removePrefix(ORIGIN + "/") to mime }

        private fun little(bytes: ByteArray, offset: Int): Long = (0..3).fold(0L) { value, n ->
            value or ((bytes[offset + n].toLong() and 255) shl (8 * n))
        }
        private fun readFully(input: InputStream, bytes: ByteArray) {
            var offset = 0
            while (offset < bytes.size) { val read = input.read(bytes, offset, bytes.size - offset); require(read > 0); offset += read }
        }
    }
}
