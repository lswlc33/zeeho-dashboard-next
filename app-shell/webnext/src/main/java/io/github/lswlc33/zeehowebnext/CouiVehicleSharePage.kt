package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbar
import io.github.suqi8.coui.kmp.basic.FloatingEditToolbarItem
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 永久分享独立入口；仅显式确认发送写入，权限以写后回读为准。 */
@Composable
// 已废弃：主入口已迁移至 AndroidDeviceSharePage (composeApp/src/commonMain/.../ui/AndroidDeviceAccessPages.kt)，请勿再修改此旧页面。
@Deprecated("已废弃：已迁移至 AndroidDeviceSharePage (composeApp/src/commonMain/.../ui/AndroidDeviceAccessPages.kt)，请勿再修改此旧页面")
fun CouiVehicleSharePage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by repository.state.collectAsState()
    val identity = state.accessIdentity()
    val handle = remember(repository, identity) { identity?.let { CouiAccessPageHandle(repository, it) } }
    val context = LocalContext.current
    val snack = remember(identity) { SnackbarHostState() }
    var rows by remember(identity) { mutableStateOf<List<CouiPermanentShare>?>(null) }
    var busy by remember(identity) { mutableStateOf(false) }
    var error by remember(identity) { mutableStateOf(false) }
    var edit by remember(identity) { mutableStateOf<CouiPermanentShare?>(null) }
    var cancel by remember(identity) { mutableStateOf<CouiPermanentShare?>(null) }
    var editShown by remember(identity) { mutableStateOf(false) }
    var phone by remember(identity) { mutableStateOf("") }
    var positioning by remember(identity) { mutableStateOf(false) }
    var history by remember(identity) { mutableStateOf(false) }

    DisposableEffect(handle) { onDispose { handle?.close() } }
    fun run(success: Int? = null, operation: suspend () -> List<CouiPermanentShare>) {
        val page = handle ?: return
        if (busy || !page.session.isActive()) return
        busy = true
        page.scope.launch {
            var notice: Int? = null
            try {
                val next = operation()
                if (page.session.isActive()) {
                    rows = next
                    error = false
                    notice = success
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (page.session.isActive()) {
                    // 写后回读失败时撤下旧列表，避免把旧权限显示成已经确认的新真值。
                    rows = null
                    error = true
                    val message = (failure as? CouiAccessFailure)?.let { couiAccessMessage(it.problem) }
                        ?: R.string.cap_request_failed
                    notice = message
                }
            } finally { if (page.session.isActive()) busy = false }
            notice?.let { if (page.session.isActive()) snack.showSnackbar(context.getString(it)) }
        }
    }
    LaunchedEffect(handle) { handle?.let { run { it.shares.load() } } }
    fun back() { editShown = false; cancel = null; handle?.close(); onBack() }
    BackHandler { when { editShown -> editShown = false; cancel != null -> cancel = null; else -> back() } }
    fun openEditor(row: CouiPermanentShare?) {
        if (busy) return
        edit = row
        phone = row?.phone.orEmpty()
        positioning = row?.positioning ?: false
        history = row?.rideHistory ?: false
        editShown = true
    }

    CouiPage(
        title = stringResource(R.string.cap_share_title), modifier = modifier, onBack = ::back,
        wide = isWideWindow(), snackbarHostState = snack,
        floatingToolbar = {
            FloatingEditToolbar(visible = true, materialEffect = true) {
                FloatingEditToolbarItem(onClick = { openEditor(null) }, icon = COUIIcons.Add,
                    label = stringResource(R.string.cap_share_add), enabled = handle != null && !busy)
                FloatingEditToolbarItem(onClick = { handle?.let { run { it.shares.load() } } }, icon = COUIIcons.Refresh,
                    label = stringResource(R.string.cap_refresh), enabled = handle != null && !busy)
            }
        },
        overlays = {
            CouiOverlayDialog(
                show = editShown,
                title = stringResource(if (edit == null) R.string.cap_share_add else R.string.cap_share_permissions),
                onDismissRequest = { editShown = false },
                customContent = {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item {
                                if (edit == null) InputPreference(
                                    value = phone, onValueChange = { phone = it.filter { char -> char in '0'..'9' }.take(11) },
                                    title = stringResource(R.string.cap_phone), hint = stringResource(R.string.cap_phone_hint),
                                    maxCount = 11, enabled = !busy,
                                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone),
                                ) else BasicComponent(title = couiMaskSharePhone(phone))
                            }
                            item { SwitchPreference(checked = positioning, onCheckedChange = { positioning = it },
                                title = stringResource(R.string.cap_positioning), enabled = !busy) }
                            item { SwitchPreference(checked = history, onCheckedChange = { history = it },
                                title = stringResource(R.string.cap_ride_history), enabled = !busy) }
                        }
                    }
                },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cap_cancel)) { editShown = false },
                    positive = DialogButtonBarAction(stringResource(R.string.cap_confirm), recommended = true, enabled = !busy && phone.matches(Regex("[0-9]{11}"))) {
                        val page = handle
                        val draft = edit?.copy(positioning = positioning, rideHistory = history)
                            ?: CouiPermanentShare("", phone, "", "", positioning, history)
                        editShown = false
                        if (page != null) run(R.string.cap_share_saved) { page.shares.save(draft) }
                    },
                )
            }
            CouiOverlayDialog(
                show = cancel != null, title = stringResource(R.string.cap_share_cancel),
                summary = stringResource(R.string.cap_share_cancel_confirm, couiMaskSharePhone(cancel?.phone.orEmpty())),
                onDismissRequest = { cancel = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cap_keep)) { cancel = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cap_share_cancel), recommended = true, enabled = !busy) {
                        val row = cancel; val page = handle
                        cancel = null
                        if (row != null && page != null) run(R.string.cap_share_cancelled) { page.shares.cancel(row) }
                    },
                )
            }
        },
    ) {
        item(key = "share_header") { PreferenceCategory(title = stringResource(R.string.cap_share_list)) }
        if (handle == null || rows == null || rows?.isEmpty() == true) {
            item(key = "share_empty") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    BasicComponent(title = stringResource(when {
                        handle == null -> R.string.cap_choose_vehicle
                        busy -> R.string.cap_loading
                        error -> R.string.cap_read_failed
                        else -> R.string.cap_share_empty
                    }), modifier = Modifier.fillMaxWidth())
                }
            }
        }
        rows.orEmpty().forEachIndexed { index, row ->
            item(key = "share_$index") {
                Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item { BasicComponent(title = row.name.ifBlank { stringResource(R.string.cap_share_user) },
                            summary = couiMaskSharePhone(row.phone), startAction = { CouiShareAvatar(row.avatar) }, enabled = !busy && row.id.isNotBlank(), onClick = { openEditor(row) }) }
                        item { SwitchPreference(title = stringResource(R.string.cap_positioning), checked = row.positioning,
                            enabled = !busy && row.id.isNotBlank(), onCheckedChange = { value -> openEditor(row); positioning = value }) }
                        item { SwitchPreference(title = stringResource(R.string.cap_ride_history), checked = row.rideHistory,
                            enabled = !busy && row.id.isNotBlank(), onCheckedChange = { value -> openEditor(row); history = value }) }
                        item { BasicComponent(title = stringResource(R.string.cap_share_cancel),
                            enabled = !busy && row.phone.isNotBlank() && row.userId.isNotBlank(), onClick = { cancel = row }) }
                    }
                }
            }
        }
    }
}

/** 分享对象头像来自该列表项，不借用当前登录账号的头像。 */
@Composable
private fun CouiShareAvatar(url: String) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(HomeVehicleImageCache.peek(url)) }
    LaunchedEffect(url) {
        if (url.isNotBlank() && bitmap == null) bitmap = HomeVehicleImageCache.load(context, url)
    }
    androidx.compose.foundation.layout.Box(
        Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.container8),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) androidx.compose.foundation.Image(image.asImageBitmap(), null,
            Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        else io.github.suqi8.coui.kmp.basic.Icon(io.github.suqi8.coui.kmp.icon.COUIIcons.Contacts, null,
            Modifier.size(22.dp), tint = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelSecondary)
    }
}
