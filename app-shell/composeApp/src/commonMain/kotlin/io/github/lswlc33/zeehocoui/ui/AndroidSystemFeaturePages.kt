package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.*
import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import kotlinx.serialization.json.*
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.AppFeatureWriteTicket
import io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort
import io.github.lswlc33.zeehocoui.platform.LocalMediaHostPort
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.getString
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.Check
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import org.jetbrains.compose.resources.stringResource

public val androidSystemFeatureRoutes: Set<String> = setOf("messages", "services")

/** The same message and service tree reads through the captured shared repository identity. */
@Composable
public fun AndroidSystemFeaturePage(
    id: String,
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    require(id in androidSystemFeatureRoutes) { "Unsupported Android system feature: $id" }
    key(state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch) {
        when (id) {
            "messages" -> AndroidSystemMessagesPage(state, onBack, modifier)
            "services" -> AndroidSystemServicesPage(state, onBack, modifier)
        }
    }
}

@Composable
private fun AndroidSystemMessagesPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    CouiPage(title = stringResource(Res.string.asp_cmi_title), onBack = onBack, modifier = modifier,
        overlays = { AndroidSystemMessagesSheet(state, show = true, onDismiss = onBack) }) {}
}

/** The top-bar inbox stays over its originating page. Local reads never mark unseen server rows. */
@Composable
internal fun AndroidSystemMessagesSheet(state: AppState, show: Boolean, onDismiss: () -> Unit) {
    key(state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch) {
        AndroidSystemMessageInbox(state, show, onDismiss)
    }
}

internal fun systemMessagePageTerminal(data: JsonObject, rawCount: Int, page: Int, pageSize: Int): Boolean {
    fun number(vararg keys: String): Long? = keys.firstNotNullOfOrNull { (data[it] as? JsonPrimitive)?.longOrNull?.takeIf { n -> n >= 0 } }
    val pages = number("totalPages", "pages", "pageCount")
    val total = number("total", "totalCount", "totalElements")
    val observedEnd = (page.toLong() - 1) * pageSize + rawCount
    return rawCount < pageSize || (data["hasNext"] as? JsonPrimitive)?.booleanOrNull == false ||
        (data["hasMore"] as? JsonPrimitive)?.booleanOrNull == false ||
        pages != null && pages > 0 && page.toLong() == pages ||
        total != null && total >= observedEnd && total <= page.toLong() * pageSize
}

internal fun systemMessageUnread(server: Int?, rows: List<AndroidSystemMessage>, read: Set<String>, complete: Boolean): Int? {
    if (server == null) return null
    val remaining = (server - rows.filter { it.unread && it.id in read }.map { it.id }.distinct().size).coerceAtLeast(0)
    val observed = rows.mapTo(hashSetOf()) { it.id }
    return remaining.takeIf { it == 0 || read.isEmpty() || complete || read.all { id -> id in observed } }
}

