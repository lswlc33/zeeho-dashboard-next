package io.github.lswlc33.zeehocoui.profile

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.platform.ProfileHostPort
import io.github.lswlc33.zeehocoui.resources.*
import org.jetbrains.compose.resources.stringResource

internal class ProfileUpdateBinding(val model: ProfileUpdateModel, val actions: ProfileUpdateActions)

@Composable
internal fun rememberProfileUpdates(port: ProfileHostPort, identity: AppFeatureIdentity, focused: Boolean): ProfileUpdateBinding {
    val scope = rememberCoroutineScope()
    val active = rememberUpdatedState(focused)
    val currentIdentity = rememberUpdatedState(identity)
    val currentPort = rememberUpdatedState(port)
    fun current() = active.value && currentIdentity.value == identity && currentPort.value === port &&
        port.repository?.featureIdentityCurrent(identity) != false
    val runner = remember(port, identity) { ProfileUpdateRunner(scope, port, ::current) }
    DisposableEffect(runner, focused) { onDispose { runner.cancel() } }
    LaunchedEffect(runner, focused) { if (focused) runner.loadStatus() }
    var model = runner.model
    runner.actionFailure?.let { failure ->
        val message = when (failure) {
            ProfileUpdateFeedback.OpenReleaseFailed ->
                stringResource(Res.string.profile_update_ci_open) + "\n" + stringResource(Res.string.ios_error_generic)
            ProfileUpdateFeedback.SourceSelectionFailed ->
                stringResource(Res.string.profile_update_cuu_source) + "\n" + stringResource(Res.string.ios_error_generic)
            is ProfileUpdateFeedback.DownloadFailed ->
                failure.message.ifBlank { stringResource(Res.string.profile_update_download_failed) }
        }
        model = model.copy(error = message)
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
