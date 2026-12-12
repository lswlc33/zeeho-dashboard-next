package io.github.lswlc33.zeehocoui.profile

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.platform.ProfileHostPort
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.LocalCouiAppFeedback
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal class ProfileUpdateBinding(val model: ProfileUpdateModel, val actions: ProfileUpdateActions)

@Composable
internal fun rememberProfileUpdates(port: ProfileHostPort, identity: AppFeatureIdentity, focused: Boolean): ProfileUpdateBinding {
    val scope = rememberCoroutineScope()
    val active = rememberUpdatedState(focused)
    val currentIdentity = rememberUpdatedState(identity)
    val currentPort = rememberUpdatedState(port)
    val host = LocalCouiAppFeedback.current
    val currentHost = rememberUpdatedState(host)
    fun current() = active.value && currentIdentity.value == identity && currentPort.value === port &&
        port.repository?.featureIdentityCurrent(identity) != false
    val runner = remember(port, identity) {
        ProfileUpdateRunner(scope, port, ::current) { feedback ->
            val target = currentHost.value
            if (target != null) {
                val message = when (feedback) {
                    is ProfileUpdateFeedback.Checked -> when (feedback.result.phase) {
                        ProfileUpdatePhase.LATEST -> getString(Res.string.profile_update_cuu_latest)
                        ProfileUpdatePhase.AVAILABLE -> getString(Res.string.profile_update_cuu_available, feedback.result.availableVersion)
                        ProfileUpdatePhase.FAILED -> getString(Res.string.profile_update_cuu_failed)
                        else -> null
                    }
                    ProfileUpdateFeedback.OpenReleaseFailed ->
                        getString(Res.string.profile_update_ci_open) + "\n" + getString(Res.string.ios_error_generic)
                    ProfileUpdateFeedback.SourceSelectionFailed ->
                        getString(Res.string.profile_update_cuu_source) + "\n" + getString(Res.string.ios_error_generic)
                    is ProfileUpdateFeedback.DownloadFailed ->
                        feedback.message.ifBlank { getString(Res.string.profile_update_download_failed) }
                }
                currentCoroutineContext().ensureActive()
                if (message != null && current() && currentHost.value === target) target.showSnackbar(message)
            }
        }
    }
    DisposableEffect(runner, focused) { onDispose { runner.cancel() } }
    LaunchedEffect(runner, focused) { if (focused) runner.loadStatus() }
    var model = runner.model
    // 独立宿主没有根 Snackbar 时，动作失败仍保留可见且符合真实动作的回退。
    if (host == null && runner.actionFailure != null) {
        val failure = runner.actionFailure
        val fallbackError = when (failure) {
            ProfileUpdateFeedback.OpenReleaseFailed ->
                stringResource(Res.string.profile_update_ci_open) + "\n" + stringResource(Res.string.ios_error_generic)
            ProfileUpdateFeedback.SourceSelectionFailed ->
                stringResource(Res.string.profile_update_cuu_source) + "\n" + stringResource(Res.string.ios_error_generic)
            is ProfileUpdateFeedback.DownloadFailed ->
                failure.message.ifBlank { stringResource(Res.string.profile_update_download_failed) }
            else -> ""
        }
        if (fallbackError.isNotBlank()) model = model.copy(error = fallbackError)
    }
    return ProfileUpdateBinding(model, ProfileUpdateActions(
        check = runner::check,
        selectSource = if (model.ciChannel) null else runner::selectSource,
        download = when {
            model.ciChannel && model.releasePage.isNotBlank() -> runner::openRelease
            !model.ciChannel && model.canDownload && port.inAppDownloadSupported -> runner::download
            else -> null
        },
        cancel = if (model.phase == ProfileUpdatePhase.DOWNLOADING) runner::cancelDownload else null,
    ))
}