@Composable
private fun AndroidSystemMessageInbox(state: AppState, show: Boolean, onDismiss: () -> Unit) {
    val host = LocalSystemHostPort.current
    val repository = host.repository
    val scope = rememberCoroutineScope()
    val systemIdentity = remember(state.accountEpoch, state.vehicleEpoch) { SystemHostIdentity.capture(state) }
    val identity = remember(repository, systemIdentity) { repository?.captureFeatureIdentity() }
    val active = rememberUpdatedState(show)
    val storedReads = host.messageReadIds(systemIdentity)
    var localReads by remember { mutableStateOf(emptySet<String>()) }
    var rows by remember { mutableStateOf(emptyList<AndroidSystemMessage>()) }
    var serverUnread by remember { mutableStateOf<Int?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var nextPage by remember { mutableIntStateOf(1) }
    var fingerprints by remember { mutableStateOf(emptySet<String>()) }
    var issue by remember { mutableStateOf<org.jetbrains.compose.resources.StringResource?>(null) }
    var busy by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var ticket by remember { mutableStateOf<AppFeatureWriteTicket?>(null) }
    var detail by remember { mutableStateOf<AndroidSystemMessage?>(null) }
    val listState = rememberLazyListState()
    fun current(): Boolean = active.value && identity != null && repository?.featureIdentityCurrent(identity) == true
    fun mark(ids: Set<String>) {
        if (!current()) return
        val accepted = ids.filter { it.isNotBlank() && it.length <= 256 }.toSet()
        localReads = localReads + accepted
        host.markMessagesRead(systemIdentity, accepted)
    }
    fun close() {
        mark(rows.mapTo(linkedSetOf()) { it.id })
        readJob?.cancel()
        ticket?.let { repository?.cancelFeatureWrite(it.id) }; ticket = null
        detail = null
        onDismiss()
    }
    fun load(reset: Boolean) {
        val repo = repository ?: return
        val captured = identity ?: return
        if (!current() || busy && !reset || !hasMore && !reset || state.account == null) return
        if (reset) { readJob?.cancel(); generation++ }
        val run = generation
        val page = if (reset) 1 else nextPage
        busy = true; issue = null
        readJob = scope.launch {
            try {
                val unread = if (reset) async { repo.callFeature(captured, "msg_unread") } else null
                val reply = repo.callFeature(captured, "msg_list", mapOf("page" to page.toString(), "pageSize" to "20"))
                check(reply.ok)
                val data = reply.obj()
                val raw = data["messageVOList"] as? JsonArray ?: data["list"] as? JsonArray ?: error("MESSAGE_PAGE_INVALID")
                val parsed = androidSystemMessages(state.copy(responses = mapOf("msg_list" to reply)))
                val count = unread?.await()?.takeIf { it.ok }?.obj()?.get("noRead") as? JsonPrimitive
                ensureActive()
                if (!current() || generation != run) return@launch
                val merged = linkedMapOf<String, AndroidSystemMessage>()
                fun key(row: AndroidSystemMessage): String = row.id.takeIf(String::isNotBlank)?.let { "id:" + it }
                    ?: row.title + "\n" + row.time + "\n" + row.body
                if (!reset) rows.forEach { merged[key(it)] = it }
                val before = merged.size
                parsed.rows.forEach { merged[key(it)] = it }
                val fingerprint = raw.toString()
                val repeated = page > 1 && (fingerprint in fingerprints || merged.size == before && raw.isNotEmpty())
                rows = merged.values.toList()
                fingerprints = (if (reset) emptySet() else fingerprints) + fingerprint
                nextPage = page + 1; loaded = true
                hasMore = !repeated && !systemMessagePageTerminal(data, raw.size, page, 20)
                if (reset) serverUnread = count?.intOrNull?.takeIf { it >= 0 } ?: parsed.unreadCount
                if (repeated) issue = Res.string.sys_panel_message_repeated
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current() && generation == run) issue = Res.string.sys_panel_message_failed }
            finally { if (generation == run) busy = false }
        }
    }
    LaunchedEffect(show, identity) {
        if (show) { localReads = emptySet(); loaded = false; hasMore = true; nextPage = 1; fingerprints = emptySet(); rows = emptyList(); load(true) }
        else { readJob?.cancel(); ticket?.let { repository?.cancelFeatureWrite(it.id) }; ticket = null; detail = null }
    }
    LaunchedEffect(show, identity, listState) {
        if (show) snapshotFlow {
            val layout = listState.layoutInfo
            // Wait for newly appended rows to be measured before accepting another bottom event.
            val expectedItems = rows.size.coerceAtLeast(1) + 2 // section, rows or empty state, footer
            loaded && hasMore && !busy && issue == null && layout.totalItemsCount == expectedItems &&
                layout.visibleItemsInfo.lastOrNull()?.key == "messages_footer" && !listState.canScrollForward
        }.collect { bottom -> if (bottom) load(false) }
    }
    val pending = rememberUpdatedState(ticket)
    DisposableEffect(repository, identity) {
        onDispose { readJob?.cancel(); pending.value?.let { repository?.cancelFeatureWrite(it.id) } }
    }
    val read = storedReads + localReads
    val unread = systemMessageUnread(serverUnread, rows, read, loaded && !hasMore && issue == null)
    val cardColors = CardDefaults.defaultColors()
    CouiBottomSheet(show = show, title = stringResource(Res.string.asp_cmi_title), heightFraction = 0.82f,
        subtitle = unread?.let { stringResource(Res.string.asp_cmi_unread_total, it) },
        scrollContent = false, onDismiss = { if (detail != null) detail = null else close() },
        startAction = {
            IconButton(enabled = !busy && current() && state.account != null, onClick = {
                val repo = repository; val captured = identity
                if (repo != null && captured != null) { busy = true; scope.launch {
                    try { ticket = repo.prepareFeatureWrite(captured, "msg_read_all") }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (current()) issue = Res.string.sys_panel_message_failed }
                    finally { busy = false }
                } }
            }) { Icon(COUIIcons.Basic.Check, stringResource(Res.string.asp_cms_read_all), Modifier.size(24.dp)) }
        },
        endAction = {
            IconButton(enabled = !busy && current(), onClick = { load(true) }) {
                if (busy) CircularProgressIndicator(size = 24.dp)
                else Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cms_refresh), Modifier.size(24.dp))
            }
        },
    ) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
            item(key = "messages_header", contentType = "messages_header") {
                PreferenceCategory(title = stringResource(Res.string.asp_cmi_vehicle_section))
            }
            if (rows.isEmpty()) item(key = "messages_empty", contentType = "messages_empty") {
                Text(stringResource(if (loaded) Res.string.asp_home_msg_empty else Res.string.asp_home_msg_not_loaded),
                    style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(16.dp))
            }
            itemsIndexed(rows, key = { _, message ->
                if (message.id.isNotBlank()) "message:id:" + message.id
                else "message:content:" + message.title + "\n" + message.time + "\n" + message.body
            }, contentType = { _, _ -> "message" }) { index, message ->
                val top = if (index == 0) CardDefaults.CornerRadius else 0.dp
                val bottom = if (index == rows.lastIndex) CardDefaults.CornerRadius else 0.dp
                CompositionLocalProvider(LocalCardListPosition provides cardListPositionOf(index, rows.size),
                    LocalContentColor provides cardColors.contentColor) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .semantics(mergeDescendants = false) { isTraversalGroup = true }
                        .squircleSurface(color = cardColors.color, topStart = top, topEnd = top,
                            bottomEnd = bottom, bottomStart = bottom, weight = COUIRoundCorner.Normal.Weight)) {
                        val pendingRead = message.unread && message.id !in read
                        BasicComponent(title = message.title.ifBlank { stringResource(Res.string.asp_home_msg_untitled) },
                            summary = listOf(stringResource(if (pendingRead) Res.string.asp_home_msg_unread_row else Res.string.asp_home_msg_read_row), message.time).filter(String::isNotBlank).joinToString(" · "),
                            startAction = { Icon(COUIIcons.Email, null, Modifier.size(24.dp), tint = if (pendingRead) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary) },
                            startBadge = pendingRead, endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary) },
                            onClick = { if (current()) { mark(setOf(message.id)); detail = message } })
                    }
                }
            }
            item(key = "messages_footer", contentType = "messages_footer") {
                Column(Modifier.fillMaxWidth().padding(top = if (rows.isEmpty()) 0.dp else 16.dp)) {
                    val error = issue
                    when {
                        error != null -> BasicComponent(title = stringResource(error), summary = stringResource(Res.string.sys_panel_message_retry), onClick = { load(true) })
                        loaded && !hasMore -> Text(stringResource(Res.string.sys_panel_message_end), style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(16.dp))
                        else -> Spacer(Modifier.height(1.dp))
                    }
                }
            }
        }
    }
    CouiOverlayDialog(show = show && ticket != null, title = stringResource(Res.string.asp_cms_read_all),
        summary = stringResource(Res.string.asp_cmi_read_all_confirm), onDismissRequest = { ticket?.let { repository?.cancelFeatureWrite(it.id) }; ticket = null }) {
        DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { ticket?.let { repository?.cancelFeatureWrite(it.id) }; ticket = null },
            positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), recommended = true, enabled = !busy && current()) {
                val confirmed = ticket; ticket = null
                val repo = repository
                if (confirmed != null && repo != null) { busy = true; scope.launch {
                    try { check(repo.confirmFeatureWrite(confirmed.id).ok); if (current()) { mark(rows.mapTo(linkedSetOf()) { it.id }); busy = false; load(true) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (current()) issue = Res.string.sys_panel_message_failed }
                    finally { busy = false }
                } }
            })
    }
    val message = detail
    CouiOverlayDialog(show = show && message != null, title = message?.title?.ifBlank { stringResource(Res.string.asp_home_msg_untitled) },
        summary = message?.body, onDismissRequest = { detail = null }, customContent = {
            if (show && state.mapVisible) message?.imageUrl?.let { AndroidSystemMessageImage(it, state.mapVisible) }
        }) { DialogButtonBar(negative = null, positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), recommended = true) { detail = null }) }
}

