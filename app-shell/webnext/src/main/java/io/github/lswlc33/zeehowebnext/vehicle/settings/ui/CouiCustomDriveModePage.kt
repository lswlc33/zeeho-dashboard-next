package io.github.lswlc33.zeehowebnext

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.HomeSurfaceCard as Card
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.CustomDriveModeParam
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.DrivingModeCode
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.DrivingModeItem
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.PowerCurvePoint
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.SpeedRange
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModePolicy.ToggleDecision
import io.github.lswlc33.zeehowebnext.vehicle.settings.CouiCustomDriveModeService
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.HorizontalDivider
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Brand-coded mode icon badge tints matching the official ZEEHO riding preference screen.
private val ModeAssistBadgeColor = Color(0xFF5A73E8)
private val ModeEcoBadgeColor = Color(0xFF2CC85C)
private val ModeStreetBadgeColor = Color(0xFF1F87F5)
private val ModeSportBadgeColor = Color(0xFFFF981A)
private val ModeCustomBadgeColor = Color(0xFF8E95A0)
private val PowerCurveAccentColor = Color(0xFF00B4F0)

private data class PendingToggle(val item: DrivingModeItem, val targetEnabled: Boolean)
private data class PendingSpeedEdit(val mode: DrivingModeCode, val range: SpeedRange, val currentSpeed: Int?)

