@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.URLProtocol
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import io.github.lswlc33.zeehocoui.profile.ProfileSocialAvatarHost
import io.github.lswlc33.zeehocoui.profile.profileSocialAvatarUrlAllowed
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateModel
import io.github.lswlc33.zeehocoui.profile.ProfileUpdatePhase
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateSource
import io.github.lswlc33.zeehocoui.updates.CiReleaseCandidate
import io.github.lswlc33.zeehocoui.updates.CiReleasePolicy
import io.github.lswlc33.zeehocoui.updates.CiUpdateChannel
import io.github.lswlc33.zeehocoui.updates.CiUpdatePlatform
import io.github.lswlc33.zeehocoui.updates.StableReleasePolicy
import io.github.lswlc33.zeehocoui.updates.StableReleaseRecord
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import platform.Foundation.NSBundle
import platform.Foundation.NSURL
import platform.UIKit.UIApplication

/**
 * iOS CI prerelease updates are a release-page link only. The unsigned IPA still needs a
 * separately valid Apple signature before installation; this port never downloads or installs it.
 */
public class IosProfileHostPort(
    private val appRepository: AppRepository,
    private val client: HttpClient,
    private val bundle: NSBundle = NSBundle.mainBundle,
) : ProfileHostPort, ProfileSocialAvatarHost {
    private data class CiMetadata(
        val channel: CiUpdateChannel,
        val runId: Long,
        val runAttempt: Int,
        val commit: String,
        val versionCode: Long,
        val versionName: String,
    )

    private val metadata: CiMetadata? = readMetadata()
    private var latestCandidate: CiReleaseCandidate? = null
    private var latestStable: StableReleaseRecord? = null

    /** 正式版读产物仓库清单；测试版仍读 GitHub Releases。 */
    private val stableChannel: Boolean get() = metadata?.channel == CiUpdateChannel.RELEASE

    override val repository: AppRepository get() = appRepository
    override val updatesAvailable: Boolean get() = metadata != null

    /** Only response-projected HTTPS images; this client sends no app bearer token, cookies or redirects. */
    override suspend fun loadProfileSocialAvatar(url: String): ImageBitmap? {
        if (!profileSocialAvatarUrlAllowed(url) || appRepository.state.value.account == null) return null
        val target = runCatching { Url(url) }.getOrNull() ?: return null
        if (target.protocol != URLProtocol.HTTPS || target.port != 443 || !target.user.isNullOrEmpty() ||
            !target.password.isNullOrEmpty() || target.fragment.isNotEmpty()) return null
        val identity = appRepository.captureFeatureIdentity()
        fun current() = appRepository.featureIdentityCurrent(identity)
        return try {
            currentCoroutineContext().ensureActive()
            if (!current()) return null
            client.prepareGet(target) {
                header(HttpHeaders.Accept, "image/png,image/jpeg,image/webp,image/gif")
            }.execute { response ->
                if (response.status.value != 200 || !iosProfileSocialAvatarMimeAllowed(
                        response.headers[HttpHeaders.ContentType].orEmpty())) return@execute null
                val channel = response.bodyAsChannel()
                val bytes = readIosProfileSocialAvatar(response.headers[HttpHeaders.ContentLength]?.toLongOrNull(), ::current) { buffer ->
                    channel.readAvailable(buffer, 0, buffer.size)
                }
                try {
                    val decoded = withContext(Dispatchers.Default) {
                        currentCoroutineContext().ensureActive()
                        if (!current()) throw CancellationException("PROFILE_AVATAR_STALE")
                        val data = Data.makeFromBytes(bytes)
                        try {
                            val codec = Codec.makeFromData(data)
                            try {
                                if (!iosProfileSocialAvatarDimensionsAllowed(codec.imageInfo.width, codec.imageInfo.height)) return@withContext null
                                Image.makeFromEncoded(bytes).toComposeImageBitmap()
                            } finally { codec.close() }
                        } finally { data.close() }
                    }
                    currentCoroutineContext().ensureActive()
                    decoded.takeIf { current() }
                } finally { bytes.fill(0) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    override suspend fun loadProfileSocialImage(url: String): ImageBitmap? = loadProfileSocialAvatar(url)

    private val currentVersion: String
        get() = metadata?.let { "${it.versionName} (${it.versionCode})" }.orEmpty()

    override suspend fun updateStatus(): ProfileUpdateModel {
        val base = ProfileUpdateModel(
            currentVersion = currentVersion,
            ciChannel = metadata != null,
            stableChannel = stableChannel,
            releasePage = "",
        )
        val current = metadata ?: run {
            latestCandidate = null
            latestStable = null
            return base
        }
        if (current.channel == CiUpdateChannel.RELEASE) return stableStatus(base, current)
        return try {
            val candidate = findNewestCandidate(current.channel)
            latestCandidate = candidate?.takeIf {
                CiReleasePolicy.isNewer(it, current.versionCode, current.runId, current.runAttempt)
            }
            val available = latestCandidate
            if (available == null) {
                base.copy(phase = ProfileUpdatePhase.LATEST)
            } else {
                base.copy(
                    phase = ProfileUpdatePhase.AVAILABLE,
                    availableVersion = available.versionName,
                    releaseNotes = available.notes,
                    releasePage = available.releaseUrl,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            latestCandidate = null
            base.copy(phase = ProfileUpdatePhase.FAILED, error = "CI_RELEASE_CHECK_FAILED")
        }
    }

    /** 正式通道：app/version2.json 的本应用条目构建号必须严格大于已安装版本。 */
    private suspend fun stableStatus(base: ProfileUpdateModel, current: CiMetadata): ProfileUpdateModel {
        val record = findNewestStable()
        currentCoroutineContext().ensureActive()
        if (record == null) {
            latestStable = null
            return base.copy(phase = ProfileUpdatePhase.FAILED, error = "STABLE_RELEASE_CHECK_FAILED")
        }
        val available = record.takeIf { StableReleasePolicy.isNewer(it, current.versionCode) }
        latestStable = available
        return if (available == null) {
            base.copy(phase = ProfileUpdatePhase.LATEST)
        } else {
            base.copy(
                phase = ProfileUpdatePhase.AVAILABLE,
                availableVersion = available.versionName,
                releaseNotes = available.notes,
                releasePage = available.url,
            )
        }
    }

    /** Mirrors are tried in order; a manifest that fails validation is skipped, never trusted. */
    private suspend fun findNewestStable(): StableReleaseRecord? {
        for (manifestUrl in StableReleasePolicy.MANIFESTS) {
            currentCoroutineContext().ensureActive()
            try {
                val record = client.prepareGet(manifestUrl) {
                    header(HttpHeaders.Accept, "application/json")
                    header(HttpHeaders.UserAgent, "zeeho-coui-ios")
                }.execute { response ->
                    if (response.status.value !in 200..299) null else StableReleasePolicy.parse(readPage(response))
                }
                if (record != null) return record
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
        }
        return null
    }

    override suspend fun checkUpdate(): ProfileUpdateModel = updateStatus()

    override suspend fun selectUpdateSource(source: ProfileUpdateSource): ProfileUpdateModel = updateStatus()

    /** Opens the matching GitHub release page after an explicit user action. */
    override suspend fun openUpdateRelease(): Boolean = withContext(Dispatchers.Main) {
        if (metadata == null) return@withContext false
        val url = latestCandidate?.releaseUrl ?: latestStable?.url ?: return@withContext false
        val target = NSURL(string = url) ?: return@withContext false
        suspendCancellableCoroutine { continuation ->
            UIApplication.sharedApplication.openURL(
                target,
                options = emptyMap<Any?, Any?>(),
                completionHandler = { opened -> if (continuation.isActive) continuation.resume(opened) },
            )
        }
    }

    private suspend fun findNewestCandidate(installed: CiUpdateChannel): CiReleaseCandidate? {
        var best: CiReleaseCandidate? = null
        for (page in 1..MAX_PAGES) {
            val result = client.prepareGet(CiReleasePolicy.API_URL) {
                parameter("per_page", PAGE_SIZE)
                parameter("page", page)
                header(HttpHeaders.Accept, "application/vnd.github+json")
                header(HttpHeaders.UserAgent, "zeeho-coui-ios")
            }.execute { response ->
                if (response.status.value !in 200..299) throw IllegalStateException("CI_RELEASE_HTTP")
                val body = readPage(response)
                CiReleasePolicy.select(body, CiUpdatePlatform.IOS, installed) to Json.parseToJsonElement(body).jsonArray.size
            }
            val selected = result.first
            val previous = best
            if (selected != null && (previous == null || CiReleasePolicy.isNewer(
                    selected, previous.versionCode, previous.runId, previous.runAttempt))) {
                best = selected
            }
            val count = result.second
            if (count < PAGE_SIZE) break
        }
        return best
    }

    private suspend fun readPage(response: HttpResponse): String {
        response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let {
            if (it > MAX_PAGE_BYTES) throw IllegalStateException("CI_RELEASE_RESPONSE_LIMIT")
        }
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(8192)
        val chunks = mutableListOf<ByteArray>()
        var total = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = channel.readAvailable(buffer, 0, buffer.size)
            if (count < 0) break
            if (count == 0) { yield(); continue }
            if (total + count > MAX_PAGE_BYTES) throw IllegalStateException("CI_RELEASE_RESPONSE_LIMIT")
            total += count
            chunks += buffer.copyOf(count)
        }
        val bytes = ByteArray(total)
        var offset = 0
        for (chunk in chunks) { chunk.copyInto(bytes, offset); offset += chunk.size }
        return bytes.decodeToString()
    }

    private fun readMetadata(): CiMetadata? {
        // Both channels carry CI identity; the channel decides which publishes are acceptable.
        val channel = bundleValue("ZeehoUpdateChannel")?.let(CiUpdateChannel::fromTag) ?: return null
        val runId = bundleValue("ZeehoCiRunId")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val runAttempt = bundleValue("ZeehoCiRunAttempt")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val commit = bundleValue("ZeehoCiCommit")?.takeIf { it.matches(COMMIT_PATTERN) } ?: return null
        val versionCode = bundleValue("ZeehoCiVersionCode")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val versionName = bundleValue("ZeehoCiVersionName")?.takeIf { it.isNotBlank() } ?: return null
        return CiMetadata(channel, runId, runAttempt, commit, versionCode, versionName)
    }

    private fun bundleValue(key: String): String? =
        (bundle.objectForInfoDictionaryKey(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val MAX_PAGES = 10
        const val PAGE_SIZE = 100
        const val MAX_PAGE_BYTES = 2 * 1024 * 1024
        val COMMIT_PATTERN = Regex("^[a-f0-9]{40}$")
    }
}

// Avatar byte boundary. Kept pure so offline tests execute production streaming and allocation limits.
internal const val IOS_PROFILE_AVATAR_MAX_BYTES = 3 * 1024 * 1024

internal fun iosProfileSocialAvatarMimeAllowed(raw: String): Boolean =
    raw.substringBefore(';').trim().lowercase() in setOf("image/png", "image/jpeg", "image/webp", "image/gif")

internal fun iosProfileSocialAvatarDimensionsAllowed(width: Int, height: Int): Boolean =
    width in 1..4096 && height in 1..4096 && width.toLong() * height <= 4_000_000L

internal suspend fun readIosProfileSocialAvatar(
    declaredLength: Long?,
    current: () -> Boolean,
    read: suspend (ByteArray) -> Int,
): ByteArray {
    require(declaredLength == null || declaredLength in 1..IOS_PROFILE_AVATAR_MAX_BYTES.toLong()) { "PROFILE_AVATAR_SIZE" }
    val buffer = ByteArray(8192)
    val chunks = mutableListOf<ByteArray>()
    var total = 0
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!current()) throw CancellationException("PROFILE_AVATAR_STALE")
            val count = read(buffer)
            if (count < 0) break
            if (count == 0) { yield(); continue }
            require(count <= buffer.size && count <= IOS_PROFILE_AVATAR_MAX_BYTES - total) { "PROFILE_AVATAR_SIZE" }
            chunks += buffer.copyOf(count)
            total += count
        }
        require(total > 0 && (declaredLength == null || total.toLong() == declaredLength)) { "PROFILE_AVATAR_SIZE" }
        currentCoroutineContext().ensureActive()
        if (!current()) throw CancellationException("PROFILE_AVATAR_STALE")
        return ByteArray(total).also { output ->
            var offset = 0
            for (chunk in chunks) { chunk.copyInto(output, offset); offset += chunk.size }
        }
    } finally {
        buffer.fill(0)
        chunks.forEach { it.fill(0) }
    }
}