@OptIn(ExperimentalResourceApi::class)
@Composable
private fun AndroidSystemMessageImage(url: String, visible: Boolean) {
    val media = LocalMediaHostPort.current
    val repository = LocalSystemHostPort.current.repository
    val identity = remember(repository, url) { repository?.captureFeatureIdentity() }
    val client = remember(media) { media.createResourceClient() }
    val visibility = rememberUpdatedState(visible)
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(client) { onDispose { client?.close() } }
    LaunchedEffect(url, visible, client) {
        bitmap = null
        if (!visible || client == null) return@LaunchedEffect
        try {
            val cloud = AndroidMediaPublicCloud(client) { visibility.value && (identity == null || repository?.featureIdentityCurrent(identity) == true) }
            val authorized = cloud.authorize(url) ?: return@LaunchedEffect
            val bytes = cloud.asset(authorized, 4 * 1024 * 1024)
            bitmap = withContext(Dispatchers.Default) { bytes.decodeToImageBitmap() }
            bytes.fill(0)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { bitmap = null }
    }
    if (visible) bitmap?.let { image -> Image(image, contentDescription = null, modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).padding(horizontal = 24.dp)) }
}

@Composable
private fun AndroidSystemServicesPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val service = androidSystemService(state)
    val unknown = stringResource(Res.string.asp_unknown)
    val loaded = state.account != null && state.responses["service_recharge"]?.ok == true
    val feedback = rememberAndroidSystemFeedback()
    val repository = LocalSystemHostPort.current.repository
    val scope = rememberCoroutineScope()
    val identity = remember(repository, state.accountEpoch, state.vehicleEpoch) { repository?.captureFeatureIdentity() }
    var busy by remember { mutableStateOf(false) }
    fun refresh() { if (!busy) scope.launch {
        if (repository == null || identity == null || state.vehicle == null) return@launch
        busy = true
        try { repository.callFeature(identity, "service_recharge") }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback.snackbar.showSnackbar(getString(Res.string.sys_failed)) }
        finally { busy = false }
    } }
    LaunchedEffect(identity) { refresh() }
    CouiPage(title = stringResource(Res.string.asp_cf_services), onBack = onBack, modifier = modifier,
        snackbarHostState = feedback.snackbar, onRefresh = { refresh() }, actions = {
            IconButton(enabled = !busy, onClick = { refresh() }) { Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cms_refresh), Modifier.size(24.dp)) }
        }) {
        item("services") {
            AndroidSystemCard {
                if (service == null) {
                    item { BasicComponent(summary = stringResource(if (loaded) Res.string.asp_sv_no_service else Res.string.asp_service_not_loaded)) }
                } else {
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_vehicle), summary = service.vehicle.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_end_date), summary = service.endDate.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_days_left), summary = service.daysLeft.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_activate_date), summary = service.activateDate.ifBlank { unknown }) }
                    item { BasicComponent(title = stringResource(Res.string.asp_sv_raw_status), summary = service.rawStatus.ifBlank { unknown }) }
                    item { BasicComponent(summary = stringResource(Res.string.asp_sv_status_note)) }
                }
            }
        }
    }
}
