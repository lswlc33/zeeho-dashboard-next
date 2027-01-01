package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.FirmwareFile
import io.github.lswlc33.zeehocoui.platform.PlatformFileExchange
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.*
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal const val firmwareLimit = 512L * 1024 * 1024
internal const val stockFeedUrl = "https://cdn.jsdelivr.net/gh/wintsa123/zeeho-firmware@gh-pages/docs/subscriptions/stock.json"
internal const val wsFeedUrl = "https://cdn.jsdelivr.net/gh/wintsa123/zeeho-firmware@gh-pages/docs/subscriptions/ws.json"
private fun currentFeedUrl(url: String) = when (url) {
    "https://zeeho-firmware.pages.dev/subscriptions/stock.json" -> stockFeedUrl
    "https://zeeho-firmware.pages.dev/subscriptions/ws.json" -> wsFeedUrl
    else -> url
}
private val shaPattern = Regex("[a-f0-9]{64}")
internal val firmwareNamePattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")

@Serializable
internal data class FirmwareSource(
    val url: String, val name: String, val enabled: Boolean = true, val useFeedName: Boolean = true,
)
internal data class FirmwareFeed(val name: String, val packages: List<AndroidDeviceFirmwarePackage>)

internal fun storedFirmwareSources(value: String): List<FirmwareSource> =
    if (value.isEmpty()) listOf(FirmwareSource(wsFeedUrl, "WS 固件"))
    else (runCatching { Json.decodeFromString<List<FirmwareSource>>(value) }.getOrNull()
        ?: value.lines().mapNotNull { url -> firmwareHost(url)?.let { FirmwareSource(url, it) } })
        .map { it.copy(url = currentFeedUrl(it.url)) }
        .filter { it.url != stockFeedUrl && firmwareHost(it.url) != null }.distinctBy { it.url }.take(8)

internal fun firmwareHost(raw: String): String? {
    if (raw.length > 4096 || !raw.startsWith("https://") || raw.any { it <= ' ' || it.code == 127 || it == '\\' }) return null
    val target = runCatching { Url(raw) }.getOrNull() ?: return null
    return target.host.takeIf {
        target.protocol == URLProtocol.HTTPS && target.port == 443 && target.user == null &&
            target.password == null && target.fragment.isEmpty() && it.matches(Regex("[a-zA-Z0-9.-]+\\.[A-Za-z]{2,}"))
    }
}

internal fun firmwareFeed(json: String, model: String): FirmwareFeed {
    val root = Json.parseToJsonElement(json).jsonObject
    val name = root.text("name").trim()
    require(name.length in 1..60 && name.none(Char::isISOControl))
    val rows = root.getValue("packages").jsonArray
    require(rows.size <= 100)
    val packages = rows.map { element ->
        val row = element.jsonObject
        val models = (row["models"] as? JsonArray)?.map { it.jsonPrimitive.content.uppercase() }
            ?: listOf(row.text("model").uppercase())
        require(models.isNotEmpty() && models.all { it.matches(Regex("[A-Z0-9_-]{1,24}")) })
        val version = row.text("version")
        val pkg = androidDeviceFirmwarePackages(row).single()
        require(firmwareVersion(version) != null && version.length <= 48)
        require(firmwareNamePattern.matches(pkg.name))
        require(pkg.sizeBytes != null && pkg.sizeBytes in 1..firmwareLimit)
        require(shaPattern.matches(pkg.sha256) && firmwareHost(pkg.url) != null)
        pkg.copy(version = version, models = models, testStatus = row.text("testStatus").take(240),
            localOnly = row["localOnly"] == JsonPrimitive(true))
    }.filter { model in it.models }
    return FirmwareFeed(name, sortedFirmware(packages.distinctBy { it.sha256 }))
}

