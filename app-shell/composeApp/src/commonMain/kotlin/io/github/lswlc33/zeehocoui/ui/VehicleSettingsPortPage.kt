package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.ui.rememberCouiPullRefresh
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.lswlc33.zeehocoui.ui.CouiTopBarStyle
import io.github.lswlc33.zeehocoui.ui.MediaHomeSurfaceCard
import io.github.lswlc33.zeehocoui.ui.VehicleLinkEntry
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardPreviewNotice
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Hide
import io.github.suqi8.coui.kmp.icon.extended.Show
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.stringResource

private fun vehicleSettingsPageEligible(hasVehicle: Boolean, preview: Boolean, demo: Boolean, pageActive: Boolean) =
    hasVehicle && !preview && !demo && pageActive

internal fun vehicleSettingsPageSessionActive(
    hasVehicle: Boolean, preview: Boolean, demo: Boolean, focused: Boolean, pageActive: Boolean,
): Boolean = focused && vehicleSettingsPageEligible(hasVehicle, preview, demo, pageActive)

internal fun vehicleSettingsDisplaySnapshot(
    live: VehicleSettingsPlatformSnapshot,
    retained: VehicleSettingsPlatformSnapshot,
    identity: VehicleSettingsIdentity,
    liveReadComplete: Boolean,
): VehicleSettingsPlatformSnapshot =
    if (liveReadComplete && live.identity == identity) live else retained.currentFor(identity)

