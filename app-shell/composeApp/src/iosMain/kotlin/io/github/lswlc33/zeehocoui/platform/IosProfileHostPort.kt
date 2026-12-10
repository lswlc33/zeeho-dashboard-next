@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateModel
import io.github.lswlc33.zeehocoui.profile.ProfileUpdatePhase
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateSource
import io.github.lswlc33.zeehocoui.updates.CiReleaseCandidate
import io.github.lswlc33.zeehocoui.updates.CiReleasePolicy
import io.github.lswlc33.zeehocoui.updates.CiUpdatePlatform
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
) : ProfileHostPort {
    private data class CiMetadata(
        val runId: Long,
        val runAttempt: Int,
        val commit: String,
        val versionCode: Long,
        val versionName: String,
    )

    private val metadata: CiMetadata? = readMetadata()
    private var latestCandidate: CiReleaseCandidate? = null

    override val repository: AppRepository? get() = appRepository.takeIf { metadata != null }
    override val updatesAvailable: Boolean get() = metadata != null

    private val currentVersion: String
        get() = metadata?.let { "${it.versionName} (${it.versionCode})" }.orEmpty()

    override suspend fun updateStatus(): ProfileUpdateModel {
        val base = ProfileUpdateModel(
            currentVersion = currentVersion,
            ciChannel = metadata != null,
            releasePage = "",
        )
        val current = metadata ?: run {
            latestCandidate = null
            return base
        }
        return try {
            val candidate = findNewestCandidate()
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

    override suspend fun checkUpdate(): ProfileUpdateModel = updateStatus()

    override suspend fun selectUpdateSource(source: ProfileUpdateSource): ProfileUpdateModel = updateStatus()

    /** Opens the matching GitHub release page after an explicit user action. */
    override suspend fun openUpdateRelease(): Boolean = withContext(Dispatchers.Main) {
        if (metadata == null) return@withContext false
        val url = latestCandidate?.releaseUrl ?: return@withContext false
        val target = NSURL(string = url) ?: return@withContext false
        suspendCancellableCoroutine { continuation ->
            UIApplication.sharedApplication.openURL(
                target,
                options = emptyMap<Any?, Any?>(),
                completionHandler = { opened -> if (continuation.isActive) continuation.resume(opened) },
            )
        }
    }

    private suspend fun findNewestCandidate(): CiReleaseCandidate? {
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
                CiReleasePolicy.select(body, CiUpdatePlatform.IOS) to Json.parseToJsonElement(body).jsonArray.size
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
        if (bundleValue("ZeehoUpdateChannel") != "prerelease") return null
        val runId = bundleValue("ZeehoCiRunId")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val runAttempt = bundleValue("ZeehoCiRunAttempt")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val commit = bundleValue("ZeehoCiCommit")?.takeIf { it.matches(COMMIT_PATTERN) } ?: return null
        val versionCode = bundleValue("ZeehoCiVersionCode")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val versionName = bundleValue("ZeehoCiVersionName")?.takeIf { it.isNotBlank() } ?: return null
        return CiMetadata(runId, runAttempt, commit, versionCode, versionName)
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