internal suspend fun HttpClient.fetchFirmware(
    url: String, size: Long?, limit: Long, requireLength: Boolean = false,
    write: (ByteArray, Int) -> Unit,
) = withTimeout(if (limit == firmwareLimit) 900_000L else 15_000L) {
    var target = url
    repeat(6) {
        val host = requireNotNull(firmwareHost(target))
        val next = prepareGet(target) {
            headers.append(HttpHeaders.CacheControl, "no-cache, no-store")
            headers.append(HttpHeaders.Pragma, "no-cache")
        }.execute { response ->
            if (response.status.value in setOf(301, 302, 303, 307, 308)) {
                require(limit == firmwareLimit) { "Unexpected subscription redirect" }
                val location = requireNotNull(response.headers[HttpHeaders.Location])
                return@execute if (location.startsWith("/") && !location.startsWith("//")) "https://$host$location" else location
            }
            require(response.status.value == 200 && response.headers[HttpHeaders.ContentType]?.contains("text/html", true) != true)
            val length = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (requireLength && size == null && length == null) throw AppFailure("DEVICE_PACKAGE_INVALID")
            if (length != null && (length !in 1..limit || size != null && length != size)) {
                if (limit == firmwareLimit) throw AppFailure("DEVICE_PACKAGE_INVALID")
                throw IllegalArgumentException("Invalid subscription size")
            }
            val input = response.bodyAsChannel()
            val buffer = ByteArray(65536)
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.readAvailable(buffer, 0, buffer.size)
                if (count < 0) break
                if (count == 0) { yield(); continue }
                total += count
                require(total <= limit)
                if (size != null && total > size) throw AppFailure("DEVICE_PACKAGE_INVALID")
                write(buffer, count)
            }
            if (total == 0L || size != null && total != size || length != null && total != length) {
                if (limit == firmwareLimit) throw AppFailure("DEVICE_PACKAGE_INVALID")
                throw IllegalArgumentException("Invalid subscription size")
            }
            null
        }
        if (next == null) return@withTimeout
        target = next
    }
    error("Too many redirects")
}

internal suspend fun HttpClient.readFirmwareFeed(url: String, model: String) = withContext(Dispatchers.Default) {
    val buffer = ByteArray(256 * 1024)
    var offset = 0
    fetchFirmware(url, null, buffer.size.toLong()) { bytes, count ->
        bytes.copyInto(buffer, offset, 0, count)
        offset += count
    }
    firmwareFeed(buffer.decodeToString(0, offset, throwOnInvalidSequence = true), model)
}

private val versionPattern = Regex("(?<![A-Z0-9])(?:[A-Z]+\\.?)?[0-9]+(?:\\.[0-9]+)+(?![0-9])")
internal fun firmwareVersionIn(text: String): String = versionPattern.find(text.uppercase())?.value.orEmpty()

private data class FirmwareVersion(val family: String, val parts: List<Int>) : Comparable<FirmwareVersion> {
    override fun compareTo(other: FirmwareVersion): Int {
        for (index in 0 until maxOf(parts.size, other.parts.size)) {
            val result = parts.getOrElse(index) { 0 }.compareTo(other.parts.getOrElse(index) { 0 })
            if (result != 0) return result
        }
        return family.compareTo(other.family)
    }
}

private fun firmwareVersion(value: String): FirmwareVersion? {
    val match = Regex("([A-Z]*\\.?)([0-9]+(?:\\.[0-9]+)+)").matchEntire(value.trim().uppercase()) ?: return null
    val parts = match.groupValues[2].split('.').map { it.toIntOrNull() ?: return null }
    return FirmwareVersion(match.groupValues[1].trimEnd('.'), parts.dropLastWhile { it == 0 })
}

internal enum class FirmwareVersionStatus { New, Current, History, Available }

internal fun firmwareVersionStatus(candidate: String, installed: String): FirmwareVersionStatus {
    val next = firmwareVersion(candidate)
    val current = firmwareVersion(firmwareVersionIn(installed))
    return when {
        next == null || current == null || next.family != current.family -> FirmwareVersionStatus.Available
        next == current -> FirmwareVersionStatus.Current
        next > current -> FirmwareVersionStatus.New
        else -> FirmwareVersionStatus.History
    }
}

internal fun sortedFirmware(packages: List<AndroidDeviceFirmwarePackage>) = packages.sortedWith(
    compareByDescending<AndroidDeviceFirmwarePackage> { firmwareVersion(it.version) }.thenBy { it.name },
)

