package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.platform.ProfileHostPort
import io.github.lswlc33.zeehocoui.profile.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jetbrains.compose.resources.getString
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.profile_feedback_update_check_only

/** Activity root injects this port; Android only supplies facts, never a native Profile page. */
@Composable
fun rememberAndroidProfileHostPort(repository: AppRepository): ProfileHostPort {
    val context = LocalContext.current
    val activity = remember(context) { profileActivity(context) }
    return remember(activity, repository) { AndroidProfileHostPort(activity, repository) }
}

private fun profileActivity(context: Context): Activity? {
    var current = context
    repeat(16) {
        if (current is Activity) return current as Activity
        val wrapper = current as? ContextWrapper ?: return null
        val next = wrapper.baseContext
        if (next === current) return null
        current = next
    }
    return null
}

private class AndroidProfileHostPort(private val activity: Activity?, override val repository: AppRepository) : ProfileHostPort, ProfileSocialAvatarHost {
    override suspend fun loadProfileSocialAvatar(url: String): ImageBitmap? = loadSocialImage(url, avatar = true)

    override suspend fun loadProfileSocialImage(url: String): ImageBitmap? = loadSocialImage(url, avatar = false)

    private suspend fun loadSocialImage(url: String, avatar: Boolean): ImageBitmap? {
        val host = activity ?: return null
        if (!updatesAvailable) return null
        val identity = repository.captureFeatureIdentity()
        return withContext(Dispatchers.IO) {
            if (!repository.featureIdentityCurrent(identity) || VehicleAssetUrls.parse(url) == null) return@withContext null
            val bitmap = (if (avatar) HomeVehicleImageCache.loadAvatar(host, url) else HomeVehicleImageCache.load(host, url))?.asImageBitmap()
            bitmap.takeIf { repository.featureIdentityCurrent(identity) && updatesAvailable }
        }
    }
    private var checkedReleasePage = ""
    private var checkedReleaseEpoch = -1L
    override val updatesAvailable: Boolean get() = activity?.let { !it.isFinishing && !it.isDestroyed } == true
    override val inAppDownloadSupported: Boolean get() =
        updatesAvailable && !UpdateChecker.isCiChannel() && activity?.packageName == "io.github.lswlc33.zeehocoui"
    private fun source(host: Activity): ProfileUpdateSource? = ProfileUpdateSource.entries.firstOrNull {
        it.id == UpdateChecker.preferredApkSource(host) && RemoteSources.apkSourceIndex(it.id) >= 0
    }
    override suspend fun updateStatus(): ProfileUpdateModel = runInterruptible(Dispatchers.IO) {
        val host = activity ?: return@runInterruptible ProfileUpdateModel()
        val status = JSONObject(UpdateChecker.statusJson(host))
        val ci = UpdateChecker.isCiChannel()
        val currentVersion = host.getString(R.string.cuu_version,
            status.optString("currentName", BuildConfig.VERSION_NAME), status.optLong("currentCode", BuildConfig.VERSION_CODE.toLong()))
        val candidate = if (!ci) UpdateChecker.composeProfileCandidate(host) else null
        val progress = if (!ci) UpdateChecker.composeDownloadProgress(host) else -2f
        val phase = when {
            !ci && progress >= -1f -> ProfileUpdatePhase.DOWNLOADING
            candidate != null -> ProfileUpdatePhase.AVAILABLE
            else -> ProfileUpdatePhase.IDLE
        }
        ProfileUpdateModel(
            currentVersion = currentVersion,
            source = source(host),
            phase = phase,
            availableVersion = candidate?.name.orEmpty(),
            releaseNotes = candidate?.notes?.take(16 * 1024),
            downloadProgress = if (progress >= 0f) progress else null,
            ciChannel = UpdateChecker.isCiChannel(),
            canDownload = candidate != null && inAppDownloadSupported,
        )
    }
    private enum class Diagnostic {
        ADAPTER_START, ADAPTER_STATUS_READY, ADAPTER_HOST_UNAVAILABLE, ADAPTER_STALE_BEFORE,
        ADAPTER_STALE_AFTER, ADAPTER_QUERY_FAILED, ADAPTER_PACKAGE_REJECTED, ADAPTER_LINE_REJECTED,
        ADAPTER_EPOCH_REJECTED, ADAPTER_CANCELLED, ADAPTER_EXCEPTION, ADAPTER_ACCEPTED
    }
    private fun diagnostic(reason: Diagnostic) {
        if (BuildConfig.DEBUG) android.util.Log.w("COUI_UPDATE_PROFILE", reason.name)
    }
    override suspend fun checkUpdate(): ProfileUpdateModel {
        diagnostic(Diagnostic.ADAPTER_START)
        checkedReleasePage = ""
        checkedReleaseEpoch = -1L
        val host = activity ?: run {
            diagnostic(Diagnostic.ADAPTER_HOST_UNAVAILABLE)
            return ProfileUpdateModel()
        }
        try {
            val identity = repository.captureFeatureIdentity()
            val base = updateStatus()
            diagnostic(Diagnostic.ADAPTER_STATUS_READY)
            if (!repository.featureIdentityCurrent(identity)) {
                diagnostic(Diagnostic.ADAPTER_STALE_BEFORE)
                error("PROFILE_STALE_IDENTITY")
            }
            val answer = runInterruptible(Dispatchers.IO) { JSONObject(UpdateChecker.queryProfileCard(host)) }
            if (!repository.featureIdentityCurrent(identity)) {
                diagnostic(Diagnostic.ADAPTER_STALE_AFTER)
                error("PROFILE_STALE_IDENTITY")
            }
            if (!updatesAvailable) {
                diagnostic(Diagnostic.ADAPTER_HOST_UNAVAILABLE)
                error("PROFILE_HOST_UNAVAILABLE")
            }
            val rejected = when {
                !answer.optBoolean("ok") -> Diagnostic.ADAPTER_QUERY_FAILED
                answer.optString("packageName") != "io.github.lswlc33.zeehocoui" -> Diagnostic.ADAPTER_PACKAGE_REJECTED
                answer.optString("line") != UpdateChecker.softwareLine(host) -> Diagnostic.ADAPTER_LINE_REJECTED
                answer.optLong("epoch", -1) != RemoteSources.lineEpoch() -> Diagnostic.ADAPTER_EPOCH_REJECTED
                else -> null
            }
            if (rejected != null) {
                diagnostic(rejected)
                return base.copy(phase = ProfileUpdatePhase.FAILED)
            }
            val hasUpdate = answer.optBoolean("hasUpdate")
            val ci = answer.optBoolean("ciChannel")
            val samePackage = answer.optBoolean("samePackage")
            val result = base.copy(phase = if (hasUpdate) ProfileUpdatePhase.AVAILABLE else ProfileUpdatePhase.LATEST,
                availableVersion = answer.optString("latestName"), releaseNotes = answer.optString("notes").take(16 * 1024),
                error = if (!samePackage) getString(Res.string.profile_feedback_update_check_only) else "",
                ciChannel = ci, releasePage = answer.optString("releasePage"),
                canDownload = hasUpdate && !ci && samePackage && inAppDownloadSupported)
            checkedReleasePage = result.releasePage
            checkedReleaseEpoch = answer.optLong("epoch", -1)
            diagnostic(Diagnostic.ADAPTER_ACCEPTED)
            return result
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            diagnostic(Diagnostic.ADAPTER_CANCELLED)
            throw cancelled
        } catch (failure: Exception) {
            diagnostic(Diagnostic.ADAPTER_EXCEPTION)
            throw failure
        }
    }
    override suspend fun selectUpdateSource(source: ProfileUpdateSource): ProfileUpdateModel {
        val host = activity ?: return ProfileUpdateModel()
        check(!UpdateChecker.isCiChannel() && RemoteSources.apkSourceIndex(source.id) >= 0)
        runInterruptible(Dispatchers.IO) { check(UpdateChecker.setPreferredApkSource(host, source.id)) }
        return updateStatus()
    }
    override suspend fun openUpdateRelease(): Boolean = withContext(Dispatchers.Main.immediate) {
        val host = activity ?: return@withContext false
        val page = checkedReleasePage
        if (!updatesAvailable || !UpdateChecker.isCiChannel() || checkedReleaseEpoch != RemoteSources.lineEpoch() ||
            !page.matches(Regex("https://github\\.com/lswlc33/zeeho-dashboard-next/releases/tag/android-prerelease-[A-Za-z0-9._+-]+")))
            return@withContext false
        try {
            host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
            true
        } catch (_: android.content.ActivityNotFoundException) { false }
    }
    override suspend fun startUpdateDownload(): Boolean = withContext(Dispatchers.Main.immediate) {
        val host = activity ?: return@withContext false
        if (!inAppDownloadSupported) return@withContext false
        val candidate = UpdateChecker.composeProfileCandidate(host) ?: return@withContext false
        val selectedSource = UpdateChecker.preferredApkSource(host)
        if (!UpdateChecker.hasUpdateSource(candidate, selectedSource)) return@withContext false
        val generation = UpdateChecker.composeStartCardDownload(host, candidate, selectedSource)
        generation != 0 && (UpdateChecker.downloadInProgress() || UpdateChecker.composeDownloadProgress(host) >= -1f)
    }
    override fun cancelUpdateDownload() {
        val host = activity ?: return
        UpdateChecker.composeCancelDownload(host)
    }
    override fun updateDownloadProgress(): Float {
        val host = activity ?: return -2f
        return UpdateChecker.composeDownloadProgress(host)
    }
    override fun consumeUpdateDownloadError(): String {
        val host = activity ?: return ""
        return UpdateChecker.composeDownloadFailure(host)?.error.orEmpty()
    }
}
