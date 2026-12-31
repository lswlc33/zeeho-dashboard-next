@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.lswlc33.zeehocoui.ui.home

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.pointerInput
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.RollingMetric
import io.github.lswlc33.zeehocoui.ui.homeResultReveal
import io.github.lswlc33.zeehocoui.ui.LocalMediaRootWallpaper
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.MapAlbum
import io.github.suqi8.coui.kmp.squircle.isSquircleEnabled
import io.github.suqi8.coui.kmp.squircle.squircleClip
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import org.jetbrains.compose.resources.stringResource
import kotlin.math.round

/** Status capsules preserve Android's left connection/charge and right seat/lock order. */
@Composable
fun HomeVehicleStatusRow(
    model: HomePageModel,
    modifier: Modifier = Modifier,
    hideSeatStatus: Boolean = false,
    anomalyLabel: String? = null,
    onAnomalyClick: (() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val online = model.onlineStatus?.lowercase()
        if (anomalyLabel != null) HomeStatusCapsule(anomalyLabel, warning = true,
            modifier = Modifier.clip(CircleShape).clickable(enabled = onAnomalyClick != null, role = Role.Button) { onAnomalyClick?.invoke() })
        else HomeStatusCapsule(stringResource(when (online) {
            "1", "true", "online" -> Res.string.home_shared_online
            "0", "false", "offline" -> Res.string.home_shared_offline
            else -> Res.string.home_shared_unknown
        }), safe = online in listOf("1", "true", "online"), warning = online in listOf("0", "false", "offline"))
        HomeStatusCapsule(stringResource(when (model.chargeState) {
            "1" -> Res.string.home_shared_charging
            "0", "2" -> Res.string.home_shared_not_charging
            else -> Res.string.home_shared_charge_unknown
        }), safe = model.charging, known = model.chargeState in listOf("0", "1", "2"))
        Spacer(Modifier.weight(1f))
        if (!hideSeatStatus) {
            val seat = model.seatLock?.lowercase()
            HomeStatusCapsule(stringResource(when (seat) {
                "1", "true" -> Res.string.home_shared_seat_locked
                "0", "false" -> Res.string.home_shared_seat_open
                else -> Res.string.home_shared_seat_unknown
            }), safe = seat in listOf("1", "true"), warning = seat in listOf("0", "false"))
        }
        val lock = model.headLock?.lowercase()
        HomeStatusCapsule(stringResource(when (lock) {
            "1", "true" -> Res.string.home_shared_locked
            "0", "false" -> Res.string.home_shared_unlocked
            else -> Res.string.home_shared_lock_unknown
        }), safe = lock in listOf("1", "true"), warning = lock in listOf("0", "false"))
    }
}

@Composable
private fun HomeStatusCapsule(text: String, modifier: Modifier = Modifier, safe: Boolean = false, warning: Boolean = false,
    known: Boolean = safe || warning,
) {
    val colors = COUITheme.colorScheme
    TagView(text = text, modifier = if (known) modifier.homeResultReveal() else modifier, shape = CircleShape,
        colors = TagViewDefaults.tagViewColors(
            containerColor = if (safe) colors.containerThemeHalftone else colors.container8,
            contentColor = if (warning) colors.error else if (safe) colors.labelPrimary else colors.labelSecondary),
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp))
}

