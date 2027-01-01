package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.text
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.json.*
import okio.Buffer
import org.jetbrains.skia.Image

private fun allowedWallpaperUrl(raw: String): Url {
    val url = Url(raw)
    require(raw.length <= 8192 && url.protocol == URLProtocol.HTTPS && url.port == 443 &&
        url.host in setOf("oss-cfmoto-private.zeehoev.com", "zeeho-user.oss-cn-hangzhou.aliyuncs.com") &&
        url.user.isNullOrEmpty() && url.password.isNullOrEmpty() && url.fragment.isEmpty())
    return url
}

// The iOS client disables native and Ktor redirects, cookies, credential storage and caching.
private suspend fun HttpClient.wallpaperDownload(
    raw: String, expected: Int?, progress: (Int) -> Unit,
): ByteArray {
    var url = allowedWallpaperUrl(raw)
    repeat(5) {
        val bytes = prepareGet(url) { header(HttpHeaders.AcceptEncoding, "identity") }.execute { response ->
            if (response.status.value in setOf(301, 302, 303, 307, 308)) {
                val location = requireNotNull(response.headers[HttpHeaders.Location])
                url = allowedWallpaperUrl(URLBuilder(url).takeFrom(location).buildString())
                return@execute null
            }
            require(response.status.value == 200)
            require(response.headers[HttpHeaders.ContentEncoding]?.equals("identity", true) != false)
            val length = response.headers[HttpHeaders.ContentLength]?.toInt()
            require(length == null || (length in 1..WALLPAPER_LIMIT && (expected == null || expected == length)))
            val total = expected ?: length
            val body = response.bodyAsChannel()
            val buffer = Buffer()
            val chunk = ByteArray(32768)
            while (true) {
                val read = body.readAvailable(chunk, 0, chunk.size)
                if (read < 0) break
                if (read == 0) { yield(); continue }
                require(buffer.size + read <= (total ?: WALLPAPER_LIMIT))
                buffer.write(chunk, 0, read)
                progress(if (total == null) 0 else (buffer.size * 99 / total).toInt())
            }
            require(buffer.size > 0 && (total == null || total.toLong() == buffer.size))
            buffer.readByteArray()
        }
        if (bytes != null) return bytes
    }
    error("Too many wallpaper redirects")
}

internal suspend fun prepareIosWallpaper(
    client: HttpClient, spec: JsonObject, main: MediaAsset?, speed: MediaAsset?, progress: (Int) -> Unit,
): IosWallpaperPackage {
    val local = main != null || speed != null
    val slot = spec.text("wallpaperNum")
    val display = spec.text("displayWallpaperSet")
    val name: String
    val downloaded: ByteArray?
    if (local) {
        name = spec.text("fileName")
        require(name == "local-wallpaper.zip" && spec.text("url").isEmpty() && "md5" !in spec && "fileSize" !in spec)
        require(slot.matches(Regex("[1-9]|10")) && display == "1")
        for ((key, asset) in listOf("main" to main, "speed" to speed)) {
            require(spec.getValue(key + "Width").jsonPrimitive.int == (asset?.width ?: 0))
            require(spec.getValue(key + "Height").jsonPrimitive.int == (asset?.height ?: 0))
        }
        downloaded = null
    } else {
        val url = spec.text("url")
        val path = allowedWallpaperUrl(url).encodedPath
        require(path.endsWith(".zip", true))
        name = spec.text("fileName").ifEmpty { path.substringAfterLast('/').decodeURLPart() }
        val expected = spec["fileSize"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.int
        require(expected == null || expected in 1..WALLPAPER_LIMIT)
        downloaded = client.wallpaperDownload(url, expected, progress)
    }
    return withContext(Dispatchers.Default) {
        val bytes = downloaded ?: iosWallpaperZip(main?.bytes, speed?.bytes)
        val hash = IosAppPlatform().digest("MD5", bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val expectedHash = spec.text("md5")
        require(expectedHash.isEmpty() || hash.equals(expectedHash, ignoreCase = true))
        bytes.checkIosWallpaperZip { file, extracted ->
            ensureActive()
            val image = Image.makeFromEncoded(extracted)
            try {
                require(image.width in 1..8192 && image.height in 1..8192 && image.width * image.height <= 16777216)
                if (local) {
                    val layer = checkNotNull(if (file == "2.png") main else speed)
                    require(image.width == layer.width && image.height == layer.height)
                }
            } finally { image.close() }
        }
        IosWallpaperPackage(name, bytes, hash, slot, display)
    }
}
