package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.safeStorageDiagnostic
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import org.jetbrains.compose.resources.getString
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.StringResource

/** Per-screen work is cancelled when the screen leaves composition. Never expose exception text. */
@Stable
internal class UiTask(
    private val scope: CoroutineScope,
    private val onError: (String) -> Unit = {},
    private val captureError: () -> ((String) -> Unit) = { onError },
) {
    var busy by mutableStateOf(false)
        private set
    var hasFinishedOnce by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    private var job: Job? = null
    private var generation = 0L
    private var reportedError = ""

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        val current = ++generation
        val reportError = captureError()
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withTimeout(60_000) { block() }
            } catch (_: TimeoutCancellationException) {
                if (current == generation) error = "TIMEOUT"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AppFailure) {
                if (current == generation) error = failure.code
            } catch (_: Exception) {
                if (current == generation) error = "OPERATION_FAILED"
            } finally {
                if (current == generation) {
                    busy = false
                    hasFinishedOnce = true
                    job = null
                    if (error.isBlank()) reportedError = ""
                    else if (error !in setOf("STALE_RESULT", "CANCELLED") && error != reportedError) {
                        reportedError = error
                        reportError(error)
                    }
                }
            }
        }
        job?.start()
    }

    fun cancel() { generation++; job?.cancel(); job = null; busy = false }
}

@Composable
internal fun rememberUiTask(
    snackbarHostState: SnackbarHostState? = LocalCouiAppFeedback.current,
    replies: Map<String, AppReply> = emptyMap(),
): UiTask {
    val scope = rememberCoroutineScope()
    val currentHost by rememberUpdatedState(snackbarHostState)
    val currentReplies by rememberUpdatedState(replies)
    val task = remember(scope) {
        UiTask(scope, captureError = {
            val host = currentHost
            val report: (String) -> Unit = { code ->
                val snapshot = currentReplies
                if (host != null && host === currentHost) scope.launch {
                    val message = operationErrorMessage(code, snapshot)
                    if (host === currentHost) host.showSnackbar(message)
                }
                Unit
            }
            report
        })
    }
    DisposableEffect(task) { onDispose { task.cancel() } }
    return task
}

internal suspend fun AppRepository.refreshForUi() {
    refresh()
    requireUiSuccess()
}

internal fun AppRepository.requireUiSuccess() {
    state.value.error.takeIf { it.isNotBlank() }?.let { throw AppFailure(it) }
}

internal fun errorResource(code: String): StringResource = when {
    safeStorageDiagnostic(code)?.endsWith("_-25308") == true -> Res.string.ios_error_storage_locked
    safeStorageDiagnostic(code)?.endsWith("_-34018") == true -> Res.string.ios_error_storage_signing
    code.startsWith("STORAGE_READ") || code == "STORAGE_UNAVAILABLE" -> Res.string.ios_error_storage
    code.contains("AUTH") || code.contains("TOKEN") || code.contains("LOGIN") -> Res.string.ios_error_auth
    code.contains("STALE") || code.contains("EXPIRED") || code.contains("IDENTITY") -> Res.string.ios_error_stale
    code.contains("IMPORT") || code.contains("JSON") || code.contains("DUPLICATE") || code.contains("LIMIT") -> Res.string.ios_error_import
    code.contains("STORE") || code.contains("STORAGE") || code.contains("KEYCHAIN") || code.contains("SNAPSHOT") -> Res.string.ios_error_storage
    code.contains("UNSUPPORTED") -> Res.string.ios_error_unsupported
    code.contains("FILE") || code.contains("PICKER") -> Res.string.ios_error_file
    code.contains("TIMEOUT") || code.contains("NETWORK") || code.contains("HTTP") -> Res.string.ios_error_network
    // Repository codes that used to fall through to the generic sentence now say what failed.
    code == "CANCELLED" -> Res.string.ios_error_cancelled
    code == "VEHICLE_LIST_FAILED" -> Res.string.ios_error_vehicle_list
    code == "OPERATION_FAILED" -> Res.string.ios_error_operation
    code == "READ_FAILED" -> Res.string.ios_error_read
    code == "SERVER_REJECTED" -> Res.string.ios_error_server
    code.startsWith("SURFACE_") || code.contains("app_group") || code.contains("credential") || code.contains("widget") -> Res.string.widget_error
    else -> Res.string.ios_error_generic
}

internal suspend fun operationErrorMessage(error: String, replies: Map<String, AppReply> = emptyMap()): String {
    val storageDiagnostic = safeStorageDiagnostic(error)
    val refreshDiagnostic = safeRefreshDiagnostic(error, replies)
    val title = if (refreshDiagnostic != null && errorResource(error) == Res.string.ios_error_generic) {
        if (replies.values.any { it.ok }) Res.string.ios_refresh_partial_failure else Res.string.ios_refresh_failure
    } else errorResource(error)
    val summary = storageDiagnostic?.let { getString(Res.string.ios_storage_diagnostic, it) }
        ?: refreshDiagnostic?.let { getString(Res.string.ios_request_diagnostic, it) }
    return listOfNotNull(getString(title), summary).joinToString("\n")
}
