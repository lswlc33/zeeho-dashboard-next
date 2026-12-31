package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import io.github.suqi8.coui.kmp.basic.Checkbox
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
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
import io.github.suqi8.coui.kmp.overlay.OverlayBottomSheet
import io.github.suqi8.coui.kmp.overlay.OverlaySingleChoiceDialog
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import kotlinx.coroutines.delay
import org.json.JSONObject

internal class CouiUpdateDialogsState(private val host: Activity) {
    class Choice(val metadata: UpdateChecker.Metadata)
    var notes by mutableStateOf<Choice?>(null)
        private set
    var choice by mutableStateOf<Choice?>(null)
        private set
    var selectedSourceId by mutableStateOf<String?>(null)
        private set
    var progress by mutableStateOf(-2f)
    var error by mutableStateOf("")
    var cardProgress by mutableStateOf(-2f)
        private set
    var cardMetadata by mutableStateOf<UpdateChecker.Metadata?>(null)
        private set
    var cardError by mutableStateOf("")
        private set
    var cardOwned by mutableStateOf(false)
        private set
    var downloadBusy by mutableStateOf(false)
        private set
    private var cardGeneration = 0
    private var ticket: DialogCoordinator.Ticket? = null
    private var lastDownload: UpdateChecker.Metadata? = null

    fun choose(metadata: UpdateChecker.Metadata? = UpdateChecker.composeLatest(host)) {
        if (metadata != null) open(metadata, sourcePicker = false)
    }

    private fun open(metadata: UpdateChecker.Metadata, sourcePicker: Boolean) {
        if (ticket != null || error.isNotEmpty() || UpdateChecker.downloadInProgress() ||
            !UpdateChecker.composeUpdateAvailable(host, metadata)) return
        ticket = DialogCoordinator.acquireWithoutPage(host, if (sourcePicker) "update-source" else "update", {
            dispose()
        }) ?: return
        cardOwned = false
        cardProgress = -2f
        cardError = ""
        val candidate = Choice(metadata)
        if (sourcePicker) choice = candidate else notes = candidate
    }

    fun startFromSelectedSource(metadata: UpdateChecker.Metadata): Boolean =
        startFromCard(metadata, UpdateChecker.preferredApkSource(host))

    fun startFromCard(metadata: UpdateChecker.Metadata, sourceId: String): Boolean {
        if (ticket != null || error.isNotEmpty() || UpdateChecker.downloadInProgress() ||
            !UpdateChecker.composeUpdateAvailable(host, metadata) || !UpdateChecker.hasUpdateSource(metadata, sourceId)) return false
        ticket = DialogCoordinator.acquireWithoutPage(host, "update-download", { cancel(); dispose() }) ?: return false
        cardOwned = true
        cardProgress = -1f
        cardError = ""
        cardMetadata = metadata
        lastDownload = metadata
        cardGeneration = UpdateChecker.composeStartCardDownload(host, metadata, sourceId)
        poll()
        if (!UpdateChecker.downloadInProgress()) {
            DialogCoordinator.release(ticket)
            ticket = null
            cardProgress = -2f
            if (cardError.isBlank()) cardOwned = false
            return cardError.isNotBlank()
        }
        return true
    }

    fun clearCardError() { cardError = "" }

    fun confirm(candidate: Choice) {
        if (notes !== candidate) return
        if (!UpdateChecker.composeUpdateAvailable(host, candidate.metadata)) { dispose(); return }
        if (UpdateChecker.isCiChannel()) {
            dispose()
            startFromSelectedSource(candidate.metadata)
            return
        }
        ticket = DialogCoordinator.transfer(host, ticket, "update-source", { dispose() }) ?: return
        notes = null
        choice = Choice(candidate.metadata)
    }

    fun dismiss(candidate: Choice) {
        if (notes === candidate || choice === candidate) dispose()
    }

    fun selectSource(candidate: Choice, sourceId: String) {
        if (canUsePicker(candidate) && UpdateChecker.hasUpdateSource(candidate.metadata, sourceId)) {
            selectedSourceId = sourceId
        }
    }

    fun actOnSource(candidate: Choice, copy: Boolean) {
        if (!canUsePicker(candidate) || UpdateChecker.downloadInProgress()) return
        val sourceId = selectedSourceId ?: return
        if (!copy) {
            ticket = DialogCoordinator.transfer(host, ticket, "update-download", { cancel(); dispose() }) ?: return
            cardOwned = false
            cardProgress = -2f
            lastDownload = candidate.metadata
        }
        choice = null
        selectedSourceId = null
        UpdateChecker.composeSelectSource(host, candidate.metadata, sourceId, copy)
        poll()
    }

    private fun canUsePicker(candidate: Choice): Boolean {
        if (choice !== candidate || !DialogCoordinator.owns(ticket) || !DialogCoordinator.isResumed()) return false
        if (!UpdateChecker.composeUpdateAvailable(host, candidate.metadata)) { dispose(); return false }
        return true
    }

    fun dispose() {
        notes = null
        choice = null
        selectedSourceId = null
        DialogCoordinator.release(ticket)
        ticket = null
    }

    fun cancel() {
        UpdateChecker.composeCancelDownload(host)
        poll()
    }

    fun retry() {
        error = ""
        lastDownload?.let { open(it, sourcePicker = !UpdateChecker.isCiChannel()) }
    }

