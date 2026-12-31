package io.github.lswlc33.zeehowebnext

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TopTips
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

@Composable
internal fun rememberCouiStartupUpdateTip(foregroundOpen: Int, updates: CouiUpdateDialogsState?): (@Composable () -> Unit)? {
    val context = LocalContext.current
    val host = remember(context) { updateActivity(context) }
    val preferences = remember(context) { context.getSharedPreferences("webnext", 0) }
    var line by remember(preferences) { mutableStateOf(UpdateChecker.softwareLine(context)) }
    var update by remember { mutableStateOf<UpdateChecker.Metadata?>(null) }
    var dismissedVersion by rememberSaveable { mutableStateOf<Long?>(null) }
    var actionError by remember { mutableStateOf("") }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == WebCache.K_PANEL_LINE) line = UpdateChecker.softwareLine(context)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(host, foregroundOpen, line) {
        if (host == null || foregroundOpen == 0) return@LaunchedEffect
        val result = runInterruptible(Dispatchers.IO) { UpdateChecker.queryStartupTip(host) }
        update = result?.takeIf { it.line == line && it.current(host) }
    }
    val progress = updates?.cardProgress ?: -2f
    val inlineError = actionError.ifBlank { updates?.cardError.orEmpty() }
    val retained = updates?.cardMetadata?.takeIf { it.line == line && it.current(host) }
    val showingDownload = retained != null && (progress >= -1f || inlineError.isNotBlank())
    val candidate = if (showingDownload) retained else
        update?.takeIf { it.line == line && it.current(host) && it.code != dismissedVersion }
    return if (host != null && candidate != null) {
        {
            CouiStartupUpdateBanner(
                onUpdate = {
                    if (updates?.downloadBusy != true) {
                        actionError = ""
                        if (updates?.startFromSelectedSource(candidate) != true && updates?.cardError.isNullOrBlank())
                            actionError = context.getString(R.string.cuu_download_start_failed)
                    }
                },
                onDismiss = {
                    actionError = ""
                    updates?.clearCardError()
                    dismissedVersion = candidate.code
                },
                progress = if (showingDownload) progress else -2f,
                error = inlineError,
                notes = candidate.notes,
                onCancel = { updates?.cancel() },
            )
        }
    } else null
}

@Composable
internal fun CouiStartupUpdateBanner(
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    progress: Float = -2f,
    error: String = "",
    notes: String? = null,
    onCancel: () -> Unit = {},
) {
    val container = modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
    if (progress >= -1f || error.isNotBlank()) {
        Card(container) {
            Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.cuu_home_available), style = COUITheme.textStyles.bodyM,
                    color = COUITheme.colorScheme.labelPrimary)
                if (error.isNotBlank()) Text(error, style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.error)
                if (progress >= -1f) CouiUpdateDownloadActions(progress, onCancel = onCancel)
                else {
                    Button(onClick = onUpdate, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
                        Text(stringResource(R.string.cuu_download))
                    }
                    Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(), materialBackdrop = false) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
                if (notes != null) {
                    Text(stringResource(R.string.cuu_notes), style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelPrimary)
                    Text(notes.ifBlank { stringResource(R.string.update_no_notes) }, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary)
                }
            }
        }
    } else TopTips(
        text = stringResource(R.string.cuu_home_available), modifier = container,
        actionText = stringResource(R.string.cuu_home_update), onAction = onUpdate, onClose = onDismiss,
    )
}