/** The Android hero's split SOC and tap-to-cycle primary reading, above platform vehicle art. */
@Composable
fun HomeVehicleReadouts(model: HomePageModel, modifier: Modifier = Modifier, onPrimaryMetricClick: (() -> Unit)? = null,
    onBatterySettings: (() -> Unit)? = null,
) {
    val colors = COUITheme.colorScheme
    val soc = model.validSoc
    val batteryTint = when {
        soc == null -> colors.labelTertiary
        !model.charging && soc < 30.0 -> colors.error
        else -> colors.primary
    }
    val settingsLabel = stringResource(Res.string.bsh_settings)
    val latestSettings = rememberUpdatedState(onBatterySettings)
    val haptic = rememberCouiHaptic()
    val socPress = if (!model.canInteract || onBatterySettings == null) Modifier else Modifier
        .semantics { onLongClick(label = settingsLabel) { onBatterySettings(); true } }
        .pointerInput(Unit) {
            detectTapGestures(onLongPress = {
                haptic(CouiHapticEffect.Switch)
                latestSettings.value?.invoke()
            })
        }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = (maxWidth / 2 - 4.dp).coerceAtLeast(0.dp)
        // Both readouts occupy the same full-height band and centre their own content, so the
        // battery block and the metric block keep one visual centre line with equal margins.
        Column(Modifier.align(Alignment.CenterStart).fillMaxHeight().widthIn(max = width)
            .defaultMinSize(minWidth = 64.dp).then(socPress),
            verticalArrangement = Arrangement.Center) {
            Text(stringResource(Res.string.home_shared_soc), style = COUITheme.textStyles.bodyXS,
                color = colors.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.Bottom) {
                if (soc != null) {
                    val style = if (soc % 1.0 == 0.0) COUITheme.textStyles.displayM else COUITheme.textStyles.displayS
                    RollingMetric(homeSharedNumber(soc), style = style, color = batteryTint)
                    Text("%", style = COUITheme.textStyles.bodyS, modifier = Modifier.homeResultReveal().padding(bottom = 4.dp), color = batteryTint)
                } else Text("—", style = COUITheme.textStyles.displayM, color = colors.labelTertiary)
            }
        }
        Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(max = width)
            .defaultMinSize(minWidth = 64.dp, minHeight = 64.dp).clip(RoundedCornerShape(12.dp))
            .combinedClickable(enabled = model.canInteract && onPrimaryMetricClick != null, role = Role.Button,
                onLongClickLabel = settingsLabel, onLongClick = onBatterySettings, onClick = { onPrimaryMetricClick?.invoke() })
            .padding(vertical = 4.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
            if (model.primaryMetricHidden) Text("···", style = COUITheme.textStyles.headlineM, color = colors.labelTertiary)
            else {
                Text(model.primaryMetricTitle, style = COUITheme.textStyles.bodyXS, color = colors.labelTertiary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.Bottom) {
                    RollingMetric(model.primaryMetricValue, rollOnesDigit = model.primaryMetricUnit != "V",
                        style = if (model.primaryMetricValue.length > 5) COUITheme.textStyles.headlineS else COUITheme.textStyles.displayS,
                        color = if (model.primaryMetricKnown) colors.labelPrimary else colors.labelTertiary)
                    if (model.primaryMetricUnit.isNotEmpty()) Text(model.primaryMetricUnit, style = COUITheme.textStyles.bodyS,
                        color = colors.labelSecondary, modifier = Modifier.homeResultReveal().padding(start = 2.dp, bottom = 3.dp))
                }
            }
        }
    }
}

internal const val HOME_HERO_TIRE_MOTION_MILLIS = 220

/** Shared hero composition; the host supplies its 3D/image/tire stage and surface material. */
@Composable
fun HomeVehicleHeroCard(
    model: HomePageModel,
    modifier: Modifier = Modifier,
    hideSeatStatus: Boolean = false,
    anomalyLabel: String? = null,
    onAnomalyClick: (() -> Unit)? = null,
    onPrimaryMetricClick: (() -> Unit)? = null,
    onBatterySettings: (() -> Unit)? = null,
    stageHeight: Dp = 136.dp,
    readoutHeight: Dp = 108.dp,
    contentGap: Dp = 6.dp,
    surface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content -> Card(m) { content() } },
    tireStrip: (@Composable BoxScope.() -> Unit)? = null,
    platformMedia: @Composable BoxScope.() -> Unit = {},
) {
    surface(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        val chargingPhase = if (model.charging) {
            rememberInfiniteTransition(label = "home_charging").animateFloat(
                initialValue = 0f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(2_800, easing = LinearEasing)),
                label = "home_charging_phase",
            )
        } else null
        Box(Modifier.fillMaxWidth()) {
            if (chargingPhase != null) {
                Box(Modifier.matchParentSize().homeChargingGlow(chargingPhase))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(contentGap)) {
                HomeVehicleStatusRow(model, hideSeatStatus = hideSeatStatus, anomalyLabel = anomalyLabel, onAnomalyClick = onAnomalyClick)
                Box(Modifier.fillMaxWidth().height(stageHeight)) {
                    platformMedia()
                    // The readouts centre in the band above the tire strip, so their top and bottom
                    // margins stay equal whether or not the vehicle reports tire telemetry.
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().weight(1f)) {
                            HomeVehicleReadouts(model, Modifier.align(Alignment.Center)
                                .heightIn(max = readoutHeight).fillMaxHeight(), onPrimaryMetricClick, onBatterySettings)
                        }
                        // Tire readings live between the readouts and the charge bar, left and right,
                        // instead of sitting on top of the wheels.
                        Box(Modifier.fillMaxWidth().animateContentSize(
                            animationSpec = tween(HOME_HERO_TIRE_MOTION_MILLIS, easing = FastOutSlowInEasing),
                            alignment = Alignment.BottomCenter,
                        )) { tireStrip?.invoke(this) }
                    }
                }
                Box(Modifier.fillMaxWidth().height(6.dp)) {
                    model.validSoc?.let { soc ->
                        val colors = COUITheme.colorScheme
                        val tint = if (!model.charging && soc < 30.0) colors.error else colors.primary
                        val progress = (soc / 100.0).toFloat()
                        Box(Modifier.fillMaxSize().homeResultReveal().progressSemantics(progress)
                            .homeBatteryBar(progress, tint, colors.divider, chargingPhase))
                    }
                }
                HomeVehicleMeta(model)
            }
        }
    }
}