internal fun vehicleSettingsReadSnapshot(
    read: VehicleSettingsRead?, identity: VehicleSettingsIdentity,
    previous: VehicleSettingsSnapshot = VehicleSettingsSnapshot(inductiveGeneration = -1),
    live: Boolean = false,
): VehicleSettingsSnapshot {
    val freshness = if (live) VehicleSettingsFreshness.Live else VehicleSettingsFreshness.Retained
    if (read == null) return previous
    val itemsOk = read.items.ok && read.items.data is JsonArray
    val infoOk = read.info.ok && read.info.data is JsonObject
    val powersOk = read.powers.ok && read.powers.data != null
    val home = (read.home.data as? JsonObject)?.takeIf { read.home.ok && it.optString("vinNo") == identity.vin }
    val info = (read.info.data as? JsonObject)?.takeIf { infoOk }
    val items = (read.items.data as? JsonArray)?.takeIf { itemsOk }
    val generation = info?.let { vehicleSettingsInductiveGeneration(home, it) } ?: -1
    return previous.copy(
        values = info ?: previous.values,
        capabilities = items?.couiObjects() ?: previous.capabilities,
        powers = if (powersOk) CouiVehicleSettingResolver.parseChargePowerOptions(read.powers.data) else previous.powers,
        inductiveGeneration = generation.takeIf { it >= 0 } ?: previous.inductiveGeneration,
        speedReadValid = if (infoOk) true else previous.speedReadValid,
        itemsFreshness = if (itemsOk) freshness else VehicleSettingsFreshness.Failed,
        infoFreshness = if (infoOk) freshness else VehicleSettingsFreshness.Failed,
        powersFreshness = if (powersOk) freshness else VehicleSettingsFreshness.Failed,
    )
}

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
    pageActive: Boolean = true,
    initialSearchFocus: String? = null,
    wsFirmware: Boolean = false,
) {
    val state by port.state.collectAsState()
    val identity = state.identity
    val model = state.model
    // Resource templates are resolved in composition so locale changes also update resolver labels.
    val templates = vehicleSettingsResourceKeys.associateWith { stringResource(vehicleSettingsResource(it)) }
    val text: (Int, List<Any>) -> String = remember(templates) {
        { key, args -> vehicleSettingsFormat(templates[key].orEmpty(), args) }
    }
    val latestText by rememberUpdatedState(text)
    fun string(key: Int, vararg args: Any) = text(key, args.toList())
    val window = LocalWindowInfo.current
    val focused = window.isWindowFocused
    val parentScope = rememberCoroutineScope()
    val scope = remember(port, identity, model, pageActive) { CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job])) }
    DisposableEffect(scope) { onDispose { scope.cancel() } }
    val snackbar = remember(scope) { SnackbarHostState() }
    val feedback = remember(scope) { VehicleSettingsFeedback() }
    var searching by rememberSaveable(identity) { mutableStateOf(false) }
    var query by rememberSaveable(identity) { mutableStateOf("") }
    var searchFocus by remember(identity, initialSearchFocus) { mutableStateOf(initialSearchFocus) }
    var searchFocusNonce by remember(identity) { mutableIntStateOf(0) }
    var pendingSearchDestination by remember(identity) { mutableStateOf<Pair<String, String>?>(null) }
    var searchHistory by rememberSaveable(identity) { mutableStateOf(emptyList<String>()) }
    val searchState = rememberTopAppBarSearchState(active = searching)
    var snapshot by remember(port, identity, model) {
        val cached = port.cachedRead(identity)
        mutableStateOf(vehicleSettingsReadSnapshot(cached, identity, live = cached != null))
    }
    var loading by remember(port, identity, model) { mutableStateOf(false) }
    var writingKeys by remember(port, identity, model) { mutableStateOf<Set<String>>(emptySet()) }
    var reload by remember(port, identity, model) { mutableStateOf(0) }
    var showUnavailable by remember(port) { mutableStateOf(false) }
    var pending by remember(port, identity, model) { mutableStateOf<PendingVehicleWrite?>(null) }
    var editor by remember(port, identity, model) { mutableStateOf<VehicleSetting?>(null) }
    var editorOpen by remember(port, identity, model) { mutableStateOf(false) }
    var editorChoice by remember(port, identity, model) { mutableStateOf<Pair<VehicleSetting, String>?>(null) }
    val preview = CouiVehicleSettingPreview.required(state.preview, state.accountsLoaded, state.noVehicleConfirmed)
    val hasVehicle = state.accountsLoaded && identity.vin.isNotBlank()
    // Platform port resolves only current identity-bound model evidence.
    val host = LocalVehicleSettingsPlatformPort.current
    // Dialogs may take window focus. Pause automatic work without detaching their write session.
    val active = vehicleSettingsPageEligible(hasVehicle, preview, state.demo, pageActive)
    val refreshActive = vehicleSettingsPageSessionActive(hasVehicle, preview, state.demo, focused, pageActive)
    val latestActive by rememberUpdatedState(active)
    val platform = remember(port, host, identity, model, active) {
        if (active) host?.open(identity, model) { latestActive && port.state.value.identity == identity && port.state.value.model == model } else null
    }
    DisposableEffect(port, platform) {
        platform?.let(port::attachPlatform)
        onDispose { platform?.let { port.detachPlatform(it); it.close() } }
    }
    var retainedPlatformSnapshot by remember(port, identity, model) {
        mutableStateOf(port.cachedPlatformReadback(identity))
    }
    var platformSnapshotLoaded by remember(port, identity, model, platform) { mutableStateOf(false) }
    val livePlatformSnapshot = if (platformSnapshotLoaded && platform != null)
        platform.state.value.currentFor(identity) else state.platform
    val native = vehicleSettingsDisplaySnapshot(
        livePlatformSnapshot, retainedPlatformSnapshot, identity, platformSnapshotLoaded)
    SideEffect {
        if (platformSnapshotLoaded && livePlatformSnapshot.identity == identity)
            retainedPlatformSnapshot = livePlatformSnapshot
    }
    var localSavingKeys by remember(port, identity, model) { mutableStateOf<Set<String>>(emptySet()) }
    var platformSavingKeys by remember(port, identity, model) { mutableStateOf<Set<String>>(emptySet()) }
    val localSaving = localSavingKeys.isNotEmpty()
    val platformSaving = platformSavingKeys.isNotEmpty()
    var seatOpen by remember(port, identity, model) { mutableStateOf(false) }
    var seatDraft by remember(port, identity, model) { mutableStateOf<CouiVehicleSettingPolicy.SeatVisibility?>(null) }
    var tireOpen by remember(port, identity, model) { mutableStateOf(false) }
    var tireDraft by remember(port, identity, model) { mutableStateOf<VehicleSettingsTireDraft?>(null) }
    var tireError by remember(port, identity, model) { mutableStateOf<VehicleSettingsPlatformResult?>(null) }
    var tireOpening by remember(port, identity, model) { mutableStateOf(false) }
    var meterDraft by remember(port, identity, model) { mutableStateOf<VehicleSettingsMeterBattery?>(null) }
    var batteryOpen by remember(port, identity, model) { mutableStateOf(false) }
    val localSupported = native.localPreferencesSupported
    val seat = CouiVehicleSettingPolicy.SeatVisibility.entries.firstOrNull { it.key == native.local["local-seat-visibility"] }
    val writing = writingKeys.isNotEmpty() || localSaving || platformSaving || native.saving
    val liveSnapshot = snapshot.copy(battery = state.battery ?: snapshot.battery,
        tireSettingsLoaded = native.tires?.identity == identity, meterBatteryConfirmed = native.meterBattery != null)
    val batterySummary = vehicleSettingsBatterySummary(liveSnapshot.battery)
    // Keep layout and group counts stable once this vehicle's settings structure is cached;
    // background value refreshes and platform tire probes update values in place without layout jumps.
    val hasStableStructure = snapshot.capabilities.isNotEmpty() || snapshot.values != null
    val initialLoading = loading && !hasStableStructure
    val settingsContext = VehicleSettingsContext(model = model, demo = state.demo || preview,
        shared = state.shared, loading = initialLoading, writing = false, writingKeys = writingKeys, hasVehicle = hasVehicle,
        combo = native.local["ck_mode"] == CouiVehicleSettingPolicy.CkMode.Combo.key,
        seatLoaded = seat != null, seatEditable = native.seatEditable && !native.localReadFailed, seatSaving = "local-seat-visibility" in localSavingKeys,
        showUnavailable = showUnavailable,
        wsFirmware = wsFirmware && LocalAppHostCapabilities.current.allowsRoute("app_center"),
        vehicleLinkAvailable = LocalAppHostCapabilities.current.allowsRoute("vehicle_link"))
    val projectionRoutesAvailable = LocalAppHostCapabilities.current.let { host ->
        host.allowsRoute("projection_mirror") || host.allowsRoute("projection_car_link") || host.allowsRoute("projection_navigation")
    }
    // Gate the refresh inside the gesture instead of removing the handler: a null handler swaps
    // the page list to another parent on every focus change, and detaching it mid-measure is what
    // the "node does not have an owner" crash comes from.
    val (pullRefreshing, pullRefresh) = rememberCouiPullRefresh(loading || writing) {
        if (active && pending == null && !editorOpen && !seatOpen && !tireOpen && meterDraft == null) reload++
    }
    LaunchedEffect(platform, reload, refreshActive) {
        if (!refreshActive) return@LaunchedEffect
        val session = platform ?: return@LaunchedEffect
        try {
            session.refresh()
            if (port.state.value.identity == identity) {
                retainedPlatformSnapshot = session.state.value.currentFor(identity)
                platformSnapshotLoaded = true
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (port.state.value.identity == identity) feedback.post(latestText(VehicleSettingsText.cv_read_error, emptyList())) }
    }
    LaunchedEffect(platform, refreshActive) {
        if (!refreshActive) return@LaunchedEffect
        val session = platform ?: return@LaunchedEffect
        while (isActive) {
            delay(15_000)
            try { session.refreshMeterBattery() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }
    val latestSnapshot by rememberUpdatedState(liveSnapshot)
    val latestContext by rememberUpdatedState(settingsContext)
    // Only static preview labels are cached; live evidence is resolved on every publication.
    // 目录投影对 context / snapshot / 本地化文本是纯函数；这一页在根 pager 里常驻组合，
    // 不缓存就会在每次无关重组时重新过滤、排序整本条目目录。
    val pageModel = if (preview) remember(templates) { CouiVehicleSettingPreview.resolve(text) }
        else remember(settingsContext, liveSnapshot, text) {
            CouiVehicleSettingResolver.resolvePage(settingsContext, liveSnapshot, text)
        }
    val searchHintLabel = stringResource(Res.string.vs_search_hint)
    val searchHistoryTitle = stringResource(Res.string.vs_search_history)
    val searchEmptyLabel = stringResource(Res.string.vs_search_empty)
    val subVoltageTitle = stringResource(Res.string.device_parity_cvs_ae4_voltage)
    val subCurrentTitle = stringResource(Res.string.device_parity_cvs_ae4_current)
    val subNitroTitle = stringResource(Res.string.device_parity_cc_nitro_preset)
    val subInductivePairTitle = stringResource(Res.string.device_parity_ciu_pair_step_pair)
    val subInductive3PairTitle = stringResource(Res.string.device_parity_ciu3_pair_action)
    val subOtaSourcesTitle = stringResource(Res.string.ota_sources)
    val subExtRememberedTitle = stringResource(Res.string.device_parity_cext_remembered_title)
    val subExtScanTitle = stringResource(Res.string.device_parity_cext_scan_title)
    val subCdmEnergyTitle = stringResource(Res.string.cdm_param_energy_title)
    val subCdmCurveTitle = stringResource(Res.string.cdm_param_curve_title)
    val searchEntries = buildList {
        val visibleParentTitles = mutableMapOf<String, Pair<String, String>>()
        pageModel.groups.forEach { (group, rows) ->
            val groupTitle = text(group.title, emptyList())
            rows.forEach { row ->
                val title = text(row.definition.title, emptyList())
                val hint = vehicleEntryHint(row.definition.id)?.let { text(it, emptyList()) }.orEmpty()
                visibleParentTitles[row.definition.id] = groupTitle to title
                add(VehicleSettingsSearchItem(
                    key = "entry_${row.definition.id}",
                    title = title,
                    subtitle = groupTitle,
                    parentEntryId = row.definition.id,
                    destination = row.definition.destination.takeIf { row.canOpen && !preview },
                    focusId = row.definition.id,
                    keywords = "$title $groupTitle $hint",
                ))
            }
        }
        pageModel.independent.forEach { row ->
            val title = text(row.definition.title, emptyList())
            val groupTitle = string(VehicleSettingsText.cv_title)
            val hint = vehicleEntryHint(row.definition.id)?.let { text(it, emptyList()) }.orEmpty()
            visibleParentTitles[row.definition.id] = groupTitle to title
            add(VehicleSettingsSearchItem(
                key = "entry_${row.definition.id}",
                title = title,
                subtitle = groupTitle,
                parentEntryId = row.definition.id,
                destination = row.definition.destination.takeIf { row.canOpen && !preview },
                focusId = row.definition.id,
                keywords = "$title $groupTitle $hint",
            ))
        }
        if (!preview) {
            fun addSubItem(parentId: String, destination: String, focusId: String, title: String) {
                val (groupTitle, parentTitle) = visibleParentTitles[parentId] ?: return
                add(VehicleSettingsSearchItem(
                    key = "sub_${parentId}_$focusId",
                    title = title,
                    subtitle = "$groupTitle · $parentTitle",
                    parentEntryId = parentId,
                    destination = destination,
                    focusId = focusId,
                    keywords = "$title $parentTitle $groupTitle",
                ))
            }
            addSubItem("local-controller", "controller", "controller-voltage", subVoltageTitle)
            addSubItem("local-controller", "controller", "controller-current", subCurrentTitle)
            addSubItem("local-controller", "controller", "controller-nitro", subNitroTitle)
            addSubItem("inductive-unlock", "inductive", "inductive-pair", subInductivePairTitle)
            addSubItem("inductive-unlock-3", "inductive3", "inductive3-pair", subInductive3PairTitle)
            addSubItem("action-firmware", "ota", "firmware-sources", subOtaSourcesTitle)
            addSubItem("local-external-device", "external_devices", "external-remembered", subExtRememberedTitle)
            addSubItem("local-external-device", "external_devices", "external-scan", subExtScanTitle)
            addSubItem("custom-drive-mode", "custom_drive_mode", "cdm-modes", subCdmEnergyTitle)
            addSubItem("custom-drive-mode", "custom_drive_mode", "cdm-modes", subCdmCurveTitle)
        }
    }
    val needle = query.trim().lowercase()
    val searchResults = if (needle.isEmpty()) emptyList() else searchEntries.filter {
        it.keywords.lowercase().contains(needle)
    }.take(30)
    fun rememberSearchTerm(value: String) {
        val term = value.trim()
        if (term.isNotEmpty()) searchHistory = (listOf(term) + searchHistory.filter { it != term }).take(8)
    }
    fun selectSearch(item: VehicleSettingsSearchItem) {
        rememberSearchTerm(query.ifBlank { item.title })
        searching = false
        query = ""
        pendingSearchDestination = item.destination?.let { it to item.focusId }
        searchFocus = item.parentEntryId
        searchFocusNonce++
    }
    fun finishSearchFocus() {
        searchFocus = null
        pendingSearchDestination?.let { (destination, id) ->
            pendingSearchDestination = null
            port.open(destination, id)
        }
    }
    val searchRows: LazyListScope.() -> Unit = {
        if (needle.isEmpty() && searchHistory.isNotEmpty()) item("vehicle_settings_search_history") {
            SearchHistory(searchHistoryTitle, searchHistory, { query = it }, { searchHistory = emptyList() })
        }
        if (needle.isNotEmpty() && searchResults.isEmpty()) item("vehicle_settings_search_empty") {
            EmptyState(title = searchEmptyLabel, modifier = Modifier.fillMaxWidth().padding(16.dp))
        }
        if (searchResults.isNotEmpty()) item("vehicle_settings_search_results") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    searchResults.forEach { item ->
                        item(key = item.key) {
                            BasicComponent(title = item.title, summary = item.subtitle, enabled = true, onClick = { selectSearch(item) })
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(feedback) {
        feedback.messages.collect { message ->
            if (latestActive && port.state.value.identity == identity) snackbar.showSnackbar(message)
        }
    }
    var completedReload by remember(port, identity, model) { mutableIntStateOf(0) }
    LaunchedEffect(port, identity, model, refreshActive, reload) {
        if (!refreshActive) return@LaunchedEffect
        loading = port.cachedRead(identity) == null && snapshot.values == null && snapshot.capabilities.isEmpty()
        try {
            val requestedReload = reload
            val read = port.read(identity, force = requestedReload != completedReload)
            completedReload = requestedReload
            if (port.state.value.identity != identity || port.state.value.preview || port.state.value.demo) return@LaunchedEffect
            val home = (read.home.data as? JsonObject)?.takeIf { read.home.ok && it.optString("vinNo") == identity.vin }
            if (!read.items.ok || read.items.data !is JsonArray || !read.info.ok || read.info.data !is JsonObject) {
                snapshot = vehicleSettingsReadSnapshot(read, identity, snapshot, live = true)
                    .copy(itemsFreshness = VehicleSettingsFreshness.Failed, infoFreshness = VehicleSettingsFreshness.Failed)
                feedback.post(latestText(VehicleSettingsText.cv_read_error, emptyList()))
            } else {
                snapshot = vehicleSettingsReadSnapshot(read, identity, snapshot, live = true)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (port.state.value.identity == identity) feedback.post(latestText(VehicleSettingsText.cv_read_error, emptyList())) }
        finally { loading = false }
    }

    fun offer(spec: VehicleSetting, value: String) {
        if (!active) return
        val frozen = port.state.value
        if (frozen.identity != identity) { feedback.post(string(VehicleSettingsText.cv_stale)); return }
        val prepared = CouiVehicleWriteGuard.prepare(spec, value, latestSnapshot.values,
            CouiVehicleSettingResolver.valueOf(spec, latestSnapshot),
            CouiVehicleSettingResolver.supported(spec, latestContext, latestSnapshot), frozen, loading, spec.rowKey in writingKeys)
            ?: return
        scope.launch {
            try {
                val receipt = port.captureReceipt(prepared.identity)
                if (receipt == null || port.state.value.identity != prepared.identity || !port.validReceipt(prepared.identity, receipt)) {
                    feedback.post(latestText(VehicleSettingsText.cv_stale, emptyList()))
                } else pending = prepared.capture(receipt)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback.post(latestText(VehicleSettingsText.cv_unconfirmed, emptyList())) }
        }
    }
    fun execute(write: PendingVehicleWrite) {
        if (!active || write.setting.rowKey in writingKeys) return
        writingKeys = writingKeys + write.setting.rowKey
        scope.launch {
            try {
                feedback.reportWrite(latestText(write.setting.title, emptyList())) { report ->
                    CouiVehicleSettingsService(object : CouiVehicleSettingsService.Host {
                        override fun validIdentity(write: PendingVehicleWrite) = CouiVehicleWriteGuard.validIdentity(write,
                            port.state.value, port.validReceipt(write.identity, write.receipt))
                        override fun supported(spec: VehicleSetting) = CouiVehicleSettingResolver.supported(spec, latestContext, latestSnapshot)
                        override suspend fun call(id: String, body: JsonObject?, isCurrent: (() -> Boolean)?) =
                            port.call(id, write.identity, write.receipt, body = body,
                                isCurrent = { validIdentity(write) && (isCurrent?.invoke() ?: true) })
                        override fun updateValues(values: JsonObject) { if (validIdentity(write)) snapshot = snapshot.copy(values = values) }
                        override fun speedReadValid(valid: Boolean) { snapshot = snapshot.copy(speedReadValid = valid) }
                        override fun writing(key: String?) {
                            writingKeys = if (key == null) writingKeys - write.setting.rowKey else writingKeys + key
                        }
                        override fun status(message: String) { report(message) }
                        override fun text(resource: Int, vararg args: Any) = latestText(resource, args.toList())
                    }).execute(write)
                }
            } finally {
                writingKeys = writingKeys - write.setting.rowKey
            }
        }
    }

    fun saveLocal(key: String, value: String) {
        if (!localSupported || !active || key in localSavingKeys || loading) return
        val error = if (key == "local-seat-visibility") VehicleSettingsText.cvs_seat_save_failed else VehicleSettingsText.cv_ck_mode_save_failed
        localSavingKeys = localSavingKeys + key
        scope.launch {
            val frozen = identity
            try {
                val receipt = port.captureReceipt(frozen)
                if (receipt == null || port.state.value.identity != frozen || !port.validReceipt(frozen, receipt)) {
                    feedback.post(latestText(VehicleSettingsText.cv_stale, emptyList())); return@launch
                }
                val saved = port.setLocal(key, value, frozen, receipt)
                if (port.state.value.identity == frozen) {
                    if (!saved) feedback.post(latestText(error, emptyList()))
                    else if (key == "local-seat-visibility") seatOpen = false
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (port.state.value.identity == frozen) feedback.post(latestText(error, emptyList())) }
            finally { localSavingKeys = localSavingKeys - key }
        }
    }
    fun openTires() {
        val session = platform ?: return
        if (!active || "tire-band" in platformSavingKeys || tireOpening) return
        tireOpen = true; tireDraft = null; tireError = null; tireOpening = true
        scope.launch {
            try {
                session.refresh()
                if (port.state.value.identity == identity && tireOpen) {
                    tireDraft = session.state.value.currentFor(identity).tires
                    tireError = session.state.value.tireResult
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (port.state.value.identity == identity) tireError = VehicleSettingsPlatformResult.ReadFailed }
            finally { tireOpening = false }
        }
    }
    fun saveMeter(volts: Int?, ampHours: Int?, restore: Boolean = false) {
        val session = platform ?: return
        val expected = meterDraft ?: return
        if (!active || "meter-battery" in platformSavingKeys || state.shared) return
        platformSavingKeys = platformSavingKeys + "meter-battery"
        scope.launch {
            try {
                val result = session.saveMeterBattery(expected, volts, ampHours, restore)
                if (port.state.value.identity == identity) {
                    feedback.post(latestText(vehicleSettingsPlatformMessage(result, meter = true), emptyList()))
                    meterDraft = null
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (port.state.value.identity == identity) { feedback.post(latestText(VehicleSettingsText.ae5i_unconfirmed, emptyList())); meterDraft = null } }
            finally { platformSavingKeys = platformSavingKeys - "meter-battery" }
        }
    }

    // Match Android's read-only preview host: one first-run account action and its marquee notice.
    if (preview) {
        val firstRun = state.preview && identity.accountId.isBlank()
        VehicleSettingsPage(model = pageModel, text = text, onBack = onBack, modifier = modifier,
            bottomBar = bottomBar, stateKey = identity, readOnly = true, leadingItemCount = 1, searchContentVisible = searchState.isContentVisible, searchResultsVisible = searchState.isResultsVisible, searchFocus = searchFocus, searchFocusNonce = searchFocusNonce, onSearchFocusHandled = ::finishSearchFocus,
            onOffer = { _, _ -> }, onEdit = {}, onOpen = {},
            pageHost = { rows, sharedOverlays, listState ->
                CouiPage(title = string(VehicleSettingsText.cv_title), modifier = modifier, onBack = onBack, topBarStyle = CouiTopBarStyle.SettingsHome,
                    bottomBar = bottomBar, overlays = sharedOverlays, listState = listState, searchResults = searchRows, topBarSearchState = searchState, topBarBottomContent = { TopAppBarSearchBar(query = query, onQueryChange = { query = it }, expanded = searching, onExpandedChange = { expanded -> searching = expanded; if (!expanded) { rememberSearchTerm(query); query = "" } }, cancelText = stringResource(Res.string.secondary_coui_cancel), onSearch = { rememberSearchTerm(it) }, label = searchHintLabel, hints = searchHistory) },
                    actions = {
                        if (firstRun) IconButton(onClick = { onOpen("accounts") }, material = true) {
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

    // Absolute first launch with neither disk cache nor completed prefetch: show clean group skeleton
    // instead of a partial list that jumps from few items to many when the first read returns.
    if (!preview && hasVehicle && !hasStableStructure && !state.demo && snapshot.itemsFreshness != VehicleSettingsFreshness.Failed) {
        CouiPage(
            title = string(VehicleSettingsText.cv_title),
            modifier = modifier,
            onBack = onBack,
            bottomBar = bottomBar,
            snackbarHostState = snackbar,
            actions = actions,
            overlays = overlays,
        ) {
            item("settings_initial_skeleton") { VehicleSettingsLoadingSkeleton() }
        }
        return
    }

    VehicleSettingsPage(model = pageModel, text = text, onBack = onBack, modifier = modifier, bottomBar = bottomBar,
        loading = initialLoading || (!preview && !hasStableStructure), writingKeys = writingKeys, stateKey = identity, readOnly = preview, leadingItemCount = if (preview || state.demo || !hasVehicle) 1 else 0, searchContentVisible = searchState.isContentVisible, searchResultsVisible = searchState.isResultsVisible, searchFocus = searchFocus, searchFocusNonce = searchFocusNonce, onSearchFocusHandled = ::finishSearchFocus,
        onOffer = ::offer, onEdit = { editor = it; editorChoice = null; editorOpen = true }, onOpen = onOpen,
        platformRow = { row ->
            val spec = row.setting?.spec
            when {
                row.definition.id == "local-seat-visibility" -> {
                    ArrowPreference(title = string(row.definition.title), summary = seat?.let { string(vehicleSettingsSeatLabel(it)) },
                        enabled = row.canOpen,
                        onClick = { if ("local-seat-visibility" !in localSavingKeys) { seatDraft = seat ?: CouiVehicleSettingPolicy.SeatVisibility.ShowAll; seatOpen = true } })
                    true
                }
                row.definition.id == CouiVehicleSettingCatalog.meterBatteryId -> {
                    val current = native.meterBattery
                    ArrowPreference(title = string(row.definition.title), summary = current?.let {
                        if (it.oem) string(VehicleSettingsText.ae5i_battery_oem) else string(VehicleSettingsText.ae5i_battery_value, it.volts, it.ampHours)
                    }, enabled = row.canOpen && current != null && "meter-battery" !in platformSavingKeys, onClick = { meterDraft = current })
                    true
                }
                spec?.bodyKind == "tire_band" -> {
                    ArrowPreference(title = string(row.definition.title), summary = vehicleSettingsTireSummary(native.tires, text),
                        enabled = active && platform != null && "tire-band" !in platformSavingKeys && !native.tireLoading, onClick = ::openTires)
                    true
                }
                spec?.rowKey == "batteryInfo" && CouiVehicleSettingResolver.hasLithiumReadings(liveSnapshot) -> {
                    ArrowPreference(title = string(row.definition.title), summary = batterySummary,
                        enabled = row.canOpen, onClick = { batteryOpen = true })
                    true
                }
                spec?.bodyKind == "ck_mode" -> {
                    OverlayDropdownPreference(title = string(row.definition.title),
                        summary = string(if (localSupported) VehicleSettingsText.cv_ck_mode_hint else VehicleSettingsText.csd_read_only),
                        items = listOf(string(VehicleSettingsText.cv_ck_mode_independent), string(VehicleSettingsText.cv_ck_mode_combo)),
                        selectedIndex = if (settingsContext.combo) 1 else 0,
                        enabled = row.canEdit && active && localSupported && "ck_mode" !in localSavingKeys,
                        onSelectedIndexChange = { index -> if (row.canEdit && localSupported && !preview && index in 0..1) saveLocal("ck_mode",
                            if (index == 1) CouiVehicleSettingPolicy.CkMode.Combo.key else CouiVehicleSettingPolicy.CkMode.Independent.key)
                            else feedback.post(string(VehicleSettingsText.csd_read_only)) })
                    true
                }
                else -> false
            }
        },
        before = {
            if (hasVehicle && !preview && !state.demo && projectionRoutesAvailable) item("vehicle-link-entry") { VehicleLinkEntry(onOpen = onOpen) }
            if (preview || state.demo || !hasVehicle) item("settings-read-only") {
                BasicComponent(title = string(if (!hasVehicle && !preview) VehicleSettingsText.cv_no_vehicle else VehicleSettingsText.csd_read_only),
                    modifier = Modifier.padding(horizontal = 20.dp))
            }
        },
        pageHost = { rows, sharedOverlays, listState ->
            CouiPage(title = string(VehicleSettingsText.cv_title), modifier = modifier, onBack = onBack, topBarStyle = CouiTopBarStyle.SettingsHome, bottomBar = bottomBar,
                listState = listState,
                snackbarHostState = snackbar, refreshing = pullRefreshing, onRefresh = pullRefresh,
                topBarSearchState = searchState,
                searchResults = searchRows,
                topBarBottomContent = { TopAppBarSearchBar(query = query, onQueryChange = { query = it }, expanded = searching,
                    onExpandedChange = { expanded -> searching = expanded; if (!expanded) { rememberSearchTerm(query); query = "" } },
                    cancelText = stringResource(Res.string.secondary_coui_cancel),
                    onSearch = { rememberSearchTerm(it) },
                    label = searchHintLabel, hints = searchHistory) },
                actions = {
                    IconButton(onClick = { showUnavailable = !showUnavailable }, enabled = hasVehicle, material = true) {
                        Icon(if (showUnavailable) COUIIcons.Hide else COUIIcons.Show,
                            string(if (showUnavailable) VehicleSettingsText.csd_hide_unavailable else VehicleSettingsText.csd_show_unavailable))
                    }
                    actions()
                },
                overlays = {
                    CompositionLocalProvider(LocalVehicleSettingsPlatformReadback provides native,
                        LocalVehicleSettingsBatteryReadback provides liveSnapshot.battery) { sharedOverlays() }
                    overlays()
                    VehicleSettingsSeatVisibilitySheet(seatOpen, seatDraft, "local-seat-visibility" in localSavingKeys, seat,
                        onDismiss = { if ("local-seat-visibility" !in localSavingKeys) seatOpen = false }, onChoose = { seatDraft = it },
                        onSave = { seatDraft?.let { saveLocal("local-seat-visibility", it.key) } }, text = text,
                        readOnly = !native.seatEditable)
                    VehicleSettingsMeterBatteryEditor(meterDraft != null, meterDraft?.volts, meterDraft?.ampHours, meterDraft?.oem,
                        onDismiss = { if ("meter-battery" !in platformSavingKeys) meterDraft = null }, onSave = { volts, ampHours -> saveMeter(volts, ampHours) },
                        onReset = { saveMeter(null, null, true) }, text = text, readOnly = state.shared, busy = "meter-battery" in platformSavingKeys)
                    VehicleSettingsTireBandSheet(tireOpen, tireDraft, tireOpening || native.tireLoading, "tire-band" in platformSavingKeys,
                        editable = active && !state.shared && platform != null, error = tireError,
                        onDismiss = { if ("tire-band" !in platformSavingKeys) { tireOpen = false; tireDraft = null } },
                        onSave = { expected, bands ->
                            val session = platform
                            if (session != null && "tire-band" !in platformSavingKeys && !state.shared && active) {
                                platformSavingKeys = platformSavingKeys + "tire-band"; tireError = null
                                scope.launch {
                                    try {
                                        val result = session.saveTireBands(expected, bands)
                                        if (port.state.value.identity == identity) {
                                            if (result == VehicleSettingsPlatformResult.Saved) {
                                                tireOpen = false; tireDraft = null
                                                feedback.post(latestText(VehicleSettingsText.cv_tire_band_saved, emptyList()))
                                            } else tireError = result
                                        }
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { if (port.state.value.identity == identity) tireError = VehicleSettingsPlatformResult.Unverified }
                                    finally { platformSavingKeys = platformSavingKeys - "tire-band" }
                                }
                            }
                        }, text = text)
                    VehicleSettingsBatteryInfoSheet(batteryOpen && CouiVehicleSettingResolver.hasLithiumReadings(liveSnapshot), liveSnapshot.battery,
                        onDismiss = { batteryOpen = false }, onHistory = {
                            if (port.state.value.identity == identity) { batteryOpen = false; onOpen("battery_telemetry_history") }
                        }, text = text)
                    VehicleSettingEditor(show = editorOpen, spec = editor,
                        current = editor?.let { CouiVehicleSettingResolver.valueOf(it, latestSnapshot) }.orEmpty(), busy = loading || (editor?.rowKey?.let { it in writingKeys } == true),
                        onDismiss = { editorOpen = false; editorChoice = null },
                        onSelect = { spec, value -> editorChoice = spec to value; editorOpen = false },
                        onDismissFinished = { val choice = editorChoice; editorChoice = null; editor = null; if (choice != null) offer(choice.first, choice.second) }, text = text)
                    val change = pending
                    CouiOverlayDialog(show = change != null, title = string(VehicleSettingsText.cv_confirm_title),
                        summary = change?.let { vehicleSettingsConfirmation(it, latestSnapshot.values, text) }, onDismissRequest = { pending = null }) {
                        DialogButtonBar(negative = DialogButtonBarAction(string(VehicleSettingsText.cv_cancel), onClick = { pending = null }),
                            positive = DialogButtonBarAction(string(VehicleSettingsText.cv_confirm), recommended = true, enabled = change?.setting?.rowKey?.let { it !in writingKeys } == true,
                                onClick = { val selected = pending; pending = null; if (selected != null) execute(selected) }))
                    }
                }, content = rows)
        })
}

/** 同首页骨架：呼吸感只在绘制阶段读取，避免整页骨架每帧重组。 */
@Composable
private fun Modifier.settingsSkeletonFill(alpha: State<Float>): Modifier {
    val color = io.github.suqi8.coui.kmp.theme.COUITheme.colorScheme.labelTertiary
    return drawBehind { drawRect(color.copy(alpha = alpha.value)) }
}

@Composable
private fun VehicleSettingsLoadingSkeleton() {
    val transition = rememberInfiniteTransition(label = "vs_skeleton")
    val shimmerAlpha = transition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.20f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "vs_skeleton_alpha",
    )
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(6) {
            MediaHomeSurfaceCard(Modifier.fillMaxWidth(), cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(24.dp).clip(RoundedCornerShape(8.dp)).settingsSkeletonFill(shimmerAlpha))
                        Box(Modifier.width(if (it % 2 == 0) 96.dp else 120.dp).height(16.dp).clip(RoundedCornerShape(8.dp)).settingsSkeletonFill(shimmerAlpha))
                    }
                    Box(Modifier.width(34.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).settingsSkeletonFill(shimmerAlpha))
                }
            }
        }
    }
}

private data class VehicleSettingsSearchItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val parentEntryId: String,
    val destination: String?,
    val focusId: String,
    val keywords: String,
)
