package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.safeStorageDiagnostic
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Per-screen work is cancelled when the screen leaves composition. Never expose exception text. */
@Stable
internal class UiTask(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    private var job: Job? = null
    private var generation = 0L

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        val current = ++generation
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
                    job = null
                }
            }
        }
        job?.start()
    }

    fun cancel() { generation++; job?.cancel(); job = null; busy = false }
}

@Composable
internal fun rememberUiTask(): UiTask {
    val scope = rememberCoroutineScope()
    return remember(scope) { UiTask(scope) }
}

internal fun errorResource(code: String): StringResource = when {
    safeStorageDiagnostic(code)?.endsWith("_-25308") == true -> Res.string.ios_error_storage_locked
    safeStorageDiagnostic(code)?.endsWith("_-34018") == true -> Res.string.ios_error_storage_signing
    code.startsWith("STORAGE_READ") -> Res.string.ios_error_storage
    code.contains("AUTH") || code.contains("TOKEN") || code.contains("LOGIN") -> Res.string.ios_error_auth
    code.contains("STALE") || code.contains("EXPIRED") || code.contains("IDENTITY") -> Res.string.ios_error_stale
    code.contains("IMPORT") || code.contains("JSON") || code.contains("DUPLICATE") || code.contains("LIMIT") -> Res.string.ios_error_import
    code.contains("STORE") || code.contains("STORAGE") || code.contains("KEYCHAIN") || code.contains("SNAPSHOT") -> Res.string.ios_error_storage
    code.contains("UNSUPPORTED") -> Res.string.ios_error_unsupported
    code.contains("FILE") || code.contains("PICKER") -> Res.string.ios_error_file
    code.contains("TIMEOUT") || code.contains("NETWORK") || code.contains("HTTP") -> Res.string.ios_error_network
    else -> Res.string.ios_error_generic
}

@Composable
internal fun OperationNotice(error: String, modifier: Modifier = Modifier, replies: Map<String, AppReply> = emptyMap()) {
    if (error.isNotEmpty()) {
        Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            val storageDiagnostic = safeStorageDiagnostic(error)
            val refreshDiagnostic = safeRefreshDiagnostic(error, replies)
            val title = if (refreshDiagnostic != null && errorResource(error) == Res.string.ios_error_generic) {
                if (replies.values.any { it.ok }) Res.string.ios_refresh_partial_failure else Res.string.ios_refresh_failure
            } else errorResource(error)
            val summary = storageDiagnostic?.let { stringResource(Res.string.ios_storage_diagnostic, it) }
                ?: refreshDiagnostic?.let { stringResource(Res.string.ios_request_diagnostic, it) }
            CardListGroup { item { BasicComponent(title = stringResource(title), summary = summary) } }
        }
    }
}
