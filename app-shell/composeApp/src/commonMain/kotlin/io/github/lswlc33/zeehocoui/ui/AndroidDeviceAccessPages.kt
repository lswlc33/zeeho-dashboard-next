package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppFailure
import kotlinx.coroutines.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Edit
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidDeviceSharePage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val handle = LocalAndroidDeviceCloud.current
    var rows by remember(handle) { mutableStateOf<List<AndroidDeviceShareRow>?>(null) }
    var pageBusy by remember(handle) { mutableStateOf(false) }
    var shareBusyKeys by remember(handle) { mutableStateOf<Set<String>>(emptySet()) }
    var failed by remember(handle) { mutableStateOf(false) }
    fun shareWriteKey(row: AndroidDeviceShareRow?): String =
        row?.id?.takeIf { it.isNotBlank() }?.let { "id:" + it } ?: row?.let { "identity:" + it.phone + ":" + it.userId } ?: "new"
    fun load(operation: suspend () -> List<AndroidDeviceShareRow>) {
        val page = handle ?: return
        if (pageBusy || shareBusyKeys.isNotEmpty() || !page.active()) return
        pageBusy = true
        page.scope.launch {
            try {
                val next = operation()
                if (page.active()) { rows = next; failed = false }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (page.active()) { failed = true; feedback.notice((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED") }
            } finally { pageBusy = false }
        }
    }
    fun canWrite(row: AndroidDeviceShareRow?) = !pageBusy && !failed && rows != null &&
        (row == null || row in rows.orEmpty()) && shareWriteKey(row) !in shareBusyKeys
    fun write(row: AndroidDeviceShareRow?, operation: suspend () -> List<AndroidDeviceShareRow>) {
        val page = handle ?: return
        if (!canWrite(row) || !page.active()) return
        val key = shareWriteKey(row)
        shareBusyKeys = shareBusyKeys + key
        page.scope.launch {
            try {
                val next = operation()
                if (page.active()) { rows = next; failed = false; feedback.notice("DEVICE_SAVED") }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (page.active()) { failed = true; feedback.notice((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED") }
            } finally { shareBusyKeys = shareBusyKeys - key }
        }
    }
    LaunchedEffect(handle) { handle?.let { page -> load({ page.shares.load() }) } }
    var editor by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<AndroidDeviceShareRow?>(null) }
    var cancel by remember { mutableStateOf<AndroidDeviceShareRow?>(null) }
    var phone by remember { mutableStateOf("") }
    var positioning by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    fun openEditor(row: AndroidDeviceShareRow?) {
        if (handle == null || shareBusyKeys.contains(shareWriteKey(row))) return
        edit = row; phone = row?.phone.orEmpty()
        positioning = row?.positioning ?: false; history = row?.rideHistory ?: false; editor = true
    }
    CouiPage(title = stringResource(Res.string.device_parity_cap_share_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar, floatingToolbarScrim = true,
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true, defaultWindowInsetsPadding = false) {
                FloatingEditToolbarItem(onClick = { openEditor(null) }, icon = COUIIcons.Add,
                    label = stringResource(Res.string.device_parity_cap_share_add), enabled = handle != null && !shareBusyKeys.contains("new"))
                FloatingEditToolbarItem(onClick = { handle?.let { page -> load({ page.shares.load() }) } }, icon = COUIIcons.Refresh,
                    label = stringResource(Res.string.device_parity_cap_refresh), enabled = handle != null && !pageBusy && shareBusyKeys.isEmpty())
            }
        },
        overlays = {
            CouiOverlayDialog(show = editor, title = stringResource(if (edit == null) Res.string.device_parity_cap_share_add else Res.string.device_parity_cap_share_permissions),
                onDismissRequest = { editor = false }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item { if (edit == null) InputPreference(value = phone, onValueChange = { phone = it.filter { char -> char in '0'..'9' }.take(11) },
                                title = stringResource(Res.string.device_parity_cap_phone), hint = stringResource(Res.string.device_parity_cap_phone_hint),
                                maxCount = 11, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                            else BasicComponent(title = androidDeviceMaskPhone(phone)) }
                            item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_positioning), checked = positioning,
                                onCheckedChange = { positioning = it }) }
                            item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_ride_history), checked = history,
                                onCheckedChange = { history = it }) }
                        }
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { editor = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm),
                        enabled = canWrite(edit) && phone.matches(Regex("[0-9]{11}")), recommended = true) {
                        val draft = edit?.copy(positioning = positioning, rideHistory = history)
                            ?: AndroidDeviceShareRow("", phone, "", "", positioning, history)
                        editor = false
                        handle?.let { page -> write(edit) { page.shares.save(draft) } }
                    })
            }
            CouiOverlayDialog(show = cancel != null, title = stringResource(Res.string.device_parity_cap_share_cancel),
                summary = stringResource(Res.string.device_parity_cap_share_cancel_confirm, androidDeviceMaskPhone(cancel?.phone.orEmpty())),
                onDismissRequest = { cancel = null }) {
                val row = cancel
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_keep)) { cancel = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_share_cancel),
                        enabled = row != null && canWrite(row) && row.phone.isNotBlank() && row.userId.isNotBlank(), recommended = true) {
                        cancel = null
                        if (row != null) handle?.let { page -> write(row) { page.shares.cancel(row) } }
                    })
            }
        }) {
        if (handle != null && rows == null && (!failed || pageBusy)) {
            item("share_loading") { LoadingPlaceholder(height = 200.dp) }
            return@CouiPage
        }
        item("share_header") { PreferenceCategory(title = stringResource(Res.string.device_parity_cap_share_list)) }
        item("share_empty") {
            DashboardCardVisibility(visible = rows.isNullOrEmpty()) {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    BasicComponent(title = stringResource(when {
                        state?.vehicle == null -> Res.string.device_parity_cap_choose_vehicle
                        failed -> Res.string.device_wiring_failed
                        rows == null -> Res.string.device_parity_list_unread
                        else -> Res.string.device_parity_cap_share_empty
                    }), summary = if (handle == null) stringResource(Res.string.device_wiring_owner_required) else null)
                }
            }
        }
        rows.orEmpty().forEach { row -> item("share_" + row.id.ifBlank { row.phone + ":" + row.userId }) {
            val rowBusy = shareBusyKeys.contains(shareWriteKey(row))
            Card(Modifier.animateItem().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item { BasicComponent(title = row.name.ifBlank { stringResource(Res.string.device_parity_cap_share_user) },
                        summary = androidDeviceMaskPhone(row.phone), startAction = {
                            DeviceShareAvatar(row.avatar, handle)
                        }, enabled = handle != null && !rowBusy && row.id.isNotBlank(), onClick = { openEditor(row) }) }
                    item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_positioning), checked = row.positioning,
                        enabled = handle != null && !rowBusy && row.id.isNotBlank(), onCheckedChange = { value -> openEditor(row); positioning = value }) }
                    item { SwitchPreference(title = stringResource(Res.string.device_parity_cap_ride_history), checked = row.rideHistory,
                        enabled = handle != null && !rowBusy && row.id.isNotBlank(), onCheckedChange = { value -> openEditor(row); history = value }) }
                    item { BasicComponent(title = stringResource(Res.string.device_parity_cap_share_cancel),
                        enabled = handle != null && !rowBusy && row.phone.isNotBlank() && row.userId.isNotBlank(), onClick = { cancel = row }) }
                }
            }
        } }
        item("share_toolbar_inset") { Spacer(Modifier.height(84.dp)) }
    }
}

