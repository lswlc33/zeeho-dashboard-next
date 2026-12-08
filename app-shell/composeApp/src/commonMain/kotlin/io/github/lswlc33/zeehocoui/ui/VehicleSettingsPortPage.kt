package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardPreviewNotice
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Hide
import io.github.suqi8.coui.kmp.icon.extended.Show
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.stringResource

/** Port-backed host. Android can supply native row/overlay slots to the model overload. */
@Composable
fun VehicleSettingsPage(
    port: VehicleSettingsPort,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    bottomBar: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    onOpen: (String) -> Unit = port::open,
    overlays: @Composable () -> Unit = {},
) {
    val state by port.state.collectAsState()
    val identity = state.identity
    // Resource templates are resolved in composition so locale changes also update resolver labels.
    val templates = vehicleSettingsResourceKeys.associateWith { stringResource(vehicleSettingsResource(it)) }
    val text: (Int, List<Any>) -> String = remember(templates) {
        { key, args -> vehicleSettingsFormat(templates[key].orEmpty(), args) }
    }
    val latestText by rememberUpdatedState(text)
    fun string(key: Int, vararg args: Any) = text(key, args.toList())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var snapshot by remember(port, identity) { mutableStateOf(VehicleSettingsSnapshot(inductiveGeneration = -1)) }
    var loading by remember(port, identity) { mutableStateOf(false) }
    var writingKey by remember(port, identity) { mutableStateOf<String?>(null) }
    var status by remember(port, identity) { mutableStateOf("") }
    var reload by remember(port, identity) { mutableStateOf(0) }
    var showUnavailable by remember(port) { mutableStateOf(false) }
    var pending by remember(port, identity) { mutableStateOf<PendingVehicleWrite?>(null) }
    var editor by remember(port, identity) { mutableStateOf<VehicleSetting?>(null) }
    var editorOpen by remember(port, identity) { mutableStateOf(false) }
    var editorChoice by remember(port, identity) { mutableStateOf<Pair<VehicleSetting, String>?>(null) }
    val preview = CouiVehicleSettingPreview.required(state.preview, state.accountsLoaded, state.noVehicleConfirmed)
    val hasVehicle = state.accountsLoaded && identity.vin.isNotBlank()
    // Platform port resolves only current identity-bound model evidence.
    val model = state.model
    val writing = writingKey != null
    val liveSnapshot = snapshot.copy(battery = state.battery ?: snapshot.battery)
    val localSupported = state.local["capability.localPreferences"] != "unsupported"
    val settingsContext = VehicleSettingsContext(model = model, demo = state.demo || preview,
        shared = state.shared, loading = loading, writing = writing, hasVehicle = hasVehicle,
        combo = state.local["ck_mode"] == CouiVehicleSettingPolicy.CkMode.Combo.key,
        seatLoaded = localSupported && state.local.containsKey("seat_visibility"),
        seatEditable = !state.demo && !state.shared && !state.preview && localSupported,
        showUnavailable = showUnavailable)
    val latestSnapshot by rememberUpdatedState(liveSnapshot)
    val latestContext by rememberUpdatedState(settingsContext)
    // Only static preview labels are cached; live evidence is resolved on every publication.
    val pageModel = if (preview) remember(templates) { CouiVehicleSettingPreview.resolve(text) }
        else CouiVehicleSettingResolver.resolvePage(settingsContext, liveSnapshot, text)

    LaunchedEffect(status, writingKey) {
        if (status.isNotBlank() && writingKey == null) snackbar.showSnackbar(status)
    }
    LaunchedEffect(port, identity, state.accountsLoaded, state.preview, state.noVehicleConfirmed, state.demo, reload) {
        if (!hasVehicle || preview || state.demo) return@LaunchedEffect
        loading = true
        snapshot = snapshot.copy(speedReadValid = false)
        try {
            val read = CouiVehicleSettingsLoader.load { action, values ->
                port.call(action, identity, null, values, isCurrent = { port.state.value.identity == identity })
            }
            if (port.state.value.identity != identity || port.state.value.preview || port.state.value.demo) return@LaunchedEffect
            val home = (read.home.data as? JsonObject)?.takeIf { read.home.ok && it.optString("vinNo") == identity.vin }
            if (!read.items.ok || read.items.data !is JsonArray || !read.info.ok || read.info.data !is JsonObject) {
                status = latestText(VehicleSettingsText.cv_read_error, emptyList())
            } else {
                val generation = vehicleSettingsInductiveGeneration(home, read.info.data)
                snapshot = snapshot.copy(values = read.info.data, capabilities = read.items.data.couiObjects(),
                    powers = CouiVehicleSettingResolver.parseChargePowerOptions(read.powers.data.takeIf { read.powers.ok }),
                    inductiveGeneration = generation.takeIf { it >= 0 } ?: snapshot.inductiveGeneration, speedReadValid = true)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (port.state.value.identity == identity) status = latestText(VehicleSettingsText.cv_read_error, emptyList()) }
        finally { loading = false }
    }

    fun offer(spec: VehicleSetting, value: String) {
        val frozen = port.state.value
        if (frozen.identity != identity) { status = string(VehicleSettingsText.cv_stale); return }
        val prepared = CouiVehicleWriteGuard.prepare(spec, value, latestSnapshot.values,
            CouiVehicleSettingResolver.valueOf(spec, latestSnapshot),
            CouiVehicleSettingResolver.supported(spec, latestContext, latestSnapshot), frozen, loading, writing)
            ?: return
        scope.launch {
            try {
                val receipt = port.captureReceipt(prepared.identity)
                if (receipt == null || port.state.value.identity != prepared.identity || !port.validReceipt(prepared.identity, receipt)) {
                    status = latestText(VehicleSettingsText.cv_stale, emptyList())
                } else pending = prepared.capture(receipt)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = latestText(VehicleSettingsText.cv_unconfirmed, emptyList()) }
        }
    }
    fun execute(write: PendingVehicleWrite) {
        scope.launch {
            CouiVehicleSettingsService(object : CouiVehicleSettingsService.Host {
                override fun validIdentity(write: PendingVehicleWrite) = CouiVehicleWriteGuard.validIdentity(write,
                    port.state.value, port.validReceipt(write.identity, write.receipt))
                override fun supported(spec: VehicleSetting) = CouiVehicleSettingResolver.supported(spec, latestContext, latestSnapshot)
                override suspend fun call(id: String, body: JsonObject?, isCurrent: (() -> Boolean)?) =
                    port.call(id, write.identity, write.receipt, body = body,
                        isCurrent = { validIdentity(write) && (isCurrent?.invoke() ?: true) })
                override fun updateValues(values: JsonObject) { if (validIdentity(write)) snapshot = snapshot.copy(values = values) }
                override fun speedReadValid(valid: Boolean) { snapshot = snapshot.copy(speedReadValid = valid) }
                override fun writing(key: String?) { writingKey = key }
                override fun status(message: String) { status = message }
                override fun text(resource: Int, vararg args: Any) = latestText(resource, args.toList())
            }).execute(write)
        }
    }
    fun saveLocal(key: String, value: String) {
        if (!localSupported || preview || state.demo || state.shared || writing || loading) return
        scope.launch {
            val frozen = identity
            try {
                val receipt = port.captureReceipt(frozen)
                if (receipt == null || port.state.value.identity != frozen || !port.validReceipt(frozen, receipt)) {
                    status = latestText(VehicleSettingsText.cv_stale, emptyList()); return@launch
                }
                if (!port.setLocal(key, value, frozen, receipt) && port.state.value.identity == frozen)
                    status = latestText(VehicleSettingsText.cv_ck_mode_save_failed, emptyList())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { status = latestText(VehicleSettingsText.cv_ck_mode_save_failed, emptyList()) }
        }
    }

    // Match Android's read-only preview host: one first-run account action and its marquee notice.
    if (preview) {
        val firstRun = state.preview && identity.accountId.isBlank()
        VehicleSettingsPage(model = pageModel, text = text, onBack = onBack, modifier = modifier,
            bottomBar = bottomBar, stateKey = identity, readOnly = true,
            onOffer = { _, _ -> }, onEdit = {}, onOpen = {},
            pageHost = { rows, sharedOverlays ->
                CouiPage(title = string(VehicleSettingsText.cv_title), modifier = modifier, onBack = onBack,
                    bottomBar = bottomBar, overlays = sharedOverlays,
                    actions = {
                        if (firstRun) IconButton(onClick = { onOpen("accounts") }) {
                            Icon(COUIIcons.Settings, stringResource(Res.string.secondary_home_topbar_settings))
                        }
                    }) {
                    item("preview_notice") {
                        HomeDashboardPreviewNotice(stringResource(if (firstRun)
                            Res.string.settings_preview_no_account else Res.string.settings_preview_no_vehicle))
                    }
                    rows()
                }
            })
        return
    }

    VehicleSettingsPage(model = pageModel, text = text, onBack = onBack, modifier = modifier, bottomBar = bottomBar,
        loading = loading || !preview && snapshot.values == null, writingKey = writingKey, stateKey = identity, readOnly = preview,
        onOffer = ::offer, onEdit = { editor = it; editorChoice = null; editorOpen = true }, onOpen = onOpen,
        platformRow = { row ->
            val spec = row.setting?.spec
            when {
                spec?.bodyKind == "ck_mode" -> {
                    OverlayDropdownPreference(title = string(row.definition.title),
                        summary = string(if (localSupported) VehicleSettingsText.cv_ck_mode_hint else VehicleSettingsText.csd_read_only),
                        items = listOf(string(VehicleSettingsText.cv_ck_mode_independent), string(VehicleSettingsText.cv_ck_mode_combo)),
                        selectedIndex = if (settingsContext.combo) 1 else 0,
                        enabled = true,
                        onSelectedIndexChange = { index -> if (row.canEdit && localSupported && !preview && index in 0..1) saveLocal("ck_mode",
                            if (index == 1) CouiVehicleSettingPolicy.CkMode.Combo.key else CouiVehicleSettingPolicy.CkMode.Independent.key)
                            else status = string(VehicleSettingsText.csd_read_only) })
                    true
                }
                else -> false
            }
        },
        before = {
            if (preview || state.demo || !hasVehicle) item("settings-read-only") {
                BasicComponent(title = string(if (!hasVehicle && !preview) VehicleSettingsText.cv_no_vehicle else VehicleSettingsText.csd_read_only),
                    modifier = Modifier.padding(horizontal = 20.dp))
            }
        },
        pageHost = { rows, sharedOverlays ->
            CouiPage(title = string(VehicleSettingsText.cv_title), modifier = modifier, onBack = onBack, bottomBar = bottomBar,
                snackbarHostState = snackbar, refreshing = loading, onRefresh = if (preview || state.demo || !hasVehicle) null else ({ if (!writing && pending == null && !editorOpen) reload++ }),
                actions = {
                    IconButton(onClick = { showUnavailable = !showUnavailable }, enabled = hasVehicle) {
                        Icon(if (showUnavailable) COUIIcons.Hide else COUIIcons.Show,
                            string(if (showUnavailable) VehicleSettingsText.csd_hide_unavailable else VehicleSettingsText.csd_show_unavailable))
                    }
                    actions()
                },
                overlays = {
                    sharedOverlays()
                    overlays()
                    VehicleSettingEditor(show = editorOpen, spec = editor,
                        current = editor?.let { CouiVehicleSettingResolver.valueOf(it, latestSnapshot) }.orEmpty(), busy = loading || writing,
                        onDismiss = { editorOpen = false; editorChoice = null },
                        onSelect = { spec, value -> editorChoice = spec to value; editorOpen = false },
                        onDismissFinished = { val choice = editorChoice; editorChoice = null; editor = null; if (choice != null) offer(choice.first, choice.second) }, text = text)
                    val change = pending
                    CouiOverlayDialog(show = change != null, title = string(VehicleSettingsText.cv_confirm_title),
                        summary = change?.let { vehicleSettingsConfirmation(it, latestSnapshot.values, text) }, onDismissRequest = { pending = null }) {
                        DialogButtonBar(negative = DialogButtonBarAction(string(VehicleSettingsText.cv_cancel), onClick = { pending = null }),
                            positive = DialogButtonBarAction(string(VehicleSettingsText.cv_confirm), recommended = true, enabled = !writing,
                                onClick = { val selected = pending; pending = null; if (selected != null) execute(selected) }))
                    }
                }, content = rows)
        })
}
