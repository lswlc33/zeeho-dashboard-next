package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.Capabilities
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.CustomDriveModeParam
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.DrivingModeCode
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.DrivingModeItem
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.PowerCurvePoint
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.SpeedRange
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.ToggleDecision
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.SliderDefaults
import io.github.suqi8.coui.kmp.basic.SmallTitle
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

private data class CdmSnapshot(
    val identity: AppFeatureIdentity,
    val vin: String,
    val shared: Boolean,
    val capabilities: Capabilities,
    val modes: List<DrivingModeItem>,
    val modeSpeeds: Map<DrivingModeCode, Int?>,
    val modesReplyOk: Boolean,
    val infoReplyOk: Boolean,
    val itemsReplyOk: Boolean,
    val error: String? = null,
) {
    val readReady: Boolean get() = modesReplyOk && infoReplyOk && itemsReplyOk && modes.isNotEmpty()
}

private data class CdmPendingToggle(val item: DrivingModeItem, val targetEnabled: Boolean)
private data class CdmPendingSpeedEdit(val mode: DrivingModeCode, val range: SpeedRange, val currentSpeed: Int?)

@Composable
internal fun CustomDriveModePage(
    repository: AppRepository,
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenMode: ((DrivingModeCode) -> Unit)? = null,
    searchFocus: String? = null,
) {
    val listState = rememberLazyListState()
    val flashAlpha = rememberSubpageSearchFlashAlpha(searchFocus != null, listState, if ((state.accountsLoaded && state.accounts.isEmpty()) || state.vehicle == null) 2 else 1)
    val highlightColor = searchFocusHighlightColor()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val registerBack = LocalRideBackHandler.current

    val isPreview = (state.accountsLoaded && state.accounts.isEmpty()) || state.vehicle == null
    val identityKey = Triple(state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin)

    var refreshToken by remember { mutableIntStateOf(0) }
    var loading by remember(identityKey) { mutableStateOf(!isPreview) }
    var writing by remember(identityKey) { mutableStateOf(false) }
    var snapshot by remember(identityKey) { mutableStateOf<CdmSnapshot?>(null) }
    var editingMode by remember(identityKey) { mutableStateOf<DrivingModeCode?>(null) }

    var pendingToggle by remember(identityKey) { mutableStateOf<CdmPendingToggle?>(null) }
    var speedEditor by remember(identityKey) { mutableStateOf<CdmPendingSpeedEdit?>(null) }
    var speedDraft by remember(identityKey) { mutableIntStateOf(50) }
    var pendingSpeedConfirm by remember(identityKey) { mutableStateOf<Pair<DrivingModeCode, Int>?>(null) }

    suspend fun loadSnapshot(): CdmSnapshot? = coroutineScope {
        val identity = repository.captureFeatureIdentity()
        val currentState = repository.state.value
        val vehicle = currentState.vehicle ?: return@coroutineScope null
        if (!repository.featureIdentityCurrent(identity)) return@coroutineScope null

        val itemsDeferred = async { runCatching { repository.callFeature(identity, "vehicle_set_items") }.getOrNull() }
        val infoDeferred = async { runCatching { repository.callFeature(identity, "vehicle_set_info") }.getOrNull() }
        val modesDeferred = async { runCatching { repository.callFeature(identity, "custom_driving_mode") }.getOrNull() }

        val itemsReply = itemsDeferred.await()
        val infoReply = infoDeferred.await()
        val modesReply = modesDeferred.await()

        if (!repository.featureIdentityCurrent(identity)) return@coroutineScope null

        // A failed current read is failure, never a retained response masquerading as Ready.
        // callFeature already binds each reply to this identity; live additionally rejects auth,
        // retained and stale envelopes before they can become capability evidence.
        val itemsLive = itemsReply?.live == true && itemsReply.data is kotlinx.serialization.json.JsonArray
        val infoLive = infoReply?.live == true && infoReply.data is JsonObject
        val modesLive = modesReply?.live == true
        val itemsData = itemsReply?.takeIf { itemsLive }?.data
        val infoData = infoReply?.takeIf { infoLive }?.data as? JsonObject

        val capabilities = CustomDriveModePolicy.parseCapabilities(itemsData)
        val parsedModes = if (modesLive) {
            CustomDriveModePolicy.parseModes(modesReply!!.data, capabilities.customSpeedRange)
        } else {
            emptyList()
        }
        val modeSpeeds = CustomDriveModePolicy.parseModeSpeeds(infoData)
        val error = when {
            modesReply != null && !modesLive && capabilities.supportsDrivingModeSetting ->
                modesReply.message.ifBlank { null }
            infoReply != null && !infoLive -> infoReply.message.ifBlank { null }
            itemsReply != null && !itemsLive -> itemsReply.message.ifBlank { null }
            else -> null
        }

        CdmSnapshot(
            identity = identity,
            vin = vehicle.vin,
            shared = vehicle.shared,
            capabilities = capabilities,
            modes = parsedModes,
            modeSpeeds = modeSpeeds,
            modesReplyOk = modesLive && parsedModes.isNotEmpty(),
            infoReplyOk = infoLive,
            itemsReplyOk = itemsLive && capabilities.hasItemsEvidence,
            error = error ?: when {
                !modesLive -> modesReply?.message?.ifBlank { "获取驾驶模式失败" }
                !infoLive -> infoReply?.message?.ifBlank { "车辆设置读取失败" }
                !itemsLive -> itemsReply?.message?.ifBlank { "车辆能力读取失败" }
                parsedModes.isEmpty() -> "未读取到驾驶模式"
                else -> null
            },
        )
    }

    suspend fun confirmedWrite(
        identity: AppFeatureIdentity,
        endpointId: String,
        body: JsonObject,
        matcher: (CdmSnapshot) -> Boolean,
    ): Pair<Boolean, String> {
        val ticket = try {
            repository.prepareFeatureWrite(identity, endpointId, body = body)
        } catch (f: AppFailure) {
            return false to (f.message ?: f.code)
        }
        val reply = try {
            repository.confirmFeatureWrite(ticket.id)
        } catch (f: AppFailure) {
            return false to (f.message ?: f.code)
        } finally {
            repository.cancelFeatureWrite(ticket.id)
        }
        if (!repository.featureIdentityCurrent(identity)) return false to ""
        if (!reply.ok || reply.data.toString() == "false") {
            return false to reply.message.ifBlank { reply.code }
        }
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(650L)
            if (!repository.featureIdentityCurrent(identity)) return false to ""
            val refreshed = loadSnapshot() ?: return false to ""
            snapshot = refreshed
            if (matcher(refreshed)) {
                return true to getString(Res.string.cdm_saved_verified)
            }
        }
        return true to getString(Res.string.cdm_saved_pending)
    }

    LaunchedEffect(identityKey, refreshToken, isPreview) {
        if (isPreview) {
            loading = false
            snapshot = null
            return@LaunchedEffect
        }
        loading = true
        try {
            snapshot = loadSnapshot()
        } finally {
            loading = false
        }
    }

    val readOnly = isPreview || snapshot?.readReady != true
    val modesReady = isPreview || snapshot?.readReady == true
    val capabilities = snapshot?.capabilities ?: Capabilities(
        hasItemsEvidence = true,
        supportsDrivingModeSetting = true,
        supportsCustomDrivingMode = true,
        supportsCustomizeMaxSpeed = true,
        supportedModes = DrivingModeCode.entries.toSet(),
        customFeatures = CustomDriveModePolicy.DEFAULT_CUSTOM_FEATURES,
        customFeatureEvidence = true,
    )

    val reportedModeCodes: Set<DrivingModeCode> = remember(snapshot, isPreview) {
        val loaded = snapshot
        if (isPreview) DrivingModeCode.entries.toSet()
        else if (loaded?.modesReplyOk == true) loaded.modes.map { it.mode }.toSet()
        else emptySet()
    }

    val displayModes: List<DrivingModeItem> = remember(snapshot, isPreview) {
        if (isPreview) {
            CustomDriveModePolicy.sampleModes()
        } else {
            val loaded = snapshot
            val byCode = if (loaded?.modesReplyOk == true) loaded.modes.associateBy { it.mode } else emptyMap()
            DrivingModeCode.entries.map { code ->
                byCode[code] ?: DrivingModeItem(id = null, mode = code, enabled = false, param = null)
            }
        }
    }

    val displaySpeeds: Map<DrivingModeCode, Int?> = remember(snapshot, isPreview) {
        if (isPreview) {
            mapOf(
                DrivingModeCode.ECO to 38,
                DrivingModeCode.STREET to 50,
                DrivingModeCode.SPORT to 60,
            )
        } else {
            snapshot?.modeSpeeds.orEmpty()
        }
    }

    val activeEditItem = editingMode?.let { code -> displayModes.firstOrNull { it.mode == code } }
    if (activeEditItem != null && activeEditItem.mode.custom) {
        DisposableEffect(activeEditItem.mode, writing) {
            registerBack?.invoke {
                if (!writing) editingMode = null
                true
            }
            onDispose { registerBack?.invoke(null) }
        }
        CdmDetailScreen(
            item = activeEditItem,
            capabilities = capabilities,
            readOnly = readOnly || (!isPreview && activeEditItem.param == null),
            writing = writing,
            snackbar = snackbar,
            onBack = { if (!writing) editingMode = null },
            onSave = { editedParam ->
                val currentSnap = snapshot ?: return@CdmDetailScreen
                if (writing || readOnly) return@CdmDetailScreen
                writing = true
                scope.launch {
                    try {
                        val body = CustomDriveModePolicy.settingBody(
                            currentSnap.vin,
                            activeEditItem,
                            editedParam,
                            currentSnap.capabilities.customSpeedRange,
                        )
                        val expectedSpeed = editedParam.effectiveMaxSpeed(currentSnap.capabilities.customSpeedRange)
                        val (ok, msg) = confirmedWrite(
                            currentSnap.identity,
                            "set_custom_driving_mode_setting",
                            body,
                        ) { refreshed ->
                            val updated = refreshed.modes.firstOrNull { it.mode == activeEditItem.mode }?.param
                                ?: return@confirmedWrite false
                            updated.energyRecLevel == editedParam.energyRecLevel &&
                                updated.throttleSen == editedParam.throttleSen &&
                                updated.eleBrake == editedParam.eleBrake &&
                                updated.eleTcs == editedParam.eleTcs &&
                                updated.maxSpeed == expectedSpeed &&
                                updated.powerCurve == editedParam.powerCurve
                        }
                        if (msg.isNotBlank()) snackbar.showSnackbar(msg)
                        if (ok) editingMode = null
                    } finally {
                        writing = false
                    }
                }
            },
            modifier = modifier,
        )
        return
    }

    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(loading || writing) { refreshToken++ }

    CouiPage(
        title = stringResource(Res.string.cdm_title),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            val toggle = pendingToggle
            CouiOverlayDialog(
                show = toggle != null,
                title = stringResource(Res.string.cdm_confirm_toggle_title),
                summary = toggle?.let {
                    val label = cdmModeTitle(it.item)
                    if (it.targetEnabled) stringResource(Res.string.cdm_confirm_toggle_enable, label)
                    else stringResource(Res.string.cdm_confirm_toggle_disable, label)
                },
                onDismissRequest = { if (!writing) pendingToggle = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.cdm_cancel), enabled = !writing) {
                        pendingToggle = null
                    },
                    positive = DialogButtonBarAction(
                        stringResource(Res.string.cdm_confirm),
                        enabled = !writing,
                        recommended = true,
                    ) {
                        val target = toggle ?: return@DialogButtonBarAction
                        val currentSnap = snapshot ?: return@DialogButtonBarAction
                        pendingToggle = null
                        writing = true
                        scope.launch {
                            try {
                                val body = CustomDriveModePolicy.enableBody(
                                    currentSnap.vin,
                                    target.item,
                                    target.targetEnabled,
                                    currentSnap.capabilities.customSpeedRange,
                                )
                                val (_, msg) = confirmedWrite(
                                    currentSnap.identity,
                                    "set_custom_driving_mode_enable",
                                    body,
                                ) { refreshed ->
                                    refreshed.modes.firstOrNull { it.mode == target.item.mode }?.enabled == target.targetEnabled
                                }
                                if (msg.isNotBlank()) snackbar.showSnackbar(msg)
                            } finally {
                                writing = false
                            }
                        }
                    },
                )
            }

            val editSpeed = speedEditor
            val sheetHaptic = rememberCouiHaptic()
            CouiBottomSheet(
                show = editSpeed != null,
                title = editSpeed?.let { cdmModeShortTitle(it.mode) + " · " + stringResource(Res.string.cdm_top_speed) },
                subtitle = stringResource(Res.string.cdm_param_speed_subtitle),
                onDismiss = { if (!writing) speedEditor = null },
            ) {
                if (editSpeed != null) {
                    val allowUnlimited = editSpeed.mode == DrivingModeCode.SPORT
                    val sliderMax = if (allowUnlimited) editSpeed.range.max + 1 else editSpeed.range.max
                    val isUnlimited = allowUnlimited && speedDraft == CustomDriveModePolicy.SPEED_UNLIMITED_WIRE
                    val sliderVal = if (isUnlimited) sliderMax else editSpeed.range.clamp(speedDraft)
                    val valueLabel = if (isUnlimited) {
                        stringResource(Res.string.cdm_speed_unlimited)
                    } else {
                        stringResource(Res.string.cdm_speed_value, sliderVal)
                    }
                    Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        Column(Modifier.fillMaxWidth()) {
                            CardListGroup {
                                item {
                                    BasicComponent(
                                        title = stringResource(Res.string.cdm_top_speed),
                                        endActions = {
                                            Text(
                                                text = valueLabel,
                                                style = COUITheme.textStyles.headlineS,
                                                fontWeight = FontWeight.SemiBold,
                                                color = COUITheme.colorScheme.primary,
                                            )
                                        },
                                    )
                                }
                            }
                            var sheetSliderHeightPx by remember { mutableIntStateOf(0) }
                            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                                CdmSpeedScaleRuler(
                                    min = editSpeed.range.min,
                                    max = sliderMax,
                                    current = sliderVal,
                                    maxLabel = if (allowUnlimited) stringResource(Res.string.cdm_speed_unlimited)
                                    else editSpeed.range.max.toString(),
                                    measuredSliderHeightPx = sheetSliderHeightPx,
                                )
                                Spacer(Modifier.height(6.dp))
                                Slider(
                                    value = sliderVal.toFloat(),
                                    onValueChange = { raw ->
                                        val next = raw.roundToInt().coerceIn(editSpeed.range.min, sliderMax)
                                        val mapped = if (allowUnlimited && next == sliderMax) {
                                            CustomDriveModePolicy.SPEED_UNLIMITED_WIRE
                                        } else {
                                            next
                                        }
                                        if (mapped != speedDraft) {
                                            speedDraft = mapped
                                            sheetHaptic(CouiHapticEffect.SteppingShort)
                                        }
                                    },
                                    valueRange = editSpeed.range.min.toFloat()..sliderMax.toFloat(),
                                    hapticEffect = SliderDefaults.SliderHapticEffect.Edge,
                                    enabled = !writing,
                                    modifier = Modifier.fillMaxWidth().onSizeChanged { sheetSliderHeightPx = it.height },
                                )
                            }
                        }
                    }
                    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        DialogButtonBar(
                            negative = DialogButtonBarAction(stringResource(Res.string.cdm_cancel)) {
                                speedEditor = null
                            },
                            positive = DialogButtonBarAction(
                                stringResource(Res.string.cdm_confirm),
                                enabled = !readOnly && !writing,
                                recommended = true,
                            ) {
                                val chosen = speedDraft
                                speedEditor = null
                                pendingSpeedConfirm = editSpeed.mode to chosen
                            },
                        )
                    }
                }
            }

            val speedConfirm = pendingSpeedConfirm
            CouiOverlayDialog(
                show = speedConfirm != null,
                title = stringResource(Res.string.cdm_confirm_speed_title),
                summary = speedConfirm?.let { (mode, spd) ->
                    val label = cdmModeShortTitle(mode)
                    val spdText = if (spd == CustomDriveModePolicy.SPEED_UNLIMITED_WIRE) {
                        stringResource(Res.string.cdm_speed_unlimited)
                    } else {
                        stringResource(Res.string.cdm_speed_value, spd)
                    }
                    stringResource(Res.string.cdm_confirm_speed_body, label, spdText)
                },
                onDismissRequest = { if (!writing) pendingSpeedConfirm = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.cdm_cancel), enabled = !writing) {
                        pendingSpeedConfirm = null
                    },
                    positive = DialogButtonBarAction(
                        stringResource(Res.string.cdm_confirm),
                        enabled = !writing,
                        recommended = true,
                    ) {
                        val target = speedConfirm ?: return@DialogButtonBarAction
                        val currentSnap = snapshot ?: return@DialogButtonBarAction
                        pendingSpeedConfirm = null
                        writing = true
                        scope.launch {
                            try {
                                val body = CustomDriveModePolicy.speedPropertyBody(currentSnap.vin, target.first, target.second)
                                val (_, msg) = confirmedWrite(
                                    currentSnap.identity,
                                    "set_property",
                                    body,
                                ) { refreshed ->
                                    refreshed.modeSpeeds[target.first] == target.second
                                }
                                if (msg.isNotBlank()) snackbar.showSnackbar(msg)
                            } finally {
                                writing = false
                            }
                        }
                    },
                )
            }
        },
    ) {
        if (isPreview) {
            item(key = "readonly-tip") {
                Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    CdmInfoBanner(text = stringResource(Res.string.cdm_readonly_banner))
                }
            }
        }

        item(key = "header") {
            SmallTitle(text = stringResource(Res.string.cdm_section_subtitle))
        }

        displayModes.forEach { item ->
            item(key = "mode-" + item.mode.wire) {
                val modeSpeed = displaySpeeds[item.mode]
                val speedRange = capabilities.modeSpeedRanges[item.mode]
                val title = cdmModeTitle(item)
                val desc = cdmModeDescription(item.mode)
                val focusModeCard = searchFocus != null && (item.mode == DrivingModeCode.CUSTOM_M1 || (searchFocus == "custom-drive-mode" && displayModes.firstOrNull()?.mode == item.mode))

                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).searchFocusFlashOverlay(if (focusModeCard) flashAlpha else 0f, highlightColor, 18.dp)) {
                    CardListGroup {
                        if (item.mode.toggleable) {
                            item {
                                SwitchPreference(
                                    title = title,
                                    summary = desc,
                                    checked = item.enabled,
                                    enabled = modesReady && !readOnly && !writing && item.mode in reportedModeCodes,
                                    onCheckedChange = { targetEnabled ->
                                        if (readOnly) {
                                            scope.launch { snackbar.showSnackbar(getString(Res.string.cdm_readonly_banner)) }
                                            return@SwitchPreference
                                        }
                                        when (CustomDriveModePolicy.evaluateToggle(displayModes, item.mode, targetEnabled)) {
                                            ToggleDecision.ALLOWED -> pendingToggle = CdmPendingToggle(item, targetEnabled)
                                            ToggleDecision.ASSIST_LOCKED -> scope.launch {
                                                snackbar.showSnackbar(getString(Res.string.cdm_assist_always_on))
                                            }
                                            ToggleDecision.MIN_ONE_REQUIRED -> scope.launch {
                                                snackbar.showSnackbar(getString(Res.string.cdm_min_one_required))
                                            }
                                            ToggleDecision.MAX_FIVE_REACHED -> scope.launch {
                                                snackbar.showSnackbar(getString(Res.string.cdm_max_five_reached))
                                            }
                                        }
                                    },
                                )
                            }
                        } else {
                            item {
                                BasicComponent(
                                    title = title,
                                    summary = desc,
                                    endActions = {
                                        Text(
                                            text = stringResource(Res.string.cdm_assist_always_on),
                                            style = COUITheme.textStyles.bodyM,
                                            color = COUITheme.colorScheme.labelTertiary,
                                        )
                                    },
                                )
                            }
                        }

                        if (!item.mode.custom && item.mode.rideModel != null) {
                            item {
                                val speedText = when {
                                    modeSpeed == null -> "—"
                                    item.mode == DrivingModeCode.SPORT &&
                                        modeSpeed == CustomDriveModePolicy.SPEED_UNLIMITED_WIRE ->
                                        stringResource(Res.string.cdm_speed_unlimited)
                                    else -> stringResource(Res.string.cdm_speed_value, modeSpeed)
                                }
                                ArrowPreference(
                                    title = stringResource(Res.string.cdm_top_speed),
                                    enabled = modesReady && !readOnly && !writing && modeSpeed != null,
                                    endActions = {
                                        Text(
                                            text = speedText,
                                            style = COUITheme.textStyles.bodyM,
                                            color = COUITheme.colorScheme.labelTertiary,
                                        )
                                    },
                                    onClick = {
                                        val range = speedRange ?: CustomDriveModePolicy.DEFAULT_MODE_SPEED_RANGES[item.mode]
                                            ?: SpeedRange(15, 60)
                                        val allowUnlimited = item.mode == DrivingModeCode.SPORT
                                        speedDraft = when {
                                            allowUnlimited && modeSpeed == CustomDriveModePolicy.SPEED_UNLIMITED_WIRE ->
                                                CustomDriveModePolicy.SPEED_UNLIMITED_WIRE
                                            modeSpeed != null && modeSpeed in range.min..range.max -> modeSpeed
                                            else -> range.max
                                        }
                                        speedEditor = CdmPendingSpeedEdit(item.mode, range, modeSpeed)
                                    },
                                )
                            }
                        } else if (item.mode.custom) {
                            item {
                                ArrowPreference(
                                    title = stringResource(Res.string.cdm_drive_params),
                                    endActions = {
                                        Text(
                                            text = stringResource(Res.string.cdm_go_setting),
                                            style = COUITheme.textStyles.bodyM,
                                            color = COUITheme.colorScheme.labelTertiary,
                                        )
                                    },
                                    onClick = { if (onOpenMode != null) onOpenMode(item.mode) else editingMode = item.mode },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CdmDetailScreen(
    item: DrivingModeItem,
    capabilities: Capabilities,
    readOnly: Boolean,
    writing: Boolean,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onSave: (CustomDriveModeParam) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = rememberCouiHaptic()
    val speedRange = capabilities.customSpeedRange
    val initial = remember(item) { item.param ?: CustomDriveModePolicy.defaultCustomParam(item.mode, speedRange) }
    val useDefaultFeatures = !capabilities.customFeatureEvidence || capabilities.customFeatures.isEmpty()
    fun showFeature(code: String): Boolean = useDefaultFeatures || capabilities.supportsCustomFeature(code)

    val modeName = initial.modeName
    var energyLevel by remember(item) { mutableIntStateOf(initial.energyRecLevel.coerceIn(0, 4)) }
    var powerCurve by remember(item) { mutableStateOf(CustomDriveModePolicy.normalizedCurve(initial.powerCurve)) }
    var maxSpeed by remember(item) { mutableIntStateOf(initial.effectiveMaxSpeed(speedRange)) }
    var throttleSen by remember(item) { mutableIntStateOf(initial.throttleSen) }
    var eleBrake by remember(item) { mutableStateOf(initial.eleBrake == 1) }
    var eleTcs by remember(item) { mutableStateOf(initial.eleTcs == 1) }
    var activeCurveIndex by remember(item) { mutableStateOf<Int?>(null) }
    var showSaveConfirm by remember(item) { mutableStateOf(false) }

    val energyLabels = listOf(
        stringResource(Res.string.cdm_energy_off),
        stringResource(Res.string.cdm_energy_weak),
        stringResource(Res.string.cdm_energy_standard),
        stringResource(Res.string.cdm_energy_strong),
        stringResource(Res.string.cdm_energy_enhanced),
    )
    val throttleLabels = listOf(
        1 to stringResource(Res.string.cdm_throttle_low),
        3 to stringResource(Res.string.cdm_throttle_medium),
        5 to stringResource(Res.string.cdm_throttle_high),
    )

    val editedParam = initial.copy(
        modeName = modeName,
        energyRecLevel = energyLevel,
        powerCurve = powerCurve,
        maxSpeed = maxSpeed,
        throttleSen = throttleSen,
        eleBrake = if (eleBrake) 1 else 0,
        eleTcs = if (eleTcs) 1 else 0,
        isSetParam = 1,
    )

    CouiPage(
        title = stringResource(Res.string.cdm_mode_custom_title, modeName),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        overlays = {
            CouiOverlayDialog(
                show = showSaveConfirm,
                title = stringResource(Res.string.cdm_confirm_save_title),
                summary = stringResource(
                    Res.string.cdm_confirm_save_body,
                    modeName,
                    maxSpeed,
                    energyLabels.getOrElse(energyLevel) { energyLabels[2] },
                    throttleLabels.firstOrNull { it.first == throttleSen }?.second ?: throttleLabels[1].second,
                ),
                onDismissRequest = { if (!writing) showSaveConfirm = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.cdm_cancel), enabled = !writing) {
                        showSaveConfirm = false
                    },
                    positive = DialogButtonBarAction(
                        stringResource(Res.string.cdm_confirm),
                        enabled = !writing,
                        recommended = true,
                    ) {
                        showSaveConfirm = false
                        onSave(editedParam)
                    },
                )
            }
        },
    ) {
        if (readOnly) {
            item(key = "detail-readonly") {
                Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    CdmInfoBanner(text = stringResource(Res.string.cdm_readonly_banner))
                }
            }
        }

        item(key = "mode-name") {
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = stringResource(Res.string.cdm_param_mode_name),
                            endActions = {
                                Text(
                                    text = modeName,
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.labelTertiary,
                                )
                            },
                        )
                    }
                }
            }
        }

        // 2. 动能回收（独立卡片，COUI 原生 5 档滑块 + 步进震动）
        if (showFeature(CustomDriveModePolicy.FEATURE_ENERGY_RECOVERY)) {
            item(key = "energy-recovery") {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            SliderPreference(
                                value = energyLevel.toFloat(),
                                onValueChange = { raw -> energyLevel = raw.roundToInt().coerceIn(0, 4) },
                                title = stringResource(Res.string.cdm_param_energy_title),
                                summary = stringResource(Res.string.cdm_param_energy_desc),
                                valueText = energyLabels.getOrElse(energyLevel) { energyLabels[2] },
                                valueRange = 0f..4f,
                                steps = 3,
                                showKeyPoints = true,
                                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                                enabled = !writing,
                            )
                        }
                    }
                }
            }
        }

        // 3. 动力曲线（独立卡片）
        if (showFeature(CustomDriveModePolicy.FEATURE_POWER_CURVE)) {
            item(key = "power-curve") {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        CardListGroup {
                            item {
                                BasicComponent(
                                    title = stringResource(Res.string.cdm_param_curve_title),
                                    summary = stringResource(Res.string.cdm_param_curve_desc),
                                    endActions = {
                                        Text(
                                            text = stringResource(Res.string.cdm_curve_reset),
                                            style = COUITheme.textStyles.bodyM,
                                            color = COUITheme.colorScheme.primary,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable(enabled = !writing) {
                                                    powerCurve = CustomDriveModePolicy.defaultLinearCurve()
                                                    activeCurveIndex = null
                                                    haptic(CouiHapticEffect.Switch)
                                                }
                                                .padding(horizontal = 6.dp, vertical = 4.dp),
                                        )
                                    },
                                )
                            }
                        }
                        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(Res.string.cdm_curve_y_max),
                                    style = COUITheme.textStyles.bodyXS,
                                    color = COUITheme.colorScheme.labelSecondary,
                                )


                                val focused = activeCurveIndex?.let { powerCurve.getOrNull(it) }
                                if (focused != null) {
                                    Text(
                                        text = stringResource(Res.string.cdm_curve_point_hint, focused.throttle * 10, focused.output),
                                        style = COUITheme.textStyles.bodyXS,
                                        fontWeight = FontWeight.SemiBold,
                                        color = COUITheme.colorScheme.primary,
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            CdmPowerCurveEditor(
                                points = powerCurve,
                                activeIndex = activeCurveIndex,
                                enabled = !writing,
                                onPointChanged = { idx, rawOut ->
                                    activeCurveIndex = idx
                                    val updated = CustomDriveModePolicy.updatePowerCurvePoint(powerCurve, idx, rawOut)
                                    if (updated != powerCurve) {
                                        powerCurve = updated
                                        haptic(CouiHapticEffect.SteppingShort)
                                    }
                                },
                                onDragEnd = { activeCurveIndex = null },
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("0", style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                                Text(stringResource(Res.string.cdm_curve_x_max), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                            }
                        }
                    }
                }
            }
        }

        // 4. 极速（独立一块，放在动力曲线下方；使用精准对齐的刻度尺 + 光滑滑块 + 步进震动）
        if (showFeature(CustomDriveModePolicy.FEATURE_EXTREME_SPEED)) {
            item(key = "max-speed") {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        CardListGroup {
                            item {
                                BasicComponent(
                                    title = stringResource(Res.string.cdm_param_speed_title),
                                    summary = stringResource(Res.string.cdm_param_speed_subtitle),
                                    endActions = {
                                        Text(
                                            text = stringResource(Res.string.cdm_speed_value, maxSpeed),
                                            style = COUITheme.textStyles.headlineS,
                                            fontWeight = FontWeight.SemiBold,
                                            color = COUITheme.colorScheme.primary,
                                        )
                                    },
                                )
                            }
                        }
                        var detailSliderHeightPx by remember { mutableIntStateOf(0) }
                        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                            CdmSpeedScaleRuler(
                                min = speedRange.min,
                                max = speedRange.max,
                                current = maxSpeed,
                                measuredSliderHeightPx = detailSliderHeightPx,
                            )
                            Spacer(Modifier.height(6.dp))
                            Slider(
                                value = maxSpeed.toFloat(),
                                onValueChange = { raw ->
                                    val next = raw.roundToInt().coerceIn(speedRange.min, speedRange.max)
                                    if (next != maxSpeed) {
                                        maxSpeed = next
                                        haptic(CouiHapticEffect.SteppingShort)
                                    }
                                },
                                valueRange = speedRange.min.toFloat()..speedRange.max.toFloat(),
                                hapticEffect = SliderDefaults.SliderHapticEffect.Edge,
                                enabled = !writing,
                                modifier = Modifier.fillMaxWidth().onSizeChanged { detailSliderHeightPx = it.height },
                            )
                        }
                    }
                }
            }
        }

        // 5. 油门灵敏度（独立卡片，与动能回收同款 COUI 3 档滑块 + 步进震动）
        if (showFeature(CustomDriveModePolicy.FEATURE_THROTTLE_SENSITIVITY)) {
            item(key = "throttle-sensitivity") {
                val throttleIndex = throttleLabels.indexOfFirst { it.first == throttleSen }.coerceAtLeast(0)
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            SliderPreference(
                                value = throttleIndex.toFloat(),
                                onValueChange = { raw ->
                                    val nextIdx = raw.roundToInt().coerceIn(0, throttleLabels.lastIndex)
                                    throttleSen = throttleLabels[nextIdx].first
                                },
                                title = stringResource(Res.string.cdm_param_throttle_title),
                                summary = stringResource(Res.string.cdm_param_throttle_desc),
                                valueText = throttleLabels[throttleIndex].second,
                                valueRange = 0f..throttleLabels.lastIndex.toFloat(),
                                steps = 1,
                                showKeyPoints = true,
                                hapticEffect = SliderDefaults.SliderHapticEffect.Step,
                                enabled = !writing,
                            )
                        }
                    }
                }
            }
        }

        val showEleBrake = showFeature(CustomDriveModePolicy.FEATURE_ELECTRONIC_BRAKE)
        val showEtcs = showFeature(CustomDriveModePolicy.FEATURE_E_TCS)
        if (showEleBrake || showEtcs) {
            item(key = "safety-switches") {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        if (showEleBrake) {
                            item {
                                SwitchPreference(
                                    title = stringResource(Res.string.cdm_param_ele_brake_title),
                                    summary = stringResource(Res.string.cdm_param_ele_brake_desc),
                                    checked = eleBrake,
                                    onCheckedChange = { eleBrake = it },
                                    enabled = !writing,
                                )
                            }
                        }
                        if (showEtcs) {
                            item {
                                SwitchPreference(
                                    title = stringResource(Res.string.cdm_param_etcs_title),
                                    summary = stringResource(Res.string.cdm_param_etcs_desc),
                                    checked = eleTcs,
                                    onCheckedChange = { eleTcs = it },
                                    enabled = !writing,
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "save-button") {
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                Button(
                    onClick = { showSaveConfirm = true },
                    enabled = !readOnly && !writing,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(Res.string.cdm_save_settings))
                }
            }
        }
    }
}