internal fun mergeOfficialFirmware(
    official: List<AndroidDeviceFirmwarePackage>, stock: List<AndroidDeviceFirmwarePackage>, model: String,
): List<AndroidDeviceFirmwarePackage> {
    fun fingerprint(pkg: AndroidDeviceFirmwarePackage) = firmwareVersion(pkg.version)?.let { version ->
        pkg.sizeBytes?.let { size -> listOf(model, version, pkg.name.lowercase(), size) }
    }
    val archive = stock.map { it.copy(archive = true) }
    val merged = mutableListOf<AndroidDeviceFirmwarePackage>()
    for (candidate in (official.map { it.copy(models = listOfNotNull(model.takeIf(String::isNotBlank))) } + archive)
        .map { it.copy(sha256 = it.sha256.takeIf(shaPattern::matches).orEmpty(), url = it.url.takeIf { url -> firmwareHost(url) != null }.orEmpty()) }
        .sortedByDescending { it.sha256.isNotBlank() }) {
        val digestMatch = merged.indexOfFirst { candidate.sha256.isNotBlank() && it.sha256 == candidate.sha256 }
        val fallbackMatches = if (digestMatch >= 0) emptyList() else merged.indices.filter { index ->
            val other = merged[index]
            (candidate.sha256.isBlank() || other.sha256.isBlank()) &&
                fingerprint(candidate)?.let { it == fingerprint(other) } == true
        }
        val index = if (digestMatch >= 0) digestMatch else fallbackMatches.singleOrNull() ?: -1
        if (index < 0) {
            merged.add(candidate)
            continue
        }
        val other = merged[index]
        val (preferred, fallback) = if (other.archive && !candidate.archive) candidate to other else other to candidate
        val url = preferred.url.ifBlank { fallback.url }
        merged[index] = preferred.copy(
            url = url, sha256 = preferred.sha256.ifBlank { fallback.sha256 },
            version = preferred.version.ifBlank { fallback.version }, sizeBytes = preferred.sizeBytes ?: fallback.sizeBytes,
            notes = preferred.notes.ifBlank { fallback.notes }, testStatus = preferred.testStatus.ifBlank { fallback.testStatus },
            localOnly = preferred.localOnly || fallback.localOnly,
            archive = preferred.archive || preferred.url.isBlank() && fallback.archive,
            mirrors = (preferred.mirrors + fallback.url + fallback.mirrors).filter { it.isNotBlank() && it != url }.distinct(),
        )
    }
    return sortedFirmware(merged)
}

internal data class DownloadedFirmware(
    val identity: AppFeatureIdentity, val pkg: AndroidDeviceFirmwarePackage, val source: String, val file: FirmwareFile,
)

internal data class OfficialFirmware(val model: String, val metadata: DeviceFirmwareMetadata, val result: String)

internal class FirmwareCenter(private val files: PlatformFileExchange?, val activeRoute: () -> String) {
    var sources by mutableStateOf(storedFirmwareSources(files?.firmwareSources.orEmpty()))
        private set
    val feeds = mutableStateMapOf<Pair<String, String>, FirmwareFeed?>()
    var lastOfficial by mutableStateOf<Pair<AppFeatureIdentity, OfficialFirmware>?>(null)
    var downloadInProgress by mutableStateOf(false)

    fun saveSources(next: List<FirmwareSource>) {
        checkNotNull(files).firmwareSources = Json.encodeToString(next)
        sources = next
        feeds.keys.filter { (_, url) -> url != stockFeedUrl && next.none { it.url == url } }.forEach { feeds.remove(it) }
    }

    fun saveSource(previousUrl: String?, address: String, title: String): FirmwareSource? {
        val url = currentFeedUrl(address.trim())
        val host = firmwareHost(url) ?: return null
        val name = title.trim()
        if (url == stockFeedUrl || sources.any { it.url == url && url != previousUrl } ||
            name.length > 60 || name.any(Char::isISOControl)) return null
        val previous = sources.firstOrNull { it.url == previousUrl }
        if (previous == null && (previousUrl != null || sources.size >= 8)) return null
        val autoName = name.isBlank() || previous?.useFeedName == true && name == previous.name
        val label = if (autoName) previous?.takeIf { it.url == url && it.useFeedName }?.name ?: host else name
        val source = FirmwareSource(url, label, enabled = previous?.enabled ?: true, useFeedName = autoName)
        saveSources(if (previous == null) sources + source else sources.map { if (it == previous) source else it })
        return source
    }

    fun recordFeed(model: String, url: String, feed: FirmwareFeed?) {
        if (url != stockFeedUrl && sources.none { it.url == url }) return
        feeds[model to url] = feed
        if (feed != null && sources.any { it.url == url && it.useFeedName && it.name != feed.name }) {
            saveSources(sources.map { if (it.url == url && it.useFeedName) it.copy(name = feed.name) else it })
        }
    }

    private var pending: DownloadedFirmware? = null
    fun stage(download: DownloadedFirmware) { clear(); pending = download }
    fun take(identity: AppFeatureIdentity?): DownloadedFirmware? {
        val result = pending ?: return null
        pending = null
        return result.takeIf { it.identity == identity } ?: run { result.file.discard(); null }
    }
    fun clear() { pending?.file?.discard(); pending = null }
}

internal val LocalFirmwareCenter = staticCompositionLocalOf<FirmwareCenter?> { null }
internal val LocalFirmwareBackHandler = staticCompositionLocalOf<((() -> Unit)?) -> Unit> { {} }
