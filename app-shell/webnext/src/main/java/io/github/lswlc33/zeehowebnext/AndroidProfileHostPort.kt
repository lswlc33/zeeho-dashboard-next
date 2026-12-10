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
    override suspend fun loadProfileSocialAvatar(url: String): ImageBitmap? {
        val host = activity ?: return null
        if (!updatesAvailable) return null
        val identity = repository.captureFeatureIdentity()
        return withContext(Dispatchers.IO) {
            if (!repository.featureIdentityCurrent(identity) || VehicleAssetUrls.parse(url) == null) return@withContext null
            val bitmap = HomeVehicleImageCache.loadAvatar(host, url)?.asImageBitmap()
            bitmap.takeIf { repository.featureIdentityCurrent(identity) && updatesAvailable }
        }
    }
    private var checkedReleasePage = ""
    private var checkedReleaseEpoch = -1L
    override val updatesAvailable: Boolean get() = activity?.let { !it.isFinishing && !it.isDestroyed } == true
    private fun source(host: Activity): ProfileUpdateSource? = ProfileUpdateSource.entries.firstOrNull {
        it.id == UpdateChecker.preferredApkSource(host) && RemoteSources.apkSourceIndex(it.id) >= 0
    }
    override suspend fun updateStatus(): ProfileUpdateModel = runInterruptible(Dispatchers.IO) {
        val host = activity ?: return@runInterruptible ProfileUpdateModel()
        val status = JSONObject(UpdateChecker.statusJson(host))
        ProfileUpdateModel(currentVersion = host.getString(R.string.cuu_version,
            status.optString("currentName", BuildConfig.VERSION_NAME), status.optLong("currentCode", BuildConfig.VERSION_CODE.toLong())),
            source = source(host), ciChannel = UpdateChecker.isCiChannel())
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
            val result = base.copy(phase = if (answer.optBoolean("hasUpdate")) ProfileUpdatePhase.AVAILABLE else ProfileUpdatePhase.LATEST,
                availableVersion = answer.optString("latestName"), releaseNotes = answer.optString("notes").take(16 * 1024),
                error = if (!answer.optBoolean("samePackage")) getString(Res.string.profile_feedback_update_check_only) else "",
                ciChannel = answer.optBoolean("ciChannel"), releasePage = answer.optString("releasePage"))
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
}
