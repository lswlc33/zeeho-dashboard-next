@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.lswlc33.zeehocoui.ui.home
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.LocalResultAnimationsReady
import io.github.lswlc33.zeehocoui.ui.RollingMetric
import io.github.lswlc33.zeehocoui.ui.CouiMaterialSymbols
import io.github.lswlc33.zeehocoui.ui.ParkingAddressLine
import io.github.lswlc33.zeehocoui.ui.MediaHomeSurfaceCard as Card
import io.github.lswlc33.zeehocoui.ui.mediaHomeSurfaceBackground
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.round

/** Native-only renderers and list insertions; the Geometry Home card tree is shared. */
class HomeDashboardPlatformSlots(
    val cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content -> Card(m) { content() } },
    val controlSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content ->
        Box(m.mediaHomeSurfaceBackground(RoundedCornerShape(18.dp), CardDefaults.defaultColors().color), contentAlignment = Alignment.Center) { content() }
    },
    val compactSurface: @Composable (Modifier, (() -> Unit)?, @Composable () -> Unit) -> Unit = { m, click, content ->
        Card(m.then(if (click == null) Modifier else Modifier.clickable(onClick = click)), cornerRadius = CardDefaults.CornerRadius,
            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 11.dp)) { content() }
    },
    val previewBackground: @Composable (Modifier) -> Modifier = { it.mediaHomeSurfaceBackground(RoundedCornerShape(16.dp), COUITheme.colorScheme.container8) },
    val tireBackground: @Composable (Modifier) -> Modifier = { it.tireBubbleChip() },
    val privacyAction: (@Composable () -> Unit)? = null,
    val afterHero: LazyListScope.() -> Unit = {},
    val afterControls: LazyListScope.() -> Unit = {},
    val afterDuo: LazyListScope.() -> Unit = {},
    val afterFooter: LazyListScope.() -> Unit = {},
    val includeBottomInset: Boolean = true,
)

/** Original Android Geometry Home order. Hosts supply only platform media and captured actions. */
fun LazyListScope.HomeDashboardSections(
    model: HomeDashboardModel,
    actions: HomeDashboardActions,
    modifier: Modifier = Modifier,
    heroStageHeight: Dp = 136.dp,
    heroArt: @Composable BoxScope.() -> Unit = { HomeOriginalVehicleArtwork() },
    mapPreview: (@Composable BoxScope.() -> Unit)? = null,
    platform: HomeDashboardPlatformSlots = HomeDashboardPlatformSlots(),
    order: List<String> = listOf("vehicle_hero", "vehicle_controls", "external_device", "charging", "duo", "last_charge"),
) {
    model.previewNotice?.let { notice -> item(key = "preview_notice") { HomeDashboardPreviewNotice(notice, surface = platform.cardSurface) } }
    for (id in order) when (id) {
        "vehicle_hero" -> {
            item(key = "vehicle_hero") {
                key(model.vehicle.identity, model.vehicle.accountEpoch, model.vehicle.vehicleEpoch) {
                    HomeDashboardHero(model, actions, modifier, heroStageHeight = heroStageHeight, surface = platform.cardSurface,
                        heroArt = heroArt, tireBackground = platform.tireBackground)
                }
            }
            platform.afterHero(this)
        }
        "vehicle_controls" -> item(key = "vehicle_controls") { HomeDashboardControlRow(model, actions, surface = platform.controlSurface) }
        "external_device" -> platform.afterControls(this)
        "charging" -> model.charging?.let { charging -> item(key = "charging") {
            HomeDashboardChargingCard(charging, onClick = actions.onCharging, surface = platform.cardSurface)
        } }
        "duo" -> item(key = "duo") {
            key(model.vehicle.identity, model.vehicle.accountEpoch, model.vehicle.vehicleEpoch) {
                HomeDashboardDuo(model, actions, mapPreview = mapPreview, surface = platform.compactSurface,
                    privacyAction = platform.privacyAction, previewBackground = platform.previewBackground)
            }
        }
        "last_charge" -> platform.afterDuo(this)
    }
    model.footer?.let { footer -> item(key = "home_footer") { HomeDashboardFooter(footer, onClick = actions.onFooter) } }
    platform.afterFooter(this)
    if (platform.includeBottomInset) item(key = "home_bottom_inset") { Spacer(Modifier.height(16.dp)) }
}

