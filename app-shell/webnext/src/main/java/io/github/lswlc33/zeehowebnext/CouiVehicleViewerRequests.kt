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
    url: String,
    private val vin: String,
    private val isCurrent: () -> Boolean,
) : Closeable {
    private val app = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val streamsLock = Any()
    private val streams = mutableSetOf<GuardedStream>()
    private val modelLock = Any()
    @Volatile private var activeUrl: String = url
    @Volatile private var model: Model? = null
    private data class Model(val file: File, val mime: String, val dependencies: Set<String>)

    /** Hot-swap the allowed model URL when reusing an already-booted model-viewer WebView. */
    fun updateUrl(newUrl: String) {
        synchronized(modelLock) {
            activeUrl = newUrl
            model = null
        }
    }

    fun intercept(request: WebResourceRequest): WebResourceResponse = try {
        if (!current() || request.isForMainFrame || request.method != "GET") blocked()
        else {
            val raw = request.url.toString()
            val asset = ASSETS[raw]
            when {
                asset != null -> {
                    val bytes = readCachedAsset(app, asset.first)
                    response(ByteArrayInputStream(bytes), asset.second,
                        if (asset.second == "application/javascript") "UTF-8" else null,
                        bytes.size.toLong(), cacheable = true)
                }
                raw == activeUrl -> {
                    val loaded = loadModel(raw)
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

    private fun loadModel(targetUrl: String): Model? = synchronized(modelLock) {
        if (!current() || targetUrl != activeUrl) return@synchronized null
        // A retained viewer can outlive the cache's File delivery pin. Re-enter the cache for
        // each actual model request; never reopen a long-retained path or reuse stale dependencies.
        model = null
        val local = targetUrl == CouiVehicleArtStore.localUrlFor(vin, true)
        val owner = if (local) CouiAccountRetention.vehicleKey(app, vin) ?: return@synchronized null else null
        if (!local && VehicleAssetUrls.parse(targetUrl) == null) return@synchronized null
        val binary = local || VehicleAssetUrls.extension(targetUrl) == "glb"
        if (!binary && VehicleAssetUrls.extension(targetUrl) != "gltf") return@synchronized null
        val diskModel = when {
            local -> CouiVehicleArtStore.stream(app, vin, true) ?: return@synchronized null
            binary -> CouiVehicleAssetCache.cachedPreset(app, targetUrl)
            else -> null
        }
        if (!current() || local && CouiAccountRetention.vehicleKey(app, vin) != owner) return@synchronized null
        // Previously cached presets can contain the original charging accessories. Never rewrite the source.
        val prepared = if (diskModel != null) {
            val body = CouiVehicleModelBody.prepare(diskModel, true, File(app.filesDir, "vehicle-model-derived"))
                ?: return@synchronized null
            val dependencies = CouiVehicleModelAsset.dependencies(body, targetUrl, true) ?: return@synchronized null
            CouiVehicleModelAsset.Prepared(body, true, dependencies)
        } else CouiVehicleModelAsset.prepare(app, targetUrl, isCurrent = ::current) ?: return@synchronized null
        if (!current() || local && CouiAccountRetention.vehicleKey(app, vin) != owner) return@synchronized null
        val (file, _, dependencies) = prepared
        if (diskModel == null && binary && dependencies.isEmpty()) {
            runCatching { CouiVehicleAssetCache.storePreset(app, targetUrl, file.readBytes()) }
        }
        Model(file, if (binary) "model/gltf-binary" else "model/gltf+json", dependencies)
            .also { model = it }
    }

    private fun response(input: InputStream, mime: String, encoding: String?, length: Long? = null, cacheable: Boolean = false): WebResourceResponse {
        if (!current()) { input.close(); return blocked() }
        val guarded = GuardedStream(input)
        val accepted = synchronized(streamsLock) {
            if (closed.get()) false else { streams.add(guarded); true }
        }
        if (!accepted || !current()) { guarded.close(); return blocked() }
        val headers = mutableMapOf("Access-Control-Allow-Origin" to ORIGIN,
            "X-Content-Type-Options" to "nosniff",
            "Cache-Control" to if (cacheable) "public, max-age=86400" else "no-store")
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

    private fun resourceMime(raw: String): String = RESOURCE_MIMES.getValue(VehicleAssetUrls.extension(raw))
    private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
        mapOf("X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store"),
        ByteArrayInputStream("vehicle resource blocked".toByteArray(Charsets.UTF_8)))

    companion object {
        private const val ORIGIN = "https://coui-vehicle-art.local"
        private val ASSET_BYTES = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

        fun warmAssets(app: Context) {
            runCatching { readCachedAsset(app.applicationContext, "vehicle-viewer/model-viewer-umd.min.js") }
        }

        private fun readCachedAsset(app: Context, path: String): ByteArray =
            ASSET_BYTES.computeIfAbsent(path) { key -> app.assets.open(key).use { it.readBytes() } }
        private const val MAX_MODEL_BYTES = 60L * 1024 * 1024
        private const val MAX_JSON_BYTES = 8L * 1024 * 1024
        private const val MAX_DEPENDENCIES = 1024
        private val RESOURCE_MIMES = mapOf("bin" to "application/octet-stream", "png" to "image/png",
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif",
            "ktx" to "image/ktx", "ktx2" to "image/ktx2")
        // draco_decoder.js (JS fallback, minSdk=26 WebView supports WASM) and basis_transcoder.*
        // (no KHR_texture_basisu models) are excluded from the APK in build.gradle.kts.
        private val ASSETS = mapOf(
            "vehicle-viewer/model-viewer-umd.min.js" to "application/javascript",
            "vehicle-viewer/draco/1.5.6/draco_wasm_wrapper.js" to "application/javascript",
            "vehicle-viewer/draco/1.5.6/draco_decoder.wasm" to "application/wasm",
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
