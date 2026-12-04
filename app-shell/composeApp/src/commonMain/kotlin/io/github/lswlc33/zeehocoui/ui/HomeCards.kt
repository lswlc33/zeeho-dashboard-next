package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import org.jetbrains.compose.resources.stringResource

/** Same card rhythm and readout hierarchy as Android Home; no synthetic vehicle data. */
@Composable
internal fun HomeVehicleHero(state: AppState, modifier: Modifier = Modifier) {
    val colors = COUITheme.colorScheme
    // Failed replies must not reappear as a successful online / lock / charge state.
    val home = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()
    val online = when (home?.text("onlineStatus")?.lowercase()) {
        "1", "true", "online" -> Res.string.parity_online
        "0", "false", "offline" -> Res.string.parity_offline
        else -> Res.string.parity_online_unknown
    }
    val charge = when (home?.text("chargeState")) {
        "1" -> Res.string.parity_charging
        "0", "2" -> Res.string.parity_not_charging
        else -> Res.string.parity_charge_unknown
    }
    val lock = when (home?.text("headLock", "headLockState")?.lowercase()) {
        "1", "true" -> Res.string.parity_lock_on
        "0", "false" -> Res.string.parity_lock_off
        else -> Res.string.parity_lock_unknown
    }
    val seat = when (home?.text("seatLockState", "seatLock")?.lowercase()) {
        "1", "true" -> Res.string.parity_seat_locked
        "0", "false" -> Res.string.parity_seat_open
        else -> Res.string.parity_seat_unknown
    }
    val soc = state.status?.soc?.takeIf { it.isFinite() && it in 0.0..100.0 }
    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Two wrapping rows keep explicit unknown labels readable at larger font scales.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TagView(text = stringResource(online), shape = CircleShape, modifier = Modifier.weight(1f))
                TagView(text = stringResource(charge), shape = CircleShape, modifier = Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TagView(text = stringResource(seat), shape = CircleShape, modifier = Modifier.weight(1f))
                TagView(text = stringResource(lock), shape = CircleShape, modifier = Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                HomeReading(stringResource(Res.string.ios_soc), reading(soc, "%"), Modifier.weight(1f), prominent = true)
                HomeReading(stringResource(Res.string.ios_voltage), reading(state.status?.voltage, " V"), Modifier.weight(1f))
            }
            // Missing SOC is not a zero-valued progress bar.
            if (soc != null) LinearProgressIndicator(progress = (soc / 100.0).toFloat(), modifier = Modifier.fillMaxWidth(), height = 6.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HomeReading(stringResource(Res.string.parity_total_mileage), reading(state.status?.mileageKm, " km"), Modifier.weight(1f))
                HomeReading(stringResource(Res.string.ios_temperature), reading(state.status?.temperatureC, " °C"), Modifier.weight(1f))
            }
            Text(stringResource(Res.string.parity_image_unavailable), style = COUITheme.textStyles.bodyXS, color = colors.labelTertiary)
        }
    }
}

@Composable
internal fun HomeReading(label: String, value: String, modifier: Modifier = Modifier, prominent: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
        Text(value, style = if (prominent) COUITheme.textStyles.displayS else COUITheme.textStyles.headlineXS,
            color = if (prominent) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Android's horn short/long gesture, backed by the existing review-ticket flow. */
@Composable
internal fun HomeVehicleControls(enabled: Boolean, onRequest: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        HomeControlButton(stringResource(Res.string.ios_horn), COUIIcons.VolumeUp, enabled,
            onClick = { onRequest("horn") }, modifier = Modifier.weight(1f),
            onLongClick = { onRequest("loud") }, longClickLabel = stringResource(Res.string.ios_loud))
        HomeControlButton(stringResource(Res.string.ios_seat), COUIIcons.Layers, enabled,
            onClick = { onRequest("seat") }, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeControlButton(title: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit,
    modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, longClickLabel: String? = null,
) {
    val colors = COUITheme.colorScheme
    val haptic = rememberCouiHaptic()
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(colors.cardBackground)
        .combinedClickable(enabled = enabled, role = Role.Button, onClick = { haptic(CouiHapticEffect.Switch); onClick() },
            onLongClickLabel = longClickLabel, onLongClick = onLongClick?.let { action -> { haptic(CouiHapticEffect.Switch); action() } })
        .padding(horizontal = 8.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (enabled) colors.labelPrimary else colors.labelTertiary)
            Text(title, style = COUITheme.textStyles.bodyS, color = if (enabled) colors.labelPrimary else colors.labelTertiary, maxLines = 2)
        }
    }
}

/** Reusable Android-style compact card container, also used for battery observation details. */
@Composable
private fun HomeCardBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = modifier, cornerRadius = 18.dp, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 11.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun HomeCardHead(icon: ImageVector, title: String, modifier: Modifier = Modifier, endAction: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().defaultMinSize(minHeight = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
        Text(title, Modifier.weight(1f), style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
        endAction?.invoke()
    }
}

@Composable
internal fun HomeObservationCards(state: AppState, enabled: Boolean, onToggleLocation: () -> Unit,
    onHistory: () -> Unit, modifier: Modifier = Modifier,
) {
    val colors = COUITheme.colorScheme
    val samples = state.history.count { it.accountId == state.currentAccountId && it.ownerAccountId == state.selectedVehicleAccountId && it.vin == state.selectedVin }
    // Shared helper returns null before even inspecting the address when location is hidden.
    val address = serverAddressForDisplay(state.mapVisible, state.status)
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        val location: @Composable (Modifier) -> Unit = { cardModifier ->
            HomeCardBox(cardModifier) {
                HomeCardHead(COUIIcons.Location, stringResource(Res.string.ios_location)) {
                    IconButton(onClick = onToggleLocation, enabled = enabled) {
                        Icon(if (state.mapVisible) COUIIcons.Hide else COUIIcons.Show,
                            contentDescription = stringResource(if (state.mapVisible) Res.string.parity_hide_location else Res.string.parity_show_location),
                            modifier = Modifier.size(20.dp))
                    }
                }
                Text(if (!state.mapVisible) stringResource(Res.string.ios_location_hidden) else address ?: stringResource(Res.string.ios_location_unavailable),
                    style = COUITheme.textStyles.bodyS, color = colors.labelSecondary)
                if (state.mapVisible) Text(stringResource(Res.string.parity_location_hint), style = COUITheme.textStyles.bodyXS, color = colors.labelTertiary)
            }
        }
        val observations: @Composable (Modifier) -> Unit = { cardModifier ->
            HomeCardBox(cardModifier) {
                HomeCardHead(COUIIcons.Timer, stringResource(Res.string.parity_discrete_history))
                Text(stringResource(Res.string.parity_samples_count, samples), style = COUITheme.textStyles.headlineXS)
                Text(stringResource(Res.string.parity_discrete_hint), style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
                Button(onClick = onHistory) { Text(stringResource(Res.string.parity_battery_detail)) }
            }
        }
        // Narrow windows and large text have a full-width fallback instead of clipped half cards.
        if (maxWidth < 340.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { location(Modifier.fillMaxWidth()); observations(Modifier.fillMaxWidth()) }
        } else Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            location(Modifier.weight(1f).fillMaxHeight()); observations(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
internal fun HomeVehicleSelector(name: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptic = rememberCouiHaptic()
    Row(modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button) { haptic(CouiHapticEffect.Switch); onClick() }
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f, fill = false), style = COUITheme.textStyles.headlineXS, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(COUIIcons.ExpandMore, stringResource(Res.string.ios_vehicles), Modifier.padding(start = 4.dp).size(20.dp))
    }
}