/** Android's single compact first-run notice; no explainer-card substitute. */
@Composable
fun HomeDashboardPreviewNotice(text: String, modifier: Modifier = Modifier,
    surface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content -> Card(m) { content() } },
) {
    surface(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Text(text, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
            .basicMarquee(iterations = Int.MAX_VALUE), maxLines = 1, softWrap = false,
            color = COUITheme.colorScheme.primary, style = COUITheme.textStyles.bodyS)
    }
}

/** Pixel-identical bundled vehicle artwork from Android widget_car_preview.png. */
@Composable
fun HomeOriginalVehicleArtwork(modifier: Modifier = Modifier, contentDescription: String? = null) {
    Image(painterResource(Res.drawable.home_vehicle_preview),
        contentDescription ?: stringResource(Res.string.home_dashboard_vehicle_art), modifier.fillMaxSize())
}

@Composable
fun HomeDashboardHero(
    model: HomeDashboardModel,
    actions: HomeDashboardActions,
    modifier: Modifier = Modifier,
    heroStageHeight: Dp = 136.dp,
    surface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content -> Card(m) { content() } },
    heroArt: @Composable BoxScope.() -> Unit = { HomeOriginalVehicleArtwork(contentDescription = model.vehicleName) },
    tireBackground: @Composable (Modifier) -> Modifier = { it.tireBubbleChip() },
) {
    val fontScale = LocalDensity.current.fontScale
    val artworkEntry = remember(model.vehicle.identity, model.vehicle.accountEpoch, model.vehicle.vehicleEpoch) { Animatable(0f) }
    val ready = LocalResultAnimationsReady.current
    LaunchedEffect(artworkEntry, ready) {
        if (ready && artworkEntry.value < 1f) artworkEntry.animateTo(1f, tween(440, easing = FastOutSlowInEasing))
    }
    val frontTireVisible = remember(model.vehicle.identity, model.vehicle.vehicleEpoch) { MutableTransitionState(false) }
    val rearTireVisible = remember(model.vehicle.identity, model.vehicle.vehicleEpoch) { MutableTransitionState(false) }
    LaunchedEffect(frontTireVisible, ready, model.frontTire != null) {
        if (ready || model.frontTire == null) frontTireVisible.targetState = model.frontTire != null
    }
    LaunchedEffect(rearTireVisible, ready, model.rearTire != null) {
        if (ready || model.rearTire == null) rearTireVisible.targetState = model.rearTire != null
    }
    val layout = HomeDashboardLayout.hero(model.frontTire != null || model.rearTire != null, fontScale)
    val stageHeight = maxOf(heroStageHeight, layout.stageHeight.dp + 4.dp)
    HomeVehicleHeroCard(model.vehicle, modifier = modifier, hideSeatStatus = model.hideSeatStatus,
        anomalyLabel = model.anomalyLabel, onAnomalyClick = actions.onAnomaly,
        onPrimaryMetricClick = actions.onPrimaryMetric, onBatterySettings = actions.onBatterySettings, stageHeight = stageHeight,
        readoutHeight = layout.readoutHeight.dp, contentGap = layout.contentGap.dp, surface = surface,
        tireStrip = {
            model.frontTire?.let { reading ->
                AnimatedVisibility(visibleState = frontTireVisible, modifier = Modifier.align(Alignment.CenterStart),
                    enter = fadeIn(tween(360, delayMillis = 80)) + slideInVertically(tween(360, delayMillis = 80)) { it / 3 }) {
                    HomeDashboardTireBubble(reading, Modifier, actions.onTire, tireBackground, compact = true)
                }
            }
            model.rearTire?.let { reading ->
                AnimatedVisibility(visibleState = rearTireVisible, modifier = Modifier.align(Alignment.CenterEnd),
                    enter = fadeIn(tween(360, delayMillis = 140)) + slideInVertically(tween(360, delayMillis = 140)) { it / 3 }) {
                    HomeDashboardTireBubble(reading, Modifier, actions.onTire, tireBackground, compact = true)
                }
            }
        }) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(stageHeight).clipToBounds()) {
            BoxWithConstraints(Modifier.align(Alignment.Center).height(stageHeight)
                .fillMaxWidth(HomeDashboardLayout.artWidthFraction(maxWidth.value, fontScale))
                .graphicsLayer {
                    alpha = 0.66f + 0.34f * artworkEntry.value
                    translationY = 30.dp.toPx() * (1f - artworkEntry.value)
                },
                contentAlignment = Alignment.Center) {
                heroArt()
            }
        }
    }
}

