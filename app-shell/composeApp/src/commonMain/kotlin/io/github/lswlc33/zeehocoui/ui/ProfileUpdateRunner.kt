package io.github.lswlc33.zeehocoui.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lswlc33.zeehocoui.platform.ProfileHostPort
import kotlinx.coroutines.*

internal sealed interface ProfileUpdateFeedback {
    data class Checked(val result: ProfileUpdateModel) : ProfileUpdateFeedback
    data object OpenReleaseFailed : ProfileUpdateFeedback
    data object SourceSelectionFailed : ProfileUpdateFeedback
}

/** 管理当前页面的请求；反馈生命周期独立于请求忙碌状态。 */
internal class ProfileUpdateRunner(
    private val scope: CoroutineScope,
    private val port: ProfileHostPort,
    private val current: () -> Boolean,
    private val feedback: suspend (ProfileUpdateFeedback) -> Unit,
) {
    var model by mutableStateOf(ProfileUpdateModel())
        private set
    var actionFailure by mutableStateOf<ProfileUpdateFeedback?>(null)
        private set
    private var request: Job? = null
    private var beforeRequest: ProfileUpdateModel? = null
    private var generation = 0L
    private val feedbackJobs = mutableSetOf<Job>()
    val busy: Boolean get() = request?.isActive == true

    private fun allowed() = current() && port.updatesAvailable

    private fun announce(value: ProfileUpdateFeedback) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (allowed()) feedback(value)
        }
        feedbackJobs += job
        job.invokeOnCompletion { feedbackJobs -= job }
        job.start()
    }

    suspend fun loadStatus() {
        if (!allowed()) return
        val captured = generation
        try {
            val next = port.updateStatus()
            currentCoroutineContext().ensureActive()
            if (captured == generation && allowed() && !busy) model = next
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { currentCoroutineContext().ensureActive() }
    }

    fun check() = run(check = true)
    fun selectSource(source: ProfileUpdateSource) = run(check = false, source = source)

    private fun run(check: Boolean, source: ProfileUpdateSource? = null) {
        if (!allowed() || busy) return
        val captured = ++generation
        val before = model
        beforeRequest = before
        actionFailure = null
        if (check) model = before.copy(phase = ProfileUpdatePhase.CHECKING, error = "")
        request = scope.launch(start = CoroutineStart.LAZY) {
            var completed: ProfileUpdateFeedback? = null
            try {
                val next = if (source != null) port.selectUpdateSource(source) else port.checkUpdate()
                ensureActive()
                if (captured == generation && allowed()) {
                    model = next
                    if (check) completed = ProfileUpdateFeedback.Checked(next)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                ensureActive()
                if (captured == generation && allowed()) {
                    if (check) {
                        model = before.copy(phase = ProfileUpdatePhase.FAILED, error = "")
                        completed = ProfileUpdateFeedback.Checked(model)
                    } else {
                        actionFailure = ProfileUpdateFeedback.SourceSelectionFailed
                        completed = actionFailure
                    }
                }
            } finally {
                if (captured == generation) {
                    if (model.phase == ProfileUpdatePhase.CHECKING) model = before
                    beforeRequest = null
                    request = null
                }
            }
            completed?.let(::announce)
        }
        request?.start()
    }

    fun openRelease() {
        if (!allowed() || busy || !model.ciChannel || model.releasePage.isBlank()) return
        val captured = ++generation
        actionFailure = null
        request = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val opened = port.openUpdateRelease()
                ensureActive()
                if (!opened && captured == generation && allowed()) actionFailure = ProfileUpdateFeedback.OpenReleaseFailed
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                ensureActive()
                if (captured == generation && allowed()) actionFailure = ProfileUpdateFeedback.OpenReleaseFailed
            } finally {
                if (captured == generation) request = null
            }
            if (captured == generation) actionFailure?.let(::announce)
        }
        request?.start()
    }

    fun cancel() {
        generation++
        request?.cancel()
        request = null
        feedbackJobs.toList().forEach { it.cancel() }
        feedbackJobs.clear()
        if (model.phase == ProfileUpdatePhase.CHECKING) model = beforeRequest ?: ProfileUpdateModel()
        beforeRequest = null
        actionFailure = null
    }
}
