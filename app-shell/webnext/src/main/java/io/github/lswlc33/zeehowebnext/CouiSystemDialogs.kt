package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.SharedPreferences
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.ListDialogItem
import io.github.suqi8.coui.kmp.overlay.OverlayListDialog
import io.github.suqi8.coui.kmp.overlay.OverlayLoadingDialog
import io.github.suqi8.coui.kmp.overlay.OverlayProgressDialog
import io.github.suqi8.coui.kmp.overlay.OverlaySecurityDialog
import io.github.suqi8.coui.kmp.overlay.OverlaySingleChoiceDialog
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import kotlinx.coroutines.delay
import org.json.JSONObject

internal class CouiUpdateDialogsState(private val host: Activity) {
    data class Choice(val metadata: UpdateChecker.Metadata, val copy: Boolean)
    var notes by mutableStateOf<Choice?>(null)
        private set
    var choice by mutableStateOf<Choice?>(null)
        private set
    var progress by mutableStateOf(-2f)
    var error by mutableStateOf("")
    private var ticket: DialogCoordinator.Ticket? = null
    private var lastDownload: Choice? = null

    fun choose(metadata: UpdateChecker.Metadata? = UpdateChecker.composeLatest(host), copy: Boolean = false) {
        if (metadata == null || ticket != null || error.isNotEmpty() || UpdateChecker.downloadInProgress() ||
            !UpdateChecker.composeUpdateAvailable(host, metadata)) return
        ticket = DialogCoordinator.acquireWithoutPage(host, if (copy) "update-source" else "update", {
            dispose()
        }) ?: return
        val candidate = Choice(metadata, copy)
        if (copy) choice = candidate else notes = candidate
    }

    fun confirm(candidate: Choice, copy: Boolean = false) {
        if (notes !== candidate) return
        if (!UpdateChecker.composeUpdateAvailable(host, candidate.metadata)) { dispose(); return }
        ticket = DialogCoordinator.transfer(host, ticket, "update-source", { dispose() }) ?: return
        notes = null
        choice = Choice(candidate.metadata, copy)
    }

    fun dismiss(candidate: Choice) {
        if (notes === candidate || choice === candidate) dispose()
    }

    fun select(candidate: Choice, sourceId: String) {
        if (choice !== candidate || !DialogCoordinator.owns(ticket)) return
        if (!UpdateChecker.composeUpdateAvailable(host, candidate.metadata)) { dispose(); return }
        if (!candidate.copy) {
            ticket = DialogCoordinator.transfer(host, ticket, "update-download", { cancel(); dispose() }) ?: return
            lastDownload = candidate
        }
        choice = null
        UpdateChecker.composeSelectSource(host, candidate.metadata, sourceId, candidate.copy)
        poll()
    }

    fun dispose() {
        notes = null
        choice = null
        DialogCoordinator.release(ticket)
        ticket = null
    }

    fun cancel() {
        UpdateChecker.composeCancelDownload(host)
        poll()
    }

    fun retry() {
        error = ""
        lastDownload?.let { choose(it.metadata) }
    }

    fun poll() {
        val candidate = notes ?: choice
        if (candidate != null && !candidate.metadata.current(host)) dispose()
        progress = UpdateChecker.composeDownloadProgress(host)
        UpdateChecker.composeDownloadError(host).takeIf { it.isNotBlank() }?.let { error = it }
        if (notes == null && choice == null && progress < -1f) dispose()
    }
}

internal val LocalCouiUpdateDialogs = staticCompositionLocalOf<CouiUpdateDialogsState?> { null }

@Composable
internal fun CouiSystemDialogs(updates: CouiUpdateDialogsState?, foregroundOpen: Int) {
    val context = LocalContext.current
    val host = remember(context) { updateActivity(context) }
    val prefs = remember(context) { context.getSharedPreferences("webnext", 0) }
    var softwareLine by remember(prefs) { mutableStateOf(UpdateChecker.softwareLine(context)) }
    var notice by remember { mutableStateOf<JSONObject?>(null) }
    var dismissedNotice by remember { mutableStateOf<JSONObject?>(null) }
    val enabled = host is CouiMainActivity && foregroundOpen > 0
    DisposableEffect(host, enabled) {
        if (enabled) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == WebCache.K_PANEL_LINE) softwareLine = UpdateChecker.softwareLine(context)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            Notices.setComposeListener { notice = Notices.composeNotice(context) }
            onDispose {
                Notices.setComposeListener(null)
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        } else onDispose { }
    }
    LaunchedEffect(host, foregroundOpen, softwareLine) {
        if (host !is CouiMainActivity || foregroundOpen <= 0) return@LaunchedEffect
        notice = Notices.composeNotice(context)
        Notices.fetchAsync(host)
    }
    LaunchedEffect(updates, enabled) {
        if (updates == null || !enabled) return@LaunchedEffect
        while (true) {
            updates.poll()
            delay(if (updates.progress >= -1f) 120 else 450)
        }
    }
    if (updates != null && host != null) {
        DisposableEffect(updates) { onDispose { updates.dispose() } }
        val notes = updates.notes
        if (notes != null) CouiUpdateNotesDialog(notes.metadata,
            onConfirm = { updates.confirm(notes) }, onCopy = { updates.confirm(notes, copy = true) },
            onDismiss = { updates.dismiss(notes) })
        val selected = updates.choice
        LaunchedEffect(softwareLine) {
            updates.poll()
        }
        if (selected != null) {
            val sources = remember(selected) { JSONObject(UpdateChecker.sourcesJson(host)).optJSONArray("sources") }
            val entries = (0 until (sources?.length() ?: 0)).mapNotNull { sources?.optJSONObject(it) }
            CouiUpdateLineDialog(
                title = stringResource(R.string.update_copy_link_pick), selectedIndex = -1,
                items = entries.map { ListDialogItem(it.optString("name")) },
                onSelect = { i -> entries.getOrNull(i)?.let { updates.select(selected, it.optString("id")) } },
                onDismiss = { updates.dismiss(selected) },
            )
        }
        CouiDownloadDialog(updates.progress, onCancel = updates::cancel)
        if (updates.error.isNotEmpty()) CouiChoiceDialog(
            title = stringResource(R.string.update_failed), summary = updates.error,
            items = listOf(ListDialogItem(stringResource(R.string.update_reselect_source))),
            onSelect = { updates.retry() }, onDismiss = { updates.error = "" },
        )
    }
    val incoming = notice?.takeUnless { it === dismissedNotice || it !== Notices.composeNotice(context) }
    if (incoming != null && updates?.notes == null && updates?.choice == null && (updates?.progress ?: -2f) < -1f && updates?.error.isNullOrBlank()) {
        fun close(remember: Boolean) {
            Notices.dismissComposeNotice(context, incoming, remember)
            dismissedNotice = incoming
        }
        CouiAnnouncementDialog(incoming, onConfirm = ::close, onClose = { close(false) })
    }
}

