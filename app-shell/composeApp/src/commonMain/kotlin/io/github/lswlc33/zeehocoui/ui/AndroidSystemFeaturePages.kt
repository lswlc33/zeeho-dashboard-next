package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import io.github.suqi8.coui.kmp.theme.COUITheme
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
    val feedback = rememberAndroidSystemFeedback()
    val inbox = androidSystemMessages(state)
    val repository = LocalSystemHostPort.current.repository
    val scope = rememberCoroutineScope()
    val identity = remember(repository, state.accountEpoch, state.vehicleEpoch) { repository?.captureFeatureIdentity() }
    var busy by remember { mutableStateOf(false) }
    var ticket by remember { mutableStateOf<AppFeatureWriteTicket?>(null) }
    val pending = rememberUpdatedState(ticket)
    suspend fun refresh() {
        val repo = repository ?: return
        val captured = identity ?: return
        if (state.account == null) return
        coroutineScope { listOf("msg_list", "msg_unread").map { endpoint -> async { repo.callFeature(captured, endpoint) } }.awaitAll() }
    }
    fun reload() { if (!busy) scope.launch {
        busy = true
        try { refresh() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback.snackbar.showSnackbar(getString(Res.string.sys_failed)) }
        finally { busy = false }
    } }
    LaunchedEffect(identity) { reload() }
    DisposableEffect(repository, identity) { onDispose { pending.value?.let { repository?.cancelFeatureWrite(it.id) } } }
    fun dismissReadAll() { ticket?.let { repository?.cancelFeatureWrite(it.id) }; ticket = null }
    var detail by remember { mutableStateOf<AndroidSystemMessage?>(null) }
    val unknown = stringResource(Res.string.asp_message_unread_unknown)
    CouiPage(
        title = stringResource(Res.string.asp_cmi_title),
        subtitle = inbox.unreadCount?.let { stringResource(Res.string.asp_cmi_unread_total, it) } ?: unknown,
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = feedback.snackbar,
        actions = {
            IconButton(enabled = !busy && state.account != null && repository != null, onClick = { scope.launch {
                busy = true
                try { if (identity != null && repository != null) ticket = repository.prepareFeatureWrite(identity, "msg_read_all") }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { feedback.snackbar.showSnackbar(getString(Res.string.sys_failed)) }
                finally { busy = false }
            } }) {
                Icon(COUIIcons.Basic.Check, stringResource(Res.string.asp_cms_read_all), Modifier.size(24.dp))
            }
            IconButton(enabled = !busy, onClick = { reload() }) {
                Icon(COUIIcons.Refresh, stringResource(Res.string.asp_cms_refresh), Modifier.size(24.dp))
            }
        },
        overlays = {
            CouiOverlayDialog(
                show = ticket != null,
                title = stringResource(Res.string.asp_cms_read_all),
                summary = stringResource(Res.string.asp_cmi_read_all_confirm),
                onDismissRequest = { dismissReadAll() },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.asp_cs_cancel)) { dismissReadAll() },
                    positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), recommended = true) {
                        val confirmed = ticket; ticket = null
                        if (confirmed != null && repository != null) scope.launch {
                            busy = true
                            try {
                                val reply = repository.confirmFeatureWrite(confirmed.id)
                                check(reply.ok)
                                refresh()
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { feedback.snackbar.showSnackbar(getString(Res.string.sys_failed)) }
                            finally { busy = false }
                        }
                    },
                )
            }
            detail?.let { message ->
                val title = message.title.ifBlank { stringResource(Res.string.asp_home_msg_untitled) }
                CouiOverlayDialog(
                    show = true,
                    title = title,
                    summary = message.body,
                    onDismissRequest = { detail = null },
                    customContent = { if (state.mapVisible) message.imageUrl?.let { url -> AndroidSystemMessageImage(url, state.mapVisible) } },
                ) {
                    DialogButtonBar(negative = null,
                        positive = DialogButtonBarAction(stringResource(Res.string.asp_cs_confirm), recommended = true) { detail = null })
                }
            }
        },
    ) {
        item("message_section") { PreferenceCategory(title = stringResource(Res.string.asp_cmi_vehicle_section)) }
        if (inbox.rows.isEmpty()) {
            item("message_empty") {
                Text(stringResource(if (inbox.loaded) Res.string.asp_home_msg_empty else Res.string.asp_home_msg_not_loaded),
                    style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
        } else {
            item("message_rows") {
                AndroidSystemCard {
                    inbox.rows.forEach { message ->
                        item {
                            val status = stringResource(if (message.unread) Res.string.asp_home_msg_unread_row else Res.string.asp_home_msg_read_row)
                            BasicComponent(
                                title = message.title.ifBlank { stringResource(Res.string.asp_home_msg_untitled) },
                                summary = listOf(status, message.time).filter(String::isNotBlank).joinToString(" · "),
                                startAction = { Icon(COUIIcons.Email, null, Modifier.size(24.dp),
                                    tint = if (message.unread) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary) },
                                startBadge = message.unread,
                                endIcon = { Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary) },
                                onClick = { detail = message },
                            )
                        }
                    }
                }
            }
        }
    }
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