private fun Modifier.homeChargingGlow(phase: State<Float>) = drawWithCache {
    val origin = Offset(size.width / 2f, 0f)
    val radius = minOf(size.width * 0.48f, size.height * 0.80f)
    val cyan = Color(0xFF24DDF1)
    val haze = Brush.radialGradient(
        0f to cyan.copy(alpha = 0.18f), 0.42f to cyan.copy(alpha = 0.08f),
        1f to cyan.copy(alpha = 0f), center = origin, radius = radius,
    )
    val wave = Brush.radialGradient(
        0f to cyan.copy(alpha = 0f), 0.24f to cyan.copy(alpha = 0.035f),
        0.57f to cyan.copy(alpha = 0.15f), 1f to cyan.copy(alpha = 0f),
        center = origin, radius = radius,
    )
    onDrawBehind {
        val travel = ((phase.value - 0.03f) / 0.80f).coerceIn(0f, 1f)
        val fade = (travel / 0.24f).coerceAtMost(1f) * ((1f - travel) / 0.55f).coerceAtMost(1f)
        clipRect {
            scale(1f, 0.62f, pivot = origin) { drawCircle(haze, radius, origin) }
            if (fade > 0f) {
                val spread = 0.30f + 0.98f * FastOutSlowInEasing.transform(travel)
                scale(spread, spread * 0.73f, pivot = origin) {
                    drawCircle(wave, radius, origin, alpha = fade)
                }
            }
        }
    }
}

private fun Modifier.homeBatteryBar(progress: Float, tint: Color, track: Color, phase: State<Float>?) = drawWithCache {
    val radius = size.height / 2f
    val width = size.width * progress
    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
    val fill = Path().apply {
        addRoundRect(RoundRect(Rect(left, 0f, left + width, size.height), CornerRadius(minOf(radius, width / 2f))))
    }
    val halo = width * 0.30f
    val sweep = if (phase != null && halo > 0f) Brush.horizontalGradient(
        0f to Color.White.copy(alpha = 0f), 0.45f to Color.White.copy(alpha = 0.085f),
        0.67f to Color.White.copy(alpha = 0.17f), 1f to Color.White.copy(alpha = 0f),
        startX = -halo, endX = halo,
    ) else null
    onDrawBehind {
        drawRoundRect(track, cornerRadius = CornerRadius(radius))
        if (width > 0f) drawPath(fill, tint)
        if (phase != null && sweep != null) {
            val travel = ((phase.value - 0.22f) / 0.58f).coerceIn(0f, 1f)
            if (travel > 0f && travel < 1f) {
                val x = left - halo + (width + 2f * halo) * travel
                clipPath(fill) {
                    translate(left = x) {
                        drawRect(sweep, topLeft = Offset(-halo, 0f), size = Size(2f * halo, size.height))
                    }
                }
            }
        }
    }
}

