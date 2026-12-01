package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 车模仓库清单（原版 `js/app/vehicle-style.js` 的 `models/pic3d.json` / `models/pic.json`）。
 *
 * 原版把官方车模和第三方车模都放在公开仓库里，客户端按清单挑一个文件下载；清单里的
 * `origin` 是官方 OSS 地址，仓库副本只是镜像。这里沿用同一份清单与同一条链路：
 * 先读清单，选中条目后优先用 `origin`（官方源），失败再退回仓库镜像。
 */
internal object CouiVehicleRepo {
    /** 与网页端一致的线路顺序：清单优先 GitHub 原始文件，避免 CDN 旧清单遮住刚上架的资源。 */
    private val LIST_BASES = listOf(
        "https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/",
        "https://lswlc33.github.io/zeeho-3d-models/",
        "https://cdn.jsdelivr.net/gh/lswlc33/zeeho-3d-models@main/",
        "https://ghfast.top/https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/",
    )
    private val FILE_BASES = listOf(
        "https://cdn.jsdelivr.net/gh/lswlc33/zeeho-3d-models@main/",
        "https://lswlc33.github.io/zeeho-3d-models/",
        "https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/",
        "https://ghfast.top/https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/",
    )
    private const val LIMIT_3D = 20 * 1024 * 1024
    private const val LIMIT_PIC = 8 * 1024 * 1024

    /** 清单条目：id/名称/文件名/字节数/版本；`origin` 为官方源（可能为空）。 */
    data class Item(
        val id: String,
        val name: String,
        val file: String,
        val size: Long,
        val origin: String,
    )

    /** 拉清单；全部线路都失败时返回 null（界面据此说「仓库不可达」，不显示空列表）。 */
    fun list(channel3d: Boolean): List<Item>? {
        val path = if (channel3d) "models/pic3d.json" else "models/pic.json"
        val limit = 1024 * 1024
        for (base in LIST_BASES) {
            val text = fetchText(base + path, limit) ?: continue
            val root = runCatching { JSONObject(text) }.getOrNull() ?: continue
            val array = root.optJSONArray("items") ?: continue
            val items = (0 until array.length()).mapNotNull { index ->
                val row = array.optJSONObject(index) ?: return@mapNotNull null
                val file = row.optString("file")
                if (file.isBlank()) return@mapNotNull null
                Item(
                    id = row.optString("id").ifBlank { file },
                    name = row.optString("name").ifBlank { file },
                    file = file,
                    size = row.optLong("size", 0L),
                    origin = row.optString("origin").takeIf { it.startsWith("https://") }.orEmpty(),
                )
            }
            if (items.isNotEmpty()) return items
        }
        return null
    }

    /**
     * 候选下载地址：先官方源，再各镜像。界面只需要拿一个能用的地址交给 model-viewer。
     *
     * @param channel3d true=3D 模型（`models/pic3d/`），false=静态立绘（`models/pic/`）
     */
    fun candidates(item: Item, channel3d: Boolean): List<String> {
        val dir = if (channel3d) "models/pic3d/" else "models/pic/"
        val name = item.file.replace("\"", "")
        val mirrors = FILE_BASES.map { it + dir + name }
        val official = listOf(item.origin).filter { it.isNotBlank() }
        // Native interception supplies local CORS headers; official OSS is safe to try first for 3D.
        return (if (channel3d) official + mirrors else mirrors + official).distinct().filter {
            !channel3d || VehicleAssetUrls.parse(it) != null
        }
    }

    /** Persist only a completely downloaded and validated 3D candidate, including external resources.
     * Rendering remains a separate retained viewer state; no header-only probe can select a model.
     */
    fun prepare(context: Context, item: Item, channel3d: Boolean, totalTimeoutMillis: Long = 120_000L,
        isCurrent: () -> Boolean = { true }): String {
        val deadline = System.nanoTime() + totalTimeoutMillis.coerceIn(1, 120_000L) * 1_000_000L
        fun remaining() = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0)
        fun current() = !Thread.currentThread().isInterrupted && remaining() > 0 && isCurrent()
        for (url in candidates(item, channel3d)) {
            if (!current()) return ""
            val valid = if (channel3d) CouiVehicleModelAsset.prepare(context, url,
                timeoutMillis = minOf(45_000L, remaining()), isCurrent = ::current) != null
                else reachable(url, false)
            if (!current()) return ""
            if (valid) return url
        }
        return ""
    }

    /** Picture-channel compatibility probe only; 3D application uses prepare. */
    fun reachable(url: String, channel3d: Boolean): Boolean {
        val limit = if (channel3d) LIMIT_3D else LIMIT_PIC
        var connection: HttpURLConnection? = null
        return try {
            connection = NetworkHttp.open(URL(url), "vehicle_art_probe").apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 15000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", "okhttp/4.9.2")
            }
            // 206 也要接受：部分镜像对首字节范围请求只回 Partial Content。
            val code = connection.responseCode
            if (code != 200 && code != 206) {
                return false
            }
            val length = connection.contentLengthLong
            if (length > 0 && length > limit) return false
            connection.inputStream.use { input ->
                val head = ByteArray(12)
                var read = 0
                // 网络流的一次 read 不保证填满；只凑齐格式头，不下载完整素材。
                while (read < head.size) {
                    val count = input.read(head, read, head.size - read)
                    if (count < 0) return false
                    if (count == 0) {
                        // 防止异常流连续返回 0 时空转；单字节读取仍受连接超时约束。
                        val value = input.read()
                        if (value < 0) return false
                        head[read++] = value.toByte()
                    } else {
                        read += count
                    }
                }
                when {
                    // 仓库 3D 通道沿用 GLB 容器，校验完整 glTF 魔数与版本 2。
                    channel3d -> matches(head, 0, 0x67, 0x6c, 0x54, 0x46, 2, 0, 0, 0)
                    matches(head, 0, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> true
                    matches(head, 0, 0xff, 0xd8, 0xff) -> true
                    else -> matches(head, 0, 0x52, 0x49, 0x46, 0x46) &&
                        matches(head, 8, 0x57, 0x45, 0x42, 0x50)
                }
            }
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    /** Byte.toInt() 会保留符号；格式头按 0..255 的无符号字节比较。 */
    private fun matches(head: ByteArray, start: Int, vararg signature: Int): Boolean =
        signature.indices.all { (head[start + it].toInt() and 0xff) == signature[it] }

    private fun fetchText(address: String, limit: Int): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = NetworkHttp.open(URL(address), "vehicle_catalog").apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 15000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", "okhttp/4.9.2")
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode != 200) return null
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > limit) return null
                    out.write(buffer, 0, count)
                }
                out.toString(Charsets.UTF_8.name())
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}