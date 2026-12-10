package io.github.lswlc33.zeehocoui.profile

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.platform.ProfileHostPort
import kotlinx.coroutines.*

internal class ProfileUpdateBinding(val model: ProfileUpdateModel, val actions: ProfileUpdateActions)

@Composable
internal fun rememberProfileUpdates(port: ProfileHostPort, identity: AppFeatureIdentity, focused: Boolean): ProfileUpdateBinding {
    val scope = rememberCoroutineScope()
    val active = rememberUpdatedState(focused)
    var model by remember(port, identity) { mutableStateOf(ProfileUpdateModel()) }
    var request by remember(port, identity) { mutableStateOf<Job?>(null) }
    fun current() = active.value && port.repository?.featureIdentityCurrent(identity) != false
    DisposableEffect(port, identity, focused) { onDispose { request?.cancel() } }
    LaunchedEffect(port, identity, focused) {
        if (!focused || !port.updatesAvailable) return@LaunchedEffect
        val value = port.updateStatus()
        if (current()) model = value
    }
    fun run(check: Boolean, source: ProfileUpdateSource? = null) {
        if (!current() || !port.updatesAvailable || request?.isActive == true) return
        request = scope.launch {
            if (check) model = model.copy(phase = ProfileUpdatePhase.CHECKING, error = "")
            try {
                val next = if (source != null) port.selectUpdateSource(source) else port.checkUpdate()
                ensureActive()
                if (current()) model = next
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current()) model = model.copy(phase = ProfileUpdatePhase.FAILED) }
        }
    }
    fun openRelease() {
        if (!current() || !model.ciChannel || model.releasePage.isBlank() || request?.isActive == true) return
        request = scope.launch {
            try {
                if (!port.openUpdateRelease() && current()) model = model.copy(phase = ProfileUpdatePhase.FAILED)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current()) model = model.copy(phase = ProfileUpdatePhase.FAILED) }
        }
    }
    return ProfileUpdateBinding(model, ProfileUpdateActions(
        check = { run(true) },
        selectSource = if (model.ciChannel) null else { source -> run(false, source) },
        download = if (model.ciChannel && model.releasePage.isNotBlank()) ::openRelease else null,
    ))
}