@Composable
fun HomeVehicleMeta(model: HomePageModel, modifier: Modifier = Modifier) {
    val mileage = stringResource(Res.string.home_shared_total_mileage)
    val signal = stringResource(Res.string.home_shared_signal)
    val meta = listOfNotNull(mileage + " " + model.totalMileage, model.signal?.let { signal + " " + it }, model.syncedAt)
    Text(meta.joinToString("  ·  "), modifier = modifier.fillMaxWidth(), style = COUITheme.textStyles.bodyS,
        color = COUITheme.colorScheme.labelSecondary, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}

data class HomeControlAction(val title: String, val icon: ImageVector, val enabled: Boolean,
    val onClick: () -> Unit, val onLongClick: (() -> Unit)? = null)

/** All vehicle writes stay in the captured host callback; long horn remains a distinct action. */
@Composable
fun HomeControlEntryRow(actions: List<HomeControlAction>, modifier: Modifier = Modifier,
    surface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content ->
        Box(m.clip(RoundedCornerShape(18.dp)).background(COUITheme.colorScheme.cardBackground), contentAlignment = Alignment.Center) { content() }
    }) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        actions.forEach { action ->
            val colors = COUITheme.colorScheme
            surface(Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                .combinedClickable(enabled = action.enabled, onClick = action.onClick, onLongClick = action.onLongClick)) {
                Column(Modifier.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(action.icon, null, Modifier.size(24.dp), tint = if (action.enabled) colors.labelPrimary else colors.labelTertiary)
                    Text(action.title, style = COUITheme.textStyles.bodyS, maxLines = 1, color = if (action.enabled) colors.labelPrimary else colors.labelTertiary)
                }
            }
        }
    }
}

/** A single recognizer owns both gestures; do not install a second click on the inner card. */
@Composable
internal fun HomeDuoSurface(
    surface: @Composable (Modifier, (() -> Unit)?, @Composable () -> Unit) -> Unit,
    modifier: Modifier,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    showPressIndication: Boolean = true,
    content: @Composable () -> Unit,
) {
    val clipped = if (!LocalMediaRootWallpaper.current && isSquircleEnabled())
        modifier.squircleClip(CardDefaults.CornerRadius, COUIRoundCorner.Normal.Weight)
    else modifier.clip(RoundedCornerShape(CardDefaults.CornerRadius))
    if (!showPressIndication) {
        val currentClick = rememberUpdatedState(onClick)
        val currentLongClick = rememberUpdatedState(onLongClick)
        surface(clipped.combinedClickable(
            enabled = onClick != null || onLongClick != null,
            interactionSource = null,
            indication = null,
            role = Role.Button,
            onLongClick = { currentLongClick.value?.invoke() },
            onClick = { currentClick.value?.invoke() },
        ), null, content)
        return
    }
    if (onClick == null) return surface(modifier, null, content)
    if (onLongClick == null) return surface(clipped, onClick, content)
    surface(clipped.combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = onClick), null, content)
}