@Composable
private fun CouiUpdateNotesDialog(metadata: UpdateChecker.Metadata, onConfirm: () -> Unit,
                                  onCopy: () -> Unit, onDismiss: () -> Unit) {
    val message = stringResource(R.string.update_message,
        "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        "${metadata.name} (${metadata.code})",
        metadata.notes.ifBlank { stringResource(R.string.update_no_notes) })
    CouiOverlayDialog(show = true, title = stringResource(R.string.update_title, metadata.name),
        onDismissRequest = onDismiss,
        customContent = {
            Text(message, Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = onDismiss),
            positive = DialogButtonBarAction(stringResource(R.string.update_now), onClick = onConfirm),
            neutral = DialogButtonBarAction(stringResource(R.string.update_copy_link), onClick = onCopy),
        )
    }
}

@Composable
internal fun CouiAnnouncementDialog(notice: JSONObject, onConfirm: (Boolean) -> Unit, onClose: () -> Unit) {
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    val title = notice.optString("title").ifBlank { stringResource(R.string.notice_title) }
    val date = notice.optString("date").trim()
    CouiOverlayLifetime {
        OverlaySecurityDialog(show = true, title = if (date.isEmpty()) title else "$title · $date",
            summary = notice.optString("text"),
            checkboxText = stringResource(R.string.cuu_notice_remember).takeIf { notice.optString("id").isNotBlank() },
            confirmText = stringResource(R.string.cuu_notice_done), cancelText = stringResource(android.R.string.cancel),
            onConfirm = onConfirm, onCancel = onClose,
            backgroundModifier = blur?.backgroundModifier ?: Modifier,
            backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(), materialStroke = blur != null,
        )
    }
}

@Composable
internal fun CouiChoiceDialog(title: String, items: List<ListDialogItem>, onSelect: (Int) -> Unit,
                             onDismiss: () -> Unit, summary: String? = null) {
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    CouiOverlayLifetime {
        OverlayListDialog(show = true, title = title, summary = summary, items = items, onItemClick = onSelect,
            onDismissRequest = onDismiss,
            negative = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = onDismiss),
            backgroundModifier = blur?.backgroundModifier ?: Modifier,
            backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(), materialStroke = blur != null,
        )
    }
}

@Composable
internal fun CouiUpdateLineDialog(items: List<ListDialogItem>, selectedIndex: Int,
                                  onSelect: (Int) -> Unit, onDismiss: () -> Unit,
                                  title: String = stringResource(R.string.cuu_source)) {
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    CouiOverlayLifetime {
        OverlaySingleChoiceDialog(show = true, title = title,
            items = items, selectedIndex = selectedIndex, onSelectedIndexChange = onSelect,
            onDismissRequest = onDismiss,
            negative = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = onDismiss),
            backgroundModifier = blur?.backgroundModifier ?: Modifier,
            backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(), materialStroke = blur != null,
        )
    }
}

@Composable
internal fun CouiDownloadDialog(progress: Float, onCancel: () -> Unit) {
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    val cancel = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = onCancel)
    CouiOverlayLifetime {
        if (progress >= 0f) OverlayProgressDialog(show = true, progress = progress,
            title = stringResource(R.string.update_downloading), summary = stringResource(R.string.cuu_download_percent, (progress * 100).toInt()),
            cancelAction = cancel, onDismissRequest = onCancel, backgroundModifier = blur?.backgroundModifier ?: Modifier,
            backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(), materialStroke = blur != null,
        ) else if (progress == -1f) OverlayLoadingDialog(show = true, title = stringResource(R.string.update_downloading),
            cancelAction = cancel, onDismissRequest = onCancel, backgroundModifier = blur?.backgroundModifier ?: Modifier,
            backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(), materialStroke = blur != null,
        )
    }
}