@Composable
fun HomeDashboardControlRow(
    model: HomeDashboardModel,
    actions: HomeDashboardActions,
    modifier: Modifier = Modifier,
    surface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content ->
        Box(m.mediaHomeSurfaceBackground(RoundedCornerShape(18.dp), COUITheme.colorScheme.cardBackground),
            contentAlignment = Alignment.Center) { content() }
    },
) {
    val enabled = model.vehicle.canInteract
    val locked = model.vehicle.headLock?.lowercase() in listOf("1", "true")
    HomeControlEntryRow(buildList {
        add(HomeControlAction(stringResource(Res.string.home_dashboard_horn), COUIIcons.SearchDevice,
            enabled && actions.onHorn != null, { actions.onHorn?.invoke() }, { actions.onLoudHorn?.invoke() }))
        add(HomeControlAction(stringResource(if (locked) Res.string.home_dashboard_unlock else Res.string.home_dashboard_lock),
            if (locked) COUIIcons.Unlock else COUIIcons.Lock, enabled && actions.onLock != null, { actions.onLock?.invoke() }))
        if (!model.hideSeatAction) add(HomeControlAction(stringResource(Res.string.home_dashboard_seat), COUIIcons.Layers,
            enabled && actions.onSeat != null, { actions.onSeat?.invoke() }))
    }, modifier = modifier, surface = surface)
}