/** Android recent-ride card body: 2x2 readings followed by a seven-day proportional trend. */
@Composable
fun HomeRideStatisticsCard(model: HomePageModel, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    headingIcon: ImageVector = COUIIcons.MapAlbum,
    onLongClick: (() -> Unit)? = null,
    surface: @Composable (Modifier, (() -> Unit)?, @Composable () -> Unit) -> Unit = { m, click, content ->
        Box(m.clip(RoundedCornerShape(CardDefaults.CornerRadius)).background(COUITheme.colorScheme.cardBackground)
            .then(if (click == null) Modifier else Modifier.clickable(role = Role.Button, onClick = click)).padding(14.dp)) { content() }
    }) {
    HomeDuoSurface(surface, modifier, onClick, onLongClick, showPressIndication = false) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cardHeight = if (maxHeight == Dp.Infinity) 200.dp else maxHeight
            val labelStyle = COUITheme.textStyles.bodyXS
            val valueStyle = COUITheme.textStyles.headlineXS
            val labelLine = labelStyle.lineHeight.takeIf { it.isSp } ?: labelStyle.fontSize * 1.2f
            val valueLine = valueStyle.lineHeight.takeIf { it.isSp } ?: valueStyle.fontSize * 1.2f
            val metricHeight = with(LocalDensity.current) { (labelLine.toDp() + valueLine.toDp()).value * 2f }
            val days = model.rideDays
            val trend = homeRideTrend(days, model.todayMileageKm)
            val headingHeight = 24.dp
            // Keep the two reading rows and the 40dp trend inside the same height as the parking card.
            val textScale = ((cardHeight.value - headingHeight.value - 57f) / metricHeight).coerceIn(0.1f, 1f)
            Column(Modifier.fillMaxWidth().height(cardHeight), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth().height(headingHeight), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(headingIcon, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
                    Text(stringResource(Res.string.home_shared_recent_ride), Modifier.weight(1f),
                        style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeRideTile(stringResource(Res.string.home_shared_today), homeSharedNumber(model.todayMileageKm), Modifier.weight(1f), unit = stringResource(Res.string.home_shared_unit_km), textScale = textScale)
                    HomeRideTile(stringResource(Res.string.home_shared_this_month), homeSharedNumber(model.monthMileageKm), Modifier.weight(1f), unit = stringResource(Res.string.home_shared_unit_km), textScale = textScale)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeRideTile(stringResource(Res.string.home_shared_duration_hour), homeRideDurationHours(model.monthRideMinutes), Modifier.weight(1f), textScale = textScale)
                    HomeRideTile(stringResource(Res.string.home_shared_average_speed_kmh), homeSharedNumber(model.averageSpeed), Modifier.weight(1f), textScale = textScale)
                }
                if (days.isNotEmpty()) {
                    val peak = trend.peakKm ?: 0.0
                    val barTargets = days.map { homeRideBarHeightFraction(it.mileageKm?.takeIf { value -> value.isFinite() && value >= 0.0 }, peak) }
                    val barProgress = remember(days, peak) { Animatable(0f) }
                    LaunchedEffect(barProgress) { barProgress.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
                    val barColors = days.mapIndexed { index, day ->
                        val mileage = day.mileageKm?.takeIf { it.isFinite() && it >= 0.0 }
                        when { mileage == null -> COUITheme.colorScheme.labelTertiary.copy(alpha = 0.35f); mileage == trend.peakKm -> COUITheme.colorScheme.primary; index == days.lastIndex -> COUITheme.colorScheme.primary.copy(alpha = 0.72f); else -> COUITheme.colorScheme.primary.copy(alpha = 0.4f) }
                    }
                    val descriptions = days.map { day ->
                        val mileage = day.mileageKm?.takeIf { it.isFinite() && it >= 0.0 }
                        if (mileage == null) stringResource(Res.string.home_shared_ride_day_missing, day.label)
                        else stringResource(Res.string.home_shared_ride_day_distance, day.label, homeSharedNumber(mileage))
                    }
                    Canvas(Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp).heightIn(min = 40.dp).semantics {
                        contentDescription = descriptions.joinToString("; ")
                    }) {
                        val slot = size.width / days.size
                        val barWidth = (slot - 4.dp.toPx()).coerceAtLeast(1f)
                        days.indices.forEach { index ->
                            val target = barTargets[index] * if (days[index].mileageKm?.let { it.isFinite() && it >= 0.0 } != true) 1f else barProgress.value
                            val barHeight = size.height * target
                            drawRoundRect(barColors[index], Offset(index * slot + (slot - barWidth) / 2f, size.height - barHeight), Size(barWidth, barHeight), CornerRadius(6.dp.toPx()))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeRideTile(label: String, value: String, modifier: Modifier = Modifier, unit: String? = null, textScale: Float = 1f) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val labelText = if (unit.isNullOrBlank()) label else "$label · $unit"
        val labelStyle = COUITheme.textStyles.bodyXS
        val valueStyle = COUITheme.textStyles.headlineXS
        Text(labelText, style = labelStyle.copy(fontSize = labelStyle.fontSize * textScale,
            lineHeight = (labelStyle.lineHeight.takeIf { it.isSp } ?: labelStyle.fontSize * 1.2f) * textScale),
            color = COUITheme.colorScheme.labelSecondary, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        RollingMetric(value, style = valueStyle.copy(fontSize = valueStyle.fontSize * textScale,
            lineHeight = (valueStyle.lineHeight.takeIf { it.isSp } ?: valueStyle.fontSize * 1.2f) * textScale),
            color = COUITheme.colorScheme.labelPrimary)
    }
}

private fun homeSharedNumber(value: Double?): String {
    if (value == null || !value.isFinite()) return "—"
    val rounded = round(value * 10.0) / 10.0
    return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
}

/** Attach a no-op single tap and a current-callback double tap to an artwork box only. */
@Composable
internal fun Modifier.homeArtworkDoubleTap(identity: Any?, onDoubleTap: (() -> Unit)?): Modifier {
    if (onDoubleTap == null) return this
    val latest = rememberUpdatedState(onDoubleTap)
    return pointerInput(identity) {
        detectTapGestures(onDoubleTap = { latest.value?.invoke() })
    }
}
