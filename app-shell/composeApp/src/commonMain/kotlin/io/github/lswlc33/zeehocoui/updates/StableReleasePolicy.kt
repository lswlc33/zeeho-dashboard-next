package io.github.lswlc33.zeehocoui.updates

import io.ktor.http.Url
import io.ktor.http.URLProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One published 正式版 record read from the artifact repository's app/version2.json. */
public data class StableReleaseRecord(
    val versionCode: Long,
    val versionName: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String,
) {
    override fun toString(): String = "StableReleaseRecord(versionCode=$versionCode,bytes=$sizeBytes,redacted)"
}

/**
 * 正式通道的更新源是产物仓库 zeeho-3d-models 的 app/version2.json —— AltStore 风格源文件，
 * 里头按 bundleIdentifier 列出应用条目。GitHub Releases 只承载测试通道，正式版必须能在产物仓库
 * 离线核对（条目 + IPA + URL 里的 ?sha256= 摘要 + 大小）。清单无效就是“检查失败”，不会被当成
 * “已是最新”。
 */
public object StableReleasePolicy {
    public const val PACKAGE_NAME: String = "io.github.lswlc33.zeehocoui.ios"
    public val MANIFESTS: List<String> = listOf(
        "https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/app/version2.json",
        "https://lswlc33.github.io/zeeho-3d-models/app/version2.json",
        "https://cdn.jsdelivr.net/gh/lswlc33/zeeho-3d-models@main/app/version2.json",
    )

    private const val MAX_BODY_CHARS = 128 * 1024
    private const val MAX_NOTES_CHARS = 16 * 1024
    private const val MAX_URL_CHARS = 1024
    private const val MAX_BYTES = 512L * 1024 * 1024
    private const val MAX_VERSION_CODE = 2_100_000_000L
    private const val MAX_VERSIONS = 30
    private val versionNamePattern = Regex("^[0-9][A-Za-z0-9._+-]{0,39}$")
    private val digestPattern = Regex("^[a-fA-F0-9]{64}$")

    /** 下载地址只接受这些主机；默认是产物仓库的 CF 源，其余为同一仓库的镜像。 */
    private val hosts = setOf(
        "zhb.xn--fiqz59cpva341l.top",
        "lswlc33.github.io",
        "raw.githubusercontent.com",
        "cdn.jsdelivr.net",
    )

    public fun parse(body: String): StableReleaseRecord? {
        require(body.length <= MAX_BODY_CHARS) { "STABLE_MANIFEST_LIMIT" }
        val source = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null } ?: return null
        val apps = source["apps"] as? JsonArray ?: return null
        val entries = apps.filterIsInstance<JsonObject>().filter { it.string("bundleIdentifier") == PACKAGE_NAME }
        // 同名条目重复说明清单被写坏了，按整条作废处理，不猜该用哪一个。
        if (entries.size != 1) return null
        val app = entries.single()
        val versionName = app.string("version")?.takeIf { versionNamePattern.matches(it) } ?: return null
        val versions = (app["versions"] as? JsonArray)?.filterIsInstance<JsonObject>()?.take(MAX_VERSIONS).orEmpty()
        val versionCode = (app.string("buildVersion")?.toLongOrNull()
            ?: versions.mapNotNull { it.string("buildVersion")?.toLongOrNull() }.maxOrNull())
            ?.takeIf { it in 1..MAX_VERSION_CODE } ?: return null
        val current = versions.firstOrNull { it.string("buildVersion")?.toLongOrNull() == versionCode }
        val url = (app.string("downloadURL") ?: current?.string("downloadURL"))?.let(::acceptedIpaUrl) ?: return null
        val sha256 = digestOf(url) ?: return null
        val size = (app.long("size") ?: current?.long("size"))?.takeIf { it in 1..MAX_BYTES } ?: return null
        if (current != null) {
            val currentSize = current.long("size")
            val currentUrl = current.string("downloadURL")
            if (currentSize != null && currentSize != size) return null
            if (currentUrl != null && currentUrl != url) return null
        }
        val notes = (current?.string("localizedDescription")
            ?: app.string("versionDescription")
            ?: app.string("localizedDescription"))
            ?.takeIf { it.length <= MAX_NOTES_CHARS } ?: return null
        return StableReleaseRecord(versionCode, versionName, url, sha256, size, notes)
    }

    /** A stable install only moves forward; an equal build is "already latest". */
    public fun isNewer(record: StableReleaseRecord, currentVersionCode: Long): Boolean =
        currentVersionCode in 1..MAX_VERSION_CODE && record.versionCode > currentVersionCode

    /** https + 443 + 允许的主机 + .ipa 路径；查询串只允许 sha256 摘要。 */
    private fun acceptedIpaUrl(raw: String): String? {
        if (raw.length > MAX_URL_CHARS) return null
        val target = runCatching { Url(raw) }.getOrNull() ?: return null
        if (target.protocol != URLProtocol.HTTPS || target.port != 443) return null
        if (target.host !in hosts) return null
        if (!target.user.isNullOrEmpty() || !target.password.isNullOrEmpty()) return null
        if (target.fragment.isNotEmpty()) return null
        if (!target.encodedPath.endsWith(".ipa")) return null
        if (target.parameters.names() != setOf("sha256")) return null
        return raw
    }

    private fun digestOf(raw: String): String? {
        val target = runCatching { Url(raw) }.getOrNull() ?: return null
        val digest = target.parameters["sha256"]?.takeIf { digestPattern.matches(it) } ?: return null
        return digest.lowercase()
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
}