    fun poll() {
        val candidate = notes ?: choice
        if (candidate != null && !candidate.metadata.current(host)) dispose()
        downloadBusy = UpdateChecker.downloadInProgress()
        progress = UpdateChecker.composeDownloadProgress(host)
        cardProgress = if (cardOwned) progress else -2f
        UpdateChecker.composeDownloadFailure(host)?.let { failure ->
            // 安装前复验可晚于下载结束；按下载代次保留内联错误归属。
            if ((failure.generation != 0 && failure.generation == cardGeneration) ||
                (cardOwned && cardGeneration == 0)) cardError = failure.error else error = failure.error
        }
        if (notes == null && choice == null && progress < -1f) {
            if (cardOwned) {
                ticket?.let { DialogCoordinator.release(it) }
                ticket = null
                cardOwned = false
            } else if (ticket != null) dispose()
        }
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
            onDownload = { updates.confirm(notes) },
            onDismiss = { updates.dismiss(notes) })
        val selected = updates.choice
        LaunchedEffect(softwareLine) {
            updates.poll()
        }
        if (selected != null) {
            val entries = remember(selected) {
                val sources = JSONObject(UpdateChecker.sourcesJson(host)).optJSONArray("sources")
                (0 until (sources?.length() ?: 0)).mapNotNull { sources?.optJSONObject(it) }
            }
            val selectedIndex = entries.indexOfFirst { it.optString("id") == updates.selectedSourceId }
            CouiUpdateLineDialog(
                title = stringResource(R.string.update_copy_link_pick), selectedIndex = selectedIndex,
                items = entries.map { ListDialogItem(it.optString("name")) },
                onSelect = { i -> entries.getOrNull(i)?.let { updates.selectSource(selected, it.optString("id")) } },
                onDismiss = { updates.dismiss(selected) },
                negative = DialogButtonBarAction(stringResource(R.string.update_action_copy), enabled = selectedIndex >= 0) {
                    updates.actOnSource(selected, copy = true)
                },
                positive = DialogButtonBarAction(stringResource(R.string.update_action_download),
                    enabled = selectedIndex >= 0, recommended = true) {
                    updates.actOnSource(selected, copy = false)
                },
            )
        }
        if (!updates.cardOwned) {
            CouiDownloadDialog(updates.progress, onCancel = updates::cancel)
            if (updates.error.isNotEmpty()) CouiChoiceDialog(
                title = stringResource(R.string.update_failed), summary = updates.error,
                items = listOf(ListDialogItem(stringResource(if (UpdateChecker.isCiChannel())
                    R.string.update_action_download else R.string.update_reselect_source))),
                onSelect = { updates.retry() }, onDismiss = { updates.error = "" },
            )
        }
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
private fun CouiUpdateNotesDialog(metadata: UpdateChecker.Metadata, onDownload: () -> Unit, onDismiss: () -> Unit) {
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
            positive = DialogButtonBarAction(stringResource(R.string.update_action_download), recommended = true, onClick = onDownload),
        )
    }
}

@Composable
internal fun CouiAnnouncementDialog(notice: JSONObject, onConfirm: (Boolean) -> Unit, onClose: () -> Unit) {
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    val title = notice.optString("title").ifBlank { stringResource(R.string.notice_title) }
    val date = notice.optString("date").trim()
    val hasReminder = notice.optString("id").isNotBlank()
    var dontRemind by remember(notice.optString("id")) { mutableStateOf(false) }
    CouiOverlayLifetime {
        // The security dialog does not expose its action style. Keep its outside/back
        // dismissal rules with a non-draggable COUI panel and explicit action slots.
        OverlayBottomSheet(
            show = true, title = null,
            onDismissRequest = onClose, dismissOnClickOutside = false,
            draggable = false, enablePullUp = false, showDragHandle = false,
            cornerRadius = DialogDefaults.CornerRadius, sheetMaxWidth = DialogDefaults.MaxWidth,
            outsideMargin = DialogDefaults.outsideMargin, insideMargin = DpSize(0.dp, 0.dp),
            backgroundModifier = blur?.backgroundModifier ?: Modifier,
            backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(), materialStroke = blur != null,
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                Column(Modifier.weight(1f, fill = false).heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                    Text(if (date.isEmpty()) title else "$title · $date",
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        textAlign = TextAlign.Center, style = COUITheme.textStyles.headlineS,
                        color = COUITheme.colorScheme.labelPrimary)
                    Text(notice.optString("text"), modifier = Modifier.padding(bottom = 12.dp),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                }
                if (hasReminder) Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                        .toggleable(value = dontRemind, interactionSource = null, indication = null,
                            role = Role.Checkbox, onValueChange = { dontRemind = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(state = ToggleableState(dontRemind), onClick = null)
                    Text(stringResource(R.string.cuu_notice_remember),
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                }
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = onClose),
                    positive = DialogButtonBarAction(stringResource(R.string.cuu_notice_done), recommended = true) {
                        onConfirm(hasReminder && dontRemind)
                    },
                )
            }
        }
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
internal fun CouiUpdateLineDialog(
    items: List<ListDialogItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.cuu_source),
    negative: DialogButtonBarAction = DialogButtonBarAction(stringResource(android.R.string.cancel), onClick = onDismiss),
    positive: DialogButtonBarAction? = null,
) {
    val blur = panelBlur(MaterialBlurDefaults::dialog)
    CouiOverlayLifetime {
        OverlaySingleChoiceDialog(show = true, title = title,
            items = items, selectedIndex = selectedIndex, onSelectedIndexChange = onSelect,
            onDismissRequest = onDismiss, negative = negative, positive = positive,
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