@Composable
private fun CdmPowerCurveEditor(
    points: List<PowerCurvePoint>,
    activeIndex: Int?,
    enabled: Boolean,
    onPointChanged: (index: Int, rawOutput: Int) -> Unit,
    onDragEnd: () -> Unit,
) {
    val gridColor = COUITheme.colorScheme.divider
    val surfaceColor = COUITheme.colorScheme.cardBackground
    val accentColor = COUITheme.colorScheme.primary
    val normalized = remember(points) { CustomDriveModePolicy.normalizedCurve(points) }
    val currentOnPointChanged by rememberUpdatedState(onPointChanged)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(236.dp)
            .clip(RoundedCornerShape(12.dp))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val padPx = 14.dp.toPx()
                fun updateFromOffset(offset: Offset) {
                    val graphW = (size.width - padPx * 2f).coerceAtLeast(1f)
                    val graphH = (size.height - padPx * 2f).coerceAtLeast(1f)
                    val relX = ((offset.x - padPx) / graphW).coerceIn(0f, 1f)
                    val relY = (1f - (offset.y - padPx) / graphH).coerceIn(0f, 1f)
                    val idx = ((relX * 10f).roundToInt() - 1).coerceIn(0, 9)
                    val out = (relY * 100f).roundToInt().coerceIn(0, 100)
                    currentOnPointChanged(idx, out)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    updateFromOffset(down.position)
                    drag(down.id) { change ->
                        change.consume()
                        updateFromOffset(change.position)
                    }
                    currentOnDragEnd()
                }
            },
    ) {
        val pad = 14.dp.toPx()
        val graphW = (size.width - pad * 2f).coerceAtLeast(1f)
        val graphH = (size.height - pad * 2f).coerceAtLeast(1f)
        val left = pad
        val top = pad
        val right = left + graphW
        val bottom = top + graphH

        for (i in 0..10) {
            val x = left + graphW * (i / 10f)
            val y = top + graphH * (i / 10f)
            drawLine(gridColor, Offset(x, top), Offset(x, bottom), strokeWidth = 1.dp.toPx())
            drawLine(gridColor, Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx())
        }

        val coords = buildList {
            add(Offset(left, bottom))
            normalized.forEach { pt ->
                val x = left + graphW * (pt.throttle / 10f)
                val y = bottom - graphH * (pt.output / 100f)
                add(Offset(x, y))
            }
        }

        val fillPath = Path().apply {
            moveTo(left, bottom)
            coords.forEach { lineTo(it.x, it.y) }
            lineTo(right, bottom)
            close()
        }
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(accentColor.copy(alpha = 0.22f), Color.Transparent),
                startY = top,
                endY = bottom,
            ),
        )

        val linePath = Path().apply {
            moveTo(coords.first().x, coords.first().y)
            for (i in 1 until coords.size) lineTo(coords[i].x, coords[i].y)
        }
        drawPath(
            path = linePath,
            color = accentColor,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        drawCircle(color = accentColor, radius = 5.dp.toPx(), center = coords.first())

        for (i in 0 until 10) {
            val center = coords[i + 1]
            val focused = activeIndex == i
            val outerR = if (focused) 8.5.dp.toPx() else 5.5.dp.toPx()
            val innerR = if (focused) 5.5.dp.toPx() else 3.5.dp.toPx()
            drawCircle(color = surfaceColor, radius = outerR, center = center)
            drawCircle(color = accentColor, radius = innerR, center = center)
        }
    }
}