/** Moved from Android HomeChargingCard, including filtering of absent measurements. */
@Composable
fun HomeDashboardChargingCard(
    model: HomeChargingModel,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    surface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { m, content -> Card(m) { content() } },
) {
    surface(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(model.title, style = COUITheme.textStyles.headlineXS, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!model.subtitle.isNullOrBlank()) Text(model.subtitle, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary)
            }
            val cells = buildList {
                model.powerW?.takeIf { it.isFinite() }?.let { add(Triple(stringResource(Res.string.home_dashboard_charge_power), homeDashboardNumber(it, 0), "W")) }
                model.temperatureC?.takeIf { it.isFinite() }?.let { add(Triple(stringResource(Res.string.home_dashboard_temperature), homeDashboardNumber(it), "℃")) }
                model.currentA?.takeIf { it.isFinite() }?.let { add(Triple(stringResource(Res.string.home_dashboard_charge_current), homeDashboardNumber(it), "A")) }
            }
            if (cells.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                cells.forEach { (label, value, unit) ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
                        Row(verticalAlignment = Alignment.Bottom) {
                            RollingMetric(value, style = COUITheme.textStyles.headlineM,
                                color = COUITheme.colorScheme.labelPrimary, rollOnesDigit = unit == "℃",
                                modifier = Modifier.weight(1f, fill = false))
                            Text(unit, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                                modifier = Modifier.padding(start = 1.dp, bottom = 3.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HomeDashboardDuo(
    model: HomeDashboardModel,
    actions: HomeDashboardActions,
    modifier: Modifier = Modifier,
    mapPreview: (@Composable BoxScope.() -> Unit)? = null,
    surface: @Composable (Modifier, (() -> Unit)?, @Composable () -> Unit) -> Unit = { m, click, content ->
        Card(m.then(if (click == null) Modifier else Modifier.clickable(onClick = click)), cornerRadius = CardDefaults.CornerRadius, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 11.dp)) { content() }
    },
    privacyAction: (@Composable () -> Unit)? = null,
    previewBackground: @Composable (Modifier) -> Modifier = { it.mediaHomeSurfaceBackground(RoundedCornerShape(16.dp), COUITheme.colorScheme.container8) },
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        val cardWidth = ((maxWidth - 12.dp) / 2).coerceAtLeast(0.dp)
        Row(Modifier.fillMaxWidth().height(HomeDashboardLayout.duoHeight(cardWidth.value, LocalDensity.current.fontScale).dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HomeDashboardLocationCard(model, actions, Modifier.weight(1f).fillMaxHeight(), mapPreview, surface, privacyAction, previewBackground)
            HomeRideStatisticsCard(model.vehicle, Modifier.weight(1f).fillMaxHeight(), actions.onRide,
                headingIcon = CouiMaterialSymbols.ConversionPath, onLongClick = actions.onLatestRide, surface = surface)
        }
    }
}

/** Android location card: header, remaining-height preview, one-line address and one metadata line. */
@Composable
fun HomeDashboardLocationCard(
    model: HomeDashboardModel,
    actions: HomeDashboardActions,
    modifier: Modifier = Modifier,
    mapPreview: (@Composable BoxScope.() -> Unit)? = null,
    surface: @Composable (Modifier, (() -> Unit)?, @Composable () -> Unit) -> Unit = { m, click, content ->
        Card(m.then(if (click == null) Modifier else Modifier.clickable(onClick = click)), cornerRadius = CardDefaults.CornerRadius, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 11.dp)) { content() }
    },
    privacyAction: (@Composable () -> Unit)? = null,
    previewBackground: @Composable (Modifier) -> Modifier = { it.mediaHomeSurfaceBackground(RoundedCornerShape(16.dp), COUITheme.colorScheme.container8) },
) {
    HomeDuoSurface(surface, modifier.fillMaxHeight(), actions.onLocation, actions.onParkingDetail) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 24.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(COUIIcons.Location, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
                Text(model.locationTitle ?: stringResource(Res.string.home_dashboard_location), Modifier.weight(1f), style = COUITheme.textStyles.bodyM,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (privacyAction != null) privacyAction()
                else if (actions.onToggleLocation != null) IconButton(onClick = actions.onToggleLocation, modifier = Modifier.size(24.dp),
                    material = false, backgroundColor = Color.Transparent) {
                    Icon(if (model.vehicle.locationVisible) COUIIcons.Hide else COUIIcons.Show,
                        stringResource(if (model.vehicle.locationVisible) Res.string.home_dashboard_hide_location else Res.string.home_dashboard_show_location),
                        Modifier.size(18.dp))
                }
            }
            BoxWithConstraints(previewBackground(Modifier.fillMaxWidth().weight(1f)), contentAlignment = Alignment.Center) {
                if (!model.vehicle.locationVisible) {
                    val nearby = model.nearbyPresent && model.locationText.isNotBlank()
                    Text(if (nearby) model.locationText else stringResource(Res.string.home_dashboard_location_hidden),
                        style = COUITheme.textStyles.bodyS,
                        color = if (nearby) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                } else if (mapPreview != null) mapPreview()
                else Text(model.locationText.ifBlank { stringResource(Res.string.home_dashboard_location_unknown) },
                    style = COUITheme.textStyles.bodyS,
                    color = if (model.nearbyPresent) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
            AnimatedVisibility(visible = model.vehicle.locationVisible, enter = fadeIn(tween(280)) + slideInVertically(tween(280)) { it / 5 }, exit = ExitTransition.None) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(HomeDashboardLayout.locationTextGap.dp)) {
                    HomeDashboardTrailingAddress(model.locationText)
                    Text(model.locationMeta?.takeIf { it.isNotBlank() } ?: " ",
                        Modifier.fillMaxWidth().heightIn(min = 16.dp), style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun HomeDashboardTrailingAddress(address: String) {
    ParkingAddressLine(address, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
}

/** Semi-transparent chip: the vehicle art stays visible behind the reading. */
@Composable
internal fun Modifier.tireBubbleChip(): Modifier = clip(RoundedCornerShape(10.dp))
    .background(COUITheme.colorScheme.primary.copy(alpha = 0.16f))

@Composable
fun HomeDashboardTireBubble(reading: HomeTireReading, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    background: @Composable (Modifier) -> Modifier = { it.tireBubbleChip() },
    compact: Boolean = false,
) {
    val colors = COUITheme.colorScheme
    Column(background(modifier)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 2.dp)) {
            RollingMetric(homeDashboardNumber(reading.pressure, fixedOneDecimal = true),
                style = if (compact) COUITheme.textStyles.bodyXS else COUITheme.textStyles.bodyM,
                color = if (reading.warning) colors.error else colors.primary)
            Text("bar", style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary, maxLines = 1, softWrap = false)
            reading.temperature?.let { temperature ->
                Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
                RollingMetric(homeDashboardNumber(temperature, 0) + "°", style = COUITheme.textStyles.bodyXS,
                    color = colors.labelTertiary)
            }
        }
    }
}

@Composable
fun HomeDashboardFooter(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Text(text, modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)
        .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)).padding(vertical = 8.dp),
        style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary, textAlign = TextAlign.Center)
}

private fun homeDashboardNumber(value: Double, digits: Int = 1, fixedOneDecimal: Boolean = false): String {
    if (!value.isFinite()) return "—"
    val scale = if (digits == 0) 1.0 else 10.0
    val rounded = round(value * scale) / scale
    val text = if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
    return if (fixedOneDecimal && '.' !in text) text + ".0" else text
}