@Composable
// 已废弃：主入口已迁移至 CustomDriveModePage (composeApp/src/commonMain/.../ui/CustomDriveModePage.kt)，请勿再修改此旧页面。
@Deprecated("已废弃：已迁移至 CustomDriveModePage (composeApp/src/commonMain/.../ui/CustomDriveModePage.kt)，请勿再修改此旧页面")
internal fun CouiCustomDriveModePage(
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by repository.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val service = remember(repository) { CouiCustomDriveModeService(repository) }

    val isPreview = state.previewMode != CouiPreviewMode.None || state.vehicle == null || state.noVehicleConfirmed
    val identityKey = Triple(state.account?.id, state.vehicle?.ownerAccountId, state.vehicle?.vin)

    var refreshToken by remember { mutableIntStateOf(0) }
    var loading by remember(identityKey) { mutableStateOf(!isPreview) }
    var writing by remember(identityKey) { mutableStateOf(false) }
    var snapshot by remember(identityKey) { mutableStateOf<CouiCustomDriveModeService.Snapshot?>(null) }
    var editingMode by remember(identityKey) { mutableStateOf<DrivingModeCode?>(null) }

    var pendingToggle by remember(identityKey) { mutableStateOf<PendingToggle?>(null) }
    var speedEditor by remember(identityKey) { mutableStateOf<PendingSpeedEdit?>(null) }
    var speedDraft by remember(identityKey) { mutableIntStateOf(50) }
    var pendingSpeedConfirm by remember(identityKey) { mutableStateOf<Pair<DrivingModeCode, Int>?>(null) }

    LaunchedEffect(identityKey, refreshToken, isPreview) {
        if (isPreview) {
            loading = false
            snapshot = null
            return@LaunchedEffect
        }
        loading = true
        try {
            snapshot = service.load()
        } finally {
            loading = false
        }
    }

    // 委托属性（by remember）不能直接 smart cast：先取一份局部快照再判空，
    // 否则编译器在 `snapshot?.x == true && snapshot.y` 处直接报 Smart cast impossible。
    val snap = snapshot
    val liveReady = snap != null && snap.modesReplyOk && snap.infoReplyOk && snap.itemsReplyOk && snap.modes.isNotEmpty()
    val readReady = liveReady
    val readOnly = isPreview || !liveReady || snap?.shared == true
    val modesReady = !isPreview && liveReady
    val capabilities = snap?.capabilities ?: if (isPreview) {
        CouiCustomDriveModePolicy.Capabilities(
            hasItemsEvidence = true,
            supportsDrivingModeSetting = true,
            supportsCustomDrivingMode = true,
            supportsCustomizeMaxSpeed = true,
            supportedModes = DrivingModeCode.entries.toSet(),
        )
    } else {
        CouiCustomDriveModePolicy.Capabilities()
    }

    val displayModes: List<DrivingModeItem> = remember(snapshot, isPreview, capabilities) {
        when {
            isPreview -> CouiCustomDriveModePolicy.sampleModes()
            snap != null && snap.modes.isNotEmpty() && snap.modesReplyOk && snap.infoReplyOk && snap.itemsReplyOk -> snap.modes
            snap != null && snap.modesReplyOk && snap.infoReplyOk && snap.itemsReplyOk && capabilities.supportsCustomizeMaxSpeed -> listOf(
                DrivingModeItem(null, DrivingModeCode.ECO, true, null),
                DrivingModeItem(null, DrivingModeCode.STREET, true, null),
                DrivingModeItem(null, DrivingModeCode.SPORT, true, null),
            )
            else -> emptyList()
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
        BackHandler { if (!writing) editingMode = null }
        CustomDriveModeDetailScreen(
            item = activeEditItem,
            capabilities = capabilities,
            readOnly = readOnly,
            writing = writing,
            snackbar = snackbar,
            onBack = { if (!writing) editingMode = null },
            onSave = { editedParam ->
                val currentSnap = snapshot ?: return@CustomDriveModeDetailScreen
                if (writing || readOnly) return@CustomDriveModeDetailScreen
                writing = true
                scope.launch {
                    try {
                        val res = service.saveCustomParam(currentSnap, activeEditItem, editedParam)
                        res.snapshot?.let { snapshot = it }
                        snackbar.showSnackbar(res.message)
                        if (res.ok) editingMode = null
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
    val showSwitches = isPreview || readReady

    CouiPage(
        title = stringResource(R.string.cv_custom_drive_mode),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            val toggle = pendingToggle
            CouiOverlayDialog(
                show = toggle != null,
                title = stringResource(R.string.cdm_confirm_toggle_title),
                summary = toggle?.let {
                    val label = modeDisplayTitle(context, it.item)
                    if (it.targetEnabled) context.getString(R.string.cdm_confirm_toggle_enable, label)
                    else context.getString(R.string.cdm_confirm_toggle_disable, label)
                },
                onDismissRequest = { if (!writing) pendingToggle = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.coui_cancel), enabled = !writing) {
                        pendingToggle = null
                    },
                    positive = DialogButtonBarAction(
                        stringResource(R.string.coui_confirm),
                        enabled = !writing,
                        recommended = true,
                    ) {
                        val target = toggle ?: return@DialogButtonBarAction
                        val currentSnap = snapshot ?: return@DialogButtonBarAction
                        pendingToggle = null
                        writing = true
                        scope.launch {
                            try {
                                val res = service.toggleMode(currentSnap, target.item, target.targetEnabled)
                                res.snapshot?.let { snapshot = it }
                                snackbar.showSnackbar(res.message)
                            } finally {
                                writing = false
                            }
                        }
                    },
                )
            }

            val editSpeed = speedEditor
            CouiOverlayDialog(
                show = editSpeed != null,
                title = editSpeed?.let { modeShortTitle(context, it.mode) + " · " + context.getString(R.string.cdm_top_speed) }
                    .orEmpty(),
                onDismissRequest = { if (!writing) speedEditor = null },
            ) {
                if (editSpeed != null) {
                    val isUnlimited = speedDraft == CouiCustomDriveModePolicy.SPEED_UNLIMITED_WIRE
                    val sliderVal = if (isUnlimited) editSpeed.range.max else editSpeed.range.clamp(speedDraft)
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.cdm_param_speed_subtitle),
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                            Text(
                                text = if (isUnlimited) stringResource(R.string.cdm_speed_unlimited)
                                else stringResource(R.string.cdm_speed_value, sliderVal),
                                style = COUITheme.textStyles.headlineS,
                                fontWeight = FontWeight.SemiBold,
                                color = COUITheme.colorScheme.primary,
                            )
                        }
                        Slider(
                            value = sliderVal.toFloat(),
                            onValueChange = { speedDraft = it.roundToInt().coerceIn(editSpeed.range.min, editSpeed.range.max) },
                            valueRange = editSpeed.range.min.toFloat()..editSpeed.range.max.toFloat(),
                            enabled = !readOnly && !writing,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                editSpeed.range.min.toString() + " km/h",
                                style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelTertiary,
                            )
                            Text(
                                editSpeed.range.max.toString() + " km/h",
                                style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelTertiary,
                            )
                        }
                        DialogButtonBar(
                            negative = DialogButtonBarAction(stringResource(R.string.coui_cancel)) {
                                speedEditor = null
                            },
                            positive = DialogButtonBarAction(
                                stringResource(R.string.coui_confirm),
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
                title = stringResource(R.string.cdm_confirm_speed_title),
                summary = speedConfirm?.let { (mode, spd) ->
                    val label = modeShortTitle(context, mode)
                    val spdText = if (spd == CouiCustomDriveModePolicy.SPEED_UNLIMITED_WIRE) {
                        context.getString(R.string.cdm_speed_unlimited)
                    } else {
                        context.getString(R.string.cdm_speed_value, spd)
                    }
                    context.getString(R.string.cdm_confirm_speed_body, label, spdText)
                },
                onDismissRequest = { if (!writing) pendingSpeedConfirm = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.coui_cancel), enabled = !writing) {
                        pendingSpeedConfirm = null
                    },
                    positive = DialogButtonBarAction(
                        stringResource(R.string.coui_confirm),
                        enabled = !writing,
                        recommended = true,
                    ) {
                        val target = speedConfirm ?: return@DialogButtonBarAction
                        val currentSnap = snapshot ?: return@DialogButtonBarAction
                        pendingSpeedConfirm = null
                        writing = true
                        scope.launch {
                            try {
                                val res = service.saveModeMaxSpeed(currentSnap, target.first, target.second)
                                res.snapshot?.let { snapshot = it }
                                snackbar.showSnackbar(res.message)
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
                Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    ModeInfoBanner(text = stringResource(R.string.cdm_readonly_banner))
                }
            }
        } else if (snapshot?.shared == true) {
            item(key = "shared-tip") {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    ModeInfoBanner(text = stringResource(R.string.cdm_shared_banner))
                }
            }
        }

        val err = snapshot?.error
        if (!err.isNullOrBlank()) {
            item(key = "error-tip") {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    ModeInfoBanner(text = err)
                }
            }
        }

        item(key = "header") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                Text(
                    text = stringResource(R.string.cdm_section_title),
                    style = COUITheme.textStyles.headlineS,
                    fontWeight = FontWeight.SemiBold,
                    color = COUITheme.colorScheme.labelPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.cdm_section_subtitle),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                )
            }
        }

        if (!loading && displayModes.isEmpty()) {
            item(key = "unsupported") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    insideMargin = PaddingValues(18.dp),
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.cdm_unsupported_title),
                            style = COUITheme.textStyles.headlineXS,
                            fontWeight = FontWeight.SemiBold,
                            color = COUITheme.colorScheme.labelPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.cdm_unsupported_desc),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                }
            }
        }

        displayModes.forEach { item ->
            item(key = "mode-" + item.mode.wire) {
                val modeSpeed = displaySpeeds[item.mode]
                val speedRange = capabilities.modeSpeedRanges[item.mode]
                DrivingModeOverviewCard(
                    item = item,
                    showSwitch = showSwitches,
                    switchEnabled = modesReady && !readOnly && !writing && item.mode.toggleable,
                    speedValue = modeSpeed,
                    canEditSpeed = modesReady && !item.mode.custom && item.mode.rideModel != null &&
                        (isPreview || capabilities.supportsCustomizeMaxSpeed),
                    onToggle = { targetEnabled ->
                        if (readOnly) {
                            scope.launch { snackbar.showSnackbar(context.getString(R.string.cdm_readonly_banner)) }
                            return@DrivingModeOverviewCard
                        }
                        when (CouiCustomDriveModePolicy.evaluateToggle(displayModes, item.mode, targetEnabled)) {
                            ToggleDecision.ALLOWED -> pendingToggle = PendingToggle(item, targetEnabled)
                            ToggleDecision.ASSIST_LOCKED -> scope.launch {
                                snackbar.showSnackbar(context.getString(R.string.cdm_assist_always_on))
                            }
                            ToggleDecision.MIN_ONE_REQUIRED -> scope.launch {
                                snackbar.showSnackbar(context.getString(R.string.cdm_min_one_required))
                            }
                            ToggleDecision.MAX_FIVE_REACHED -> scope.launch {
                                snackbar.showSnackbar(context.getString(R.string.cdm_max_five_reached))
                            }
                        }
                    },
                    onOpenSpeed = {
                        val range = speedRange ?: CouiCustomDriveModePolicy.DEFAULT_MODE_SPEED_RANGES[item.mode]
                            ?: SpeedRange(15, 60)
                        speedDraft = modeSpeed?.takeIf { it in range.min..range.max } ?: range.max
                        speedEditor = PendingSpeedEdit(item.mode, range, modeSpeed)
                    },
                    onOpenCustomParams = {
                        editingMode = item.mode
                    },
                )
            }
        }

        item(key = "bottom-space") {
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DrivingModeOverviewCard(
    item: DrivingModeItem,
    showSwitch: Boolean,
    switchEnabled: Boolean,
    speedValue: Int?,
    canEditSpeed: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenCustomParams: () -> Unit,
) {
    val context = LocalContext.current
    val title = modeDisplayTitle(context, item)
    val desc = modeDescription(context, item.mode)
    val badgeColor = when (item.mode) {
        DrivingModeCode.ASSIST -> ModeAssistBadgeColor
        DrivingModeCode.ECO -> ModeEcoBadgeColor
        DrivingModeCode.STREET -> ModeStreetBadgeColor
        DrivingModeCode.SPORT -> ModeSportBadgeColor
        DrivingModeCode.CUSTOM_M1, DrivingModeCode.CUSTOM_M2 -> ModeCustomBadgeColor
    }
    val badgeTag = when (item.mode) {
        DrivingModeCode.ASSIST -> "A"
        DrivingModeCode.ECO -> "E"
        DrivingModeCode.STREET -> "S"
        DrivingModeCode.SPORT -> "S+"
        DrivingModeCode.CUSTOM_M1 -> item.param?.modeName?.take(2) ?: "M1"
        DrivingModeCode.CUSTOM_M2 -> item.param?.modeName?.take(2) ?: "M2"
    }

    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        insideMargin = PaddingValues(16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(badgeColor),
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.mode.custom) {
                        Icon(
                            imageVector = COUIIcons.Settings,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Text(
                            text = badgeTag,
                            style = COUITheme.textStyles.bodyS,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = title,
                    style = COUITheme.textStyles.headlineXS,
                    fontWeight = FontWeight.SemiBold,
                    color = COUITheme.colorScheme.labelPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (showSwitch) {
                    if (item.mode.toggleable) {
                        Switch(
                            checked = item.enabled,
                            onCheckedChange = onToggle,
                            enabled = switchEnabled,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.cdm_assist_always_on),
                            style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelTertiary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                text = desc,
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
            )

            if (canEditSpeed) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenSpeed)
                        .padding(top = 12.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.cdm_top_speed),
                        style = COUITheme.textStyles.bodyM,
                        fontWeight = FontWeight.Medium,
                        color = COUITheme.colorScheme.labelPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    val speedText = when {
                        speedValue == null -> "—"
                        speedValue == CouiCustomDriveModePolicy.SPEED_UNLIMITED_WIRE ->
                            stringResource(R.string.cdm_speed_unlimited)
                        else -> stringResource(R.string.cdm_speed_value, speedValue)
                    }
                    Text(
                        text = speedText,
                        style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = COUIIcons.ChevronForward,
                        contentDescription = null,
                        tint = COUITheme.colorScheme.labelTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else if (item.mode.custom) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenCustomParams)
                        .padding(top = 12.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.cdm_drive_params),
                        style = COUITheme.textStyles.bodyM,
                        fontWeight = FontWeight.Medium,
                        color = COUITheme.colorScheme.labelPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.cdm_go_setting),
                        style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = COUIIcons.ChevronForward,
                        contentDescription = null,
                        tint = COUITheme.colorScheme.labelTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomDriveModeDetailScreen(
    item: DrivingModeItem,
    capabilities: CouiCustomDriveModePolicy.Capabilities,
    readOnly: Boolean,
    writing: Boolean,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onSave: (CustomDriveModeParam) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = rememberCouiHaptic()
    val speedRange = capabilities.customSpeedRange
    val initial = remember(item) {
        item.param ?: CouiCustomDriveModePolicy.defaultCustomParam(item.mode, speedRange)
    }

    var modeName by remember(item) { mutableStateOf(initial.modeName) }
    var energyLevel by remember(item) { mutableIntStateOf(initial.energyRecLevel.coerceIn(0, 4)) }
    var powerCurve by remember(item) { mutableStateOf(CouiCustomDriveModePolicy.normalizedCurve(initial.powerCurve)) }
    var maxSpeed by remember(item) { mutableIntStateOf(initial.effectiveMaxSpeed(speedRange)) }
    var throttleSen by remember(item) { mutableIntStateOf(initial.throttleSen) }
    var eleBrake by remember(item) { mutableStateOf(initial.eleBrake == 1) }
    var eleTcs by remember(item) { mutableStateOf(initial.eleTcs == 1) }
    var activeCurveIndex by remember(item) { mutableStateOf<Int?>(null) }
    var showSaveConfirm by remember(item) { mutableStateOf(false) }

    val energyLabels = listOf(
        stringResource(R.string.cdm_energy_off),
        stringResource(R.string.cdm_energy_weak),
        stringResource(R.string.cdm_energy_standard),
        stringResource(R.string.cdm_energy_strong),
        stringResource(R.string.cdm_energy_enhanced),
    )
    val throttleLabels = listOf(
        1 to stringResource(R.string.cdm_throttle_low),
        3 to stringResource(R.string.cdm_throttle_medium),
        5 to stringResource(R.string.cdm_throttle_high),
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
        title = stringResource(R.string.cdm_mode_custom_title, modeName),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        overlays = {
            CouiOverlayDialog(
                show = showSaveConfirm,
                title = stringResource(R.string.cdm_confirm_save_title),
                summary = stringResource(
                    R.string.cdm_confirm_save_body,
                    modeName,
                    maxSpeed,
                    energyLabels.getOrElse(energyLevel) { energyLabels[2] },
                    throttleLabels.firstOrNull { it.first == throttleSen }?.second ?: throttleLabels[1].second,
                ),
                onDismissRequest = { if (!writing) showSaveConfirm = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.coui_cancel), enabled = !writing) {
                        showSaveConfirm = false
                    },
                    positive = DialogButtonBarAction(
                        stringResource(R.string.coui_confirm),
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
                Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    ModeInfoBanner(text = stringResource(R.string.cdm_readonly_banner))
                }
            }
        }

        // 1. 模式名称
        item(key = "mode-name") {
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                insideMargin = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.cdm_param_mode_name),
                        style = COUITheme.textStyles.bodyM,
                        fontWeight = FontWeight.Medium,
                        color = COUITheme.colorScheme.labelPrimary,
                    )
                    Spacer(Modifier.width(20.dp))
                    Text(
                        text = modeName,
                        style = COUITheme.textStyles.bodyM,
                        fontWeight = FontWeight.SemiBold,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                }
            }
        }

        // 2. 动能回收（5档：关闭 / 较弱 / 标准 / 较强 / 增强）
        if (capabilities.supportsCustomFeature(CouiCustomDriveModePolicy.FEATURE_ENERGY_RECOVERY)) {
            item(key = "energy-recovery") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    insideMargin = PaddingValues(18.dp),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.cdm_param_energy_title),
                            style = COUITheme.textStyles.headlineXS,
                            fontWeight = FontWeight.SemiBold,
                            color = COUITheme.colorScheme.labelPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.cdm_param_energy_desc),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                        Spacer(Modifier.height(14.dp))
                        Slider(
                            value = energyLevel.toFloat(),
                            onValueChange = { raw ->
                                val next = raw.roundToInt().coerceIn(0, 4)
                                if (next != energyLevel) {
                                    energyLevel = next
                                    haptic(CouiHapticEffect.Switch)
                                }
                            },
                            valueRange = 0f..4f,
                            steps = 3,
                            enabled = !writing,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            energyLabels.forEachIndexed { idx, label ->
                                val selected = idx == energyLevel
                                Text(
                                    text = label,
                                    style = COUITheme.textStyles.bodyXS,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(enabled = !writing) {
                                            if (energyLevel != idx) {
                                                energyLevel = idx
                                                haptic(CouiHapticEffect.Switch)
                                            }
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. 动力曲线（10×10 交互式曲线编辑器）
        if (capabilities.supportsCustomFeature(CouiCustomDriveModePolicy.FEATURE_POWER_CURVE)) {
            item(key = "power-curve") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    insideMargin = PaddingValues(18.dp),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.cdm_param_curve_title),
                                style = COUITheme.textStyles.headlineXS,
                                fontWeight = FontWeight.SemiBold,
                                color = COUITheme.colorScheme.labelPrimary,
                            )
                            Text(
                                text = stringResource(R.string.cdm_curve_reset),
                                style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !writing) {
                                        powerCurve = CouiCustomDriveModePolicy.defaultLinearCurve()
                                        activeCurveIndex = null
                                        haptic(CouiHapticEffect.Switch)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.cdm_param_curve_desc),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.cdm_curve_y_max),
                                style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                            val focused = activeCurveIndex?.let { powerCurve.getOrNull(it) }
                            if (focused != null) {
                                Text(
                                    text = stringResource(R.string.cdm_curve_point_hint, focused.throttle * 10, focused.output),
                                    style = COUITheme.textStyles.bodyXS,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PowerCurveAccentColor,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        PowerCurveEditor(
                            points = powerCurve,
                            activeIndex = activeCurveIndex,
                            enabled = !writing,
                            onPointChanged = { idx, rawOut ->
                                activeCurveIndex = idx
                                val updated = CouiCustomDriveModePolicy.updatePowerCurvePoint(powerCurve, idx, rawOut)
                                if (updated != powerCurve) {
                                    powerCurve = updated
                                    haptic(CouiHapticEffect.Switch)
                                }
                            },
                            onDragEnd = { activeCurveIndex = null },
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "0",
                                style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                            Text(
                                text = stringResource(R.string.cdm_curve_x_max),
                                style = COUITheme.textStyles.bodyXS,
                                color = COUITheme.colorScheme.labelSecondary,
                            )
                        }
                    }
                }
            }
        }

        // 4. 极速标尺
        if (capabilities.supportsCustomFeature(CouiCustomDriveModePolicy.FEATURE_EXTREME_SPEED)) {
            item(key = "max-speed") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    insideMargin = PaddingValues(18.dp),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = stringResource(R.string.cdm_param_speed_title),
                                    style = COUITheme.textStyles.headlineXS,
                                    fontWeight = FontWeight.SemiBold,
                                    color = COUITheme.colorScheme.labelPrimary,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.cdm_param_speed_subtitle),
                                    style = COUITheme.textStyles.bodyS,
                                    color = COUITheme.colorScheme.labelSecondary,
                                )
                            }
                            Text(
                                text = stringResource(R.string.cdm_speed_value, maxSpeed),
                                style = COUITheme.textStyles.headlineM,
                                fontWeight = FontWeight.Bold,
                                color = COUITheme.colorScheme.labelPrimary,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        SpeedScaleRuler(min = speedRange.min, max = speedRange.max, current = maxSpeed)
                        Spacer(Modifier.height(4.dp))
                        Slider(
                            value = maxSpeed.toFloat(),
                            onValueChange = { raw ->
                                val next = raw.roundToInt().coerceIn(speedRange.min, speedRange.max)
                                if (next != maxSpeed) {
                                    maxSpeed = next
                                    haptic(CouiHapticEffect.Switch)
                                }
                            },
                            valueRange = speedRange.min.toFloat()..speedRange.max.toFloat(),
                            enabled = !writing,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 5. 油门灵敏度（三段：低 / 适中 / 高）
        if (capabilities.supportsCustomFeature(CouiCustomDriveModePolicy.FEATURE_THROTTLE_SENSITIVITY)) {
            item(key = "throttle-sensitivity") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    insideMargin = PaddingValues(18.dp),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.cdm_param_throttle_title),
                            style = COUITheme.textStyles.headlineXS,
                            fontWeight = FontWeight.SemiBold,
                            color = COUITheme.colorScheme.labelPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.cdm_param_throttle_desc),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(22.dp))
                                .background(COUITheme.colorScheme.container8)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            throttleLabels.forEach { (value, label) ->
                                val selected = throttleSen == value
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(
                                            if (selected) COUITheme.colorScheme.surface
                                            else Color.Transparent,
                                        )
                                        .clickable(enabled = !writing) {
                                            if (throttleSen != value) {
                                                throttleSen = value
                                                haptic(CouiHapticEffect.Switch)
                                            }
                                        }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = COUITheme.textStyles.bodyM,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 6. 电子制动 & eTCS 牵引力控制系统
        val showEleBrake = capabilities.supportsCustomFeature(CouiCustomDriveModePolicy.FEATURE_ELECTRONIC_BRAKE)
        val showEtcs = capabilities.supportsCustomFeature(CouiCustomDriveModePolicy.FEATURE_E_TCS)
        if (showEleBrake || showEtcs) {
            item(key = "safety-switches") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    insideMargin = PaddingValues(0.dp),
                ) {
                    CardListGroup {
                        if (showEleBrake) {
                            item {
                                SwitchPreference(
                                    title = stringResource(R.string.cdm_param_ele_brake_title),
                                    summary = stringResource(R.string.cdm_param_ele_brake_desc),
                                    checked = eleBrake,
                                    onCheckedChange = { eleBrake = it },
                                    enabled = !writing,
                                )
                            }
                        }
                        if (showEtcs) {
                            item {
                                SwitchPreference(
                                    title = stringResource(R.string.cdm_param_etcs_title),
                                    summary = stringResource(R.string.cdm_param_etcs_desc),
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

        // 7. 底部保存设置主按钮
        item(key = "save-button") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Button(
                    onClick = { showSaveConfirm = true },
                    enabled = !readOnly && !writing,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.cdm_save_settings),
                        style = COUITheme.textStyles.bodyM,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        item(key = "detail-bottom-space") {
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun PowerCurveEditor(
    points: List<PowerCurvePoint>,
    activeIndex: Int?,
    enabled: Boolean,
    onPointChanged: (index: Int, rawOutput: Int) -> Unit,
    onDragEnd: () -> Unit,
) {
    val gridColor = COUITheme.colorScheme.divider
    val surfaceColor = COUITheme.colorScheme.surface
    val normalized = remember(points) { CouiCustomDriveModePolicy.normalizedCurve(points) }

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
                    onPointChanged(idx, out)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    updateFromOffset(down.position)
                    drag(down.id) { change ->
                        change.consume()
                        updateFromOffset(change.position)
                    }
                    onDragEnd()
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
                colors = listOf(PowerCurveAccentColor.copy(alpha = 0.24f), Color.Transparent),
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
            color = PowerCurveAccentColor,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        drawCircle(color = PowerCurveAccentColor, radius = 5.dp.toPx(), center = coords.first())

        for (i in 0 until 10) {
            val center = coords[i + 1]
            val focused = activeIndex == i
            val outerR = if (focused) 8.5.dp.toPx() else 5.5.dp.toPx()
            val innerR = if (focused) 5.5.dp.toPx() else 3.5.dp.toPx()
            drawCircle(color = surfaceColor, radius = outerR, center = center)
            drawCircle(color = PowerCurveAccentColor, radius = innerR, center = center)
        }
    }
}

@Composable
private fun SpeedScaleRuler(min: Int, max: Int, current: Int) {
    val tickColor = COUITheme.colorScheme.divider
    val activeColor = COUITheme.colorScheme.labelPrimary
    val span = (max - min).coerceAtLeast(1)
    val mid = min + span / 2
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(min.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            Text(mid.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            Text(max.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
        }
        Canvas(modifier = Modifier.fillMaxWidth().height(20.dp)) {
            val ticks = 20
            val activeFrac = ((current - min).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            for (i in 0..ticks) {
                val frac = i.toFloat() / ticks.toFloat()
                val x = size.width * frac
                val major = i % 5 == 0
                val h = if (major) size.height * 0.85f else size.height * 0.48f
                drawLine(
                    color = if (frac <= activeFrac) activeColor.copy(alpha = 0.55f) else tickColor,
                    start = Offset(x, size.height - h),
                    end = Offset(x, size.height),
                    strokeWidth = if (major) 1.5.dp.toPx() else 1.dp.toPx(),
                )
            }
            val markerX = size.width * activeFrac
            drawLine(
                color = activeColor,
                start = Offset(markerX, 0f),
                end = Offset(markerX, size.height),
                strokeWidth = 2.dp.toPx(),
            )
        }
    }
}

@Composable
private fun ModeInfoBanner(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(COUITheme.colorScheme.containerThemeHalftone)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelTheme,
        )
    }
}

private fun modeDisplayTitle(context: android.content.Context, item: DrivingModeItem): String = when (item.mode) {
    DrivingModeCode.ASSIST -> context.getString(R.string.cdm_mode_assist_title)
    DrivingModeCode.ECO -> context.getString(R.string.cdm_mode_eco_title)
    DrivingModeCode.STREET -> context.getString(R.string.cdm_mode_street_title)
    DrivingModeCode.SPORT -> context.getString(R.string.cdm_mode_sport_title)
    DrivingModeCode.CUSTOM_M1 -> context.getString(R.string.cdm_mode_custom_title, item.param?.modeName ?: "M1")
    DrivingModeCode.CUSTOM_M2 -> context.getString(R.string.cdm_mode_custom_title, item.param?.modeName ?: "M2")
}

private fun modeShortTitle(context: android.content.Context, mode: DrivingModeCode): String = when (mode) {
    DrivingModeCode.ASSIST -> context.getString(R.string.cdm_mode_assist_title)
    DrivingModeCode.ECO -> context.getString(R.string.cdm_mode_eco_title)
    DrivingModeCode.STREET -> context.getString(R.string.cdm_mode_street_title)
    DrivingModeCode.SPORT -> context.getString(R.string.cdm_mode_sport_title)
    DrivingModeCode.CUSTOM_M1 -> context.getString(R.string.cdm_mode_custom_title, "M1")
    DrivingModeCode.CUSTOM_M2 -> context.getString(R.string.cdm_mode_custom_title, "M2")
}

private fun modeDescription(context: android.content.Context, mode: DrivingModeCode): String = when (mode) {
    DrivingModeCode.ASSIST -> context.getString(R.string.cdm_mode_assist_desc)
    DrivingModeCode.ECO -> context.getString(R.string.cdm_mode_eco_desc)
    DrivingModeCode.STREET -> context.getString(R.string.cdm_mode_street_desc)
    DrivingModeCode.SPORT -> context.getString(R.string.cdm_mode_sport_desc)
    DrivingModeCode.CUSTOM_M1, DrivingModeCode.CUSTOM_M2 -> context.getString(R.string.cdm_mode_custom_desc)
}