@Composable
private fun DeviceShareAvatar(url: String, handle: AndroidDeviceCloudHandle?) {
    val media = LocalMediaHostPort.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val active = rememberUpdatedState(focused && handle?.active() == true)
    val client = remember(media) { media.createResourceClient() }
    var image by remember(handle, url) { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(client) { onDispose { client?.close() } }
    LaunchedEffect(handle, url, focused, client) {
        if (!active.value || client == null || url.isBlank()) return@LaunchedEffect
        try {
            val cloud = AndroidMediaPublicCloud(client) { active.value && handle?.active() == true }
            val safe = cloud.authorize(url) ?: return@LaunchedEffect
            val bytes = cloud.asset(safe, 4 * 1024 * 1024)
            try {
                val decoded = media.decodeImage(bytes)
                if (active.value && handle?.active() == true) image = decoded
            } finally { bytes.fill(0) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { image = null }
    }
    Box(Modifier.size(40.dp).clip(CircleShape).background(COUITheme.colorScheme.container8), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(COUIIcons.Contacts, null, Modifier.size(22.dp), tint = COUITheme.colorScheme.labelSecondary)
    }
}

@Composable
internal fun AndroidDeviceNfcPage(state: AppState?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberDevicePageFeedback()
    val handle = LocalAndroidDeviceCloud.current
    var rows by remember(handle) { mutableStateOf<List<AndroidDeviceNfcRow>?>(null) }
    var busy by remember(handle) { mutableStateOf(false) }
    var reading by remember(handle) { mutableStateOf(false) }
    var failed by remember(handle) { mutableStateOf(false) }
    var cleanupPending by remember(handle) { mutableStateOf(false) }
    var stage by remember(handle) { mutableStateOf(AndroidDeviceNfcStage.Idle) }
    var learnJob by remember(handle) { mutableStateOf<Job?>(null) }
    val defaultName = stringResource(Res.string.device_parity_cap_nfc_default_name, "%slot%")
    val home = state?.responses?.get("vehicle_home")?.takeIf { it.ok }?.data as? JsonObject
    val online = (home?.get("online") as? JsonPrimitive)?.content
    val knownOffline = online in setOf("false", "0")
    fun canWrite(row: AndroidDeviceNfcRow?) = !busy && !reading && !failed && !cleanupPending &&
        rows != null && (row == null || row in rows.orEmpty())
    fun run(operation: suspend () -> List<AndroidDeviceNfcRow>, target: AndroidDeviceNfcRow? = null) {
        val page = handle ?: return
        if (busy || reading || !page.active() || (target != null && !canWrite(target))) return
        reading = target == null && !cleanupPending
        busy = !reading
        page.scope.launch {
            try {
                val next = operation()
                if (page.active()) { rows = next; failed = false; if (target != null) feedback.notice("DEVICE_SAVED") }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (page.active()) { failed = true; feedback.notice((failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED") }
            } finally { busy = false; reading = false; cleanupPending = page.nfc.needsCleanup }
        }
    }
    fun startLearning() {
        val page = handle ?: return
        if (!canWrite(null) || !page.active()) return
        busy = true
        val job = page.scope.launch(start = CoroutineStart.LAZY) {
            var notice = "CANCELLED"
            try {
                val named = page.nfc.learn({ slot -> defaultName.replace("%slot%", slot.ifBlank {
                    ((rows.orEmpty().mapNotNull { it.slot.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()
                }) }, { stage = it })
                notice = if (named) "DEVICE_LEARNED" else "DEVICE_NAME_FAILED"
                val next = page.nfc.load()
                if (page.active()) { rows = next; failed = false }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { notice = (failure as? AppFailure)?.code ?: "DEVICE_REQUEST_FAILED"; if (page.active()) failed = true }
            finally {
                busy = false; stage = AndroidDeviceNfcStage.Idle; learnJob = null
                cleanupPending = page.nfc.needsCleanup
                if (page.active()) {
                    feedback.notice(if (cleanupPending) "DEVICE_EXIT_FAILED" else notice)
                    if (!cleanupPending && notice == "CANCELLED") run({ page.nfc.load() })
                }
            }
        }
        learnJob = job; job.start()
    }
    LaunchedEffect(handle) { handle?.let { page -> run({ page.nfc.load() }) } }
    var confirmLearn by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<AndroidDeviceNfcRow?>(null) }
    var remove by remember { mutableStateOf<AndroidDeviceNfcRow?>(null) }
    var draft by remember { mutableStateOf("") }
    CouiPage(title = stringResource(Res.string.device_parity_cap_nfc_title), onBack = onBack, modifier = modifier,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar, floatingToolbarScrim = true,
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true, defaultWindowInsetsPadding = false) {
                FloatingEditToolbarItem(onClick = { confirmLearn = true }, icon = COUIIcons.Add,
                    label = stringResource(Res.string.device_parity_cap_nfc_add), enabled = handle != null && !busy && !cleanupPending && !knownOffline)
                FloatingEditToolbarItem(onClick = { handle?.let { page -> run({ page.nfc.load() }) } }, icon = COUIIcons.Refresh,
                    label = stringResource(Res.string.device_parity_cap_refresh), enabled = handle != null && !busy && !reading)
            }
        },
        overlays = {
            CouiOverlayDialog(show = confirmLearn, title = stringResource(Res.string.device_parity_cap_nfc_add),
                summary = stringResource(Res.string.device_parity_cap_learn_confirm), onDismissRequest = { confirmLearn = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { confirmLearn = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_start), enabled = canWrite(null) && !knownOffline, recommended = true) {
                        confirmLearn = false; if (!knownOffline) startLearning()
                    })
            }
            CouiOverlayDialog(show = rename != null, title = stringResource(Res.string.device_parity_cap_nfc_rename),
                onDismissRequest = { rename = null }, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(value = draft, onValueChange = { draft = it.take(20) },
                            title = stringResource(Res.string.device_parity_cap_nfc_name), maxCount = 20)
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { rename = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_confirm), enabled = rename != null && canWrite(rename) && draft.trim().isNotEmpty(), recommended = true) {
                        val row = rename; val name = draft; rename = null
                        if (row != null) handle?.let { page -> run({ page.nfc.rename(row, name) }, target = row) }
                    })
            }
            CouiOverlayDialog(show = remove != null, title = stringResource(Res.string.device_parity_cap_nfc_delete),
                summary = stringResource(Res.string.device_parity_cap_nfc_delete_confirm, remove?.name.orEmpty()), onDismissRequest = { remove = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_keep)) { remove = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_nfc_delete), enabled = remove != null && canWrite(remove), recommended = true) {
                        val row = remove; remove = null
                        if (row != null) handle?.let { page -> run({ page.nfc.remove(row) }, target = row) }
                    })
            }
        }) {
        item("nfc_actions") {
            DashboardCardVisibility(visible = learnJob != null || cleanupPending) {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        if (learnJob != null) {
                            item { BasicComponent(title = stringResource(when (stage) {
                                AndroidDeviceNfcStage.Starting -> Res.string.device_wiring_learn_starting
                                AndroidDeviceNfcStage.Waiting -> Res.string.device_wiring_learn_waiting
                                AndroidDeviceNfcStage.Stopping -> Res.string.device_wiring_learn_stopping
                                AndroidDeviceNfcStage.Naming -> Res.string.device_wiring_learn_naming
                                AndroidDeviceNfcStage.Idle -> Res.string.device_wiring_loading
                            }), summary = stringResource(Res.string.device_acceptance_cap_learn_touch_hint)) }
                            item { BasicComponent(title = stringResource(Res.string.device_wiring_learn_cancel),
                                enabled = stage in setOf(AndroidDeviceNfcStage.Starting, AndroidDeviceNfcStage.Waiting), onClick = { learnJob?.cancel() }) }
                        }
                        if (cleanupPending) item { BasicComponent(title = stringResource(Res.string.device_wiring_exit_retry),
                            summary = stringResource(Res.string.device_wiring_exit_failed), enabled = !busy, onClick = {
                                handle?.let { page -> run({
                                    if (!page.nfc.stopLearning()) throw AppFailure("DEVICE_EXIT_FAILED")
                                    page.nfc.load()
                                }) }
                            }) }
                    }
                }
            }
        }
        if (handle != null && rows == null && (!failed || reading)) {
            item("nfc_loading") { LoadingPlaceholder(height = 200.dp) }
            return@CouiPage
        }
        item("nfc_header") { PreferenceCategory(title = stringResource(Res.string.device_parity_cap_nfc_list)) }
        item("nfc_empty") {
            DashboardCardVisibility(visible = rows.isNullOrEmpty()) {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    BasicComponent(title = stringResource(when {
                        state?.vehicle == null -> Res.string.device_parity_cap_choose_vehicle
                        failed -> Res.string.device_wiring_failed
                        rows == null -> Res.string.device_parity_list_unread
                        else -> Res.string.device_parity_cap_nfc_empty
                    }), summary = if (handle == null) stringResource(Res.string.device_wiring_owner_required) else null)
                }
            }
        }
        rows.orEmpty().forEach { row -> item("nfc_" + row.id.ifBlank { row.slot }) {
            val canRename = handle != null && !busy && !cleanupPending && row.id.isNotBlank()
            val canDelete = handle != null && !busy && !cleanupPending && row.slot.toIntOrNull()?.let { it > 0 } == true
            Card(Modifier.animateItem().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = row.name.ifBlank { stringResource(Res.string.device_parity_cap_nfc_default_name, row.slot) },
                        summary = buildString {
                            append(stringResource(Res.string.device_parity_cap_nfc_slot, row.slot))
                            if (row.createdAt.isNotBlank()) {
                                append("\n")
                                append(stringResource(Res.string.device_parity_cap_nfc_created))
                                append(": ")
                                append(row.createdAt)
                            }
                        },
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        IconButton(
                            onClick = { rename = row; draft = row.name },
                            enabled = canRename,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(COUIIcons.Edit, stringResource(Res.string.device_parity_cap_nfc_rename), Modifier.size(24.dp))
                        }
                        IconButton(
                            onClick = { remove = row },
                            enabled = canDelete,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(COUIIcons.Delete, stringResource(Res.string.device_parity_cap_nfc_delete), Modifier.size(24.dp))
                        }
                    }
                }
            }
        } }
        item("nfc_toolbar_inset") { Spacer(Modifier.height(84.dp)) }
    }
}