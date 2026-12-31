package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.net.URI

/** One complete-download/validation path shared by repository application and the retained viewer. */
internal object CouiVehicleModelAsset {
    data class Prepared(val file: File, val binary: Boolean, val dependencies: Set<String>)
    val resourceMimes = mapOf("bin" to "application/octet-stream", "png" to "image/png",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif",
        "ktx" to "image/ktx", "ktx2" to "image/ktx2")

    fun dependencies(file: File, url: String, binary: Boolean): Set<String>? = try {
        val root = CouiVehicleModelBody.document(file, binary).root
        val result = linkedSetOf<String>()
        var count = 0
        for (key in listOf("buffers", "images")) {
            if (!root.containsKey(key)) continue
            val rows = root[key] as? List<*> ?: error("model_resources")
            for (entry in rows) {
                require(++count <= 1024)
                val row = entry as? Map<*, *> ?: error("model_resource")
                if (!row.containsKey("uri")) continue
                val uri = row["uri"] as? String ?: error("model_uri")
                require(uri.isNotBlank() && uri.length <= 16_384)
                if (uri.startsWith("data:")) {
                    require(Regex("data:(?:application/(?:octet-stream|gltf-buffer)|image/(?:png|jpeg|webp|gif|ktx|ktx2));base64,[A-Za-z0-9+/]*={0,2}").matches(uri))
                    continue
                }
                val resolved = URI(url).resolve(URI(uri)).normalize().toASCIIString()
                require(VehicleAssetUrls.parse(resolved) != null && VehicleAssetUrls.extension(resolved) in resourceMimes)
                result.add(resolved)
            }
        }
        result
    } catch (_: Exception) { null }

    fun prepare(context: Context, url: String, timeoutMillis: Long = 120_000L,
        isCurrent: () -> Boolean = { true }): Prepared? = try {
        val binary = when (VehicleAssetUrls.extension(url)) { "glb" -> true; "gltf" -> false; else -> return null }
        if (VehicleAssetUrls.parse(url) == null) return null
        val deadline = System.nanoTime() + timeoutMillis.coerceIn(1, 120_000) * 1_000_000L
        fun remaining() = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0)
        fun current() = !Thread.currentThread().isInterrupted && remaining() > 0 && isCurrent()
        if (!current()) return null
        val app = context.applicationContext
        val raw = CouiVehicleAssetCache.file(app, url, CouiVehicleAssetCache.Kind.Model, remaining()) ?: return null
        if (!current()) return null
        val file = CouiVehicleModelBody.prepare(raw, binary, File(app.filesDir, "vehicle-model-derived")) ?: return null
        if (!current()) return null
        val dependencies = dependencies(file, url, binary) ?: return null
        // Missing/unsafe external buffers and textures fail this candidate before persisting selection.
        for (dependency in dependencies) {
            if (!current() || CouiVehicleAssetCache.file(app, dependency, CouiVehicleAssetCache.Kind.Resource, remaining()) == null) return null
        }
        if (current()) Prepared(file, binary, dependencies) else null
    } catch (_: Exception) { null }
}