@Composable
private fun CdmSpeedScaleRuler(
    min: Int,
    max: Int,
    current: Int,
    maxLabel: String = max.toString(),
    measuredSliderHeightPx: Int = 0,
) {
    val tickColor = COUITheme.colorScheme.divider
    val activeColor = COUITheme.colorScheme.labelPrimary
    val span = (max - min).coerceAtLeast(1)
    val mid = min + span / 2
    // Fallback matches COUI capsule Slider default half-height (18.dp); once measured, lock to exact sliderHeight / 2.
    val fallbackInset = 18.dp
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(min.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            Text(mid.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            Text(maxLabel, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
        }
        Canvas(modifier = Modifier.fillMaxWidth().height(20.dp)) {
            val rawInset = if (measuredSliderHeightPx > 0) measuredSliderHeightPx / 2f else fallbackInset.toPx()
            val inset = rawInset.coerceAtMost(size.width * 0.25f)
            val usableWidth = (size.width - inset * 2f).coerceAtLeast(1f)
            val ticks = 20
            val activeFrac = ((current - min).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            for (i in 0..ticks) {
                val frac = i.toFloat() / ticks.toFloat()
                val x = inset + usableWidth * frac
                val major = i % 5 == 0
                val h = if (major) size.height * 0.85f else size.height * 0.48f
                drawLine(
                    color = if (frac <= activeFrac) activeColor.copy(alpha = 0.55f) else tickColor,
                    start = Offset(x, size.height - h),
                    end = Offset(x, size.height),
                    strokeWidth = if (major) 1.5.dp.toPx() else 1.dp.toPx(),
                )
            }
            val markerX = inset + usableWidth * activeFrac
            drawLine(color = activeColor, start = Offset(markerX, 0f), end = Offset(markerX, size.height), strokeWidth = 2.dp.toPx())
        }
    }
}

@Composable
private fun CdmInfoBanner(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(COUITheme.colorScheme.containerThemeHalftone)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(text = text, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelTheme)
    }
}

@Composable
private fun cdmModeTitle(item: DrivingModeItem): String = when (item.mode) {
    DrivingModeCode.ASSIST -> stringResource(Res.string.cdm_mode_assist_title)
    DrivingModeCode.ECO -> stringResource(Res.string.cdm_mode_eco_title)
    DrivingModeCode.STREET -> stringResource(Res.string.cdm_mode_street_title)
    DrivingModeCode.SPORT -> stringResource(Res.string.cdm_mode_sport_title)
    DrivingModeCode.CUSTOM_M1 -> stringResource(Res.string.cdm_mode_custom_title, item.param?.modeName ?: "M1")
    DrivingModeCode.CUSTOM_M2 -> stringResource(Res.string.cdm_mode_custom_title, item.param?.modeName ?: "M2")
}

@Composable
private fun cdmModeShortTitle(mode: DrivingModeCode): String = when (mode) {
    DrivingModeCode.ASSIST -> stringResource(Res.string.cdm_mode_assist_title)
    DrivingModeCode.ECO -> stringResource(Res.string.cdm_mode_eco_title)
    DrivingModeCode.STREET -> stringResource(Res.string.cdm_mode_street_title)
    DrivingModeCode.SPORT -> stringResource(Res.string.cdm_mode_sport_title)
    DrivingModeCode.CUSTOM_M1 -> stringResource(Res.string.cdm_mode_custom_title, "M1")
    DrivingModeCode.CUSTOM_M2 -> stringResource(Res.string.cdm_mode_custom_title, "M2")
}

@Composable
private fun cdmModeDescription(mode: DrivingModeCode): String = when (mode) {
    DrivingModeCode.ASSIST -> stringResource(Res.string.cdm_mode_assist_desc)
    DrivingModeCode.ECO -> stringResource(Res.string.cdm_mode_eco_desc)
    DrivingModeCode.STREET -> stringResource(Res.string.cdm_mode_street_desc)
    DrivingModeCode.SPORT -> stringResource(Res.string.cdm_mode_sport_desc)
    DrivingModeCode.CUSTOM_M1, DrivingModeCode.CUSTOM_M2 -> stringResource(Res.string.cdm_mode_custom_desc)
}

@Composable
internal fun CustomDriveModeDetailRoutePage(
    modeWire: String,
    repository: AppRepository,
    state: AppState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val targetMode = remember(modeWire) {
        DrivingModeCode.fromWire(modeWire)?.takeIf { it.custom } ?: DrivingModeCode.CUSTOM_M1
    }
    val isPreview = (state.accountsLoaded && state.accounts.isEmpty()) || state.vehicle == null
    val identityKey = Triple(state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin)

    var writing by remember(identityKey, targetMode) { mutableStateOf(false) }
    var snapshot by remember(identityKey, targetMode) { mutableStateOf<CdmSnapshot?>(null) }

    suspend fun loadSnapshot(): CdmSnapshot? = coroutineScope {
        val identity = repository.captureFeatureIdentity()
        val vehicle = repository.state.value.vehicle ?: return@coroutineScope null
        if (!repository.featureIdentityCurrent(identity)) return@coroutineScope null

        // Detail route must obtain every capability input in this read; cached responses are
        // never promoted to current evidence after a failed or skipped request.
        val itemsDeferred = async { runCatching { repository.callFeature(identity, "vehicle_set_items") }.getOrNull() }
        val infoDeferred = async { runCatching { repository.callFeature(identity, "vehicle_set_info") }.getOrNull() }
        val modesDeferred = async { runCatching { repository.callFeature(identity, "custom_driving_mode") }.getOrNull() }

        val itemsReply = itemsDeferred.await()
        val infoReply = infoDeferred.await()
        val modesReply = modesDeferred.await()
        if (!repository.featureIdentityCurrent(identity)) return@coroutineScope null

        val itemsLive = itemsReply?.live == true && itemsReply.data is kotlinx.serialization.json.JsonArray
        val infoLive = infoReply?.live == true && infoReply.data is JsonObject
        val modesLive = modesReply?.live == true
        val itemsData = itemsReply?.takeIf { itemsLive }?.data
        val infoData = infoReply?.takeIf { infoLive }?.data as? JsonObject
        val capabilities = CustomDriveModePolicy.parseCapabilities(itemsData)
        val parsedModes = if (modesLive) {
            CustomDriveModePolicy.parseModes(modesReply!!.data, capabilities.customSpeedRange)
        } else emptyList()

        CdmSnapshot(
            identity = identity,
            vin = vehicle.vin,
            shared = vehicle.shared,
            capabilities = capabilities,
            modes = parsedModes,
            modeSpeeds = CustomDriveModePolicy.parseModeSpeeds(infoData),
            modesReplyOk = modesLive && parsedModes.isNotEmpty(),
            infoReplyOk = infoLive,
            itemsReplyOk = itemsLive && capabilities.hasItemsEvidence,
            error = when {
                !modesLive -> modesReply?.message?.ifBlank { "获取驾驶模式失败" }
                !infoLive -> infoReply?.message?.ifBlank { "车辆设置读取失败" }
                !itemsLive -> itemsReply?.message?.ifBlank { "车辆能力读取失败" }
                parsedModes.isEmpty() -> "未读取到驾驶模式"
                else -> null
            },
        )
    }

    LaunchedEffect(identityKey, targetMode, isPreview) {
        if (!isPreview) snapshot = loadSnapshot()
    }

    val readOnly = isPreview || snapshot?.readReady != true
    val modesReady = isPreview || snapshot?.readReady == true
    val capabilities = snapshot?.capabilities ?: Capabilities(
        hasItemsEvidence = true,
        supportsDrivingModeSetting = true,
        supportsCustomDrivingMode = true,
        supportsCustomizeMaxSpeed = true,
        supportedModes = DrivingModeCode.entries.toSet(),
        customFeatures = CustomDriveModePolicy.DEFAULT_CUSTOM_FEATURES,
        customFeatureEvidence = true,
    )
    val reportedItem = remember(snapshot, targetMode) {
        snapshot?.modes?.firstOrNull { it.mode == targetMode }
    }
    val detailReadOnly = readOnly || (!isPreview && reportedItem?.param == null)
    val activeItem = remember(reportedItem, isPreview, targetMode) {
        reportedItem
            ?: CustomDriveModePolicy.sampleModes().firstOrNull { it.mode == targetMode }
            ?: DrivingModeItem(null, targetMode, false, CustomDriveModePolicy.defaultCustomParam(targetMode))
    }

    CdmDetailScreen(
        item = activeItem,
        capabilities = capabilities,
        readOnly = detailReadOnly,
        writing = writing,
        snackbar = snackbar,
        onBack = { if (!writing) onBack() },
        onSave = { editedParam ->
            val currentSnap = snapshot ?: return@CdmDetailScreen
            if (writing || detailReadOnly) return@CdmDetailScreen
            writing = true
            scope.launch {
                try {
                    val body = CustomDriveModePolicy.settingBody(
                        currentSnap.vin,
                        activeItem,
                        editedParam,
                        currentSnap.capabilities.customSpeedRange,
                    )
                    val ticket = try {
                        repository.prepareFeatureWrite(currentSnap.identity, "set_custom_driving_mode_setting", body = body)
                    } catch (f: AppFailure) {
                        snackbar.showSnackbar(f.message ?: f.code); return@launch
                    }
                    val reply = try {
                        repository.confirmFeatureWrite(ticket.id)
                    } catch (f: AppFailure) {
                        snackbar.showSnackbar(f.message ?: f.code); return@launch
                    } finally {
                        repository.cancelFeatureWrite(ticket.id)
                    }
                    if (!repository.featureIdentityCurrent(currentSnap.identity)) return@launch
                    if (!reply.ok || reply.data.toString() == "false") {
                        snackbar.showSnackbar(reply.message.ifBlank { reply.code }); return@launch
                    }
                    val expectedSpeed = editedParam.effectiveMaxSpeed(currentSnap.capabilities.customSpeedRange)
                    var verified = false
                    for (attempt in 0 until 3) {
                        if (attempt > 0) delay(650L)
                        if (!repository.featureIdentityCurrent(currentSnap.identity)) return@launch
                        val refreshed = loadSnapshot() ?: return@launch
                        snapshot = refreshed
                        val updated = refreshed.modes.firstOrNull { it.mode == targetMode }?.param
                        if (updated != null &&
                            updated.energyRecLevel == editedParam.energyRecLevel &&
                            updated.throttleSen == editedParam.throttleSen &&
                            updated.eleBrake == editedParam.eleBrake &&
                            updated.eleTcs == editedParam.eleTcs &&
                            updated.maxSpeed == expectedSpeed &&
                            updated.powerCurve == editedParam.powerCurve
                        ) {
                            verified = true
                            break
                        }
                    }
                    snackbar.showSnackbar(
                        getString(if (verified) Res.string.cdm_saved_verified else Res.string.cdm_saved_pending),
                    )
                    onBack()
                } finally {
                    writing = false
                }
            }
        },
        modifier = modifier,
    )
}
